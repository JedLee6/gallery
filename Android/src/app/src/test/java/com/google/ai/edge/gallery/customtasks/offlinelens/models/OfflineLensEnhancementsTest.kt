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

import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.proto.Language
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineLensEnhancementsTest {

  private fun lineBlock(
    id: String,
    text: String,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    paragraphId: String = "p0",
    translatedText: String? = null,
  ): SpottedTextBlock =
    SpottedTextBlock(
      id = id,
      text = text,
      quad =
        listOf(
          NormalizedPoint(left, top),
          NormalizedPoint(right, top),
          NormalizedPoint(right, bottom),
          NormalizedPoint(left, bottom),
        ),
      boundingBox = NormalizedRect(left, top, right, bottom),
      paragraphId = paragraphId,
      translatedText = translatedText,
    )

  @Test
  fun mergedParagraphQuad_coversMultiLineParagraphAndCombinesInpaintedOverlay() {
    val l1 = lineBlock("b1", "Chef's special grilled salmon", 0.10f, 0.20f, 0.70f, 0.25f, "p_menu")
    val l2 = lineBlock("b2", "with lemon butter sauce.", 0.10f, 0.26f, 0.62f, 0.31f, "p_menu")

    val merged = OfflineLensInpaintHelper.computeMergedParagraphQuad(listOf(l1, l2), aspectRatio = 0.75f)
    val bounds = merged.boundingRect()
    assertTrue(bounds.left <= 0.10f)
    assertTrue(bounds.top <= 0.20f)
    assertTrue(bounds.right >= 0.70f)
    assertTrue(bounds.bottom >= 0.31f)

    val overlays =
      OfflineLensInpaintHelper.buildInpaintedParagraphOverlays(
        bitmap = null,
        blocks = listOf(l1, l2),
        translatedParagraphsById = mapOf("p_menu" to "Spezialität: Gegrillter Lachs mit Zitronenbuttersauce."),
        aspectRatio = 0.75f,
      )
    assertEquals(1, overlays.size)
    assertEquals("p_menu", overlays.first().paragraphId)
    assertEquals("Spezialität: Gegrillter Lachs mit Zitronenbuttersauce.", overlays.first().translatedText)
  }

  @Test
  fun prioritizeParagraphsForTranslation_putsViewportParagraphsFirst() {
    val paragraphs =
      (0 until 30).map { idx ->
        val top = idx * 0.03f
        val paraId = "p$idx"
        paraId to listOf(lineBlock("l$idx", "Line $idx", 0.1f, top, 0.8f, top + 0.02f, paraId))
      }

    val zoomedViewport = NormalizedRect(left = 0.05f, top = 0.72f, right = 0.95f, bottom = 0.90f)
    val prioritized =
      OfflineLensInpaintHelper.prioritizeParagraphsForTranslation(
        paragraphs = paragraphs,
        viewportNormRect = zoomedViewport,
        maxCount = 24,
      )

    assertEquals(24, prioritized.size)
    val topSelectedIds = prioritized.take(6).map { it.first }.toSet()
    assertTrue(topSelectedIds.contains("p25"))
    assertTrue(topSelectedIds.contains("p26"))
    assertTrue(topSelectedIds.contains("p27"))
    assertFalse(topSelectedIds.contains("p0"))
  }

  @Test
  fun colorSamplingHelpers_resistInkOutliersAndPickHighContrastForeground() {
    val median =
      OfflineLensInpaintHelper.computeMedianRgb(
        listOf(
          Triple(15, 20, 25),
          Triple(245, 240, 228),
          Triple(246, 241, 230),
          Triple(244, 239, 227),
          Triple(248, 243, 232),
        )
      )
    assertEquals(Triple(245, 240, 228), median)

    assertEquals(0xFF14161A.toInt(), OfflineLensInpaintHelper.pickContrastingTextColor(245, 240, 228))
    assertEquals(0xFFFDFEFE.toInt(), OfflineLensInpaintHelper.pickContrastingTextColor(22, 28, 38))
  }

  @Test
  fun projectRegionBlocksToFullImage_and_buildAskAiPrompt_mapCoordinatesAndContext() {
    val cropBlock = lineBlock("c1", "2x + 4 = 10", left = 0.1f, top = 0.2f, right = 0.9f, bottom = 0.6f, "pc1")
    val region = NormalizedRect(left = 0.50f, top = 0.40f, right = 0.90f, bottom = 0.80f)
    val mapped = OfflineLensTextFormatter.projectRegionBlocksToFullImage(listOf(cropBlock), region)

    assertEquals(1, mapped.size)
    assertEquals(0.54f, mapped[0].boundingBox.left, 0.001f)
    assertEquals(0.48f, mapped[0].boundingBox.top, 0.001f)
    assertEquals(0.86f, mapped[0].boundingBox.right, 0.001f)
    assertEquals(0.64f, mapped[0].boundingBox.bottom, 0.001f)

    val prompt =
      OfflineLensTextFormatter.buildAskAiPrompt(
        userQuestion = "Solve math",
        ocrContextText = "2x + 4 = 10",
        hasImageAttached = true,
        isRegionCrop = true,
      )
    assertTrue(prompt.contains("cropped region image"))
    assertTrue(prompt.contains("2x + 4 = 10"))
    assertTrue(prompt.contains("Question: Solve math"))
  }

  @Test
  fun modelSelectionFilters_prioritizeMultimodalVlmsForAskAi() {
    val ocrV6 = Model(name = "PP-OCRv6_small", modelId = "PaddlePaddle/PP-OCRv6_small_rec_onnx", declaredModelType = ModelType.TASK, supportImage = true)
    val paddleVl = Model(name = "PaddleOCR-VL-1.6", modelId = "litert-community/PaddleOCR-VL-1.6", declaredModelType = ModelType.TASK, supportImage = true)
    val vlmGemma = Model(name = "Gemma-4-E2B-it", modelId = "gemma_4_e2b", declaredModelType = ModelType.TASK, supportImage = true)
    val textQwen = Model(name = "Qwen3-0.6B", modelId = "qwen3_0.6b", declaredModelType = ModelType.TASK, supportImage = false)
    val voxMt = Model(name = "VoxNexus-MT-0.6B", modelId = "csukuangfj/sherpa-onnx-voxnexus-mt-0.6b-int4", declaredModelType = ModelType.TASK, supportImage = false)

    assertTrue(isOfflineLensVisionAiModel(vlmGemma))
    assertFalse(isOfflineLensVisionAiModel(paddleVl))
    assertFalse(isOfflineLensVisionAiModel(textQwen))

    val ranked = rankOfflineLensAiModels(listOf(textQwen, ocrV6, voxMt, paddleVl, vlmGemma))
    assertEquals(listOf(vlmGemma, textQwen), ranked)

    val translators = listOf(ocrV6, vlmGemma, voxMt).filter(::isOfflineLensTranslatorModel)
    assertEquals(listOf(vlmGemma, voxMt), translators)
  }

  @Test
  fun historySerializer_roundTripsPayloadAndFiltersRecords() {
    val blk = lineBlock("h1", "Sushi Set", 0.2f, 0.3f, 0.7f, 0.4f, "ph1", translatedText = "Sushi-Menü")
    val encoded =
      OfflineLensHistorySerializer.encodePayload(
        blocks = listOf(blk),
        translatedParagraphs = mapOf("ph1" to "Sushi-Menü"),
        translatedText = "Sushi-Menü",
        aiPrompt = "Explain this",
        aiAnswer = "Assorted nigiri and maki platter.",
        translatorModelName = "Hy-MT3-1.8B",
        aiModelName = "Gemma-4-E2B-it",
        showTranslatedOverlay = true,
        targetLanguage = Language.LANGUAGE_GERMAN,
        imageFilePath = "/cache/scan.jpg",
      )
    val decoded = OfflineLensHistorySerializer.decodePayload(encoded)
    assertNotNull(decoded)
    assertEquals(1, decoded!!.blocks.size)
    assertEquals("Sushi-Menü", decoded.translatedParagraphs["ph1"])
    assertEquals("Assorted nigiri and maki platter.", decoded.aiAnswer)
    assertEquals(Language.LANGUAGE_GERMAN.name, decoded.targetLanguageName)

    val rec1 =
      OfflineLensHistoryRecord(
        scanId = "s1",
        timestampMs = 100L,
        title = "Sushi Set",
        imageFilePath = "/cache/scan.jpg",
        ocrModelName = "PP-OCRv6_small",
        translatorModelName = "Hy-MT3-1.8B",
        aiModelName = "Gemma-4-E2B-it",
        targetLanguage = Language.LANGUAGE_GERMAN,
        blocks = listOf(blk),
        translatedParagraphs = mapOf("ph1" to "Sushi-Menü"),
        translatedText = "Sushi-Menü",
        showTranslatedOverlay = true,
        aiPrompt = "Explain this",
        aiAnswer = "Assorted nigiri platter.",
      )
    val rec2 =
      rec1.copy(
        scanId = "s2",
        title = "Train Timetable",
        blocks = emptyList(),
        translatedParagraphs = emptyMap(),
        translatedText = "Abfahrt Gleis 4",
        aiAnswer = "Express departs at 14:20.",
      )

    assertEquals(listOf(rec1), OfflineLensHistorySerializer.filterRecords(listOf(rec1, rec2), "nigiri"))
    assertEquals(listOf(rec2), OfflineLensHistorySerializer.filterRecords(listOf(rec1, rec2), "gleis"))
  }
}
