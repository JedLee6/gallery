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

package com.google.ai.edge.gallery.customtasks.livecaption.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionDisplayMode
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionEntry
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionFontSize
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistorySession
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionUiState
import com.google.ai.edge.gallery.customtasks.livecaption.services.LiveCaptionSessionManager
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.proto.Language
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class LiveCaptionViewModel
@Inject
constructor(
  private val sessionManager: LiveCaptionSessionManager,
) : ViewModel() {

  val uiState: StateFlow<LiveCaptionUiState> = sessionManager.uiState

  fun refreshPermissions() = sessionManager.refreshPermissions()

  fun registerHostContext(
    selectedModel: Model,
    availableAiModels: List<Model>,
    onInitializeAiModel: (Model) -> Unit,
  ) = sessionManager.registerHostContext(selectedModel, availableAiModels, onInitializeAiModel)

  fun syncSelectedAiModelStatus(model: Model) = sessionManager.syncSelectedAiModelStatus(model)

  fun prepareAsrEngine() = sessionManager.prepareAsrEngine()

  fun dismissSpeechEngineError() = sessionManager.dismissSpeechEngineError()

  fun onAsrLanguageCodeSelected(languageCode: String) =
    sessionManager.onAsrLanguageCodeSelected(languageCode)

  fun onTranslationEnabledChanged(enabled: Boolean) =
    sessionManager.onTranslationEnabledChanged(enabled)

  fun onSelectAiModel(model: Model?) = sessionManager.onSelectAiModel(model)

  fun onTargetLanguageSelected(language: Language) = sessionManager.onTargetLanguageSelected(language)

  fun setOverlayOpacity(opacity: Float) = sessionManager.setOverlayOpacity(opacity)

  fun setFontSize(fontSize: LiveCaptionFontSize) = sessionManager.setFontSize(fontSize)

  fun setDisplayMode(mode: LiveCaptionDisplayMode) = sessionManager.setDisplayMode(mode)

  fun setOverlayTouchLocked(locked: Boolean) = sessionManager.setOverlayTouchLocked(locked)

  fun toggleOverlayTouchLock() = sessionManager.toggleOverlayTouchLock()

  fun setOverlayCompactMode(compact: Boolean) = sessionManager.setOverlayCompactMode(compact)

  fun toggleOverlayCompactMode() = sessionManager.toggleOverlayCompactMode()

  fun setOverlayAutoFadeEnabled(enabled: Boolean) =
    sessionManager.setOverlayAutoFadeEnabled(enabled)

  fun setOverlayStyle(style: LiveCaptionOverlayStyle) = sessionManager.setOverlayStyle(style)

  fun toggleOverlayMinimizedToBubble() = sessionManager.toggleOverlayMinimizedToBubble()

  fun setOverlayMinimizedToBubble(minimized: Boolean) =
    sessionManager.setOverlayMinimizedToBubble(minimized)

  fun onIncludeMicrophoneChanged(enabled: Boolean) = sessionManager.onIncludeMicrophoneChanged(enabled)

  fun summarizeHistorySession(session: LiveCaptionHistorySession): Boolean =
    sessionManager.summarizeHistorySession(session)

  fun editCaptionEntries(entryIds: List<String>, newSourceText: String, newTranslatedText: String) =
    sessionManager.editCaptionEntries(entryIds, newSourceText, newTranslatedText)

  fun retranslateCaptionEntries(entryIds: List<String>, editedSourceText: String? = null): Boolean =
    sessionManager.retranslateCaptionEntries(entryIds, editedSourceText)

  fun editHistoryEntry(
    sessionId: String,
    entryId: String,
    newSourceText: String,
    newTranslatedText: String,
  ) = sessionManager.editHistoryEntry(sessionId, entryId, newSourceText, newTranslatedText)

  fun retranslateHistoryEntry(
    sessionId: String,
    entry: LiveCaptionEntry,
    editedSourceText: String? = null,
  ): Boolean = sessionManager.retranslateHistoryEntry(sessionId, entry, editedSourceText)

  fun togglePause() = sessionManager.togglePause()

  fun stopSession() {
    viewModelScope.launch { sessionManager.stopSession() }
  }

  fun clearCaptions() = sessionManager.clearCaptions()

  suspend fun loadHistoryAudio(path: String?): ByteArray? = sessionManager.loadHistoryAudio(path)

  fun deleteHistorySession(sessionId: String) = sessionManager.deleteHistorySession(sessionId)

  fun clearAllHistory() = sessionManager.clearAllHistory()
}
