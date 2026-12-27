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

package com.google.ai.edge.gallery.services.asr

import com.google.ai.edge.gallery.data.Accelerator
import com.google.ai.edge.gallery.data.AsrProfile
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.ui.llmchat.LlmChatModelHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrLanguageControlModeTest {

  @Test
  fun resolvesLanguageControlModePerModel() {
    val granite =
      Model(
        name = "Granite Speech 5.0 2B ASR",
        modelId = "litert-community/granite-speech-5.0-2b",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("en-US", "fr-FR", "de-DE", "es-ES", "pt-PT", "ja-JP")),
      )
    val qwen3 =
      Model(
        name = "Qwen3-ASR 0.6B",
        modelId = "litert-community/Qwen3-ASR-0.6B",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("zh-CN", "en-US", "de-DE", "ja-JP")),
      )
    val parakeet =
      Model(
        name = "Parakeet TDT 0.6B ASR",
        modelId = "litert-community/parakeet-tdt-0.6b-v3",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("en-US", "de-DE", "fr-FR")),
      )
    val mlKitBasic =
      Model(
        name = "ML Kit ASR (Basic)",
        modelId = AsrModelIdentifier.MLKIT_BASIC,
        declaredModelType = ModelType.ASR,
      )
    val systemAsr =
      Model(
        name = "System Default",
        modelId = AsrModelIdentifier.SYSTEM_DEFAULT,
        declaredModelType = ModelType.ASR,
      )

    assertEquals(
      AsrLanguageControlMode.AUTO_OR_FORCED,
      AsrModelRegistry.languageControlMode(granite.modelId, granite),
    )
    assertEquals(
      AsrLanguageControlMode.AUTO_DETECT_ONLY,
      AsrModelRegistry.languageControlMode(qwen3.modelId, qwen3),
    )
    assertEquals(
      AsrLanguageControlMode.AUTO_DETECT_ONLY,
      AsrModelRegistry.languageControlMode(parakeet.modelId, parakeet),
    )
    assertEquals(
      AsrLanguageControlMode.FORCED_SINGLE,
      AsrModelRegistry.languageControlMode(mlKitBasic.modelId, mlKitBasic),
    )
    assertEquals(
      AsrLanguageControlMode.FORCED_SINGLE,
      AsrModelRegistry.languageControlMode(systemAsr.modelId, systemAsr),
    )
    assertTrue(AsrDefaults.isAutoDetectLanguageCode("auto"))
    assertFalse(AsrDefaults.isAutoDetectLanguageCode("de-DE"))
  }

  @Test
  fun resolvesLanguageControlAndClassificationForNewAsrModels() {
    val cohere20 =
      Model(
        name = "Cohere Transcribe 2.0 ASR",
        modelId = "litert-community/cohere-transcribe-2.0",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("en-US")),
      )
    val qwen17b =
      Model(
        name = "Qwen3-ASR 1.7B",
        modelId = "litert-community/Qwen3-ASR-1.7B",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("zh-CN", "en-US", "ja-JP")),
      )
    val funAsrNano =
      Model(
        name = "Fun-ASR-Nano-2512",
        modelId = "litert-community/Fun-ASR-Nano-2512",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("zh-CN", "en-US", "ja-JP")),
      )
    val whisperTurbo =
      Model(
        name = "Whisper Large v3 Turbo (int4)",
        modelId = "litert-community/whisper-large-v3-turbo",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("en-US", "zh-CN", "ja-JP")),
      )

    assertEquals(
      AsrLanguageControlMode.FORCED_SINGLE,
      AsrModelRegistry.languageControlMode(cohere20.modelId, cohere20),
    )
    assertEquals(
      AsrLanguageControlMode.AUTO_OR_FORCED,
      AsrModelRegistry.languageControlMode(qwen17b.modelId, qwen17b),
    )
    assertEquals(
      AsrLanguageControlMode.AUTO_OR_FORCED,
      AsrModelRegistry.languageControlMode(funAsrNano.modelId, funAsrNano),
    )
    assertEquals(
      AsrLanguageControlMode.AUTO_OR_FORCED,
      AsrModelRegistry.languageControlMode(whisperTurbo.modelId, whisperTurbo),
    )

    assertTrue(AsrModelRegistry.isQwen3Asr17bModel("Qwen3-ASR-1.7B.litertlm"))
    assertFalse(AsrModelRegistry.isQwen3Asr17bModel("qwen3_asr_0.6b_5s_i8.litertlm"))
    assertTrue(AsrModelRegistry.isFunAsrNanoModel("Fun-ASR-Nano-2512.litertlm"))
    assertTrue(AsrModelRegistry.isWhisperTfliteModel("whisper_large_v3_turbo_30s_i4.tflite"))
  }

  @Test
  fun resolvesLanguageControlAndClassificationForOnnxAsrModels() {
    val cohereNanoOnnx =
      Model(
        name = "Cohere Transcribe 2.0 Nano (ONNX)",
        modelId = "csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = AsrModelRegistry.COHERE_2_SUPPORTED_LOCALES),
      )
    val cohere20Onnx =
      Model(
        name = "Cohere Transcribe 2.0 (ONNX)",
        modelId = "hpal007/cohere-transcribe-2.0-onnx-int8",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = AsrModelRegistry.COHERE_2_SUPPORTED_LOCALES),
      )
    val cohereNanoLitert =
      Model(
        name = "Cohere Transcribe 2 Nano ASR",
        modelId = "litert-community/cohere-transcribe-2.0-nano",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("en-US")),
      )
    val parakeetUltraOnnx =
      Model(
        name = "Parakeet Ultra 0.6B (ONNX)",
        modelId = "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-ultra-int8",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("en-US", "de-DE", "fr-FR")),
      )
    val parakeetPrimelineDe =
      Model(
        name = "Parakeet Primeline DE (ONNX)",
        modelId = "Buttermilk03/parakeet-primeline-onnx",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("de-DE")),
      )
    val canary1BOnnx =
      Model(
        name = "Canary 1B v2 (ONNX)",
        modelId = "istupakov/canary-1b-v2-onnx",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("en-US", "de-DE", "fr-FR")),
      )
    val canary180mOnnx =
      Model(
        name = "Canary 180M Flash (ONNX)",
        modelId = "istupakov/canary-180m-flash-onnx",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = AsrModelRegistry.CANARY_180M_SUPPORTED_LOCALES),
      )

    assertEquals(
      AsrLanguageControlMode.AUTO_OR_FORCED,
      AsrModelRegistry.languageControlMode(cohereNanoOnnx.modelId, cohereNanoOnnx),
    )
    assertEquals(
      AsrLanguageControlMode.AUTO_OR_FORCED,
      AsrModelRegistry.languageControlMode(cohere20Onnx.modelId, cohere20Onnx),
    )
    assertEquals(
      AsrLanguageControlMode.FORCED_SINGLE,
      AsrModelRegistry.languageControlMode(cohereNanoLitert.modelId, cohereNanoLitert),
    )
    assertEquals(
      AsrLanguageControlMode.AUTO_DETECT_ONLY,
      AsrModelRegistry.languageControlMode(parakeetUltraOnnx.modelId, parakeetUltraOnnx),
    )
    assertEquals(
      AsrLanguageControlMode.FORCED_SINGLE,
      AsrModelRegistry.languageControlMode(parakeetPrimelineDe.modelId, parakeetPrimelineDe),
    )
    assertEquals(
      AsrLanguageControlMode.FORCED_SINGLE,
      AsrModelRegistry.languageControlMode(canary1BOnnx.modelId, canary1BOnnx),
    )
    assertEquals(
      AsrLanguageControlMode.FORCED_SINGLE,
      AsrModelRegistry.languageControlMode(canary180mOnnx.modelId, canary180mOnnx),
    )

    assertTrue(AsrModelRegistry.isCohereOnnxModel("cohere-encoder.int8.onnx"))
    assertTrue(AsrModelRegistry.isCohereOnnxModel("hpal007/cohere-transcribe-2.0-onnx-int8"))
    assertTrue(AsrModelRegistry.isCohereOnnxModel("Cohere Transcribe 2.0 (ONNX)"))
    assertTrue(AsrModelRegistry.isParakeetOnnxModel("Parakeet Primeline DE (ONNX)"))
    assertTrue(AsrModelRegistry.isParakeetOnnxModel("parakeet-primeline-onnx"))
    assertFalse(AsrModelRegistry.isParakeetOnnxModel("litert-community/parakeet-tdt-0.6b-v3"))
    assertTrue(
      AsrModelRegistry.isParakeetOnnxModel(
        "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-ultra-int8"
      )
    )
    assertTrue(AsrModelRegistry.isCanaryOnnxModel("istupakov/canary-1b-v2-onnx"))
    assertTrue(AsrModelRegistry.isCanaryOnnxModel("Canary 180M Flash (ONNX)"))
    assertTrue(AsrModelRegistry.isCanaryOnnxModel("istupakov/canary-180m-flash-onnx"))
    assertFalse(AsrModelRegistry.isCanaryOnnxModel("Buttermilk03/parakeet-primeline-onnx"))

    val nemotron =
      Model(
        name = "Nemotron 3.5 Streaming 0.6B (LiteRT)",
        modelId = "litert-community/nemotron-3.5-asr-streaming-0.6b",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = AsrModelRegistry.NEMOTRON_3_5_SUPPORTED_LOCALES),
      )
    val whisperLargeV3Int8 =
      Model(
        name = "Whisper Large v3 (int8)",
        modelId = "litert-community/whisper-large-v3",
        declaredModelType = ModelType.ASR,
        asrProfile = AsrProfile(languages = listOf("en-US", "de-DE", "ja-JP")),
      )
    assertEquals(
      AsrLanguageControlMode.AUTO_OR_FORCED,
      AsrModelRegistry.languageControlMode(nemotron.modelId, nemotron),
    )
    assertEquals(
      AsrLanguageControlMode.AUTO_OR_FORCED,
      AsrModelRegistry.languageControlMode(whisperLargeV3Int8.modelId, whisperLargeV3Int8),
    )
    assertTrue(AsrModelRegistry.isNemotronTfliteModel("nemotron_asr_conformer_f16.tflite"))
    assertFalse(AsrModelRegistry.isWhisperTfliteModel("nemotron_asr_conformer_f16.tflite"))
    assertTrue(AsrModelRegistry.isWhisperTfliteModel("whisper_large_v3_30s_i8.tflite"))

    assertEquals(
      listOf(Accelerator.GPU, Accelerator.CPU),
      LlmChatModelHelper.resolveCandidateEngineAccelerators(
        preferred = Accelerator.GPU,
        supportedAccelerators = listOf(Accelerator.GPU, Accelerator.CPU),
      ),
    )
    assertEquals(
      listOf(Accelerator.GPU),
      LlmChatModelHelper.resolveCandidateEngineAccelerators(
        preferred = Accelerator.GPU,
        supportedAccelerators = listOf(Accelerator.GPU),
      ),
    )
    assertEquals(
      listOf(Accelerator.CPU),
      LlmChatModelHelper.resolveCandidateEngineAccelerators(
        preferred = Accelerator.CPU,
        supportedAccelerators = listOf(Accelerator.GPU, Accelerator.CPU),
      ),
    )
  }
}
