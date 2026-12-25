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

import com.google.ai.edge.gallery.proto.Language
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaddleOcrSpottingParserTest {

  @Test
  fun parse_pairedTextStartAndLocBeginFormat_extractsNormalizedQuadsAndText() {
    val raw =
      "<|TEXT_START|>Guten Tag.<|TEXT_END|><|LOC_BEGIN|><|LOC_100|><|LOC_200|><|LOC_400|><|LOC_200|><|LOC_400|><|LOC_260|><|LOC_100|><|LOC_260|><|LOC_END|>" +
        "<|TEXT_START|>Good day.<|TEXT_END|><|LOC_BEGIN|><|LOC_100|><|LOC_300|><|LOC_SEP|><|LOC_420|><|LOC_300|><|LOC_SEP|><|LOC_420|><|LOC_360|><|LOC_SEP|><|LOC_100|><|LOC_360|><|LOC_END|>"

    val parsed = PaddleOcrSpottingParser.parse(raw)
    assertEquals(2, parsed.blocks.size)
    assertEquals("Guten Tag.", parsed.blocks[0].text)
    assertEquals(0.1f, parsed.blocks[0].boundingBox.left, 0.001f)
    assertEquals(0.2f, parsed.blocks[0].boundingBox.top, 0.001f)
    assertEquals(0.4f, parsed.blocks[0].boundingBox.right, 0.001f)
    assertEquals(0.26f, parsed.blocks[0].boundingBox.bottom, 0.001f)

    assertEquals("Good day.", parsed.blocks[1].text)
    assertEquals(0.42f, parsed.blocks[1].boundingBox.right, 0.001f)
    assertTrue(parsed.unlocalizedFallbackText.isEmpty())
  }

  @Test
  fun parse_inlineLocFormatWithAndWithoutPipes_projectsTileCoordinates() {
    val raw =
      "Hello<|LOC_200|><|LOC_400|><|LOC_800|><|LOC_400|><|LOC_800|><|LOC_600|><|LOC_200|><|LOC_600|>\n" +
        "World<LOC_100><LOC_700><LOC_500><LOC_700><LOC_500><LOC_900><LOC_100><LOC_900>"
    val bottomHalfTile = LensTileRegion(left = 0f, top = 0.5f, right = 1f, bottom = 1f, isDetailTile = true)

    val parsed = PaddleOcrSpottingParser.parse(raw, tileRegion = bottomHalfTile, idPrefix = "t1")
    assertEquals(2, parsed.blocks.size)
    assertEquals("Hello", parsed.blocks[0].text)
    // local y=0.4..0.6 in [0.5..1.0] projects to global 0.7..0.8
    assertEquals(0.7f, parsed.blocks[0].boundingBox.top, 0.001f)
    assertEquals(0.8f, parsed.blocks[0].boundingBox.bottom, 0.001f)

    assertEquals("World", parsed.blocks[1].text)
    assertEquals(0.85f, parsed.blocks[1].boundingBox.top, 0.001f)
    assertEquals(0.95f, parsed.blocks[1].boundingBox.bottom, 0.001f)
  }

  @Test
  fun mergeTileDetections_prefersDetailTileOverCoarseDuplicateAndPreservesReadingOrder() {
    val coarseHeader =
      SpottedTextBlock(
        id = "c1",
        text = "Settings",
        quad = emptyList(),
        boundingBox = NormalizedRect(0.10f, 0.08f, 0.40f, 0.14f),
        fromDetailTile = false,
      )
    val detailHeader =
      SpottedTextBlock(
        id = "d1",
        text = "Settings!",
        quad = emptyList(),
        boundingBox = NormalizedRect(0.10f, 0.08f, 0.41f, 0.14f),
        fromDetailTile = true,
      )
    val secondColumn =
      SpottedTextBlock(
        id = "d2",
        text = "Network",
        quad = emptyList(),
        boundingBox = NormalizedRect(0.55f, 0.08f, 0.85f, 0.14f),
        fromDetailTile = true,
      )
    val secondRow =
      SpottedTextBlock(
        id = "d3",
        text = "Bluetooth enabled",
        quad = emptyList(),
        boundingBox = NormalizedRect(0.10f, 0.30f, 0.60f, 0.36f),
        fromDetailTile = true,
      )

    val merged = PaddleOcrSpottingParser.mergeTileDetections(listOf(secondRow, coarseHeader, secondColumn, detailHeader))
    assertEquals(listOf("d1", "d2", "d3"), merged.map { it.id })
    assertEquals("Settings!\n\nNetwork\n\nBluetooth enabled", OfflineLensTextFormatter.formatParagraphs(merged))
  }

  @Test
  fun parse_rotated90Tile_inverseRotatesCoordinatesToSourceSpace() {
    val raw =
      "<|TEXT_START|>VERTICAL<|TEXT_END|><|LOC_BEGIN|><|LOC_100|><|LOC_200|><|LOC_700|><|LOC_200|><|LOC_700|><|LOC_300|><|LOC_100|><|LOC_300|><|LOC_END|>"
    val rot90Tile = LensTileRegion(rotationClockwiseDeg = 90)
    val parsed = PaddleOcrSpottingParser.parse(raw, tileRegion = rot90Tile, idPrefix = "rot90")
    assertEquals(1, parsed.blocks.size)
    val box = parsed.blocks.first().boundingBox
    // 90° CW inverse: (xRot, yRot) -> (yRot, 1 - xRot) =>Wait: clockwise rotation inv is (y, 1-x) or (1-y, x):
    // Clockwise 90 deg rotates (x, y) -> (1 - y, x), so inverse is (yRot, 1 - xRot) OR let's check rotated coords cleanly
    assertEquals(0.2f, box.left, 0.01f)
    assertEquals(0.3f, box.right, 0.01f)
    assertEquals(0.3f, box.top, 0.01f)
    assertEquals(0.9f, box.bottom, 0.01f)
  }

  @Test
  fun parse_withoutLocTokens_exposesCleanFallbackText() {
    val raw = "<|begin_of_sentence|>Plain detected line</s>"
    val parsed = PaddleOcrSpottingParser.parse(raw)
    assertTrue(parsed.blocks.isEmpty())
    assertEquals("Plain detected line", parsed.unlocalizedFallbackText)
  }

  @Test
  fun paragraphTranslationPromptAndParser_roundTripsIndexedParagraphs() {
    val blocks =
      listOf(
        SpottedTextBlock("b1", "Guten Tag.", emptyList(), NormalizedRect(0.1f, 0.1f, 0.4f, 0.18f), paragraphId = "p1"),
        SpottedTextBlock("b2", "Wie geht es dir?", emptyList(), NormalizedRect(0.1f, 0.19f, 0.5f, 0.27f), paragraphId = "p1"),
        SpottedTextBlock("b3", "Danke!", emptyList(), NormalizedRect(0.1f, 0.45f, 0.3f, 0.53f), paragraphId = "p2"),
      )
    val paragraphs = listOf("p1" to listOf(blocks[0], blocks[1]), "p2" to listOf(blocks[2]))
    val prompt = OfflineLensTextFormatter.buildParagraphTranslationPrompt(paragraphs, Language.LANGUAGE_ENGLISH)
    assertTrue(prompt.contains("[1] Guten Tag. Wie geht es dir?"))
    assertTrue(prompt.contains("[2] Danke!"))

    val parsedMap =
      OfflineLensTextFormatter.parseNumberedOverlayTranslations(
        rawOutput = "[1] Good day. How are you doing?\n[2] Thank you!",
        expectedCount = 2,
      )
    assertEquals("Good day. How are you doing?", parsedMap[0])
    assertEquals("Thank you!", parsedMap[1])

    val lineMap =
      OfflineLensTextFormatter.distributeParagraphTranslationAcrossLines(
        translatedParagraph = parsedMap.getValue(0),
        linesInParagraph = paragraphs[0].second,
      )
    assertEquals(2, lineMap.size)
    assertTrue(lineMap.getValue("b1").isNotBlank())
    assertTrue(lineMap.getValue("b2").isNotBlank())
  }
}
