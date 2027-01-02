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
  fun bundledAndMirrorAllowlists_areIdenticalAndMatchCuratedOrderAndLiveVisibility() {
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
    val expectedNames =
      listOf(
        // LLMs & Vision
        "Gemma-4-E2B-it",
        "Gemma-4-E4B-it",
        "Gemma-4-12B-it",
        "Gemma-4-26B-A4B-it",
        "Gemma-3n-E2B-it",
        "Gemma-3n-E4B-it",
        "Gemma3-1B-IT",
        "Qwen3-0.6B",
        "Qwen3-1.7B",
        "Qwen3.5-2B-VL",
        "Qwen3.5-2B",
        "Qwen3.5-4B",
        "Hy-MT3-1.8B",
        "VoxNexus-MT-0.6B (INT4)",
        "VoxNexus-MT-0.6B (INT8)",
        // Offline Lens OCR
        "PaddleOCR-VL-1.6",
        "PaddleOCR-VL-1.6 (INT8)",
        "PP-OCRv6_small",
        "PP-OCRv6_tiny",
        "PP-OCRv6_medium",
        // Specialized tasks
        "EmbeddingGemma-2",
        "TinyGarden-270M",
        "MobileActions-270M",
        "Magic touch",
        // ASR
        "ML Kit ASR (Basic)",
        "Parakeet TDT 0.6B ASR",
        "Parakeet Ultra 0.6B (ONNX)",
        "Cohere Transcribe 2.0 Nano (ONNX)",
        "Cohere Transcribe 2.0 (ONNX)",
        "Nemotron 3.5 Streaming 0.6B (LiteRT)",
        "Fun-ASR-Nano-2512",
        "Qwen3-ASR 0.6B",
        "Qwen3-ASR 1.7B",
        "Granite Speech 5.0 2B ASR",
        "Canary 1B v2 (ONNX)",
        "Canary 180M Flash (ONNX)",
        "Whisper Large v3 Turbo (int4)",
        "Whisper Large v3 (int8)",
        "ML Kit ASR (Advanced)",
        // TTS (Android System (Built-in) is prepended in TaskModelSelectionViewModel.kt)
        "ML Kit TTS",
        "Kokoro 82M (TTS)",
        "PocketTTS 100M (TTS)",
        "Supertonic 3 TTS (ONNX)",
        "Phonon 31M (TTS)",
        "Qwen3-TTS 0.6B (TTS)",
        "Ming-3.0-tts-0.5B (TTS)",
        "Magpie TTS 357M (ONNX)",
        "Audio8-TTS Realistic 0.6B (TTS)",
      )
    assertEquals(expectedNames, allowlist.models.map { it.name })

    val byName = allowlist.models.associateBy { it.name }

    val removedNames =
      listOf(
        "Qwen3.5-0.8B-VL",
        "Qwen3.5-0.8B",
        "Cohere Transcribe 2 Nano ASR",
        "Cohere Transcribe 2.0 ASR",
        "Parakeet Primeline DE (ONNX)",
        "Chatterbox Multilingual (ONNX)",
        "Sopro v2 Turbo (LiteRT)",
      )
    for (removed in removedNames) {
      assertFalse("Unmentioned model should be removed: $removed", byName.containsKey(removed))
    }

    val gemmaE2b = byName["Gemma-4-E2B-it"]!!
    assertNull(gemmaE2b.toModel(soc = "")!!.minDeviceMemoryInGb)
    val gemmaE4b = byName["Gemma-4-E4B-it"]!!
    assertNull(gemmaE4b.toModel(soc = "")!!.minDeviceMemoryInGb)
    assertNull(gemmaE4b.copy(minDeviceMemoryInGb = 12).toModel(soc = "")!!.minDeviceMemoryInGb)
    val gemma12b = byName["Gemma-4-12B-it"]!!.toModel(soc = "")!!
    assertNull(gemma12b.minDeviceMemoryInGb)
    assertTrue(gemma12b.supportImage)
    assertTrue(gemma12b.supportAudio)
    val gemma26b = byName["Gemma-4-26B-A4B-it"]!!.toModel(soc = "")!!
    assertNull(gemma26b.minDeviceMemoryInGb)
    assertTrue(gemma26b.supportImage)

    val offlineLensModels =
      listOf(
        "PaddleOCR-VL-1.6",
        "PaddleOCR-VL-1.6 (INT8)",
        "PP-OCRv6_small",
        "PP-OCRv6_tiny",
        "PP-OCRv6_medium",
      )
    for (ocrName in offlineLensModels) {
      val ocrEntry = byName[ocrName]!!
      val ocrModel = ocrEntry.toModel(soc = "")!!
      assertTrue(ocrModel.supportImage)
      assertTrue(BuiltInTaskId.LLM_OFFLINE_LENS in ocrEntry.taskTypes.orEmpty())
      assertTrue(BuiltInTaskId.LLM_SCREEN_TRANSLATOR in ocrEntry.taskTypes.orEmpty())
    }
    val embeddingGemma2 = byName["EmbeddingGemma-2"]!!.toModel(soc = "")!!
    assertTrue(BuiltInTaskId.DECISION_LAB in embeddingGemma2.bestForTaskIds)
    assertNotNull(byName["TinyGarden-270M"]!!.toModel(soc = ""))
    assertNotNull(byName["MobileActions-270M"]!!.toModel(soc = ""))
    assertNotNull(byName["Magic touch"]!!.toModel(soc = ""))

    val qwen3_0_6b = byName["Qwen3-0.6B"]!!
    val qwen3_0_6bModel = qwen3_0_6b.toModel(soc = "")!!
    assertFalse(qwen3_0_6bModel.supportImage)
    assertFalse(qwen3_0_6bModel.supportAudio)
    assertTrue(qwen3_0_6bModel.capabilities.contains(ModelCapability.LLM_THINKING))
    assertEquals("Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm", qwen3_0_6bModel.downloadInfo.downloadFileName)
    assertEquals(343_490_560L, qwen3_0_6bModel.downloadInfo.sizeInBytes)
    assertEquals(4, qwen3_0_6bModel.minDeviceMemoryInGb)
    assertEquals(4096, qwen3_0_6bModel.llmProfile?.maxTokens)

    val qwen3_1_7b = byName["Qwen3-1.7B"]!!
    val qwen3_1_7bModel = qwen3_1_7b.toModel(soc = "")!!
    assertFalse(qwen3_1_7bModel.supportImage)
    assertFalse(qwen3_1_7bModel.supportAudio)
    assertTrue(qwen3_1_7bModel.capabilities.contains(ModelCapability.LLM_THINKING))
    assertEquals("Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm", qwen3_1_7bModel.downloadInfo.downloadFileName)
    assertEquals(977_184_032L, qwen3_1_7bModel.downloadInfo.sizeInBytes)
    assertEquals(6, qwen3_1_7bModel.minDeviceMemoryInGb)
    assertEquals(4096, qwen3_1_7bModel.llmProfile?.maxTokens)

    val qwenVl = byName["Qwen3.5-2B-VL"]!!.toModel(soc = "")!!
    assertTrue(qwenVl.supportImage)
    assertFalse(qwenVl.supportAudio)
    assertEquals(1, qwenVl.maxImageCount)

    val qwenText = byName["Qwen3.5-2B"]!!.toModel(soc = "")!!
    assertFalse(qwenText.supportImage)
    val qwen4 = byName["Qwen3.5-4B"]!!.toModel(soc = "")!!
    assertTrue(qwen4.capabilities.contains(ModelCapability.LLM_THINKING))

    val expectedInvisibleInLive =
      setOf(
        "Fun-ASR-Nano-2512",
        "Qwen3-ASR 0.6B",
        "Qwen3-ASR 1.7B",
        "Granite Speech 5.0 2B ASR",
        "Canary 1B v2 (ONNX)",
        "Canary 180M Flash (ONNX)",
        "Whisper Large v3 Turbo (int4)",
        "Whisper Large v3 (int8)",
        "ML Kit ASR (Advanced)",
        "Qwen3-TTS 0.6B (TTS)",
        "Ming-3.0-tts-0.5B (TTS)",
        "Magpie TTS 357M (ONNX)",
        "Audio8-TTS Realistic 0.6B (TTS)",
      )
    for (entry in allowlist.models) {
      val model = entry.toModel(soc = "")
      assertNotNull("Expected toModel() to succeed for ${entry.name}", model)
      val expectedVisible = entry.name !in expectedInvisibleInLive
      assertEquals(
        "Unexpected visibleInLiveFeatures for ${entry.name}",
        expectedVisible,
        model!!.visibleInLiveFeatures,
      )
    }

    val parakeetUltra = byName["Parakeet Ultra 0.6B (ONNX)"]!!
    val parakeetUltraModel = parakeetUltra.toModel(soc = "")!!
    assertEquals(ModelType.ASR, parakeetUltraModel.modelType)
    assertTrue(parakeetUltraModel.visibleInLiveFeatures)
    assertEquals(25, parakeetUltraModel.asrProfile?.languages?.size)
    assertEquals("encoder.int8.onnx", parakeetUltraModel.downloadInfo.downloadFileName)
    assertEquals(653_312_951L, parakeetUltraModel.downloadInfo.sizeInBytes)
    assertEquals(
      listOf(
        "decoder.int8.onnx" to 11_845_274L,
        "joiner.int8.onnx" to 6_355_277L,
        "tokens.txt" to 93_939L,
      ),
      parakeetUltraModel.downloadInfo.extraDataFiles.map { it.downloadFileName to it.sizeInBytes },
    )

    val mlkitAdvanced = byName["ML Kit ASR (Advanced)"]!!
    assertEquals("mlkit_asr_advanced", mlkitAdvanced.requiredDeviceRequirementSet)
    val registry = DeviceRequirementRegistry.from(allowlist)
    assertFalse(registry.isSatisfied("mlkit_asr_advanced", DeviceIdentity(model = "2304FPN6DC", soc = "")))
    assertTrue(registry.isSatisfied("mlkit_asr_advanced", DeviceIdentity(model = "Pixel 10", soc = "")))
    assertTrue(registry.isSatisfied("mlkit_tts", DeviceIdentity(model = "2304FPN6DC", soc = "")))

    val hyMt3 = byName["Hy-MT3-1.8B"]!!
    val hyMt3Model = hyMt3.toModel(soc = "")!!
    assertTrue(hyMt3Model.isLlm)
    assertEquals(ModelType.TASK, hyMt3Model.modelType)
    assertEquals(listOf(Accelerator.GPU, Accelerator.CPU), hyMt3Model.backendSpec.accelerators)
    assertEquals(2048, hyMt3Model.llmProfile?.maxTokens)
    assertEquals(
      listOf(
        BuiltInTaskId.LLM_LIVE_TRANSLATE,
        BuiltInTaskId.LLM_LIVE_CAPTION,
        BuiltInTaskId.LLM_AUDIO_TRANSCRIBE_TRANSLATION,
        BuiltInTaskId.LLM_OFFLINE_LENS,
        BuiltInTaskId.LLM_SCREEN_TRANSLATOR,
      ),
      hyMt3.taskTypes,
    )
    assertFalse(BuiltInTaskId.LLM_CHAT in hyMt3.taskTypes.orEmpty())
    assertFalse(BuiltInTaskId.LLM_LIVE_CHAT in hyMt3.taskTypes.orEmpty())
    assertFalse(BuiltInTaskId.LLM_PROMPT_LAB in hyMt3.taskTypes.orEmpty())

    val voxNexusInt4 = byName["VoxNexus-MT-0.6B (INT4)"]!!
    val voxNexusInt4Model = voxNexusInt4.toModel(soc = "")!!
    assertTrue(voxNexusInt4Model.isLlm)
    assertEquals(ModelType.TASK, voxNexusInt4Model.modelType)
    assertTrue(voxNexusInt4Model.visibleInLiveFeatures)
    assertEquals(listOf(Accelerator.GPU, Accelerator.CPU), voxNexusInt4Model.backendSpec.accelerators)
    assertEquals(512, voxNexusInt4Model.llmProfile?.maxTokens)
    assertEquals("encoder.onnx", voxNexusInt4Model.downloadInfo.downloadFileName)
    assertEquals(843_263L, voxNexusInt4Model.downloadInfo.sizeInBytes)
    assertEquals(
      listOf(
        "decoder.onnx" to 431_829L,
        "shared_weights.data" to 468_433_584L,
        "tokenizer.json" to 15_722_628L,
        "tokenizer_config.json" to 2_025L,
      ),
      voxNexusInt4Model.downloadInfo.extraDataFiles.map { it.downloadFileName to it.sizeInBytes },
    )
    assertEquals(hyMt3.taskTypes, voxNexusInt4.taskTypes)
    assertFalse(BuiltInTaskId.LLM_CHAT in voxNexusInt4.taskTypes.orEmpty())
    assertFalse(BuiltInTaskId.LLM_LIVE_CHAT in voxNexusInt4.taskTypes.orEmpty())

    val voxNexusInt8 = byName["VoxNexus-MT-0.6B (INT8)"]!!
    val voxNexusInt8Model = voxNexusInt8.toModel(soc = "")!!
    assertTrue(voxNexusInt8Model.isLlm)
    assertEquals(ModelType.TASK, voxNexusInt8Model.modelType)
    assertTrue(voxNexusInt8Model.visibleInLiveFeatures)
    assertEquals(listOf(Accelerator.CPU), voxNexusInt8Model.backendSpec.accelerators)
    assertEquals(512, voxNexusInt8Model.llmProfile?.maxTokens)
    assertEquals("encoder.onnx", voxNexusInt8Model.downloadInfo.downloadFileName)
    assertEquals(1_003_672L, voxNexusInt8Model.downloadInfo.sizeInBytes)
    assertEquals(
      listOf(
        "decoder.onnx" to 495_911L,
        "shared_weights.data" to 780_710_983L,
        "tokenizer.json" to 15_722_628L,
        "tokenizer_config.json" to 2_025L,
      ),
      voxNexusInt8Model.downloadInfo.extraDataFiles.map { it.downloadFileName to it.sizeInBytes },
    )
    assertEquals(hyMt3.taskTypes, voxNexusInt8.taskTypes)
    assertFalse(BuiltInTaskId.LLM_CHAT in voxNexusInt8.taskTypes.orEmpty())
    assertFalse(BuiltInTaskId.LLM_LIVE_CHAT in voxNexusInt8.taskTypes.orEmpty())

    val nemotron = byName["Nemotron 3.5 Streaming 0.6B (LiteRT)"]!!
    val nemotronModel = nemotron.toModel(soc = "")!!
    assertEquals(ModelType.ASR, nemotronModel.modelType)
    assertTrue(nemotronModel.visibleInLiveFeatures)
    assertEquals(40, nemotronModel.asrProfile?.languages?.size)
    assertEquals(listOf(Accelerator.GPU, Accelerator.CPU), nemotronModel.backendSpec.accelerators)
    assertEquals("nemotron_asr_conformer_f16.tflite", nemotronModel.downloadInfo.downloadFileName)
    assertEquals(1_182_197_680L, nemotronModel.downloadInfo.sizeInBytes)
    assertEquals(
      listOf(
        "nemotron_asr_mel.tflite" to 964_732L,
        "nemotron_asr_pre.tflite" to 18_402_700L,
        "nemotron_asr_decoder_i8.tflite" to 24_267_072L,
        "tokenizer.json" to 752_051L,
        "processor_config.json" to 2_519L,
      ),
      nemotronModel.downloadInfo.extraDataFiles.map { it.downloadFileName to it.sizeInBytes },
    )

    val whisperV3Int8 = byName["Whisper Large v3 (int8)"]!!
    val whisperV3Int8Model = whisperV3Int8.toModel(soc = "")!!
    assertEquals(ModelType.ASR, whisperV3Int8Model.modelType)
    assertFalse(whisperV3Int8Model.visibleInLiveFeatures)
    assertEquals("whisper_large_v3_30s_i8.tflite", whisperV3Int8Model.downloadInfo.downloadFileName)
    assertEquals(1_631_684_712L, whisperV3Int8Model.downloadInfo.sizeInBytes)
    assertEquals(listOf(Accelerator.GPU, Accelerator.CPU), whisperV3Int8Model.backendSpec.accelerators)
  }

  @Test
  fun mergeMissingBundledModels_enforcesBundledOrderAndDropsRemovedRemoteModels() {
    val bundledFile =
      resolveRepoFile(
        relativeFromAndroidApp = "src/main/assets/model_allowlist.json",
        relativeFromRepoRoot = "Android/src/app/src/main/assets/model_allowlist.json",
      )
    val bundled = loadAllowlist(bundledFile)
    val staleRemote =
      ModelAllowlist(
        models =
          listOfNotNull(
            bundled.models.find { it.name == "Qwen3.5-4B" },
            bundled.models.find { it.name == "Gemma-4-E2B-it" },
            bundled.models.find { it.name == "Qwen3.5-2B-VL" }!!.copy(name = "Qwen3.5-0.8B-VL"),
            bundled.models.find { it.name == "Qwen3.5-2B" }!!.copy(name = "Qwen3.5-0.8B"),
          )
      )

    val merged =
      mergeMissingBundledModels(
        allowlist = staleRemote,
        bundledAllowlist = bundled,
      )
    assertEquals(bundled.models.map { it.name }, merged.models.map { it.name })
    assertFalse(merged.models.any { it.name == "Qwen3.5-0.8B-VL" })
    assertFalse(merged.models.any { it.name == "Qwen3.5-0.8B" })
  }

  @Test
  fun gsonDeserializedExtraDataFiles_withOmittedOrNullTargetTaskTypes_hashCleanlyInMap() {
    val bundledFile =
      resolveRepoFile(
        relativeFromAndroidApp = "src/main/assets/model_allowlist.json",
        relativeFromRepoRoot = "Android/src/app/src/main/assets/model_allowlist.json",
      )
    val allowlist = loadAllowlist(bundledFile)
    val mapByModel = linkedMapOf<Model, List<String>>()
    for (entry in allowlist.models) {
      val model = entry.toModel(soc = "")!!
      mapByModel[model] = entry.taskTypes.orEmpty()
      for (extra in model.downloadInfo.extraDataFiles) {
        extra.isTargeted(BuiltInTaskId.LLM_LIVE_TRANSLATE)
      }
    }
    assertEquals(allowlist.models.size, mapByModel.size)

    val jsonWithOmittedAndNullTargets =
      """
      {
        "name": "VoxNexus-Test",
        "modelId": "csukuangfj/sherpa-onnx-voxnexus-mt-0.6b-int4",
        "modelFile": "encoder.onnx",
        "commitHash": "abc123",
        "description": "test",
        "sizeInBytes": 1234,
        "extraDataFiles": [
          {
            "name": "omitted targets",
            "url": "https://example.com/a",
            "downloadFileName": "a.onnx",
            "sizeInBytes": 10
          },
          {
            "name": "explicit null targets",
            "url": "https://example.com/b",
            "downloadFileName": "b.data",
            "sizeInBytes": 20,
            "targetTaskTypes": null
          }
        ],
        "taskTypes": ["llm_live_translate"]
      }
      """.trimIndent()
    val parsedEntry = Gson().fromJson(jsonWithOmittedAndNullTargets, AllowedModel::class.java)
    val converted = parsedEntry.toModel(soc = "")!!
    val testMap = linkedMapOf<Model, List<String>>()
    testMap[converted] = parsedEntry.taskTypes.orEmpty()
    assertEquals(listOf("llm_live_translate"), testMap[converted])
    assertTrue(converted.downloadInfo.extraDataFiles.all { it.isTargeted("llm_live_translate") })
  }
}
