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

package com.google.ai.edge.gallery.customtasks.livechat.models

import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.Category
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelDownloadInfo
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.data.Task
import com.google.ai.edge.gallery.data.TtsProfile
import com.google.ai.edge.gallery.services.tts.TtsModelIdentifier
import com.google.ai.edge.gallery.ui.modelmanager.ANDROID_SYSTEM_TTS_MODEL
import com.google.ai.edge.gallery.ui.modelmanager.ModelManagerUiState
import com.google.ai.edge.gallery.ui.modelmanager.candidatesFor
import com.google.ai.edge.gallery.ui.modelmanager.isBuiltInSystemTtsModel
import com.google.ai.edge.gallery.ui.modelmanager.isSavedTtsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveChatModelSelectionTest {

  @Test
  fun liveChatSections_separateMainAsrAndTtsModels() {
    val mainModel =
      Model(
        name = "Gemma-4-E2B-it",
        modelId = "gemma_4_e2b",
        declaredModelType = ModelType.TASK,
      )
    val importedMain =
      Model(
        name = "Imported-LLM",
        modelId = "imported_llm",
        declaredModelType = ModelType.TASK,
        downloadInfo = ModelDownloadInfo(imported = true),
      )
    val mlKitAsr =
      Model(
        name = "ML Kit ASR (Basic)",
        modelId = "mlkit_asr_basic",
        declaredModelType = ModelType.ASR,
      )
    val parakeetAsr =
      Model(
        name = "Parakeet TDT 0.6B ASR",
        modelId = "parakeet_asr",
        declaredModelType = ModelType.ASR,
      )
    val kokoroTts =
      Model(
        name = "Kokoro 82M (TTS)",
        modelId = "kokoro_82m",
        declaredModelType = ModelType.TTS,
        ttsProfile = TtsProfile(engineModelId = "kokoro_82m"),
      )
    val pocketTts =
      Model(
        name = "PocketTTS 100M (TTS)",
        modelId = "pocket_tts_100m",
        declaredModelType = ModelType.TTS,
        ttsProfile = TtsProfile(engineModelId = "pocket_tts_100m"),
      )
    val phononTts =
      Model(
        name = "Phonon 31M (TTS)",
        modelId = "phonon_31m",
        declaredModelType = ModelType.TTS,
        ttsProfile = TtsProfile(engineModelId = "phonon_31m"),
      )
    val trackingModel =
      Model(
        name = "HandLandmarker",
        modelId = "hand_landmarker",
        declaredModelType = ModelType.TRACKING,
      )

    val task =
      Task(
        id = BuiltInTaskId.LLM_LIVE_CHAT,
        label = "Live Chat",
        category = Category.LLM,
        description = "Live Chat",
        models = mutableListOf(mainModel, importedMain),
      )
    val uiState =
      ModelManagerUiState(
        tasks = listOf(task),
        tasksByCategory = emptyMap(),
        modelDownloadStatus = emptyMap(),
        supplementaryModels =
          listOf(kokoroTts, pocketTts, phononTts, mlKitAsr, parakeetAsr, trackingModel),
      )

    val mainSection =
      LIVE_CHAT_MODEL_SELECTION_CONFIG.sections.first { it.id == LIVE_CHAT_MAIN_MODEL_SECTION_ID }
    val asrSection =
      LIVE_CHAT_MODEL_SELECTION_CONFIG.sections.first { it.id == LIVE_CHAT_ASR_MODEL_SECTION_ID }
    val ttsSection =
      LIVE_CHAT_MODEL_SELECTION_CONFIG.sections.first { it.id == LIVE_CHAT_TTS_MODEL_SECTION_ID }

    assertEquals(listOf(mainModel), candidatesFor(mainSection, task, uiState))
    val asrCandidates = candidatesFor(asrSection, task, uiState)
    assertEquals(listOf(mlKitAsr, parakeetAsr), asrCandidates)
    assertTrue(asrCandidates.all { it.modelType == ModelType.ASR })

    val ttsCandidates =
      candidatesFor(
        ttsSection,
        task,
        uiState,
        hideSystemSpeechDefaults = LIVE_CHAT_MODEL_SELECTION_CONFIG.hideSystemSpeechDefaults,
      )
    assertEquals(listOf(ANDROID_SYSTEM_TTS_MODEL, kokoroTts, pocketTts, phononTts), ttsCandidates)
    assertTrue(ttsCandidates.all { it.modelType == ModelType.TTS })
    assertEquals("Android System (Built-in)", ANDROID_SYSTEM_TTS_MODEL.displayName)
    assertTrue(isBuiltInSystemTtsModel(ANDROID_SYSTEM_TTS_MODEL))

    val hiddenSystemTtsCandidates =
      candidatesFor(ttsSection, task, uiState, hideSystemSpeechDefaults = true)
    assertEquals(listOf(kokoroTts, pocketTts, phononTts), hiddenSystemTtsCandidates)
  }

  @Test
  fun isSavedTtsModel_matchesBuiltInAndroidSystemTtsOnlyForSystemEngineIds() {
    val kokoroTts =
      Model(
        name = "Kokoro 82M (TTS)",
        modelId = "kokoro_82m",
        declaredModelType = ModelType.TTS,
        ttsProfile = TtsProfile(engineModelId = "kokoro_82m"),
      )

    assertTrue(isSavedTtsModel(ANDROID_SYSTEM_TTS_MODEL, TtsModelIdentifier.ANDROID_NATIVE))
    assertTrue(isSavedTtsModel(ANDROID_SYSTEM_TTS_MODEL, TtsModelIdentifier.ANDROID_SYSTEM))
    assertFalse(isSavedTtsModel(ANDROID_SYSTEM_TTS_MODEL, "kokoro_82m"))
    assertFalse(isSavedTtsModel(kokoroTts, TtsModelIdentifier.ANDROID_NATIVE))
    assertTrue(isSavedTtsModel(kokoroTts, "kokoro_82m"))
  }
}
