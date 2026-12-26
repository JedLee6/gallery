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

package com.google.ai.edge.gallery.customtasks.livecaption.models

import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionSection
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.ModelType

/** Section ID for the required ASR model capturing device audio. */
const val LIVE_CAPTION_ASR_MODEL_SECTION_ID = "live_caption_asr"

/** Section ID for the optional main AI model translating live captions. */
const val LIVE_CAPTION_MAIN_MODEL_SECTION_ID = "live_caption_main"

internal fun isLiveCaptionAsrModel(model: Model): Boolean =
  model.modelType == ModelType.ASR && model.visibleInLiveFeatures

internal fun isLiveCaptionLlmModel(model: Model): Boolean = model.modelType == ModelType.TASK

/**
 * Model selection configuration for Audio Live Caption:
 * - ASR model is required (`requiredCount = 1`) to transcribe live screen-captured device audio.
 * - Main AI model is optional (`requiredCount = 0`) and used when live translation is enabled.
 */
val LIVE_CAPTION_MODEL_SELECTION_CONFIG =
  ModelSelectionConfig(
    sections =
      listOf(
        ModelSelectionSection(
          id = LIVE_CAPTION_ASR_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_asr_models_title,
          availableCountResId = R.plurals.model_selection_asr_models_available,
          selectedCountResId = R.plurals.model_selection_asr_models_selected,
          selectedShortCountResId = R.plurals.model_selection_asr_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_asr_models,
          target = ModelSelectionTarget.ASR_MODEL,
          infoResId = R.string.livecaption_model_selection_asr_info,
          modelFilter = ::isLiveCaptionAsrModel,
          requiredCount = 1,
        ),
        ModelSelectionSection(
          id = LIVE_CAPTION_MAIN_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_main_models_title,
          availableCountResId = R.plurals.model_selection_main_models_available,
          selectedCountResId = R.plurals.model_selection_main_models_selected,
          selectedShortCountResId = R.plurals.model_selection_main_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_main_models,
          target = ModelSelectionTarget.MAIN_MODEL,
          infoResId = R.string.livecaption_model_selection_main_info,
          modelFilter = ::isLiveCaptionLlmModel,
          requiredCount = 0,
        ),
      ),
    hideSystemSpeechDefaults = false,
  )
