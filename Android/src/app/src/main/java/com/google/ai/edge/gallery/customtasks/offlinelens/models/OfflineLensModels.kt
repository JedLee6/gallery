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

import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.defaultMainLanguage
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toEnglishName
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.SpeechEngineError
import com.google.ai.edge.gallery.proto.Language
import kotlin.math.max
import kotlin.math.min

/** Normalized `(x, y)` coordinate in `0f..1f` image space. */
data class NormalizedPoint(val x: Float, val y: Float)

/** Axis-aligned normalized bounding box in `0f..1f` image space. */
data class NormalizedRect(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
) {
  val width: Float
    get() = (right - left).coerceAtLeast(0f)

  val height: Float
    get() = (bottom - top).coerceAtLeast(0f)

  val area: Float
    get() = width * height

  val centerX: Float
    get() = (left + right) * 0.5f

  val centerY: Float
    get() = (top + bottom) * 0.5f

  fun containsPoint(x: Float, y: Float, padding: Float = 0f): Boolean =
    x >= (left - padding) && x <= (right + padding) && y >= (top - padding) && y <= (bottom + padding)

  fun intersects(other: NormalizedRect): Boolean =
    left < other.right && other.left < right && top < other.bottom && other.top < bottom
}

/** A single grounded text line recognized by PaddleOCR-VL-1.6 (`Spotting:`), grouped by paragraph. */
data class SpottedTextBlock(
  val id: String,
  val text: String,
  val quad: List<NormalizedPoint>,
  val boundingBox: NormalizedRect,
  val paragraphId: String = id,
  val translatedText: String? = null,
  val detectedLanguageCode: String? = null,
  val fromDetailTile: Boolean = false,
) {
  fun orientedQuad(): LensOrientedQuad = LensOrientedQuad.fromPoints(quad, boundingBox)
}

/** Character-level cursor within an ordered list of [SpottedTextBlock] lines. */
data class LensTextCursor(val lineIndex: Int, val charIndex: Int) : Comparable<LensTextCursor> {
  override fun compareTo(other: LensTextCursor): Int {
    val lineCmp = lineIndex.compareTo(other.lineIndex)
    return if (lineCmp != 0) lineCmp else charIndex.compareTo(other.charIndex)
  }
}

/** Normalized `(start <= end)` character-granular selection across one or more lines/paragraphs. */
data class LensTextSelection(val start: LensTextCursor, val end: LensTextCursor) {
  companion object {
    fun normalized(a: LensTextCursor, b: LensTextCursor): LensTextSelection =
      if (a <= b) LensTextSelection(a, b) else LensTextSelection(b, a)
  }
}

/** Which draggable teardrop handle the user is actively moving. */
enum class ActiveSelectionHandle {
  START,
  END,
}

/** Oriented sub-quad highlighted visually for a line slice inside a [LensTextSelection]. */
data class SelectedLineHighlight(
  val lineIndex: Int,
  val quad: LensOrientedQuad,
)

/** Screen/image-space anchors for the Start and End draggable teardrop handles. */
data class LensSelectionHandles(
  val startAnchorBottom: NormalizedPoint,
  val startBaselineAngleDeg: Float,
  val endAnchorBottom: NormalizedPoint,
  val endBaselineAngleDeg: Float,
)

/** Controls whether Offline Lens uses adaptive overlapping tiles or a fast single 560x560 pass. */
enum class OfflineLensScanMode {
  AUTO_TILED,
  SINGLE_PASS,
}

/** Controls whether Offline Lens scans sideways/rotated orientations (`90°` / `270°`). */
enum class OfflineLensOrientationMode {
  /** Scans 0°, automatically falling back to 90°/270°/180° if upright pass finds nothing. */
  AUTO,
  /** Scans 0°, 90° CW, and 270° CW in one pass for mixed horizontal & sideways text. */
  ALL_ANGLES,
}

/** UI state for the Offline Lens interactive OCR / highlight / Listen / Translate screen. */
data class OfflineLensUiState(
  val ocrModel: Model? = null,
  val isOcrModelReady: Boolean = false,
  val isCameraMode: Boolean = true,
  val useFrontCamera: Boolean = false,
  val isLoadingImage: Boolean = false,
  val isScanning: Boolean = false,
  val scanProgressCurrent: Int = 0,
  val scanProgressTotal: Int = 0,
  val scanMode: OfflineLensScanMode = OfflineLensScanMode.AUTO_TILED,
  val orientationMode: OfflineLensOrientationMode = OfflineLensOrientationMode.AUTO,
  val spottedBlocks: List<SpottedTextBlock> = emptyList(),
  val overlayParagraphs: List<InpaintedParagraphOverlay> = emptyList(),
  val translatedParagraphsCount: Int = 0,
  val totalParagraphsCount: Int = 0,
  val rawFallbackText: String = "",
  val selection: LensTextSelection? = null,
  val speakingBlockId: String? = null,
  val isSpeaking: Boolean = false,
  val ttsReadiness: SpeechEngineReadiness = SpeechEngineReadiness.READY,
  val speechEngineError: SpeechEngineError? = null,
  val targetLanguage: Language = defaultMainLanguage(),
  val availableTranslatorModels: List<Model> = emptyList(),
  val selectedTranslatorModel: Model? = null,
  val isTranslatorInitializing: Boolean = false,
  val isTranslating: Boolean = false,
  val translatedText: String = "",
  val showTranslatedOverlay: Boolean = false,
  val availableAiModels: List<Model> = emptyList(),
  val selectedAiModel: Model? = null,
  val isAiModelInitializing: Boolean = false,
  val isAskingAi: Boolean = false,
  val aiPromptText: String = "",
  val aiAnswerText: String = "",
  val isRegionToolActive: Boolean = false,
  val activeRegionNorm: NormalizedRect? = null,
  val regionCropPreviewBitmap: android.graphics.Bitmap? = null,
  val isExportingImage: Boolean = false,
  val historyRecords: List<OfflineLensHistoryRecord> = emptyList(),
  val isResultSheetExpanded: Boolean = true,
  val scanDurationMs: Long? = null,
  val errorMessage: String? = null,
) {
  val hasBlocks: Boolean
    get() = spottedBlocks.isNotEmpty()

  val selectedLineIndices: IntRange?
    get() {
      val sel = selection ?: return null
      if (spottedBlocks.isEmpty()) return null
      val first = sel.start.lineIndex.coerceIn(0, spottedBlocks.lastIndex)
      val last = sel.end.lineIndex.coerceIn(first, spottedBlocks.lastIndex)
      return first..last
    }

  val selectedParagraphCount: Int
    get() {
      val range = selectedLineIndices ?: return 0
      return range.map { spottedBlocks[it].paragraphId }.toSet().size
    }

  val selectedCharCount: Int
    get() = OfflineLensSelectionHelper.extractSelectedText(spottedBlocks, selection).length

  val regionBlocks: List<SpottedTextBlock>
    get() {
      val region = activeRegionNorm ?: return spottedBlocks
      val inside = spottedBlocks.filter { it.boundingBox.intersects(region) }
      return inside.ifEmpty { spottedBlocks }
    }

  val selectedBlocksForTranslation: List<SpottedTextBlock>
    get() {
      val range = selectedLineIndices ?: return regionBlocks
      val paraIds = range.map { spottedBlocks[it].paragraphId }.toSet()
      return spottedBlocks.filter { it.paragraphId in paraIds }
    }

  val activeTextForActions: String
    get() =
      when {
        spottedBlocks.isNotEmpty() && selection != null ->
          OfflineLensSelectionHelper.extractSelectedText(spottedBlocks, selection)
            .ifBlank { OfflineLensTextFormatter.formatParagraphs(regionBlocks) }
        spottedBlocks.isNotEmpty() -> OfflineLensTextFormatter.formatParagraphs(regionBlocks)
        else -> rawFallbackText.trim()
      }
}

/** Selection cursor calculation, character slicing, and Google-Lens teardrop handle positioning. */
object OfflineLensSelectionHelper {

  /** Finds the nearest [LensTextCursor] for touch `(px, py)` in normalized `0f..1f` coordinates. */
  fun findCursorAtPoint(
    lines: List<SpottedTextBlock>,
    px: Float,
    py: Float,
    aspectRatio: Float = 1f,
  ): LensTextCursor? {
    if (lines.isEmpty()) return null
    val directIdx =
      lines.indices
        .filter { idx -> lines[idx].orientedQuad().containsOrientedPoint(px, py, padU = 0.04f, padV = 0.22f) }
        .minByOrNull { idx ->
          lines[idx].orientedQuad().distanceSquaredAspectScaled(px, py, aspectRatio)
        }
    val chosenIdx =
      directIdx
        ?: lines.indices.minByOrNull { idx ->
          lines[idx].orientedQuad().distanceSquaredAspectScaled(px, py, aspectRatio)
        }
        ?: return null
    val line = lines[chosenIdx]
    val quad = line.orientedQuad()
    val u = quad.toLocalUv(px, py)?.first ?: run {
      val r = line.boundingBox
      ((px - r.left) / r.width.coerceAtLeast(1e-4f))
    }
    val offsets = LensGeometry.computeCharUOffsets(line.text)
    val charIdx = LensGeometry.charIndexAtU(offsets, u).coerceIn(0, line.text.length)
    return LensTextCursor(lineIndex = chosenIdx, charIndex = charIdx)
  }

  /** Selects the tapped word (with flexible start..end handles) or `null` if no line hits closely. */
  fun selectWordAtPoint(
    lines: List<SpottedTextBlock>,
    px: Float,
    py: Float,
    aspectRatio: Float = 1f,
  ): LensTextSelection? {
    val hitIdx =
      lines.indices
        .filter { idx -> lines[idx].orientedQuad().containsOrientedPoint(px, py, padU = 0.03f, padV = 0.20f) }
        .minByOrNull { idx -> lines[idx].orientedQuad().distanceSquaredAspectScaled(px, py, aspectRatio) }
        ?: return null
    val line = lines[hitIdx]
    if (line.text.isEmpty()) return null
    val u = line.orientedQuad().toLocalUv(px, py)?.first ?: 0.5f
    val offsets = LensGeometry.computeCharUOffsets(line.text)
    val charIdx = LensGeometry.charIndexAtU(offsets, u).coerceIn(0, line.text.lastIndex)
    val range = LensGeometry.wordRangeAround(line.text, charIdx)
    return LensTextSelection.normalized(
      LensTextCursor(hitIdx, range.first),
      LensTextCursor(hitIdx, (range.last + 1).coerceAtMost(line.text.length)),
    )
  }

  /** Selects the entire merged paragraph containing the tapped line. */
  fun selectParagraphAtPoint(
    lines: List<SpottedTextBlock>,
    px: Float,
    py: Float,
    aspectRatio: Float = 1f,
  ): LensTextSelection? {
    val hitIdx =
      lines.indices
        .filter { idx -> lines[idx].orientedQuad().containsOrientedPoint(px, py, padU = 0.04f, padV = 0.24f) }
        .minByOrNull { idx -> lines[idx].orientedQuad().distanceSquaredAspectScaled(px, py, aspectRatio) }
        ?: return null
    val targetParaId = lines[hitIdx].paragraphId
    val matching = lines.indices.filter { lines[it].paragraphId == targetParaId }
    val firstIdx = matching.first()
    val lastIdx = matching.last()
    return LensTextSelection(
      start = LensTextCursor(firstIdx, 0),
      end = LensTextCursor(lastIdx, lines[lastIdx].text.length),
    )
  }

  fun selectAll(lines: List<SpottedTextBlock>): LensTextSelection? {
    if (lines.isEmpty()) return null
    return LensTextSelection(
      start = LensTextCursor(0, 0),
      end = LensTextCursor(lines.lastIndex, lines.last().text.length),
    )
  }

  /** Returns normalized exact text covered by [selection], joining lines and separating paragraphs. */
  fun extractSelectedText(lines: List<SpottedTextBlock>, selection: LensTextSelection?): String {
    if (lines.isEmpty() || selection == null) return ""
    val sLine = selection.start.lineIndex.coerceIn(0, lines.lastIndex)
    val eLine = selection.end.lineIndex.coerceIn(sLine, lines.lastIndex)
    val sb = StringBuilder()
    var prevParaId: String? = null
    for (idx in sLine..eLine) {
      val line = lines[idx]
      val c0 = (if (idx == sLine) selection.start.charIndex else 0).coerceIn(0, line.text.length)
      val c1 = (if (idx == eLine) selection.end.charIndex else line.text.length).coerceIn(c0, line.text.length)
      val piece = line.text.substring(c0, c1).trim()
      if (piece.isEmpty()) continue
      if (prevParaId != null) {
        sb.append(if (prevParaId == line.paragraphId) '\n' else "\n\n")
      }
      sb.append(piece)
      prevParaId = line.paragraphId
    }
    return sb.toString().trim()
  }

  /** Computes exact oriented sub-quads and teardrop handle anchors for [selection]. */
  fun computeHighlightsAndHandles(
    lines: List<SpottedTextBlock>,
    selection: LensTextSelection?,
    aspectRatio: Float = 1f,
  ): Pair<List<SelectedLineHighlight>, LensSelectionHandles?> {
    if (lines.isEmpty() || selection == null) return emptyList<SelectedLineHighlight>() to null
    val sLine = selection.start.lineIndex.coerceIn(0, lines.lastIndex)
    val eLine = selection.end.lineIndex.coerceIn(sLine, lines.lastIndex)
    val highlights = mutableListOf<SelectedLineHighlight>()

    for (idx in sLine..eLine) {
      val line = lines[idx]
      val len = line.text.length
      if (len == 0) continue
      val c0 = (if (idx == sLine) selection.start.charIndex else 0).coerceIn(0, len)
      val c1 = (if (idx == eLine) selection.end.charIndex else len).coerceIn(c0, len)
      if (c0 == c1 && sLine != eLine) continue
      val offsets = LensGeometry.computeCharUOffsets(line.text)
      val u0 = offsets[c0]
      val u1 =
        if (c1 > c0) offsets[c1]
        else (u0 + 0.03f).coerceAtMost(1f)
      val sub = line.orientedQuad().subQuad(u0, u1)
      highlights.add(SelectedLineHighlight(lineIndex = idx, quad = sub))
    }

    if (highlights.isEmpty()) return emptyList<SelectedLineHighlight>() to null
    val firstHighlight = highlights.first()
    val lastHighlight = highlights.last()
    val handles =
      LensSelectionHandles(
        startAnchorBottom = firstHighlight.quad.bl,
        startBaselineAngleDeg = firstHighlight.quad.baselineAngleDeg(aspectRatio),
        endAnchorBottom = lastHighlight.quad.br,
        endBaselineAngleDeg = lastHighlight.quad.baselineAngleDeg(aspectRatio),
      )
    return highlights to handles
  }
}

/** Pure formatting and translation prompt helpers for Offline Lens. */
object OfflineLensTextFormatter {
  private val TRANSLATION_LINE_PREFIX_REGEX = Regex("""^\[\d+]\s*""")

  /** Formats all spotted lines grouped by `paragraphId` (blank line between distinct paragraphs). */
  fun formatParagraphs(blocks: List<SpottedTextBlock>): String {
    if (blocks.isEmpty()) return ""
    val sb = StringBuilder()
    var prevParaId: String? = null
    for (block in blocks) {
      val trimmed = block.text.trim()
      if (trimmed.isEmpty()) continue
      if (prevParaId != null) {
        sb.append(if (prevParaId == block.paragraphId) '\n' else "\n\n")
      }
      sb.append(trimmed)
      prevParaId = block.paragraphId
    }
    return sb.toString().trim()
  }

  /**
   * Builds a numbered prompt per **merged paragraph** (rather than isolated broken lines) so local
   * LLMs translate multi-line sentences accurately with full surrounding context.
   */
  fun buildParagraphTranslationPrompt(
    paragraphs: List<Pair<String, List<SpottedTextBlock>>>,
    targetLanguage: Language,
  ): String {
    val targetName = targetLanguage.toEnglishName()
    return buildString {
      appendLine("Translate each numbered OCR paragraph below into natural $targetName.")
      appendLine(
        "Preserve the exact [index] prefix on every item and output one line per numbered item."
      )
      appendLine()
      paragraphs.forEachIndexed { idx, (_, lines) ->
        val joined = lines.joinToString(" ") { it.text.trim() }.replace(Regex("""\s+"""), " ").trim()
        append('[').append(idx + 1).append("] ").appendLine(joined)
      }
    }.trim()
  }

  /** Parses `[1] ...` lines back onto the matching index order safely. */
  fun parseNumberedOverlayTranslations(
    rawOutput: String,
    expectedCount: Int,
  ): Map<Int, String> {
    if (expectedCount <= 0 || rawOutput.isBlank()) return emptyMap()
    val result = mutableMapOf<Int, String>()
    val regex = Regex("""^\s*\[(\d+)]\s*(.+?)\s*$""")
    val nonIndexedLines = mutableListOf<String>()
    for (line in rawOutput.lines()) {
      val trimmed = line.trim()
      if (trimmed.isEmpty()) continue
      val match = regex.matchEntire(trimmed)
      if (match != null) {
        val index = match.groupValues[1].toIntOrNull()?.minus(1)
        val text = match.groupValues[2].trim()
        if (index != null && index in 0 until expectedCount && text.isNotEmpty()) {
          result[index] = text
        }
      } else {
        nonIndexedLines.add(TRANSLATION_LINE_PREFIX_REGEX.replaceFirst(trimmed, "").trim())
      }
    }
    if (result.isEmpty() && nonIndexedLines.isNotEmpty()) {
      nonIndexedLines.take(expectedCount).forEachIndexed { idx, value ->
        if (value.isNotEmpty()) result[idx] = value
      }
    }
    return result
  }

  /**
   * Distributes a translated paragraph string proportionally across its constituent visual line
   * widths so the rotated image overlay fills each original line quad without losing sentences.
   */
  fun distributeParagraphTranslationAcrossLines(
    translatedParagraph: String,
    linesInParagraph: List<SpottedTextBlock>,
    aspectRatio: Float = 1f,
  ): Map<String, String> {
    if (linesInParagraph.isEmpty()) return emptyMap()
    val clean = translatedParagraph.trim()
    if (linesInParagraph.size == 1 || clean.isEmpty()) {
      return mapOf(linesInParagraph.first().id to clean)
    }

    val weights =
      linesInParagraph.map { line ->
        line.orientedQuad().visualWidth(aspectRatio).coerceAtLeast(0.05f)
      }
    val totalWeight = weights.sum().coerceAtLeast(0.1f)
    val words = clean.split(Regex("""\s+""")).filter { it.isNotEmpty() }

    // For unspaced scripts (CJK), split proportionally by character count instead of words.
    if (words.size < linesInParagraph.size && clean.length >= linesInParagraph.size) {
      val out = mutableMapOf<String, String>()
      var cursor = 0
      linesInParagraph.forEachIndexed { idx, line ->
        val share =
          if (idx == linesInParagraph.lastIndex) clean.length - cursor
          else ((clean.length * (weights[idx] / totalWeight)).toInt()).coerceAtLeast(1)
        val end = (cursor + share).coerceIn(cursor, clean.length)
        out[line.id] = clean.substring(cursor, end)
        cursor = end
      }
      return out
    }

    val out = mutableMapOf<String, String>()
    var wordCursor = 0
    val totalChars = clean.length.coerceAtLeast(1)
    linesInParagraph.forEachIndexed { idx, line ->
      if (wordCursor >= words.size) {
        out[line.id] = ""
      } else if (idx == linesInParagraph.lastIndex) {
        out[line.id] = words.subList(wordCursor, words.size).joinToString(" ")
        wordCursor = words.size
      } else {
        val targetChars = (totalChars * (weights[idx] / totalWeight)).toInt().coerceAtLeast(4)
        val lineWords = mutableListOf<String>()
        var accChars = 0
        while (wordCursor < words.size) {
          val w = words[wordCursor]
          if (lineWords.isNotEmpty() && accChars + 1 + w.length > targetChars &&
            (linesInParagraph.lastIndex - idx) <= (words.size - wordCursor)
          ) {
            break
          }
          lineWords.add(w)
          accChars += (if (lineWords.size > 1) 1 else 0) + w.length
          wordCursor++
        }
        out[line.id] = lineWords.joinToString(" ")
      }
    }
    return out
  }

  /** Maps OCR blocks detected inside a normalized [region] crop back into full image `[0..1]` space. */
  fun projectRegionBlocksToFullImage(
    cropBlocks: List<SpottedTextBlock>,
    region: NormalizedRect,
    paragraphPrefix: String = "reg_",
  ): List<SpottedTextBlock> {
    val rW = region.width.coerceAtLeast(1e-4f)
    val rH = region.height.coerceAtLeast(1e-4f)
    fun mapPt(pt: NormalizedPoint) =
      NormalizedPoint(
        x = (region.left + pt.x.coerceIn(0f, 1f) * rW).coerceIn(0f, 1f),
        y = (region.top + pt.y.coerceIn(0f, 1f) * rH).coerceIn(0f, 1f),
      )
    return cropBlocks.map { blk ->
      val mappedQuad = blk.quad.map(::mapPt)
      val mappedBox =
        NormalizedRect(
          left = (region.left + blk.boundingBox.left.coerceIn(0f, 1f) * rW).coerceIn(0f, 1f),
          top = (region.top + blk.boundingBox.top.coerceIn(0f, 1f) * rH).coerceIn(0f, 1f),
          right = (region.left + blk.boundingBox.right.coerceIn(0f, 1f) * rW).coerceIn(0f, 1f),
          bottom = (region.top + blk.boundingBox.bottom.coerceIn(0f, 1f) * rH).coerceIn(0f, 1f),
        )
      blk.copy(
        id = "$paragraphPrefix${blk.id}",
        quad = mappedQuad,
        boundingBox = mappedBox,
        paragraphId = "$paragraphPrefix${blk.paragraphId}",
      )
    }
  }

  /** Builds a prompt for Ask AI combining user question and recognized OCR context. */
  fun buildAskAiPrompt(
    userQuestion: String,
    ocrContextText: String,
    hasImageAttached: Boolean,
    isRegionCrop: Boolean,
  ): String {
    val cleanQ = userQuestion.trim()
    val cleanOcr = ocrContextText.trim().take(3600)
    return buildString {
      if (hasImageAttached) {
        appendLine(
          if (isRegionCrop) {
            "Answer the user's question about the cropped region image provided."
          } else {
            "Answer the user's question about the photo provided."
          }
        )
      } else {
        appendLine("Answer the user's question accurately using the OCR text extracted from the photo.")
      }
      if (cleanOcr.isNotEmpty()) {
        appendLine()
        appendLine("Recognized OCR text:")
        appendLine(cleanOcr)
      }
      appendLine()
      append("Question: ").append(cleanQ)
    }.trim()
  }
}
