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

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure 2D oriented quad & character-span geometry in normalized `[0f..1f]` image coordinates,
 * supporting slanted/rotated text hit-testing, sub-quad slicing, and rotation coordinate transforms.
 */
data class LensOrientedQuad(
  val tl: NormalizedPoint,
  val tr: NormalizedPoint,
  val br: NormalizedPoint,
  val bl: NormalizedPoint,
) {
  fun points(): List<NormalizedPoint> = listOf(tl, tr, br, bl)

  fun boundingRect(): NormalizedRect =
    NormalizedRect(
      left = min(min(tl.x, tr.x), min(br.x, bl.x)).coerceIn(0f, 1f),
      top = min(min(tl.y, tr.y), min(br.y, bl.y)).coerceIn(0f, 1f),
      right = max(max(tl.x, tr.x), max(br.x, bl.x)).coerceIn(0f, 1f),
      bottom = max(max(tl.y, tr.y), max(br.y, bl.y)).coerceIn(0f, 1f),
    )

  /** Baseline reading angle in radians (`0` = left-to-right horizontal), corrected for aspect ratio. */
  fun baselineAngleRad(aspectRatio: Float = 1f): Float {
    val safeAspect = aspectRatio.coerceAtLeast(0.1f)
    val dx = (tr.x - tl.x) * safeAspect
    val dy = tr.y - tl.y
    return atan2(dy, dx)
  }

  fun baselineAngleDeg(aspectRatio: Float = 1f): Float =
    baselineAngleRad(aspectRatio) * (180f / PI.toFloat())

  /** Visual baseline width in aspect-normalized units (where image height == `1f`). */
  fun visualWidth(aspectRatio: Float = 1f): Float {
    val safeAspect = aspectRatio.coerceAtLeast(0.1f)
    return hypot((tr.x - tl.x) * safeAspect, tr.y - tl.y).coerceAtLeast(1e-4f)
  }

  /** Visual line height in aspect-normalized units (where image height == `1f`). */
  fun visualHeight(aspectRatio: Float = 1f): Float {
    val safeAspect = aspectRatio.coerceAtLeast(0.1f)
    return hypot((bl.x - tl.x) * safeAspect, bl.y - tl.y).coerceAtLeast(1e-4f)
  }

  /** Slices an oriented sub-quad for normalized `[uStart..uEnd]` along the skewed baseline. */
  fun subQuad(uStart: Float, uEnd: Float): LensOrientedQuad {
    val a = uStart.coerceIn(0f, 1f)
    val b = uEnd.coerceIn(a, 1f)
    return LensOrientedQuad(
      tl = lerpPoint(tl, tr, a),
      tr = lerpPoint(tl, tr, b),
      br = lerpPoint(bl, br, b),
      bl = lerpPoint(bl, br, a),
    )
  }

  /**
   * Projects a normalized point `(px, py)` into this quad's oriented `(u, v)` basis where:
   * `u = 0..1` along `tl -> tr` (reading direction) and `v = 0..1` along `tl -> bl` (line thickness).
   */
  fun toLocalUv(px: Float, py: Float): Pair<Float, Float>? {
    val ux = tr.x - tl.x
    val uy = tr.y - tl.y
    val vx = bl.x - tl.x
    val vy = bl.y - tl.y
    val det = ux * vy - uy * vx
    if (abs(det) < 1e-7f) return null
    val dx = px - tl.x
    val dy = py - tl.y
    val u = (dx * vy - dy * vx) / det
    val v = (ux * dy - uy * dx) / det
    return u to v
  }

  /** True when `(px, py)` falls within this oriented quad expanded by `(padU, padV)`. */
  fun containsOrientedPoint(px: Float, py: Float, padU: Float = 0.03f, padV: Float = 0.18f): Boolean {
    val (u, v) = toLocalUv(px, py) ?: return boundingRect().containsPoint(px, py, max(padU, padV))
    return u in -padU..(1f + padU) && v in -padV..(1f + padV)
  }

  /** Aspect-corrected squared distance from `(px, py)` to the closest point inside this quad. */
  fun distanceSquaredAspectScaled(px: Float, py: Float, aspectRatio: Float = 1f): Float {
    val uv = toLocalUv(px, py)
    if (uv != null) {
      val clampedU = uv.first.coerceIn(0f, 1f)
      val clampedV = uv.second.coerceIn(0f, 1f)
      val projX = tl.x + clampedU * (tr.x - tl.x) + clampedV * (bl.x - tl.x)
      val projY = tl.y + clampedU * (tr.y - tl.y) + clampedV * (bl.y - tl.y)
      val safeAspect = aspectRatio.coerceAtLeast(0.1f)
      val dx = (px - projX) * safeAspect
      val dy = py - projY
      return dx * dx + dy * dy
    }
    val rect = boundingRect()
    val safeAspect = aspectRatio.coerceAtLeast(0.1f)
    val dx = (px - px.coerceIn(rect.left, rect.right)) * safeAspect
    val dy = py - py.coerceIn(rect.top, rect.bottom)
    return dx * dx + dy * dy
  }

  companion object {
    fun fromPoints(quad: List<NormalizedPoint>, fallbackRect: NormalizedRect): LensOrientedQuad {
      if (quad.size >= 4) {
        return LensOrientedQuad(quad[0], quad[1], quad[2], quad[3])
      }
      return LensOrientedQuad(
        tl = NormalizedPoint(fallbackRect.left, fallbackRect.top),
        tr = NormalizedPoint(fallbackRect.right, fallbackRect.top),
        br = NormalizedPoint(fallbackRect.right, fallbackRect.bottom),
        bl = NormalizedPoint(fallbackRect.left, fallbackRect.bottom),
      )
    }

    fun lerpPoint(a: NormalizedPoint, b: NormalizedPoint, t: Float): NormalizedPoint =
      NormalizedPoint(
        x = (a.x + (b.x - a.x) * t).coerceIn(0f, 1f),
        y = (a.y + (b.y - a.y) * t).coerceIn(0f, 1f),
      )
  }
}

/** Geometry & character-offset helpers for rotated text and handle-based text selection. */
object LensGeometry {
  fun angularDifferenceDeg(angleDegA: Float, angleDegB: Float): Float {
    var diff = (angleDegA - angleDegB) % 360f
    if (diff > 180f) diff -= 360f
    if (diff < -180f) diff += 360f
    return abs(diff)
  }

  /**
   * Maps normalized point `(x, y)` inside a bitmap that was rotated clockwise by [clockwiseDeg]
   * (`0`, `90`, `180`, `270`) back onto the unrotated image's normalized `(0..1)` coordinates.
   */
  fun inverseRotateNormalizedPoint(
    point: NormalizedPoint,
    clockwiseDeg: Int,
  ): NormalizedPoint {
    val normDeg = ((clockwiseDeg % 360) + 360) % 360
    return when (normDeg) {
      90 -> NormalizedPoint(x = point.y.coerceIn(0f, 1f), y = (1f - point.x).coerceIn(0f, 1f))
      180 -> NormalizedPoint(x = (1f - point.x).coerceIn(0f, 1f), y = (1f - point.y).coerceIn(0f, 1f))
      270 -> NormalizedPoint(x = (1f - point.y).coerceIn(0f, 1f), y = point.x.coerceIn(0f, 1f))
      else -> NormalizedPoint(x = point.x.coerceIn(0f, 1f), y = point.y.coerceIn(0f, 1f))
    }
  }

  /**
   * Computes proportional horizontal `0f..1f` character boundary offsets (`length = text.length + 1`)
   * so draggable start/end handles track wide CJK glyphs, capitals, lowercase, and narrow glyphs cleanly.
   */
  fun computeCharUOffsets(text: String): FloatArray {
    val len = text.length
    if (len == 0) return floatArrayOf(0f)
    val cumulative = FloatArray(len + 1)
    var sum = 0f
    for (i in 0 until len) {
      sum += charAdvanceWeight(text[i])
      cumulative[i + 1] = sum
    }
    if (sum <= 0f) return FloatArray(len + 1) { it.toFloat() / len }
    for (i in 1..len) {
      cumulative[i] /= sum
    }
    cumulative[len] = 1f
    return cumulative
  }

  /** Finds nearest character boundary `[0..text.length]` for normalized baseline coordinate `u`. */
  fun charIndexAtU(offsets: FloatArray, u: Float): Int {
    if (offsets.size <= 1) return 0
    val target = u.coerceIn(0f, 1f)
    var bestIdx = 0
    var bestDist = abs(target - offsets[0])
    for (i in 1 until offsets.size) {
      val d = abs(target - offsets[i])
      if (d < bestDist) {
        bestDist = d
        bestIdx = i
      }
    }
    return bestIdx
  }

  /** Returns inclusive-exclusive character range `[start, end)` of the word at [charIndex]. */
  fun wordRangeAround(text: String, charIndex: Int): IntRange {
    if (text.isEmpty()) return 0 until 0
    val idx = charIndex.coerceIn(0, text.lastIndex)
    val ch = text[idx]
    if (Character.isIdeographic(ch.code)) {
      // CJK characters are crisp single-or-adjacent character tokens; select 1 char initially so handles can widen freely.
      return idx..(idx + 1)
    }
    if (ch.isWhitespace()) {
      val nextNonWs = (idx until text.length).firstOrNull { !text[it].isWhitespace() }
      val prevNonWs = (idx downTo 0).firstOrNull { !text[it].isWhitespace() }
      val pivot = nextNonWs ?: prevNonWs ?: return idx..(idx + 1)
      return wordRangeAround(text, pivot)
    }
    var start = idx
    while (start > 0 && isWordChar(text[start - 1])) start--
    var end = idx + 1
    while (end < text.length && isWordChar(text[end])) end++
    return start until end
  }

  private fun isWordChar(ch: Char): Boolean =
    (ch.isLetterOrDigit() && !Character.isIdeographic(ch.code)) || ch == '\'' || ch == '\u2019' || ch == '-'

  private fun charAdvanceWeight(ch: Char): Float =
    when {
      ch.isWhitespace() -> 0.55f
      Character.isIdeographic(ch.code) -> 1.7f
      ch in "ijlIJ1.,:;!|'`" -> 0.52f
      ch in "mwMW@%#&" -> 1.4f
      ch.isUpperCase() -> 1.15f
      else -> 0.95f
    }
}
