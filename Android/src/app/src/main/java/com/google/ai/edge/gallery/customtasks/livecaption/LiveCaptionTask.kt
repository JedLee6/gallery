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

package com.google.ai.edge.gallery.customtasks.livecaption

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.common.CustomTask
import com.google.ai.edge.gallery.customtasks.common.CustomTaskData
import com.google.ai.edge.gallery.customtasks.livecaption.models.LIVE_CAPTION_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionTranslationPromptHelper
import com.google.ai.edge.gallery.customtasks.livecaption.services.LiveCaptionSessionManager
import com.google.ai.edge.gallery.customtasks.livecaption.viewmodels.LiveCaptionViewModel
import com.google.ai.edge.gallery.customtasks.livecaption.views.LiveCaptionHistorySheet
import com.google.ai.edge.gallery.customtasks.livecaption.views.LiveCaptionScreen
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.Category
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.Task
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.gallery.ui.common.SpeechEngineErrorDialog
import com.google.ai.edge.gallery.ui.common.rememberOpenSpeechServicesStorePage
import com.google.ai.edge.litertlm.Contents
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope

/**
 * Custom task implementing Audio "Live Caption": captures device playback audio via screen sharing,
 * transcribes it continuously using the user's selected ASR model, optionally translates captions via
 * a selected AI model, and displays them inside a draggable, resizeable semi-transparent overlay.
 */
class LiveCaptionTask
@Inject
constructor(
  @ApplicationContext private val context: Context,
  private val sessionManager: LiveCaptionSessionManager,
) : CustomTask {

  override val task =
    Task(
      id = BuiltInTaskId.LLM_LIVE_CAPTION,
      label = context.getString(R.string.livecaption_task_title),
      category = Category.LLM,
      icon = Icons.Rounded.ClosedCaption,
      description = context.getString(R.string.livecaption_task_description),
      shortDescription = context.getString(R.string.livecaption_task_short_description),
      models = mutableListOf(),
      newFeature = true,
      useThemeColor = true,
      defaultSystemPrompt = LiveCaptionTranslationPromptHelper.SYSTEM_INSTRUCTION,
      supportImage = false,
      supportAudio = false,
    )

  override val keepModelAlive: Boolean
    get() = sessionManager.isRunning

  override val modelSelectionConfig: ModelSelectionConfig = LIVE_CAPTION_MODEL_SELECTION_CONFIG

  override fun initializeModelFn(
    context: Context,
    coroutineScope: CoroutineScope,
    model: Model,
    systemInstruction: Contents?,
    onDone: (String) -> Unit,
  ) {
    if (!model.isLlm) {
      onDone("")
      return
    }
    model.runtimeHelper.initialize(
      context = context,
      model = model,
      taskId = task.id,
      supportImage = false,
      supportAudio = false,
      onDone = onDone,
      systemInstruction =
        systemInstruction ?: Contents.of(LiveCaptionTranslationPromptHelper.SYSTEM_INSTRUCTION),
      coroutineScope = coroutineScope,
    )
  }

  override fun cleanUpModelFn(
    context: Context,
    coroutineScope: CoroutineScope,
    model: Model,
    onDone: () -> Unit,
  ) {
    if (!model.isLlm) {
      onDone()
      return
    }
    model.runtimeHelper.cleanUp(model = model, onDone = onDone)
  }

  @Composable
  override fun MainScreen(data: Any) {
    val customTaskData = data as? CustomTaskData ?: return
    val appContext = LocalContext.current
    val modelManagerUiState by customTaskData.modelManagerViewModel.uiState.collectAsState()
    val selectedModel = modelManagerUiState.selectedModel
    val selectedInitStatus by selectedModel.initStatusFlow.collectAsState()

    val viewModel: LiveCaptionViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()
    val inScreenAiInitStatus by
      (uiState.selectedAiModel?.initStatusFlow ?: selectedModel.initStatusFlow).collectAsState()
    var showHistorySheet by remember { mutableStateOf(false) }

    DisposableEffect(customTaskData, viewModel) {
      customTaskData.setHistoryClickHandler { showHistorySheet = true }
      onDispose {
        customTaskData.setHistoryClickHandler(null)
      }
    }

    LaunchedEffect(
      selectedModel.name,
      selectedInitStatus,
      modelManagerUiState.modelDownloadStatus,
    ) {
      val downloadedLlms = customTaskData.modelManagerViewModel.getAllDownloadedModels()
      viewModel.registerHostContext(
        selectedModel = selectedModel,
        availableAiModels = downloadedLlms,
        onInitializeAiModel = { aiModel ->
          customTaskData.modelManagerViewModel.initializeModel(
            context = appContext,
            task = task,
            model = aiModel,
          )
        },
      )
    }

    LaunchedEffect(inScreenAiInitStatus, uiState.selectedAiModel?.name) {
      uiState.selectedAiModel?.let { viewModel.syncSelectedAiModelStatus(it) }
    }

    LiveCaptionScreen(
      bottomPadding = customTaskData.bottomPadding,
      uiState = uiState,
      viewModel = viewModel,
      onChooseAsrModel = {
        customTaskData.navigateToModelSelection(ModelSelectionTarget.ASR_MODEL)
      },
      onChooseAiModel = {
        customTaskData.navigateToModelSelection(ModelSelectionTarget.MAIN_MODEL)
      },
    )

    if (showHistorySheet) {
      LiveCaptionHistorySheet(
        sessions = uiState.historySessions,
        retranslatingEntryIds = uiState.retranslatingHistoryEntryIds,
        summariesBySessionId = uiState.historySummariesBySessionId,
        loadAudio = { path -> viewModel.loadHistoryAudio(path) },
        onEditEntry = viewModel::editHistoryEntry,
        onRetranslateEntry = viewModel::retranslateHistoryEntry,
        onSummarizeSession = viewModel::summarizeHistorySession,
        onDeleteSession = { sessionId -> viewModel.deleteHistorySession(sessionId) },
        onClearAll = { viewModel.clearAllHistory() },
        onDismiss = { showHistorySheet = false },
      )
    }

    uiState.speechEngineError?.let { engineError ->
      val openSpeechServicesStorePage = rememberOpenSpeechServicesStorePage()
      SpeechEngineErrorDialog(
        error = engineError,
        onDismiss = { viewModel.dismissSpeechEngineError() },
        onUpdate = openSpeechServicesStorePage,
        onRetry = {
          viewModel.dismissSpeechEngineError()
          viewModel.prepareAsrEngine()
        },
        onChooseLanguage = {
          viewModel.dismissSpeechEngineError()
          customTaskData.navigateToModelSelection(ModelSelectionTarget.ASR_MODEL)
        },
        onChooseAnotherModel = {
          viewModel.dismissSpeechEngineError()
          customTaskData.navigateToModelSelection(ModelSelectionTarget.ASR_MODEL)
        },
      )
    }
  }
}
