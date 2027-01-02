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

package com.google.ai.edge.gallery.customtasks.offlinelens

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DocumentScanner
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
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OFFLINE_LENS_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.offlinelens.models.isOfflineLensOcrModel
import com.google.ai.edge.gallery.customtasks.offlinelens.models.isOfflineLensTranslatorModel
import com.google.ai.edge.gallery.customtasks.offlinelens.models.isPpOcrV6OnnxModel
import com.google.ai.edge.gallery.customtasks.offlinelens.models.rankOfflineLensAiModels
import com.google.ai.edge.gallery.customtasks.offlinelens.services.PpOcrV6OnnxEngine
import com.google.ai.edge.gallery.customtasks.offlinelens.viewmodels.OfflineLensViewModel
import com.google.ai.edge.gallery.customtasks.offlinelens.views.OfflineLensHistorySheet
import com.google.ai.edge.gallery.customtasks.offlinelens.views.OfflineLensScreen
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
 * Custom task implementing Google-Lens-style offline OCR, interactive polygon highlighting, copy,
 * detected-language Listen playback, and on-device translation using pure `PaddleOCR-VL-1.6`
 * (`Spotting:`).
 */
class OfflineLensTask @Inject constructor(@ApplicationContext private val context: Context) :
  CustomTask {

  override val task =
    Task(
      id = BuiltInTaskId.LLM_OFFLINE_LENS,
      label = context.getString(R.string.offline_lens_task_title),
      category = Category.LLM,
      icon = Icons.Rounded.DocumentScanner,
      description = context.getString(R.string.offline_lens_task_description),
      shortDescription = context.getString(R.string.offline_lens_task_short_description),
      models = mutableListOf(),
      newFeature = true,
      useThemeColor = true,
      supportImage = true,
      supportAudio = false,
    )

  override val modelSelectionConfig: ModelSelectionConfig = OFFLINE_LENS_MODEL_SELECTION_CONFIG

  override fun initializeModelFn(
    context: Context,
    coroutineScope: CoroutineScope,
    model: Model,
    systemInstruction: Contents?,
    onDone: (String) -> Unit,
  ) {
    if (isPpOcrV6OnnxModel(model)) {
      PpOcrV6OnnxEngine.initialize(context = context, model = model, onDone = onDone)
      return
    }
    val isOcr = isOfflineLensOcrModel(model)
    model.runtimeHelper.initialize(
      context = context,
      model = model,
      taskId = task.id,
      supportImage = task.isVisionEnabled(model),
      supportAudio = false,
      onDone = onDone,
      // PaddleOCR-VL-1.6 uses task prompts (`Spotting:`) directly without a system prompt wrapper.
      systemInstruction = if (isOcr) null else systemInstruction,
      coroutineScope = coroutineScope,
    )
  }

  override fun cleanUpModelFn(
    context: Context,
    coroutineScope: CoroutineScope,
    model: Model,
    onDone: () -> Unit,
  ) {
    if (isPpOcrV6OnnxModel(model)) {
      PpOcrV6OnnxEngine.cleanUp(model = model, onDone = onDone)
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
    val ocrInitStatus by selectedModel.initStatusFlow.collectAsState()

    val viewModel: OfflineLensViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()
    val translatorInitStatus by
      (uiState.selectedTranslatorModel?.initStatusFlow ?: selectedModel.initStatusFlow)
        .collectAsState()
    val aiInitStatus by
      (uiState.selectedAiModel?.initStatusFlow ?: selectedModel.initStatusFlow).collectAsState()
    var showHistorySheet by remember { mutableStateOf(false) }

    DisposableEffect(customTaskData, viewModel) {
      customTaskData.setHistoryClickHandler { showHistorySheet = true }
      viewModel.setRunningStateCallback { isBusy ->
        customTaskData.setAppBarControlsDisabled(isBusy)
      }
      onDispose {
        customTaskData.setHistoryClickHandler(null)
        customTaskData.setAppBarControlsDisabled(false)
      }
    }

    LaunchedEffect(
      selectedModel.name,
      ocrInitStatus,
      modelManagerUiState.modelDownloadStatus,
    ) {
      val allDownloaded = customTaskData.modelManagerViewModel.getAllDownloadedModels()
      val downloadedTranslators = allDownloaded.filter(::isOfflineLensTranslatorModel)
      val downloadedAiModels = rankOfflineLensAiModels(allDownloaded)
      viewModel.registerHostContext(
        ocrModel = selectedModel,
        isOcrReady = ocrInitStatus is Model.InitializationStatus.Initialized,
        availableTranslatorModels = downloadedTranslators,
        availableAiModels = downloadedAiModels,
        onInitializeModel = { targetModel ->
          customTaskData.modelManagerViewModel.initializeModel(
            context = appContext,
            task = task,
            model = targetModel,
          )
        },
        onCleanupModel = { targetModel ->
          customTaskData.modelManagerViewModel.cleanupModel(
            context = appContext,
            task = task,
            model = targetModel,
          )
        },
      )
    }

    LaunchedEffect(
      translatorInitStatus,
      uiState.selectedTranslatorModel?.name,
      aiInitStatus,
      uiState.selectedAiModel?.name,
    ) {
      viewModel.syncTranslatorModelStatus()
    }

    OfflineLensScreen(
      bottomPadding = customTaskData.bottomPadding,
      uiState = uiState,
      viewModel = viewModel,
      onOpenHistory = { showHistorySheet = true },
      onChooseTtsModel = {
        viewModel.stopSpeaking()
        customTaskData.navigateToModelSelection(ModelSelectionTarget.TTS_MODEL)
      },
      onChooseOcrModel = {
        viewModel.stopAllWork()
        customTaskData.navigateToModelSelection(ModelSelectionTarget.MAIN_MODEL)
      },
    )

    if (showHistorySheet) {
      OfflineLensHistorySheet(
        records = uiState.historyRecords,
        onOpenRecord = { record -> viewModel.openHistoryRecord(record) },
        onDeleteRecord = { scanId -> viewModel.deleteHistoryRecord(scanId) },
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
          viewModel.retryListenLastText()
        },
        onChooseLanguage = {
          viewModel.dismissSpeechEngineError()
          customTaskData.navigateToModelSelection(ModelSelectionTarget.TTS_MODEL)
        },
        onChooseAnotherModel = {
          viewModel.dismissSpeechEngineError()
          customTaskData.navigateToModelSelection(ModelSelectionTarget.TTS_MODEL)
        },
      )
    }
  }
}
