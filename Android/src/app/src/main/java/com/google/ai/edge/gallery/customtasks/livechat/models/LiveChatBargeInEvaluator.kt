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

import java.util.Locale

/** Result of evaluating a live ASR transcript emission during Live Chat. */
sealed interface LiveChatAsrEvaluation {
  /** Nothing meaningful to process (empty or only already-ignored echo text). */
  data class Ignore(val ignoredEchoPrefix: String) : LiveChatAsrEvaluation

  /**
   * Residual TTS echo leaked into ASR while the assistant was speaking (or right after). Ignored so
   * it does not interrupt the AI or become user input.
   */
  data class EchoSuppressed(val ignoredEchoPrefix: String) : LiveChatAsrEvaluation

  /** Genuine new user speech detected while the AI is speaking/thinking — interrupts the AI. */
  data class BargeIn(val userText: String) : LiveChatAsrEvaluation

  /** Normal user speech while the AI is idle/listening. */
  data class UserSpeech(val userText: String) : LiveChatAsrEvaluation
}

/**
 * Software residual-echo guard and barge-in detector working alongside hardware
 * [android.media.audiofx.AcousticEchoCanceler].
 *
 * Hardware AEC suppresses speaker playback from the mic at the PCM level. On devices without
 * hardware AEC (or under high speaker volume), residual echo words can still reach the ASR model.
 * This evaluator ensures those leaked TTS words do not falsely interrupt the assistant or pollute
 * the user's next turn, while still letting real user speech interrupt immediately.
 */
object LiveChatBargeInEvaluator {

  private const val ECHO_OVERLAP_THRESHOLD = 0.65f
  private const val CJK_BIGRAM_OVERLAP_THRESHOLD = 0.50f
  private const val MIN_FUZZY_WORD_LENGTH = 5
  private val WORD_SPLIT_REGEX = Regex("""[^\p{L}\p{N}']+""")

  private val EXPLICIT_INTERRUPT_PHRASES =
    setOf(
      "stop",
      "wait",
      "pause",
      "quiet",
      "cancel",
      "hey",
      "actually",
      "excuse",
      "hold",
      "no",
      "sorry",
    )

  /**
   * Short function/filler tokens that commonly appear as 1-word residual acoustic echo or decoder
   * noise while TTS is active and should not interrupt AI speech on their own.
   */
  private val TRANSIENT_NOISE_FILLERS =
    setOf(
      "a",
      "an",
      "the",
      "and",
      "or",
      "but",
      "so",
      "to",
      "of",
      "in",
      "on",
      "at",
      "it",
      "is",
      "am",
      "are",
      "was",
      "uh",
      "um",
      "ah",
      "er",
      "hmm",
      "oh",
    )

  /**
   * Evaluates [rawTranscript] against [ignoredEchoPrefix] and the assistant's [recentSpokenTtsText]
   * when [isTtsSpeakingOrTail] is `true`.
   */
  fun evaluateAsrEmission(
    rawTranscript: String,
    ignoredEchoPrefix: String,
    isTtsSpeakingOrTail: Boolean,
    recentSpokenTtsText: String,
  ): LiveChatAsrEvaluation {
    val trimmedRaw = rawTranscript.trim()
    if (trimmedRaw.isEmpty()) {
      return LiveChatAsrEvaluation.Ignore(ignoredEchoPrefix)
    }
    val candidate = stripIgnoredPrefix(trimmedRaw, ignoredEchoPrefix)
    if (candidate.isBlank()) {
      return LiveChatAsrEvaluation.Ignore(ignoredEchoPrefix)
    }

    val candidateWords = tokenizeWords(candidate)
    if (candidateWords.isEmpty()) {
      return LiveChatAsrEvaluation.Ignore(ignoredEchoPrefix)
    }

    if (!isTtsSpeakingOrTail) {
      return LiveChatAsrEvaluation.UserSpeech(candidate)
    }

    if (isLikelyEcho(candidateWords = candidateWords, recentSpokenTtsText = recentSpokenTtsText)) {
      return LiveChatAsrEvaluation.EchoSuppressed(ignoredEchoPrefix = trimmedRaw)
    }

    // If ASR revised punctuation or an early word so `ignoredEchoPrefix` didn't match verbatim,
    // strip only a contiguous >= 2-word phrase prefix that actually appeared consecutively in TTS.
    val ttsWords = tokenizeWords(recentSpokenTtsText)
    val cleanedBargeIn = stripLeadingContiguousTtsEcho(candidate, ttsWords)
    val effectiveBargeIn = cleanedBargeIn.ifBlank { candidate }
    val bargeInWords = tokenizeWords(effectiveBargeIn)
    if (bargeInWords.isEmpty()) {
      return LiveChatAsrEvaluation.EchoSuppressed(ignoredEchoPrefix = trimmedRaw)
    }
    if (
      bargeInWords.size == 1 &&
        bargeInWords[0] !in EXPLICIT_INTERRUPT_PHRASES &&
        (bargeInWords[0] in TRANSIENT_NOISE_FILLERS ||
          (bargeInWords[0].length <= 1 && !containsCjk(bargeInWords[0])))
    ) {
      return LiveChatAsrEvaluation.EchoSuppressed(ignoredEchoPrefix = trimmedRaw)
    }

    return LiveChatAsrEvaluation.BargeIn(userText = effectiveBargeIn)
  }

  /**
   * Removes [ignoredPrefix] from the beginning of [rawText] when [rawText] extends that prefix,
   * preserving only the newly spoken words.
   */
  internal fun stripIgnoredPrefix(rawText: String, ignoredPrefix: String): String {
    val cleanRaw = rawText.trim()
    val cleanPrefix = ignoredPrefix.trim()
    if (cleanPrefix.isEmpty()) return cleanRaw
    if (cleanRaw.equals(cleanPrefix, ignoreCase = true)) return ""
    if (cleanRaw.startsWith(cleanPrefix, ignoreCase = true)) {
      val nextChar = cleanRaw.getOrNull(cleanPrefix.length)
      if (nextChar == null || nextChar.isWhitespace() || !nextChar.isLetterOrDigit()) {
        return cleanRaw.substring(cleanPrefix.length).trimStart { it.isWhitespace() || it in ",.;:!?" }
      }
    }
    val rawWords = tokenizeWords(cleanRaw)
    val prefixWords = tokenizeWords(cleanPrefix)
    if (prefixWords.isNotEmpty() && rawWords.size >= prefixWords.size) {
      val matchesPrefixWords =
        prefixWords.indices.all { idx -> rawWords[idx] == prefixWords[idx] }
      if (matchesPrefixWords) {
        return rawWords.drop(prefixWords.size).joinToString(" ")
      }
    }
    return cleanRaw
  }

  internal fun isLikelyEcho(candidateWords: List<String>, recentSpokenTtsText: String): Boolean {
    if (candidateWords.isEmpty()) return true
    val ttsWords = tokenizeWords(recentSpokenTtsText)
    if (ttsWords.isEmpty()) return false

    val ttsWordSet = ttsWords.toHashSet()
    if (
      candidateWords.size == 1 &&
        candidateWords[0] in EXPLICIT_INTERRUPT_PHRASES &&
        candidateWords[0] !in ttsWordSet
    ) {
      return false
    }
    // Multi-word phrase starting with an interrupt command ("stop talking", "wait a second",
    // "no I want...") is genuine barge-in unless nearly the entire phrase matches contiguous TTS.
    val startsWithInterrupt = candidateWords.first() in EXPLICIT_INTERRUPT_PHRASES

    val candidateJoined = candidateWords.joinToString("")
    val ttsJoined = ttsWords.joinToString("")
    if (containsCjk(candidateJoined) && containsCjk(ttsJoined)) {
      val cjkOverlap = computeCjkOverlap(candidateJoined, ttsJoined)
      if (cjkOverlap >= CJK_BIGRAM_OVERLAP_THRESHOLD) {
        return true
      }
    }

    var matchedUnits = 0f
    var consecutiveMatches = 0
    var maxConsecutiveMatches = 0
    var idx = 0
    while (idx < candidateWords.size) {
      val word = candidateWords[idx]
      if (wordMatchesTtsWordSet(word, ttsWordSet)) {
        matchedUnits += 1f
        consecutiveMatches++
        if (consecutiveMatches > maxConsecutiveMatches) maxConsecutiveMatches = consecutiveMatches
        idx++
        continue
      }
      val nextWord = candidateWords.getOrNull(idx + 1)
      if (nextWord != null && (word + nextWord) in ttsWordSet) {
        matchedUnits += 2f
        consecutiveMatches += 2
        if (consecutiveMatches > maxConsecutiveMatches) maxConsecutiveMatches = consecutiveMatches
        idx += 2
        continue
      }
      if (word.length >= 5 && ttsJoined.contains(word)) {
        matchedUnits += 0.85f
        consecutiveMatches++
        if (consecutiveMatches > maxConsecutiveMatches) maxConsecutiveMatches = consecutiveMatches
      } else {
        consecutiveMatches = 0
      }
      idx++
    }
    val overlapRatio = matchedUnits / candidateWords.size.toFloat()
    if (startsWithInterrupt && candidateWords.size >= 2) {
      // Require strong contiguous phrase match before suppressing an explicit interrupt utterance.
      return overlapRatio >= 0.85f && hasContiguousBigramInTts(candidateWords, ttsWords)
    }
    if (candidateWords.size >= 3) {
      return overlapRatio >= ECHO_OVERLAP_THRESHOLD &&
        (hasContiguousBigramInTts(candidateWords, ttsWords) || overlapRatio >= 0.85f)
    }
    return overlapRatio >= ECHO_OVERLAP_THRESHOLD
  }

  private fun hasContiguousBigramInTts(candidateWords: List<String>, ttsWords: List<String>): Boolean {
    if (candidateWords.size < 2 || ttsWords.size < 2) return false
    val ttsBigrams = (0 until ttsWords.size - 1).map { ttsWords[it] to ttsWords[it + 1] }.toHashSet()
    for (i in 0 until candidateWords.size - 1) {
      if ((candidateWords[i] to candidateWords[i + 1]) in ttsBigrams) {
        return true
      }
    }
    return false
  }

  private fun stripLeadingContiguousTtsEcho(candidate: String, ttsWords: List<String>): String {
    if (ttsWords.size < 2) return candidate
    val words = tokenizeWords(candidate)
    if (words.size < 3) return candidate
    // Find longest prefix of `words` (length >= 2) that appears as a contiguous sub-slice of ttsWords.
    var bestMatchLen = 0
    for (start in 0 until ttsWords.size - 1) {
      var len = 0
      while (
        start + len < ttsWords.size &&
          len < words.size - 1 &&
          ttsWords[start + len] == words[len]
      ) {
        len++
      }
      if (len >= 2 && len > bestMatchLen) {
        bestMatchLen = len
      }
    }
    if (bestMatchLen >= 2 && bestMatchLen < words.size) {
      return words.drop(bestMatchLen).joinToString(" ")
    }
    return candidate
  }

  private fun wordMatchesTtsWordSet(word: String, ttsWordSet: Set<String>): Boolean {
    if (word in ttsWordSet) return true
    if (word.length < MIN_FUZZY_WORD_LENGTH) return false
    return ttsWordSet.any { ttsWord ->
      ttsWord.length >= MIN_FUZZY_WORD_LENGTH &&
        kotlin.math.abs(ttsWord.length - word.length) <= 1 &&
        isWithinEditDistanceOne(word, ttsWord)
    }
  }

  private fun isWithinEditDistanceOne(a: String, b: String): Boolean {
    if (a == b) return true
    val lenDiff = a.length - b.length
    if (kotlin.math.abs(lenDiff) > 1) return false
    var i = 0
    var j = 0
    var edits = 0
    while (i < a.length && j < b.length) {
      if (a[i] == b[j]) {
        i++
        j++
      } else {
        edits++
        if (edits > 1) return false
        when {
          a.length > b.length -> i++
          b.length > a.length -> j++
          else -> {
            i++
            j++
          }
        }
      }
    }
    if (i < a.length || j < b.length) edits++
    return edits <= 1
  }

  private fun containsCjk(text: String): Boolean =
    text.any { ch ->
      ch in '\u4E00'..'\u9FFF' ||
        ch in '\u3040'..'\u30FF' ||
        ch in '\uAC00'..'\uD7AF'
    }

  private fun computeCjkOverlap(candidate: String, ttsText: String): Float {
    val candCjk = candidate.filter { containsCjkChar(it) }
    val ttsCjk = ttsText.filter { containsCjkChar(it) }
    if (candCjk.isEmpty() || ttsCjk.isEmpty()) return 0f
    if (candCjk.length >= 2 && ttsCjk.contains(candCjk)) return 1f
    if (candCjk.length == 1) {
      return if (ttsCjk.contains(candCjk[0])) 1f else 0f
    }
    val ttsBigrams = (0 until ttsCjk.length - 1).map { ttsCjk.substring(it, it + 2) }.toHashSet()
    val candBigramCount = candCjk.length - 1
    var matchedBigrams = 0
    for (i in 0 until candBigramCount) {
      if (candCjk.substring(i, i + 2) in ttsBigrams) {
        matchedBigrams++
      }
    }
    val bigramRatio = matchedBigrams.toFloat() / candBigramCount.toFloat()
    if (bigramRatio >= CJK_BIGRAM_OVERLAP_THRESHOLD) return bigramRatio
    val ttsCharSet = ttsCjk.toHashSet()
    val charMatched = candCjk.count { it in ttsCharSet }
    return (charMatched.toFloat() / candCjk.length.toFloat()) * 0.85f
  }

  private fun containsCjkChar(ch: Char): Boolean =
    ch in '\u4E00'..'\u9FFF' || ch in '\u3040'..'\u30FF' || ch in '\uAC00'..'\uD7AF'

  internal fun tokenizeWords(text: String): List<String> =
    text
      .lowercase(Locale.ROOT)
      .split(WORD_SPLIT_REGEX)
      .map { it.trim('\'', ' ') }
      .filter { it.isNotEmpty() }
}
