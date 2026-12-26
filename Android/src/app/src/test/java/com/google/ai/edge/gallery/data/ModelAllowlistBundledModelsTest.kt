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

package com.google.ai.edge.gallery.data

import com.google.ai.edge.gallery.ui.modelmanager.mergeMissingBundledModels
import com.google.gson.Gson
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelAllowlistBundledModelsTest {

  private fun resolveRepoFile(relativeFromAndroidApp: String, relativeFromRepoRoot: String): File {
    val candidates =
      listOf(
        File(relativeFromAndroidApp),
        File("../../$relativeFromRepoRoot"),
        File(relativeFromRepoRoot),
      )
    return candidates.firstOrNull { it.isFile }
      ?: error("Missing file in ${candidates.map { it.path }}")
  }

  private fun loadAllowlist(file: File): ModelAllowlist =
    Gson().fromJson(file.readText(), ModelAllowlist::class.java)

  @Test
  fun bundledAndMirrorAllowlists_areIdenticalAndContainNewMultimodalLlms() {
    val bundledFile =
      resolveRepoFile(
        relativeFromAndroidApp = "src/main/assets/model_allowlist.json",
        relativeFromRepoRoot = "Android/src/app/src/main/assets/model_allowlist.json",
      )
    val mirrorFile =
      resolveRepoFile(
        relativeFromAndroidApp = "../../../model_allowlists/1_0_24.json",
        relativeFromRepoRoot = "model_allowlists/1_0_24.json",
      )

    assertEquals(bundledFile.readText(), mirrorFile.readText())

    val allowlist = loadAllowlist(bundledFile)
    val byName = allowlist.models.associateBy { it.name }

    val gemmaE2b = byName["Gemma-4-E2B-it"]
    assertNotNull(gemmaE2b)
    assertNull(gemmaE2b!!.toModel(soc = "")!!.minDeviceMemoryInGb)

    val gemmaE4b = byName["Gemma-4-E4B-it"]
    assertNotNull(gemmaE4b)
    assertNull(gemmaE4b!!.toModel(soc = "")!!.minDeviceMemoryInGb)
    // Even if a remote allowlist specifies minDeviceMemoryInGb, toModel() strips it for Gemma 4.
    assertNull(gemmaE4b.copy(minDeviceMemoryInGb = 12).toModel(soc = "")!!.minDeviceMemoryInGb)

    val gemma12b = byName["Gemma-4-12B-it"]
    assertNotNull(gemma12b)
    val gemma12bModel = gemma12b!!.toModel(soc = "")!!
    assertEquals(
      "https://huggingface.co/litert-community/gemma-4-12B-it-litert-lm/resolve/605165c0f60f56592983fdf2a4a46af608ff37a0/gemma-4-12B-it.litertlm?download=true",
      gemma12bModel.downloadInfo.url,
    )
    assertEquals(6_883_278_368L, gemma12bModel.downloadInfo.sizeInBytes)
    assertNull(gemma12bModel.minDeviceMemoryInGb)
    assertTrue(gemma12bModel.supportImage)
    assertTrue(gemma12bModel.supportAudio)
    assertTrue(gemma12bModel.capabilities.contains(ModelCapability.LLM_THINKING))
    assertTrue(gemma12bModel.capabilities.contains(ModelCapability.SPECULATIVE_DECODING))
    assertTrue(gemma12b.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_CHAT))
    assertTrue(gemma12b.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_ASK_IMAGE))
    assertTrue(gemma12b.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_ASK_AUDIO))

    val gemma26b = byName["Gemma-4-26B-A4B-it"]
    assertNotNull(gemma26b)
    val gemma26bModel = gemma26b!!.toModel(soc = "")!!
    assertEquals(
      "https://huggingface.co/litert-community/gemma-4-26B-A4B-it-litert-lm/resolve/788bd329d7d49457da2750fc83897fb99abce641/gemma-4-26B-A4B-it.litertlm?download=true",
      gemma26bModel.downloadInfo.url,
    )
    assertEquals(16_906_960_896L, gemma26bModel.downloadInfo.sizeInBytes)
    assertNull(gemma26bModel.minDeviceMemoryInGb)
    assertTrue(gemma26bModel.supportImage)
    assertFalse(gemma26bModel.supportAudio)
    assertTrue(gemma26bModel.capabilities.contains(ModelCapability.LLM_THINKING))
    assertTrue(gemma26bModel.capabilities.contains(ModelCapability.SPECULATIVE_DECODING))
    assertTrue(gemma26b.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_ASK_IMAGE))
    assertFalse(gemma26b.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_ASK_AUDIO))

    val qwenVl = byName["Qwen3.5-2B-VL"]
    assertNotNull(qwenVl)
    val qwenVlModel = qwenVl!!.toModel(soc = "")!!
    assertEquals(
      "https://huggingface.co/litert-community/Qwen3.5-2B/resolve/fdb1d1b6e0386a28c8261c1bfba0c82f2cb7e680/Qwen3.5-2B-VL_int8.litertlm?download=true",
      qwenVlModel.downloadInfo.url,
    )
    assertEquals(3_152_429_056L, qwenVlModel.downloadInfo.sizeInBytes)
    assertEquals(8, qwenVlModel.minDeviceMemoryInGb)
    assertTrue(qwenVlModel.supportImage)
    assertFalse(qwenVlModel.supportAudio)
    assertEquals(1, qwenVlModel.maxImageCount)
    assertEquals(listOf(Accelerator.CPU, Accelerator.GPU), qwenVlModel.backendSpec.accelerators)
    assertEquals(Accelerator.CPU, qwenVlModel.backendSpec.visionAccelerator)
    assertTrue(qwenVl.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_CHAT))
    assertTrue(qwenVl.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_ASK_IMAGE))

    val qwenText = byName["Qwen3.5-2B"]
    assertNotNull(qwenText)
    val qwenTextModel = qwenText!!.toModel(soc = "")!!
    assertEquals(
      "https://huggingface.co/litert-community/Qwen3.5-2B/resolve/fdb1d1b6e0386a28c8261c1bfba0c82f2cb7e680/Qwen3.5-2B_int8_fp16_gpu_composite_v0200.litertlm?download=true",
      qwenTextModel.downloadInfo.url,
    )
    assertEquals(2_043_740_160L, qwenTextModel.downloadInfo.sizeInBytes)
    assertEquals(6, qwenTextModel.minDeviceMemoryInGb)
    assertFalse(qwenTextModel.supportImage)
    assertFalse(qwenTextModel.supportAudio)
    assertEquals(listOf(Accelerator.GPU, Accelerator.CPU), qwenTextModel.backendSpec.accelerators)
    assertTrue(qwenText.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_CHAT))
    assertFalse(qwenText.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_ASK_IMAGE))

    val qwen08 = byName["Qwen3.5-0.8B"]
    assertNotNull(qwen08)
    val qwen08Model = qwen08!!.toModel(soc = "")!!
    assertEquals(888_635_392L, qwen08Model.downloadInfo.sizeInBytes)
    assertFalse(qwen08Model.supportImage)
    assertTrue(qwen08.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_CHAT))

    val qwen08Vl = byName["Qwen3.5-0.8B-VL"]
    assertNotNull(qwen08Vl)
    val qwen08VlModel = qwen08Vl!!.toModel(soc = "")!!
    assertEquals(1_303_724_032L, qwen08VlModel.downloadInfo.sizeInBytes)
    assertTrue(qwen08VlModel.supportImage)
    assertTrue(qwen08Vl.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_ASK_IMAGE))

    val qwen4 = byName["Qwen3.5-4B"]
    assertNotNull(qwen4)
    val qwen4Model = qwen4!!.toModel(soc = "")!!
    assertEquals(2_399_256_576L, qwen4Model.downloadInfo.sizeInBytes)
    assertTrue(qwen4Model.capabilities.contains(ModelCapability.LLM_THINKING))
    assertTrue(qwen4.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_CHAT))

    val mingTts = byName["Ming-3.0-tts-0.5B (TTS)"]
    assertNotNull(mingTts)
    val mingTtsModel = mingTts!!.toModel(soc = "")!!
    assertEquals(ModelType.TTS, mingTtsModel.modelType)
    assertEquals("ming_3_0_tts_0_5b", mingTtsModel.ttsProfile?.engineModelId)
    assertEquals(11, mingTtsModel.downloadInfo.extraDataFiles.size)

    val supertonicTts = byName["Supertonic 3 TTS (ONNX)"]
    assertNotNull(supertonicTts)
    val supertonicModel = supertonicTts!!.toModel(soc = "")!!
    assertEquals(ModelType.TTS, supertonicModel.modelType)
    assertEquals("Supertone/supertonic-3", supertonicTts.modelId)
    assertEquals("supertonic_tts_onnx", supertonicModel.ttsProfile?.engineModelId)
    assertEquals(31, supertonicModel.ttsProfile?.languages?.size)
    assertEquals(15, supertonicModel.downloadInfo.extraDataFiles.size)

    val paddle = byName["PaddleOCR-VL-1.6"]
    assertNotNull(paddle)
    val paddleModel = paddle!!.toModel(soc = "")!!
    assertEquals(
      "https://huggingface.co/litert-community/PaddleOCR-VL-1.6/resolve/e90af8da87ceb3595aa089d34baa56219780076f/PaddleOCR-VL-1.6.litertlm?download=true",
      paddleModel.downloadInfo.url,
    )
    assertEquals(1_390_542_848L, paddleModel.downloadInfo.sizeInBytes)
    assertTrue(paddleModel.supportImage)
    assertFalse(paddleModel.supportAudio)
    assertTrue(paddle.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_OFFLINE_LENS))

    val paddleInt8 = byName["PaddleOCR-VL-1.6 (INT8)"]
    assertNotNull(paddleInt8)
    val paddleInt8Model = paddleInt8!!.toModel(soc = "")!!
    assertEquals(1_040_351_232L, paddleInt8Model.downloadInfo.sizeInBytes)
    assertTrue(paddleInt8.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_OFFLINE_LENS))

    listOf(
      Triple("PP-OCRv6_tiny", 4_462_639L, 1_780_590L),
      Triple("PP-OCRv6_small", 21_159_378L, 9_880_512L),
      Triple("PP-OCRv6_medium", 76_554_979L, 62_032_837L),
    ).forEach { (ocrName, recBytes, detBytes) ->
      val entry = byName[ocrName]
      assertNotNull(entry)
      val m = entry!!.toModel(soc = "")!!
      assertEquals(recBytes, m.downloadInfo.sizeInBytes)
      assertTrue(m.supportImage)
      assertTrue(m.downloadsViaRepository)
      assertEquals("inference.onnx", m.downloadInfo.downloadFileName)
      assertTrue(entry.taskTypes.orEmpty().contains(BuiltInTaskId.LLM_OFFLINE_LENS))
      val extraNames = m.downloadInfo.extraDataFiles(BuiltInTaskId.LLM_OFFLINE_LENS).map { it.downloadFileName }
      assertEquals(listOf("det.onnx", "det.yml", "rec.yml"), extraNames)
      assertEquals(detBytes, m.downloadInfo.extraDataFiles.first().sizeInBytes)
    }

    data class ExpectedOnnxAsr(
      val name: String,
      val modelId: String,
      val mainFile: String,
      val mainBytes: Long,
      val extraFiles: List<Pair<String, Long>>,
      val languageCount: Int,
      val expectedSingleLang: String? = null,
    )
    listOf(
      ExpectedOnnxAsr(
        name = "Cohere Transcribe 2.0 Nano (ONNX)",
        modelId = "csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8",
        mainFile = "cohere-encoder.int8.onnx",
        mainBytes = 754_558_826L,
        extraFiles = listOf("cohere-decoder.int8.onnx" to 199_935_724L, "tokens.txt" to 207_432L),
        languageCount = 14,
      ),
      ExpectedOnnxAsr(
        name = "Cohere Transcribe 2.0 (ONNX)",
        modelId = "hpal007/cohere-transcribe-2.0-onnx-int8",
        mainFile = "encoder.int8.onnx",
        mainBytes = 3_785_103L,
        extraFiles =
          listOf(
            "encoder.int8.weights" to 2_705_631_232L,
            "decoder.int8.onnx" to 202_169_930L,
            "tokens.txt" to 207_432L,
          ),
        languageCount = 14,
      ),
      ExpectedOnnxAsr(
        name = "Parakeet Ultra 0.6B (ONNX)",
        modelId = "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-ultra-int8",
        mainFile = "encoder.int8.onnx",
        mainBytes = 653_312_951L,
        extraFiles =
          listOf(
            "decoder.int8.onnx" to 11_845_274L,
            "joiner.int8.onnx" to 6_355_277L,
            "tokens.txt" to 93_939L,
          ),
        languageCount = 25,
      ),
      ExpectedOnnxAsr(
        name = "Parakeet Primeline DE (ONNX)",
        modelId = "Buttermilk03/parakeet-primeline-onnx",
        mainFile = "encoder-model-int8.onnx",
        mainBytes = 879_746_906L,
        extraFiles =
          listOf(
            "decoder_joint-model-int8.onnx" to 53_592_358L,
            "vocab.txt" to 93_939L,
            "config.json" to 127L,
          ),
        languageCount = 1,
        expectedSingleLang = "de-DE",
      ),
      ExpectedOnnxAsr(
        name = "Canary 1B v2 (ONNX)",
        modelId = "istupakov/canary-1b-v2-onnx",
        mainFile = "encoder-model.int8.onnx",
        mainBytes = 859_612_949L,
        extraFiles =
          listOf(
            "decoder-model.int8.onnx" to 190_306_760L,
            "vocab.txt" to 208_022L,
            "config.json" to 193L,
          ),
        languageCount = 25,
      ),
      ExpectedOnnxAsr(
        name = "Canary 180M Flash (ONNX)",
        modelId = "istupakov/canary-180m-flash-onnx",
        mainFile = "encoder-model.int8.onnx",
        mainBytes = 133_449_056L,
        extraFiles =
          listOf(
            "decoder-model.int8.onnx" to 85_230_868L,
            "vocab.txt" to 53_555L,
            "config.json" to 193L,
          ),
        languageCount = 4,
      ),
    ).forEach { spec ->
      val entry = byName[spec.name]
      assertNotNull("Missing bundled entry ${spec.name}", entry)
      assertEquals(spec.modelId, entry!!.modelId)
      assertTrue(entry.taskTypes.orEmpty().isEmpty())
      val m = entry.toModel(soc = "")!!
      assertEquals(ModelType.ASR, m.modelType)
      assertEquals(spec.languageCount, m.asrProfile?.languages?.size)
      if (spec.expectedSingleLang != null) {
        assertEquals(listOf(spec.expectedSingleLang), m.asrProfile?.languages)
      }
      assertEquals(spec.mainFile, m.downloadInfo.downloadFileName)
      assertEquals(spec.mainBytes, m.downloadInfo.sizeInBytes)
      assertEquals(listOf(Accelerator.CPU), m.backendSpec.accelerators)
      val extras = m.downloadInfo.extraDataFiles
      assertEquals(
        spec.extraFiles,
        extras.map { it.downloadFileName to it.sizeInBytes },
      )
    }

    data class ExpectedTts(
      val name: String,
      val modelId: String,
      val engineModelId: String,
      val mainFile: String,
      val mainBytes: Long,
      val extraCount: Int,
      val languageCount: Int,
      val defaultVoice: String,
      val voiceIds: List<String>,
    )
    listOf(
      ExpectedTts(
        name = "Audio8-TTS Realistic 0.6B (TTS)",
        modelId = "litert-community/Audio8-TTS-Realistic-0.6b",
        engineModelId = "audio8_tts_realistic_0_6b",
        mainFile = "slow_ar_int8.tflite",
        mainBytes = 558_303_696L,
        extraCount = 8,
        languageCount = 23,
        defaultVoice = "default",
        voiceIds = listOf("default", "en_librispeech_1272", "ja_funasr_example"),
      ),
      ExpectedTts(
        name = "Magpie TTS 357M (ONNX)",
        modelId = "Masterx/magpie-tts-multilingual-357m-ONNX",
        engineModelId = "magpie_tts_multilingual_357m",
        mainFile = "text_encoder_int8.onnx",
        mainBytes = 390_242_041L,
        extraCount = 13,
        languageCount = 10,
        defaultVoice = "sofia",
        voiceIds = listOf("aria", "jason", "john", "leo", "sofia"),
      ),
      ExpectedTts(
        name = "Chatterbox Multilingual (ONNX)",
        modelId = "onnx-community/chatterbox-multilingual-ONNX",
        engineModelId = "chatterbox_multilingual_onnx",
        mainFile = "language_model_q4.onnx",
        mainBytes = 227_911L,
        extraCount = 10,
        languageCount = 23,
        defaultVoice = "default",
        voiceIds = listOf("default"),
      ),
      ExpectedTts(
        name = "Sopro v2 Turbo (LiteRT)",
        modelId = "litert-community/sopro-v2-turbo",
        engineModelId = "sopro_v2_turbo",
        mainFile = "sopro_ar_merged_r6_int8.tflite",
        mainBytes = 55_249_192L,
        extraCount = 19,
        languageCount = 4,
        defaultVoice = "demo_voice",
        voiceIds = listOf("demo_voice"),
      ),
    ).forEach { spec ->
      val entry = byName[spec.name]
      assertNotNull("Missing bundled TTS entry ${spec.name}", entry)
      assertEquals(spec.modelId, entry!!.modelId)
      val m = entry.toModel(soc = "")!!
      assertEquals(ModelType.TTS, m.modelType)
      assertEquals(spec.engineModelId, m.ttsProfile?.engineModelId)
      assertEquals(spec.defaultVoice, m.ttsProfile?.defaultVoiceId)
      assertEquals(spec.voiceIds, m.ttsProfile?.voices?.map { it.id })
      assertEquals(spec.languageCount, m.ttsProfile?.languages?.size)
      assertEquals(spec.mainFile, m.downloadInfo.downloadFileName)
      assertEquals(spec.mainBytes, m.downloadInfo.sizeInBytes)
      assertEquals(spec.extraCount, m.downloadInfo.extraDataFiles.size)
      assertTrue(
        "Expected flat extraDataFiles for ${spec.name}",
        m.downloadInfo.extraDataFiles.none { it.downloadFileName.contains('/') },
      )
    }
  }

  @Test
  fun mergeMissingBundledModels_preservesForkLlmsAndSharedRepoVariantsWithoutDuplicating() {
    val bundledFile =
      resolveRepoFile(
        relativeFromAndroidApp = "src/main/assets/model_allowlist.json",
        relativeFromRepoRoot = "Android/src/app/src/main/assets/model_allowlist.json",
      )
    val bundled = loadAllowlist(bundledFile)
    val remoteWithoutForkModels =
      ModelAllowlist(
        models =
          listOfNotNull(
            bundled.models.find { it.name == "Gemma-4-E2B-it" },
            bundled.models.find { it.name == "Qwen3.5-2B" },
          )
      )

    val merged =
      mergeMissingBundledModels(
        allowlist = remoteWithoutForkModels,
        bundledAllowlist = bundled,
      )
    val names = merged.models.map { it.name }

    assertEquals(1, names.count { it == "Gemma-4-E2B-it" })
    assertEquals(1, names.count { it == "Qwen3.5-2B" })
    assertTrue(names.contains("Gemma-4-12B-it"))
    assertTrue(names.contains("Gemma-4-26B-A4B-it"))
    assertTrue(names.contains("Qwen3.5-0.8B"))
    assertTrue(names.contains("Qwen3.5-0.8B-VL"))
    assertTrue(names.contains("Qwen3.5-4B"))
    assertTrue(names.contains("Ming-3.0-tts-0.5B (TTS)"))
    assertTrue(names.contains("Supertonic 3 TTS (ONNX)"))
    assertTrue(names.contains("Audio8-TTS Realistic 0.6B (TTS)"))
    assertTrue(names.contains("Magpie TTS 357M (ONNX)"))
    assertTrue(names.contains("Chatterbox Multilingual (ONNX)"))
    assertTrue(names.contains("Sopro v2 Turbo (LiteRT)"))
    // Same modelId as Qwen3.5-2B, different modelFile -> still preserved cleanly.
    assertTrue(names.contains("Qwen3.5-2B-VL"))
    assertTrue(names.contains("PaddleOCR-VL-1.6"))
    assertTrue(names.contains("PaddleOCR-VL-1.6 (INT8)"))
    assertTrue(names.contains("PP-OCRv6_tiny"))
    assertTrue(names.contains("PP-OCRv6_small"))
    assertTrue(names.contains("PP-OCRv6_medium"))
    assertTrue(names.contains("Cohere Transcribe 2.0 Nano (ONNX)"))
    assertTrue(names.contains("Cohere Transcribe 2.0 (ONNX)"))
    assertTrue(names.contains("Parakeet Ultra 0.6B (ONNX)"))
    assertTrue(names.contains("Parakeet Primeline DE (ONNX)"))
    assertTrue(names.contains("Canary 1B v2 (ONNX)"))
    assertTrue(names.contains("Canary 180M Flash (ONNX)"))
  }
}
