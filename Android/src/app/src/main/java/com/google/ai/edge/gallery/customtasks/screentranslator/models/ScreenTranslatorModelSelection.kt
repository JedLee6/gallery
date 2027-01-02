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

package com.google.ai.edge.gallery.customtasks.screentranslator.models

import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.offlinelens.models.isOfflineLensOcrModel
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionSection
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.ModelType

/** Section ID for the required OCR text spotting model (`PP-OCRv6` ONNX or `PaddleOCR-VL-1.6`). */
const val SCREEN_TRANSLATOR_OCR_SECTION_ID = "screen_translator_ocr"

internal fun isScreenTranslatorOcrModel(model: Model): Boolean = isOfflineLensOcrModel(model)

internal fun isScreenTranslatorTranslationModel(model: Model): Boolean =
  model.modelType == ModelType.TASK && !isScreenTranslatorOcrModel(model)

/**
 * Model selection configuration for **Screen Translator**:
 * - Requires an on-device OCR model (`PP-OCRv6` ONNX or `PaddleOCR-VL-1.6`) to recognize screen
 *   text across games, manga, images, and uncopyable UI views.
 * - Optional translation AI model (`Hy-MT3-1.8B`, `VoxNexus-MT-0.6B`, `Qwen3`, `Gemma`, etc.) is
 *   chosen and switched directly inside Screen Translator (with "Copy Only" supported without one).
 */
val SCREEN_TRANSLATOR_MODEL_SELECTION_CONFIG =
  ModelSelectionConfig(
    sections =
      listOf(
        ModelSelectionSection(
          id = SCREEN_TRANSLATOR_OCR_SECTION_ID,
          titleResId = R.string.screentranslator_model_section_ocr_title,
          availableCountResId = R.plurals.model_selection_main_models_available,
          selectedCountResId = R.plurals.model_selection_main_models_selected,
          selectedShortCountResId = R.plurals.model_selection_main_models_selected_short,
          emptyMessageResId = R.string.screentranslator_model_section_ocr_empty,
          target = ModelSelectionTarget.MAIN_MODEL,
          infoResId = R.string.screentranslator_model_section_ocr_info,
          modelFilter = ::isScreenTranslatorOcrModel,
          requiredCount = 1,
        ),
      ),
    hideSystemSpeechDefaults = false,
  )
