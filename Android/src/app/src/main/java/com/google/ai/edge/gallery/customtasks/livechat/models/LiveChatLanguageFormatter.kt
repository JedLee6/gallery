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

package com.google.ai.edge.gallery.customtasks.livechat.models

import com.google.ai.edge.gallery.services.tts.TtsTextNormalizer
import java.util.Locale

/**
 * A single spoken Live Chat TTS segment with an optional explicit BCP-47 [languageCode] override
 * (e.g., `"de-DE"`, `"fr-FR"`). `null` indicates the user's configured default Live Chat TTS
 * language.
 */
data class LiveChatTtsSegment(
  val text: String,
  val languageCode: String? = null,
)

/**
 * Parses and strips inline `<lang code="...">...</lang>` tags emitted by the Live Chat model during
 * streaming and completion so the UI shows natural text while TTS routes each segment to the
 * matching language engine/voice.
 */
object LiveChatLanguageFormatter {

  data class StreamingConsumeResult(
    val segments: List<LiveChatTtsSegment>,
    val consumedCharsDelta: Int,
    val nextActiveLangCode: String?,
  )

  private val LANG_TAG_REGEX = Regex("""(?is)<(/?)lang(?:\s+([^>]*))?>""")
  private val CODE_ATTR_REGEX = Regex("""(?i)(?:code|lang)\s*=\s*["']?([a-zA-Z0-9_-]+)["']?""")
  private val BARE_LANG_ARG_REGEX = Regex("""^\s*([a-zA-Z]{2,3}(?:[-_][a-zA-Z0-9]{2,4})?)\s*$""")
  private val TRAILING_PARTIAL_LANG_TAG_REGEX = Regex("""(?is)</?(?:l(?:a(?:n(?:g(?:\s+[^>]*)?)?)?)?)?$""")

  private val SHORT_CODE_DEFAULTS: Map<String, String> =
    mapOf(
      "en" to "en-US",
      "de" to "de-DE",
      "fr" to "fr-FR",
      "es" to "es-ES",
      "it" to "it-IT",
      "pt" to "pt-BR",
      "nl" to "nl-NL",
      "ja" to "ja-JP",
      "ko" to "ko-KR",
      "zh" to "zh-CN",
      "cmn" to "zh-CN",
      "ru" to "ru-RU",
      "hi" to "hi-IN",
      "ar" to "ar",
      "th" to "th-TH",
      "vi" to "vi-VN",
    )

  /** Normalizes a raw `<lang>` code (e.g., `"de"`, `"de_DE"`, `"en-GB"`) to a BCP-47 tag. */
  fun normalizeLanguageCode(rawCode: String?): String? {
    val clean = rawCode?.trim()?.replace('_', '-')?.takeIf { it.isNotEmpty() } ?: return null
    val lower = clean.lowercase(Locale.ROOT)
    SHORT_CODE_DEFAULTS[lower]?.let { return it }

    val parts = clean.split('-').filter { it.isNotEmpty() }
    if (parts.isEmpty() || !parts[0].all { it.isLetter() } || parts[0].length !in 2..3) {
      return null
    }
    val language =
      when (val l = parts[0].lowercase(Locale.ROOT)) {
        "cmn" -> "zh"
        "iw" -> "he"
        "in" -> "id"
        "ji" -> "yi"
        else -> l
      }
    if (parts.size == 1) {
      return SHORT_CODE_DEFAULTS[language] ?: language
    }
    return buildString {
      append(language)
      for (idx in 1 until parts.size) {
        append('-')
        val sub = parts[idx]
        append(
          when (sub.length) {
            2 -> sub.uppercase(Locale.ROOT)
            4 -> sub.replaceFirstChar { it.titlecase(Locale.ROOT) }
            else -> sub
          }
        )
      }
    }
  }

  /**
   * Returns [rawText] with `<lang ...>` / `</lang>` markup removed for UI display and history.
   * When [isComplete] is `false`, trailing incomplete tag fragments such as `<lang code="de` are also
   * suppressed so partial XML does not flicker in the transcript.
   */
  fun formatDisplayText(rawText: String, isComplete: Boolean = false): String {
    if (rawText.isEmpty()) return ""
    var result = LANG_TAG_REGEX.replace(rawText, "")
    result = result.replace(TRAILING_PARTIAL_LANG_TAG_REGEX, "")
    return if (isComplete) result.trim() else result.trimStart()
  }

  /**
   * Consumes speakable sentence/clause segments from [unconsumedRaw], splitting cleanly at
   * `<lang code="...">` / `</lang>` boundaries without emitting trailing incomplete XML fragments
   * when [isFinal] is `false`.
   */
  fun consumeStreamingSegments(
    unconsumedRaw: String,
    activeLangCode: String?,
    maxUnpunctuatedChars: Int,
    isFinal: Boolean,
  ): StreamingConsumeResult {
    if (unconsumedRaw.isEmpty()) {
      return StreamingConsumeResult(
        segments = emptyList(),
        consumedCharsDelta = 0,
        nextActiveLangCode = if (isFinal) null else activeLangCode,
      )
    }

    val processable =
      if (isFinal) {
        unconsumedRaw.replace(TRAILING_PARTIAL_LANG_TAG_REGEX, "")
      } else {
        val partialTail = TRAILING_PARTIAL_LANG_TAG_REGEX.find(unconsumedRaw)
        if (partialTail != null) {
          unconsumedRaw.substring(0, partialTail.range.first)
        } else {
          unconsumedRaw
        }
      }

    if (processable.isEmpty()) {
      return StreamingConsumeResult(
        segments = emptyList(),
        consumedCharsDelta = if (isFinal) unconsumedRaw.length else 0,
        nextActiveLangCode = if (isFinal) null else activeLangCode,
      )
    }

    val segments = mutableListOf<LiveChatTtsSegment>()
    var currentLang = activeLangCode
    var pos = 0
    var consumedUpTo = 0

    while (pos < processable.length) {
      val nextTag = LANG_TAG_REGEX.find(processable, pos)
      if (nextTag != null) {
        val beforeTag = processable.substring(pos, nextTag.range.first)
        appendChunkedSegments(segments, beforeTag, currentLang, includeIncompleteTail = true)
        pos = nextTag.range.last + 1
        consumedUpTo = pos
        val isClosingTag = nextTag.groupValues[1] == "/"
        currentLang =
          if (isClosingTag) {
            null
          } else {
            extractNormalizedLangCode(nextTag.groupValues[2])
          }
      } else {
        val tail = processable.substring(pos)
        if (isFinal) {
          appendChunkedSegments(segments, tail, currentLang, includeIncompleteTail = true)
          consumedUpTo = unconsumedRaw.length
        } else {
          val chunks =
            TtsTextNormalizer.segmentTextForLiveStreaming(
              text = tail,
              maxUnpunctuatedChars = maxUnpunctuatedChars,
            )
          if (chunks.isNotEmpty()) {
            for (chunk in chunks) {
              if (TtsTextNormalizer.hasSpeakableContent(chunk.cleanSpokenText)) {
                segments.add(LiveChatTtsSegment(text = chunk.text, languageCode = currentLang))
              }
            }
            consumedUpTo = pos + chunks.last().endIndex
          }
        }
        break
      }
    }

    if (isFinal && consumedUpTo < unconsumedRaw.length) {
      consumedUpTo = unconsumedRaw.length
    }

    return StreamingConsumeResult(
      segments = segments,
      consumedCharsDelta = consumedUpTo,
      nextActiveLangCode = if (isFinal) null else currentLang,
    )
  }

  private fun appendChunkedSegments(
    dest: MutableList<LiveChatTtsSegment>,
    text: String,
    languageCode: String?,
    includeIncompleteTail: Boolean,
  ) {
    if (text.isBlank()) return
    val chunks =
      TtsTextNormalizer.segmentTextIntoChunks(
        text = text,
        includeIncompleteTail = includeIncompleteTail,
      )
    for (chunk in chunks) {
      if (TtsTextNormalizer.hasSpeakableContent(chunk.cleanSpokenText)) {
        dest.add(LiveChatTtsSegment(text = chunk.text, languageCode = languageCode))
      }
    }
  }

  private fun extractNormalizedLangCode(attributesText: String): String? {
    val attrMatch = CODE_ATTR_REGEX.find(attributesText)
    if (attrMatch != null) {
      return normalizeLanguageCode(attrMatch.groupValues[1])
    }
    val bareMatch = BARE_LANG_ARG_REGEX.find(attributesText)
    return if (bareMatch != null) normalizeLanguageCode(bareMatch.groupValues[1]) else null
  }
}
