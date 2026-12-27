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

package com.google.ai.edge.gallery.ui.modelmanager

import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AUDIO_TRANSCRIBE_ASR_MODEL_SECTION_ID
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AUDIO_TRANSCRIBE_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.livecaption.models.LIVE_CAPTION_ASR_MODEL_SECTION_ID
import com.google.ai.edge.gallery.customtasks.livecaption.models.LIVE_CAPTION_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.livechat.models.LIVE_CHAT_ASR_MODEL_SECTION_ID
import com.google.ai.edge.gallery.customtasks.livechat.models.LIVE_CHAT_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.livechat.models.LIVE_CHAT_TTS_MODEL_SECTION_ID
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LIVE_TRANSLATE_ASR_MODEL_SECTION_ID
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LIVE_TRANSLATE_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LIVE_TRANSLATE_TTS_MODEL_SECTION_ID
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TEXT_TO_SPEECH_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TEXT_TO_SPEECH_TTS_MODEL_SECTION_ID
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.XLT_ASR_MODEL_SECTION_ID
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.XLT_TTS_MODEL_SECTION_ID
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.XR_LANGUAGE_TEACHER_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.Category
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelDownloadStatus
import com.google.ai.edge.gallery.data.ModelDownloadStatusType
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.data.Task
import com.google.ai.edge.gallery.data.TtsProfile
import com.google.ai.edge.gallery.data.supplementary.SpeechModelState
import com.google.ai.edge.gallery.data.supplementary.SpeechUnavailabilityReason
import com.google.ai.edge.gallery.data.supplementary.UpdatableComponent
import com.google.ai.edge.gallery.services.asr.AsrModelIdentifier
import com.google.ai.edge.gallery.services.asr.AsrModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechModelVisibilityTest {

  private fun dummyTask(id: String) =
    Task(
      id = id,
      label = id,
      category = Category.LLM,
      description = id,
      models = mutableListOf(),
    )

  private val parakeet =
    Model(
      name = "Parakeet TDT 0.6B ASR",
      modelId = "litert-community/parakeet-tdt-0.6b-v3",
      declaredModelType = ModelType.ASR,
      visibleInLiveFeatures = true,
    )
  private val whisper =
    Model(
      name = "Whisper Large v3 Turbo (int4)",
      modelId = "litert-community/whisper-large-v3-turbo",
      declaredModelType = ModelType.ASR,
      visibleInLiveFeatures = false,
    )
  private val whisperV3Int8 =
    Model(
      name = "Whisper Large v3 (int8)",
      modelId = "litert-community/whisper-large-v3",
      declaredModelType = ModelType.ASR,
      visibleInLiveFeatures = false,
    )
  private val nemotron =
    Model(
      name = "Nemotron 3.5 Streaming 0.6B (LiteRT)",
      modelId = "litert-community/nemotron-3.5-asr-streaming-0.6b",
      declaredModelType = ModelType.ASR,
      visibleInLiveFeatures = true,
    )
  private val mlkitAdvanced =
    Model(
      name = AsrModelRegistry.MLKIT_ADVANCED_MODEL_NAME,
      modelId = AsrModelIdentifier.MLKIT_ADVANCED,
      declaredModelType = ModelType.ASR,
      visibleInLiveFeatures = false,
    )
  private val kokoro =
    Model(
      name = "Kokoro 82M (TTS)",
      modelId = "litert-community/Kokoro-82M",
      declaredModelType = ModelType.TTS,
      ttsProfile = TtsProfile(engineModelId = "mediapipe_kokoro_82m", languages = listOf("en-US", "zh-CN")),
      visibleInLiveFeatures = true,
    )
  private val qwenTts =
    Model(
      name = "Qwen3-TTS 0.6B (TTS)",
      modelId = "litert-community/Qwen3-TTS-12Hz-0.6B-Base",
      declaredModelType = ModelType.TTS,
      ttsProfile = TtsProfile(engineModelId = "qwen3_tts_0_6b", languages = listOf("en-US", "zh-CN")),
      visibleInLiveFeatures = false,
    )

  @Test
  fun liveFeatures_hideModelsMarkedInvisibleInLiveFeatures() {
    val uiState =
      ModelManagerUiState(
        tasks = emptyList(),
        tasksByCategory = emptyMap(),
        modelDownloadStatus = emptyMap(),
        supplementaryModels =
          listOf(parakeet, nemotron, whisper, whisperV3Int8, mlkitAdvanced, kokoro, qwenTts),
      )

    val liveChatAsr =
      candidatesFor(
        LIVE_CHAT_MODEL_SELECTION_CONFIG.sections.first { it.id == LIVE_CHAT_ASR_MODEL_SECTION_ID },
        dummyTask(BuiltInTaskId.LLM_LIVE_CHAT),
        uiState,
      )
    assertEquals(listOf(parakeet, nemotron), liveChatAsr)

    val liveTranslateAsr =
      candidatesFor(
        LIVE_TRANSLATE_MODEL_SELECTION_CONFIG.sections.first {
          it.id == LIVE_TRANSLATE_ASR_MODEL_SECTION_ID
        },
        dummyTask(BuiltInTaskId.LLM_LIVE_TRANSLATE),
        uiState,
      )
    assertEquals(listOf(parakeet, nemotron), liveTranslateAsr)

    val liveCaptionAsr =
      candidatesFor(
        LIVE_CAPTION_MODEL_SELECTION_CONFIG.sections.first {
          it.id == LIVE_CAPTION_ASR_MODEL_SECTION_ID
        },
        dummyTask(BuiltInTaskId.LLM_LIVE_CAPTION),
        uiState,
      )
    assertEquals(listOf(parakeet, nemotron), liveCaptionAsr)

    val xrAsr =
      candidatesFor(
        XR_LANGUAGE_TEACHER_MODEL_SELECTION_CONFIG.sections.first {
          it.id == XLT_ASR_MODEL_SECTION_ID
        },
        dummyTask(BuiltInTaskId.LLM_XR_LANGUAGE_TEACHER),
        uiState,
      )
    assertEquals(listOf(parakeet, nemotron), xrAsr)

    val liveChatTts =
      candidatesFor(
        LIVE_CHAT_MODEL_SELECTION_CONFIG.sections.first { it.id == LIVE_CHAT_TTS_MODEL_SECTION_ID },
        dummyTask(BuiltInTaskId.LLM_LIVE_CHAT),
        uiState,
      )
    assertEquals(listOf(ANDROID_SYSTEM_TTS_MODEL, kokoro), liveChatTts)

    val liveTranslateTts =
      candidatesFor(
        LIVE_TRANSLATE_MODEL_SELECTION_CONFIG.sections.first {
          it.id == LIVE_TRANSLATE_TTS_MODEL_SECTION_ID
        },
        dummyTask(BuiltInTaskId.LLM_LIVE_TRANSLATE),
        uiState,
      )
    assertEquals(listOf(ANDROID_SYSTEM_TTS_MODEL, kokoro), liveTranslateTts)

    val xrTts =
      candidatesFor(
        XR_LANGUAGE_TEACHER_MODEL_SELECTION_CONFIG.sections.first {
          it.id == XLT_TTS_MODEL_SECTION_ID
        },
        dummyTask(BuiltInTaskId.LLM_XR_LANGUAGE_TEACHER),
        uiState,
        hideSystemSpeechDefaults = true,
      )
    assertEquals(listOf(kokoro), xrTts)

    // Non-live features still show all ASR / TTS models.
    val transcribeAsr =
      candidatesFor(
        AUDIO_TRANSCRIBE_MODEL_SELECTION_CONFIG.sections.first {
          it.id == AUDIO_TRANSCRIBE_ASR_MODEL_SECTION_ID
        },
        dummyTask(BuiltInTaskId.LLM_AUDIO_TRANSCRIBE_TRANSLATION),
        uiState,
      )
    assertEquals(listOf(parakeet, nemotron, whisper, whisperV3Int8, mlkitAdvanced), transcribeAsr)

    val ttsFeatureModels =
      candidatesFor(
        TEXT_TO_SPEECH_MODEL_SELECTION_CONFIG.sections.first {
          it.id == TEXT_TO_SPEECH_TTS_MODEL_SECTION_ID
        },
        dummyTask(BuiltInTaskId.LLM_TEXT_TO_SPEECH),
        uiState,
      )
    assertEquals(listOf(ANDROID_SYSTEM_TTS_MODEL, kokoro, qwenTts), ttsFeatureModels)
  }

  @Test
  fun mlKitAsrAdvanced_hiddenWhenNotUsable() {
    val section =
      AUDIO_TRANSCRIBE_MODEL_SELECTION_CONFIG.sections.first {
        it.id == AUDIO_TRANSCRIBE_ASR_MODEL_SECTION_ID
      }
    val task = dummyTask(BuiltInTaskId.LLM_AUDIO_TRANSCRIBE_TRANSLATION)

    val readyUiState =
      ModelManagerUiState(
        tasks = emptyList(),
        tasksByCategory = emptyMap(),
        modelDownloadStatus = emptyMap(),
        supplementaryModels = listOf(parakeet, mlkitAdvanced),
        supplementaryModelStates = mapOf(mlkitAdvanced.name to SpeechModelState.Downloadable()),
      )
    assertEquals(listOf(parakeet, mlkitAdvanced), candidatesFor(section, task, readyUiState))

    val unusableStates =
      listOf(
        SpeechModelState.Unavailable(SpeechUnavailabilityReason.NOT_SERVED_RIGHT_NOW),
        SpeechModelState.NeedsUpdate(UpdatableComponent.AICORE, "https://example.com"),
        SpeechModelState.NeedsOptIn("https://example.com"),
        SpeechModelState.CheckFailed("error"),
      )
    for (unusable in unusableStates) {
      val hiddenUiState =
        readyUiState.copy(supplementaryModelStates = mapOf(mlkitAdvanced.name to unusable))
      assertEquals(listOf(parakeet), candidatesFor(section, task, hiddenUiState))
      assertNull(
        buildSupplementaryCard(
          model = mlkitAdvanced,
          state = unusable,
          languageStates = emptyMap(),
          languageCodes = emptyList(),
          installsLanguagesSeparately = false,
          defaultChoice = null,
          voices = emptyList(),
        )
      )
    }

    val unavailableDownloadUiState =
      readyUiState.copy(
        supplementaryModelStates = emptyMap(),
        modelDownloadStatus =
          mapOf(mlkitAdvanced.name to ModelDownloadStatus(ModelDownloadStatusType.UNAVAILABLE)),
      )
    assertEquals(listOf(parakeet), candidatesFor(section, task, unavailableDownloadUiState))
    assertFalse(
      isSpeechModelVisible(
        mlkitAdvanced,
        speechState = null,
        downloadStatus = ModelDownloadStatus(ModelDownloadStatusType.UNAVAILABLE),
      )
    )
    assertTrue(
      isSpeechModelVisible(
        mlkitAdvanced,
        speechState = SpeechModelState.Ready(),
        downloadStatus = ModelDownloadStatus(ModelDownloadStatusType.SUCCEEDED),
      )
    )
  }
}
