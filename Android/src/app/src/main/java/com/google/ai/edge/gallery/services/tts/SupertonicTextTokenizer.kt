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

package com.google.ai.edge.gallery.services.tts

import com.google.gson.JsonParser
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Multilingual Unicode text normalizer, sentence chunker, and code-point indexer matching
 * `Supertone/supertonic-3` (`unicode_indexer.json` + `<lang>...</lang>` tagging across 31 languages).
 */
internal class SupertonicTextTokenizer private constructor(private val indexer: LongArray) {

  /**
   * Normalizes [text] for [languageCode] and wraps it in `<lang>...</lang>` tags matching
   * Supertonic 3's `UnicodeProcessor`. Returns empty string if no speakable content remains.
   */
  fun preprocessText(text: String, languageCode: String?): String {
    var processed = Normalizer.normalize(text, Normalizer.Form.NFKD)
    processed = removeEmojis(processed)

    for ((target, replacement) in CHAR_REPLACEMENTS) {
      processed = processed.replace(target, replacement)
    }

    processed = SPECIAL_SYMBOL_REGEX.replace(processed, "")

    for ((target, replacement) in EXPR_REPLACEMENTS) {
      processed = processed.replace(target, replacement)
    }

    processed = SPACE_BEFORE_COMMA.replace(processed, ",")
    processed = SPACE_BEFORE_DOT.replace(processed, ".")
    processed = SPACE_BEFORE_BANG.replace(processed, "!")
    processed = SPACE_BEFORE_QUESTION.replace(processed, "?")
    processed = SPACE_BEFORE_SEMI.replace(processed, ";")
    processed = SPACE_BEFORE_COLON.replace(processed, ":")
    processed = SPACE_BEFORE_APOSTROPHE.replace(processed, "'")

    while (processed.contains("\"\"")) processed = processed.replace("\"\"", "\"")
    while (processed.contains("''")) processed = processed.replace("''", "'")
    while (processed.contains("``")) processed = processed.replace("``", "`")

    processed = MULTI_SPACE_REGEX.replace(processed, " ").trim()
    if (processed.isEmpty()) return ""

    if (!TERMINAL_PUNCT_REGEX.matches(processed)) {
      processed += "."
    }

    val resolvedLang = resolveLanguageCode(languageCode)
    return "<$resolvedLang>$processed</$resolvedLang>"
  }

  /** Tokenizes [text] for [languageCode] into `text_ids` for Supertonic 3 ONNX models. */
  fun encode(text: String, languageCode: String? = DEFAULT_TTS_LANGUAGE_CODE): LongArray {
    val tagged = preprocessText(text, languageCode)
    if (tagged.isEmpty()) return LongArray(0)
    val codePoints = tagged.codePoints().toArray()
    val ids = LongArray(codePoints.size)
    var count = 0
    for (cp in codePoints) {
      if (cp in indexer.indices) {
        val mapped = indexer[cp]
        if (mapped >= 0L) {
          ids[count++] = mapped
        }
      }
    }
    return if (count == ids.size) ids else ids.copyOf(count)
  }

  companion object {
    /** Canonical 31 Supertonic 3 languages plus `"na"` fallback. */
    val AVAILABLE_LANGUAGE_CODES: Set<String> =
      setOf(
        "en",
        "ko",
        "ja",
        "ar",
        "bg",
        "cs",
        "da",
        "de",
        "el",
        "es",
        "et",
        "fi",
        "fr",
        "hi",
        "hr",
        "hu",
        "id",
        "it",
        "lt",
        "lv",
        "nl",
        "pl",
        "pt",
        "ro",
        "ru",
        "sk",
        "sl",
        "sv",
        "tr",
        "uk",
        "vi",
      )

    /** BCP-47 tags exposed to the app UI for all 31 supported languages. */
    val SUPPORTED_BCP47_LANGUAGES: List<String> =
      listOf(
        "en-US",
        "ko-KR",
        "ja-JP",
        "ar-SA",
        "bg-BG",
        "cs-CZ",
        "da-DK",
        "de-DE",
        "el-GR",
        "es-ES",
        "et-EE",
        "fi-FI",
        "fr-FR",
        "hi-IN",
        "hr-HR",
        "hu-HU",
        "id-ID",
        "it-IT",
        "lt-LT",
        "lv-LV",
        "nl-NL",
        "pl-PL",
        "pt-PT",
        "ro-RO",
        "ru-RU",
        "sk-SK",
        "sl-SI",
        "sv-SE",
        "tr-TR",
        "uk-UA",
        "vi-VN",
      )

    private const val MAX_CHUNK_LENGTH = 300
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val SPECIAL_SYMBOL_REGEX = Regex("[♥☆♡©\\\\]")
    private val SPACE_BEFORE_COMMA = Regex(" ,")
    private val SPACE_BEFORE_DOT = Regex(" \\.")
    private val SPACE_BEFORE_BANG = Regex(" !")
    private val SPACE_BEFORE_QUESTION = Regex(" \\?")
    private val SPACE_BEFORE_SEMI = Regex(" ;")
    private val SPACE_BEFORE_COLON = Regex(" :")
    private val SPACE_BEFORE_APOSTROPHE = Regex(" '")
    private val TERMINAL_PUNCT_REGEX =
      Regex(".*[.!?;:,'\"\\u201C\\u201D\\u2018\\u2019)\\]}…。」』】〉》›»]$")

    private val CHAR_REPLACEMENTS =
      listOf(
        "–" to "-",
        "‑" to "-",
        "—" to "-",
        "_" to " ",
        "\u201C" to "\"",
        "\u201D" to "\"",
        "\u2018" to "'",
        "\u2019" to "'",
        "´" to "'",
        "`" to "'",
        "[" to " ",
        "]" to " ",
        "|" to " ",
        "/" to " ",
        "#" to " ",
        "→" to " ",
        "←" to " ",
      )

    private val EXPR_REPLACEMENTS =
      listOf(
        "@" to " at ",
        "e.g.," to "for example, ",
        "i.e.," to "that is, ",
      )

    private val ABBREVIATIONS =
      listOf(
        "Dr.",
        "Mr.",
        "Mrs.",
        "Ms.",
        "Prof.",
        "Sr.",
        "Jr.",
        "St.",
        "Ave.",
        "Rd.",
        "Blvd.",
        "Dept.",
        "Inc.",
        "Ltd.",
        "Co.",
        "Corp.",
        "etc.",
        "vs.",
        "i.e.",
        "e.g.",
        "Ph.D.",
      )

    private val SENTENCE_SPLIT_REGEX =
      Regex("(?<!(?:" + ABBREVIATIONS.joinToString("|") { Regex.escape(it) } + "))(?<=[.!?])\\s+")

    /** Maps a BCP-47 tag (or 2-letter code) into Supertonic 3's supported tag or `"na"`. */
    fun resolveLanguageCode(languageCode: String?): String {
      if (languageCode.isNullOrBlank()) return "en"
      val normalized = languageCode.trim().replace('_', '-').lowercase(Locale.ROOT)
      val primary = normalized.substringBefore('-')
      // Normalize legacy JVM/Android ISO code for Indonesian.
      val canonical = if (primary == "in") "id" else primary
      return if (canonical in AVAILABLE_LANGUAGE_CODES) canonical else "na"
    }

    /** Splits [text] into synthesis chunks honoring Supertonic 3 per-language chunk limits. */
    fun chunkText(text: String, languageCode: String?): List<String> {
      val lang = resolveLanguageCode(languageCode)
      val maxLen = if (lang == "ko" || lang == "ja") 120 else MAX_CHUNK_LENGTH
      val trimmed = text.trim()
      if (trimmed.isEmpty()) return emptyList()

      val paragraphs = trimmed.split(Regex("\\n\\s*\\n"))
      val chunks = mutableListOf<String>()

      for (rawPara in paragraphs) {
        val para = rawPara.trim()
        if (para.isEmpty()) continue
        if (para.length <= maxLen) {
          chunks.add(para)
          continue
        }

        val sentences = SENTENCE_SPLIT_REGEX.split(para)
        val current = StringBuilder()

        for (rawSentence in sentences) {
          val sentence = rawSentence.trim()
          if (sentence.isEmpty()) continue

          if (sentence.length > maxLen) {
            if (current.isNotEmpty()) {
              chunks.add(current.toString().trim())
              current.setLength(0)
            }
            for (rawPart in sentence.split(',')) {
              val part = rawPart.trim()
              if (part.isEmpty()) continue
              if (part.length > maxLen) {
                val wordChunk = StringBuilder()
                for (word in part.split(MULTI_SPACE_REGEX)) {
                  if (word.isEmpty()) continue
                  val needed = if (wordChunk.isEmpty()) word.length else wordChunk.length + 1 + word.length
                  if (needed > maxLen && wordChunk.isNotEmpty()) {
                    chunks.add(wordChunk.toString().trim())
                    wordChunk.setLength(0)
                  }
                  if (wordChunk.isNotEmpty()) wordChunk.append(' ')
                  wordChunk.append(word)
                }
                if (wordChunk.isNotEmpty()) {
                  chunks.add(wordChunk.toString().trim())
                }
              } else {
                val needed = if (current.isEmpty()) part.length else current.length + 2 + part.length
                if (needed > maxLen && current.isNotEmpty()) {
                  chunks.add(current.toString().trim())
                  current.setLength(0)
                }
                if (current.isNotEmpty()) current.append(", ")
                current.append(part)
              }
            }
            continue
          }

          val needed = if (current.isEmpty()) sentence.length else current.length + 1 + sentence.length
          if (needed > maxLen && current.isNotEmpty()) {
            chunks.add(current.toString().trim())
            current.setLength(0)
          }
          if (current.isNotEmpty()) current.append(' ')
          current.append(sentence)
        }

        if (current.isNotEmpty()) {
          chunks.add(current.toString().trim())
        }
      }

      return chunks
    }

    private fun removeEmojis(text: String): String {
      val result = StringBuilder(text.length)
      var i = 0
      while (i < text.length) {
        val codePoint = text.codePointAt(i)
        val charCount = Character.charCount(codePoint)
        val isEmoji =
          codePoint in 0x1F600..0x1F64F ||
            codePoint in 0x1F300..0x1F5FF ||
            codePoint in 0x1F680..0x1F6FF ||
            codePoint in 0x1F700..0x1F77F ||
            codePoint in 0x1F780..0x1F7FF ||
            codePoint in 0x1F800..0x1F8FF ||
            codePoint in 0x1F900..0x1F9FF ||
            codePoint in 0x1FA00..0x1FA6F ||
            codePoint in 0x1FA70..0x1FAFF ||
            codePoint in 0x2600..0x26FF ||
            codePoint in 0x2700..0x27BF ||
            codePoint in 0x1F1E6..0x1F1FF
        if (!isEmoji) {
          result.appendCodePoint(codePoint)
        }
        i += charCount
      }
      return result.toString()
    }

    private fun createTestFallbackIndexer(): LongArray =
      LongArray(128) { cp ->
        if (cp in 32..126) cp.toLong() else -1L
      }

    fun fromIndexerJson(jsonText: String): SupertonicTextTokenizer {
      val arr = JsonParser.parseString(jsonText).asJsonArray
      val indexer = LongArray(arr.size()) { i -> arr[i].asLong }
      return SupertonicTextTokenizer(indexer)
    }

    fun load(indexerFile: File?): SupertonicTextTokenizer {
      if (indexerFile == null || !indexerFile.isFile) {
        return SupertonicTextTokenizer(createTestFallbackIndexer())
      }
      return fromIndexerJson(indexerFile.readText(Charsets.UTF_8))
    }
  }
}
