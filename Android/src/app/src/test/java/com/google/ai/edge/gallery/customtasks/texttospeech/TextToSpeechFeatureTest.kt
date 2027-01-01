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

package com.google.ai.edge.gallery.customtasks.texttospeech

import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.MAX_AUDIO_PLAYBACK_SPEED
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.MIN_AUDIO_PLAYBACK_SPEED
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.formatPlaybackSpeed
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.normalizePlaybackSpeed
import com.google.ai.edge.gallery.customtasks.texttospeech.models.GeneratedSpeechAudio
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TEXT_TO_SPEECH_TTS_MODEL_SECTION_ID
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TextToSpeechHistoryEntry
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TextToSpeechSampleTexts
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TextToSpeechUiState
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TextToSpeechWordAligner
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TimedWordSpan
import com.google.ai.edge.gallery.customtasks.texttospeech.models.isTextToSpeechModel
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.data.TtsProfile
import com.google.ai.edge.gallery.services.tts.PlatformWordRange
import com.google.ai.edge.gallery.services.tts.TtsWavFileHelper
import com.google.ai.edge.gallery.services.tts.TtsWordTimestamp
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.BreakIterator
import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TextToSpeechFeatureTest {

  @get:Rule val tempDir = TemporaryFolder()

  @Test
  fun modelFilter_acceptsOnlyTtsModels() {
    val ttsModel =
      Model(
        name = "Kokoro 82M (TTS)",
        ttsProfile = TtsProfile(engineModelId = "mediapipe_kokoro_82m"),
        declaredModelType = ModelType.TTS,
      )
    val asrModel = Model(name = "Parakeet", declaredModelType = ModelType.ASR)
    val llmModel = Model(name = "Gemma 4", declaredModelType = ModelType.TASK)

    assertTrue(isTextToSpeechModel(ttsModel))
    assertFalse(isTextToSpeechModel(asrModel))
    assertFalse(isTextToSpeechModel(llmModel))
    assertEquals(
      TEXT_TO_SPEECH_TTS_MODEL_SECTION_ID,
      com.google.ai.edge.gallery.customtasks.texttospeech.models.TEXT_TO_SPEECH_MODEL_SELECTION_CONFIG
        .sections
        .single()
        .id,
    )
  }

  @Test
  fun alignFromEngineTimestamps_tracksForwardAndBackwardScrubbing() {
    val text = "Hello world, this is on-device speech."
    // 24 kHz frame timestamps: "Hello" (0..0.5s), "world" (0.5..1.0s), "this" (1.0..1.4s),
    // "is" (1.4..1.7s), "on-device" (1.7..2.3s), "speech" (2.3..3.0s).
    val engineTimestamps =
      listOf(
        TtsWordTimestamp("Hello", startFrame = 0L, endFrame = 12_000L),
        TtsWordTimestamp("world", startFrame = 12_000L, endFrame = 24_000L),
        TtsWordTimestamp("this", startFrame = 24_000L, endFrame = 33_600L),
        TtsWordTimestamp("is", startFrame = 33_600L, endFrame = 40_800L),
        TtsWordTimestamp("on", startFrame = 40_800L, endFrame = 45_600L),
        TtsWordTimestamp("device", startFrame = 45_600L, endFrame = 55_200L),
        TtsWordTimestamp("speech", startFrame = 55_200L, endFrame = 72_000L),
      )

    val spans =
      TextToSpeechWordAligner.alignFromEngineTimestamps(
        text = text,
        wordTimestamps = engineTimestamps,
        sampleRateHz = 24_000,
        totalDurationMs = 3_000L,
      )

    assertEquals(6, spans.size)
    assertEquals("Hello", text.substring(spans[0].charRange))
    assertEquals("world", text.substring(spans[1].charRange))
    assertEquals("speech", text.substring(spans.last().charRange))

    // Drag forward to 2,450ms -> "speech", then drag backward to 600ms -> "world" (no monotonic lock).
    val forward =
      TextToSpeechWordAligner.findActiveWordSpan(
        spans = spans,
        positionMs = 2_450L,
        durationMs = 3_000L,
        isActiveOrScrubbing = true,
      )
    assertNotNull(forward)
    assertEquals("speech", text.substring(forward!!.charRange))

    val backward =
      TextToSpeechWordAligner.findActiveWordSpan(
        spans = spans,
        positionMs = 600L,
        durationMs = 3_000L,
        isActiveOrScrubbing = true,
      )
    assertNotNull(backward)
    assertEquals("world", text.substring(backward!!.charRange))

    // Inactive at position 0 highlights nothing.
    val idle =
      TextToSpeechWordAligner.findActiveWordSpan(
        spans = spans,
        positionMs = 0L,
        durationMs = 3_000L,
        isActiveOrScrubbing = false,
      )
    assertNull(idle)
  }

  @Test
  fun alignFromPlatformRanges_fallsBackGracefullyWhenFramesAreMissing() {
    val text = "Testing system fallback timing!"
    val zeroFrameRanges =
      listOf(
        PlatformWordRange(0..6, frame = 0),
        PlatformWordRange(8..13, frame = 0),
        PlatformWordRange(15..22, frame = 0),
      )

    val spans =
      TextToSpeechWordAligner.alignFromPlatformRanges(
        text = text,
        ranges = zeroFrameRanges,
        sampleRateHz = 22_050,
        totalDurationMs = 2_000L,
      )

    assertEquals(4, spans.size)
    assertEquals(0L, spans.first().startMs)
    assertEquals(2_000L, spans.last().endMs)
    assertTrue(spans.zipWithNext().all { (a, b) -> a.endMs == b.startMs && a.startMs < a.endMs })
  }

  @Test
  fun tokenizeDisplayWords_handlesCjkAndMixedText() {
    val text = "你好AI语音"
    val tokens = TextToSpeechWordAligner.tokenizeDisplayWords(text)
    assertEquals(listOf("你", "好", "AI", "语", "音"), tokens.map { it.rawToken })
  }

  @Test
  fun uiState_scrubPositionDrivesActiveWordImmediately() {
    val text = "First second third"
    val spans =
      listOf(
        TimedWordSpan(0..4, 0L, 1_000L),
        TimedWordSpan(6..11, 1_000L, 2_000L),
        TimedWordSpan(13..17, 2_000L, 3_000L),
      )
    val state =
      TextToSpeechUiState(
        generatedAudio =
          GeneratedSpeechAudio(
            wavFilePath = "/tmp/test.wav",
            suggestedFileName = "test.wav",
            sourceText = text,
            durationMs = 3_000L,
            sampleRateHz = 24_000,
            modelDisplayName = "Kokoro 82M",
            languageTag = "en-US",
            voiceLabel = "Heart",
            wordSpans = spans,
          ),
        isPlaying = false,
        currentPositionMs = 200L,
        isScrubbing = true,
        scrubPositionMs = 2_250L,
      )

    assertEquals(2_250L, state.displayPositionMs)
    val highlighted = state.activeWordSpan
    assertNotNull(highlighted)
    assertEquals("third", text.substring(highlighted!!.charRange))
  }

  @Test
  fun wavHelper_writeReadAndConcatenateRoundTripsAccurately() {
    // 2400 frames = 100 ms at 24 kHz mono 16-bit PCM.
    val sampleCount = 2400
    val pcmBytes = ByteArray(sampleCount * 2)
    val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until sampleCount) {
      bb.putShort(((i % 100) * 200).toShort())
    }

    val file1 = File(tempDir.root, "part1.wav")
    val file2 = File(tempDir.root, "part2.wav")
    val combined = File(tempDir.root, "combined.wav")
    TtsWavFileHelper.writePcm16MonoWav(file1, pcmBytes, sampleRateHz = 24_000)
    TtsWavFileHelper.writePcm16MonoWav(file2, pcmBytes, sampleRateHz = 24_000)

    val info1 = TtsWavFileHelper.readWavInfo(file1)
    assertNotNull(info1)
    assertEquals(24_000, info1!!.sampleRateHz)
    assertEquals(sampleCount, info1.samples.size)
    assertEquals(100L, info1.durationMs)

    val combinedRate = TtsWavFileHelper.concatenateWavFiles(listOf(file1, file2), combined)
    assertEquals(24_000, combinedRate)
    val combinedInfo = TtsWavFileHelper.readWavInfo(combined)
    assertNotNull(combinedInfo)
    assertEquals(sampleCount * 2, combinedInfo!!.samples.size)
    assertEquals(200L, combinedInfo.durationMs)
  }

  @Test
  fun historyEntry_highlightsMatchingWordDuringInlineReplay() {
    val text = "Alpha beta gamma"
    val spans =
      listOf(
        TimedWordSpan(0..4, 0L, 500L),
        TimedWordSpan(6..9, 500L, 1_000L),
        TimedWordSpan(11..15, 1_000L, 1_500L),
      )
    val activeEntry =
      TextToSpeechHistoryEntry(
        id = "hist-1",
        createdAtMs = 1_700_000_000_000L,
        sourceText = text,
        wavFilePath = "/tmp/hist-1.wav",
        suggestedFileName = "hist-1.wav",
        durationMs = 1_500L,
        sampleRateHz = 24_000,
        modelDisplayName = "Kokoro 82M (TTS)",
        languageTag = "en-US",
        voiceLabel = "Heart",
        wordSpans = spans,
      )
    val otherEntry = activeEntry.copy(id = "hist-2")

    val playingState =
      TextToSpeechUiState(
        historyEntries = listOf(activeEntry, otherEntry),
        replayingHistoryId = activeEntry.id,
        isHistoryPlaying = true,
        historyPlaybackPositionMs = 750L,
      )

    val activeSpan = playingState.activeWordSpanForHistory(activeEntry)
    assertNotNull(activeSpan)
    assertEquals("beta", text.substring(activeSpan!!.charRange))
    assertNull(playingState.activeWordSpanForHistory(otherEntry))

    val loadedAudio = activeEntry.toGeneratedSpeechAudio()
    assertEquals(activeEntry.wavFilePath, loadedAudio.wavFilePath)
    assertEquals(spans, loadedAudio.wordSpans)
  }

  @Test
  fun sampleTexts_has10ClassicSamplesInAllSupportedLanguagesAndRotatesRandomly() {
    val unspaced = setOf("zh", "cmn", "yue", "ja", "th")
    val expectedLanguages =
      listOf(
        "ar-SA",
        "bg-BG",
        "cs-CZ",
        "da-DK",
        "de-DE",
        "el-GR",
        "en-GB",
        "en-US",
        "es-ES",
        "es-US",
        "et-EE",
        "fi-FI",
        "fr-CA",
        "fr-FR",
        "he-IL",
        "hi-IN",
        "hr-HR",
        "hu-HU",
        "id-ID",
        "it-IT",
        "ja-JP",
        "ko-KR",
        "lt-LT",
        "lv-LV",
        "ms-MY",
        "nb-NO",
        "no-NO",
        "nl-NL",
        "pl-PL",
        "pt-BR",
        "pt-PT",
        "ro-RO",
        "ru-RU",
        "sk-SK",
        "sl-SI",
        "sv-SE",
        "th-TH",
        "tr-TR",
        "uk-UA",
        "vi-VN",
        "yue-HK",
        "zh-CN",
        "cmn-CN",
      )

    expectedLanguages.forEach { tag ->
      val samples = TextToSpeechSampleTexts.samplesForLanguage(tag)
      assertEquals("Expected 10 samples for $tag", 10, samples.size)
      assertEquals("Expected 10 unique samples for $tag", 10, samples.distinct().size)

      val subtag = tag.substringBefore('-').lowercase(Locale.ROOT)
      samples.forEachIndexed { idx, sample ->
        if (subtag in unspaced) {
          val nonPunctChars = sample.count { Character.isLetterOrDigit(it) }
          assertTrue(
            "Expected CJK/Thai sample [$tag #$idx] to have natural 15-50 word length (chars=$nonPunctChars)",
            nonPunctChars in 35..210,
          )
        } else {
          val wordCount = sample.trim().split(Regex("\\s+")).size
          assertTrue(
            "Expected wordCount in 15..50 for [$tag #$idx], got $wordCount",
            wordCount in 15..50,
          )
        }
      }
    }

    // Verify Thailand Thai BreakIterator detects genuine multi-word count in range.
    val thSamples = TextToSpeechSampleTexts.samplesForLanguage("th-TH")
    thSamples.forEach { thText ->
      val bi = BreakIterator.getWordInstance(Locale.forLanguageTag("th-TH"))
      bi.setText(thText)
      var start = bi.first()
      var end = bi.next()
      var thWords = 0
      while (end != BreakIterator.DONE) {
        val seg = thText.substring(start, end)
        if (seg.any { Character.isLetterOrDigit(it) }) thWords++
        start = end
        end = bi.next()
      }
      assertTrue("Thai BreakIterator word count $thWords should be 15..55", thWords in 15..55)
    }

    val first = TextToSpeechSampleTexts.randomSampleForLanguage("en-US", random = Random(42))
    val second =
      TextToSpeechSampleTexts.randomSampleForLanguage(
        languageCode = "en-US",
        excluding = first,
        random = Random(42),
      )
    assertNotEquals(first, second)

    // Unknown locale falls back gracefully to English samples.
    val fallbackSamples = TextToSpeechSampleTexts.samplesForLanguage("xx-ZZ")
    assertEquals(TextToSpeechSampleTexts.samplesForLanguage("en-US"), fallbackSamples)
  }

  @Test
  fun playbackSpeed_supportsFull020To300RangeAndFormatsCleanly() {
    assertEquals(0.2f, MIN_AUDIO_PLAYBACK_SPEED, 0.0001f)
    assertEquals(3.0f, MAX_AUDIO_PLAYBACK_SPEED, 0.0001f)
    assertEquals(0.2f, normalizePlaybackSpeed(0.05f), 0.0001f)
    assertEquals(3.0f, normalizePlaybackSpeed(4.5f), 0.0001f)
    assertEquals(1.35f, normalizePlaybackSpeed(1.37f), 0.0001f)
    assertEquals("0.2x", formatPlaybackSpeed(0.2f))
    assertEquals("1.0x", formatPlaybackSpeed(1.0f))
    assertEquals("1.35x", formatPlaybackSpeed(1.37f))
    assertEquals("3.0x", formatPlaybackSpeed(3.0f))
  }
}
