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
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptExportFormat
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.services.AudioFileMetadata
import com.google.ai.edge.gallery.customtasks.audiotranscribe.services.computeNormalizedVideoAspectRatio
import com.google.ai.edge.gallery.data.AsrProfile
import com.google.ai.edge.gallery.data.BackendSpec
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.data.RuntimeType
import com.google.ai.edge.gallery.services.asr.AsrModelRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
