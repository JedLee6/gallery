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
 * A single spoken Live Chat TTS segment with an optional BCP-47 [languageCode] (for example,
 * `"de-DE"`, `"en-US"`). `null` indicates that the language has not been identified yet (or should
 * fall back to the user's configured default Live Chat TTS language).
 */
data class LiveChatTtsSegment(
  val text: String,
  val languageCode: String? = null,
)

/**
 * Segments streaming and queued Live Chat text into single-language candidate chunks by splitting
 * on common sentence/clause symbols, quoted/parenthetical spans, and script boundaries, and
 * normalizes ISO/BCP-47 language codes produced by on-device ML Kit Language Identification.
 */
object LiveChatLanguageFormatter {

  data class StreamingConsumeResult(
    val segments: List<LiveChatTtsSegment>,
    val consumedCharsDelta: Int,
  )

  private const val MAX_HELD_UNCLOSED_QUOTE_CHARS = 180
  private const val MIN_WORDS_BEFORE_LIGHTWEIGHT_SPLIT = 5

  // Matches quoted or parenthetical spans that commonly enclose a foreign phrase inside a sentence.
  private val DELIMITED_SPAN_REGEX =
    Regex(
      """"([^"\n]{2,180})"|\u201C([^\u201D\n]{2,180})\u201D|\u201E([^\u201C\n]{2,180})\u201C|«([^»\n]{2,180})»|「([^」\n]{2,180})」|『([^』\n]{2,180})』|\(([^()\n]{2,180})\)|（([^（）\n]{2,180})）"""
    )

  // Multilingual sentence boundary regex (ASCII + CJK/Arabic/Devanagari terminators and newlines).
  private val MULTILINGUAL_SENTENCE_BOUNDARY_REGEX =
    Regex(
      """(?i)(?:(?<!\b(?:e\.g|i\.e|dr|mr|mrs|ms|prof|vs|etc|fig|al|approx|inc|corp))\.+|[!?]+)["')\]]*(?=\s|$)|[。！？؟।॥]+["'”’」』）)]*|(?:\n+)"""
    )

  private val PROTECTED_ABBREVIATIONS =
    setOf("e.g", "i.e", "dr", "mr", "mrs", "ms", "prof", "vs", "etc", "fig", "al", "approx", "inc", "corp")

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
      "id" to "id-ID",
      "in" to "id-ID",
      "th" to "th-TH",
      "vi" to "vi-VN",
      "pl" to "pl-PL",
      "tr" to "tr-TR",
      "uk" to "uk-UA",
      "sv" to "sv-SE",
      "da" to "da-DK",
      "no" to "nb-NO",
      "nb" to "nb-NO",
      "fi" to "fi-FI",
      "cs" to "cs-CZ",
      "el" to "el-GR",
      "he" to "he-IL",
      "iw" to "he-IL",
      "ro" to "ro-RO",
      "hu" to "hu-HU",
    )

  /**
   * Normalizes an ISO/BCP-47 language code (e.g., `"de"`, `"de_DE"`, `"en-GB"`, `"in"`) to a
   * canonical BCP-47 tag suitable for TTS locale matching.
   *
   * Returns `null` for blank tags, ML Kit's `"und"` (undetermined), or romanized `*-Latn` tags
   * (such as `"hi-Latn"` or `"ja-Latn"`), which commonly misclassify short Latin-script words and
   * should fall back to the default TTS locale.
   */
  fun normalizeLanguageCode(rawCode: String?): String? {
    val clean = rawCode?.trim()?.replace('_', '-')?.takeIf { it.isNotEmpty() } ?: return null
    val lower = clean.lowercase(Locale.ROOT)
    if (lower == "und") return null

    val parts = clean.split('-').filter { it.isNotEmpty() }
    if (parts.isEmpty() || !parts[0].all { it.isLetter() } || parts[0].length !in 2..3) {
      return null
    }
    if (parts.size >= 2 && parts[1].equals("latn", ignoreCase = true)) {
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
   * Consumes speakable chunks from streaming LLM text [unconsumedRaw], emitting complete sentences
   * (or long clauses when [unconsumedRaw] exceeds [maxUnpunctuatedChars]) and splitting each
   * emitted chunk on common sentence/clause symbols so multi-language sentences can be identified
   * and routed per chunk by ML Kit Language Identification.
   */
  fun consumeStreamingSegments(
    unconsumedRaw: String,
    maxUnpunctuatedChars: Int,
    isFinal: Boolean,
  ): StreamingConsumeResult {
    if (unconsumedRaw.isEmpty()) {
      return StreamingConsumeResult(segments = emptyList(), consumedCharsDelta = 0)
    }

    if (isFinal) {
      val pieces = splitSentenceByCommonSymbols(unconsumedRaw)
      return StreamingConsumeResult(
        segments = pieces.map { LiveChatTtsSegment(text = it, languageCode = null) },
        consumedCharsDelta = unconsumedRaw.length,
      )
    }

    val boundaryMatches = MULTILINGUAL_SENTENCE_BOUNDARY_REGEX.findAll(unconsumedRaw).toList()
    if (boundaryMatches.isNotEmpty()) {
      val consumedEnd = boundaryMatches.last().range.last + 1
      val readyText = unconsumedRaw.substring(0, consumedEnd)
      val pieces = splitSentenceByCommonSymbols(readyText)
      return StreamingConsumeResult(
        segments = pieces.map { LiveChatTtsSegment(text = it, languageCode = null) },
        consumedCharsDelta = consumedEnd,
      )
    }

    if (hasUnclosedQuoteOrParen(unconsumedRaw) && unconsumedRaw.length < MAX_HELD_UNCLOSED_QUOTE_CHARS) {
      return StreamingConsumeResult(segments = emptyList(), consumedCharsDelta = 0)
    }

    val liveChunks =
      TtsTextNormalizer.segmentTextForLiveStreaming(
        text = unconsumedRaw,
        maxUnpunctuatedChars = maxUnpunctuatedChars,
      )
    if (liveChunks.isEmpty()) {
      return StreamingConsumeResult(segments = emptyList(), consumedCharsDelta = 0)
    }

    val segments = mutableListOf<LiveChatTtsSegment>()
    for (chunk in liveChunks) {
      for (piece in splitSentenceByCommonSymbols(chunk.text)) {
        segments.add(LiveChatTtsSegment(text = piece, languageCode = null))
      }
    }
    return StreamingConsumeResult(
      segments = segments,
      consumedCharsDelta = liveChunks.last().endIndex,
    )
  }

  /**
   * Splits a sentence or chunk by common sentence/clause symbols (`.`, `!`, `?`, `,`, `;`, `:`,
   * `—`, `–`, `。`, `！`, `？`, `，`, `；`, `：`, `、`, `،`, `؛`, `؟`, `।`, `॥`, newlines),
   * quoted/parenthetical spans, and script transitions so that multiple languages appearing within
   * the same sentence are separated into individual chunks for per-chunk language identification.
   */
  fun splitSentenceByCommonSymbols(text: String): List<String> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()

    val result = mutableListOf<String>()
    val delimitedMatches = DELIMITED_SPAN_REGEX.findAll(trimmed).toList()
    if (delimitedMatches.isNotEmpty()) {
      var cursor = 0
      for (match in delimitedMatches) {
        if (match.range.first > cursor) {
          appendPunctuationAndScriptChunks(result, trimmed.substring(cursor, match.range.first))
        }
        val inner = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }.orEmpty()
        appendPunctuationAndScriptChunks(result, inner)
        cursor = match.range.last + 1
      }
      if (cursor < trimmed.length) {
        appendPunctuationAndScriptChunks(result, trimmed.substring(cursor))
      }
    } else {
      appendPunctuationAndScriptChunks(result, trimmed)
    }
    return result
  }

  private fun appendPunctuationAndScriptChunks(dest: MutableList<String>, text: String) {
    val rawPieces = splitByCommonPunctuation(text)
    val localPieces = mutableListOf<String>()
    for (piece in rawPieces) {
      val scriptPieces = splitByScriptTransitions(piece)
      for (scriptPiece in scriptPieces) {
        val cleaned = scriptPiece.trim()
        if (cleaned.isNotEmpty() && TtsTextNormalizer.hasSpeakableContent(cleaned)) {
          localPieces.add(cleaned)
        }
      }
    }
    dest.addAll(mergeShortLightweightChunks(localPieces))
  }

  /**
   * Reconnects a short chunk (< [MIN_WORDS_BEFORE_LIGHTWEIGHT_SPLIT] words) with the following
   * chunk when they are separated only by a lightweight pause symbol (such as a comma) and share
   * the same script family. This gives ML Kit Language Identification enough context to avoid
   * misclassifying short English lead-ins like `"For German,"` as German, while preserving hard
   * boundaries such as `.`, `!`, `?`, `:`, `;`, dashes, quotes, and script transitions.
   */
  private fun mergeShortLightweightChunks(pieces: List<String>): List<String> {
    if (pieces.size <= 1) return pieces
    val merged = mutableListOf<String>()
    var i = 0
    while (i < pieces.size) {
      var current = pieces[i]
      while (
        i + 1 < pieces.size &&
          wordCountForLanguageId(current) < MIN_WORDS_BEFORE_LIGHTWEIGHT_SPLIT &&
          endsWithLightweightSplitSymbol(current) &&
          canMergeByScript(current, pieces[i + 1])
      ) {
        val next = pieces[i + 1]
        val lastChar = current.trimEnd().lastOrNull()
        val joiner = if (lastChar != null && isCjkLightweightSymbol(lastChar)) "" else " "
        current = "$current$joiner$next"
        i++
      }
      merged.add(current)
      i++
    }
    return merged
  }

  private fun endsWithLightweightSplitSymbol(chunk: String): Boolean {
    val last = chunk.trimEnd().lastOrNull() ?: return false
    return last == ',' || last == '，' || last == '、' || last == '،'
  }

  private fun isCjkLightweightSymbol(ch: Char): Boolean = ch == '，' || ch == '、'

  private fun wordCountForLanguageId(text: String): Int {
    var spaceWords = 0
    var inWord = false
    var cjkLetters = 0
    var i = 0
    while (i < text.length) {
      val cp = text.codePointAt(i)
      val charCount = Character.charCount(cp)
      val script = scriptFamilyOf(cp)
      if (
        script == ScriptFamily.HAN ||
          script == ScriptFamily.KANA ||
          script == ScriptFamily.THAI
      ) {
        cjkLetters++
      }
      if (Character.isLetterOrDigit(cp)) {
        if (!inWord) {
          spaceWords++
          inWord = true
        }
      } else if (cp != '\''.code && cp != '\u2019'.code && cp != '-'.code) {
        inWord = false
      }
      i += charCount
    }
    return maxOf(spaceWords, cjkLetters / 2)
  }

  private fun canMergeByScript(first: String, second: String): Boolean {
    val s1 = dominantScriptFamily(first) ?: return true
    val s2 = dominantScriptFamily(second) ?: return true
    return s1 == s2
  }

  private fun dominantScriptFamily(text: String): ScriptFamily? {
    var hasKana = false
    val counts = mutableMapOf<ScriptFamily, Int>()
    var i = 0
    while (i < text.length) {
      val cp = text.codePointAt(i)
      i += Character.charCount(cp)
      val family = scriptFamilyOf(cp) ?: continue
      if (family == ScriptFamily.KANA) hasKana = true
      counts[family] = (counts[family] ?: 0) + 1
    }
    if (counts.isEmpty()) return null
    if (hasKana && counts.containsKey(ScriptFamily.HAN)) {
      counts[ScriptFamily.KANA] = (counts[ScriptFamily.KANA] ?: 0) + (counts.remove(ScriptFamily.HAN) ?: 0)
    }
    return counts.maxByOrNull { it.value }?.key
  }

  private fun splitByCommonPunctuation(text: String): List<String> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()

    val pieces = mutableListOf<String>()
    var start = 0
    var i = 0
    val len = trimmed.length

    while (i < len) {
      val ch = trimmed[i]
      if (ch == '\n' || ch == '\r') {
        val part = trimmed.substring(start, i).trim()
        if (part.isNotEmpty()) pieces.add(part)
        while (i < len && (trimmed[i] == '\n' || trimmed[i] == '\r')) i++
        start = i
        continue
      }

      val isSplitPunct = isCommonSplitSymbolAt(trimmed, i)
      if (isSplitPunct) {
        var end = i + 1
        // Consume consecutive terminators/punctuation (e.g. "?!", "...", "!!")
        while (end < len && isRepeatablePunctuation(trimmed[end])) {
          end++
        }
        // Keep trailing closing quotes/brackets attached to the left chunk when not followed by
        // letters immediately.
        while (end < len && isClosingWrapper(trimmed[end])) {
          end++
        }
        val part = trimmed.substring(start, end).trim()
        if (part.isNotEmpty()) pieces.add(part)
        while (end < len && trimmed[end].isWhitespace()) end++
        start = end
        i = end
        continue
      }
      i++
    }

    if (start < len) {
      val tail = trimmed.substring(start).trim()
      if (tail.isNotEmpty()) pieces.add(tail)
    }
    return pieces
  }

  private fun isCommonSplitSymbolAt(text: String, index: Int): Boolean {
    val ch = text[index]
    val prev = if (index > 0) text[index - 1] else null
    val next = if (index + 1 < text.length) text[index + 1] else null

    return when (ch) {
      // Unambiguous CJK / Arabic / Devanagari sentence & clause symbols
      '。', '！', '？', '，', '；', '：', '、', '،', '؛', '؟', '।', '॥' -> true
      // Em-dash / en-dash
      '—', '–' -> true
      // Exclamation & question marks
      '!', '?' -> true
      // Semicolon
      ';' -> true
      // Colon: avoid splitting times like "10:30" or URLs like "https://..."
      ':' -> {
        val betweenDigits = prev != null && prev.isDigit() && next != null && next.isDigit()
        val isUrlScheme = next == '/' && index + 2 < text.length && text[index + 2] == '/'
        !betweenDigits && !isUrlScheme
      }
      // Comma: avoid splitting numbers like "1,000"
      ',' -> {
        val betweenDigits = prev != null && prev.isDigit() && next != null && next.isDigit()
        !betweenDigits
      }
      // Period: avoid decimals ("3.14"), domains ("example.com"), and common abbreviations ("Dr.")
      '.' -> {
        val isDecimal = prev != null && prev.isDigit() && next != null && next.isDigit()
        val isMidToken = next != null && next.isLetterOrDigit()
        val isAbbrev = isProtectedAbbreviationPeriod(text, index)
        !isDecimal && !isMidToken && !isAbbrev
      }
      else -> false
    }
  }

  private fun isProtectedAbbreviationPeriod(text: String, periodIndex: Int): Boolean {
    var start = periodIndex - 1
    while (start >= 0 && (text[start].isLetter() || text[start] == '.')) {
      start--
    }
    val token = text.substring(start + 1, periodIndex).lowercase(Locale.ROOT)
    return token in PROTECTED_ABBREVIATIONS
  }

  private fun isRepeatablePunctuation(ch: Char): Boolean =
    ch == '.' || ch == '!' || ch == '?' || ch == '。' || ch == '！' || ch == '？' || ch == '؟'

  private fun isClosingWrapper(ch: Char): Boolean =
    ch == '"' || ch == '\'' || ch == '\u201D' || ch == '\u2019' || ch == ')' || ch == ']' ||
      ch == '»' || ch == '」' || ch == '』' || ch == '）'

  private enum class ScriptFamily {
    LATIN,
    KANA,
    HAN,
    HANGUL,
    CYRILLIC,
    ARABIC,
    DEVANAGARI,
    THAI,
    OTHER,
  }

  private fun scriptFamilyOf(codePoint: Int): ScriptFamily? {
    if (!Character.isLetter(codePoint)) return null
    val block = Character.UnicodeBlock.of(codePoint) ?: return ScriptFamily.OTHER
    return when (block) {
      Character.UnicodeBlock.BASIC_LATIN,
      Character.UnicodeBlock.LATIN_1_SUPPLEMENT,
      Character.UnicodeBlock.LATIN_EXTENDED_A,
      Character.UnicodeBlock.LATIN_EXTENDED_B,
      Character.UnicodeBlock.LATIN_EXTENDED_ADDITIONAL -> ScriptFamily.LATIN
      Character.UnicodeBlock.HIRAGANA,
      Character.UnicodeBlock.KATAKANA,
      Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS -> ScriptFamily.KANA
      Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS,
      Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A,
      Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS -> ScriptFamily.HAN
      Character.UnicodeBlock.HANGUL_SYLLABLES,
      Character.UnicodeBlock.HANGUL_JAMO,
      Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO -> ScriptFamily.HANGUL
      Character.UnicodeBlock.CYRILLIC,
      Character.UnicodeBlock.CYRILLIC_SUPPLEMENTARY -> ScriptFamily.CYRILLIC
      Character.UnicodeBlock.ARABIC,
      Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A,
      Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B -> ScriptFamily.ARABIC
      Character.UnicodeBlock.DEVANAGARI -> ScriptFamily.DEVANAGARI
      Character.UnicodeBlock.THAI -> ScriptFamily.THAI
      else -> ScriptFamily.OTHER
    }
  }

  /**
   * Splits a single punctuation-free chunk when distinct scripts appear side-by-side (for example,
   * `"Hello 你好"`), while keeping Japanese Kana + Kanji together as one run.
   */
  private fun splitByScriptTransitions(text: String): List<String> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()

    val hasKana =
      trimmed.codePoints().anyMatch { cp -> scriptFamilyOf(cp) == ScriptFamily.KANA }

    val runs = mutableListOf<String>()
    val current = StringBuilder()
    var activeScript: ScriptFamily? = null

    var i = 0
    while (i < trimmed.length) {
      val cp = trimmed.codePointAt(i)
      val charCount = Character.charCount(cp)
      val rawScript = scriptFamilyOf(cp)
      // Keep Kanji merged with Kana when the chunk contains Japanese Kana.
      val effectiveScript =
        if (hasKana && rawScript == ScriptFamily.HAN) ScriptFamily.KANA else rawScript

      if (effectiveScript != null) {
        if (activeScript != null && effectiveScript != activeScript) {
          val flushed = current.toString().trim()
          if (flushed.isNotEmpty()) runs.add(flushed)
          current.clear()
        }
        activeScript = effectiveScript
      }
      current.appendCodePoint(cp)
      i += charCount
    }

    val remaining = current.toString().trim()
    if (remaining.isNotEmpty()) runs.add(remaining)
    return if (runs.isEmpty()) listOf(trimmed) else runs
  }

  private fun hasUnclosedQuoteOrParen(text: String): Boolean {
    if (text.count { it == '"' } % 2 == 1) return true
    if (text.count { it == '\u201E' } > text.count { it == '\u201C' }) return true
    if (text.count { it == '\u201C' } > text.count { it == '\u201D' } && !text.contains('\u201E')) {
      return true
    }
    if (text.count { it == '«' } > text.count { it == '»' }) return true
    if (text.count { it == '「' } > text.count { it == '」' }) return true
    if (text.count { it == '『' } > text.count { it == '』' }) return true
    if (text.count { it == '(' } > text.count { it == ')' }) return true
    if (text.count { it == '（' } > text.count { it == '）' }) return true
    return false
  }
}
