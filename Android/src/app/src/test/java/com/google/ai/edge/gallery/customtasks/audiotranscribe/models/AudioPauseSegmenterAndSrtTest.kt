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
import com.google.ai.edge.gallery.services.asr.AsrWordTimestamp
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    // 600 ms pause (>= 400 ms pause hangover) -> must split after Utterance 1
    repeat(6) { segments += segmenter.processChunk(chunkWithAmplitude(0.002f)) }
    // Utterance 2: 0.8 s speech
    repeat(8) { segments += segmenter.processChunk(chunkWithAmplitude(0.18f)) }
    // 400 ms pause (== 400 ms pause hangover) -> also splits cleanly before Utterance 3
    repeat(4) { segments += segmenter.processChunk(chunkWithAmplitude(0.002f)) }
    // Utterance 3: 0.6 s speech
    repeat(6) { segments += segmenter.processChunk(chunkWithAmplitude(0.16f)) }
    // EOF flush
    segments += segmenter.flush()

    assertEquals(3, segments.size)
    assertTrue("First segment start >= 200 ms: ${segments[0].startMs}", segments[0].startMs >= 200L)
    assertTrue("First segment ends before second begins", segments[0].endMs < segments[1].startMs)
    assertTrue("Second segment does not overlap third", segments[1].endMs <= segments[2].startMs)
    assertTrue(segments[0].pcm16Bytes.isNotEmpty())
    assertTrue(segments[1].pcm16Bytes.isNotEmpty())
    assertTrue(segments[2].pcm16Bytes.isNotEmpty())
  }

  @Test
  fun segmenterMergesBriefIntraWordDip() {
    val segmenter = AudioPauseSegmenter()
    val segments = mutableListOf<AudioSpeechSegment>()

    repeat(6) { segments += segmenter.processChunk(chunkWithAmplitude(0.15f)) }
    // Brief 300 ms breath dip (< 400 ms hangover) should stay in the same block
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

    // 25 seconds of continuous speech without pauses, with a slightly quieter dip at chunk 65
    for (i in 0 until 250) {
      val amp = if (i == 65) 0.04f else 0.20f
      segments += segmenter.processChunk(chunkWithAmplitude(amp))
    }
    segments += segmenter.flush()

    assertEquals(4, segments.size)
    assertTrue("First chunk capped <= 8.0s: ${segments[0].endMs}", segments[0].endMs in 6_000L..8_000L)
    assertTrue("Each segment duration <= 8.0s", segments.all { (it.endMs - it.startMs) <= 8_000L })
    assertEquals("Tail segment begins seamlessly right after split", segments[0].endMs, segments[1].startMs)
    assertEquals(25_000L, segments.last().endMs)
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

    // Continuous speech crossing 8s hard split with a tiny 200ms tail after split.
    repeat(82) { segments += segmenter.processChunk(chunkWithAmplitude(0.15f)) }
    segments += segmenter.flush()

    assertEquals(3, segments.size)
    assertEquals(8_200L + 1_300L, segments.last().endMs)
  }

  @Test
  fun segmenterSplitsOnBackgroundMusicPauseAndSoftSplitThreshold() {
    val segmenter = AudioPauseSegmenter()
    val segments = mutableListOf<AudioSpeechSegment>()

    // Spoken audio (~0.15 RMS) with mild background music (~0.009 RMS) during 500ms gaps
    repeat(20) { segments += segmenter.processChunk(chunkWithAmplitude(0.15f)) }
    repeat(5) { segments += segmenter.processChunk(chunkWithAmplitude(0.009f)) }
    // Continuous 5.0 s speech with a 200 ms soft breath dip at 4.6 s (past 4.5 s softSplitChunks)
    repeat(46) { segments += segmenter.processChunk(chunkWithAmplitude(0.15f)) }
    repeat(2) { segments += segmenter.processChunk(chunkWithAmplitude(0.012f)) }
    repeat(15) { segments += segmenter.processChunk(chunkWithAmplitude(0.15f)) }
    segments += segmenter.flush()

    assertEquals(3, segments.size)
    assertTrue(segments.all { (it.endMs - it.startMs) <= 5_500L })
  }

  @Test
  fun subtitleSplitterBreaksMultiSentenceAndLongClausesIntoTimedCues() {
    // 1. Multi-sentence English with abbreviations/decimals preserved.
    val multi =
      SubtitleSegmentSplitter.splitToSubtitleSegments(
        startMs = 0L,
        endMs = 9_000L,
        text = "Dr. Smith checked v1.0 today. It cost $3.50 in the U.S. Wait... really? Yes, let's go!",
        startingIndex = 0,
      )
    assertEquals(3, multi.size)
    assertEquals("Dr. Smith checked v1.0 today.", multi[0].originalText)
    assertEquals("It cost $3.50 in the U.S. Wait... really?", multi[1].originalText)
    assertEquals("Yes, let's go!", multi[2].originalText)
    assertEquals(0L, multi.first().startMs)
    assertEquals(9_000L, multi.last().endMs)
    assertEquals(multi[0].endMs, multi[1].startMs)
    assertEquals(multi[1].endMs, multi[2].startMs)

    // 2. Multi-sentence CJK without spaces.
    val cjkMulti =
      SubtitleSegmentSplitter.splitToSubtitleSegments(
        startMs = 1_000L,
        endMs = 7_000L,
        text = "大家好！欢迎来到我的频道。今天我们来聊聊离线字幕。",
        startingIndex = 5,
      )
    assertEquals(3, cjkMulti.size)
    assertEquals(5, cjkMulti[0].index)
    assertEquals(6, cjkMulti[1].index)
    assertEquals(7, cjkMulti[2].index)
    assertEquals("大家好！", cjkMulti[0].originalText)
    assertEquals("欢迎来到我的频道。", cjkMulti[1].originalText)
    assertEquals("今天我们来聊聊离线字幕。", cjkMulti[2].originalText)

    // 3. Single long comma-separated / unpunctuated sentence splits into balanced cues.
    val longSentence =
      SubtitleSegmentSplitter.splitToSubtitleSegments(
        startMs = 0L,
        endMs = 6_000L,
        text =
          "First we decode the audio stream in small chunks, then we detect natural pauses, and finally we translate each subtitle cue.",
      )
    assertTrue("Expected >= 2 subtitle cues, got ${longSentence.size}", longSentence.size >= 2)
    assertTrue(longSentence.all { it.originalText.length <= 84 })
    assertEquals(0L, longSentence.first().startMs)
    assertEquals(6_000L, longSentence.last().endMs)

    // 4. Unpunctuated speech splits evenly at word boundaries.
    val unpunctuated =
      SubtitleSegmentSplitter.splitToSubtitleSegments(
        startMs = 0L,
        endMs = 5_000L,
        text =
          "today we are going to walk through how to build responsive video subtitles completely offline on android",
      )
    assertEquals(2, unpunctuated.size)
    assertTrue(unpunctuated.all { it.originalText.length <= 72 })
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

  @Test
  fun resolveActiveSubtitleSegmentIncludesPostSegmentHangoverAndHandlesGaps() {
    val segments =
      listOf(
        TranscriptSegment(
          id = "seg-1",
          index = 0,
          startMs = 0L,
          endMs = 2_500L,
          originalText = "How'd you say hippo in Chinese?",
          translatedText = "用中文怎么说河马？",
        ),
        TranscriptSegment(
          id = "seg-2",
          index = 1,
          startMs = 3_500L,
          endMs = 6_000L,
          originalText = "River horse.",
          translatedText = "河马。",
        ),
      )

    assertEquals("seg-1", resolveActiveSubtitleSegment(1_200L, segments)?.id)
    assertEquals("seg-1", resolveActiveSubtitleSegment(2_850L, segments)?.id)
    assertNull(resolveActiveSubtitleSegment(3_100L, segments))
    assertEquals("seg-2", resolveActiveSubtitleSegment(4_000L, segments)?.id)
  }

  @Test
  fun resolveFullscreenSubtitleLinesRespectsAllVisibilityModes() {
    val segment =
      TranscriptSegment(
        id = "seg-1",
        index = 0,
        startMs = 0L,
        endMs = 2_000L,
        originalText = "  Makes a bit more sense.  ",
        translatedText = "  这样就更合理了。  ",
      )

    val both =
      resolveFullscreenSubtitleLines(
        segment,
        FullscreenSubtitleSettings(visibility = FullscreenSubtitleVisibility.BOTH),
      )
    assertEquals("Makes a bit more sense.", both.originalLine)
    assertEquals("这样就更合理了。", both.translatedLine)

    val origOnly =
      resolveFullscreenSubtitleLines(
        segment,
        FullscreenSubtitleSettings(visibility = FullscreenSubtitleVisibility.ORIGINAL_ONLY),
      )
    assertEquals("Makes a bit more sense.", origOnly.originalLine)
    assertEquals("", origOnly.translatedLine)

    val transOnly =
      resolveFullscreenSubtitleLines(
        segment,
        FullscreenSubtitleSettings(visibility = FullscreenSubtitleVisibility.TRANSLATED_ONLY),
      )
    assertEquals("", transOnly.originalLine)
    assertEquals("这样就更合理了。", transOnly.translatedLine)

    val hidden =
      resolveFullscreenSubtitleLines(
        segment,
        FullscreenSubtitleSettings(visibility = FullscreenSubtitleVisibility.HIDDEN),
      )
    assertTrue(hidden.isEmpty)
  }

  @Test
  fun splitterAndWordAlignerPreserveWordTimingsAndSnapCueBoundaries() {
    val fullText = "Hello world today. River horse!"
    val asrWords =
      listOf(
        AsrWordTimestamp("Hello", startMs = 200L, endMs = 520L),
        AsrWordTimestamp("world", startMs = 520L, endMs = 880L),
        AsrWordTimestamp("today", startMs = 880L, endMs = 1_300L),
        AsrWordTimestamp("River", startMs = 2_400L, endMs = 2_800L),
        AsrWordTimestamp("horse", startMs = 2_800L, endMs = 3_300L),
      )

    val cues =
      SubtitleSegmentSplitter.splitToSubtitleSegments(
        startMs = 10_000L,
        endMs = 14_000L,
        text = fullText,
        startingIndex = 5,
        asrWordTimings = asrWords,
      )

    assertEquals(2, cues.size)
    assertEquals(5, cues[0].index)
    assertEquals("Hello world today.", cues[0].originalText)
    assertEquals("River horse!", cues[1].originalText)

    // Cue 1 should begin right when "River" starts in global media timeline (10_000 + 2_400 = 12_400).
    assertEquals(10_000L, cues[0].startMs)
    assertEquals(12_400L, cues[0].endMs)
    assertEquals(12_400L, cues[1].startMs)
    assertEquals(14_000L, cues[1].endMs)

    assertEquals(3, cues[0].safeWordTimings.size)
    assertEquals(2, cues[1].safeWordTimings.size)
    assertEquals("Hello", cues[0].originalText.substring(cues[0].safeWordTimings[0].startChar, cues[0].safeWordTimings[0].endCharExclusive))
    assertEquals(10_200L, cues[0].safeWordTimings[0].startMs)
    assertEquals("River", cues[1].originalText.substring(cues[1].safeWordTimings[0].startChar, cues[1].safeWordTimings[0].endCharExclusive))
    assertEquals("horse", cues[1].originalText.substring(cues[1].safeWordTimings[1].startChar, cues[1].safeWordTimings[1].endCharExclusive))
    assertEquals(12_800L, cues[1].safeWordTimings[1].startMs)

    // Active word resolution across playback positions and fullscreen subtitle modes
    val activeHello = resolveActiveWordTiming(posMs = 10_220L, segment = cues[0])
    assertEquals(0, activeHello?.startChar)
    val activeHorseLookahead = resolveActiveWordTiming(posMs = 12_770L, segment = cues[1], lookaheadMs = 45L)
    assertEquals("horse", cues[1].originalText.substring(activeHorseLookahead!!.startChar, activeHorseLookahead.endCharExclusive))
    assertNull(resolveActiveWordTiming(posMs = 13_700L, segment = cues[1]))

    val withSub = cues[1].copy(translatedText = "河马！")
    val fsBoth =
      resolveFullscreenSubtitleLines(
        segment = withSub,
        settings = FullscreenSubtitleSettings(visibility = FullscreenSubtitleVisibility.BOTH),
        posMs = 12_450L,
      )
    val activeFsWord = fsBoth.activeOriginalWord!!
    assertEquals("River", fsBoth.originalLine.substring(activeFsWord.startChar, activeFsWord.endCharExclusive))

    val fsTransOnly =
      resolveFullscreenSubtitleLines(
        segment = withSub,
        settings = FullscreenSubtitleSettings(visibility = FullscreenSubtitleVisibility.TRANSLATED_ONLY),
        posMs = 12_450L,
      )
    assertNull(fsTransOnly.activeOriginalWord)
  }

  @Test
  fun legacyGsonSegmentWithoutWordTimingsDeserializesSafely() {
    val legacyJson =
      """{"id":"s1","index":0,"startMs":100,"endMs":900,"originalText":"Hello world"}"""
    val seg = Gson().fromJson(legacyJson, TranscriptSegment::class.java)
    assertTrue(seg.safeWordTimings.isEmpty())
    assertNull(resolveActiveWordTiming(posMs = 400L, segment = seg))
  }

  @Test
  fun fitVideoFrameRectAndMetricsPreserveAspectRatioBetweenPreviewAndExport() {
    val portraitFrame =
      computeFitVideoFrameRect(
        containerWidthPx = 1080f,
        containerHeightPx = 2400f,
        videoAspectRatio = 16f / 9f,
      )
    assertEquals(0f, portraitFrame.leftPx, 0.1f)
    assertEquals(1080f, portraitFrame.widthPx, 0.1f)
    assertEquals(607.5f, portraitFrame.heightPx, 0.5f)
    assertEquals((2400f - 607.5f) * 0.5f, portraitFrame.topPx, 0.5f)

    val landscapeFrame =
      computeFitVideoFrameRect(
        containerWidthPx = 2400f,
        containerHeightPx = 1080f,
        videoAspectRatio = 9f / 16f,
      )
    assertEquals(0f, landscapeFrame.topPx, 0.1f)
    assertEquals(1080f, landscapeFrame.heightPx, 0.1f)
    assertEquals(607.5f, landscapeFrame.widthPx, 0.5f)
    assertEquals((2400f - 607.5f) * 0.5f, landscapeFrame.leftPx, 0.5f)

    val customSettings =
      FullscreenSubtitleSettings(
        normalizedWidthFraction = 0.64f,
        textScaleFactor = 1.25f,
      )
    val previewMetrics = computeSubtitleRenderMetrics(portraitFrame, customSettings)
    val exportFrame = VideoFrameRect(leftPx = 0f, topPx = 0f, widthPx = 1920f, heightPx = 1080f)
    val exportMetrics = computeSubtitleRenderMetrics(exportFrame, customSettings)
    assertEquals(
      previewMetrics.boxWidthPx / previewMetrics.originalFontPx,
      exportMetrics.boxWidthPx / exportMetrics.originalFontPx,
      0.001f,
    )
  }

  @Test
  fun subtitleDragPinchAndCornerResizeClampInsideVideoFrame() {
    val frame = VideoFrameRect(leftPx = 0f, topPx = 300f, widthPx = 1000f, heightPx = 562.5f)
    val defaults = FullscreenSubtitleSettings()
    assertTrue(!defaults.hasCustomLayout)

    val boxH = 80f
    val topLeftDragged =
      applySubtitleDragPan(
        settings = defaults.copy(normalizedWidthFraction = 0.5f),
        frame = frame,
        boxWidthPx = 500f,
        boxHeightPx = boxH,
        panX = -5_000f,
        panY = -5_000f,
      )
    assertTrue(topLeftDragged.hasCustomLayout)
    val tlPos = computeSubtitleBoxPosition(frame, topLeftDragged, boxWidthPx = 500f, boxHeightPx = boxH)
    assertEquals(frame.leftPx, tlPos.leftPx, 0.5f)
    assertEquals(frame.topPx, tlPos.topPx, 0.5f)

    val bottomRightDragged =
      applySubtitleDragPan(
        settings = topLeftDragged,
        frame = frame,
        boxWidthPx = 500f,
        boxHeightPx = boxH,
        panX = 5_000f,
        panY = 5_000f,
      )
    val brPos =
      computeSubtitleBoxPosition(frame, bottomRightDragged, boxWidthPx = 500f, boxHeightPx = boxH)
    assertEquals(frame.rightPx - 500f, brPos.leftPx, 0.5f)
    assertEquals(frame.bottomPx - boxH, brPos.topPx, 0.5f)

    val pinchedMax =
      applySubtitlePinchZoom(
        settings = defaults,
        frame = frame,
        boxHeightPx = boxH,
        zoomFactor = 10f,
      )
    assertEquals(MAX_SUBTITLE_WIDTH_FRACTION, pinchedMax.normalizedWidthFraction, 0.001f)
    assertEquals(MAX_SUBTITLE_TEXT_SCALE, pinchedMax.textScaleFactor, 0.001f)

    val cornerWideOnly =
      applySubtitleCornerDrag(
        settings = defaults.copy(normalizedWidthFraction = 0.5f, textScaleFactor = 1.0f),
        frame = frame,
        currentBoxHeightPx = boxH,
        deltaX = 80f,
        deltaY = 0f,
      )
    assertEquals(0.66f, cornerWideOnly.normalizedWidthFraction, 0.001f)
    assertEquals(1.0f, cornerWideOnly.textScaleFactor, 0.001f)

    val cornerDiagGrow =
      applySubtitleCornerDrag(
        settings = cornerWideOnly,
        frame = frame,
        currentBoxHeightPx = boxH,
        deltaX = 40f,
        deltaY = 20f,
      )
    assertTrue(cornerDiagGrow.normalizedWidthFraction > cornerWideOnly.normalizedWidthFraction)
    assertTrue(cornerDiagGrow.textScaleFactor > cornerWideOnly.textScaleFactor)
  }

  @Test
  fun subtitledVideoDisplayNameSanitizesSourceName() {
    val name = buildSubtitledVideoDisplayName("Interview Clip (2026).mov", timestampMs = 123_456L)
    assertTrue(name.startsWith("Interview_Clip_2026_subtitled_"))
    assertTrue(name.endsWith(".mp4"))

    val fallback = buildSubtitledVideoDisplayName("   ", timestampMs = 98_765L)
    assertTrue(fallback.startsWith("video_"))
    assertTrue(fallback.endsWith(".mp4"))
  }
}
