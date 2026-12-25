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
import android.graphics.Matrix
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
  private const val MAX_ONNX_TILE_OUTPUT_DIMENSION = 1600

  /**
   * Plans tiles tailored for official `PP-OCRv6` ONNX models (which natively accept dynamic inputs up
   * to ~960px per side, so only ultra-long screenshots need split overlapping bands).
   */
  fun planOnnxTiles(
    imageWidth: Int,
    imageHeight: Int,
    scanMode: OfflineLensScanMode,
    orientationMode: OfflineLensOrientationMode = OfflineLensOrientationMode.AUTO,
  ): List<LensTileRegion> {
    val w = imageWidth.coerceAtLeast(1)
    val h = imageHeight.coerceAtLeast(1)
    val aspect = maxOf(w, h).toFloat() / minOf(w, h).toFloat()

    val uprightTiles =
      if (scanMode == OfflineLensScanMode.SINGLE_PASS || aspect < 2.2f) {
        listOf(LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = true, rotationClockwiseDeg = 0))
      } else {
        val isPortrait = h >= w
        val spans = splitAxisWithOverlap(count = 2, overlapFraction = 0.14f)
        buildList {
          add(LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = false, rotationClockwiseDeg = 0))
          for ((a, b) in spans) {
            if (isPortrait) {
              add(
                LensTileRegion(
                  left = 0f,
                  top = a,
                  right = 1f,
                  bottom = b,
                  isDetailTile = true,
                  rotationClockwiseDeg = 0,
                )
              )
            } else {
              add(
                LensTileRegion(
                  left = a,
                  top = 0f,
                  right = b,
                  bottom = 1f,
                  isDetailTile = true,
                  rotationClockwiseDeg = 0,
                )
              )
            }
          }
        }
      }

    return if (orientationMode == OfflineLensOrientationMode.ALL_ANGLES) {
      uprightTiles + planRotatedSupplementalTiles()
    } else {
      uprightTiles
    }
  }

  /** Plans normalized tiles in `[0f..1f]` space covering the full image without gaps. */
  fun planTiles(
    imageWidth: Int,
    imageHeight: Int,
    scanMode: OfflineLensScanMode,
    orientationMode: OfflineLensOrientationMode = OfflineLensOrientationMode.AUTO,
  ): List<LensTileRegion> {
    val w = imageWidth.coerceAtLeast(1)
    val h = imageHeight.coerceAtLeast(1)
    val aspect = maxOf(w, h).toFloat() / minOf(w, h).toFloat()
    val longest = maxOf(w, h)

    val uprightTiles =
      if (
        scanMode == OfflineLensScanMode.SINGLE_PASS ||
          (longest <= SINGLE_PASS_MAX_DIMENSION && aspect <= SKEWED_ASPECT_THRESHOLD)
      ) {
        listOf(LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = true, rotationClockwiseDeg = 0))
      } else {
        val isPortrait = h >= w
        val (cols, rows) =
          when {
            aspect >= 1.9f && isPortrait -> 1 to 3
            aspect >= 1.9f && !isPortrait -> 3 to 1
            aspect > SKEWED_ASPECT_THRESHOLD && isPortrait -> 1 to 2
            aspect > SKEWED_ASPECT_THRESHOLD && !isPortrait -> 2 to 1
            longest >= DETAIL_SCAN_MIN_HIGH_RES -> 2 to 2
            else -> null to null
          }
        if (cols == null || rows == null) {
          listOf(LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = true, rotationClockwiseDeg = 0))
        } else {
          buildList {
            add(LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = false, rotationClockwiseDeg = 0))
            val xRanges = splitAxisWithOverlap(count = cols, overlapFraction = TILE_OVERLAP_FRACTION)
            val yRanges = splitAxisWithOverlap(count = rows, overlapFraction = TILE_OVERLAP_FRACTION)
            for ((top, bottom) in yRanges) {
              for ((left, right) in xRanges) {
                add(
                  LensTileRegion(
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                    isDetailTile = true,
                    rotationClockwiseDeg = 0,
                  )
                )
              }
            }
          }
        }
      }

    return if (orientationMode == OfflineLensOrientationMode.ALL_ANGLES) {
      uprightTiles + planRotatedSupplementalTiles()
    } else {
      uprightTiles
    }
  }

  /** Fallback rotated passes (`90°`, `270°`, `180°`) for sideways signs, spines, or upside-down text. */
  fun planRotationFallbackTiles(): List<LensTileRegion> =
    listOf(
      LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = true, rotationClockwiseDeg = 90),
      LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = true, rotationClockwiseDeg = 270),
      LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = true, rotationClockwiseDeg = 180),
    )

  private fun planRotatedSupplementalTiles(): List<LensTileRegion> =
    listOf(
      LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = false, rotationClockwiseDeg = 90),
      LensTileRegion(0f, 0f, 1f, 1f, isDetailTile = false, rotationClockwiseDeg = 270),
    )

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

  /** Crops and scales a single [tile] bitmap for LiteRT-LM vision or PP-OCRv6 ONNX ingestion. */
  fun cropTileBitmap(
    source: Bitmap,
    tile: LensTileRegion,
    maxOutputDimension: Int = MAX_TILE_OUTPUT_DIMENSION,
  ): Bitmap {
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
    if (longest <= maxOutputDimension) {
      return rotateBitmapIfSmall(source, cropped, tile.rotationClockwiseDeg)
    }
    val scale = maxOutputDimension.toFloat() / longest.toFloat()
    val scaledW = (cropped.width * scale).roundToInt().coerceAtLeast(1)
    val scaledH = (cropped.height * scale).roundToInt().coerceAtLeast(1)
    val scaled = cropped.scale(scaledW, scaledH)
    if (cropped !== source && cropped !== scaled) {
      cropped.recycle()
    }
    val rotDeg = ((tile.rotationClockwiseDeg % 360) + 360) % 360
    if (rotDeg == 0) {
      return scaled
    }
    val matrix = Matrix().apply { postRotate(rotDeg.toFloat()) }
    val rotated = Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height, matrix, true)
    if (rotated !== scaled && scaled !== source) {
      scaled.recycle()
    }
    return rotated
  }

  private fun rotateBitmapIfSmall(source: Bitmap, cropped: Bitmap, rotDeg: Int): Bitmap {
    val norm = ((rotDeg % 360) + 360) % 360
    if (norm == 0) {
      return if (cropped === source) {
        source.copy(source.config ?: Bitmap.Config.ARGB_8888, false) ?: source
      } else {
        cropped
      }
    }
    val matrix = Matrix().apply { postRotate(norm.toFloat()) }
    val rotated = Bitmap.createBitmap(cropped, 0, 0, cropped.width, cropped.height, matrix, true)
    if (cropped !== source && cropped !== rotated) {
      cropped.recycle()
    }
    return rotated
  }
}
