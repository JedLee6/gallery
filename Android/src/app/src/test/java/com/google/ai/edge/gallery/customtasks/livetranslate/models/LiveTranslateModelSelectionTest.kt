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

package com.google.ai.edge.gallery.customtasks.livetranslate.models

import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.Category
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.data.Task
import com.google.ai.edge.gallery.data.TtsProfile
import com.google.ai.edge.gallery.ui.modelmanager.ANDROID_SYSTEM_TTS_MODEL
import com.google.ai.edge.gallery.ui.modelmanager.ModelManagerUiState
import com.google.ai.edge.gallery.ui.modelmanager.candidatesFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTranslateModelSelectionTest {

  @Test
  fun liveTranslateSections_separateMainAsrAndTtsModels() {
    val mainModel =
      Model(name = "Gemma-4-E2B-it", modelId = "gemma_4_e2b", declaredModelType = ModelType.TASK)
    val parakeetAsr =
      Model(name = "Parakeet TDT 0.6B ASR", modelId = "parakeet_asr", declaredModelType = ModelType.ASR)
    val mlKitAsr =
      Model(name = "ML Kit ASR (Basic)", modelId = "mlkit_asr_basic", declaredModelType = ModelType.ASR)
    val kokoroTts =
      Model(
        name = "Kokoro 82M (TTS)",
        modelId = "kokoro_82m",
        declaredModelType = ModelType.TTS,
        ttsProfile = TtsProfile(engineModelId = "kokoro_82m"),
      )

    val task =
      Task(
        id = BuiltInTaskId.LLM_LIVE_TRANSLATE,
        label = "Live Translate",
        category = Category.LLM,
        description = "Live Translate",
        models = mutableListOf(mainModel),
      )
    val uiState =
      ModelManagerUiState(
        tasks = listOf(task),
        tasksByCategory = emptyMap(),
        modelDownloadStatus = emptyMap(),
        supplementaryModels = listOf(kokoroTts, parakeetAsr, mlKitAsr),
      )

    val mainSection =
      LIVE_TRANSLATE_MODEL_SELECTION_CONFIG.sections.first {
        it.id == LIVE_TRANSLATE_MAIN_MODEL_SECTION_ID
      }
    val asrSection =
      LIVE_TRANSLATE_MODEL_SELECTION_CONFIG.sections.first {
        it.id == LIVE_TRANSLATE_ASR_MODEL_SECTION_ID
      }
    val ttsSection =
      LIVE_TRANSLATE_MODEL_SELECTION_CONFIG.sections.first {
        it.id == LIVE_TRANSLATE_TTS_MODEL_SECTION_ID
      }

    assertEquals(listOf(mainModel), candidatesFor(mainSection, task, uiState))
    val asrCandidates = candidatesFor(asrSection, task, uiState)
    assertEquals(listOf(parakeetAsr, mlKitAsr), asrCandidates)
    assertTrue(asrCandidates.all { it.modelType == ModelType.ASR })

    val ttsCandidates =
      candidatesFor(
        ttsSection,
        task,
        uiState,
        hideSystemSpeechDefaults = LIVE_TRANSLATE_MODEL_SELECTION_CONFIG.hideSystemSpeechDefaults,
      )
    assertEquals(listOf(ANDROID_SYSTEM_TTS_MODEL, kokoroTts), ttsCandidates)
    assertTrue(ttsCandidates.all { it.modelType == ModelType.TTS })
  }
}
