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

package com.google.ai.edge.gallery.customtasks.skydive

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.common.CustomTask
import com.google.ai.edge.gallery.customtasks.common.CustomTaskData
import com.google.ai.edge.gallery.customtasks.skydive.models.SKYDIVE_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDivePromptBuilder
import com.google.ai.edge.gallery.customtasks.skydive.services.SkyDiveSessionManager
import com.google.ai.edge.gallery.customtasks.skydive.viewmodels.SkyDiveViewModel
import com.google.ai.edge.gallery.customtasks.skydive.views.SkyDiveScreen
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
 * Custom task for **SkyDive: AI Control your phone**.
 *
 * Uses Android Accessibility to observe foreground UI elements across apps, pairs an on-device ASR
 * model in a floating command window with an on-device AI model, and executes multi-step voice or
 * text phone automation commands.
 */
class SkyDiveTask
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  private val sessionManager: SkyDiveSessionManager,
) : CustomTask {

  override val task =
    Task(
      id = BuiltInTaskId.LLM_SKYDIVE,
      label = context.getString(R.string.skydive_task_title),
      category = Category.LLM,
      icon = Icons.Rounded.TouchApp,
      description = context.getString(R.string.skydive_task_description),
      shortDescription = context.getString(R.string.skydive_task_short_description),
      models = mutableListOf(),
      newFeature = true,
      useThemeColor = true,
      defaultSystemPrompt = SkyDivePromptBuilder.SYSTEM_INSTRUCTION,
      supportImage = true,
      supportAudio = false,
    )

  override val keepModelAlive: Boolean
    get() = sessionManager.isOverlayEnabled

  override val modelSelectionConfig: ModelSelectionConfig = SKYDIVE_MODEL_SELECTION_CONFIG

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
      supportImage = model.supportImage,
      supportAudio = false,
      onDone = onDone,
      systemInstruction =
        systemInstruction ?: Contents.of(SkyDivePromptBuilder.SYSTEM_INSTRUCTION),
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

    val viewModel: SkyDiveViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()
    val inScreenAiInitStatus by
      (uiState.selectedAiModel?.initStatusFlow ?: selectedModel.initStatusFlow).collectAsState()

    LaunchedEffect(
      selectedModel.name,
      inScreenAiInitStatus,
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

    SkyDiveScreen(
      bottomPadding = customTaskData.bottomPadding,
      uiState = uiState,
      viewModel = viewModel,
      onChooseAiModel = {
        customTaskData.navigateToModelSelection(ModelSelectionTarget.MAIN_MODEL)
      },
      onChooseAsrModel = {
        customTaskData.navigateToModelSelection(ModelSelectionTarget.ASR_MODEL)
      },
    )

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
