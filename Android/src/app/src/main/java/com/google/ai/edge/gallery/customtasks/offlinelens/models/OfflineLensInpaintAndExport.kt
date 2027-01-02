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

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.scale
import androidx.core.graphics.withSave
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Merged paragraph-level translation overlay rendered directly inside the photo using sampled
 * sign/paper background colors and high-contrast ink.
 */
data class InpaintedParagraphOverlay(
  val paragraphId: String,
  val quad: LensOrientedQuad,
  val angleDeg: Float,
  val widthNorm: Float,
  val heightNorm: Float,
  val originalText: String,
  val translatedText: String,
  val backdropColorArgb: Int,
  val textColorArgb: Int,
)

/**
 * Pure geometry, viewport prioritization, border-color sampling, and inpainted paragraph layout
 * helpers shared between the live Compose canvas and offline JPEG/gallery export.
 */
object OfflineLensInpaintHelper {

  /**
   * Computes a tight oriented polygon enclosing all [lines] belonging to one paragraph along the
   * first line's baseline frame, adding gentle margin so auto-fitted paragraph translations replace
   * the underlying ink cleanly.
   */
  fun computeMergedParagraphQuad(
    lines: List<SpottedTextBlock>,
    aspectRatio: Float = 1f,
  ): LensOrientedQuad {
    val safeAspect = aspectRatio.coerceAtLeast(0.1f)
    if (lines.size == 1) {
      val q = lines.first().orientedQuad()
      return padOrientedQuad(q = q, safeAspect = safeAspect, padUFrac = 0.02f, padVFrac = 0.14f)
    }

    val anchorQuad = lines.first().orientedQuad()
    val dx = (anchorQuad.tr.x - anchorQuad.tl.x) * safeAspect
    val dy = anchorQuad.tr.y - anchorQuad.tl.y
    val len = hypot(dx, dy).coerceAtLeast(1e-4f)
    val ux = dx / len
    val uy = dy / len
    var vx = -uy
    var vy = ux
    val downCheck =
      (anchorQuad.bl.x - anchorQuad.tl.x) * safeAspect * vx + (anchorQuad.bl.y - anchorQuad.tl.y) * vy
    if (downCheck < 0f) {
      vx = -vx
      vy = -vy
    }

    var minU = Float.POSITIVE_INFINITY
    var maxU = Float.NEGATIVE_INFINITY
    var minV = Float.POSITIVE_INFINITY
    var maxV = Float.NEGATIVE_INFINITY
    for (line in lines) {
      for (pt in line.orientedQuad().points()) {
        val sx = pt.x * safeAspect
        val sy = pt.y
        val projU = sx * ux + sy * uy
        val projV = sx * vx + sy * vy
        minU = min(minU, projU)
        maxU = max(maxU, projU)
        minV = min(minV, projV)
        maxV = max(maxV, projV)
      }
    }

    val padU = max(0.008f, (maxU - minU) * 0.02f)
    val padV = max(0.006f, ((maxV - minV) / lines.size.coerceAtLeast(1)) * 0.14f)
    val u0 = minU - padU
    val u1 = maxU + padU
    val v0 = minV - padV
    val v1 = maxV + padV

    fun fromUv(u: Float, v: Float): NormalizedPoint {
      val sx = u * ux + v * vx
      val sy = u * uy + v * vy
      return NormalizedPoint(
        x = (sx / safeAspect).coerceIn(0f, 1f),
        y = sy.coerceIn(0f, 1f),
      )
    }

    return LensOrientedQuad(
      tl = fromUv(u0, v0),
      tr = fromUv(u1, v0),
      br = fromUv(u1, v1),
      bl = fromUv(u0, v1),
    )
  }

  private fun padOrientedQuad(
    q: LensOrientedQuad,
    safeAspect: Float,
    padUFrac: Float,
    padVFrac: Float,
  ): LensOrientedQuad {
    val cx = (q.tl.x + q.tr.x + q.br.x + q.bl.x) * 0.25f
    val cy = (q.tl.y + q.tr.y + q.br.y + q.bl.y) * 0.25f
    val sx = 1f + padUFrac
    val sy = 1f + padVFrac
    val halfW = ((q.tr.x - q.tl.x) * safeAspect) to (q.tr.y - q.tl.y)
    val halfH = ((q.bl.x - q.tl.x) * safeAspect) to (q.bl.y - q.tl.y)
    val uLen = hypot(halfW.first, halfW.second).coerceAtLeast(1e-4f)
    val vLen = hypot(halfH.first, halfH.second).coerceAtLeast(1e-4f)
    val uVec = (halfW.first / uLen) to (halfW.second / uLen)
    val vVec = (halfH.first / vLen) to (halfH.second / vLen)
    val newHalfU = uLen * 0.5f * sx
    val newHalfV = vLen * 0.5f * sy

    fun corner(du: Float, dv: Float): NormalizedPoint {
      val px = cx * safeAspect + du * newHalfU * uVec.first + dv * newHalfV * vVec.first
      val py = cy + du * newHalfU * uVec.second + dv * newHalfV * vVec.second
      return NormalizedPoint((px / safeAspect).coerceIn(0f, 1f), py.coerceIn(0f, 1f))
    }

    return LensOrientedQuad(
      tl = corner(-1f, -1f),
      tr = corner(+1f, -1f),
      br = corner(+1f, +1f),
      bl = corner(-1f, +1f),
    )
  }

  /**
   * Orders paragraphs so paragraphs visible inside [viewportNormRect] are translated first when a
   * dense page exceeds [maxCount] paragraphs, breaking ties by distance to viewport center.
   */
  fun prioritizeParagraphsForTranslation(
    paragraphs: List<Pair<String, List<SpottedTextBlock>>>,
    viewportNormRect: NormalizedRect?,
    maxCount: Int,
  ): List<Pair<String, List<SpottedTextBlock>>> {
    if (paragraphs.size <= maxCount && viewportNormRect == null) return paragraphs
    if (viewportNormRect == null) return paragraphs.take(maxCount)

    fun paraBounds(lines: List<SpottedTextBlock>): NormalizedRect {
      var l = 1f
      var t = 1f
      var r = 0f
      var b = 0f
      for (line in lines) {
        l = min(l, line.boundingBox.left)
        t = min(t, line.boundingBox.top)
        r = max(r, line.boundingBox.right)
        b = max(b, line.boundingBox.bottom)
      }
      return NormalizedRect(l, t, r, b)
    }

    val vpCx = viewportNormRect.centerX
    val vpCy = viewportNormRect.centerY
    return paragraphs
      .sortedWith(
        compareByDescending<Pair<String, List<SpottedTextBlock>>> { (_, lines) ->
          paraBounds(lines).intersects(viewportNormRect)
        }
          .thenBy { (_, lines) ->
            val bounds = paraBounds(lines)
            val dx = bounds.centerX - vpCx
            val dy = bounds.centerY - vpCy
            dx * dx + dy * dy
          }
          .thenBy { (_, lines) -> lines.firstOrNull()?.boundingBox?.top ?: 0f }
      )
      .take(maxCount)
  }

  /**
   * Builds style-matched [InpaintedParagraphOverlay] models for all paragraphs that already have a
   * translated string in [translatedParagraphsById] (or line-level fallbacks).
   */
  fun buildInpaintedParagraphOverlays(
    bitmap: Bitmap?,
    blocks: List<SpottedTextBlock>,
    translatedParagraphsById: Map<String, String>,
    aspectRatio: Float = 1f,
  ): List<InpaintedParagraphOverlay> {
    if (blocks.isEmpty()) return emptyList()
    val safeAspect = aspectRatio.coerceAtLeast(0.1f)
    val grouped = linkedMapOf<String, MutableList<SpottedTextBlock>>()
    for (block in blocks) {
      grouped.getOrPut(block.paragraphId) { mutableListOf() }.add(block)
    }

    val overlays = mutableListOf<InpaintedParagraphOverlay>()
    for ((paraId, lines) in grouped) {
      val explicitParaTx = translatedParagraphsById[paraId]?.trim().orEmpty()
      val fallbackLineTx =
        lines
          .mapNotNull { it.translatedText?.trim()?.takeIf { t -> t.isNotEmpty() } }
          .joinToString(" ")
          .trim()
      val translatedText = explicitParaTx.ifEmpty { fallbackLineTx }
      if (translatedText.isEmpty()) continue

      val mergedQuad = computeMergedParagraphQuad(lines = lines, aspectRatio = safeAspect)
      val rawAngleDeg = mergedQuad.baselineAngleDeg(safeAspect)
      val widthNorm =
        hypot((mergedQuad.tr.x - mergedQuad.tl.x) * safeAspect, mergedQuad.tr.y - mergedQuad.tl.y) /
          safeAspect
      val heightNorm =
        hypot((mergedQuad.bl.x - mergedQuad.tl.x) * safeAspect, mergedQuad.bl.y - mergedQuad.tl.y)
      val (bgArgb, fgArgb) = sampleQuadBackdropAndInkColors(bitmap = bitmap, quad = mergedQuad)
      val origText = lines.joinToString(" ") { it.text.trim() }.replace(Regex("""\s+"""), " ").trim()

      overlays.add(
        InpaintedParagraphOverlay(
          paragraphId = paraId,
          quad = mergedQuad,
          angleDeg = rawAngleDeg,
          widthNorm = widthNorm.coerceAtLeast(0.02f),
          heightNorm = heightNorm.coerceAtLeast(0.015f),
          originalText = origText,
          translatedText = translatedText,
          backdropColorArgb = bgArgb,
          textColorArgb = fgArgb,
        )
      )
    }
    return overlays
  }

  /**
   * Samples border pixels just around the 4 outer edges of [quad] on [bitmap] to estimate the sign,
   * menu, or paper backdrop color using median filtering (resisting glyph pixels near edges).
   */
  fun sampleQuadBackdropAndInkColors(
    bitmap: Bitmap?,
    quad: LensOrientedQuad,
    stepsPerEdge: Int = 6,
  ): Pair<Int, Int> {
    if (bitmap == null || bitmap.isRecycled || bitmap.width < 4 || bitmap.height < 4) {
      return 0xEE161B24.toInt() to 0xFFFDFEFE.toInt()
    }
    val w = bitmap.width
    val h = bitmap.height
    val cx = (quad.tl.x + quad.tr.x + quad.br.x + quad.bl.x) * 0.25f
    val cy = (quad.tl.y + quad.tr.y + quad.br.y + quad.bl.y) * 0.25f

    fun pushOutward(pt: NormalizedPoint, extraFrac: Float = 0.04f): Pair<Int, Int> {
      val nx = (pt.x + (pt.x - cx) * extraFrac).coerceIn(0f, 1f)
      val ny = (pt.y + (pt.y - cy) * extraFrac).coerceIn(0f, 1f)
      return (nx * (w - 1)).roundToInt().coerceIn(0, w - 1) to
        (ny * (h - 1)).roundToInt().coerceIn(0, h - 1)
    }

    val corners = listOf(quad.tl, quad.tr, quad.br, quad.bl)
    val rgbSamples = mutableListOf<Triple<Int, Int, Int>>()
    for (edge in 0 until 4) {
      val a = corners[edge]
      val b = corners[(edge + 1) % 4]
      for (i in 0..stepsPerEdge) {
        val t = i.toFloat() / stepsPerEdge.toFloat()
        val edgePt = NormalizedPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
        val (sx, sy) = pushOutward(edgePt)
        val px = bitmap.getPixel(sx, sy)
        rgbSamples.add(Triple(Color.red(px), Color.green(px), Color.blue(px)))
      }
    }
    val (r, g, b) = computeMedianRgb(rgbSamples) ?: return 0xEE161B24.toInt() to 0xFFFDFEFE.toInt()
    val bgArgb = (0xF2 shl 24) or (r shl 16) or (g shl 8) or b
    val fgArgb = pickContrastingTextColor(r = r, g = g, b = b)
    return bgArgb to fgArgb
  }

  /** Median R/G/B tuple across sampled border pixels to reject outliers from neighboring strokes. */
  fun computeMedianRgb(samples: List<Triple<Int, Int, Int>>): Triple<Int, Int, Int>? {
    if (samples.isEmpty()) return null
    val rs = samples.map { it.first }.sorted()
    val gs = samples.map { it.second }.sorted()
    val bs = samples.map { it.third }.sorted()
    val mid = samples.size / 2
    return Triple(rs[mid].coerceIn(0, 255), gs[mid].coerceIn(0, 255), bs[mid].coerceIn(0, 255))
  }

  /** Picks high-contrast foreground ink (`dark charcoal` vs `crisp white`) using Rec.601 luminance. */
  fun pickContrastingTextColor(r: Int, g: Int, b: Int): Int {
    val luma = 0.299 * r + 0.587 * g + 0.114 * b
    return if (luma >= 145.0) 0xFF14161A.toInt() else 0xFFFDFEFE.toInt()
  }

  /** Crops [regionNorm] from [source], capped at [maxLongestDim] for fast OCR or VLM inference. */
  fun cropRegionToBitmap(
    source: Bitmap,
    regionNorm: NormalizedRect,
    maxLongestDim: Int = 1280,
  ): Bitmap? {
    if (source.isRecycled || source.width < 2 || source.height < 2) return null
    val w = source.width
    val h = source.height
    val leftPx = (regionNorm.left.coerceIn(0f, 1f) * w).roundToInt().coerceIn(0, w - 2)
    val topPx = (regionNorm.top.coerceIn(0f, 1f) * h).roundToInt().coerceIn(0, h - 2)
    val rightPx = (regionNorm.right.coerceIn(0f, 1f) * w).roundToInt().coerceIn(leftPx + 1, w)
    val bottomPx = (regionNorm.bottom.coerceIn(0f, 1f) * h).roundToInt().coerceIn(topPx + 1, h)
    val cropped = Bitmap.createBitmap(source, leftPx, topPx, rightPx - leftPx, bottomPx - topPx)
    val longest = max(cropped.width, cropped.height)
    if (longest <= maxLongestDim) return cropped
    val scale = maxLongestDim.toFloat() / longest.toFloat()
    val scaledW = (cropped.width * scale).roundToInt().coerceAtLeast(1)
    val scaledH = (cropped.height * scale).roundToInt().coerceAtLeast(1)
    val scaled = cropped.scale(scaledW, scaledH)
    if (scaled !== cropped && !cropped.isRecycled) cropped.recycle()
    return scaled
  }
}

/** Bakes style-matched inpainted translation overlays onto a photo bitmap for sharing or saving. */
object OfflineLensImageExporter {
  private const val EXPORT_DIR = "lens_exports"
  private const val EXPORT_SUBFOLDER = "EdgeGallery"

  fun renderTranslatedBitmapForExport(
    source: Bitmap,
    overlays: List<InpaintedParagraphOverlay>,
  ): Bitmap {
    val out = source.copy(Bitmap.Config.ARGB_8888, true)
    if (overlays.isEmpty()) return out

    val canvas = Canvas(out)
    val w = out.width.toFloat()
    val h = out.height.toFloat()
    val minDim = min(w, h)

    for (overlay in overlays) {
      val q = overlay.quad
      val tlx = q.tl.x * w
      val tly = q.tl.y * h
      val trx = q.tr.x * w
      val try_ = q.tr.y * h
      val brx = q.br.x * w
      val bry = q.br.y * h
      val blx = q.bl.x * w
      val bly = q.bl.y * h

      val boxW = hypot(trx - tlx, try_ - tly).coerceAtLeast(28f)
      val boxH = hypot(blx - tlx, bly - tly).coerceAtLeast(18f)
      val rawAngleDeg = (atan2((try_ - tly).toDouble(), (trx - tlx).toDouble()) * 180.0 / PI).toFloat()
      val isUpsideDown = abs(rawAngleDeg) > 105f
      val displayAngle =
        when {
          !isUpsideDown -> rawAngleDeg
          rawAngleDeg > 0f -> rawAngleDeg - 180f
          else -> rawAngleDeg + 180f
        }
      val pivotX = if (isUpsideDown) (tlx + trx + brx + blx) * 0.25f else tlx
      val pivotY = if (isUpsideDown) (tly + try_ + bry + bly) * 0.25f else tly
      val localLeft = if (isUpsideDown) -boxW * 0.5f else 0f
      val localTop = if (isUpsideDown) -boxH * 0.5f else 0f
      val cornerRadius = (min(boxW, boxH) * 0.14f).coerceIn(4f, minDim * 0.03f)
      val bleed = max(2.5f, min(boxW, boxH) * 0.06f)

      val featherColor = (0x6E shl 24) or (overlay.backdropColorArgb and 0x00FFFFFF)
      val featherPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = featherColor
          maskFilter = BlurMaskFilter(max(3f, bleed * 0.9f), BlurMaskFilter.Blur.NORMAL)
        }
      val fillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = (0xFA shl 24) or (overlay.backdropColorArgb and 0x00FFFFFF)
        }

      val textPadH = max(4f, boxW * 0.03f)
      val textPadV = max(2f, boxH * 0.03f)
      val availW = (boxW - textPadH * 2f).roundToInt().coerceAtLeast(10)
      val availH = (boxH - textPadV * 2f).coerceAtLeast(8f)

      val textPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
          color = overlay.textColorArgb
          textSize = max(10f, boxH * 0.52f)
        }
      val layout = buildBestFittingStaticLayout(overlay.translatedText, textPaint, availW, availH)

      canvas.withSave {
        translate(pivotX, pivotY)
        rotate(displayAngle)
        val featherRect =
          RectF(localLeft - bleed, localTop - bleed, localLeft + boxW + bleed, localTop + boxH + bleed)
        drawRoundRect(featherRect, cornerRadius + bleed * 0.5f, cornerRadius + bleed * 0.5f, featherPaint)

        val innerRect = RectF(localLeft, localTop, localLeft + boxW, localTop + boxH)
        drawRoundRect(innerRect, cornerRadius, cornerRadius, fillPaint)

        clipRect(innerRect)
        val dy = localTop + ((boxH - layout.height) * 0.5f).coerceAtLeast(textPadV * 0.5f)
        translate(localLeft + textPadH, dy)
        layout.draw(canvas)
      }
    }
    return out
  }

  private fun buildBestFittingStaticLayout(
    text: String,
    paint: TextPaint,
    widthPx: Int,
    maxHeightPx: Float,
  ): StaticLayout {
    val minSizePx = 8f
    var lo = minSizePx
    var hi = max(minSizePx * 1.4f, maxHeightPx * 0.65f)
    var bestSize = minSizePx

    fun makeLayout(sizePx: Float): StaticLayout {
      paint.textSize = sizePx
      return StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setIncludePad(false)
        .setLineSpacing(0f, 1.08f)
        .build()
    }

    for (iter in 0 until 12) {
      val mid = (lo + hi) * 0.5f
      val candidate = makeLayout(mid)
      if (candidate.height <= maxHeightPx) {
        bestSize = mid
        lo = mid
      } else {
        hi = mid
      }
    }
    return makeLayout(bestSize)
  }

  fun saveExportedBitmapForShare(context: Context, bitmap: Bitmap): File? =
    runCatching {
      val dir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
      val outFile = File(dir, "offline_lens_translated_${System.currentTimeMillis()}.jpg")
      FileOutputStream(outFile).use { stream ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream)
      }
      outFile
    }.getOrNull()

  fun saveExportedBitmapToGallery(context: Context, bitmap: Bitmap): Uri? =
    runCatching {
      val filename = "OfflineLens_${System.currentTimeMillis()}.jpg"
      val resolver = context.contentResolver
      val values =
        ContentValues().apply {
          put(MediaStore.Images.Media.DISPLAY_NAME, filename)
          put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(
              MediaStore.Images.Media.RELATIVE_PATH,
              "${Environment.DIRECTORY_PICTURES}/$EXPORT_SUBFOLDER",
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
          }
        }
      val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
      resolver.openOutputStream(uri)?.use { stream ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, 94, stream)
      } ?: return null
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val cleared = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        resolver.update(uri, cleared, null, null)
      }
      uri
    }.getOrNull()
}
