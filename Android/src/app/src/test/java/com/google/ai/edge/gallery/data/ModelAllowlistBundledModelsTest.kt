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
        // LLMs
        "Gemma-4-E2B-it",
        "Gemma-4-E4B-it",
        "Gemma-3n-E2B-it",
        "Gemma-3n-E4B-it",
        "Gemma3-1B-IT",
        "Qwen3.5-2B-VL",
        "Qwen3.5-2B",
        "Qwen3.5-4B",
        // ASR
        "ML Kit ASR (Basic)",
        "Parakeet TDT 0.6B ASR",
        "Parakeet Ultra 0.6B (ONNX)",
        "Cohere Transcribe 2.0 Nano (ONNX)",
        "Cohere Transcribe 2.0 (ONNX)",
        "Fun-ASR-Nano-2512",
        "Qwen3-ASR 0.6B",
        "Qwen3-ASR 1.7B",
        "Granite Speech 5.0 2B ASR",
        "Canary 1B v2 (ONNX)",
        "Canary 180M Flash (ONNX)",
        "Whisper Large v3 Turbo (int4)",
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
        "Gemma-4-12B-it",
        "Gemma-4-26B-A4B-it",
        "Qwen3.5-0.8B-VL",
        "Qwen3.5-0.8B",
        "PaddleOCR-VL-1.6",
        "PaddleOCR-VL-1.6 (INT8)",
        "PP-OCRv6_small",
        "PP-OCRv6_tiny",
        "PP-OCRv6_medium",
        "EmbeddingGemma-2",
        "TinyGarden-270M",
        "MobileActions-270M",
        "Magic touch",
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
            bundled.models.find { it.name == "Gemma-4-E2B-it" }!!.copy(name = "Gemma-4-12B-it"),
            bundled.models.find { it.name == "Qwen3.5-2B" }!!.copy(name = "Qwen3.5-0.8B"),
          )
      )

    val merged =
      mergeMissingBundledModels(
        allowlist = staleRemote,
        bundledAllowlist = bundled,
      )
    assertEquals(bundled.models.map { it.name }, merged.models.map { it.name })
    assertFalse(merged.models.any { it.name == "Gemma-4-12B-it" })
    assertFalse(merged.models.any { it.name == "Qwen3.5-0.8B" })
  }
}
