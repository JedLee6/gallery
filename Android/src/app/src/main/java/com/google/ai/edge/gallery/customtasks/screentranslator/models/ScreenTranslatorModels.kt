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

package com.google.ai.edge.gallery.customtasks.screentranslator.models

import android.graphics.Bitmap
import android.graphics.Color
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.offlinelens.models.NormalizedRect
import com.google.ai.edge.gallery.customtasks.offlinelens.models.SpottedTextBlock
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toEnglishName
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.proto.Language
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Active translation / copy trigger mode exposed in the floating bubble and setup screen. */
enum class ScreenTranslateMode {
  /** Capture entire visible screen, extract text (A11y + OCR), and overlay translations in place. */
  FULL_SCREEN,

  /** Drag a box anywhere on screen to crop, OCR, and copy/translate just that area. */
  REGION,

  /** Universal-Copy style selection overlay to inspect, tap, edit, copy, or translate blocks. */
  COPY,

  /** High-detail + rotated/vertical comic bubble grouping for manga and comics. */
  MANGA,

  /** Inspect focused chat input field, translate reply, and inject back into the input box. */
  INPUT_BOX,
}

/** Visual style of overlaid translation cards rendered on top of other apps. */
enum class ScreenOverlayBackdropStyle {
  AUTO_SAMPLE,
  DARK_PILL,
  COMIC_WHITE,
  TRANSPARENT_OUTLINE,
}

/** Origin of a spotted on-screen text block. */
enum class ScreenBlockSource {
  OCR,
  ACCESSIBILITY,
  HYBRID,
}

/** Live lifecycle phase of the floating Screen Translator overlay. */
enum class ScreenTranslatorPhase {
  IDLE,
  SELECTING_REGION,
  CAPTURING,
  OCR_SCANNING,
  TRANSLATING,
  SHOWING_OVERLAY,
  INPUT_PREVIEW,
  ERROR,
}

/** Permission readiness status shown in the setup screen and bubble tooltips. */
data class ScreenPermissionState(
  val hasOverlayPermission: Boolean = false,
  val hasAccessibilityService: Boolean = false,
  val hasMediaProjectionCapture: Boolean = false,
) {
  val canShowBubble: Boolean
    get() = hasOverlayPermission

  val canCaptureScreen: Boolean
    get() = hasAccessibilityService || hasMediaProjectionCapture
}

/** Visible text element captured from the Android Accessibility node tree. */
data class AccessibilityScreenTextNode(
  val id: Int,
  val leftPx: Int,
  val topPx: Int,
  val rightPx: Int,
  val bottomPx: Int,
  val text: String,
  val isEditable: Boolean = false,
  val isClickable: Boolean = false,
)

/** Snapshot of a focused or visible chat input field (`EditText`) for direct in-place translation. */
data class EditableInputBoxSnapshot(
  val packageName: String,
  val text: String,
  val leftPx: Int,
  val topPx: Int,
  val rightPx: Int,
  val bottomPx: Int,
  val undoPreviousText: String? = null,
)

/** Screen-coordinate rectangle & translated text rendered directly over apps, games, and manga. */
data class ScreenTextBlock(
  val id: String,
  val index: Int,
  val leftPx: Float,
  val topPx: Float,
  val rightPx: Float,
  val bottomPx: Float,
  val originalText: String,
  val translatedText: String = "",
  val source: ScreenBlockSource = ScreenBlockSource.OCR,
  val backdropColorArgb: Int = 0xE6141820.toInt(),
  val textColorArgb: Int = Color.WHITE,
  val rotationDeg: Float = 0f,
  val isVertical: Boolean = false,
  val isSelected: Boolean = false,
  val isTranslating: Boolean = false,
  val errorMessage: String? = null,
) {
  val widthPx: Float
    get() = (rightPx - leftPx).coerceAtLeast(1f)

  val heightPx: Float
    get() = (bottomPx - topPx).coerceAtLeast(1f)
}

/** Complete UI and overlay state for **Screen Translator**. */
data class ScreenTranslatorUiState(
  val ocrModel: Model? = null,
  val isOcrModelReady: Boolean = false,
  val translatorModel: Model? = null,
  val availableTranslatorModels: List<Model> = emptyList(),
  val isTranslatorReady: Boolean = false,
  val isInitializingTranslator: Boolean = false,
  val permissions: ScreenPermissionState = ScreenPermissionState(),
  val isBubbleEnabled: Boolean = false,
  val isQuickMenuExpanded: Boolean = false,
  val phase: ScreenTranslatorPhase = ScreenTranslatorPhase.IDLE,
  val activeMode: ScreenTranslateMode = ScreenTranslateMode.FULL_SCREEN,
  val backdropStyle: ScreenOverlayBackdropStyle = ScreenOverlayBackdropStyle.AUTO_SAMPLE,
  val screenTargetLanguage: Language = Language.LANGUAGE_ENGLISH,
  val inputTargetLanguage: Language = Language.LANGUAGE_JAPANESE,
  val dragBubbleSpotTranslate: Boolean = true,
  val autoReplaceInputBox: Boolean = false,
  val preferAccessibilityTextMerge: Boolean = true,
  val autoLoopEnabled: Boolean = false,
  val showOriginalOnOverlay: Boolean = false,
  val lastCapturedAppLabel: String = "",
  val lastCapturedPackageName: String = "",
  val blocks: List<ScreenTextBlock> = emptyList(),
  val latestPreviewBitmap: Bitmap? = null,
  val editableInputBox: EditableInputBoxSnapshot? = null,
  val inputTranslatedText: String = "",
  val statusMessage: String = "",
  val errorMessage: String? = null,
  val scanDurationMs: Long? = null,
) {
  val isBusy: Boolean
    get() =
      phase == ScreenTranslatorPhase.CAPTURING ||
        phase == ScreenTranslatorPhase.OCR_SCANNING ||
        phase == ScreenTranslatorPhase.TRANSLATING
}

/** Pure helper utilities for coordinate projection, hybrid merging, color sampling, and prompts. */
object ScreenTranslatorTextHelper {

  private const val BATCH_CHUNK_SIZE = 12
  private val BATCH_ITEM_REGEX = Regex("""^\s*\[(\d+)]\s*(.+?)\s*$""")
  private val LINE_PREFIX_REGEX = Regex("""^\s*\[?\d+[.):\]]\s*""")

  /** Projects a normalized `[0..1]` OCR rect inside a crop region back into screen pixels. */
  fun projectNormalizedRectToScreen(
    normRect: NormalizedRect,
    cropLeftPx: Float,
    cropTopPx: Float,
    cropWidthPx: Float,
    cropHeightPx: Float,
    screenWidthPx: Int,
    screenHeightPx: Int,
  ): NormalizedRect {
    val maxW = screenWidthPx.coerceAtLeast(1).toFloat()
    val maxH = screenHeightPx.coerceAtLeast(1).toFloat()
    val l = (cropLeftPx + normRect.left.coerceIn(0f, 1f) * cropWidthPx).coerceIn(0f, maxW)
    val t = (cropTopPx + normRect.top.coerceIn(0f, 1f) * cropHeightPx).coerceIn(0f, maxH)
    val r = (cropLeftPx + normRect.right.coerceIn(0f, 1f) * cropWidthPx).coerceIn(l + 1f, maxW)
    val b = (cropTopPx + normRect.bottom.coerceIn(0f, 1f) * cropHeightPx).coerceIn(t + 1f, maxH)
    return NormalizedRect(left = l, top = t, right = r, bottom = b)
  }

  /**
   * Groups OCR line quads into coherent paragraph/dialogue-bubble blocks and optionally merges
   * exact Accessibility UI text nodes (preferring crisp Accessibility strings when boxes overlap
   * significantly while keeping pure-visual OCR detections for games, manga, WebViews, and images).
   */
  fun mergeAccessibilityAndOcrBlocks(
    a11yNodes: List<AccessibilityScreenTextNode>,
    ocrBlocks: List<SpottedTextBlock>,
    cropLeftPx: Float,
    cropTopPx: Float,
    cropWidthPx: Float,
    cropHeightPx: Float,
    screenWidthPx: Int,
    screenHeightPx: Int,
    mergeMangaParagraphs: Boolean = false,
    preferAccessibilityText: Boolean = true,
  ): List<ScreenTextBlock> {
    val out = mutableListOf<ScreenTextBlock>()

    // 1. Group OCR lines by paragraphId (or comic bubble cluster in Manga mode).
    val groupedOcr = linkedMapOf<String, MutableList<SpottedTextBlock>>()
    for (block in ocrBlocks) {
      val clean = block.text.trim()
      if (clean.isEmpty()) continue
      val key = block.paragraphId.ifBlank { block.id }
      groupedOcr.getOrPut(key) { mutableListOf() }.add(block)
    }

    val ocrCandidates =
      groupedOcr.values.mapIndexed { idx, group ->
        val sorted = group.sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left }))
        var minL = 1f
        var minT = 1f
        var maxR = 0f
        var maxB = 0f
        for (line in sorted) {
          minL = min(minL, line.boundingBox.left)
          minT = min(minT, line.boundingBox.top)
          maxR = max(maxR, line.boundingBox.right)
          maxB = max(maxB, line.boundingBox.bottom)
        }
        val projected =
          projectNormalizedRectToScreen(
            normRect = NormalizedRect(minL, minT, maxR, maxB),
            cropLeftPx = cropLeftPx,
            cropTopPx = cropTopPx,
            cropWidthPx = cropWidthPx,
            cropHeightPx = cropHeightPx,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
          )
        val joinedText = joinGroupLines(sorted, preferNoSpaceWhenCjk = mergeMangaParagraphs)
        val boxW = (projected.right - projected.left).coerceAtLeast(1f)
        val boxH = (projected.bottom - projected.top).coerceAtLeast(1f)
        val aspectRatio = (cropWidthPx / cropHeightPx.coerceAtLeast(1f)).coerceAtLeast(0.1f)
        val firstAngleDeg =
          sorted.firstOrNull()?.orientedQuad()?.baselineAngleDeg(aspectRatio = aspectRatio) ?: 0f
        val isVertical =
          sorted.any {
            val angle = it.orientedQuad().baselineAngleDeg(aspectRatio = aspectRatio)
            abs(abs(angle) - 90f) < 28f
          } || (mergeMangaParagraphs && boxH > boxW * 1.45f)
        ScreenTextBlock(
          id = "ocr_${idx}_${UUID.randomUUID().toString().take(6)}",
          index = idx,
          leftPx = projected.left,
          topPx = projected.top,
          rightPx = projected.right,
          bottomPx = projected.bottom,
          originalText = joinedText,
          source = ScreenBlockSource.OCR,
          isVertical = isVertical,
          rotationDeg = firstAngleDeg,
        )
      }

    // 2. Integrate Accessibility nodes when enabled, deduplicating overlapping boxes.
    val validA11y =
      if (preferAccessibilityText) {
        a11yNodes.filter { node ->
          val clean = node.text.trim()
          clean.length >= 2 &&
            clean.any { it.isLetterOrDigit() } &&
            (node.rightPx - node.leftPx) >= 12 &&
            (node.bottomPx - node.topPx) >= 12
        }
      } else {
        emptyList()
      }

    val matchedOcrIndices = mutableSetOf<Int>()
    for (node in validA11y) {
      val nl = node.leftPx.toFloat()
      val nt = node.topPx.toFloat()
      val nr = node.rightPx.toFloat()
      val nb = node.bottomPx.toFloat()
      val cleanNodeText = node.text.replace(Regex("""\s+"""), " ").trim()
      if (cleanNodeText.isEmpty()) continue

      var hadOcrOverlap = false
      for ((ocrIdx, ocrBlock) in ocrCandidates.withIndex()) {
        val iou = computeRectIoU(nl, nt, nr, nb, ocrBlock.leftPx, ocrBlock.topPx, ocrBlock.rightPx, ocrBlock.bottomPx)
        val containRatio =
          computeIntersectionOverSmaller(
            nl,
            nt,
            nr,
            nb,
            ocrBlock.leftPx,
            ocrBlock.topPx,
            ocrBlock.rightPx,
            ocrBlock.bottomPx,
          )
        if (iou >= 0.36f || containRatio >= 0.65f) {
          hadOcrOverlap = true
          matchedOcrIndices.add(ocrIdx)
        }
      }
      out.add(
        ScreenTextBlock(
          id = "a11y_${node.id}_${out.size}",
          index = out.size,
          leftPx = nl,
          topPx = nt,
          rightPx = nr,
          bottomPx = nb,
          originalText = cleanNodeText,
          source = if (hadOcrOverlap) ScreenBlockSource.HYBRID else ScreenBlockSource.ACCESSIBILITY,
        )
      )
    }

    for ((ocrIdx, ocrBlock) in ocrCandidates.withIndex()) {
      if (ocrIdx in matchedOcrIndices) continue
      val clean = ocrBlock.originalText.trim()
      if (clean.isEmpty() || !clean.any { it.isLetterOrDigit() }) continue
      out.add(ocrBlock.copy(index = out.size))
    }

    // Remove nested near-duplicate blocks with identical normalized text.
    val deduped = mutableListOf<ScreenTextBlock>()
    for (cand in out.sortedWith(compareBy({ it.topPx }, { it.leftPx }))) {
      val norm = normalizeCompare(cand.originalText)
      val duplicate =
        deduped.any { existing ->
          normalizeCompare(existing.originalText) == norm &&
            computeIntersectionOverSmaller(
              existing.leftPx,
              existing.topPx,
              existing.rightPx,
              existing.bottomPx,
              cand.leftPx,
              cand.topPx,
              cand.rightPx,
              cand.bottomPx,
            ) >= 0.55f
        }
      if (!duplicate) {
        deduped.add(cand.copy(index = deduped.size))
      }
    }
    return deduped
  }

  /** Builds a numbered `[1] ...` prompt batch for translating up to [BATCH_CHUNK_SIZE] screen blocks. */
  fun buildBatchTranslationPrompt(
    blocks: List<ScreenTextBlock>,
    targetLanguage: Language,
  ): String {
    val targetName = targetLanguage.toEnglishName()
    return buildString {
      appendLine("Translate each numbered on-screen text block below into natural $targetName.")
      appendLine("Preserve the exact [index] prefix on every line and output ONLY the translated lines.")
      appendLine()
      blocks.forEachIndexed { idx, block ->
        val clean = block.originalText.replace(Regex("""\s+"""), " ").trim()
        append('[').append(idx + 1).append("] ").appendLine(clean)
      }
    }.trim()
  }

  /** Splits blocks into bounded LLM batch chunks so context windows stay fast and clean. */
  fun chunkForBatchTranslation(blocks: List<ScreenTextBlock>): List<List<ScreenTextBlock>> =
    blocks.chunked(BATCH_CHUNK_SIZE)

  /** Parses `[1] ...` numbered lines back to zero-based indices inside a chunk. */
  fun parseBatchTranslations(rawOutput: String, expectedCount: Int): Map<Int, String> {
    if (expectedCount <= 0 || rawOutput.isBlank()) return emptyMap()
    val result = mutableMapOf<Int, String>()
    val fallbackLines = mutableListOf<String>()
    for (line in rawOutput.lines()) {
      val trimmed = line.trim()
      if (trimmed.isEmpty()) continue
      val match = BATCH_ITEM_REGEX.matchEntire(trimmed)
      if (match != null) {
        val index = match.groupValues[1].toIntOrNull()?.minus(1)
        val text = LiveTranslateLanguageHelper.sanitizeTranslationOutput(match.groupValues[2], "")
        if (index != null && index in 0 until expectedCount && text.isNotEmpty()) {
          result[index] = text
        }
      } else {
        val stripped = LINE_PREFIX_REGEX.replaceFirst(trimmed, "").trim()
        val cleaned = LiveTranslateLanguageHelper.sanitizeTranslationOutput(stripped, "")
        if (cleaned.isNotEmpty()) fallbackLines.add(cleaned)
      }
    }
    if (result.isEmpty() && fallbackLines.isNotEmpty()) {
      fallbackLines.take(expectedCount).forEachIndexed { idx, value ->
        result[idx] = value
      }
    }
    return result
  }

  /**
   * Samples border pixels just inside/around `[leftPx, topPx, rightPx, bottomPx]` on [bitmap] to
   * pick a natural backdrop fill color and high-contrast foreground text color (`BLACK` vs `WHITE`).
   */
  fun sampleBackdropColors(
    bitmap: Bitmap?,
    leftPx: Float,
    topPx: Float,
    rightPx: Float,
    bottomPx: Float,
    scaleX: Float,
    scaleY: Float,
  ): Pair<Int, Int> {
    if (bitmap == null || bitmap.isRecycled || bitmap.width < 4 || bitmap.height < 4) {
      return 0xE6141820.toInt() to Color.WHITE
    }
    val bx1 = (leftPx * scaleX).toInt().coerceIn(0, bitmap.width - 1)
    val by1 = (topPx * scaleY).toInt().coerceIn(0, bitmap.height - 1)
    val bx2 = (rightPx * scaleX).toInt().coerceIn(bx1, bitmap.width - 1)
    val by2 = (bottomPx * scaleY).toInt().coerceIn(by1, bitmap.height - 1)

    val rs = mutableListOf<Int>()
    val gs = mutableListOf<Int>()
    val bs = mutableListOf<Int>()
    val steps = 6
    for (i in 0..steps) {
      val frac = i / steps.toFloat()
      val px = (bx1 + (bx2 - bx1) * frac).toInt().coerceIn(0, bitmap.width - 1)
      val py = (by1 + (by2 - by1) * frac).toInt().coerceIn(0, bitmap.height - 1)
      val sampleCoords = listOf(px to by1, px to by2, bx1 to py, bx2 to py)
      for ((sx, sy) in sampleCoords) {
        val c = bitmap.getPixel(sx, sy)
        rs.add(Color.red(c))
        gs.add(Color.green(c))
        bs.add(Color.blue(c))
      }
    }
    if (rs.isEmpty()) return 0xE6141820.toInt() to Color.WHITE
    rs.sort()
    gs.sort()
    bs.sort()
    val mid = rs.size / 2
    val r = rs[mid]
    val g = gs[mid]
    val b = bs[mid]
    val bgArgb = (236 shl 24) or (r shl 16) or (g shl 8) or b
    val textArgb = pickContrastingTextColor(r = r, g = g, b = b)
    return bgArgb to textArgb
  }

  /** Picks crisp dark or white text color based on WCAG relative luminance approximation. */
  fun pickContrastingTextColor(r: Int, g: Int, b: Int): Int {
    val luma = 0.299 * r + 0.587 * g + 0.114 * b
    return if (luma >= 145.0) 0xFF121418.toInt() else Color.WHITE
  }

  /** Fast coarse visual difference fraction `[0..1]` between two screen grabs for Auto Loop mode. */
  fun computeBitmapDifferenceFraction(a: Bitmap, b: Bitmap): Float {
    if (a.isRecycled || b.isRecycled || a.width <= 0 || a.height <= 0 || b.width <= 0 || b.height <= 0) {
      return 1f
    }
    val grid = 16
    var diffSum = 0L
    val samples = grid * grid
    for (gy in 0 until grid) {
      val ay = ((gy + 0.5f) / grid * a.height).toInt().coerceIn(0, a.height - 1)
      val by = ((gy + 0.5f) / grid * b.height).toInt().coerceIn(0, b.height - 1)
      for (gx in 0 until grid) {
        val ax = ((gx + 0.5f) / grid * a.width).toInt().coerceIn(0, a.width - 1)
        val bx = ((gx + 0.5f) / grid * b.width).toInt().coerceIn(0, b.width - 1)
        val ca = a.getPixel(ax, ay)
        val cb = b.getPixel(bx, by)
        val lumaA = (Color.red(ca) * 30 + Color.green(ca) * 59 + Color.blue(ca) * 11) / 100
        val lumaB = (Color.red(cb) * 30 + Color.green(cb) * 59 + Color.blue(cb) * 11) / 100
        diffSum += abs(lumaA - lumaB)
      }
    }
    return (diffSum.toFloat() / (samples * 255f)).coerceIn(0f, 1f)
  }

  private fun joinGroupLines(
    lines: List<SpottedTextBlock>,
    preferNoSpaceWhenCjk: Boolean,
  ): String {
    if (lines.isEmpty()) return ""
    val sb = StringBuilder()
    for ((idx, line) in lines.withIndex()) {
      val clean = line.text.trim()
      if (clean.isEmpty()) continue
      if (sb.isNotEmpty()) {
        val lastChar = sb.last()
        val firstChar = clean.first()
        val bothCjk = isCjkOrKanaOrHangul(lastChar) && isCjkOrKanaOrHangul(firstChar)
        if (!bothCjk && !preferNoSpaceWhenCjk) {
          sb.append(' ')
        } else if (!bothCjk && idx > 0 && lastChar.isLetterOrDigit() && firstChar.isLetterOrDigit()) {
          sb.append(' ')
        }
      }
      sb.append(clean)
    }
    return sb.toString().trim()
  }

  private fun isCjkOrKanaOrHangul(ch: Char): Boolean {
    val script = Character.UnicodeScript.of(ch.code)
    return script == Character.UnicodeScript.HAN ||
      script == Character.UnicodeScript.HIRAGANA ||
      script == Character.UnicodeScript.KATAKANA ||
      script == Character.UnicodeScript.HANGUL
  }

  private fun normalizeCompare(text: String): String =
    text.lowercase().replace(Regex("""\s+"""), " ").trim()

  private fun computeRectIoU(
    l1: Float,
    t1: Float,
    r1: Float,
    b1: Float,
    l2: Float,
    t2: Float,
    r2: Float,
    b2: Float,
  ): Float {
    val interL = max(l1, l2)
    val interT = max(t1, t2)
    val interR = min(r1, r2)
    val interB = min(b1, b2)
    val iw = (interR - interL).coerceAtLeast(0f)
    val ih = (interB - interT).coerceAtLeast(0f)
    val inter = iw * ih
    if (inter <= 0f) return 0f
    val a1 = ((r1 - l1).coerceAtLeast(0f)) * ((b1 - t1).coerceAtLeast(0f))
    val a2 = ((r2 - l2).coerceAtLeast(0f)) * ((b2 - t2).coerceAtLeast(0f))
    val union = (a1 + a2 - inter).coerceAtLeast(1f)
    return inter / union
  }

  private fun computeIntersectionOverSmaller(
    l1: Float,
    t1: Float,
    r1: Float,
    b1: Float,
    l2: Float,
    t2: Float,
    r2: Float,
    b2: Float,
  ): Float {
    val interL = max(l1, l2)
    val interT = max(t1, t2)
    val interR = min(r1, r2)
    val interB = min(b1, b2)
    val iw = (interR - interL).coerceAtLeast(0f)
    val ih = (interB - interT).coerceAtLeast(0f)
    val inter = iw * ih
    if (inter <= 0f) return 0f
    val a1 = ((r1 - l1).coerceAtLeast(0f)) * ((b1 - t1).coerceAtLeast(0f))
    val a2 = ((r2 - l2).coerceAtLeast(0f)) * ((b2 - t2).coerceAtLeast(0f))
    val smaller = min(a1, a2).coerceAtLeast(1f)
    return inter / smaller
  }
}
