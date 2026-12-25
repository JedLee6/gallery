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

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pure-Kotlin DBNet detection & SVTR CTC recognition pre/post-processor for `PP-OCRv6` ONNX. */
object PpOcrV6PostProcessor {

  private const val MAX_REC_WIDTH = 3200
  private const val MIN_QUAD_SIDE_PX = 4f
  private const val MAX_COMPONENT_COVERAGE = 0.72f

  /**
   * Computes `DetResizeForTest(limit_type="max", limit_side_len=limitSideLen)` target dimensions,
   * aligned to multiples of 32 (`>= 32`).
   */
  fun computeDetectionResizeDimensions(
    srcWidth: Int,
    srcHeight: Int,
    limitSideLen: Int = 960,
  ): Pair<Int, Int> {
    val w = srcWidth.coerceAtLeast(1)
    val h = srcHeight.coerceAtLeast(1)
    val longest = max(w, h)
    val ratio = if (longest > limitSideLen) limitSideLen.toFloat() / longest.toFloat() else 1f
    val resizedW = max(((w * ratio) / 32f).roundToInt() * 32, 32)
    val resizedH = max(((h * ratio) / 32f).roundToInt() * 32, 32)
    return resizedW to resizedH
  }

  /**
   * Encodes ARGB8888 pixels into an NCHW `[1, 3, height, width]` BGR float buffer normalized with
   * [detConfig] ImageNet `mean`/`std` and `scale`, matching PaddleX `DecodeImage(BGR)`.
   */
  fun fillDetInputBgrNchw(
    argbPixels: IntArray,
    width: Int,
    height: Int,
    detConfig: PpOcrV6DetConfig,
    out: FloatArray,
  ) {
    val plane = width * height
    val scale = detConfig.scale
    val a0 = scale / detConfig.std[0]
    val a1 = scale / detConfig.std[1]
    val a2 = scale / detConfig.std[2]
    val b0 = -detConfig.mean[0] / detConfig.std[0]
    val b1 = -detConfig.mean[1] / detConfig.std[1]
    val b2 = -detConfig.mean[2] / detConfig.std[2]

    for (i in 0 until plane) {
      val px = argbPixels[i]
      val blue = (px and 0xFF).toFloat()
      val green = ((px ushr 8) and 0xFF).toFloat()
      val red = ((px ushr 16) and 0xFF).toFloat()
      out[i] = blue * a0 + b0
      out[plane + i] = green * a1 + b1
      out[2 * plane + i] = red * a2 + b2
    }
  }

  /**
   * Computes recognition resized content width and right-padded tensor width (`>= recWidth`)
   * matching PaddleX `OCRReisizeNormImg` for `[1, 3, recHeight, paddedW]`.
   */
  fun computeRecognitionDimensions(
    cropWidth: Int,
    cropHeight: Int,
    recHeight: Int = 48,
    recWidth: Int = 320,
  ): Pair<Int, Int> {
    val w = cropWidth.coerceAtLeast(1)
    val h = cropHeight.coerceAtLeast(1)
    val whRatio = w.toFloat() / h.toFloat()
    val maxWhRatio = max(recWidth.toFloat() / recHeight.toFloat(), whRatio)
    val targetPaddedW = min((recHeight * maxWhRatio).toInt(), MAX_REC_WIDTH).coerceAtLeast(recWidth)
    val resizedW = ceil(recHeight * whRatio).toInt().coerceIn(1, targetPaddedW)
    return resizedW to targetPaddedW
  }

  /**
   * Encodes ARGB8888 pixels of a `[resizedW x recHeight]` crop into zero-padded NCHW BGR tensor
   * `[1, 3, recHeight, paddedW]` normalized with `(x / 255 - 0.5) / 0.5 = x / 127.5 - 1.0`.
   */
  fun fillRecInputBgrNchw(
    argbPixels: IntArray,
    resizedW: Int,
    recHeight: Int,
    paddedW: Int,
    out: FloatArray,
  ) {
    out.fill(0f)
    val plane = recHeight * paddedW
    val plane2 = 2 * plane
    val inv1275 = 1f / 127.5f
    for (y in 0 until recHeight) {
      val srcRow = y * resizedW
      val dstRow = y * paddedW
      for (x in 0 until resizedW) {
        val px = argbPixels[srcRow + x]
        val blue = (px and 0xFF) * inv1275 - 1f
        val green = ((px ushr 8) and 0xFF) * inv1275 - 1f
        val red = ((px ushr 16) and 0xFF) * inv1275 - 1f
        val dstIdx = dstRow + x
        out[dstIdx] = blue
        out[plane + dstIdx] = green
        out[plane2 + dstIdx] = red
      }
    }
  }

  /**
   * Runs DBNet post-processing (8-connected component segmentation -> boundary convex hull ->
   * rotating-calipers `minAreaRect` -> unclip expansion) returning normalized `[0f..1f]` oriented
   * quads `[TL, TR, BR, BL]`.
   */
  fun extractTextQuadsFromProbabilityMap(
    probMap: FloatArray,
    mapWidth: Int,
    mapHeight: Int,
    detConfig: PpOcrV6DetConfig,
  ): List<LensOrientedQuad> {
    if (mapWidth <= 0 || mapHeight <= 0 || probMap.size < mapWidth * mapHeight) {
      return emptyList()
    }
    val totalPixels = mapWidth * mapHeight
    val visited = BooleanArray(totalPixels)
    val queue = IntArray(min(totalPixels, 65_536))
    var dynamicQueue = queue
    val quads = mutableListOf<LensOrientedQuad>()
    val thresh = detConfig.thresh

    val maxAllowedPixels = (totalPixels * MAX_COMPONENT_COVERAGE).toInt()
    val dx8 = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)
    val dy8 = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)

    for (startY in 0 until mapHeight) {
      for (startX in 0 until mapWidth) {
        val startIdx = startY * mapWidth + startX
        if (visited[startIdx] || probMap[startIdx] <= thresh) continue

        var head = 0
        var tail = 0
        visited[startIdx] = true
        dynamicQueue[tail++] = startIdx

        var count = 0
        var probSum = 0.0
        var minX = startX
        var maxX = startX
        var minY = startY
        var maxY = startY
        val boundaryX = ArrayList<Int>(128)
        val boundaryY = ArrayList<Int>(128)

        while (head < tail) {
          val curIdx = dynamicQueue[head++]
          val cx = curIdx % mapWidth
          val cy = curIdx / mapWidth
          count++
          probSum += probMap[curIdx]
          if (cx < minX) minX = cx
          if (cx > maxX) maxX = cx
          if (cy < minY) minY = cy
          if (cy > maxY) maxY = cy

          var touchesBg = false
          for (d in 0 until 8) {
            val nx = cx + dx8[d]
            val ny = cy + dy8[d]
            if (nx < 0 || nx >= mapWidth || ny < 0 || ny >= mapHeight) {
              touchesBg = true
              continue
            }
            val nIdx = ny * mapWidth + nx
            if (probMap[nIdx] <= thresh) {
              touchesBg = true
            } else if (!visited[nIdx]) {
              visited[nIdx] = true
              if (tail >= dynamicQueue.size) {
                dynamicQueue = dynamicQueue.copyOf(min(totalPixels, dynamicQueue.size * 2))
              }
              dynamicQueue[tail++] = nIdx
            }
          }

          if (touchesBg) {
            boundaryX.add(cx)
            boundaryY.add(cy)
          }
        }

        if (count < 6 || count > maxAllowedPixels) continue
        if (maxX - minX < 2 || maxY - minY < 2) continue
        val meanProb = (probSum / count.toDouble()).toFloat()
        if (meanProb < detConfig.boxThresh) continue

        val quad =
          buildUnclippedOrientedQuad(
            xs = boundaryX,
            ys = boundaryY,
            mapWidth = mapWidth,
            mapHeight = mapHeight,
            unclipRatio = detConfig.unclipRatio,
          )
        if (quad != null) {
          quads.add(quad)
          if (quads.size >= detConfig.maxCandidates) return quads
        }
      }
    }
    return quads
  }

  private data class Vec2(val x: Float, val y: Float)

  private fun buildUnclippedOrientedQuad(
    xs: List<Int>,
    ys: List<Int>,
    mapWidth: Int,
    mapHeight: Int,
    unclipRatio: Float,
  ): LensOrientedQuad? {
    if (xs.size < 3) return null
    val pts = ArrayList<Vec2>(xs.size)
    for (i in xs.indices) {
      pts.add(Vec2(xs[i].toFloat(), ys[i].toFloat()))
    }
    val hull = convexHull(pts)
    if (hull.size < 3) {
      // Degenerate thin line -> fall back to its axis-aligned bounds
      val minX = pts.minOf { it.x }
      val maxX = pts.maxOf { it.x }
      val minY = pts.minOf { it.y }
      val maxY = pts.maxOf { it.y }
      val w = (maxX - minX + 1f).coerceAtLeast(1f)
      val h = (maxY - minY + 1f).coerceAtLeast(1f)
      val offset = (w * h * unclipRatio / (2f * (w + h))).coerceAtLeast(0f)
      if (min(w + 2f * offset, h + 2f * offset) < MIN_QUAD_SIDE_PX) return null
      val l = ((minX - offset) / mapWidth).coerceIn(0f, 1f)
      val t = ((minY - offset) / mapHeight).coerceIn(0f, 1f)
      val r = ((maxX + 1f + offset) / mapWidth).coerceIn(0f, 1f)
      val b = ((maxY + 1f + offset) / mapHeight).coerceIn(0f, 1f)
      return LensOrientedQuad(
        tl = NormalizedPoint(l, t),
        tr = NormalizedPoint(r, t),
        br = NormalizedPoint(r, b),
        bl = NormalizedPoint(l, b),
      )
    }

    var bestArea = Float.POSITIVE_INFINITY
    var bestCx = 0f
    var bestCy = 0f
    var bestUx = 1f
    var bestUy = 0f
    var bestW = 0f
    var bestH = 0f

    for (i in hull.indices) {
      val a = hull[i]
      val b = hull[(i + 1) % hull.size]
      val edgeX = b.x - a.x
      val edgeY = b.y - a.y
      val edgeLen = hypot(edgeX, edgeY)
      if (edgeLen < 1e-4f) continue
      val ux = edgeX / edgeLen
      val uy = edgeY / edgeLen
      val vx = -uy
      val vy = ux

      var minU = Float.POSITIVE_INFINITY
      var maxU = Float.NEGATIVE_INFINITY
      var minV = Float.POSITIVE_INFINITY
      var maxV = Float.NEGATIVE_INFINITY
      for (p in hull) {
        val projU = p.x * ux + p.y * uy
        val projV = p.x * vx + p.y * vy
        if (projU < minU) minU = projU
        if (projU > maxU) maxU = projU
        if (projV < minV) minV = projV
        if (projV > maxV) maxV = projV
      }
      // Include pixel cell extent (+1f) so discrete pixel boxes maintain full thickness.
      val w = (maxU - minU) + 1f
      val h = (maxV - minV) + 1f
      val area = w * h
      if (area < bestArea) {
        bestArea = area
        val midU = (minU + maxU) * 0.5f + 0.5f
        val midV = (minV + maxV) * 0.5f + 0.5f
        bestCx = midU * ux + midV * vx
        bestCy = midU * uy + midV * vy
        bestUx = ux
        bestUy = uy
        bestW = w
        bestH = h
      }
    }

    if (!bestArea.isFinite() || bestW <= 0f || bestH <= 0f) return null
    val perimeter = 2f * (bestW + bestH)
    val offset = bestW * bestH * unclipRatio / perimeter.coerceAtLeast(1e-4f)
    val expandedW = bestW + 2f * offset
    val expandedH = bestH + 2f * offset
    if (min(expandedW, expandedH) < MIN_QUAD_SIDE_PX) return null

    val hw = expandedW * 0.5f
    val hh = expandedH * 0.5f
    val vx = -bestUy
    val vy = bestUx
    val rawCorners =
      listOf(
        Vec2(bestCx - hw * bestUx - hh * vx, bestCy - hw * bestUy - hh * vy),
        Vec2(bestCx + hw * bestUx - hh * vx, bestCy + hw * bestUy - hh * vy),
        Vec2(bestCx + hw * bestUx + hh * vx, bestCy + hw * bestUy + hh * vy),
        Vec2(bestCx - hw * bestUx + hh * vx, bestCy - hw * bestUy + hh * vy),
      )

    val ordered = orderCornersLikePaddleDbPostProcess(rawCorners)
    fun toNorm(v: Vec2) =
      NormalizedPoint(
        x = (v.x / mapWidth.toFloat()).coerceIn(0f, 1f),
        y = (v.y / mapHeight.toFloat()).coerceIn(0f, 1f),
      )
    return LensOrientedQuad(
      tl = toNorm(ordered[0]),
      tr = toNorm(ordered[1]),
      br = toNorm(ordered[2]),
      bl = toNorm(ordered[3]),
    )
  }

  /**
   * Exact equivalent of OpenCV/PaddleOCR `DBPostProcess.get_mini_boxes` & `CropByPolys`: orders 4
   * rectangle corners as `[TL, TR, BR, BL]` by sorting horizontally then pairing by `y`.
   */
  private fun orderCornersLikePaddleDbPostProcess(pts: List<Vec2>): List<Vec2> {
    val sortedX = pts.sortedWith(compareBy<Vec2> { it.x }.thenBy { it.y })
    val tl: Vec2
    val bl: Vec2
    if (sortedX[1].y > sortedX[0].y) {
      tl = sortedX[0]
      bl = sortedX[1]
    } else {
      tl = sortedX[1]
      bl = sortedX[0]
    }
    val tr: Vec2
    val br: Vec2
    if (sortedX[3].y > sortedX[2].y) {
      tr = sortedX[2]
      br = sortedX[3]
    } else {
      tr = sortedX[3]
      br = sortedX[2]
    }
    return listOf(tl, tr, br, bl)
  }

  private fun convexHull(points: List<Vec2>): List<Vec2> {
    val sorted =
      points.distinct().sortedWith(compareBy<Vec2> { it.x }.thenBy { it.y })
    if (sorted.size <= 2) return sorted

    fun cross(o: Vec2, a: Vec2, b: Vec2): Float =
      (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    val lower = ArrayList<Vec2>(sorted.size)
    for (p in sorted) {
      while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) {
        lower.removeAt(lower.lastIndex)
      }
      lower.add(p)
    }
    val upper = ArrayList<Vec2>(sorted.size)
    for (p in sorted.asReversed()) {
      while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) {
        upper.removeAt(upper.lastIndex)
      }
      upper.add(p)
    }
    lower.removeAt(lower.lastIndex)
    upper.removeAt(upper.lastIndex)
    lower.addAll(upper)
    return lower
  }

  /**
   * Decodes `CTCLabelDecode` `[T, vocabSize]` softmax probability array into `(text, confidence)`.
   * Index `0` is treated as CTC blank and consecutive duplicate token indices are collapsed.
   */
  fun decodeCtcProbabilities(
    probabilities: FloatArray,
    timeSteps: Int,
    vocabSize: Int,
    vocabulary: List<String>,
  ): Pair<String, Float> {
    if (timeSteps <= 0 || vocabSize <= 0 || probabilities.size < timeSteps * vocabSize) {
      return "" to 0f
    }
    val sb = StringBuilder()
    var prevIdx = -1
    var confSum = 0f
    var confCount = 0

    for (t in 0 until timeSteps) {
      val rowOffset = t * vocabSize
      var bestIdx = 0
      var bestProb = probabilities[rowOffset]
      for (c in 1 until vocabSize) {
        val p = probabilities[rowOffset + c]
        if (p > bestProb) {
          bestProb = p
          bestIdx = c
        }
      }

      if (bestIdx != 0 && bestIdx != prevIdx) {
        val token = vocabulary.getOrNull(bestIdx)
        if (!token.isNullOrEmpty()) {
          sb.append(token)
          confSum += bestProb
          confCount++
        }
      }
      prevIdx = bestIdx
    }

    val decoded = sb.toString().trim()
    val avgScore = if (confCount > 0) confSum / confCount else 0f
    return decoded to avgScore
  }
}
