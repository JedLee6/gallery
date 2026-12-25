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

import android.graphics.Bitmap
import androidx.core.graphics.scale
import kotlin.math.roundToInt

/**
 * Plans overlapping tiles for PaddleOCR-VL-1.6 (whose vision encoder resizes inputs to 560x560)
 * so tall screenshots and high-resolution camera photos keep small text sharp and readable.
 */
object OfflineLensImageTiler {
  private const val SINGLE_PASS_MAX_DIMENSION = 780
  private const val DETAIL_SCAN_MIN_HIGH_RES = 960
  private const val SKEWED_ASPECT_THRESHOLD = 1.38f
  private const val TILE_OVERLAP_FRACTION = 0.18f
  private const val MAX_TILE_OUTPUT_DIMENSION = 784

  /** Plans normalized tiles in `[0f..1f]` space covering the full image without gaps. */
  fun planTiles(
    imageWidth: Int,
    imageHeight: Int,
    scanMode: OfflineLensScanMode,
  ): List<LensTileRegion> {
    val w = imageWidth.coerceAtLeast(1)
    val h = imageHeight.coerceAtLeast(1)
    val aspect = maxOf(w, h).toFloat() / minOf(w, h).toFloat()
    val longest = maxOf(w, h)

    if (
      scanMode == OfflineLensScanMode.SINGLE_PASS ||
        (longest <= SINGLE_PASS_MAX_DIMENSION && aspect <= SKEWED_ASPECT_THRESHOLD)
    ) {
      return listOf(LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = true))
    }

    val isPortrait = h >= w
    val (cols, rows) =
      when {
        aspect >= 1.9f && isPortrait -> 1 to 3
        aspect >= 1.9f && !isPortrait -> 3 to 1
        aspect > SKEWED_ASPECT_THRESHOLD && isPortrait -> 1 to 2
        aspect > SKEWED_ASPECT_THRESHOLD && !isPortrait -> 2 to 1
        longest >= DETAIL_SCAN_MIN_HIGH_RES -> 2 to 2
        else -> return listOf(LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = true))
      }

    val tiles = mutableListOf<LensTileRegion>()
    // Coarse full-page pass catches large banners that span multiple tile seams.
    tiles.add(LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = false))

    val xRanges = splitAxisWithOverlap(count = cols, overlapFraction = TILE_OVERLAP_FRACTION)
    val yRanges = splitAxisWithOverlap(count = rows, overlapFraction = TILE_OVERLAP_FRACTION)
    for ((top, bottom) in yRanges) {
      for ((left, right) in xRanges) {
        tiles.add(
          LensTileRegion(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            isDetailTile = true,
          )
        )
      }
    }
    return tiles
  }

  private fun splitAxisWithOverlap(count: Int, overlapFraction: Float): List<Pair<Float, Float>> {
    if (count <= 1) return listOf(0f to 1f)
    // With `count` spans of width `span` overlapping each other by `overlap = span * overlapFraction`:
    // count * span - (count - 1) * span * overlapFraction == 1.0f
    val effectiveUnits = count.toFloat() - (count - 1).toFloat() * overlapFraction
    val span = (1f / effectiveUnits).coerceIn(0.25f, 1f)
    val step = ((1f - span) / (count - 1).toFloat()).coerceAtLeast(0f)
    return List(count) { idx ->
      val start = if (idx == count - 1) (1f - span).coerceAtLeast(0f) else (idx * step).coerceIn(0f, 1f)
      val end = if (idx == count - 1) 1f else (start + span).coerceIn(start, 1f)
      start to end
    }
  }

  /** Crops and scales a single [tile] bitmap for LiteRT-LM vision ingestion. */
  fun cropTileBitmap(source: Bitmap, tile: LensTileRegion): Bitmap {
    val srcW = source.width.coerceAtLeast(1)
    val srcH = source.height.coerceAtLeast(1)
    val leftPx = (tile.left * srcW).roundToInt().coerceIn(0, srcW - 1)
    val topPx = (tile.top * srcH).roundToInt().coerceIn(0, srcH - 1)
    val rightPx = (tile.right * srcW).roundToInt().coerceIn(leftPx + 1, srcW)
    val bottomPx = (tile.bottom * srcH).roundToInt().coerceIn(topPx + 1, srcH)
    val cropW = (rightPx - leftPx).coerceAtLeast(1)
    val cropH = (bottomPx - topPx).coerceAtLeast(1)

    val cropped =
      if (leftPx == 0 && topPx == 0 && cropW == srcW && cropH == srcH) {
        source
      } else {
        Bitmap.createBitmap(source, leftPx, topPx, cropW, cropH)
      }

    val longest = maxOf(cropped.width, cropped.height)
    if (longest <= MAX_TILE_OUTPUT_DIMENSION) {
      return if (cropped === source) {
        source.copy(source.config ?: Bitmap.Config.ARGB_8888, false) ?: source
      } else {
        cropped
      }
    }
    val scale = MAX_TILE_OUTPUT_DIMENSION.toFloat() / longest.toFloat()
    val scaledW = (cropped.width * scale).roundToInt().coerceAtLeast(1)
    val scaledH = (cropped.height * scale).roundToInt().coerceAtLeast(1)
    val scaled = cropped.scale(scaledW, scaledH)
    if (cropped !== source && cropped !== scaled) {
      cropped.recycle()
    }
    return scaled
  }
}
