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

package com.google.ai.edge.gallery.customtasks.livetranslate

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.common.CustomTask
import com.google.ai.edge.gallery.customtasks.common.CustomTaskData
import com.google.ai.edge.gallery.customtasks.livetranslate.models.DEFAULT_LIVE_TRANSLATE_SYSTEM_PROMPT
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LIVE_TRANSLATE_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels.LiveTranslateViewModel
import com.google.ai.edge.gallery.customtasks.livetranslate.views.LiveTranslateScreen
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
 * Custom task implementing Google Translate style two-way Live Translate ("Conversation") with
 * echo-cancelled ASR and spoken translations on-device.
 */
class LiveTranslateTask @Inject constructor(@ApplicationContext private val context: Context) :
  CustomTask {
  override val task =
    Task(
      id = BuiltInTaskId.LLM_LIVE_TRANSLATE,
      label = context.getString(R.string.livetranslate_task_title),
      category = Category.LLM,
      icon = Icons.Rounded.Translate,
      description = context.getString(R.string.livetranslate_task_description),
      shortDescription = context.getString(R.string.livetranslate_task_short_description),
      models = mutableListOf(),
      newFeature = true,
      useThemeColor = true,
      defaultSystemPrompt = DEFAULT_LIVE_TRANSLATE_SYSTEM_PROMPT,
      supportImage = false,
      supportAudio = false,
    )

  override val modelSelectionConfig: ModelSelectionConfig = LIVE_TRANSLATE_MODEL_SELECTION_CONFIG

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
      supportImage = false,
      supportAudio = false,
      onDone = onDone,
      systemInstruction = systemInstruction ?: Contents.of(DEFAULT_LIVE_TRANSLATE_SYSTEM_PROMPT),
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

    val viewModel: LiveTranslateViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()

    DisposableEffect(customTaskData, viewModel) {
      viewModel.setRunningStateCallback { isRunning ->
        customTaskData.setAppBarControlsDisabled(isRunning)
      }
      customTaskData.setHistoryClickHandler { viewModel.openHistorySheet() }
      onDispose {
        customTaskData.setTopBarVisible(true)
        customTaskData.setAppBarControlsDisabled(false)
        customTaskData.setHistoryClickHandler(null)
      }
    }

    LaunchedEffect(selectedModel, initStatus) {
      if (initStatus is Model.InitializationStatus.Initialized) {
        viewModel.registerModel(selectedModel)
      }
    }

    LiveTranslateScreen(
      isModelReady = initStatus is Model.InitializationStatus.Initialized,
      bottomPadding = customTaskData.bottomPadding,
      uiState = uiState,
      viewModel = viewModel,
      onSetTopBarVisible = { visible -> customTaskData.setTopBarVisible(visible) },
    )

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
