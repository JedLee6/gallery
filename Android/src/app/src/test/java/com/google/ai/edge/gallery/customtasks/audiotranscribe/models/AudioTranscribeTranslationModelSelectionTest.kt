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

import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.Category
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.data.Task
import com.google.ai.edge.gallery.ui.modelmanager.ModelManagerUiState
import com.google.ai.edge.gallery.ui.modelmanager.candidatesFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTranscribeTranslationModelSelectionTest {

  @Test
  fun sectionsRequireAsrModelAndKeepMainAiModelOptional() {
    val llmModel =
      Model(name = "Gemma-4-E2B-it", modelId = "gemma_4_e2b", declaredModelType = ModelType.TASK)
    val parakeetAsr =
      Model(name = "Parakeet TDT 0.6B ASR", modelId = "parakeet_asr", declaredModelType = ModelType.ASR)

    val task =
      Task(
        id = BuiltInTaskId.LLM_AUDIO_TRANSCRIBE_TRANSLATION,
        label = "Transcribe & Translation",
        category = Category.LLM,
        description = "Transcribe and optionally translate long audio files.",
        models = mutableListOf(llmModel),
      )
    val uiState =
      ModelManagerUiState(
        tasks = listOf(task),
        tasksByCategory = emptyMap(),
        modelDownloadStatus = emptyMap(),
        supplementaryModels = listOf(parakeetAsr),
      )

    val asrSection =
      AUDIO_TRANSCRIBE_MODEL_SELECTION_CONFIG.sections.first {
        it.id == AUDIO_TRANSCRIBE_ASR_MODEL_SECTION_ID
      }
    val mainSection =
      AUDIO_TRANSCRIBE_MODEL_SELECTION_CONFIG.sections.first {
        it.id == AUDIO_TRANSCRIBE_MAIN_MODEL_SECTION_ID
      }

    assertEquals(1, asrSection.requiredCount)
    assertEquals(0, mainSection.requiredCount)
    assertEquals(listOf(llmModel), candidatesFor(mainSection, task, uiState))
    val asrCandidates = candidatesFor(asrSection, task, uiState)
    assertTrue(asrCandidates.any { it.name == parakeetAsr.name })
    assertTrue(asrCandidates.all { it.modelType == ModelType.ASR })
  }
}
