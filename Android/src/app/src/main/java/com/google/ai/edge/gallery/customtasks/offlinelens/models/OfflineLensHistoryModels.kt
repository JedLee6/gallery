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

import com.google.ai.edge.gallery.proto.Language
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Saved snapshot of an Offline Lens scan (image path, OCR blocks, translations, and Ask AI Q&A). */
data class OfflineLensHistoryRecord(
  val scanId: String,
  val timestampMs: Long,
  val title: String,
  val imageFilePath: String?,
  val ocrModelName: String,
  val translatorModelName: String?,
  val aiModelName: String?,
  val targetLanguage: Language,
  val blocks: List<SpottedTextBlock>,
  val translatedParagraphs: Map<String, String>,
  val translatedText: String,
  val showTranslatedOverlay: Boolean,
  val aiPrompt: String,
  val aiAnswer: String,
)

@Serializable
internal data class SerializedSpottedBlockPayload(
  val id: String,
  val text: String,
  val quadXs: List<Float>,
  val quadYs: List<Float>,
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
  val paragraphId: String,
  val translatedText: String? = null,
)

@Serializable
internal data class SerializedOfflineLensScanPayload(
  val blocks: List<SerializedSpottedBlockPayload> = emptyList(),
  val translatedParagraphs: Map<String, String> = emptyMap(),
  val translatedText: String = "",
  val aiPrompt: String = "",
  val aiAnswer: String = "",
  val translatorModelName: String? = null,
  val aiModelName: String? = null,
  val showTranslatedOverlay: Boolean = false,
  val targetLanguageName: String = Language.LANGUAGE_ENGLISH.name,
  val imageFilePath: String? = null,
)

/** Pure JSON codec and search filter helpers for Offline Lens recent scan history. */
object OfflineLensHistorySerializer {
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  fun buildScanTitle(blocks: List<SpottedTextBlock>, aiAnswer: String, fallback: String): String {
    val firstLine = blocks.firstOrNull { it.text.isNotBlank() }?.text?.trim().orEmpty()
    val candidate = firstLine.ifEmpty { aiAnswer.lineSequence().firstOrNull()?.trim().orEmpty() }
    if (candidate.isEmpty()) return fallback
    return if (candidate.length <= 54) candidate else "${candidate.take(51).trimEnd()}…"
  }

  internal fun encodePayload(
    blocks: List<SpottedTextBlock>,
    translatedParagraphs: Map<String, String>,
    translatedText: String,
    aiPrompt: String,
    aiAnswer: String,
    translatorModelName: String?,
    aiModelName: String?,
    showTranslatedOverlay: Boolean,
    targetLanguage: Language,
    imageFilePath: String?,
  ): String {
    val payload =
      SerializedOfflineLensScanPayload(
        blocks =
          blocks.map { blk ->
            SerializedSpottedBlockPayload(
              id = blk.id,
              text = blk.text,
              quadXs = blk.quad.map { it.x },
              quadYs = blk.quad.map { it.y },
              left = blk.boundingBox.left,
              top = blk.boundingBox.top,
              right = blk.boundingBox.right,
              bottom = blk.boundingBox.bottom,
              paragraphId = blk.paragraphId,
              translatedText = blk.translatedText,
            )
          },
        translatedParagraphs = translatedParagraphs,
        translatedText = translatedText,
        aiPrompt = aiPrompt,
        aiAnswer = aiAnswer,
        translatorModelName = translatorModelName,
        aiModelName = aiModelName,
        showTranslatedOverlay = showTranslatedOverlay,
        targetLanguageName = targetLanguage.name,
        imageFilePath = imageFilePath,
      )
    return json.encodeToString(payload)
  }

  internal fun decodePayload(rawJson: String): SerializedOfflineLensScanPayload? =
    runCatching { json.decodeFromString<SerializedOfflineLensScanPayload>(rawJson) }.getOrNull()

  internal fun SerializedSpottedBlockPayload.toSpottedTextBlock(): SpottedTextBlock {
    val count = minOf(quadXs.size, quadYs.size)
    val pts =
      if (count >= 4) {
        (0 until 4).map { idx -> NormalizedPoint(quadXs[idx], quadYs[idx]) }
      } else {
        listOf(
          NormalizedPoint(left, top),
          NormalizedPoint(right, top),
          NormalizedPoint(right, bottom),
          NormalizedPoint(left, bottom),
        )
      }
    return SpottedTextBlock(
      id = id,
      text = text,
      quad = pts,
      boundingBox = NormalizedRect(left, top, right, bottom),
      paragraphId = paragraphId.ifBlank { id },
      translatedText = translatedText,
    )
  }

  fun filterRecords(
    records: List<OfflineLensHistoryRecord>,
    query: String,
  ): List<OfflineLensHistoryRecord> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return records
    return records.filter { rec ->
      rec.title.lowercase().contains(q) ||
        rec.translatedText.lowercase().contains(q) ||
        rec.aiPrompt.lowercase().contains(q) ||
        rec.aiAnswer.lowercase().contains(q) ||
        rec.blocks.any { it.text.lowercase().contains(q) }
    }
  }
}
