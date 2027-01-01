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

package com.google.ai.edge.gallery.customtasks.skydive.viewmodels

import androidx.lifecycle.ViewModel
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDiveUiState
import com.google.ai.edge.gallery.customtasks.skydive.services.SkyDiveSessionManager
import com.google.ai.edge.gallery.data.Model
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** Thin Hilt ViewModel bridging Compose [SkyDiveScreen] events to [SkyDiveSessionManager]. */
@HiltViewModel
class SkyDiveViewModel
@Inject
constructor(
  private val sessionManager: SkyDiveSessionManager,
) : ViewModel() {

  val uiState: StateFlow<SkyDiveUiState> = sessionManager.uiState

  fun registerHostContext(
    selectedModel: Model,
    availableAiModels: List<Model>,
    onInitializeAiModel: (Model) -> Unit,
  ) {
    sessionManager.registerHostContext(
      selectedModel = selectedModel,
      availableAiModels = availableAiModels,
      onInitializeAiModel = onInitializeAiModel,
    )
  }

  fun syncSelectedAiModelStatus(model: Model) = sessionManager.syncSelectedAiModelStatus(model)

  fun onSelectAiModel(model: Model) = sessionManager.selectAiModel(model)

  fun onAsrLanguageCodeSelected(languageCode: String) =
    sessionManager.onAsrLanguageCodeSelected(languageCode)

  fun refreshPermissions() = sessionManager.refreshPermissions()

  fun prepareAsrEngine() = sessionManager.prepareAsrEngine()

  fun dismissSpeechEngineError() = sessionManager.dismissSpeechEngineError()

  fun toggleVoiceCommand() = sessionManager.toggleVoiceCommand()

  fun updateCommandDraft(text: String) = sessionManager.updateCommandDraft(text)

  fun submitCommand(command: String) = sessionManager.submitCommand(command)

  fun stopExecution() = sessionManager.stopExecution()

  fun disableFloatingOverlay() = sessionManager.disableFloatingOverlay()

  fun stopScreenShare() = sessionManager.stopScreenShare()

  fun toggleVisualVision(enabled: Boolean) = sessionManager.toggleVisualVision(enabled)

  fun toggleAutoSendOnPause(enabled: Boolean) = sessionManager.toggleAutoSendOnPause(enabled)

  fun clearHistory() = sessionManager.clearHistory()
}
