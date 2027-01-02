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

package com.google.ai.edge.gallery.customtasks.screentranslator

import androidx.lifecycle.ViewModel
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenOverlayBackdropStyle
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslateMode
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslatorUiState
import com.google.ai.edge.gallery.customtasks.screentranslator.services.ScreenTranslatorSessionManager
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.proto.Language
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** ViewModel exposing **Screen Translator** settings, permissions, and capture previews. */
@HiltViewModel
class ScreenTranslatorViewModel
@Inject
constructor(
  private val sessionManager: ScreenTranslatorSessionManager,
) : ViewModel() {

  val uiState: StateFlow<ScreenTranslatorUiState> = sessionManager.uiState

  fun registerHostContext(
    ocrModel: Model,
    isOcrReady: Boolean,
    availableTranslatorModels: List<Model>,
    onInitializeModel: (Model) -> Unit,
    onCleanupModel: (Model) -> Unit,
  ) {
    sessionManager.registerHostContext(
      ocrModel = ocrModel,
      isOcrReady = isOcrReady,
      availableTranslatorModels = availableTranslatorModels,
      onInitializeModel = onInitializeModel,
      onCleanupModel = onCleanupModel,
    )
  }

  fun syncModelStatuses() = sessionManager.syncModelStatuses()

  fun refreshPermissions() = sessionManager.refreshPermissions()

  fun disableBubble() = sessionManager.disableBubble()

  fun stopMediaProjectionCapture() = sessionManager.stopMediaProjectionCapture()

  fun selectTranslatorModel(model: Model?) = sessionManager.selectTranslatorModel(model)

  fun setScreenTargetLanguage(language: Language) = sessionManager.setScreenTargetLanguage(language)

  fun setInputTargetLanguage(language: Language) = sessionManager.setInputTargetLanguage(language)

  fun swapTargetLanguages() = sessionManager.swapTargetLanguages()

  fun setActiveMode(mode: ScreenTranslateMode) = sessionManager.setActiveMode(mode)

  fun setBackdropStyle(style: ScreenOverlayBackdropStyle) = sessionManager.setBackdropStyle(style)

  fun setDragBubbleSpotTranslate(enabled: Boolean) =
    sessionManager.setDragBubbleSpotTranslate(enabled)

  fun setAutoReplaceInputBox(enabled: Boolean) = sessionManager.setAutoReplaceInputBox(enabled)

  fun setPreferAccessibilityTextMerge(enabled: Boolean) =
    sessionManager.setPreferAccessibilityTextMerge(enabled)

  fun triggerModeAction(mode: ScreenTranslateMode) = sessionManager.triggerModeAction(mode)

  fun copySingleBlock(text: String) = sessionManager.copySingleBlock(text)

  fun copyAllOrSelectedBlocks(preferTranslated: Boolean): Int =
    sessionManager.copyAllOrSelectedBlocks(preferTranslated)

  fun translateSelectedCopyBlocks() = sessionManager.translateSelectedCopyBlocks()

  fun dismissOverlayResults() = sessionManager.dismissOverlayResults()

  fun clearError() = sessionManager.clearError()
}
