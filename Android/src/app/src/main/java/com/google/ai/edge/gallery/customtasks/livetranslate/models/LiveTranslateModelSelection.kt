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

package com.google.ai.edge.gallery.customtasks.livetranslate.models

import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionSection
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.ModelType

/** Section ID for the Live Translate main LLM model. */
const val LIVE_TRANSLATE_MAIN_MODEL_SECTION_ID = "live_translate_main"

/** Section ID for the Live Translate speech recognition (ASR) model. */
const val LIVE_TRANSLATE_ASR_MODEL_SECTION_ID = "live_translate_asr"

/** Section ID for the Live Translate text-to-speech (TTS) model. */
const val LIVE_TRANSLATE_TTS_MODEL_SECTION_ID = "live_translate_tts"

internal fun isLiveTranslateAsrModel(model: Model): Boolean =
  model.modelType == ModelType.ASR && model.visibleInLiveFeatures

internal fun isLiveTranslateTtsModel(model: Model): Boolean =
  model.modelType == ModelType.TTS && model.visibleInLiveFeatures

/**
 * Model selection configuration for Live Translate: lets the user pick any LLM main model, any
 * ASR model (filtered strictly to [ModelType.ASR]), and any TTS model (filtered to [ModelType.TTS]).
 */
val LIVE_TRANSLATE_MODEL_SELECTION_CONFIG =
  ModelSelectionConfig(
    sections =
      listOf(
        ModelSelectionSection(
          id = LIVE_TRANSLATE_MAIN_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_main_models_title,
          availableCountResId = R.plurals.model_selection_main_models_available,
          selectedCountResId = R.plurals.model_selection_main_models_selected,
          selectedShortCountResId = R.plurals.model_selection_main_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_main_models,
          target = ModelSelectionTarget.MAIN_MODEL,
          infoResId = R.string.livetranslate_model_selection_main_info,
        ),
        ModelSelectionSection(
          id = LIVE_TRANSLATE_ASR_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_asr_models_title,
          availableCountResId = R.plurals.model_selection_asr_models_available,
          selectedCountResId = R.plurals.model_selection_asr_models_selected,
          selectedShortCountResId = R.plurals.model_selection_asr_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_asr_models,
          target = ModelSelectionTarget.ASR_MODEL,
          infoResId = R.string.livetranslate_model_selection_asr_info,
          modelFilter = ::isLiveTranslateAsrModel,
        ),
        ModelSelectionSection(
          id = LIVE_TRANSLATE_TTS_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_tts_models_title,
          availableCountResId = R.plurals.model_selection_tts_models_available,
          selectedCountResId = R.plurals.model_selection_tts_models_selected,
          selectedShortCountResId = R.plurals.model_selection_tts_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_tts_models,
          target = ModelSelectionTarget.TTS_MODEL,
          infoResId = R.string.livetranslate_model_selection_tts_info,
          modelFilter = ::isLiveTranslateTtsModel,
        ),
      ),
    hideSystemSpeechDefaults = false,
  )
