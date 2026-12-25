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
import kotlin.math.max
import kotlin.math.min

/**
 * Merges spatially adjacent PaddleOCR-VL-1.6 spotted fragments into natural baselines (horizontally
 * adjacent words on the same angled baseline) and cohesive paragraphs (vertically adjacent lines
 * sharing alignment and orientation), matching Google Lens block grouping.
 */
object LensSpatialMerger {
  private const val MAX_BASELINE_ANGLE_DIFF_DEG = 14f
  private const val MAX_PARAGRAPH_ANGLE_DIFF_DEG = 18f
  private const val MAX_INLINE_GAP_IN_LINE_HEIGHTS = 1.65f
  private const val MAX_INLINE_V_DRIFT_RATIO = 0.45f
  private const val MAX_PARAGRAPH_LINE_GAP_RATIO = 1.35f
  private const val MAX_PARAGRAPH_X_OFFSET_RATIO = 2.4f

  /**
   * Post-processes deduplicated blocks by merging inline fragments on the same oriented baseline and
   * grouping vertically adjacent lines into shared `paragraphId` blocks ordered naturally.
   */
  fun mergeAdjacentBlocksAndGroupParagraphs(
    blocks: List<SpottedTextBlock>,
    aspectRatio: Float = 1f,
  ): List<SpottedTextBlock> {
    if (blocks.isEmpty()) return emptyList()
    val safeAspect = aspectRatio.coerceAtLeast(0.1f)
    val sorted = sortOrientedReadingOrder(blocks, safeAspect)
    val inlineMerged = mergeHorizontalInlineNeighbors(sorted, safeAspect)
    val resorted = sortOrientedReadingOrder(inlineMerged, safeAspect)
    return assignParagraphGroups(resorted, safeAspect)
  }

  private fun mergeHorizontalInlineNeighbors(
    sortedBlocks: List<SpottedTextBlock>,
    aspectRatio: Float,
  ): List<SpottedTextBlock> {
    if (sortedBlocks.size <= 1) return sortedBlocks
    val used = BooleanArray(sortedBlocks.size)
    val output = mutableListOf<SpottedTextBlock>()

    for (i in sortedBlocks.indices) {
      if (used[i]) continue
      var current = sortedBlocks[i]
      used[i] = true

      // Greedily chain right-hand neighbors along the same oriented baseline.
      while (true) {
        val currentQuad = current.orientedQuad()
        val angleA = currentQuad.baselineAngleDeg(aspectRatio)
        val hA = currentQuad.visualHeight(aspectRatio)
        val wA = currentQuad.visualWidth(aspectRatio)

        var mergedIndex = -1
        for (j in sortedBlocks.indices) {
          if (used[j]) continue
          val candidate = sortedBlocks[j]
          val candQuad = candidate.orientedQuad()
          val angleB = candQuad.baselineAngleDeg(aspectRatio)
          if (LensGeometry.angularDifferenceDeg(angleA, angleB) > MAX_BASELINE_ANGLE_DIFF_DEG) {
            continue
          }
          val hB = candQuad.visualHeight(aspectRatio)
          if (min(hA, hB) / max(hA, hB) < 0.55f) continue

          val candStartCenter =
            NormalizedPoint(
              x = (candQuad.tl.x + candQuad.bl.x) * 0.5f,
              y = (candQuad.tl.y + candQuad.bl.y) * 0.5f,
            )
          val (u, v) = currentQuad.toLocalUv(candStartCenter.x, candStartCenter.y) ?: continue
          if (abs(v - 0.5f) > MAX_INLINE_V_DRIFT_RATIO) continue

          val avgH = (hA + hB) * 0.5f
          val pixelGapAfterEnd = (u - 1f) * wA
          if (pixelGapAfterEnd in (-0.35f * avgH)..(MAX_INLINE_GAP_IN_LINE_HEIGHTS * avgH)) {
            mergedIndex = j
            break
          }
        }

        if (mergedIndex < 0) break
        val rightBlock = sortedBlocks[mergedIndex]
        used[mergedIndex] = true
        val rightQuad = rightBlock.orientedQuad()
        val combinedText = joinAdjacentInlineText(current.text, rightBlock.text)
        val combinedQuad =
          LensOrientedQuad(
            tl = currentQuad.tl,
            tr = rightQuad.tr,
            br = rightQuad.br,
            bl = currentQuad.bl,
          )
        current =
          current.copy(
            text = combinedText,
            quad = combinedQuad.points(),
            boundingBox = combinedQuad.boundingRect(),
            fromDetailTile = current.fromDetailTile || rightBlock.fromDetailTile,
          )
      }
      output.add(current)
    }
    return output
  }

  private fun assignParagraphGroups(
    sortedLines: List<SpottedTextBlock>,
    aspectRatio: Float,
  ): List<SpottedTextBlock> {
    if (sortedLines.isEmpty()) return emptyList()
    val groups = mutableListOf<MutableList<SpottedTextBlock>>()

    for (line in sortedLines) {
      val lineQuad = line.orientedQuad()
      val angleLine = lineQuad.baselineAngleDeg(aspectRatio)
      val hLine = lineQuad.visualHeight(aspectRatio)

      val matchingGroup =
        groups.lastOrNull { group ->
          val prev = group.last()
          val prevQuad = prev.orientedQuad()
          val anglePrev = prevQuad.baselineAngleDeg(aspectRatio)
          if (LensGeometry.angularDifferenceDeg(angleLine, anglePrev) > MAX_PARAGRAPH_ANGLE_DIFF_DEG) {
            return@lastOrNull false
          }
          val hPrev = prevQuad.visualHeight(aspectRatio)
          if (min(hPrev, hLine) / max(hPrev, hLine) < 0.50f) {
            return@lastOrNull false
          }

          val avgH = (hPrev + hLine) * 0.5f
          // Measure offset of candidate's TL & TR in `prev`'s oriented frame `(u, v)`.
          val (uTl, vTl) = prevQuad.toLocalUv(lineQuad.tl.x, lineQuad.tl.y) ?: return@lastOrNull false
          val (uTr, _) = prevQuad.toLocalUv(lineQuad.tr.x, lineQuad.tr.y) ?: return@lastOrNull false

          // Must sit cleanly below `prev` (`v` in 0.85..2.45 means gap of -0.15h..1.45h below bottom).
          val verticalAdvance = vTl
          if (verticalAdvance < 0.65f || verticalAdvance > (1f + MAX_PARAGRAPH_LINE_GAP_RATIO)) {
            return@lastOrNull false
          }

          // Check horizontal overlap OR close left/right column alignment.
          val prevWidth = prevQuad.visualWidth(aspectRatio)
          val overlapsHoriz = max(0f, min(1f, uTr) - max(0f, uTl)) * prevWidth
          val alignedLeft = abs(uTl * prevWidth) <= (MAX_PARAGRAPH_X_OFFSET_RATIO * avgH)
          overlapsHoriz >= avgH * 0.5f || alignedLeft
        }

      if (matchingGroup != null) {
        matchingGroup.add(line)
      } else {
        groups.add(mutableListOf(line))
      }
    }

    // Reorder grouped paragraphs cleanly (multi-column top-to-bottom within columns, or row-by-row)
    val result = mutableListOf<SpottedTextBlock>()
    groups.forEachIndexed { pIdx, linesInGroup ->
      val paragraphId = "p$pIdx"
      for (line in linesInGroup) {
        result.add(line.copy(paragraphId = paragraphId))
      }
    }
    return result
  }

  /** Sorts lines cleanly into reading order, handling horizontal and skewed rows uniformly. */
  fun sortOrientedReadingOrder(
    blocks: List<SpottedTextBlock>,
    aspectRatio: Float = 1f,
  ): List<SpottedTextBlock> {
    if (blocks.size <= 1) return blocks
    val topSorted = blocks.sortedBy { it.boundingBox.top }
    val rows = mutableListOf<MutableList<SpottedTextBlock>>()
    for (block in topSorted) {
      val blockQuad = block.orientedQuad()
      val angleB = blockQuad.baselineAngleDeg(aspectRatio)
      val targetRow =
        rows.firstOrNull { row ->
          val anchor = row.first()
          val anchorQuad = anchor.orientedQuad()
          val sameAngle =
            LensGeometry.angularDifferenceDeg(angleB, anchorQuad.baselineAngleDeg(aspectRatio)) <=
              MAX_BASELINE_ANGLE_DIFF_DEG
          if (!sameAngle) return@firstOrNull false
          val overlapTop = max(anchor.boundingBox.top, block.boundingBox.top)
          val overlapBottom = min(anchor.boundingBox.bottom, block.boundingBox.bottom)
          val overlapH = (overlapBottom - overlapTop).coerceAtLeast(0f)
          val minH = max(0.008f, min(anchor.boundingBox.height, block.boundingBox.height))
          // Also allow slanted rows along the same baseline if vertical projection aligns:
          val (_, vMid) = anchorQuad.toLocalUv(block.boundingBox.centerX, block.boundingBox.centerY)
            ?: (0f to 99f)
          overlapH >= minH * 0.4f || abs(vMid - 0.5f) <= 0.42f
        }
      if (targetRow != null) {
        targetRow.add(block)
      } else {
        rows.add(mutableListOf(block))
      }
    }
    rows.sortBy { row -> row.minOf { it.boundingBox.centerY } }
    return rows.flatMap { row -> row.sortedBy { it.boundingBox.centerX } }
  }

  private fun joinAdjacentInlineText(left: String, right: String): String {
    val a = left.trim()
    val b = right.trim()
    if (a.isEmpty()) return b
    if (b.isEmpty()) return a
    val noSpaceNeeded =
      a.endsWith("-") ||
        b.startsWith(",") ||
        b.startsWith(".") ||
        b.startsWith(":") ||
        b.startsWith(";") ||
        Character.isIdeographic(a.last().code) && Character.isIdeographic(b.first().code)
    return if (noSpaceNeeded) "$a$b" else "$a $b"
  }
}
