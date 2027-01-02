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

package com.google.ai.edge.gallery.customtasks.screentranslator

import android.graphics.Color
import com.google.ai.edge.gallery.customtasks.offlinelens.models.NormalizedPoint
import com.google.ai.edge.gallery.customtasks.offlinelens.models.NormalizedRect
import com.google.ai.edge.gallery.customtasks.offlinelens.models.SpottedTextBlock
import com.google.ai.edge.gallery.customtasks.screentranslator.models.AccessibilityScreenTextNode
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenBlockSource
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTextBlock
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslatorTextHelper
import com.google.ai.edge.gallery.customtasks.screentranslator.models.isScreenTranslatorOcrModel
import com.google.ai.edge.gallery.customtasks.screentranslator.models.isScreenTranslatorTranslationModel
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.proto.Language
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTranslatorModelsTest {

  private fun spottedLine(
    id: String,
    text: String,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    paragraphId: String = id,
  ): SpottedTextBlock {
    val quad =
      listOf(
        NormalizedPoint(left, top),
        NormalizedPoint(right, top),
        NormalizedPoint(right, bottom),
        NormalizedPoint(left, bottom),
      )
    return SpottedTextBlock(
      id = id,
      text = text,
      quad = quad,
      boundingBox = NormalizedRect(left, top, right, bottom),
      paragraphId = paragraphId,
    )
  }

  @Test
  fun projectNormalizedRectToScreen_offsetsAndClampsCropRegion() {
    val projected =
      ScreenTranslatorTextHelper.projectNormalizedRectToScreen(
        normRect = NormalizedRect(0.25f, 0.50f, 0.75f, 1.0f),
        cropLeftPx = 200f,
        cropTopPx = 400f,
        cropWidthPx = 400f,
        cropHeightPx = 600f,
        screenWidthPx = 1080,
        screenHeightPx = 2400,
      )
    assertEquals(300f, projected.left, 0.1f)
    assertEquals(700f, projected.top, 0.1f)
    assertEquals(500f, projected.right, 0.1f)
    assertEquals(1000f, projected.bottom, 0.1f)
  }

  @Test
  fun mergeAccessibilityAndOcrBlocks_mergesOverlapAsHybridAndPreservesPureOcr() {
    val a11yNodes =
      listOf(
        AccessibilityScreenTextNode(
          id = 1,
          leftPx = 100,
          topPx = 200,
          rightPx = 500,
          bottomPx = 280,
          text = "Settings Menu",
        ),
        // Punctuation/tiny noise should be skipped.
        AccessibilityScreenTextNode(
          id = 2,
          leftPx = 10,
          topPx = 10,
          rightPx = 15,
          bottomPx = 15,
          text = "...",
        ),
      )
    val ocrBlocks =
      listOf(
        // Overlaps A11y node heavily -> deduplicated into single HYBRID block using A11y text.
        spottedLine("o1", "Setings Menu", left = 0.10f, top = 0.10f, right = 0.49f, bottom = 0.14f),
        // Pure visual badge rendered inside a game image -> preserved as OCR block.
        spottedLine("o2", "BOSS LV.99", left = 0.60f, top = 0.40f, right = 0.90f, bottom = 0.45f),
      )

    val merged =
      ScreenTranslatorTextHelper.mergeAccessibilityAndOcrBlocks(
        a11yNodes = a11yNodes,
        ocrBlocks = ocrBlocks,
        cropLeftPx = 0f,
        cropTopPx = 0f,
        cropWidthPx = 1000f,
        cropHeightPx = 2000f,
        screenWidthPx = 1000,
        screenHeightPx = 2000,
        mergeMangaParagraphs = false,
        preferAccessibilityText = true,
      )

    assertEquals(2, merged.size)
    assertEquals("Settings Menu", merged[0].originalText)
    assertEquals(ScreenBlockSource.HYBRID, merged[0].source)
    assertEquals("BOSS LV.99", merged[1].originalText)
    assertEquals(ScreenBlockSource.OCR, merged[1].source)
  }

  @Test
  fun mergeAccessibilityAndOcrBlocks_mangaModeJoinsCjkLinesWithoutSpacesAndMarksVertical() {
    val tallSpeechBubbleLines =
      listOf(
        spottedLine("m1", "これは", left = 0.20f, top = 0.10f, right = 0.28f, bottom = 0.30f, "bubble_1"),
        spottedLine("m2", "テスト", left = 0.20f, top = 0.31f, right = 0.28f, bottom = 0.52f, "bubble_1"),
      )
    val merged =
      ScreenTranslatorTextHelper.mergeAccessibilityAndOcrBlocks(
        a11yNodes = emptyList(),
        ocrBlocks = tallSpeechBubbleLines,
        cropLeftPx = 0f,
        cropTopPx = 0f,
        cropWidthPx = 1000f,
        cropHeightPx = 1000f,
        screenWidthPx = 1000,
        screenHeightPx = 1000,
        mergeMangaParagraphs = true,
        preferAccessibilityText = false,
      )

    assertEquals(1, merged.size)
    assertEquals("これはテスト", merged[0].originalText)
    assertTrue(merged[0].isVertical)
  }

  @Test
  fun batchPromptAndParseTranslations_roundTripsNumberedLinesAndChunksLargeLists() {
    val blocks =
      (1..15).map { idx ->
        ScreenTextBlock(
          id = "b$idx",
          index = idx - 1,
          leftPx = 0f,
          topPx = idx * 40f,
          rightPx = 200f,
          bottomPx = idx * 40f + 30f,
          originalText = "Line $idx",
        )
      }
    val chunks = ScreenTranslatorTextHelper.chunkForBatchTranslation(blocks)
    assertEquals(2, chunks.size)
    assertEquals(12, chunks[0].size)
    assertEquals(3, chunks[1].size)

    val prompt =
      ScreenTranslatorTextHelper.buildBatchTranslationPrompt(
        blocks = chunks[1],
        targetLanguage = Language.LANGUAGE_GERMAN,
      )
    assertTrue(prompt.contains("[1] Line 13"))
    assertTrue(prompt.contains("[3] Line 15"))
    assertTrue(prompt.contains("German"))

    val parsed =
      ScreenTranslatorTextHelper.parseBatchTranslations(
        rawOutput = "[3] Zeile 15\n[1] Zeile 13\n[2] Zeile 14",
        expectedCount = 3,
      )
    assertEquals("Zeile 13", parsed[0])
    assertEquals("Zeile 14", parsed[1])
    assertEquals("Zeile 15", parsed[2])
  }

  @Test
  fun pickContrastingTextColor_selectsReadableForegroundForLightAndDarkBackdrops() {
    assertEquals(0xFF121418.toInt(), ScreenTranslatorTextHelper.pickContrastingTextColor(250, 248, 245))
    assertEquals(Color.WHITE, ScreenTranslatorTextHelper.pickContrastingTextColor(20, 24, 34))
  }

  @Test
  fun modelSelectionFilters_separateOcrAndTranslationModels() {
    val ppSmall =
      Model(
        name = "PP-OCRv6_small",
        modelId = "PaddlePaddle/PP-OCRv6_small_rec_onnx",
        declaredModelType = ModelType.TASK,
        supportImage = true,
      )
    val paddleVl =
      Model(
        name = "PaddleOCR-VL-1.6",
        modelId = "litert-community/PaddleOCR-VL-1.6",
        declaredModelType = ModelType.TASK,
        supportImage = true,
      )
    val hyMt3 =
      Model(
        name = "Hy-MT3-1.8B",
        modelId = "hy_mt3_1.8b",
        declaredModelType = ModelType.TASK,
        supportImage = false,
      )
    val gemma =
      Model(
        name = "Gemma-4-E2B-it",
        modelId = "gemma_4_e2b",
        declaredModelType = ModelType.TASK,
        supportImage = true,
      )
    val asrModel =
      Model(
        name = "Nemotron 3.5",
        modelId = "nemotron",
        declaredModelType = ModelType.ASR,
      )

    assertTrue(isScreenTranslatorOcrModel(ppSmall))
    assertTrue(isScreenTranslatorOcrModel(paddleVl))
    assertFalse(isScreenTranslatorOcrModel(hyMt3))
    assertFalse(isScreenTranslatorOcrModel(gemma))

    assertTrue(isScreenTranslatorTranslationModel(hyMt3))
    assertTrue(isScreenTranslatorTranslationModel(gemma))
    assertFalse(isScreenTranslatorTranslationModel(ppSmall))
    assertFalse(isScreenTranslatorTranslationModel(paddleVl))
    assertFalse(isScreenTranslatorTranslationModel(asrModel))
  }
}
