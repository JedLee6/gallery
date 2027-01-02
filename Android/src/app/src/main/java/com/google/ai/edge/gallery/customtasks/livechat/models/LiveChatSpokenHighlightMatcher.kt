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

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.google.ai.edge.gallery.services.tts.TtsWordTimestamp
import com.google.ai.edge.gallery.ui.common.tts.findRenderedWordRange

/**
 * Lookahead frames (70 ms at 24 kHz) applied once playback head starts advancing on utterances
 * with sufficient duration, matching `TtsPlaybackController` word highlight responsiveness.
 */
internal const val LIVE_WORD_HIGHLIGHT_LEAD_FRAMES = 1680L

/** Resolved character spans within a displayed assistant bubble for the currently spoken audio. */
internal data class LiveChatSpokenHighlightSpan(
  val sentenceRange: IntRange,
  val wordRange: IntRange?,
)

/** Result of formatting [displayText] with an optional resolved [activeSpan]. */
internal data class LiveChatHighlightedText(
  val annotatedText: AnnotatedString,
  val activeSpan: LiveChatSpokenHighlightSpan?,
) {
  val activeTargetRange: IntRange?
    get() = activeSpan?.let { it.wordRange ?: it.sentenceRange }
}

/**
 * Computes active spoken word indices from [TtsWordTimestamp] frames and maps spoken TTS segments
 * and word positions back onto the rendered assistant transcript in Live Chat.
 */
internal object LiveChatSpokenHighlightMatcher {

  /**
   * Computes the active word index for [elapsedSentenceFrames] within [wordTimestamps], enforcing
   * monotonic progress via [previousHighWaterIndex]. Returns `(activeWordIndex, nextHighWater)`.
   */
  fun findActiveWordIndexForFrame(
    wordTimestamps: List<TtsWordTimestamp>,
    elapsedSentenceFrames: Long,
    previousHighWaterIndex: Int = -1,
  ): Pair<Int?, Int> {
    val timestamps = wordTimestamps.toList()
    if (timestamps.isEmpty()) {
      return null to previousHighWaterIndex
    }
    val effectiveFrames =
      if (
        elapsedSentenceFrames > 0L && timestamps.last().endFrame >= LIVE_WORD_HIGHLIGHT_LEAD_FRAMES * 4
      ) {
        elapsedSentenceFrames + LIVE_WORD_HIGHLIGHT_LEAD_FRAMES
      } else {
        elapsedSentenceFrames
      }
    var activeIdx = 0
    for (i in timestamps.indices) {
      if (effectiveFrames >= timestamps[i].startFrame) {
        activeIdx = i
      } else {
        break
      }
    }
    val clampedHighWater = previousHighWaterIndex.coerceIn(0, timestamps.lastIndex)
    val nextIdx = maxOf(activeIdx, clampedHighWater)
    return nextIdx to nextIdx
  }

  /**
   * Resolves the sentence and active word character ranges within [displayText] corresponding to
   * [activeSpokenText] and either [activeWordCharRange] (DirectPlayback `onRangeStart`) or
   * [activeWordIndex] (`AudioStream` `wordTimestamps`).
   */
  fun resolveSpokenHighlightRanges(
    displayText: String,
    activeSpokenText: String,
    activeWordIndex: Int? = null,
    activeWordCharRange: IntRange? = null,
    searchStartHint: Int = 0,
  ): LiveChatSpokenHighlightSpan? {
    if (displayText.isBlank() || activeSpokenText.isBlank()) return null

    val wordRangeInSpoken = resolveWordRangeInSpokenText(activeSpokenText, activeWordIndex, activeWordCharRange)
    val displayMap = buildNormalizedMapping(displayText)
    val spokenMap = buildNormalizedMapping(activeSpokenText)

    if (displayMap.normalized.isNotEmpty() && spokenMap.normalized.isNotEmpty()) {
      val hintOrig = searchStartHint.coerceIn(0, displayText.length)
      val normHint = displayMap.origOffsetToNormIndex(hintOrig)
      var normMatchStart = displayMap.normalized.indexOf(spokenMap.normalized, startIndex = normHint)
      if (normMatchStart < 0 && normHint > 0) {
        normMatchStart = displayMap.normalized.indexOf(spokenMap.normalized, startIndex = 0)
      }
      if (normMatchStart >= 0) {
        val normMatchEndExclusive = normMatchStart + spokenMap.normalized.length
        val sentenceRange = displayMap.normSpanToOrigRange(normMatchStart, normMatchEndExclusive)
        val wordRange =
          if (wordRangeInSpoken != null) {
            val spokenNormSpan = spokenMap.origRangeToNormSpan(wordRangeInSpoken)
            if (spokenNormSpan != null) {
              displayMap.normSpanToOrigRange(
                normMatchStart + spokenNormSpan.first,
                normMatchStart + spokenNormSpan.second,
              )
            } else {
              null
            }
          } else {
            null
          }
        return LiveChatSpokenHighlightSpan(sentenceRange = sentenceRange, wordRange = wordRange)
      }
    }

    return resolveViaWordTokenFallback(
      displayText = displayText,
      activeSpokenText = activeSpokenText,
      wordRangeInSpoken = wordRangeInSpoken,
      searchStartHint = searchStartHint,
    )
  }

  /**
   * Resolves a safe line index within `[0, lineCount)` for [targetOffset] in text of length
   * [textLength], or returns `null` when text/layout has no lines.
   */
  fun resolveSafeLineIndex(
    textLength: Int,
    lineCount: Int,
    targetOffset: Int,
    lineForOffset: (Int) -> Int,
  ): Int? {
    if (textLength <= 0 || lineCount <= 0) return null
    val safeOffset = targetOffset.coerceIn(0, textLength - 1)
    return lineForOffset(safeOffset).coerceIn(0, lineCount - 1)
  }

  /**
   * Computes the vertical scroll delta (in pixels) needed to keep an active highlighted line in
   * view with room below it for subsequent text.
   *
   * Returns a positive delta (scroll down) when the highlighted line is below
   * `[viewportBottomY] - [bottomMarginPx]`, positioning its top near [targetTopFraction] of the
   * viewport height so the highlighted text and later lines have ample space; returns a negative
   * delta if scrolled above [viewportTopY]; and returns `0f` when already visible.
   */
  fun computeHighlightScrollDeltaPx(
    lineTopY: Float,
    lineBottomY: Float,
    viewportTopY: Float,
    viewportBottomY: Float,
    bottomMarginPx: Float = 0f,
    topMarginPx: Float = 0f,
    targetTopFraction: Float = 0.32f,
  ): Float {
    val viewportHeight = viewportBottomY - viewportTopY
    if (viewportHeight <= 0f) return 0f
    val clampedBottomMargin = bottomMarginPx.coerceIn(0f, viewportHeight * 0.4f)
    val clampedTopMargin = topMarginPx.coerceIn(0f, viewportHeight * 0.4f)
    val visibleBottomLimit = viewportBottomY - clampedBottomMargin
    val visibleTopLimit = viewportTopY + clampedTopMargin

    if (lineBottomY > visibleBottomLimit) {
      val desiredTopY = viewportTopY + viewportHeight * targetTopFraction.coerceIn(0f, 0.7f)
      val roomDelta = lineTopY - desiredTopY
      val minimumToReveal = lineBottomY - visibleBottomLimit
      val maxDeltaKeepingTopVisible = (lineTopY - visibleTopLimit).coerceAtLeast(0f)
      return maxOf(roomDelta, minimumToReveal).coerceAtMost(maxDeltaKeepingTopVisible)
    }
    if (lineTopY < visibleTopLimit) {
      return lineTopY - visibleTopLimit
    }
    return 0f
  }

  /**
   * Formats [displayText] as an [AnnotatedString] with the active spoken sentence and word
   * highlighted when a match is found, returning both the styled text and resolved [LiveChatSpokenHighlightSpan].
   */
  fun buildHighlightedTextWithSpan(
    displayText: String,
    activeSpokenText: String,
    activeWordIndex: Int?,
    activeWordCharRange: IntRange?,
    searchStartHint: Int,
    sentenceHighlightBg: Color,
    sentenceFallbackBg: Color,
    wordHighlightBg: Color,
    wordHighlightColor: Color,
  ): LiveChatHighlightedText {
    val span =
      resolveSpokenHighlightRanges(
        displayText = displayText,
        activeSpokenText = activeSpokenText,
        activeWordIndex = activeWordIndex,
        activeWordCharRange = activeWordCharRange,
        searchStartHint = searchStartHint,
      ) ?: return LiveChatHighlightedText(AnnotatedString(displayText), null)

    val annotated = buildAnnotatedString {
      append(displayText)
      val sentenceStart = span.sentenceRange.first.coerceIn(0, displayText.length)
      val sentenceEnd = (span.sentenceRange.last + 1).coerceIn(sentenceStart, displayText.length)
      if (sentenceEnd > sentenceStart) {
        val wordRange = span.wordRange
        if (wordRange != null && !wordRange.isEmpty()) {
          val wordStart = wordRange.first.coerceIn(0, displayText.length)
          val wordEnd = (wordRange.last + 1).coerceIn(wordStart, displayText.length)
          addStyle(SpanStyle(background = sentenceHighlightBg), sentenceStart, sentenceEnd)
          if (wordEnd > wordStart) {
            addStyle(
              SpanStyle(
                background = wordHighlightBg,
                color = wordHighlightColor,
                fontWeight = FontWeight.SemiBold,
              ),
              wordStart,
              wordEnd,
            )
          }
        } else {
          addStyle(
            SpanStyle(background = sentenceFallbackBg, fontWeight = FontWeight.Bold),
            sentenceStart,
            sentenceEnd,
          )
        }
      }
    }
    return LiveChatHighlightedText(annotatedText = annotated, activeSpan = span)
  }

  /**
   * Formats [displayText] as an [AnnotatedString] with the active spoken sentence and word
   * highlighted when a match is found.
   */
  fun buildHighlightedText(
    displayText: String,
    activeSpokenText: String,
    activeWordIndex: Int?,
    activeWordCharRange: IntRange?,
    searchStartHint: Int,
    sentenceHighlightBg: Color,
    sentenceFallbackBg: Color,
    wordHighlightBg: Color,
    wordHighlightColor: Color,
  ): AnnotatedString =
    buildHighlightedTextWithSpan(
      displayText = displayText,
      activeSpokenText = activeSpokenText,
      activeWordIndex = activeWordIndex,
      activeWordCharRange = activeWordCharRange,
      searchStartHint = searchStartHint,
      sentenceHighlightBg = sentenceHighlightBg,
      sentenceFallbackBg = sentenceFallbackBg,
      wordHighlightBg = wordHighlightBg,
      wordHighlightColor = wordHighlightColor,
    ).annotatedText

  private fun resolveWordRangeInSpokenText(
    activeSpokenText: String,
    activeWordIndex: Int?,
    activeWordCharRange: IntRange?,
  ): IntRange? {
    if (activeWordCharRange != null && !activeWordCharRange.isEmpty()) {
      var start = activeWordCharRange.first.coerceIn(0, activeSpokenText.length - 1)
      var endExclusive = (activeWordCharRange.last + 1).coerceIn(start, activeSpokenText.length)
      while (start < endExclusive && activeSpokenText[start].isWhitespace()) start++
      while (endExclusive > start && activeSpokenText[endExclusive - 1].isWhitespace()) {
        endExclusive--
      }
      if (endExclusive > start) {
        return start until endExclusive
      }
    }
    if (activeWordIndex != null && activeWordIndex >= 0) {
      return findRenderedWordRange(activeSpokenText, activeWordIndex)
    }
    return null
  }

  private class NormalizedMapping(
    val normalized: String,
    private val normToOrigStart: IntArray,
    private val normToOrigEnd: IntArray,
    private val origToNormStart: IntArray,
    private val origToNormEndExclusive: IntArray,
  ) {
    fun origOffsetToNormIndex(origOffset: Int): Int {
      if (origToNormStart.isEmpty() || normalized.isEmpty()) return 0
      val clamped = origOffset.coerceIn(0, origToNormStart.size)
      if (clamped >= origToNormStart.size) return normalized.length
      return origToNormStart[clamped].coerceIn(0, normalized.length)
    }

    fun normSpanToOrigRange(normStart: Int, normEndExclusive: Int): IntRange {
      val s = normStart.coerceIn(0, normToOrigStart.lastIndex)
      var e = (normEndExclusive - 1).coerceIn(s, normToOrigEnd.lastIndex)
      while (
        e > s &&
          normToOrigStart[e] - normToOrigEnd[e - 1] > 1 &&
          !normalized[e].isLetterOrDigit()
      ) {
        e--
      }
      return normToOrigStart[s]..normToOrigEnd[e]
    }

    fun origRangeToNormSpan(origRange: IntRange): Pair<Int, Int>? {
      if (origToNormStart.isEmpty() || origRange.isEmpty()) return null
      val origStart = origRange.first.coerceIn(0, origToNormStart.lastIndex)
      val origLast = origRange.last.coerceIn(origStart, origToNormEndExclusive.lastIndex)
      val normStart = origToNormStart[origStart]
      val normEnd = origToNormEndExclusive[origLast]
      if (normEnd <= normStart) return null
      return normStart to normEnd
    }
  }

  private fun buildNormalizedMapping(text: String): NormalizedMapping {
    val sb = StringBuilder(text.length)
    val n2oStart = ArrayList<Int>(text.length)
    val n2oEnd = ArrayList<Int>(text.length)
    val o2nStart = IntArray(text.length)
    val o2nEndExcl = IntArray(text.length)

    var lastWasSpace = true
    var i = 0
    while (i < text.length) {
      val cp = text.codePointAt(i)
      val charLen = Character.charCount(cp)
      val tokenStart = i
      val tokenLast = i + charLen - 1

      if (charLen == 1) {
        val ch = text[i]
        when {
          ch.isWhitespace() -> {
            o2nStart[i] = sb.length
            if (!lastWasSpace && sb.isNotEmpty()) {
              sb.append(' ')
              n2oStart.add(i)
              n2oEnd.add(i)
              lastWasSpace = true
            }
            o2nEndExcl[i] = sb.length
          }
          isSkippableMarkdownDelimiter(text, i) || isEmojiOrModifierCodePoint(cp) -> {
            o2nStart[i] = sb.length
            o2nEndExcl[i] = sb.length
          }
          else -> {
            o2nStart[i] = sb.length
            sb.append(normalizeSingleChar(ch))
            n2oStart.add(i)
            n2oEnd.add(i)
            o2nEndExcl[i] = sb.length
            lastWasSpace = false
          }
        }
      } else {
        if (isEmojiOrModifierCodePoint(cp)) {
          for (j in tokenStart..tokenLast) {
            o2nStart[j] = sb.length
            o2nEndExcl[j] = sb.length
          }
        } else {
          val lower = text.substring(tokenStart, tokenStart + charLen).lowercase()
          val startNorm = sb.length
          for (k in lower.indices) {
            sb.append(lower[k])
            n2oStart.add(tokenStart)
            n2oEnd.add(tokenLast)
          }
          val endNorm = sb.length
          for (j in tokenStart..tokenLast) {
            o2nStart[j] = startNorm
            o2nEndExcl[j] = endNorm
          }
          lastWasSpace = false
        }
      }
      i += charLen
    }

    while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
      sb.deleteCharAt(sb.length - 1)
      n2oStart.removeAt(n2oStart.lastIndex)
      n2oEnd.removeAt(n2oEnd.lastIndex)
    }
    for (idx in o2nEndExcl.indices) {
      o2nStart[idx] = o2nStart[idx].coerceAtMost(sb.length)
      o2nEndExcl[idx] = o2nEndExcl[idx].coerceAtMost(sb.length)
    }

    return NormalizedMapping(
      normalized = sb.toString(),
      normToOrigStart = n2oStart.toIntArray(),
      normToOrigEnd = n2oEnd.toIntArray(),
      origToNormStart = o2nStart,
      origToNormEndExclusive = o2nEndExcl,
    )
  }

  private fun normalizeSingleChar(ch: Char): Char =
    when (ch) {
      '\u2018', '\u2019' -> '\''
      '\u201C', '\u201D' -> '"'
      '\u2013', '\u2014' -> '-'
      else -> ch.lowercaseChar()
    }

  private fun isSkippableMarkdownDelimiter(text: String, index: Int): Boolean {
    val ch = text[index]
    if (ch == '*' || ch == '`' || ch == '~') return true
    if (ch == '_') {
      val prevIsWord = index > 0 && text[index - 1].isLetterOrDigit()
      val nextIsWord = index + 1 < text.length && text[index + 1].isLetterOrDigit()
      return !(prevIsWord && nextIsWord)
    }
    if (ch == '#' || ch == '>') {
      val atLineStart = index == 0 || text[index - 1] == '\n'
      if (atLineStart) return true
    }
    return false
  }

  private data class WordToken(val text: String, val range: IntRange)

  private fun resolveViaWordTokenFallback(
    displayText: String,
    activeSpokenText: String,
    wordRangeInSpoken: IntRange?,
    searchStartHint: Int,
  ): LiveChatSpokenHighlightSpan? {
    val displayTokens = extractWordTokens(displayText)
    val spokenTokens = extractWordTokens(activeSpokenText)
    if (displayTokens.isEmpty() || spokenTokens.isEmpty()) return null
    if (spokenTokens.size > displayTokens.size) return null

    val hintStartToken =
      displayTokens.indexOfFirst { it.range.first >= searchStartHint }.takeIf { it >= 0 } ?: 0
    val matchIndex =
      findTokenSublist(displayTokens, spokenTokens, hintStartToken)
        ?: findTokenSublist(displayTokens, spokenTokens, 0)
        ?: return null

    val sentenceRange =
      displayTokens[matchIndex].range.first..displayTokens[matchIndex + spokenTokens.size - 1].range.last

    val wordRange =
      if (wordRangeInSpoken != null) {
        val matchingTokenOffset =
          spokenTokens.indexOfFirst { token ->
            token.range.first <= wordRangeInSpoken.last && token.range.last >= wordRangeInSpoken.first
          }
        if (matchingTokenOffset >= 0) {
          displayTokens[matchIndex + matchingTokenOffset].range
        } else {
          null
        }
      } else {
        null
      }

    return LiveChatSpokenHighlightSpan(sentenceRange = sentenceRange, wordRange = wordRange)
  }

  private fun findTokenSublist(
    haystack: List<WordToken>,
    needle: List<WordToken>,
    startIndex: Int,
  ): Int? {
    val maxStart = haystack.size - needle.size
    for (i in startIndex..maxStart) {
      var matches = true
      for (j in needle.indices) {
        if (haystack[i + j].text != needle[j].text) {
          matches = false
          break
        }
      }
      if (matches) return i
    }
    return null
  }

  private fun extractWordTokens(text: String): List<WordToken> {
    val tokens = mutableListOf<WordToken>()
    var i = 0
    val n = text.length
    while (i < n) {
      while (i < n && !text[i].isLetterOrDigit()) i++
      if (i >= n) break
      if (isCjkChar(text[i])) {
        tokens.add(WordToken(text.substring(i, i + 1).lowercase(), i..i))
        i++
      } else {
        val start = i
        while (i < n && (text[i].isLetterOrDigit() || isWordConnector(text, i))) {
          i++
        }
        tokens.add(WordToken(text.substring(start, i).lowercase(), start until i))
      }
    }
    return tokens
  }

  private fun isWordConnector(text: String, index: Int): Boolean {
    val ch = text[index]
    if (ch != '\'' && ch != '\u2019' && ch != '-') return false
    val prevOk = index > 0 && text[index - 1].isLetterOrDigit()
    val nextOk = index + 1 < text.length && text[index + 1].isLetterOrDigit()
    return prevOk && nextOk
  }

  private fun isCjkChar(ch: Char): Boolean = ch.code in 0x3040..0x9FFF

  private fun isEmojiOrModifierCodePoint(codePoint: Int): Boolean =
    codePoint == 0x200D ||
      codePoint == 0x20E3 ||
      (codePoint in 0xFE00..0xFE0F) ||
      (codePoint in 0x1F3FB..0x1F3FF) ||
      (codePoint in 0xE0020..0xE007F) ||
      (codePoint in 0x1F600..0x1F64F) ||
      (codePoint in 0x1F300..0x1F5FF) ||
      (codePoint in 0x1F680..0x1F6FF) ||
      (codePoint in 0x1F1E6..0x1F1FF) ||
      (codePoint in 0x2600..0x26FF) ||
      (codePoint in 0x2700..0x27BF) ||
      (codePoint in 0x1F900..0x1F9FF) ||
      (codePoint in 0x1FA00..0x1FAFF) ||
      (codePoint in 0x231A..0x231B) ||
      (codePoint in 0x23E9..0x23FA) ||
      (codePoint in 0x25AA..0x25FE) ||
      (codePoint in 0x2934..0x2935) ||
      (codePoint in 0x2B05..0x2B55) ||
      codePoint == 0x3030 ||
      codePoint == 0x303D ||
      codePoint == 0x3297 ||
      codePoint == 0x3299
}
