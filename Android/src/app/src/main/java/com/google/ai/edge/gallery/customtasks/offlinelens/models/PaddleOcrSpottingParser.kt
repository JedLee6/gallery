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

import kotlin.math.max
import kotlin.math.min

/** Normalized `(0..1)` crop region & optional clockwise rotation of a tile within the source image. */
data class LensTileRegion(
  val left: Float = 0f,
  val top: Float = 0f,
  val right: Float = 1f,
  val bottom: Float = 1f,
  val isDetailTile: Boolean = true,
  val rotationClockwiseDeg: Int = 0,
) {
  val width: Float
    get() = (right - left).coerceAtLeast(0f)

  val height: Float
    get() = (bottom - top).coerceAtLeast(0f)

  fun projectX(localX: Float): Float = (left + localX.coerceIn(0f, 1f) * width).coerceIn(0f, 1f)

  fun projectY(localY: Float): Float = (top + localY.coerceIn(0f, 1f) * height).coerceIn(0f, 1f)
}

/** Result of parsing raw PaddleOCR-VL-1.6 `Spotting:` output. */
data class ParsedSpottingOutput(
  val blocks: List<SpottedTextBlock>,
  val unlocalizedFallbackText: String,
)

/**
 * Parser for PaddleOCR-VL-1.6 `Spotting:` responses supporting both the upstream
 * `<|TEXT_START|>...<|TEXT_END|>` + `<|LOC_BEGIN|>...<|LOC_END|>` block format and inline
 * `text<|LOC_n|>` / `<LOC_n>` emissions, plus overlapping-tile deduplication.
 */
object PaddleOcrSpottingParser {
  private val ANNOT_TEXT_RE = Regex("""<\|TEXT_START\|>(.*?)<\|TEXT_END\|>""", RegexOption.DOT_MATCHES_ALL)
  private val LOC_BLOCK_RE = Regex("""<\|LOC_BEGIN\|>(.*?)<\|LOC_END\|>""", RegexOption.DOT_MATCHES_ALL)
  private val LOC_TOKEN_RE = Regex("""<\|?LOC_(\d{1,4})\|?>""")
  private val CONTROL_TOKEN_RE =
    Regex(
      """<\|(?:begin_of_sentence|end_of_sentence|IMAGE_START|IMAGE_END|IMAGE_PLACEHOLDER|image_pad|video_pad|TEXT_START|TEXT_END|LOC_BEGIN|LOC_END|LOC_SEP)\|>|</s>|<s>"""
    )

  /**
   * Parses raw `Spotting:` token text emitted for a [tileRegion], returning grounded blocks in full
   * `0f..1f` image coordinates and any clean fallback plain text when coordinates are absent.
   */
  fun parse(
    rawOutput: String,
    tileRegion: LensTileRegion = LensTileRegion(),
    idPrefix: String = "tile0",
  ): ParsedSpottingOutput {
    if (rawOutput.isBlank()) {
      return ParsedSpottingOutput(emptyList(), "")
    }
    val cleanedInput = rawOutput.replace("\r\n", "\n")
    val parsedBlocks = mutableListOf<SpottedTextBlock>()

    // 1. Official PaddleX paired block extraction: <|TEXT_START|>...<|TEXT_END|> + <|LOC_BEGIN|>...<|LOC_END|>
    val textMatches = ANNOT_TEXT_RE.findAll(cleanedInput).toList()
    val locBlocks = LOC_BLOCK_RE.findAll(cleanedInput).toList()
    if (textMatches.isNotEmpty() && locBlocks.isNotEmpty()) {
      val count = min(textMatches.size, locBlocks.size)
      for (i in 0 until count) {
        val text = cleanRecognizedText(textMatches[i].groupValues[1])
        val coords = LOC_TOKEN_RE.findAll(locBlocks[i].groupValues[1]).mapNotNull {
          it.groupValues[1].toIntOrNull()
        }.toList()
        buildSpottedBlock(
          id = "${idPrefix}_p_$i",
          text = text,
          coords = coords,
          tileRegion = tileRegion,
        )?.let { parsedBlocks.add(it) }
      }
    }

    // 2. Inline emission fallback: text precedes 8 (or 4) <LOC_n> / <|LOC_n|> tokens.
    if (parsedBlocks.isEmpty()) {
      parseInlineSpotting(cleanedInput, tileRegion, idPrefix, parsedBlocks)
    }

    val sorted = LensSpatialMerger.sortOrientedReadingOrder(parsedBlocks)
    val fallbackText =
      if (sorted.isEmpty()) {
        extractUnlocalizedFallbackText(cleanedInput)
      } else {
        ""
      }
    return ParsedSpottingOutput(blocks = sorted, unlocalizedFallbackText = fallbackText)
  }

  private fun parseInlineSpotting(
    cleanedInput: String,
    tileRegion: LensTileRegion,
    idPrefix: String,
    out: MutableList<SpottedTextBlock>,
  ) {
    val matches = LOC_TOKEN_RE.findAll(cleanedInput).toList()
    if (matches.size < 4) return

    // Group consecutive LOC tokens (separated only by whitespace / <|LOC_*|> control delimiters).
    val groups = mutableListOf<List<MatchResult>>()
    var currentGroup = mutableListOf<MatchResult>()
    for (m in matches) {
      if (currentGroup.isEmpty()) {
        currentGroup.add(m)
      } else {
        val between = cleanedInput.substring(currentGroup.last().range.last + 1, m.range.first)
        val strippedBetween = CONTROL_TOKEN_RE.replace(between, "").trim()
        if (strippedBetween.isEmpty() || strippedBetween == "," || strippedBetween == ";") {
          currentGroup.add(m)
        } else {
          groups.add(currentGroup)
          currentGroup = mutableListOf(m)
        }
      }
    }
    if (currentGroup.isNotEmpty()) {
      groups.add(currentGroup)
    }

    var lastEnd = 0
    var blockIndex = 0
    for (group in groups) {
      val groupStart = group.first().range.first
      val groupEnd = group.last().range.last + 1
      val rawText = cleanedInput.substring(lastEnd, groupStart)
      val cleanText = cleanRecognizedText(rawText)
      lastEnd = groupEnd

      // If a group somehow concatenated multiple quads back-to-back or holds 8 coords / 4 coords:
      val coords = group.mapNotNull { it.groupValues[1].toIntOrNull() }
      if (cleanText.isNotEmpty() && coords.size >= 4) {
        buildSpottedBlock(
          id = "${idPrefix}_i_${blockIndex++}",
          text = cleanText,
          coords = coords,
          tileRegion = tileRegion,
        )?.let { out.add(it) }
      }
    }
  }

  private fun buildSpottedBlock(
    id: String,
    text: String,
    coords: List<Int>,
    tileRegion: LensTileRegion,
  ): SpottedTextBlock? {
    if (text.isBlank()) return null
    val quadLocal: List<NormalizedPoint> =
      when {
        coords.size >= 8 -> {
          (0 until 8 step 2).map { j ->
            NormalizedPoint(
              x = (coords[j].coerceIn(0, 1000)) / 1000f,
              y = (coords[j + 1].coerceIn(0, 1000)) / 1000f,
            )
          }
        }
        coords.size >= 4 -> {
          val x1 = (coords[0].coerceIn(0, 1000)) / 1000f
          val y1 = (coords[1].coerceIn(0, 1000)) / 1000f
          val x2 = (coords[2].coerceIn(0, 1000)) / 1000f
          val y2 = (coords[3].coerceIn(0, 1000)) / 1000f
          val minX = min(x1, x2)
          val minY = min(y1, y2)
          val maxX = max(x1, x2)
          val maxY = max(y1, y2)
          listOf(
            NormalizedPoint(minX, minY),
            NormalizedPoint(maxX, minY),
            NormalizedPoint(maxX, maxY),
            NormalizedPoint(minX, maxY),
          )
        }
        else -> return null
      }

    val quadGlobal =
      quadLocal.map { pt ->
        val unrotated =
          if (tileRegion.rotationClockwiseDeg != 0) {
            LensGeometry.inverseRotateNormalizedPoint(pt, tileRegion.rotationClockwiseDeg)
          } else {
            pt
          }
        NormalizedPoint(x = tileRegion.projectX(unrotated.x), y = tileRegion.projectY(unrotated.y))
      }
    val left = quadGlobal.minOf { it.x }
    val top = quadGlobal.minOf { it.y }
    val right = quadGlobal.maxOf { it.x }
    val bottom = quadGlobal.maxOf { it.y }
    val rect = NormalizedRect(left = left, top = top, right = right, bottom = bottom)
    if (rect.width < 0.002f || rect.height < 0.002f) return null

    return SpottedTextBlock(
      id = id,
      text = text,
      quad = quadGlobal,
      boundingBox = rect,
      fromDetailTile = tileRegion.isDetailTile,
    )
  }

  /**
   * Deduplicates overlapping detections across tiles/angles, merges spatially adjacent words on
   * the same baseline, and groups adjacent lines into coherent paragraphs in reading order.
   */
  fun mergeTileDetections(
    detections: List<SpottedTextBlock>,
    aspectRatio: Float = 1f,
  ): List<SpottedTextBlock> {
    if (detections.isEmpty()) return emptyList()
    if (detections.size == 1) {
      return LensSpatialMerger.mergeAdjacentBlocksAndGroupParagraphs(detections, aspectRatio)
    }
    val kept = mutableListOf<SpottedTextBlock>()
    // Process detail tiles first so coarse boxes only survive for multi-tile spanning text!
    val orderedCandidates =
      detections.sortedWith(
        compareByDescending<SpottedTextBlock> { it.fromDetailTile }
          .thenByDescending { it.text.length }
          .thenBy { it.boundingBox.top }
      )
    for (candidate in orderedCandidates) {
      val duplicateIndex = kept.indexOfFirst { existing -> isDuplicateBlock(existing, candidate, aspectRatio) }
      if (duplicateIndex < 0) {
        kept.add(candidate)
      } else {
        val existing = kept[duplicateIndex]
        if (shouldReplaceExisting(existing, candidate)) {
          kept[duplicateIndex] = candidate
        }
      }
    }
    return LensSpatialMerger.mergeAdjacentBlocksAndGroupParagraphs(kept, aspectRatio)
  }

  private fun isDuplicateBlock(
    a: SpottedTextBlock,
    b: SpottedTextBlock,
    aspectRatio: Float,
  ): Boolean {
    val rectA = a.boundingBox
    val rectB = b.boundingBox
    if (!rectA.intersects(rectB)) return false

    val angleA = a.orientedQuad().baselineAngleDeg(aspectRatio)
    val angleB = b.orientedQuad().baselineAngleDeg(aspectRatio)
    val normA = normalizeForCompare(a.text)
    val normB = normalizeForCompare(b.text)
    // Preserve crossing perpendicular text labels unless their recognized text also matches.
    if (LensGeometry.angularDifferenceDeg(angleA, angleB) > 40f && normA != normB) {
      return false
    }

    val interLeft = max(rectA.left, rectB.left)
    val interTop = max(rectA.top, rectB.top)
    val interRight = min(rectA.right, rectB.right)
    val interBottom = min(rectA.bottom, rectB.bottom)
    val interArea = (interRight - interLeft).coerceAtLeast(0f) * (interBottom - interTop).coerceAtLeast(0f)
    if (interArea <= 0f) return false

    val unionArea = (rectA.area + rectB.area - interArea).coerceAtLeast(1e-6f)
    val iou = interArea / unionArea
    val minArea = min(rectA.area, rectB.area).coerceAtLeast(1e-6f)
    val containment = interArea / minArea

    if (iou >= 0.55f) return true

    if (normA.isEmpty() || normB.isEmpty()) return false
    val textMatches =
      normA == normB ||
        (min(normA.length, normB.length) >= 4 && (normA.contains(normB) || normB.contains(normA)))
    return textMatches && (iou >= 0.25f || containment >= 0.65f)
  }

  private fun shouldReplaceExisting(existing: SpottedTextBlock, candidate: SpottedTextBlock): Boolean {
    if (candidate.fromDetailTile && !existing.fromDetailTile) {
      return candidate.text.length >= existing.text.length * 0.7f
    }
    if (candidate.fromDetailTile == existing.fromDetailTile) {
      return candidate.text.length > existing.text.length
    }
    return false
  }

  private fun normalizeForCompare(text: String): String =
    text.lowercase().replace(Regex("""[\s\p{P}]+"""), "")

  private fun cleanRecognizedText(raw: String): String =
    LOC_TOKEN_RE.replace(CONTROL_TOKEN_RE.replace(raw, ""), "")
      .replace(Regex("""[ \t]+"""), " ")
      .replace(Regex(""" *\n+ *"""), "\n")
      .trim()

  fun extractUnlocalizedFallbackText(rawOutput: String): String =
    cleanRecognizedText(rawOutput)
}
