/*
 * Copyright 2026 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.ai.edge.gallery.customtasks.audiotranscribe.models

import com.google.ai.edge.gallery.proto.Language
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPauseSegmenterAndSrtTest {

  private fun chunkWithAmplitude(amplitude: Float, size: Int = 1600): FloatArray =
    FloatArray(size) { idx -> if (idx % 2 == 0) amplitude else -amplitude }

  @Test
  fun segmenterSplitsTranscriptsOnSpeakingPause() {
    val segmenter = AudioPauseSegmenter()
    val segments = mutableListOf<AudioSpeechSegment>()

    // 500 ms ambient silence
    repeat(5) { segments += segmenter.processChunk(chunkWithAmplitude(0.002f)) }
    // Utterance 1: 1.0 s speech
    repeat(10) { segments += segmenter.processChunk(chunkWithAmplitude(0.15f)) }
    // 700 ms pause (>= 600 ms pause hangover) -> must split after Utterance 1
    repeat(7) { segments += segmenter.processChunk(chunkWithAmplitude(0.002f)) }
    // Utterance 2: 0.8 s speech
    repeat(8) { segments += segmenter.processChunk(chunkWithAmplitude(0.18f)) }
    // EOF flush
    segments += segmenter.flush()

    assertEquals(2, segments.size)
    assertTrue("First segment start >= 200 ms: ${segments[0].startMs}", segments[0].startMs >= 200L)
    assertTrue("First segment ends before second begins", segments[0].endMs < segments[1].startMs)
    assertTrue(segments[0].pcm16Bytes.isNotEmpty())
    assertTrue(segments[1].pcm16Bytes.isNotEmpty())
  }

  @Test
  fun segmenterMergesBriefIntraWordDip() {
    val segmenter = AudioPauseSegmenter()
    val segments = mutableListOf<AudioSpeechSegment>()

    repeat(6) { segments += segmenter.processChunk(chunkWithAmplitude(0.15f)) }
    // Brief 300 ms breath dip (< 600 ms hangover) should stay in the same block
    repeat(3) { segments += segmenter.processChunk(chunkWithAmplitude(0.001f)) }
    repeat(6) { segments += segmenter.processChunk(chunkWithAmplitude(0.15f)) }
    segments += segmenter.flush()

    assertEquals(1, segments.size)
    assertEquals(1500L, segments[0].endMs)
  }

  @Test
  fun segmenterCapsContinuousUnpausedSpeechAndPreservesTail() {
    val segmenter = AudioPauseSegmenter()
    val segments = mutableListOf<AudioSpeechSegment>()

    // 25 seconds of continuous speech without pauses, with a slightly quieter dip at chunk 165
    for (i in 0 until 250) {
      val amp = if (i == 165) 0.04f else 0.20f
      segments += segmenter.processChunk(chunkWithAmplitude(amp))
    }
    segments += segmenter.flush()

    assertEquals(2, segments.size)
    assertTrue("First chunk capped around 16.5-18s", segments[0].endMs in 15_000L..18_000L)
    assertEquals("Tail segment begins seamlessly right after split", segments[0].endMs, segments[1].startMs)
    assertEquals(25_000L, segments[1].endMs)
  }

  @Test
  fun segmenterHandlesSixtyMinuteStreamTimestampsAccurately() {
    val segmenter = AudioPauseSegmenter()
    val segments = mutableListOf<AudioSpeechSegment>()
    // Simulate 60 minutes (3,600 s = 36,000 chunks of 100 ms):
    // repeating pattern of 3 s speech + 1 s pause = 900 spoken blocks across 60 min
    val speech = chunkWithAmplitude(0.15f)
    val silence = chunkWithAmplitude(0.001f)
    for (cycle in 0 until 900) {
      repeat(30) { segments += segmenter.processChunk(speech) }
      repeat(10) { segments += segmenter.processChunk(silence) }
    }
    segments += segmenter.flush()

    assertEquals(900, segments.size)
    val last = segments.last()
    assertTrue("Last segment starts past 59m55s: ${last.startMs}", last.startMs >= 3_595_000L)
    assertTrue("Last segment ends near 60m: ${last.endMs}", last.endMs <= 3_600_000L)
  }

  @Test
  fun segmenterPreservesQuietSpeechAndDoesNotRunawayWithAmbientNoise() {
    val segmenter = AudioPauseSegmenter()
    val segments = mutableListOf<AudioSpeechSegment>()

    // 2 s elevated room/background noise (~0.011 RMS) followed by normal conversational speech
    // (~0.025 RMS) and quiet soft speech (~0.0065 RMS) after a quiet pause.
    repeat(20) { segments += segmenter.processChunk(chunkWithAmplitude(0.011f)) }
    repeat(10) { segments += segmenter.processChunk(chunkWithAmplitude(0.025f)) }
    repeat(8) { segments += segmenter.processChunk(chunkWithAmplitude(0.001f)) }
    repeat(10) { segments += segmenter.processChunk(chunkWithAmplitude(0.0065f)) }
    segments += segmenter.flush()

    assertEquals(2, segments.size)
    assertTrue(segments[0].pcm16Bytes.isNotEmpty())
    assertTrue(segments[1].pcm16Bytes.isNotEmpty())
  }

  @Test
  fun segmenterPreservesShortSingleWordAndHardSplitTail() {
    val segmenter = AudioPauseSegmenter()
    val segments = mutableListOf<AudioSpeechSegment>()

    // Brief strong 100ms word surrounded by silence (e.g. "Yes" / "Wait").
    repeat(5) { segments += segmenter.processChunk(chunkWithAmplitude(0.001f)) }
    segments += segmenter.processChunk(chunkWithAmplitude(0.08f))
    repeat(7) { segments += segmenter.processChunk(chunkWithAmplitude(0.001f)) }

    // Continuous speech crossing 18s hard split with a tiny 200ms tail after split.
    repeat(182) { segments += segmenter.processChunk(chunkWithAmplitude(0.15f)) }
    segments += segmenter.flush()

    assertEquals(3, segments.size)
    assertEquals(18_200L + 1_300L, segments.last().endMs)
  }

  @Test
  fun srtFormatterFormatsOverOneHourTimestampsAndModes() {
    assertEquals("00:00:00,000", SrtFormatter.formatSrtTimestamp(0L))
    assertEquals("01:01:01,005", SrtFormatter.formatSrtTimestamp(3_661_005L))
    assertEquals("1:01:01", SrtFormatter.formatUiTimestamp(3_661_005L))
    assertEquals("lecture_part1.srt", SrtFormatter.buildSrtFileName("lecture_part1.m4a"))

    val segs =
      listOf(
        TranscriptSegment(
          id = "1",
          index = 0,
          startMs = 1_200L,
          endMs = 4_500L,
          originalText = "Hello everyone.",
          translatedText = "Hallo zusammen.",
        ),
        TranscriptSegment(
          id = "2",
          index = 1,
          startMs = 5_000L,
          endMs = 5_050L, // shorter than min 200ms -> clamped
          originalText = "   ",
          translatedText = "",
        ),
        TranscriptSegment(
          id = "3",
          index = 2,
          startMs = 6_000L,
          endMs = 6_050L,
          originalText = "Welcome back.",
          translatedText = "Willkommen zurück.",
        ),
      )

    val bilingual = SrtFormatter.formatSrt(segs, SrtExportMode.BILINGUAL)
    assertTrue(bilingual.contains("1\n00:00:01,200 --> 00:00:04,500\nHello everyone.\nHallo zusammen."))
    assertTrue(bilingual.contains("2\n00:00:06,000 --> 00:00:06,200\nWelcome back.\nWillkommen zurück."))

    val origOnly = SrtFormatter.formatSrt(segs, SrtExportMode.ORIGINAL_ONLY)
    assertTrue(origOnly.contains("Hello everyone."))
    assertTrue(!origOnly.contains("Hallo zusammen."))

    val transOnly = SrtFormatter.formatSrt(segs, SrtExportMode.TRANSLATED_ONLY)
    assertTrue(transOnly.contains("Hallo zusammen."))
    assertTrue(!transOnly.contains("Hello everyone."))
  }

  @Test
  fun transcriptExportFormatsSupportTxtCsvJsonAndAllContentModes() {
    assertEquals("interview.txt", SrtFormatter.buildExportFileName("interview.mp4", TranscriptExportFormat.TXT))
    assertEquals("interview.srt", SrtFormatter.buildExportFileName("interview.mp4", TranscriptExportFormat.SRT))
    assertEquals("interview.csv", SrtFormatter.buildExportFileName("interview.mp4", TranscriptExportFormat.CSV))
    assertEquals("interview.json", SrtFormatter.buildExportFileName("interview.mp4", TranscriptExportFormat.JSON))

    val segs =
      listOf(
        TranscriptSegment(
          id = "1",
          index = 0,
          startMs = 1_000L,
          endMs = 3_500L,
          originalText = "Hello, \"world\"!",
          translatedText = "Hallo, \"Welt\"!",
        )
      )

    val txtBilingual =
      SrtFormatter.formatTranscript(segs, SrtExportMode.BILINGUAL, TranscriptExportFormat.TXT)
    assertTrue(txtBilingual.contains("[00:01 - 00:03]"))
    assertTrue(txtBilingual.contains("Hello, \"world\"!\nHallo, \"Welt\"!"))

    val txtOrig =
      SrtFormatter.formatTranscript(segs, SrtExportMode.ORIGINAL_ONLY, TranscriptExportFormat.TXT)
    assertTrue(txtOrig.contains("Hello, \"world\"!"))
    assertTrue(!txtOrig.contains("Hallo, \"Welt\"!"))

    val txtTrans =
      SrtFormatter.formatTranscript(segs, SrtExportMode.TRANSLATED_ONLY, TranscriptExportFormat.TXT)
    assertTrue(txtTrans.contains("Hallo, \"Welt\"!"))
    assertTrue(!txtTrans.contains("Hello, \"world\"!"))

    val csvBilingual =
      SrtFormatter.formatTranscript(segs, SrtExportMode.BILINGUAL, TranscriptExportFormat.CSV)
    assertTrue(csvBilingual.startsWith("block,start_ms,end_ms,start_time,end_time,original,translation\n"))
    assertTrue(csvBilingual.contains("\"Hello, \"\"world\"\"!\""))
    assertTrue(csvBilingual.contains("\"Hallo, \"\"Welt\"\"!\""))

    val csvTrans =
      SrtFormatter.formatTranscript(segs, SrtExportMode.TRANSLATED_ONLY, TranscriptExportFormat.CSV)
    assertTrue(csvTrans.startsWith("block,start_ms,end_ms,start_time,end_time,translation\n"))
    assertTrue(!csvTrans.contains("Hello,"))

    val jsonOrig =
      SrtFormatter.formatTranscript(
        segs,
        SrtExportMode.ORIGINAL_ONLY,
        TranscriptExportFormat.JSON,
        audioFileName = "interview.mp4",
      )
    assertTrue(jsonOrig.contains("\"fileName\": \"interview.mp4\""))
    assertTrue(jsonOrig.contains("\"mode\": \"ORIGINAL_ONLY\""))
    assertTrue(jsonOrig.contains("\"original\": \"Hello, \\\"world\\\"!\""))
    assertTrue(!jsonOrig.contains("\"translation\":"))
  }

  @Test
  fun translationPromptAndSanitizerCleanTagsAndQuotes() {
    val prompt =
      AudioTranslationPromptHelper.buildSegmentTranslationPrompt(
        text = "Good morning team.",
        targetLanguage = Language.LANGUAGE_GERMAN,
      )
    assertTrue(prompt.contains("German"))
    assertTrue(prompt.contains("<source_text>"))

    val cleaned =
      AudioTranslationPromptHelper.sanitizeOutput(
        rawOutput = "<translation>\"Guten Morgen Team.\"</translation>",
        sourceText = "Good morning team.",
      )
    assertEquals("Guten Morgen Team.", cleaned)
  }
}
