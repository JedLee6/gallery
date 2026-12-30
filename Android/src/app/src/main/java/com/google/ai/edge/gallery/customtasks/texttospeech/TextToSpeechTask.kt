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

package com.google.ai.edge.gallery.customtasks.texttospeech

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.common.CustomTask
import com.google.ai.edge.gallery.customtasks.common.CustomTaskData
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TEXT_TO_SPEECH_MODEL_SELECTION_CONFIG
import com.google.ai.edge.gallery.customtasks.texttospeech.viewmodels.TextToSpeechViewModel
import com.google.ai.edge.gallery.customtasks.texttospeech.views.TextToSpeechScreen
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.Category
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.Task
import com.google.ai.edge.gallery.ui.common.SpeechEngineErrorDialog
import com.google.ai.edge.gallery.ui.common.rememberOpenSpeechServicesStorePage
import com.google.ai.edge.litertlm.Contents
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope

/**
 * Custom task letting users pick and download any supported TTS model, choose a speech language
 * and voice, generate speech audio from arbitrary text, preview playback live with highlighted spoken
 * words and a draggable progress bar, save to Downloads, and share with other apps.
 */
class TextToSpeechTask @Inject constructor(@ApplicationContext private val context: Context) :
  CustomTask {

  override val task =
    Task(
      id = BuiltInTaskId.LLM_TEXT_TO_SPEECH,
      label = context.getString(R.string.tts_feature_task_title),
      category = Category.LLM,
      icon = Icons.Rounded.RecordVoiceOver,
      description = context.getString(R.string.tts_feature_task_description),
      shortDescription = context.getString(R.string.tts_feature_task_short_description),
      models = mutableListOf(),
      newFeature = true,
      useThemeColor = true,
      supportImage = false,
      supportAudio = false,
    )

  override val modelSelectionConfig: ModelSelectionConfig = TEXT_TO_SPEECH_MODEL_SELECTION_CONFIG

  override fun initializeModelFn(
    context: Context,
    coroutineScope: CoroutineScope,
    model: Model,
    systemInstruction: Contents?,
    onDone: (String) -> Unit,
  ) {
    // Text to Speech manages its selected TTS engine through TtsServiceProvider; no LLM init needed.
    onDone("")
  }

  override fun cleanUpModelFn(
    context: Context,
    coroutineScope: CoroutineScope,
    model: Model,
    onDone: () -> Unit,
  ) {
    onDone()
  }

  @Composable
  override fun MainScreen(data: Any) {
    val customTaskData = data as? CustomTaskData ?: return
    val modelManagerUiState by customTaskData.modelManagerViewModel.uiState.collectAsState()
    val viewModel: TextToSpeechViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()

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
      modelManagerUiState.selectedModel.name,
      modelManagerUiState.modelDownloadStatus,
    ) {
      viewModel.syncHostModelSelection(modelManagerUiState.selectedModel)
    }

    TextToSpeechScreen(
      bottomPadding = customTaskData.bottomPadding,
      uiState = uiState,
      viewModel = viewModel,
      onChooseTtsModel = {
        viewModel.stopPlayback()
        customTaskData.navigateToModelSelection(ModelSelectionTarget.TTS_MODEL)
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
          viewModel.generateSpeech()
        },
        onChooseLanguage = { viewModel.dismissSpeechEngineError() },
        onChooseAnotherModel = {
          viewModel.dismissSpeechEngineError()
          customTaskData.navigateToModelSelection(ModelSelectionTarget.TTS_MODEL)
        },
      )
    }
  }
}
