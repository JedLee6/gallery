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

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LensGeometryAndSelectionTest {

  private fun makeTiltedBlock(
    id: String,
    text: String,
    cx: Float,
    cy: Float,
    width: Float,
    height: Float,
    angleDeg: Float,
    paragraphId: String = id,
  ): SpottedTextBlock {
    val rad = Math.toRadians(angleDeg.toDouble())
    val ux = cos(rad).toFloat()
    val uy = sin(rad).toFloat()
    val vx = -uy
    val vy = ux
    val hw = width * 0.5f
    val hh = height * 0.5f

    fun corner(su: Float, sv: Float) =
      NormalizedPoint(
        x = cx + su * hw * ux + sv * hh * vx,
        y = cy + su * hw * uy + sv * hh * vy,
      )

    val quad = listOf(corner(-1f, -1f), corner(1f, -1f), corner(1f, 1f), corner(-1f, 1f))
    val oq = LensOrientedQuad.fromPoints(quad, NormalizedRect(0f, 0f, 1f, 1f))
    return SpottedTextBlock(
      id = id,
      text = text,
      quad = quad,
      boundingBox = oq.boundingRect(),
      paragraphId = paragraphId,
    )
  }

  @Test
  fun orientedQuad_toLocalUvAndSubQuad_handleAngledText() {
    val angled =
      makeTiltedBlock(
        id = "t1",
        text = "Angled text!",
        cx = 0.5f,
        cy = 0.5f,
        width = 0.40f,
        height = 0.06f,
        angleDeg = 35f,
      )
    val quad = angled.orientedQuad()
    assertEquals(35f, quad.baselineAngleDeg(aspectRatio = 1f), 0.5f)

    val uvCenter = quad.toLocalUv(0.5f, 0.5f)
    assertNotNull(uvCenter)
    assertEquals(0.5f, uvCenter!!.first, 0.01f)
    assertEquals(0.5f, uvCenter.second, 0.01f)
    assertTrue(quad.containsOrientedPoint(0.5f, 0.5f))

    val halfSlice = quad.subQuad(0.25f, 0.75f)
    assertEquals(35f, halfSlice.baselineAngleDeg(aspectRatio = 1f), 0.6f)
    assertEquals(0.20f, halfSlice.visualWidth(aspectRatio = 1f), 0.01f)
  }

  @Test
  fun spatialMerger_mergesInlineAdjacentFragmentsAndGroupsParagraphs() {
    val w1 =
      SpottedTextBlock(
        id = "w1",
        text = "Hello",
        quad = emptyList(),
        boundingBox = NormalizedRect(0.10f, 0.20f, 0.22f, 0.26f),
      )
    val w2 =
      SpottedTextBlock(
        id = "w2",
        text = "world!",
        quad = emptyList(),
        boundingBox = NormalizedRect(0.24f, 0.20f, 0.38f, 0.26f),
      )
    val line2 =
      SpottedTextBlock(
        id = "l2",
        text = "Second line here.",
        quad = emptyList(),
        boundingBox = NormalizedRect(0.10f, 0.28f, 0.42f, 0.34f),
      )
    val rightColumn =
      SpottedTextBlock(
        id = "col2",
        text = "Sidebar note",
        quad = emptyList(),
        boundingBox = NormalizedRect(0.70f, 0.20f, 0.92f, 0.26f),
      )

    val merged =
      LensSpatialMerger.mergeAdjacentBlocksAndGroupParagraphs(
        blocks = listOf(rightColumn, line2, w2, w1),
        aspectRatio = 1f,
      )
    // w1 + w2 merge into 1 line -> total 3 lines
    assertEquals(3, merged.size)
    assertEquals("Hello world!", merged[0].text)
    assertEquals("Second line here.", merged[1].text)
    assertEquals("Sidebar note", merged[2].text)

    // Line 1 & line 2 share paragraphId; sidebar has its own paragraphId
    assertEquals(merged[0].paragraphId, merged[1].paragraphId)
    assertNotEquals(merged[0].paragraphId, merged[2].paragraphId)
  }

  @Test
  fun selectionHelper_tapWordDoubleTapParagraphAndDragHandles_workAcrossLines() {
    val lines =
      listOf(
        SpottedTextBlock(
          id = "l1",
          text = "Guten Tag",
          quad = emptyList(),
          boundingBox = NormalizedRect(0.10f, 0.20f, 0.50f, 0.26f),
          paragraphId = "p1",
        ),
        SpottedTextBlock(
          id = "l2",
          text = "mein Freund",
          quad = emptyList(),
          boundingBox = NormalizedRect(0.10f, 0.28f, 0.56f, 0.34f),
          paragraphId = "p1",
        ),
        SpottedTextBlock(
          id = "l3",
          text = "Bis bald",
          quad = emptyList(),
          boundingBox = NormalizedRect(0.10f, 0.55f, 0.40f, 0.61f),
          paragraphId = "p2",
        ),
      )

    // Single tap on "Tag" inside "Guten Tag" (right side of l1)
    val wordSel = OfflineLensSelectionHelper.selectWordAtPoint(lines, px = 0.42f, py = 0.23f)
    assertNotNull(wordSel)
    assertEquals("Tag", OfflineLensSelectionHelper.extractSelectedText(lines, wordSel))

    // Double tap anywhere on p1 selects whole merged paragraph across l1 + l2
    val paraSel = OfflineLensSelectionHelper.selectParagraphAtPoint(lines, px = 0.20f, py = 0.23f)
    assertNotNull(paraSel)
    assertEquals("Guten Tag\nmein Freund", OfflineLensSelectionHelper.extractSelectedText(lines, paraSel))

    // Reversed handle drag (Start dragged below End across paragraphs) normalizes cleanly
    val swapped =
      LensTextSelection.normalized(
        LensTextCursor(lineIndex = 2, charIndex = 3),
        LensTextCursor(lineIndex = 0, charIndex = 6),
      )
    assertEquals(0, swapped.start.lineIndex)
    assertEquals(2, swapped.end.lineIndex)
    assertEquals(
      "Tag\nmein Freund\n\nBis",
      OfflineLensSelectionHelper.extractSelectedText(lines, swapped),
    )

    val (highlights, handles) = OfflineLensSelectionHelper.computeHighlightsAndHandles(lines, swapped, 1f)
    assertEquals(3, highlights.size)
    assertNotNull(handles)
    assertEquals(0f, handles!!.startBaselineAngleDeg, 0.2f)
    assertEquals(0f, handles.endBaselineAngleDeg, 0.2f)
  }

  @Test
  fun inverseRotateNormalizedPoint_inverts90_180_270ClockwiseRotations() {
    val orig = NormalizedPoint(0.25f, 0.70f)
    // Rotated 90° CW: (xRot, yRot) = (1 - y, x) = (0.30, 0.25)
    val inv90 = LensGeometry.inverseRotateNormalizedPoint(NormalizedPoint(0.30f, 0.25f), 90)
    assertEquals(orig.x, inv90.x, 0.001f)
    assertEquals(orig.y, inv90.y, 0.001f)

    // Rotated 180°: (1 - x, 1 - y) = (0.75, 0.30)
    val inv180 = LensGeometry.inverseRotateNormalizedPoint(NormalizedPoint(0.75f, 0.30f), 180)
    assertEquals(orig.x, inv180.x, 0.001f)
    assertEquals(orig.y, inv180.y, 0.001f)

    // Rotated 270° CW: (y, 1 - x) = (0.70, 0.75)
    val inv270 = LensGeometry.inverseRotateNormalizedPoint(NormalizedPoint(0.70f, 0.75f), 270)
    assertEquals(orig.x, inv270.x, 0.001f)
    assertEquals(orig.y, inv270.y, 0.001f)
  }
}
