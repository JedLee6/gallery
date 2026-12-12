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

  private const val ECHO_OVERLAP_THRESHOLD = 0.6f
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

    return LiveChatAsrEvaluation.BargeIn(userText = candidate)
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

    val matchedCount = candidateWords.count { it in ttsWordSet }
    val overlapRatio = matchedCount.toFloat() / candidateWords.size.toFloat()
    return overlapRatio >= ECHO_OVERLAP_THRESHOLD
  }

  internal fun tokenizeWords(text: String): List<String> =
    text
      .lowercase(Locale.ROOT)
      .split(WORD_SPLIT_REGEX)
      .map { it.trim('\'', ' ') }
      .filter { it.isNotEmpty() }
}
