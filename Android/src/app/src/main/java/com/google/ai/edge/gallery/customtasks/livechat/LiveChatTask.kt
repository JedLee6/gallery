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

package com.google.ai.edge.gallery.customtasks.livechat

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.common.CustomTask
import com.google.ai.edge.gallery.customtasks.common.CustomTaskData
import com.google.ai.edge.gallery.customtasks.livechat.models.DEFAULT_LIVE_CHAT_SYSTEM_PROMPT
import com.google.ai.edge.gallery.customtasks.livechat.models.LIVE_CHAT_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.LiveChatViewModel
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.buildDisplayHistorySessions
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.deleteAllHistorySessions
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.deleteHistorySession
import com.google.ai.edge.gallery.customtasks.livechat.views.LiveChatHistorySideSheet
import com.google.ai.edge.gallery.customtasks.livechat.views.LiveChatScreen
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.Category
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.SpeechEngineKind
import com.google.ai.edge.gallery.data.Task
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.gallery.ui.common.SpeechEngineErrorDialog
import com.google.ai.edge.gallery.ui.common.rememberOpenSpeechServicesStorePage
import com.google.ai.edge.litertlm.Contents
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope

/**
 * Custom task implementing ChatGPT-style full-duplex Live Chat with echo-cancelled continuous ASR
 * and natural voice interruption while the assistant speaks.
 */
class LiveChatTask @Inject constructor(@ApplicationContext private val context: Context) :
  CustomTask {
  override val task =
    Task(
      id = BuiltInTaskId.LLM_LIVE_CHAT,
      label = context.getString(R.string.livechat_task_title),
      category = Category.LLM,
      icon = Icons.Rounded.GraphicEq,
      description = context.getString(R.string.livechat_task_description),
      shortDescription = context.getString(R.string.livechat_task_short_description),
      models = mutableListOf(),
      newFeature = true,
      useThemeColor = true,
      defaultSystemPrompt = DEFAULT_LIVE_CHAT_SYSTEM_PROMPT,
      supportImage = true,
      supportAudio = false,
    )

  override val modelSelectionConfig: ModelSelectionConfig = LIVE_CHAT_MODEL_SELECTION_CONFIG

  override fun initializeModelFn(
    context: Context,
    coroutineScope: CoroutineScope,
    model: Model,
    systemInstruction: Contents?,
    onDone: (String) -> Unit,
  ) {
    model.runtimeHelper.initialize(
      context = context,
      model = model,
      taskId = task.id,
      supportImage = task.isVisionEnabled(model),
      supportAudio = false,
      onDone = onDone,
      systemInstruction = systemInstruction ?: Contents.of(DEFAULT_LIVE_CHAT_SYSTEM_PROMPT),
      coroutineScope = coroutineScope,
    )
  }

  override fun cleanUpModelFn(
    context: Context,
    coroutineScope: CoroutineScope,
    model: Model,
    onDone: () -> Unit,
  ) {
    model.runtimeHelper.cleanUp(model = model, onDone = onDone)
  }

  @Composable
  override fun MainScreen(data: Any) {
    val customTaskData = data as? CustomTaskData ?: return
    val modelManagerUiState by customTaskData.modelManagerViewModel.uiState.collectAsState()
    val selectedModel = modelManagerUiState.selectedModel
    val initStatus by selectedModel.initStatusFlow.collectAsState()

    val viewModel: LiveChatViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()
    val persistedSessions by viewModel.historySessions.collectAsState()
    val systemPromptOverride by viewModel.systemPromptOverride.collectAsState()

    var showHistorySheet by remember { mutableStateOf(false) }

    DisposableEffect(customTaskData, viewModel) {
      customTaskData.setSystemPromptProvider(
        { systemPromptOverride ?: DEFAULT_LIVE_CHAT_SYSTEM_PROMPT },
        { updatedPrompt -> viewModel.saveSystemPromptOverride(updatedPrompt) },
      )
      customTaskData.setDefaultSystemPromptProvider { DEFAULT_LIVE_CHAT_SYSTEM_PROMPT }
      customTaskData.setHistoryClickHandler { showHistorySheet = true }
      viewModel.setRunningStateCallback { isRunning ->
        customTaskData.setAppBarControlsDisabled(isRunning)
      }
      onDispose {
        customTaskData.setHistoryClickHandler(null)
        customTaskData.setDefaultSystemPromptProvider(null)
        customTaskData.setAppBarControlsDisabled(false)
      }
    }

    LaunchedEffect(selectedModel, initStatus) {
      if (initStatus is Model.InitializationStatus.Initialized) {
        viewModel.registerModel(selectedModel)
      }
    }

    LiveChatScreen(
      selectedModel = selectedModel,
      isModelReady = initStatus is Model.InitializationStatus.Initialized,
      bottomPadding = customTaskData.bottomPadding,
      uiState = uiState,
      viewModel = viewModel,
      onChooseAsrModel = {
        customTaskData.navigateToModelSelection(ModelSelectionTarget.ASR_MODEL)
      },
    )

    if (showHistorySheet) {
      val displaySessions =
        remember(uiState.turns, persistedSessions) {
          viewModel.buildDisplayHistorySessions(
            uiState = uiState,
            persistedSessions = persistedSessions,
          )
        }
      LiveChatHistorySideSheet(
        sessions = displaySessions,
        replayingTurnId = uiState.replayingHistoryTurnId,
        loadImage = { path -> viewModel.loadHistoryImage(path) },
        loadAudio = { path -> viewModel.loadHistoryAudio(path) },
        onToggleTtsReplay = { turnId, text -> viewModel.toggleHistoryAudioReplay(turnId, text) },
        onStopTtsReplay = { viewModel.stopHistoryAudioReplay() },
        onOpenDetailSession = {
          if (uiState.isLiveSessionActive || uiState.isSpeakingTts || uiState.isRunningInference) {
            viewModel.pauseLiveSession()
          }
        },
        onNewChatClicked = { viewModel.resetLiveSession(selectedModel) },
        onDeleteSession = { sessionId -> viewModel.deleteHistorySession(sessionId) },
        onDeleteAllSessions = { viewModel.deleteAllHistorySessions() },
        onDismissRequest = { showHistorySheet = false },
      )
    }

    uiState.speechEngineError?.let { engineError ->
      val openSpeechServicesStorePage = rememberOpenSpeechServicesStorePage()
      val target =
        when (engineError.kind) {
          SpeechEngineKind.SPEECH_RECOGNITION -> ModelSelectionTarget.ASR_MODEL
          SpeechEngineKind.VOICE -> ModelSelectionTarget.TTS_MODEL
        }
      SpeechEngineErrorDialog(
        error = engineError,
        onDismiss = { viewModel.dismissSpeechEngineError() },
        onUpdate = openSpeechServicesStorePage,
        onRetry = { viewModel.retrySpeechEngine(engineError.kind) },
        onChooseLanguage = {
          viewModel.dismissSpeechEngineError()
          customTaskData.navigateToModelSelection(target)
        },
        onChooseAnotherModel = {
          viewModel.dismissSpeechEngineError()
          customTaskData.navigateToModelSelection(target)
        },
      )
    }
  }
}
