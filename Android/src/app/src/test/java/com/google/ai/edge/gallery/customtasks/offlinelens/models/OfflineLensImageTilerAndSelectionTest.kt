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

import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelDownloadInfo
import com.google.ai.edge.gallery.data.ModelType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineLensImageTilerAndSelectionTest {

  @Test
  fun planTiles_adaptsToAspectRatioResolutionAndMode() {
    val fastTiles =
      OfflineLensImageTiler.planTiles(1080, 2400, OfflineLensScanMode.SINGLE_PASS)
    assertEquals(1, fastTiles.size)

    val smallSquare =
      OfflineLensImageTiler.planTiles(640, 640, OfflineLensScanMode.AUTO_TILED)
    assertEquals(1, smallSquare.size)

    val tallScreenshot =
      OfflineLensImageTiler.planTiles(1080, 2400, OfflineLensScanMode.AUTO_TILED)
    assertEquals(4, tallScreenshot.size) // 1 coarse + 3 overlapping portrait bands
    assertFalse(tallScreenshot[0].isDetailTile)
    assertTrue(tallScreenshot.drop(1).all { it.isDetailTile })
    assertEquals(0f, tallScreenshot[1].top, 0.001f)
    assertEquals(1f, tallScreenshot.last().bottom, 0.001f)

    val wideLandscape =
      OfflineLensImageTiler.planTiles(2400, 1080, OfflineLensScanMode.AUTO_TILED)
    assertEquals(4, wideLandscape.size) // 1 coarse + 3 overlapping horizontal bands

    val largeCameraPhoto =
      OfflineLensImageTiler.planTiles(1600, 1200, OfflineLensScanMode.AUTO_TILED)
    assertEquals(5, largeCameraPhoto.size) // 1 coarse + 2x2 overlapping tiles

    val allAngles =
      OfflineLensImageTiler.planTiles(
        imageWidth = 1000,
        imageHeight = 1000,
        scanMode = OfflineLensScanMode.SINGLE_PASS,
        orientationMode = OfflineLensOrientationMode.ALL_ANGLES,
      )
    assertEquals(3, allAngles.size)
    assertEquals(listOf(0, 90, 270), allAngles.map { it.rotationClockwiseDeg })

    val fallbackTiles = OfflineLensImageTiler.planRotationFallbackTiles()
    assertEquals(listOf(90, 270, 180), fallbackTiles.map { it.rotationClockwiseDeg })

    val onnxNormal =
      OfflineLensImageTiler.planOnnxTiles(1600, 1200, OfflineLensScanMode.AUTO_TILED)
    assertEquals(1, onnxNormal.size)

    val onnxTall =
      OfflineLensImageTiler.planOnnxTiles(1080, 2600, OfflineLensScanMode.AUTO_TILED)
    assertEquals(3, onnxTall.size) // 1 coarse + 2 overlapping vertical bands

    val onnxAllAngles =
      OfflineLensImageTiler.planOnnxTiles(
        imageWidth = 1600,
        imageHeight = 1200,
        scanMode = OfflineLensScanMode.AUTO_TILED,
        orientationMode = OfflineLensOrientationMode.ALL_ANGLES,
      )
    assertEquals(listOf(0, 90, 270), onnxAllAngles.map { it.rotationClockwiseDeg })
  }

  @Test
  fun modelSelectionFilters_acceptOnlyPaddleOcrPpOcrV6AndTtsModels() {
    val paddle =
      Model(
        name = "PaddleOCR-VL-1.6",
        modelId = "litert-community/PaddleOCR-VL-1.6",
        declaredModelType = ModelType.TASK,
        supportImage = true,
      )
    val ppOcrSmall =
      Model(
        name = "PP-OCRv6_small",
        modelId = "PaddlePaddle/PP-OCRv6_small_rec_onnx",
        declaredModelType = ModelType.TASK,
        supportImage = true,
      )
    val ppOcrTiny =
      Model(
        name = "PP-OCRv6_tiny",
        modelId = "PaddlePaddle/PP-OCRv6_tiny_rec_onnx",
        declaredModelType = ModelType.TASK,
        supportImage = true,
      )
    val ppOcrMedium =
      Model(
        name = "PP-OCRv6_medium",
        modelId = "PaddlePaddle/PP-OCRv6_medium_rec_onnx",
        declaredModelType = ModelType.TASK,
        supportImage = true,
      )
    val gemma =
      Model(
        name = "Gemma-4-E2B-it",
        modelId = "gemma_4_e2b",
        declaredModelType = ModelType.TASK,
        supportImage = true,
      )
    val voxNexus =
      Model(
        name = "VoxNexus-MT-0.6B (INT4)",
        modelId = "csukuangfj/sherpa-onnx-voxnexus-mt-0.6b-int4",
        declaredModelType = ModelType.TASK,
        downloadInfo = ModelDownloadInfo(downloadFileName = "encoder.onnx"),
      )
    val systemTts =
      Model(
        name = "Android System TTS",
        modelId = "android_native",
        declaredModelType = ModelType.TTS,
      )

    assertEquals(2, OFFLINE_LENS_MODEL_SELECTION_CONFIG.sections.size)
    assertEquals(1, OFFLINE_LENS_MODEL_SELECTION_CONFIG.sections[0].requiredCount)
    assertEquals(0, OFFLINE_LENS_MODEL_SELECTION_CONFIG.sections[1].requiredCount)
    assertEquals(BuiltInTaskId.LLM_OFFLINE_LENS, "llm_offline_lens")

    assertTrue(isOfflineLensOcrModel(paddle))
    assertFalse(isPpOcrV6OnnxModel(paddle))

    assertTrue(isOfflineLensOcrModel(ppOcrTiny))
    assertTrue(isOfflineLensOcrModel(ppOcrSmall))
    assertTrue(isOfflineLensOcrModel(ppOcrMedium))
    assertTrue(isPpOcrV6OnnxModel(ppOcrTiny))
    assertTrue(isPpOcrV6OnnxModel(ppOcrSmall))
    assertTrue(isPpOcrV6OnnxModel(ppOcrMedium))

    assertFalse(isOfflineLensOcrModel(gemma))
    assertFalse(isOfflineLensOcrModel(voxNexus))
    assertFalse(isPpOcrV6OnnxModel(voxNexus))
    assertFalse(isOfflineLensOcrModel(systemTts))

    assertTrue(isOfflineLensTtsModel(systemTts))
    assertFalse(isOfflineLensTtsModel(paddle))
    assertFalse(isOfflineLensTtsModel(ppOcrSmall))
  }
}
