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

package com.google.ai.edge.gallery.customtasks.livetranslate.models

/**
 * Result of stripping already-dispatched live-translated sentences from a cumulative ASR transcript.
 */
internal data class DispatchedStripResult(
  val remainingFullText: String,
  val remainingConfirmedText: String,
  val remainingInterimText: String,
)

/**
 * Splits continuous Live Translate speech into complete sentences for immediate incremental
 * translation while the user is still speaking, without cutting mid-sentence across ASR revisions.
 */
internal object LiveTranslateSentenceStreamer {

  private const val MIN_FOLLOWUP_CHARS_FOR_INTERIM_SENTENCE = 8
  private const val MIN_FOLLOWUP_WORDS_FOR_INTERIM_SENTENCE = 2
  private const val FALLBACK_UNPUNCTUATED_CLAUSE_MIN_WORDS = 18

  private val SENTENCE_TERMINATORS = setOf('.', '!', '?', '。', '！', '？', '\n')
  private val COMMON_ABBREVIATIONS =
    setOf(
      "mr.",
      "mrs.",
      "ms.",
      "dr.",
      "prof.",
      "sr.",
      "jr.",
      "st.",
      "vs.",
      "etc.",
      "e.g.",
      "i.e.",
      "u.s.",
      "u.k.",
      "z.b.",
      "u.a.",
      "bzw.",
      "ca.",
      "nr.",
    )

  /**
   * Strips the first [dispatchedWordCount] whitespace tokens from [fullText] (and proportionally
   * from [confirmedText] / [interimText]) so minor punctuation revisions by the ASR engine in
   * earlier words do not re-trigger or drop text.
   */
  fun stripDispatchedWords(
    fullText: String,
    confirmedText: String,
    interimText: String,
    dispatchedWordCount: Int,
  ): DispatchedStripResult {
    val cleanFull = fullText.trim()
    val cleanConfirmed = confirmedText.trim()
    val cleanInterim = interimText.trim()
    if (dispatchedWordCount <= 0 || cleanFull.isEmpty()) {
      return DispatchedStripResult(
        remainingFullText = cleanFull,
        remainingConfirmedText = cleanConfirmed,
        remainingInterimText = cleanInterim,
      )
    }

    val remainingFull = dropLeadingWords(cleanFull, dispatchedWordCount)
    val confirmedWords = countWords(cleanConfirmed)
    val remainingConfirmed =
      if (confirmedWords > dispatchedWordCount) {
        dropLeadingWords(cleanConfirmed, dispatchedWordCount)
      } else {
        ""
      }
    val remainingInterim =
      when {
        confirmedWords >= dispatchedWordCount -> cleanInterim
        else -> {
          val remainingWordsToDropFromInterim = dispatchedWordCount - confirmedWords
          dropLeadingWords(cleanInterim, remainingWordsToDropFromInterim)
        }
      }

    return DispatchedStripResult(
      remainingFullText = remainingFull,
      remainingConfirmedText = remainingConfirmed,
      remainingInterimText = remainingInterim,
    )
  }

  /**
   * Extracts completed sentences from the remaining (not-yet-translated) portion of an active ASR
   * stream:
   * 1. Any sentence inside [remainingConfirmedText] that ends with sentence punctuation (`.!?。！？\n`).
   * 2. Any sentence inside [remainingFullText] ending with sentence punctuation that is ALREADY
   *    followed by subsequent speech of the next sentence (>= 2 words and >= 8 non-space chars), so
   *    punctuated continuous ASR streams translate sentence N as soon as sentence N+1 begins.
   * 3. Fallback when an ASR model omits punctuation: if [remainingConfirmedText] has >= 18 words
   *    and [remainingFullText] has additional trailing words past it, commit the confirmed clause.
   */
  fun extractCompletedSentences(
    remainingConfirmedText: String,
    remainingFullText: String,
  ): List<String> {
    val cleanFull = remainingFullText.trim()
    if (cleanFull.isEmpty()) return emptyList()
    val cleanConfirmed = remainingConfirmedText.trim()

    val candidates = mutableListOf<String>()
    var cursor = 0

    // Prefer extracting any sentence inside confirmed text or already followed by subsequent words.
    val boundaryIndices = findSentenceEndOffsets(cleanFull)
    if (boundaryIndices.isNotEmpty()) {
      for (endExclusive in boundaryIndices) {
        val tailAfterBoundary = cleanFull.substring(endExclusive).trim()
        val tailWords = countWords(tailAfterBoundary)
        val tailNonSpaceChars = tailAfterBoundary.count { !it.isWhitespace() }
        val insideConfirmed =
          cleanConfirmed.isNotEmpty() && endExclusive <= cleanConfirmed.length + 1

        val ready =
          insideConfirmed ||
            (tailWords >= MIN_FOLLOWUP_WORDS_FOR_INTERIM_SENTENCE &&
              tailNonSpaceChars >= MIN_FOLLOWUP_CHARS_FOR_INTERIM_SENTENCE)
        if (!ready) break

        val sentence = cleanFull.substring(cursor, endExclusive).trim()
        if (sentence.isNotEmpty()) {
          candidates.add(sentence)
        }
        cursor = endExclusive
      }
      if (candidates.isNotEmpty()) {
        return candidates
      }
    }

    // Fallback for unpunctuated long streams once ASR has committed a long confirmed clause.
    if (cleanConfirmed.isNotEmpty()) {
      val confirmedWords = countWords(cleanConfirmed)
      val fullWords = countWords(cleanFull)
      if (
        confirmedWords >= FALLBACK_UNPUNCTUATED_CLAUSE_MIN_WORDS &&
          fullWords >= confirmedWords + MIN_FOLLOWUP_WORDS_FOR_INTERIM_SENTENCE
      ) {
        return listOf(cleanConfirmed)
      }
    }

    return emptyList()
  }

  fun countWords(text: String): Int {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return 0
    return trimmed.split(Regex("\\s+")).count { it.isNotEmpty() }
  }

  private fun dropLeadingWords(text: String, wordCount: Int): String {
    if (wordCount <= 0) return text.trim()
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return ""
    var wordsSeen = 0
    var i = 0
    val len = trimmed.length
    while (i < len && wordsSeen < wordCount) {
      while (i < len && trimmed[i].isWhitespace()) i++
      if (i >= len) break
      while (i < len && !trimmed[i].isWhitespace()) i++
      wordsSeen++
    }
    while (i < len && trimmed[i].isWhitespace()) i++
    return if (wordsSeen >= wordCount && i < len) trimmed.substring(i).trim() else ""
  }

  private fun findSentenceEndOffsets(text: String): List<Int> {
    val offsets = mutableListOf<Int>()
    val len = text.length
    var i = 0
    while (i < len) {
      val ch = text[i]
      if (ch !in SENTENCE_TERMINATORS) {
        i++
        continue
      }

      // Collapse repeated punctuation like "??" or "..." into one boundary end.
      var end = i + 1
      while (end < len && text[end] in SENTENCE_TERMINATORS && text[end] != '\n') {
        end++
      }

      val isDecimal =
        ch == '.' &&
          i > 0 &&
          text[i - 1].isDigit() &&
          end < len &&
          text[end].isDigit()

      val tokenBefore = extractTrailingToken(text, end).lowercase()
      val isAbbreviation = tokenBefore in COMMON_ABBREVIATIONS
      val isSingleInitial =
        ch == '.' &&
          tokenBefore.length == 2 &&
          tokenBefore[0].isLetter() &&
          end < len &&
          text[end].isWhitespace()

      val nextIsBoundary =
        ch == '\n' ||
          end == len ||
          text[end].isWhitespace() ||
          isCjkChar(ch)

      if (!isDecimal && !isAbbreviation && !isSingleInitial && nextIsBoundary) {
        offsets.add(end)
      }
      i = end
    }
    return offsets
  }

  private fun extractTrailingToken(text: String, endExclusive: Int): String {
    var start = endExclusive - 1
    while (start >= 0 && !text[start].isWhitespace()) {
      start--
    }
    return text.substring(start + 1, endExclusive)
  }

  private fun isCjkChar(ch: Char): Boolean {
    val block = Character.UnicodeBlock.of(ch)
    return ch == '。' ||
      ch == '！' ||
      ch == '？' ||
      block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
      block == Character.UnicodeBlock.HIRAGANA ||
      block == Character.UnicodeBlock.KATAKANA
  }
}
