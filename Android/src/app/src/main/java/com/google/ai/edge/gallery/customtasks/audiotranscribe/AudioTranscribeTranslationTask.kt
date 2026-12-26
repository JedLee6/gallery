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

package com.google.ai.edge.gallery.customtasks.audiotranscribe

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AUDIO_TRANSCRIBE_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranslationPromptHelper
import com.google.ai.edge.gallery.customtasks.audiotranscribe.viewmodels.AudioTranscribeTranslationViewModel
import com.google.ai.edge.gallery.customtasks.audiotranscribe.views.AudioTranscribeTranslationScreen
import com.google.ai.edge.gallery.customtasks.common.CustomTask
import com.google.ai.edge.gallery.customtasks.common.CustomTaskData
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
 * Custom task implementing long-audio (60+ min) on-device transcription split cleanly by speaking
 * pauses, optional on-device AI translation into a target language, Otter-style transcript
 * playback/navigation, and timed SubRip (`.srt`) export.
 */
class AudioTranscribeTranslationTask
@Inject
constructor(@ApplicationContext private val context: Context) : CustomTask {

  override val task =
    Task(
      id = BuiltInTaskId.LLM_AUDIO_TRANSCRIBE_TRANSLATION,
      label = context.getString(R.string.audiotranscribe_task_title),
      category = Category.LLM,
      icon = Icons.Rounded.Subtitles,
      description = context.getString(R.string.audiotranscribe_task_description),
      shortDescription = context.getString(R.string.audiotranscribe_task_short_description),
      models = mutableListOf(),
      newFeature = true,
      useThemeColor = true,
      defaultSystemPrompt = AudioTranslationPromptHelper.SYSTEM_INSTRUCTION,
      supportImage = false,
      supportAudio = false,
    )

  override val modelSelectionConfig: ModelSelectionConfig = AUDIO_TRANSCRIBE_MODEL_SELECTION_CONFIG

  override fun initializeModelFn(
    context: Context,
    coroutineScope: CoroutineScope,
    model: Model,
    systemInstruction: Contents?,
    onDone: (String) -> Unit,
  ) {
    if (!model.isLlm) {
      // Launched directly with an ASR model (user skipped choosing an optional AI model).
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
        systemInstruction ?: Contents.of(AudioTranslationPromptHelper.SYSTEM_INSTRUCTION),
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
    val selectedAiInitStatus by
      (selectedModel.takeIf { it.isLlm }?.initStatusFlow ?: selectedModel.initStatusFlow)
        .collectAsState()

    val viewModel: AudioTranscribeTranslationViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()
    val inScreenAiInitStatus by
      (uiState.selectedAiModel?.initStatusFlow ?: selectedModel.initStatusFlow).collectAsState()

    DisposableEffect(customTaskData, viewModel) {
      viewModel.setRunningStateCallback { isBusy ->
        customTaskData.setAppBarControlsDisabled(isBusy)
      }
      customTaskData.setHistoryClickHandler { viewModel.openHistorySheet() }
      onDispose {
        customTaskData.setAppBarControlsDisabled(false)
        customTaskData.setHistoryClickHandler(null)
      }
    }

    LaunchedEffect(
      selectedModel.name,
      selectedAiInitStatus,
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

    AudioTranscribeTranslationScreen(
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
