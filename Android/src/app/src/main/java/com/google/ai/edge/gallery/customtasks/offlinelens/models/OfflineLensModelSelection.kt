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

package com.google.ai.edge.gallery.customtasks.offlinelens.models

import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionSection
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.runtime.voxnexus.isVoxNexusMtModel

/** Section ID for the required OCR text spotting model (`PP-OCRv6` ONNX or `PaddleOCR-VL-1.6`). */
const val OFFLINE_LENS_OCR_MODEL_SECTION_ID = "offline_lens_ocr"

/** Section ID for the optional TTS voice model used by Listen. */
const val OFFLINE_LENS_TTS_MODEL_SECTION_ID = "offline_lens_tts"

/** Returns `true` when [model] runs the native ONNX two-stage PP-OCRv6 (`det` + `rec`) pipeline. */
internal fun isPpOcrV6OnnxModel(model: Model): Boolean =
  !isVoxNexusMtModel(model) &&
    (model.name.contains("PP-OCRv6", ignoreCase = true) ||
      model.modelId.contains("PP-OCRv6", ignoreCase = true) ||
      (model.supportImage && model.downloadInfo.downloadFileName.endsWith(".onnx", ignoreCase = true)))

/** Accepts PaddleOCR-VL-1.6, PP-OCRv6 ONNX models, or user-imported custom OCR models. */
internal fun isOfflineLensOcrModel(model: Model): Boolean =
  model.modelType == ModelType.TASK &&
    model.supportImage &&
    (model.name.contains("PaddleOCR", ignoreCase = true) ||
      isPpOcrV6OnnxModel(model) ||
      model.downloadInfo.imported)

/** Accepts selectable TTS engines for Offline Lens "Listen" playback. */
internal fun isOfflineLensTtsModel(model: Model): Boolean = model.modelType == ModelType.TTS

/** Returns `true` when [model] is a multimodal VLM usable for "Ask AI about this image/crop". */
internal fun isOfflineLensVisionAiModel(model: Model): Boolean =
  model.modelType == ModelType.TASK && model.supportImage && !isOfflineLensOcrModel(model)

/**
 * Returns `true` when [model] can answer free-form "Ask AI" queries in Offline Lens (either
 * multimodal VLMs with direct vision input or general LLMs grounded by extracted OCR text).
 */
internal fun isOfflineLensAskAiModel(model: Model): Boolean =
  model.modelType == ModelType.TASK && !isOfflineLensOcrModel(model) && !isVoxNexusMtModel(model)

/** Returns `true` when [model] can translate recognized text offline in Offline Lens. */
internal fun isOfflineLensTranslatorModel(model: Model): Boolean =
  model.modelType == ModelType.TASK && !isOfflineLensOcrModel(model)

/** Sorts multimodal vision VLMs before text-only LLMs so Ask AI picks VLMs by default. */
internal fun rankOfflineLensAiModels(models: List<Model>): List<Model> =
  models.filter(::isOfflineLensAskAiModel).sortedWith(
    compareByDescending<Model> { isOfflineLensVisionAiModel(it) }.thenBy { it.name.lowercase() }
  )

/**
 * Model selection configuration for Offline Lens:
 * - Requires a PaddleOCR-VL-1.6 model (`requiredCount = 1`) for pure offline `Spotting:` OCR.
 * - Optionally lets the user pick any TTS model (`requiredCount = 0`) for reading spotted text aloud.
 */
val OFFLINE_LENS_MODEL_SELECTION_CONFIG =
  ModelSelectionConfig(
    sections =
      listOf(
        ModelSelectionSection(
          id = OFFLINE_LENS_OCR_MODEL_SECTION_ID,
          titleResId = R.string.offline_lens_model_section_ocr_title,
          availableCountResId = R.plurals.model_selection_main_models_available,
          selectedCountResId = R.plurals.model_selection_main_models_selected,
          selectedShortCountResId = R.plurals.model_selection_main_models_selected_short,
          emptyMessageResId = R.string.offline_lens_model_section_ocr_empty,
          target = ModelSelectionTarget.MAIN_MODEL,
          infoResId = R.string.offline_lens_model_section_ocr_info,
          modelFilter = ::isOfflineLensOcrModel,
          requiredCount = 1,
        ),
        ModelSelectionSection(
          id = OFFLINE_LENS_TTS_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_tts_models_title,
          availableCountResId = R.plurals.model_selection_tts_models_available,
          selectedCountResId = R.plurals.model_selection_tts_models_selected,
          selectedShortCountResId = R.plurals.model_selection_tts_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_tts_models,
          target = ModelSelectionTarget.TTS_MODEL,
          infoResId = R.string.offline_lens_model_section_tts_info,
          modelFilter = ::isOfflineLensTtsModel,
          requiredCount = 0,
        ),
      ),
    hideSystemSpeechDefaults = false,
  )
