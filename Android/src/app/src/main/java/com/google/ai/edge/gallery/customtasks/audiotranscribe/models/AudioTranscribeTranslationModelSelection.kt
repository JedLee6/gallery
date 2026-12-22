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

package com.google.ai.edge.gallery.customtasks.audiotranscribe.models

import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionSection
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.ModelType

/** Section ID for the required ASR speech recognition model. */
const val AUDIO_TRANSCRIBE_ASR_MODEL_SECTION_ID = "audio_transcribe_asr"

/** Section ID for the optional main LLM model used for AI translation. */
const val AUDIO_TRANSCRIBE_MAIN_MODEL_SECTION_ID = "audio_transcribe_main"

internal fun isAudioTranscribeAsrModel(model: Model): Boolean = model.modelType == ModelType.ASR

internal fun isAudioTranscribeLlmModel(model: Model): Boolean = model.modelType == ModelType.TASK

/**
 * Model selection configuration for Transcribe & Translation:
 * - ASR model is required (`requiredCount = 1`) to transcribe long audio files.
 * - Main AI model is optional (`requiredCount = 0`) and used only when AI translation is desired.
 */
val AUDIO_TRANSCRIBE_MODEL_SELECTION_CONFIG =
  ModelSelectionConfig(
    sections =
      listOf(
        ModelSelectionSection(
          id = AUDIO_TRANSCRIBE_ASR_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_asr_models_title,
          availableCountResId = R.plurals.model_selection_asr_models_available,
          selectedCountResId = R.plurals.model_selection_asr_models_selected,
          selectedShortCountResId = R.plurals.model_selection_asr_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_asr_models,
          target = ModelSelectionTarget.ASR_MODEL,
          infoResId = R.string.audiotranscribe_model_selection_asr_info,
          modelFilter = ::isAudioTranscribeAsrModel,
          requiredCount = 1,
        ),
        ModelSelectionSection(
          id = AUDIO_TRANSCRIBE_MAIN_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_main_models_title,
          availableCountResId = R.plurals.model_selection_main_models_available,
          selectedCountResId = R.plurals.model_selection_main_models_selected,
          selectedShortCountResId = R.plurals.model_selection_main_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_main_models,
          target = ModelSelectionTarget.MAIN_MODEL,
          infoResId = R.string.audiotranscribe_model_selection_main_info,
          modelFilter = ::isAudioTranscribeLlmModel,
          requiredCount = 0,
        ),
      ),
    hideSystemSpeechDefaults = false,
  )
