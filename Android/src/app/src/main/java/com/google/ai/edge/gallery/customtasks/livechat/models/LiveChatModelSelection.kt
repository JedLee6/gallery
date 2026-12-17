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

package com.google.ai.edge.gallery.customtasks.livechat.models

import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelSelectionConfig
import com.google.ai.edge.gallery.data.ModelSelectionSection
import com.google.ai.edge.gallery.data.ModelSelectionTarget
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.services.asr.AsrEngineType
import com.google.ai.edge.gallery.services.asr.AsrModelRegistry

/** Section ID for the Live Chat main LLM model. */
const val LIVE_CHAT_MAIN_MODEL_SECTION_ID = "live_chat_main"

/** Section ID for the Live Chat speech recognition (ASR) model. */
const val LIVE_CHAT_ASR_MODEL_SECTION_ID = "live_chat_asr"

/** Section ID for the Live Chat text-to-speech (TTS) model. */
const val LIVE_CHAT_TTS_MODEL_SECTION_ID = "live_chat_tts"

/**
 * Whether [model] is a speech recognition model selectable in Live Chat's ASR section.
 *
 * Auto-detect engines (notably "ML Kit ASR (Advanced)", `mlkit_asr_advanced`) are deliberately
 * included: unlike Basic's per-language packs they recognize several languages with one model, so
 * a hands-free conversation can switch language without leaving the page to change settings.
 * Device/SDK availability is decided by the model gate and `checkStatus()`, not by this filter.
 */
internal fun isLiveChatAsrModel(model: Model): Boolean = model.modelType == ModelType.ASR

/** Whether the ASR engine behind [modelId] detects the spoken language automatically. */
internal fun isLiveChatAutoDetectAsrEngine(modelId: String): Boolean =
  AsrModelRegistry.resolveEngineType(modelId)?.let {
    AsrModelRegistry.metadataFor(it).isLanguageAutoDetected
  } ?: false

/** String resource naming the ASR engine backing [modelId], for Live Chat status UI. */
internal fun liveChatAsrEngineLabelRes(modelId: String): Int =
  when (AsrModelRegistry.resolveEngineType(modelId)) {
    AsrEngineType.MLKIT_ADVANCED -> R.string.asr_engine_mlkit_advanced
    AsrEngineType.MLKIT_BASIC -> R.string.asr_engine_mlkit_basic
    AsrEngineType.SPEECH_PROCESSOR -> R.string.asr_engine_speech_processor
    AsrEngineType.SYSTEM_DEFAULT,
    null -> R.string.asr_engine_system_default
  }

/** Whether [model] is a text-to-speech model selectable in Live Chat's TTS section. */
internal fun isLiveChatTtsModel(model: Model): Boolean = model.modelType == ModelType.TTS

/**
 * Model selection configuration for Live Chat: allows picking any LLM main model, any ASR model
 * (including System ASR, ML Kit, Parakeet, or Gemma ASR), and any TTS model.
 */
val LIVE_CHAT_MODEL_SELECTION_CONFIG =
  ModelSelectionConfig(
    sections =
      listOf(
        ModelSelectionSection(
          id = LIVE_CHAT_MAIN_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_main_models_title,
          availableCountResId = R.plurals.model_selection_main_models_available,
          selectedCountResId = R.plurals.model_selection_main_models_selected,
          selectedShortCountResId = R.plurals.model_selection_main_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_main_models,
          target = ModelSelectionTarget.MAIN_MODEL,
          infoResId = R.string.livechat_model_selection_main_info,
        ),
        ModelSelectionSection(
          id = LIVE_CHAT_ASR_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_asr_models_title,
          availableCountResId = R.plurals.model_selection_asr_models_available,
          selectedCountResId = R.plurals.model_selection_asr_models_selected,
          selectedShortCountResId = R.plurals.model_selection_asr_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_asr_models,
          target = ModelSelectionTarget.ASR_MODEL,
          infoResId = R.string.livechat_model_selection_asr_info,
          modelFilter = ::isLiveChatAsrModel,
        ),
        ModelSelectionSection(
          id = LIVE_CHAT_TTS_MODEL_SECTION_ID,
          titleResId = R.string.model_selection_tts_models_title,
          availableCountResId = R.plurals.model_selection_tts_models_available,
          selectedCountResId = R.plurals.model_selection_tts_models_selected,
          selectedShortCountResId = R.plurals.model_selection_tts_models_selected_short,
          emptyMessageResId = R.string.model_selection_no_tts_models,
          target = ModelSelectionTarget.TTS_MODEL,
          infoResId = R.string.livechat_model_selection_tts_info,
          modelFilter = ::isLiveChatTtsModel,
        ),
      ),
    hideSystemSpeechDefaults = false,
  )
