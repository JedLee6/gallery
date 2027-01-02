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

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.common.CustomTask
import com.google.ai.edge.gallery.customtasks.common.CustomTaskData
import com.google.ai.edge.gallery.customtasks.offlinelens.models.isPpOcrV6OnnxModel
import com.google.ai.edge.gallery.customtasks.offlinelens.services.PpOcrV6OnnxEngine
import com.google.ai.edge.gallery.customtasks.screentranslator.models.SCREEN_TRANSLATOR_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.screentranslator.models.isScreenTranslatorOcrModel
import com.google.ai.edge.gallery.customtasks.screentranslator.models.isScreenTranslatorTranslationModel
import com.google.ai.edge.gallery.customtasks.screentranslator.services.ScreenTranslatorSessionManager
import com.google.ai.edge.gallery.customtasks.screentranslator.views.ScreenTranslatorScreen
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.Category
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.Task
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.litertlm.Contents
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope

/**
 * Gallery [CustomTask] entry point for **Screen Translator** — a floating-bubble screen overlay
 * that extracts and translates text directly on top of apps, games, manga, and chat input fields.
 */
class ScreenTranslatorTask
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  private val sessionManager: ScreenTranslatorSessionManager,
) : CustomTask {

  override val task: Task =
    Task(
      id = BuiltInTaskId.LLM_SCREEN_TRANSLATOR,
      label = context.getString(R.string.screentranslator_task_title),
      category = Category.LLM,
      icon = Icons.Rounded.Translate,
      description = context.getString(R.string.screentranslator_task_description),
      shortDescription = context.getString(R.string.screentranslator_task_short_description),
      models = mutableListOf(),
      newFeature = true,
      useThemeColor = true,
      supportImage = true,
      supportAudio = false,
    )

  override val keepModelAlive: Boolean
    get() = sessionManager.isBubbleActive

  override val modelSelectionConfig: ModelSelectionConfig = SCREEN_TRANSLATOR_MODEL_SELECTION_CONFIG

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
    val isOcr = isScreenTranslatorOcrModel(model)
    model.runtimeHelper.initialize(
      context = context,
      model = model,
      taskId = task.id,
      supportImage = isOcr && task.isVisionEnabled(model),
      supportAudio = false,
      onDone = onDone,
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
    val customTaskData = data as CustomTaskData
    val viewModel: ScreenTranslatorViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()
    val modelManagerUiState by customTaskData.modelManagerViewModel.uiState.collectAsState()

    val selectedOcrModel = modelManagerUiState.selectedModel
    val downloadedModels = customTaskData.modelManagerViewModel.getAllDownloadedModels()
    val translatorModels =
      remember(downloadedModels) {
        downloadedModels.filter { isScreenTranslatorTranslationModel(it) }
      }
    val ocrInitStatus by selectedOcrModel.initStatusFlow.collectAsState()
    val translatorInitStatus = uiState.translatorModel?.initStatusFlow?.collectAsState()?.value
    val isOcrReady =
      ocrInitStatus is Model.InitializationStatus.Initialized || selectedOcrModel.instance != null

    LaunchedEffect(
      selectedOcrModel.name,
      isOcrReady,
      translatorModels,
      customTaskData.modelManagerViewModel,
    ) {
      viewModel.registerHostContext(
        ocrModel = selectedOcrModel,
        isOcrReady = isOcrReady,
        availableTranslatorModels = translatorModels,
        onInitializeModel = { targetModel ->
          customTaskData.modelManagerViewModel.initializeModel(
            context = context,
            task = task,
            model = targetModel,
          )
        },
        onCleanupModel = { targetModel ->
          customTaskData.modelManagerViewModel.cleanupModel(
            context = context,
            task = task,
            model = targetModel,
          )
        },
      )
    }

    LaunchedEffect(ocrInitStatus, translatorInitStatus, selectedOcrModel.instance) {
      viewModel.syncModelStatuses()
    }

    ScreenTranslatorScreen(
      bottomPadding = customTaskData.bottomPadding,
      uiState = uiState,
      viewModel = viewModel,
      onChooseOcrModel = {
        customTaskData.navigateToModelSelection(ModelSelectionTarget.MAIN_MODEL)
      },
    )
  }
}
