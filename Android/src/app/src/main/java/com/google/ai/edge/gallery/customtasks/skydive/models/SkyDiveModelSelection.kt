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

package com.google.ai.edge.gallery.customtasks.skydive.models

import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionSection
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.ModelType

/** Section ID for the required AI reasoning model controlling UI actions. */
const val SKYDIVE_MAIN_MODEL_SECTION_ID = "skydive_main"

/** Section ID for the speech recognition model transcribing floating voice commands. */
const val SKYDIVE_ASR_MODEL_SECTION_ID = "skydive_asr"

internal fun isSkyDiveMainLlmModel(model: Model): Boolean = model.modelType == ModelType.TASK

internal fun isSkyDiveAsrModel(model: Model): Boolean =
  model.modelType == ModelType.ASR && model.visibleInLiveFeatures

/**
 * Model selection configuration for SkyDive:
 * - Main AI model is required (`requiredCount = 1`) to observe screen UI elements and decide actions.
 * - ASR model is required (`requiredCount = 1`) so users can dictate commands via the floating
 *   overlay window.
 */
val SKYDIVE_MODEL_SELECTION_CONFIG =
  ModelSelectionConfig(
    sections =
      listOf(
        ModelSelectionSection(
          id = SKYDIVE_MAIN_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_main_models_title,
          availableCountResId = R.plurals.model_selection_main_models_available,
          selectedCountResId = R.plurals.model_selection_main_models_selected,
          selectedShortCountResId = R.plurals.model_selection_main_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_main_models,
          target = ModelSelectionTarget.MAIN_MODEL,
          infoResId = R.string.skydive_model_selection_main_info,
          modelFilter = ::isSkyDiveMainLlmModel,
          requiredCount = 1,
        ),
        ModelSelectionSection(
          id = SKYDIVE_ASR_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_asr_models_title,
          availableCountResId = R.plurals.model_selection_asr_models_available,
          selectedCountResId = R.plurals.model_selection_asr_models_selected,
          selectedShortCountResId = R.plurals.model_selection_asr_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_asr_models,
          target = ModelSelectionTarget.ASR_MODEL,
          infoResId = R.string.skydive_model_selection_asr_info,
          modelFilter = ::isSkyDiveAsrModel,
          requiredCount = 1,
        ),
      ),
    hideSystemSpeechDefaults = false,
  )
