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

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PpOcrV6ConfigAndPostProcessorTest {

  @Test
  fun configParser_readsDetAndRecYamlWithQuotedDictChars() {
    val detYaml =
      """
      Global:
        model_name: PP-OCRv6_tiny_det
      PostProcess:
        box_thresh: 0.4
        max_candidates: 2500
        name: DBPostProcess
        thresh: 0.2
        unclip_ratio: 1.4
      PreProcess:
        transform_ops:
        - NormalizeImage:
            mean:
            - 0.485
            - 0.456
            - 0.406
            scale: 1./255.
            std:
            - 0.229
            - 0.224
            - 0.225
      """
        .trimIndent()

    val detCfg = PpOcrV6ConfigParser.parseDetConfig(detYaml)
    assertEquals("PP-OCRv6_tiny_det", detCfg.modelName)
    assertEquals(0.2f, detCfg.thresh, 1e-4f)
    assertEquals(0.4f, detCfg.boxThresh, 1e-4f)
    assertEquals(2500, detCfg.maxCandidates)
    assertEquals(1.4f, detCfg.unclipRatio, 1e-4f)
    assertEquals(1f / 255f, detCfg.scale, 1e-6f)

    val recYaml =
      """
      Global:
        model_name: PP-OCRv6_small_rec
      PreProcess:
        transform_ops:
        - RecResizeImg:
            image_shape:
            - 3
            - 48
            - 320
      PostProcess:
        name: CTCLabelDecode
        character_dict:
        - '!'
        - '"'
        - ''''
        - a
        - b
        - 中
      """
        .trimIndent()

    val recCfg = PpOcrV6ConfigParser.parseRecConfig(recYaml)
    assertEquals("PP-OCRv6_small_rec", recCfg.modelName)
    assertEquals(48, recCfg.recHeight)
    assertEquals(320, recCfg.recWidth)
    assertEquals(listOf("blank", "!", "\"", "'", "a", "b", "中", " "), recCfg.vocabulary)
  }

  @Test
  fun postProcessor_computesResizeAndNchwBgrNormalizationCorrectly() {
    val (w, h) = PpOcrV6PostProcessor.computeDetectionResizeDimensions(1600, 1200, limitSideLen = 960)
    assertEquals(960, w)
    assertEquals(736, h) // 720 rounded to nearest multiple of 32 = 736 (23*32)
    assertEquals(0, w % 32)
    assertEquals(0, h % 32)

    val (recW, padW) = PpOcrV6PostProcessor.computeRecognitionDimensions(cropWidth = 400, cropHeight = 40)
    assertEquals(480, recW)
    assertEquals(480, padW)

    // 1x1 white pixel (ARGB 0xFFFFFFFF): BGR channels normalize to (255/127.5 - 1) = +1.0, zero pad stays 0.0
    val pixels = IntArray(48 * 1) { 0xFFFFFFFF.toInt() }
    val buf = FloatArray(3 * 48 * 320)
    PpOcrV6PostProcessor.fillRecInputBgrNchw(pixels, resizedW = 1, recHeight = 48, paddedW = 320, out = buf)
    assertEquals(1f, buf[0], 1e-4f)
    assertEquals(0f, buf[1], 1e-4f)
  }

  @Test
  fun postProcessor_extractsTiltedQuadAndDecodesCtcLogitsCleanly() {
    // Draw a 30-degree tilted probability bar inside a 160x160 map.
    val size = 160
    val map = FloatArray(size * size)
    val rad = Math.toRadians(30.0)
    val cosA = cos(rad).toFloat()
    val sinA = sin(rad).toFloat()
    val cx = 80f
    val cy = 80f
    for (y in 0 until size) {
      for (x in 0 until size) {
        val dx = x - cx
        val dy = y - cy
        val u = dx * cosA + dy * sinA
        val v = -dx * sinA + dy * cosA
        if (abs(u) <= 32f && abs(v) <= 5f) {
          map[y * size + x] = 0.85f
        }
      }
    }

    val quads =
      PpOcrV6PostProcessor.extractTextQuadsFromProbabilityMap(
        probMap = map,
        mapWidth = size,
        mapHeight = size,
        detConfig = PpOcrV6DetConfig(thresh = 0.2f, boxThresh = 0.45f, unclipRatio = 1.4f),
      )
    assertEquals(1, quads.size)
    val angle = quads.first().baselineAngleDeg(aspectRatio = 1f)
    assertEquals(30f, angle, 5f)

    // CTC decode check: blank(0), H(1), H(1), e(2), 0, l(3), 0, l(3), o(4), space(6), W(5)
    val vocab = listOf("blank", "H", "e", "l", "o", "W", " ")
    val indices = intArrayOf(0, 1, 1, 2, 0, 3, 0, 3, 4, 6, 5)
    val tSteps = indices.size
    val probs = FloatArray(tSteps * vocab.size)
    indices.forEachIndexed { t, tok ->
      probs[t * vocab.size + tok] = 0.9f
    }
    val (text, score) = PpOcrV6PostProcessor.decodeCtcProbabilities(probs, tSteps, vocab.size, vocab)
    assertEquals("Hello W", text)
    assertTrue(score > 0.85f)
  }
}
