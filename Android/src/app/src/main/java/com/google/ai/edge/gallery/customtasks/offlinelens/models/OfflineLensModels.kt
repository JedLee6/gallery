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

/** A single grounded text region recognized by PaddleOCR-VL-1.6 (`Spotting:`). */
data class SpottedTextBlock(
  val id: String,
  val text: String,
  val quad: List<NormalizedPoint>,
  val boundingBox: NormalizedRect,
  val translatedText: String? = null,
  val detectedLanguageCode: String? = null,
  val fromDetailTile: Boolean = false,
)

/** Controls whether Offline Lens uses adaptive overlapping tiles or a fast single 560x560 pass. */
enum class OfflineLensScanMode {
  AUTO_TILED,
  SINGLE_PASS,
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
  val spottedBlocks: List<SpottedTextBlock> = emptyList(),
  val rawFallbackText: String = "",
  val selectedBlockIds: Set<String> = emptySet(),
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
  val isResultSheetExpanded: Boolean = true,
  val scanDurationMs: Long? = null,
  val errorMessage: String? = null,
) {
  val hasBlocks: Boolean
    get() = spottedBlocks.isNotEmpty()

  val selectedBlocksInOrder: List<SpottedTextBlock>
    get() =
      if (selectedBlockIds.isEmpty()) {
        spottedBlocks
      } else {
        spottedBlocks.filter { it.id in selectedBlockIds }
      }

  val activeTextForActions: String
    get() =
      if (spottedBlocks.isNotEmpty()) {
        OfflineLensTextFormatter.joinBlocksInReadingOrder(selectedBlocksInOrder)
      } else {
        rawFallbackText.trim()
      }
}

/** Pure formatting and translation prompt helpers for Offline Lens. */
object OfflineLensTextFormatter {
  private val TRANSLATION_LINE_PREFIX_REGEX = Regex("""^\[\d+]\s*""")

  /**
   * Formats spotted blocks into natural reading text: blocks on the same horizontal row are
   * separated by spaces, while blocks on distinct vertical rows are separated by newlines.
   */
  fun joinBlocksInReadingOrder(blocks: List<SpottedTextBlock>): String {
    if (blocks.isEmpty()) return ""
    val sorted = sortBlocksInReadingOrder(blocks)
    val sb = StringBuilder()
    var prev: SpottedTextBlock? = null
    for (block in sorted) {
      val trimmed = block.text.trim()
      if (trimmed.isEmpty()) continue
      if (prev != null) {
        val avgHeight = max(0.01f, (prev.boundingBox.height + block.boundingBox.height) * 0.5f)
        val sameLine =
          kotlin.math.abs(prev.boundingBox.centerY - block.boundingBox.centerY) <= avgHeight * 0.6f &&
            block.boundingBox.left >= prev.boundingBox.left
        sb.append(if (sameLine) ' ' else '\n')
      }
      sb.append(trimmed)
      prev = block
    }
    return sb.toString().trim()
  }

  /** Sorts spotted blocks cleanly top-to-bottom in visual rows, left-to-right within each row. */
  fun sortBlocksInReadingOrder(blocks: List<SpottedTextBlock>): List<SpottedTextBlock> {
    if (blocks.size <= 1) return blocks
    val topSorted = blocks.sortedBy { it.boundingBox.top }
    val rows = mutableListOf<MutableList<SpottedTextBlock>>()
    for (block in topSorted) {
      val targetRow =
        rows.firstOrNull { row ->
          val anchor = row.first()
          val overlapTop = max(anchor.boundingBox.top, block.boundingBox.top)
          val overlapBottom = min(anchor.boundingBox.bottom, block.boundingBox.bottom)
          val overlapH = (overlapBottom - overlapTop).coerceAtLeast(0f)
          val minH = max(0.008f, min(anchor.boundingBox.height, block.boundingBox.height))
          overlapH >= minH * 0.4f
        }
      if (targetRow != null) {
        targetRow.add(block)
      } else {
        rows.add(mutableListOf(block))
      }
    }
    rows.sortBy { row -> row.minOf { it.boundingBox.top } }
    return rows.flatMap { row -> row.sortedBy { it.boundingBox.left } }
  }

  /** Builds a concise numbered batch prompt for translating spotted blocks onto the image overlay. */
  fun buildNumberedOverlayTranslationPrompt(
    blocks: List<SpottedTextBlock>,
    targetLanguage: Language,
  ): String {
    val targetName = targetLanguage.toEnglishName()
    return buildString {
      appendLine(
        "Translate each numbered OCR text line below into natural $targetName."
      )
      appendLine(
        "Preserve the exact [index] prefix on every line, output one line per item, and return only the translations."
      )
      appendLine()
      blocks.forEachIndexed { idx, block ->
        val cleanLine = block.text.replace('\n', ' ').trim()
        append('[').append(idx + 1).append("] ").appendLine(cleanLine)
      }
    }.trim()
  }

  /** Parses `[1] ...` lines back onto the matching block list order safely. */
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
}
