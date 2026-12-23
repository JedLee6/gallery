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

import com.google.ai.edge.gallery.data.AsrProfile
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelType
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
}
