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

package com.google.ai.edge.gallery.customtasks.audiotranscribe

import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeHistorySession
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeTranslationUiState
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranslationPromptHelper
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleBackdropStyle
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleSettings
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtFormatter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SubtitledVideoExportResolution
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptExportFormat
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptWordEditorHelper
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptWordTiming
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.formatPlaybackSpeed
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.normalizePlaybackSpeed
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.resolveActiveWordTiming
import com.google.ai.edge.gallery.customtasks.audiotranscribe.services.AudioFileMetadata
import com.google.ai.edge.gallery.customtasks.audiotranscribe.services.computeNormalizedVideoAspectRatio
import com.google.ai.edge.gallery.data.AsrProfile
import com.google.ai.edge.gallery.data.BackendSpec
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.data.RuntimeType
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.services.asr.AsrModelRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTranscribeTranslationStateAndVideoTest {

  @After
  fun tearDown() {
    AsrModelRegistry.registerAllowlistModels(emptyList())
  }

  @Test
  fun audioFileMetadata_defaultsAreAudioSafe() {
    val meta = AudioFileMetadata(displayName = "sample.wav", durationMs = 12_000L)
    assertFalse(meta.isVideo)
    assertEquals(16f / 9f, meta.videoAspectRatio, 0.01f)
  }

  @Test
  fun uiState_defaultsContainVideoAndQuickSwitchFields() {
    val state = AudioTranscribeTranslationUiState()
    assertFalse(state.isVideoFile)
    assertEquals(16f / 9f, state.videoAspectRatio, 0.01f)
    assertTrue(state.quickSwitchForcingAsrModels.isEmpty())
    assertFalse(state.isReaderMode)
    assertEquals(TranscriptExportFormat.SRT, state.exportFormat)
    assertTrue(state.historySessions.isEmpty())
    assertFalse(state.isHistorySheetOpen)
    assertFalse(state.mediaPlaybackUnavailable)
  }

  @Test
  fun historySession_countsBlocksAndCharactersAccurately() {
    val session =
      AudioTranscribeHistorySession(
        sessionId = "s1",
        title = "First spoken block",
        startTimestampMs = 1_798_285_000_000L,
        audioUri = "content://media/audio/1",
        audioName = "meeting.m4a",
        fileDurationMs = 45_000L,
        isVideoFile = false,
        videoAspectRatio = 16f / 9f,
        segments =
          listOf(
            TranscriptSegment(
              id = "1",
              index = 0,
              startMs = 0L,
              endMs = 2000L,
              originalText = "  Hello  ",
              translatedText = "Hallo",
            ),
            TranscriptSegment(
              id = "2",
              index = 1,
              startMs = 2500L,
              endMs = 5000L,
              originalText = "world!",
              translatedText = "Welt!",
            ),
          ),
      )
    assertEquals(2, session.segmentCount)
    assertEquals(11, session.transcribedCharCount)
  }

  @Test
  fun computeNormalizedVideoAspectRatio_handlesRotationAndFallbacks() {
    assertEquals(16f / 9f, computeNormalizedVideoAspectRatio(1920, 1080, 0), 0.01f)
    assertEquals(16f / 9f, computeNormalizedVideoAspectRatio(1920, 1080, 180), 0.01f)
    // Phone portrait videos are commonly stored 1920x1080 with 90 or 270 degree rotation metadata.
    assertEquals(9f / 16f, computeNormalizedVideoAspectRatio(1920, 1080, 90), 0.01f)
    assertEquals(9f / 16f, computeNormalizedVideoAspectRatio(1920, 1080, 270), 0.01f)
    // Invalid dimensions fall back safely.
    assertEquals(16f / 9f, computeNormalizedVideoAspectRatio(0, 1080, 0), 0.01f)
    assertEquals(16f / 9f, computeNormalizedVideoAspectRatio(1920, -1, 90), 0.01f)
  }

  @Test
  fun asrModelRegistry_registerAllowlistModels_updatesReactiveFlow() {
    val nonAsr = Model(name = "Gemma Text")
    val granite =
      Model(
        name = "Granite Speech 5.0 2B ASR",
        modelId = "granite_speech_5_0_2b_asr",
        backendSpec = BackendSpec(runtimeType = RuntimeType.LITERT_LM),
        asrProfile = AsrProfile(languages = listOf("en-US", "de-DE")),
        declaredModelType = ModelType.ASR,
      )
    AsrModelRegistry.registerAllowlistModels(listOf(nonAsr, granite))
    assertEquals(listOf(granite), AsrModelRegistry.allowlistModelsFlow.value)
  }

  @Test
  fun exportFormatShareMimeType_usesBroadlySupportedMimeTypes() {
    assertEquals("text/plain", TranscriptExportFormat.TXT.shareMimeType)
    assertEquals("text/plain", TranscriptExportFormat.SRT.shareMimeType)
    assertEquals("text/csv", TranscriptExportFormat.CSV.shareMimeType)
    assertEquals("application/json", TranscriptExportFormat.JSON.shareMimeType)
  }

  @Test
  fun filePathsConfig_exposesSrtExportsCacheDirectory() {
    val pathsFile =
      listOf(
        java.io.File("src/main/res/xml/file_paths.xml"),
        java.io.File("app/src/main/res/xml/file_paths.xml"),
        java.io.File("Android/src/app/src/main/res/xml/file_paths.xml"),
      ).first { it.isFile }
    val xml = pathsFile.readText(Charsets.UTF_8)
    assertTrue("file_paths.xml must declare srt_exports/ for FileProvider sharing", xml.contains("srt_exports/"))
  }

  @Test
  fun playbackSpeedHelpers_clampRoundAndFormatAcrossRange() {
    assertEquals(1.0f, AudioTranscribeTranslationUiState().playbackSpeed, 0.001f)
    assertEquals(0.2f, normalizePlaybackSpeed(0.05f), 0.001f)
    assertEquals(0.2f, normalizePlaybackSpeed(0.2f), 0.001f)
    assertEquals(3.0f, normalizePlaybackSpeed(4.5f), 0.001f)
    assertEquals(1.25f, normalizePlaybackSpeed(1.24f), 0.001f)
    assertEquals(1.0f, normalizePlaybackSpeed(Float.NaN), 0.001f)

    assertEquals("0.2x", formatPlaybackSpeed(0.2f))
    assertEquals("1.0x", formatPlaybackSpeed(1.0f))
    assertEquals("1.25x", formatPlaybackSpeed(1.25f))
    assertEquals("3.0x", formatPlaybackSpeed(3.0f))
  }

  @Test
  fun wordTimestampFormatting_includesSubsecondPrecision() {
    assertEquals("00:00.00", SrtFormatter.formatWordTimestampMs(0L))
    assertEquals("00:12.45", SrtFormatter.formatWordTimestampMs(12_450L))
    assertEquals("1:02:03.4", SrtFormatter.formatWordTimestampMs(3_723_450L))
  }

  @Test
  fun wordEditorHelper_editsIndividualWordsDeletesHolesAndSplitsMultiWordTokens() {
    val segment =
      TranscriptSegment(
        id = "seg-1",
        index = 0,
        startMs = 1_000L,
        endMs = 3_000L,
        originalText = "Hello um, alot.",
        wordTimings =
          listOf(
            TranscriptWordTiming(startChar = 0, endCharExclusive = 5, startMs = 1_000L, endMs = 1_500L),
            TranscriptWordTiming(startChar = 6, endCharExclusive = 8, startMs = 1_600L, endMs = 1_800L),
            TranscriptWordTiming(startChar = 10, endCharExclusive = 14, startMs = 2_000L, endMs = 2_900L),
          ),
      )

    val draft = TranscriptWordEditorHelper.extractDraft(segment)
    assertEquals(listOf("Hello", "um", "alot"), draft.slots.map { it.originalWord })
    assertEquals(".", draft.trailingText)

    // Edit slot 0 ("Hello" -> "Hi"), delete hallucinated slot 1 ("um" -> ""),
    // split slot 2 ("alot" -> "a lot").
    val editedSlots =
      listOf(
        draft.slots[0].copy(editedWord = "Hi"),
        draft.slots[1].copy(editedWord = ""),
        draft.slots[2].copy(editedWord = "a lot"),
      )
    val rebuilt = TranscriptWordEditorHelper.rebuildFromSlots(editedSlots, draft.trailingText)
    assertEquals("Hi, a lot.", rebuilt.originalText)
    assertEquals(
      listOf("Hi", "a", "lot"),
      rebuilt.wordTimings.map { rebuilt.originalText.substring(it.startChar, it.endCharExclusive) },
    )
    assertEquals(1_000L, rebuilt.wordTimings[0].startMs)
    assertEquals(1_500L, rebuilt.wordTimings[0].endMs)
    assertEquals(2_000L, rebuilt.wordTimings[1].startMs)
    assertTrue(rebuilt.wordTimings[1].endMs < rebuilt.wordTimings[2].endMs)
    assertEquals(2_900L, rebuilt.wordTimings[2].endMs)

    val updatedSegment = segment.copy(originalText = rebuilt.originalText, wordTimings = rebuilt.wordTimings)
    val active = resolveActiveWordTiming(posMs = 1_200L, segment = updatedSegment)
    assertEquals("Hi", rebuilt.originalText.substring(active!!.startChar, active.endCharExclusive))
  }

  @Test
  fun wordEditorHelper_freeTextEditRealignsMatchingWordTimestamps() {
    val segment =
      TranscriptSegment(
        id = "seg-2",
        index = 0,
        startMs = 2_000L,
        endMs = 4_000L,
        originalText = "Good morning team",
        wordTimings =
          listOf(
            TranscriptWordTiming(startChar = 0, endCharExclusive = 4, startMs = 2_000L, endMs = 2_400L),
            TranscriptWordTiming(startChar = 5, endCharExclusive = 12, startMs = 2_450L, endMs = 3_100L),
            TranscriptWordTiming(startChar = 13, endCharExclusive = 17, startMs = 3_150L, endMs = 3_900L),
          ),
      )

    val rebuilt = TranscriptWordEditorHelper.realignAfterFreeTextEdit(segment, "Good morning, friends!")
    assertEquals("Good morning, friends!", rebuilt.originalText)
    assertEquals(3, rebuilt.wordTimings.size)
    assertEquals("Good", rebuilt.originalText.substring(rebuilt.wordTimings[0].startChar, rebuilt.wordTimings[0].endCharExclusive))
    assertEquals(2_000L, rebuilt.wordTimings[0].startMs)
    assertEquals("morning", rebuilt.originalText.substring(rebuilt.wordTimings[1].startChar, rebuilt.wordTimings[1].endCharExclusive))
    assertEquals(2_450L, rebuilt.wordTimings[1].startMs)
  }

  @Test
  fun promptHelper_includesReadOnlyNeighborContextAndSanitizesLeakedTags() {
    val segments =
      listOf(
        TranscriptSegment(
          id = "1",
          index = 0,
          startMs = 0L,
          endMs = 1500L,
          originalText = "Dr. Vance checked the turbine.",
        ),
        TranscriptSegment(
          id = "2",
          index = 1,
          startMs = 1500L,
          endMs = 3000L,
          originalText = "Wait, what?",
        ),
        TranscriptSegment(
          id = "3",
          index = 2,
          startMs = 3000L,
          endMs = 4500L,
          originalText = "She found it cracked inside.",
        ),
      )

    val (prevCtx, nextCtx) = AudioTranslationPromptHelper.resolveNeighborContext(segments, index = 1)
    assertEquals("Dr. Vance checked the turbine.", prevCtx)
    assertEquals("She found it cracked inside.", nextCtx)

    val contextualPrompt =
      AudioTranslationPromptHelper.buildSegmentTranslationPrompt(
        text = segments[1].originalText,
        targetLanguage = Language.LANGUAGE_GERMAN,
        prevContext = prevCtx,
        nextContext = nextCtx,
      )
    assertTrue(contextualPrompt.contains("<prev_context>"))
    assertTrue(contextualPrompt.contains("Dr. Vance checked the turbine."))
    assertTrue(contextualPrompt.contains("<source_text>\nWait, what?\n</source_text>"))
    assertTrue(contextualPrompt.contains("<next_context>"))
    assertTrue(contextualPrompt.contains("She found it cracked inside."))
    assertTrue(contextualPrompt.contains("Do NOT translate"))

    val isolatedPrompt =
      AudioTranslationPromptHelper.buildSegmentTranslationPrompt(
        text = "Hello world",
        targetLanguage = Language.LANGUAGE_GERMAN,
      )
    assertFalse(isolatedPrompt.contains("<prev_context>"))
    assertFalse(isolatedPrompt.contains("<next_context>"))

    val cleaned =
      AudioTranslationPromptHelper.sanitizeOutput(
        rawOutput = "<prev_context>ignored</prev_context>\nMoment, was?",
        sourceText = "Wait, what?",
      )
    assertEquals("Moment, was?", cleaned)

    val (firstPrev, firstNext) = AudioTranslationPromptHelper.resolveNeighborContext(segments, index = 0)
    assertNull(firstPrev)
    assertEquals("Wait, what?", firstNext)
  }

  @Test
  fun subtitleSettingsAndUiState_defaultBackdropResolutionAndStreamingFields() {
    val state = AudioTranscribeTranslationUiState()
    assertTrue(state.streamingTranslationEnabled)

    val settings = FullscreenSubtitleSettings()
    assertEquals(FullscreenSubtitleBackdropStyle.DARK_PILL, settings.backdropStyle)
    assertEquals(SubtitledVideoExportResolution.ORIGINAL, settings.exportResolution)
    assertEquals(null, settings.exportResolution.maxShortEdgePx)
    assertEquals(720, SubtitledVideoExportResolution.FAST_720P.maxShortEdgePx)
  }
}
