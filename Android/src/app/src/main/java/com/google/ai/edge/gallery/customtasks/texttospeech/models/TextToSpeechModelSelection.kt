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

package com.google.ai.edge.gallery.customtasks.texttospeech.models

import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionSection
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.ModelType

/** Section ID for the required TTS speech synthesis model in Text to Speech. */
const val TEXT_TO_SPEECH_TTS_MODEL_SECTION_ID = "text_to_speech_tts"

internal fun isTextToSpeechModel(model: Model): Boolean = model.modelType == ModelType.TTS

/**
 * Model selection configuration for Text to Speech: lists the built-in Android System TTS and all
 * downloadable/on-device TTS models so the user can choose and download their preferred voice
 * synthesis model.
 */
val TEXT_TO_SPEECH_MODEL_SELECTION_CONFIG =
  ModelSelectionConfig(
    sections =
      listOf(
        ModelSelectionSection(
          id = TEXT_TO_SPEECH_TTS_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_tts_models_title,
          availableCountResId = R.plurals.model_selection_tts_models_available,
          selectedCountResId = R.plurals.model_selection_tts_models_selected,
          selectedShortCountResId = R.plurals.model_selection_tts_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_tts_models,
          target = ModelSelectionTarget.TTS_MODEL,
          infoResId = R.string.tts_feature_model_selection_info,
          modelFilter = ::isTextToSpeechModel,
          requiredCount = 1,
        )
      ),
    hideSystemSpeechDefaults = false,
  )
