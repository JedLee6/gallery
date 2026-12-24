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

package com.google.ai.edge.gallery.ui.common

import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryWarningTest {

  private val fourGbBytes = 4L * 1024L * 1024L * 1024L
  private val eightGbBytes = 8L * 1024L * 1024L * 1024L

  @Test
  fun isGemma4Model_matchesAllGemma4Variants() {
    assertTrue(isGemma4Model(Model(name = "Gemma-4-E2B-it", declaredModelType = ModelType.TASK)))
    assertTrue(isGemma4Model(Model(name = "Gemma-4-E4B-it", declaredModelType = ModelType.TASK)))
    assertTrue(isGemma4Model(Model(name = "Gemma-4-12B-it", declaredModelType = ModelType.TASK)))
    assertTrue(isGemma4Model(Model(name = "Gemma-4-26B-A4B-it", declaredModelType = ModelType.TASK)))
    assertTrue(
      isGemma4Model(
        Model(
          name = "Custom variant",
          modelId = "litert-community/gemma-4-E4B-it-litert-lm",
          declaredModelType = ModelType.TASK,
        )
      )
    )
    assertFalse(isGemma4Model(Model(name = "Gemma-3n-E4B-it", declaredModelType = ModelType.TASK)))
    assertFalse(isGemma4Model(Model(name = "Qwen3.5-2B-VL", declaredModelType = ModelType.TASK)))
  }

  @Test
  fun isMemoryLowForDeviceMemBytes_neverBlocksGemma4Models() {
    val gemma4ModelWithMinMem =
      Model(
        name = "Gemma-4-26B-A4B-it",
        minDeviceMemoryInGb = 24,
        declaredModelType = ModelType.TASK,
      )
    assertFalse(isMemoryLowForDeviceMemBytes(gemma4ModelWithMinMem, deviceMemBytes = fourGbBytes))
  }

  @Test
  fun isMemoryLowForDeviceMemBytes_keepsMemoryCheckForNonGemma4Models() {
    val qwenVlModel =
      Model(
        name = "Qwen3.5-2B-VL",
        minDeviceMemoryInGb = 8,
        declaredModelType = ModelType.TASK,
      )
    assertTrue(isMemoryLowForDeviceMemBytes(qwenVlModel, deviceMemBytes = fourGbBytes))
    assertFalse(isMemoryLowForDeviceMemBytes(qwenVlModel, deviceMemBytes = eightGbBytes))
  }
}
