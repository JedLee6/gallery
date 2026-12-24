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

package com.google.ai.edge.gallery.customtasks.texttospeech.models

import com.google.ai.edge.gallery.services.tts.PlatformWordRange
import com.google.ai.edge.gallery.services.tts.TtsWordTimestamp
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** A speakable token inside the user's input text paired with its acoustic weight. */
internal data class DisplayWordToken(
  val rawToken: String,
  val normalizedToken: String,
  val charRange: IntRange,
  val weight: Float,
)

/**
 * Aligns TTS engine word timestamps, platform `onRangeStart` character boundaries, or WAV durations
 * with displayable character spans in user input text so playback highlighting works smoothly across
 * both forward playback and arbitrary backward/forward progress-bar scrubbing.
 */
internal object TextToSpeechWordAligner {

  private const val MAJOR_PAUSE_CHARS = ".!?。！？…"
  private const val MINOR_PAUSE_CHARS = ",;:、，；："

  /**
   * Tokenizes [text] into speakable units (`charRange` inclusive bounds) matching natural word
   * boundaries and CJK single-character cadence, weighted for syllable duration and punctuation pauses.
   */
  fun tokenizeDisplayWords(text: String): List<DisplayWordToken> {
    if (text.isEmpty()) return emptyList()
    val tokens = mutableListOf<DisplayWordToken>()
    val n = text.length
    var i = 0
    while (i < n) {
      while (i < n && text[i].isWhitespace()) {
        i++
      }
      if (i >= n) break

      val ch = text[i]
      if (isCjkChar(ch)) {
        val norm = ch.toString().lowercase()
        var pauseBonus = 0f
        var peek = i + 1
        while (peek < n && isPunctuationOrSymbol(text[peek])) {
          pauseBonus += pauseBonusFor(text[peek])
          peek++
        }
        tokens.add(
          DisplayWordToken(
            rawToken = ch.toString(),
            normalizedToken = norm,
            charRange = i..i,
            weight = 1.6f + pauseBonus,
          )
        )
        i++
      } else if (ch.isLetterOrDigit()) {
        val start = i
        i++
        while (i < n) {
          val cur = text[i]
          if (cur.isLetterOrDigit() && !isCjkChar(cur)) {
            i++
          } else if (
            (cur == '\'' || cur == '’' || cur == '-') &&
              i + 1 < n &&
              text[i + 1].isLetterOrDigit() &&
              !isCjkChar(text[i + 1])
          ) {
            i++
          } else {
            break
          }
        }
        val endExclusive = i
        var pauseBonus = 0f
        var peek = endExclusive
        while (peek < n && (isPunctuationOrSymbol(text[peek]) || text[peek] == '\n')) {
          pauseBonus += pauseBonusFor(text[peek])
          if (text[peek] != '\n' && isCjkChar(text[peek])) break
          peek++
          if (peek < n && text[peek].isLetterOrDigit()) break
        }
        val raw = text.substring(start, endExclusive)
        val norm = normalizeWord(raw)
        if (norm.isNotEmpty()) {
          tokens.add(
            DisplayWordToken(
              rawToken = raw,
              normalizedToken = norm,
              charRange = start until endExclusive,
              weight = max(1f, sqrt(norm.length.toFloat()) * 1.4f) + pauseBonus,
            )
          )
        }
      } else {
        i++
      }
    }
    return tokens
  }

  /**
   * Maps frame-based [TtsWordTimestamp]s (e.g. from MediaPipe Kokoro/PocketTTS/Phonon or native
   * `computeWordTimestamps`) onto display character ranges within [text]. Falls back seamlessly to
   * [estimateWordTimingsFromDuration] when engine timestamps are empty or unalignable.
   */
  fun alignFromEngineTimestamps(
    text: String,
    wordTimestamps: List<TtsWordTimestamp>,
    sampleRateHz: Int = 24_000,
    totalDurationMs: Long,
  ): List<TimedWordSpan> {
    val safeDurationMs = totalDurationMs.coerceAtLeast(1L)
    val displayTokens = tokenizeDisplayWords(text)
    if (displayTokens.isEmpty()) return emptyList()

    val validEngineWords = wordTimestamps.filter { it.word.isNotBlank() }
    if (validEngineWords.isEmpty()) {
      return estimateWordTimingsFromDuration(text, safeDurationMs)
    }

    val safeRate = sampleRateHz.coerceAtLeast(8_000)
    fun frameToMs(frame: Long): Long =
      ((frame.coerceAtLeast(0L) * 1000L) / safeRate).coerceIn(0L, safeDurationMs)

    val matchedStartMs = LongArray(displayTokens.size) { -1L }
    val matchedEndMs = LongArray(displayTokens.size) { -1L }

    var tokenCursor = 0
    var matchedCount = 0
    for (wt in validEngineWords) {
      if (tokenCursor >= displayTokens.size) break
      val wtNorm = normalizeWord(wt.word)
      if (wtNorm.isEmpty()) continue
      val wStart = frameToMs(wt.startFrame)
      val wEnd = max(wStart + 20L, frameToMs(wt.endFrame)).coerceAtMost(safeDurationMs)

      val searchLimit = minOf(displayTokens.size - 1, tokenCursor + 6)
      var foundIdx = -1
      for (idx in tokenCursor..searchLimit) {
        val dispNorm = displayTokens[idx].normalizedToken
        if (
          dispNorm == wtNorm ||
            (wtNorm.length >= 2 && (dispNorm.startsWith(wtNorm) || wtNorm.startsWith(dispNorm)))
        ) {
          foundIdx = idx
          break
        }
      }
      if (foundIdx >= 0) {
        matchedStartMs[foundIdx] = wStart
        matchedEndMs[foundIdx] = wEnd
        tokenCursor = foundIdx + 1
        matchedCount++
      } else if (matchedCount > 0 && tokenCursor > 0) {
        // Absorbs extra spoken words (e.g., expanded numbers like "2026" -> "twenty twenty six")
        // into the preceding matched display token.
        val prevIdx = tokenCursor - 1
        if (matchedEndMs[prevIdx] in 0L until wEnd) {
          matchedEndMs[prevIdx] = wEnd
        }
      }
    }

    if (matchedCount == 0 || (displayTokens.size >= 4 && matchedCount * 4 < displayTokens.size)) {
      return estimateWordTimingsFromDuration(text, safeDurationMs)
    }

    return fillUnmatchedTokenTimings(
      displayTokens = displayTokens,
      matchedStartMs = matchedStartMs,
      matchedEndMs = matchedEndMs,
      totalDurationMs = safeDurationMs,
    )
  }

  /**
   * Converts platform Android `onRangeStart` character intervals (paired with frame offsets) into
   * millisecond spans. Falls back to [estimateWordTimingsFromDuration] when frame offsets are absent
   * or non-monotonic (as on some OEM TTS engines during `synthesizeToFile`).
   */
  fun alignFromPlatformRanges(
    text: String,
    ranges: List<PlatformWordRange>,
    sampleRateHz: Int,
    totalDurationMs: Long,
  ): List<TimedWordSpan> {
    val safeDurationMs = totalDurationMs.coerceAtLeast(1L)
    if (text.isBlank()) return emptyList()
    val valid =
      ranges
        .filter { !it.charRange.isEmpty() && it.charRange.first >= 0 && it.charRange.last < text.length }
        .sortedBy { it.charRange.first }
    val hasValidFrames = valid.size >= 2 && valid.zipWithNext().any { (a, b) -> b.frame > a.frame }
    if (valid.isEmpty() || !hasValidFrames) {
      return estimateWordTimingsFromDuration(text, safeDurationMs)
    }

    val safeRate = sampleRateHz.coerceAtLeast(8_000)
    val result = ArrayList<TimedWordSpan>(valid.size)
    for (i in valid.indices) {
      val cur = valid[i]
      val startMs = ((cur.frame.toLong().coerceAtLeast(0L) * 1000L) / safeRate).coerceIn(0L, safeDurationMs)
      val nextStartMs =
        if (i + 1 < valid.size) {
          ((valid[i + 1].frame.toLong().coerceAtLeast(0L) * 1000L) / safeRate)
            .coerceIn(startMs, safeDurationMs)
        } else {
          safeDurationMs
        }
      result.add(
        TimedWordSpan(
          charRange = cur.charRange,
          startMs = startMs,
          endMs = max(startMs + 1L, nextStartMs).coerceAtMost(safeDurationMs),
        )
      )
    }
    return result
  }

  /**
   * Produces smooth duration-weighted word timings across `[0, totalDurationMs]` for [text].
   * Used when an engine cannot supply per-word frame alignment (for example OEM `TextToSpeech`
   * voices without `onRangeStart` during `synthesizeToFile` or when MediaPipe aligner is absent).
   */
  fun estimateWordTimingsFromDuration(
    text: String,
    totalDurationMs: Long,
  ): List<TimedWordSpan> {
    val safeDurationMs = totalDurationMs.coerceAtLeast(1L)
    val tokens = tokenizeDisplayWords(text)
    if (tokens.isEmpty()) return emptyList()
    val totalWeight = tokens.sumOf { it.weight.toDouble() }.coerceAtLeast(1.0)
    val result = ArrayList<TimedWordSpan>(tokens.size)
    var accumulatedWeight = 0.0
    var prevEndMs = 0L
    for ((idx, token) in tokens.withIndex()) {
      val startMs = prevEndMs
      accumulatedWeight += token.weight.toDouble()
      val endMs =
        if (idx == tokens.lastIndex) {
          safeDurationMs
        } else {
          ((accumulatedWeight / totalWeight) * safeDurationMs)
            .roundToLong()
            .coerceIn(startMs + 1L, safeDurationMs)
        }
      result.add(
        TimedWordSpan(
          charRange = token.charRange,
          startMs = startMs,
          endMs = endMs,
        )
      )
      prevEndMs = endMs
    }
    return result
  }

  /**
   * Finds the word span active at [positionMs]. Supports bidirectional lookup when dragging the
   * progress bar forward or backward cleanly.
   */
  fun findActiveWordSpan(
    spans: List<TimedWordSpan>,
    positionMs: Long,
    durationMs: Long,
    isActiveOrScrubbing: Boolean,
  ): TimedWordSpan? {
    if (!isActiveOrScrubbing || spans.isEmpty()) return null
    val clamped = positionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
    if (clamped < spans.first().startMs) {
      return spans.first()
    }
    for (i in spans.indices.reversed()) {
      if (clamped >= spans[i].startMs) {
        return spans[i]
      }
    }
    return spans.first()
  }

  private fun fillUnmatchedTokenTimings(
    displayTokens: List<DisplayWordToken>,
    matchedStartMs: LongArray,
    matchedEndMs: LongArray,
    totalDurationMs: Long,
  ): List<TimedWordSpan> {
    val result = ArrayList<TimedWordSpan>(displayTokens.size)
    var i = 0
    while (i < displayTokens.size) {
      if (matchedStartMs[i] >= 0L) {
        val start = matchedStartMs[i].coerceIn(0L, totalDurationMs)
        val end = max(start + 1L, matchedEndMs[i]).coerceAtMost(totalDurationMs)
        result.add(TimedWordSpan(displayTokens[i].charRange, start, end))
        i++
      } else {
        val gapStart = i
        var gapEnd = i
        while (gapEnd + 1 < displayTokens.size && matchedStartMs[gapEnd + 1] < 0L) {
          gapEnd++
        }
        val windowStart =
          if (gapStart > 0 && result.isNotEmpty()) result.last().endMs else 0L
        val windowEnd =
          if (gapEnd + 1 < displayTokens.size && matchedStartMs[gapEnd + 1] >= 0L) {
            matchedStartMs[gapEnd + 1].coerceAtLeast(windowStart)
          } else {
            totalDurationMs
          }
        val gapDuration = (windowEnd - windowStart).coerceAtLeast(1L)
        val gapWeight =
          (gapStart..gapEnd).sumOf { displayTokens[it].weight.toDouble() }.coerceAtLeast(1.0)
        var acc = 0.0
        var curStart = windowStart
        for (k in gapStart..gapEnd) {
          acc += displayTokens[k].weight.toDouble()
          val curEnd =
            if (k == gapEnd) {
              max(curStart + 1L, windowEnd)
            } else {
              windowStart +
                ((acc / gapWeight) * gapDuration).roundToLong().coerceAtLeast(1L)
            }.coerceIn(curStart + 1L, totalDurationMs)
          result.add(
            TimedWordSpan(
              charRange = displayTokens[k].charRange,
              startMs = curStart,
              endMs = curEnd,
            )
          )
          curStart = curEnd
        }
        i = gapEnd + 1
      }
    }
    return result
  }

  private fun normalizeWord(raw: String): String =
    raw.lowercase().filter { it.isLetterOrDigit() }

  private fun isCjkChar(ch: Char): Boolean = ch.code in 0x3040..0x9FFF

  private fun isPunctuationOrSymbol(ch: Char): Boolean =
    !ch.isWhitespace() && !ch.isLetterOrDigit()

  private fun pauseBonusFor(ch: Char): Float =
    when {
      ch in MAJOR_PAUSE_CHARS -> 3.5f
      ch in MINOR_PAUSE_CHARS -> 1.6f
      ch == '\n' -> 2.2f
      else -> 0f
    }
}
