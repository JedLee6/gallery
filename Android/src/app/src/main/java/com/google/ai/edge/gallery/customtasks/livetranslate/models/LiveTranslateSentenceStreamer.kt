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

import java.util.Locale

/**
 * Result of stripping already-dispatched live-translated sentences/clauses from a cumulative ASR
 * transcript.
 */
internal data class DispatchedStripResult(
  val remainingFullText: String,
  val remainingConfirmedText: String,
  val remainingInterimText: String,
)

/** Trigger reason when forcing a clause commit prior to a terminal full-stop sentence mark. */
internal enum class LiveClauseCommitTrigger {
  /** Brief speaking/audio breath pause (~450 ms, or ~250 ms micro-pause on long pending clauses). */
  PAUSE,
  /** Pending clause reached the 2.0 s live-translation timeout during continuous speech. */
  TIMEOUT_2S,
}

/** Whether an extracted live clause has reached a true clause/sentence end or remains open. */
internal enum class LiveClauseBoundaryKind {
  /** Closed at terminal punctuation (`.!?。！？\n`), substantial clause punctuation (`,;:—–，、；：`), or cap. */
  CLOSED,
  /**
   * Provisional unclosed clause emitted during continuous speech (`TIMEOUT_2S`, unpunctuated
   * `PAUSE`, or soft length ceiling). Expands progressively (`A` -> `A + B` -> `A + B + C`) so
   * full grammatical context is preserved until a [CLOSED] boundary or utterance end arrives.
   */
  OPEN,
}

/** Extracted live clause with its boundary classification. */
internal data class ExtractedLiveClause(
  val text: String,
  val kind: LiveClauseBoundaryKind,
)

/** Outcome of feeding a clause into [LiveProgressiveClauseBuffer]. */
internal data class ProgressiveClauseStep(
  val clauseId: String,
  val fullSourceText: String,
  val isExpandingExisting: Boolean,
  val shouldCloseAfterCommit: Boolean,
)

/**
 * Real-time clause and sentence chunker shared by Live Translate and Audio Live Caption.
 *
 * Mirrors Audio/Video Translate & Transcribe (`SubtitleSegmentSplitter` + `AudioPauseSegmenter`) by
 * dispatching:
 * 1. Completed sentence-punctuated turns (`.!?。！？\n`),
 * 2. Natural clause punctuation boundaries (`,;:—–，、；：`) once a clause is meaningful and follow-up
 *    speech begins (or inside confirmed text),
 * 3. Soft ceiling splits on nonstop unpunctuated runs (`72` Latin chars / `28` CJK chars) at clean
 *    conjunction, confirmed, or word boundaries, and
 * 4. Pause (`~450 ms` quiet voice) or `2.0 s` clause-age forced splits during long sentences.
 *
 * Prefix tracking supports both whitespace-delimited languages (Latin/Cyrillic/Indic/Arabic) and
 * unspaced CJK scripts via normalized prefix matching + word/char fallback.
 */
internal object LiveTranslateSentenceStreamer {

  private const val MIN_FOLLOWUP_CHARS_FOR_INTERIM_SENTENCE = 5
  private const val MIN_FOLLOWUP_CJK_CHARS_FOR_INTERIM = 3
  private const val MIN_FOLLOWUP_WORDS_FOR_INTERIM_SENTENCE = 2
  private const val FALLBACK_UNPUNCTUATED_CLAUSE_MIN_WORDS = 18

  // Learned from SubtitleSegmentSplitter (Audio/Video Translate & Transcribe).
  const val MAX_LATIN_CLAUSE_CHARS = 72
  const val MAX_CJK_CLAUSE_CHARS = 28
  const val MAX_OPEN_CLAUSE_LATIN_CHARS = 180
  const val MAX_OPEN_CLAUSE_WORDS = 32
  const val MAX_OPEN_CLAUSE_CJK_CHARS = 75
  private const val MIN_LONG_STREAM_LATIN_WORDS = 10

  private const val MIN_PUNCTUATED_CLAUSE_LATIN_CHARS = 24
  private const val MIN_PUNCTUATED_CLAUSE_LATIN_WORDS = 4
  private const val MIN_PUNCTUATED_CLAUSE_CJK_CHARS = 10

  private const val MIN_PAUSE_CLAUSE_LATIN_CHARS = 18
  private const val MIN_PAUSE_CLAUSE_LATIN_WORDS = 4
  private const val MIN_PAUSE_PUNCTUATED_WORDS = 2
  private const val MIN_PAUSE_CLAUSE_CJK_CHARS = 7

  private const val MIN_TIMEOUT_CLAUSE_LATIN_CHARS = 20
  private const val MIN_TIMEOUT_CLAUSE_LATIN_WORDS = 4
  private const val MIN_TIMEOUT_CLAUSE_CJK_CHARS = 8
  private const val MIN_OPEN_CONTINUATION_WORDS = 2
  private const val MIN_OPEN_CONTINUATION_CJK_CHARS = 4

  private const val MIN_CONJUNCTION_LEFT_CHARS = 16
  private const val MIN_CONJUNCTION_LEFT_WORDS = 3
  private const val MIN_PUNCT_LEFT_LATIN_CHARS = 14
  private const val MIN_PUNCT_LEFT_CJK_CHARS = 6
  private const val MIN_WORDS_TO_HOLD_BACK_ACTIVE_TAIL = 5
  private const val MIN_CJK_CHARS_TO_HOLD_BACK_TAIL = 10

  private val SENTENCE_TERMINATORS = setOf('.', '!', '?', '。', '！', '？', '\n')
  private val CLAUSE_PUNCTUATION = setOf(',', ';', ':', '—', '–', '，', '、', '；', '：')
  private val IGNORABLE_PREFIX_PUNCT = SENTENCE_TERMINATORS + CLAUSE_PUNCTUATION + setOf('"', '\'', '“', '”', '‘', '’', '-', '(', ')', '「', '」')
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
  private val CONJUNCTION_STARTERS =
    setOf(
      "and",
      "but",
      "because",
      "so",
      "then",
      "while",
      "when",
      "which",
      "where",
      "if",
      "that",
      "although",
      "since",
      "until",
      "unless",
      "or",
      "und",
      "aber",
      "weil",
      "denn",
      "obwohl",
      "wenn",
      "dass",
      "oder",
    )

  /**
   * Strips the first [dispatchedWordCount] whitespace tokens from [fullText] (and proportionally
   * from [confirmedText] / [interimText]). Preserved for backwards compatibility and unit tests.
   */
  fun stripDispatchedWords(
    fullText: String,
    confirmedText: String,
    interimText: String,
    dispatchedWordCount: Int,
  ): DispatchedStripResult =
    stripDispatchedPrefix(
      fullText = fullText,
      confirmedText = confirmedText,
      interimText = interimText,
      dispatchedPrefixText = "",
      dispatchedWordCount = dispatchedWordCount,
    )

  /**
   * Strips already-dispatched clauses from [fullText], [confirmedText], and [interimText].
   *
   * Prefers punctuation/whitespace-insensitive alignment against [dispatchedPrefixText] so unspaced
   * CJK transcripts and minor ASR punctuation revisions strip cleanly, falling back to token counts
   * when ASR rewrote earlier words.
   */
  fun stripDispatchedPrefix(
    fullText: String,
    confirmedText: String,
    interimText: String,
    dispatchedPrefixText: String,
    dispatchedWordCount: Int,
  ): DispatchedStripResult {
    val cleanFull = fullText.trim()
    val cleanConfirmed = confirmedText.trim()
    val cleanInterim = interimText.trim()
    val cleanPrefix = dispatchedPrefixText.trim()
    if ((dispatchedWordCount <= 0 && cleanPrefix.isEmpty()) || cleanFull.isEmpty()) {
      return DispatchedStripResult(
        remainingFullText = cleanFull,
        remainingConfirmedText = cleanConfirmed,
        remainingInterimText = cleanInterim,
      )
    }

    if (cleanPrefix.isNotEmpty()) {
      val cutFull = findNormalizedPrefixCutOffset(cleanFull, cleanPrefix)
      if (cutFull >= 0) {
        val remainingFull = cleanFull.substring(cutFull).trimStart()
        val cutConfirmed =
          if (cleanConfirmed.isNotEmpty()) {
            findNormalizedPrefixCutOffset(cleanConfirmed, cleanPrefix)
          } else {
            -1
          }
        val remainingConfirmed =
          when {
            cleanConfirmed.isEmpty() -> ""
            cutConfirmed >= 0 -> cleanConfirmed.substring(cutConfirmed).trimStart()
            cleanConfirmed.length < cleanFull.length -> ""
            else -> ""
          }
        val remainingInterim =
          when {
            remainingFull.isEmpty() -> ""
            remainingConfirmed.isEmpty() && cleanInterim.isNotEmpty() -> {
              // Confirmed slice was already entirely consumed; if prefix extended into interim, strip tail.
              val confirmedNormLen = normalizeAlphaNumCount(cleanConfirmed)
              val prefixNormLen = normalizeAlphaNumCount(cleanPrefix)
              if (prefixNormLen <= confirmedNormLen) {
                cleanInterim
              } else {
                remainingFull
              }
            }
            else -> cleanInterim
          }
        return DispatchedStripResult(
          remainingFullText = remainingFull,
          remainingConfirmedText = remainingConfirmed,
          remainingInterimText = remainingInterim,
        )
      }
    }

    // Fallback: whitespace-token stripping for spaced languages (or CJK char stripping).
    if (isCjkDominant(cleanFull) && !cleanFull.contains(' ') && cleanPrefix.isNotEmpty()) {
      val dropChars = cleanPrefix.count { !it.isWhitespace() }
      val remainingFull = dropLeadingNonSpaceChars(cleanFull, dropChars)
      val confirmedChars = cleanConfirmed.count { !it.isWhitespace() }
      val remainingConfirmed =
        if (confirmedChars > dropChars) dropLeadingNonSpaceChars(cleanConfirmed, dropChars) else ""
      val remainingInterim =
        when {
          remainingFull.isEmpty() -> ""
          confirmedChars >= dropChars -> cleanInterim
          else -> remainingFull
        }
      return DispatchedStripResult(remainingFull, remainingConfirmed, remainingInterim)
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
        remainingFull.isEmpty() -> ""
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

  /** Backwards-compatible wrapper returning raw text strings for completed/soft-split clauses. */
  fun extractCompletedSentences(
    remainingConfirmedText: String,
    remainingFullText: String,
  ): List<String> =
    extractCompletedClauses(
      remainingConfirmedText = remainingConfirmedText,
      remainingFullText = remainingFullText,
    ).map { it.text }

  /**
   * Extracts completed sentences and natural long-sentence clauses immediately ready for live
   * translation while tagging whether each clause is [LiveClauseBoundaryKind.CLOSED] or still
   * [LiveClauseBoundaryKind.OPEN] for progressive context expansion.
   */
  fun extractCompletedClauses(
    remainingConfirmedText: String,
    remainingFullText: String,
    priorOpenClauseText: String = "",
  ): List<ExtractedLiveClause> {
    val cleanFull = remainingFullText.trim()
    if (cleanFull.isEmpty()) return emptyList()
    val cleanConfirmed = remainingConfirmedText.trim()

    val candidates = mutableListOf<ExtractedLiveClause>()
    var cursor = 0

    // 1. Extract completed full sentences (`.!?。！？\n`).
    val boundaryIndices = findSentenceEndOffsets(cleanFull)
    if (boundaryIndices.isNotEmpty()) {
      for (endExclusive in boundaryIndices) {
        val tailAfterBoundary = cleanFull.substring(endExclusive).trim()
        val insideConfirmed =
          cleanConfirmed.isNotEmpty() && endExclusive <= cleanConfirmed.length + 1
        val ready = insideConfirmed || hasMeaningfulFollowup(tailAfterBoundary)
        if (!ready) break

        val sentence = cleanFull.substring(cursor, endExclusive).trim()
        if (sentence.isNotEmpty()) {
          candidates.add(ExtractedLiveClause(sentence, LiveClauseBoundaryKind.CLOSED))
        }
        cursor = endExclusive
      }
      if (candidates.isNotEmpty()) {
        return candidates
      }
    }

    // 2. Extract substantial punctuated clauses (`,`, `;`, `:`, `—`, `–`, CJK commas/pauses).
    val clauseBoundaries = findClausePunctuationEndOffsets(cleanFull)
    if (clauseBoundaries.isNotEmpty()) {
      for (endExclusive in clauseBoundaries) {
        val clause = cleanFull.substring(cursor, endExclusive).trim()
        val tailAfter = cleanFull.substring(endExclusive).trim()
        val insideConfirmed =
          cleanConfirmed.isNotEmpty() && endExclusive <= cleanConfirmed.length + 1
        val enoughFollowup =
          if (insideConfirmed) tailAfter.isNotEmpty() else hasMeaningfulFollowup(tailAfter)
        val combinedForSubstantialCheck =
          if (candidates.isEmpty() && priorOpenClauseText.isNotBlank()) {
            joinClauses(listOf(priorOpenClauseText, clause))
          } else {
            clause
          }
        if (enoughFollowup && isSubstantialPunctuatedClause(combinedForSubstantialCheck)) {
          candidates.add(ExtractedLiveClause(clause, LiveClauseBoundaryKind.CLOSED))
          cursor = endExclusive
        }
      }
      if (candidates.isNotEmpty()) {
        return candidates
      }
    }

    // 3. Soft ceiling on nonstop unpunctuated speech (mirrors SubtitleSegmentSplitter 72 / 28 cap).
    val cjk = isCjkDominant(cleanFull)
    val charCap = if (cjk) MAX_CJK_CLAUSE_CHARS else MAX_LATIN_CLAUSE_CHARS
    val hitsSoftCeiling =
      if (cjk) {
        cleanFull.count { !it.isWhitespace() } >= charCap
      } else {
        cleanFull.length >= charCap && countWords(cleanFull) >= MIN_LONG_STREAM_LATIN_WORDS
      }
    if (hitsSoftCeiling) {
      val splitPos =
        findSafeClauseSplitOffset(
          text = cleanFull,
          confirmedLength = cleanConfirmed.length,
          holdBackActiveWord = true,
        )
      if (splitPos > 0 && splitPos < cleanFull.length) {
        val slice = cleanFull.substring(0, splitPos).trim()
        if (slice.isNotEmpty()) {
          val kind =
            if (endsWithClauseOrSentencePunctuation(slice)) {
              LiveClauseBoundaryKind.CLOSED
            } else {
              LiveClauseBoundaryKind.OPEN
            }
          return listOf(ExtractedLiveClause(slice, kind))
        }
      }
    }

    // 4. Fallback for unpunctuated streams once ASR has committed a long confirmed clause.
    if (cleanConfirmed.isNotEmpty()) {
      val confirmedWords = countWords(cleanConfirmed)
      val fullWords = countWords(cleanFull)
      if (
        confirmedWords >= FALLBACK_UNPUNCTUATED_CLAUSE_MIN_WORDS &&
          fullWords >= confirmedWords + MIN_FOLLOWUP_WORDS_FOR_INTERIM_SENTENCE
      ) {
        val kind =
          if (endsWithClauseOrSentencePunctuation(cleanConfirmed)) {
            LiveClauseBoundaryKind.CLOSED
          } else {
            LiveClauseBoundaryKind.OPEN
          }
        return listOf(ExtractedLiveClause(cleanConfirmed, kind))
      }
    }

    return emptyList()
  }

  /** Backwards-compatible wrapper returning raw strings for forced pause/timeout clauses. */
  fun extractForcedClause(
    remainingConfirmedText: String,
    remainingFullText: String,
    trigger: LiveClauseCommitTrigger,
  ): List<String> =
    extractForcedClauses(
      remainingConfirmedText = remainingConfirmedText,
      remainingFullText = remainingFullText,
      trigger = trigger,
    ).map { it.text }

  /**
   * Forces clause extraction during a speaking pause ([LiveClauseCommitTrigger.PAUSE]) or after
   * the 2.0-second timeout ([LiveClauseCommitTrigger.TIMEOUT_2S]), marking unpunctuated extracts
   * as [LiveClauseBoundaryKind.OPEN] so context expands seamlessly with subsequent words.
   */
  fun extractForcedClauses(
    remainingConfirmedText: String,
    remainingFullText: String,
    trigger: LiveClauseCommitTrigger,
    priorOpenClauseText: String = "",
  ): List<ExtractedLiveClause> {
    val cleanFull = remainingFullText.trim()
    if (cleanFull.isEmpty()) return emptyList()
    val cleanConfirmed = remainingConfirmedText.trim()
    val cjk = isCjkDominant(cleanFull)
    val hasPriorOpen = priorOpenClauseText.isNotBlank()

    return when (trigger) {
      LiveClauseCommitTrigger.PAUSE -> {
        val combinedCheck =
          if (hasPriorOpen) joinClauses(listOf(priorOpenClauseText, cleanFull)) else cleanFull
        if (!meetsPauseClauseMinimum(combinedCheck, cjk)) {
          return emptyList()
        }
        val cap = if (cjk) MAX_CJK_CLAUSE_CHARS else MAX_LATIN_CLAUSE_CHARS
        val lenMetric = if (cjk) cleanFull.count { !it.isWhitespace() } else cleanFull.length
        if (lenMetric > cap) {
          val splitPos =
            findSafeClauseSplitOffset(
              text = cleanFull,
              confirmedLength = cleanConfirmed.length,
              holdBackActiveWord = false,
            )
          if (splitPos > 0 && splitPos < cleanFull.length) {
            val first = cleanFull.substring(0, splitPos).trim()
            val rest = cleanFull.substring(splitPos).trim()
            return buildList {
              if (first.isNotEmpty()) {
                val kind =
                  if (endsWithClauseOrSentencePunctuation(first)) {
                    LiveClauseBoundaryKind.CLOSED
                  } else {
                    LiveClauseBoundaryKind.OPEN
                  }
                add(ExtractedLiveClause(first, kind))
              }
              if (rest.isNotEmpty() && meetsPauseClauseMinimum(rest, isCjkDominant(rest))) {
                val kind =
                  if (endsWithClauseOrSentencePunctuation(rest)) {
                    LiveClauseBoundaryKind.CLOSED
                  } else {
                    LiveClauseBoundaryKind.OPEN
                  }
                add(ExtractedLiveClause(rest, kind))
              }
            }
          }
        }
        val kind =
          if (endsWithClauseOrSentencePunctuation(cleanFull)) {
            LiveClauseBoundaryKind.CLOSED
          } else {
            LiveClauseBoundaryKind.OPEN
          }
        listOf(ExtractedLiveClause(cleanFull, kind))
      }

      LiveClauseCommitTrigger.TIMEOUT_2S -> {
        val combinedCheck =
          if (hasPriorOpen) joinClauses(listOf(priorOpenClauseText, cleanFull)) else cleanFull
        if (!meetsTimeoutClauseMinimum(combinedCheck, cjk)) {
          return emptyList()
        }
        val splitPos =
          findSafeClauseSplitOffset(
            text = cleanFull,
            confirmedLength = cleanConfirmed.length,
            holdBackActiveWord = true,
            allowShortOpenExpansion = hasPriorOpen,
          )
        if (splitPos > 0 && splitPos <= cleanFull.length) {
          val chunk = cleanFull.substring(0, splitPos).trim()
          val chunkMeetsFloor =
            if (hasPriorOpen) {
              meetsOpenContinuationFloor(chunk, isCjkDominant(chunk))
            } else {
              meetsTimeoutClauseMinimum(chunk, isCjkDominant(chunk))
            }
          if (chunk.isNotEmpty() && chunkMeetsFloor) {
            val kind =
              if (endsWithClauseOrSentencePunctuation(chunk)) {
                LiveClauseBoundaryKind.CLOSED
              } else {
                LiveClauseBoundaryKind.OPEN
              }
            return listOf(ExtractedLiveClause(chunk, kind))
          }
        }
        emptyList()
      }
    }
  }

  /**
   * Returns `true` when an expanded open clause has reached its safety cap (`180` Latin chars /
   * `32` words / `75` CJK chars) and should lock before growing too slow to re-translate cleanly.
   */
  fun shouldCloseOpenClauseAtCap(text: String): Boolean {
    val clean = text.trim()
    if (clean.isEmpty()) return false
    return if (isCjkDominant(clean)) {
      clean.count { !it.isWhitespace() } >= MAX_OPEN_CLAUSE_CJK_CHARS
    } else {
      clean.length >= MAX_OPEN_CLAUSE_LATIN_CHARS || countWords(clean) >= MAX_OPEN_CLAUSE_WORDS
    }
  }

  private fun endsWithClauseOrSentencePunctuation(text: String): Boolean {
    val clean = text.trimEnd()
    if (clean.isEmpty()) return false
    val last = clean.last()
    return last in SENTENCE_TERMINATORS || last in CLAUSE_PUNCTUATION
  }

  /** Returns `true` when [text] has grown large enough to justify micro-pause splitting cleanly. */
  fun isLongPendingClause(text: String): Boolean {
    val clean = text.trim()
    if (clean.isEmpty()) return false
    return if (isCjkDominant(clean)) {
      clean.count { !it.isWhitespace() } >= 18
    } else {
      clean.length >= 48 || countWords(clean) >= 8
    }
  }

  /** Joins sequential clause strings without introducing stray spaces inside CJK sentences. */
  fun joinClauses(parts: List<String>): String {
    val cleanParts = parts.map { it.trim() }.filter { it.isNotEmpty() }
    if (cleanParts.isEmpty()) return ""
    if (cleanParts.size == 1) return cleanParts[0]
    val sb = StringBuilder(cleanParts.sumOf { it.length } + cleanParts.size)
    for (part in cleanParts) {
      if (sb.isNotEmpty()) {
        val prevLast = sb[sb.length - 1]
        val nextFirst = part[0]
        if (!prevLast.isWhitespace() && !nextFirst.isWhitespace() && needsSpaceBetween(prevLast, nextFirst)) {
          sb.append(' ')
        }
      }
      sb.append(part)
    }
    return sb.toString()
  }

  fun countWords(text: String): Int {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return 0
    return trimmed.split(Regex("\\s+")).count { it.isNotEmpty() }
  }

  private fun hasMeaningfulFollowup(tail: String): Boolean {
    if (tail.isEmpty()) return false
    val cjkTail = isCjkDominant(tail)
    val nonSpace = tail.count { !it.isWhitespace() }
    return if (cjkTail) {
      nonSpace >= MIN_FOLLOWUP_CJK_CHARS_FOR_INTERIM
    } else {
      countWords(tail) >= MIN_FOLLOWUP_WORDS_FOR_INTERIM_SENTENCE &&
        nonSpace >= MIN_FOLLOWUP_CHARS_FOR_INTERIM_SENTENCE
    }
  }

  private fun isSubstantialPunctuatedClause(clause: String): Boolean {
    val clean = clause.trim()
    if (clean.isEmpty()) return false
    return if (isCjkDominant(clean)) {
      clean.count { !it.isWhitespace() } >= MIN_PUNCTUATED_CLAUSE_CJK_CHARS
    } else {
      clean.length >= MIN_PUNCTUATED_CLAUSE_LATIN_CHARS &&
        countWords(clean) >= MIN_PUNCTUATED_CLAUSE_LATIN_WORDS
    }
  }

  private fun meetsPauseClauseMinimum(text: String, cjk: Boolean): Boolean {
    val nonSpace = text.count { !it.isWhitespace() }
    if (nonSpace == 0) return false
    if (cjk) return nonSpace >= MIN_PAUSE_CLAUSE_CJK_CHARS
    val words = countWords(text)
    val endsWithClausePunct =
      text.last() in CLAUSE_PUNCTUATION || text.last() in SENTENCE_TERMINATORS
    return words >= MIN_PAUSE_CLAUSE_LATIN_WORDS ||
      nonSpace >= MIN_PAUSE_CLAUSE_LATIN_CHARS ||
      (endsWithClausePunct && words >= MIN_PAUSE_PUNCTUATED_WORDS)
  }

  private fun meetsTimeoutClauseMinimum(text: String, cjk: Boolean): Boolean {
    val nonSpace = text.count { !it.isWhitespace() }
    if (cjk) return nonSpace >= MIN_TIMEOUT_CLAUSE_CJK_CHARS
    return countWords(text) >= MIN_TIMEOUT_CLAUSE_LATIN_WORDS ||
      text.length >= MIN_TIMEOUT_CLAUSE_LATIN_CHARS
  }

  private fun meetsOpenContinuationFloor(text: String, cjk: Boolean): Boolean {
    val clean = text.trim()
    if (clean.isEmpty()) return false
    if (endsWithClauseOrSentencePunctuation(clean)) return true
    return if (cjk) {
      clean.count { !it.isWhitespace() } >= MIN_OPEN_CONTINUATION_CJK_CHARS
    } else {
      countWords(clean) >= MIN_OPEN_CONTINUATION_WORDS
    }
  }

  private fun findSafeClauseSplitOffset(
    text: String,
    confirmedLength: Int,
    holdBackActiveWord: Boolean,
    allowShortOpenExpansion: Boolean = false,
  ): Int {
    val cjk = isCjkDominant(text)
    val minLeft = if (cjk) MIN_PUNCT_LEFT_CJK_CHARS else MIN_PUNCT_LEFT_LATIN_CHARS
    val searchLimit =
      if (cjk) minOf(text.length, MAX_CJK_CLAUSE_CHARS + 8)
      else minOf(text.length, MAX_LATIN_CLAUSE_CHARS + 16)

    // 1. Prefer cutting right after clause punctuation within budget.
    for (idx in (searchLimit - 1) downTo minLeft) {
      if (text[idx] in CLAUSE_PUNCTUATION) {
        val candidateEnd = idx + 1
        val trailing = if (candidateEnd < text.length) text.substring(candidateEnd).trim() else ""
        if (!holdBackActiveWord || trailing.isNotEmpty() || idx == text.lastIndex) {
          return candidateEnd
        }
      }
    }

    // 2. For spaced languages, prefer splitting right BEFORE a coordinating/subordinating conjunction.
    if (!cjk) {
      var bestConjunctionEnd = -1
      var i = 0
      var wordsBefore = 0
      while (i < searchLimit) {
        while (i < searchLimit && text[i].isWhitespace()) i++
        if (i >= searchLimit) break
        val wordStart = i
        while (i < text.length && !text[i].isWhitespace()) i++
        val rawWord = text.substring(wordStart, i).trim(',', '.', ';', ':').lowercase(Locale.US)
        if (
          wordsBefore >= MIN_CONJUNCTION_LEFT_WORDS &&
            wordStart >= MIN_CONJUNCTION_LEFT_CHARS &&
            rawWord in CONJUNCTION_STARTERS &&
            (!holdBackActiveWord || i < text.length)
        ) {
          bestConjunctionEnd = wordStart
        }
        wordsBefore++
      }
      if (bestConjunctionEnd > 0) {
        return bestConjunctionEnd
      }
    }

    // 3. Respect confirmed boundary when ASR already committed a meaningful prefix before interim text.
    if (confirmedLength in 1 until text.length) {
      val confirmedSlice = text.substring(0, confirmedLength).trim()
      val cjkConf = isCjkDominant(confirmedSlice)
      val ok =
        if (allowShortOpenExpansion) meetsOpenContinuationFloor(confirmedSlice, cjkConf)
        else meetsTimeoutClauseMinimum(confirmedSlice, cjkConf)
      if (ok) {
        return confirmedLength
      }
    }

    // 4. Cut cleanly at last word / CJK boundary, optionally holding back the actively spoken final word.
    val minWordsForHoldBack =
      if (allowShortOpenExpansion) MIN_OPEN_CONTINUATION_WORDS + 1
      else MIN_WORDS_TO_HOLD_BACK_ACTIVE_TAIL
    if (!cjk) {
      val wordSpans = findWordSpans(text)
      if (wordSpans.size >= minWordsForHoldBack) {
        val targetWordIdx =
          if (holdBackActiveWord) wordSpans.lastIndex - 1 else wordSpans.lastIndex
        val boundedIdx =
          wordSpans.indexOfLast { it.second <= searchLimit }.let { idx ->
            when {
              idx >= minWordsForHoldBack - 2 ->
                minOf(idx, targetWordIdx)
              else -> targetWordIdx
            }
          }
        if (boundedIdx >= 0) {
          return wordSpans[boundedIdx].second
        }
      }
      return if (holdBackActiveWord) -1 else text.length
    } else {
      val maxEnd = minOf(text.length, MAX_CJK_CLAUSE_CHARS)
      val minCjkLen =
        if (allowShortOpenExpansion) MIN_OPEN_CONTINUATION_CJK_CHARS + 2
        else MIN_CJK_CHARS_TO_HOLD_BACK_TAIL
      return if (holdBackActiveWord) {
        if (text.length >= minCjkLen) {
          minOf(maxEnd, text.length - 2)
        } else {
          -1
        }
      } else {
        minOf(maxEnd, text.length)
      }
    }
  }

  private fun findWordSpans(text: String): List<Pair<Int, Int>> {
    val spans = mutableListOf<Pair<Int, Int>>()
    var i = 0
    while (i < text.length) {
      while (i < text.length && text[i].isWhitespace()) i++
      if (i >= text.length) break
      val start = i
      while (i < text.length && !text[i].isWhitespace()) i++
      spans.add(start to i)
    }
    return spans
  }

  private fun findClausePunctuationEndOffsets(text: String): List<Int> {
    val offsets = mutableListOf<Int>()
    val len = text.length
    var i = 0
    while (i < len) {
      val ch = text[i]
      if (ch !in CLAUSE_PUNCTUATION) {
        i++
        continue
      }
      // Skip numeric formatting such as "1,000" or "12:30".
      val isNumericJoin =
        i > 0 && i + 1 < len && text[i - 1].isDigit() && text[i + 1].isDigit()
      val end = i + 1
      val nextIsBoundary = end == len || text[end].isWhitespace() || isCjkChar(ch) || isCjkChar(text[end])
      if (!isNumericJoin && nextIsBoundary) {
        offsets.add(end)
      }
      i = end
    }
    return offsets
  }

  /**
   * Matches [dispatchedPrefix] against the start of [fullText], ignoring whitespace & punctuation
   * variations so minor ASR re-punctuation does not break offset tracking. Returns end offset in
   * [fullText], or `-1` if [dispatchedPrefix] does not align reliably (>= 85% normalized match).
   */
  private fun findNormalizedPrefixCutOffset(fullText: String, dispatchedPrefix: String): Int {
    val targetChars = extractNormalizedChars(dispatchedPrefix)
    if (targetChars.isEmpty()) return 0

    var tIdx = 0
    var fIdx = 0
    var matchedCount = 0
    while (tIdx < targetChars.size && fIdx < fullText.length) {
      val fCh = fullText[fIdx]
      if (fCh.isWhitespace() || fCh in IGNORABLE_PREFIX_PUNCT) {
        fIdx++
        continue
      }
      val normF = fCh.lowercaseChar()
      if (normF == targetChars[tIdx]) {
        matchedCount++
        tIdx++
        fIdx++
      } else if (tIdx + 1 < targetChars.size && normF == targetChars[tIdx + 1]) {
        // Handle single dropped/revised char inside earlier ASR prefix without failing match.
        tIdx++
      } else if (fIdx + 1 < fullText.length && fullText[fIdx + 1].lowercaseChar() == targetChars[tIdx]) {
        fIdx++
      } else {
        return -1
      }
    }

    if (tIdx < targetChars.size && matchedCount * 10 < targetChars.size * 8) {
      return -1
    }
    if (tIdx < targetChars.size) return -1

    // Do not split mid-word if the next fullText character is immediately attached alphanumeric.
    if (fIdx < fullText.length && fullText[fIdx].isLetterOrDigit() && !isCjkChar(fullText[fIdx])) {
      return -1
    }
    // Consume trailing punctuation attached directly to the end of the matched prefix.
    while (fIdx < fullText.length && (fullText[fIdx] in SENTENCE_TERMINATORS || fullText[fIdx] in CLAUSE_PUNCTUATION)) {
      fIdx++
    }
    return fIdx
  }

  private fun extractNormalizedChars(text: String): CharArray {
    val out = StringBuilder(text.length)
    for (ch in text) {
      if (!ch.isWhitespace() && ch !in IGNORABLE_PREFIX_PUNCT) {
        out.append(ch.lowercaseChar())
      }
    }
    return out.toString().toCharArray()
  }

  private fun normalizeAlphaNumCount(text: String): Int =
    text.count { !it.isWhitespace() && it !in IGNORABLE_PREFIX_PUNCT }

  private fun dropLeadingNonSpaceChars(text: String, nonSpaceCount: Int): String {
    if (nonSpaceCount <= 0) return text.trim()
    var seen = 0
    var i = 0
    while (i < text.length && seen < nonSpaceCount) {
      if (!text[i].isWhitespace()) seen++
      i++
    }
    while (i < text.length && (text[i].isWhitespace() || text[i] in IGNORABLE_PREFIX_PUNCT)) {
      i++
    }
    return if (i < text.length) text.substring(i).trim() else ""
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

      val tokenBefore = extractTrailingToken(text, end).lowercase(Locale.US)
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
          isCjkChar(ch) ||
          isCjkChar(text[end])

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

  internal fun isCjkDominant(text: String): Boolean {
    var cjk = 0
    var nonSpace = 0
    for (ch in text) {
      if (ch.isWhitespace() || ch in IGNORABLE_PREFIX_PUNCT) continue
      nonSpace++
      if (isCjkChar(ch)) cjk++
    }
    return nonSpace > 0 && cjk * 2 >= nonSpace
  }

  private fun needsSpaceBetween(prevLast: Char, nextFirst: Char): Boolean {
    val prevCjk = isCjkChar(prevLast) || prevLast in CJK_JOIN_PUNCT
    val nextCjk = isCjkChar(nextFirst) || nextFirst in CJK_JOIN_PUNCT
    return !(prevCjk && nextCjk)
  }

  private val CJK_JOIN_PUNCT = setOf('，', '。', '！', '？', '、', '；', '：', '「', '」', '（', '）')

  private fun isCjkChar(ch: Char): Boolean {
    val block = Character.UnicodeBlock.of(ch)
    return ch == '。' ||
      ch == '！' ||
      ch == '？' ||
      block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
      block == Character.UnicodeBlock.HIRAGANA ||
      block == Character.UnicodeBlock.KATAKANA ||
      block == Character.UnicodeBlock.THAI
  }
}

/**
 * Coordinates sub-turn clause pacing for Live Translate and Audio Live Caption:
 * - Tracks how long the oldest un-translated draft clause has been accumulating (`clauseAgeMs`).
 * - Triggers forced clause translation on brief speech pauses (`~450 ms`, or `~250 ms` micro-pauses
 *   for long drafts, learned from `AudioPauseSegmenter`) OR after `2.0 s` of continuous speech so
 *   long unpunctuated sentences start translating cleanly in real time.
 */
internal class LiveClausePacingTracker(
  private val pauseClauseDelayMs: Long = DEFAULT_PAUSE_CLAUSE_DELAY_MS,
  private val longClauseMicroPauseMs: Long = DEFAULT_LONG_CLAUSE_MICRO_PAUSE_MS,
  private val forceClauseTimeoutMs: Long = DEFAULT_FORCE_CLAUSE_TIMEOUT_MS,
) {
  private val lock = Any()
  private var pendingClauseStartMs: Long = 0L
  private var lastPauseTriggeredSpeechMs: Long = -1L

  fun reset() {
    synchronized(lock) {
      pendingClauseStartMs = 0L
      lastPauseTriggeredSpeechMs = -1L
    }
  }

  fun onPendingTranscriptChanged(remainingFullText: String, nowMs: Long) {
    synchronized(lock) {
      if (remainingFullText.isBlank()) {
        pendingClauseStartMs = 0L
      } else if (pendingClauseStartMs <= 0L) {
        pendingClauseStartMs = nowMs
      }
    }
  }

  fun onImmediateClausesCommitted(remainingAfterCommit: String, nowMs: Long) {
    synchronized(lock) {
      pendingClauseStartMs = if (remainingAfterCommit.isBlank()) 0L else nowMs
      lastPauseTriggeredSpeechMs = -1L
    }
  }

  /** Backwards-compatible wrapper returning raw forced clause strings. */
  fun evaluateForcedCommit(
    remainingConfirmedText: String,
    remainingFullText: String,
    quietDurationMs: Long,
    lastSpeechActivityMs: Long,
    isFinalizingAsr: Boolean,
    nowMs: Long,
  ): Pair<LiveClauseCommitTrigger, List<String>>? =
    evaluateForcedClauses(
      remainingConfirmedText = remainingConfirmedText,
      remainingFullText = remainingFullText,
      quietDurationMs = quietDurationMs,
      lastSpeechActivityMs = lastSpeechActivityMs,
      isFinalizingAsr = isFinalizingAsr,
      nowMs = nowMs,
      priorOpenClauseText = "",
    )?.let { (trigger, clauses) -> trigger to clauses.map { it.text } }

  /**
   * Evaluates whether active pending text should force-commit a clause right now via acoustic
   * pause (~450 ms / ~250 ms) or the 2.0 s continuous-speech timeout, returning typed
   * [ExtractedLiveClause] entries so open clauses expand progressively until closed.
   */
  fun evaluateForcedClauses(
    remainingConfirmedText: String,
    remainingFullText: String,
    quietDurationMs: Long,
    lastSpeechActivityMs: Long,
    isFinalizingAsr: Boolean,
    nowMs: Long,
    priorOpenClauseText: String = "",
  ): Pair<LiveClauseCommitTrigger, List<ExtractedLiveClause>>? {
    val cleanFull = remainingFullText.trim()
    if (isFinalizingAsr || cleanFull.isEmpty()) {
      return null
    }
    synchronized(lock) {
      if (pendingClauseStartMs <= 0L) {
        pendingClauseStartMs = nowMs
      }
      val clauseAgeMs = (nowMs - pendingClauseStartMs).coerceAtLeast(0L)
      val pauseThreshold =
        if (clauseAgeMs >= 1_500L || LiveTranslateSentenceStreamer.isLongPendingClause(cleanFull)) {
          longClauseMicroPauseMs
        } else {
          pauseClauseDelayMs
        }

      if (
        quietDurationMs >= pauseThreshold &&
          lastSpeechActivityMs != lastPauseTriggeredSpeechMs
      ) {
        val clauses =
          LiveTranslateSentenceStreamer.extractForcedClauses(
            remainingConfirmedText = remainingConfirmedText,
            remainingFullText = cleanFull,
            trigger = LiveClauseCommitTrigger.PAUSE,
            priorOpenClauseText = priorOpenClauseText,
          )
        if (clauses.isNotEmpty()) {
          lastPauseTriggeredSpeechMs = lastSpeechActivityMs
          return LiveClauseCommitTrigger.PAUSE to clauses
        }
      }

      if (clauseAgeMs >= forceClauseTimeoutMs) {
        val clauses =
          LiveTranslateSentenceStreamer.extractForcedClauses(
            remainingConfirmedText = remainingConfirmedText,
            remainingFullText = cleanFull,
            trigger = LiveClauseCommitTrigger.TIMEOUT_2S,
            priorOpenClauseText = priorOpenClauseText,
          )
        if (clauses.isNotEmpty()) {
          return LiveClauseCommitTrigger.TIMEOUT_2S to clauses
        }
      }
      return null
    }
  }

  /** Next poll deadline in milliseconds so the 2.0 s clause timer wakes promptly when due. */
  fun nextWakeDelayMs(nowMs: Long): Long {
    synchronized(lock) {
      if (pendingClauseStartMs <= 0L) return forceClauseTimeoutMs
      val elapsed = (nowMs - pendingClauseStartMs).coerceAtLeast(0L)
      return (forceClauseTimeoutMs - elapsed).coerceAtLeast(0L)
    }
  }

  companion object {
    const val DEFAULT_PAUSE_CLAUSE_DELAY_MS = 450L
    const val DEFAULT_LONG_CLAUSE_MICRO_PAUSE_MS = 250L
    const val DEFAULT_FORCE_CLAUSE_TIMEOUT_MS = 2_000L
  }
}

/**
 * Coordinates incremental expansion (`A` -> `A + B` -> `A + B + C`) of unclosed progressive
 * clauses until a natural clause/sentence boundary or utterance end closes the entry cleanly.
 */
internal class LiveProgressiveClauseBuffer {
  private var openClauseId: String? = null
  private var openSourceText: String = ""

  val currentOpenId: String?
    get() = openClauseId

  val currentOpenSourceText: String
    get() = openSourceText

  fun reset() {
    openClauseId = null
    openSourceText = ""
  }

  fun advance(
    clause: ExtractedLiveClause,
    allocateId: () -> String,
  ): ProgressiveClauseStep {
    val cleanClause = clause.text.trim()
    val existingId = openClauseId
    val existingSource = openSourceText
    return if (existingId != null && existingSource.isNotBlank()) {
      val merged = LiveTranslateSentenceStreamer.joinClauses(listOf(existingSource, cleanClause))
      val closeNow =
        clause.kind == LiveClauseBoundaryKind.CLOSED ||
          LiveTranslateSentenceStreamer.shouldCloseOpenClauseAtCap(merged)
      if (closeNow) {
        openClauseId = null
        openSourceText = ""
      } else {
        openSourceText = merged
      }
      ProgressiveClauseStep(
        clauseId = existingId,
        fullSourceText = merged,
        isExpandingExisting = true,
        shouldCloseAfterCommit = closeNow,
      )
    } else {
      val id = allocateId()
      val closeNow =
        clause.kind == LiveClauseBoundaryKind.CLOSED ||
          LiveTranslateSentenceStreamer.shouldCloseOpenClauseAtCap(cleanClause)
      if (!closeNow) {
        openClauseId = id
        openSourceText = cleanClause
      }
      ProgressiveClauseStep(
        clauseId = id,
        fullSourceText = cleanClause,
        isExpandingExisting = false,
        shouldCloseAfterCommit = closeNow,
      )
    }
  }

  fun closeAtUtteranceEnd(
    trailingTailText: String,
    allocateId: () -> String,
  ): ProgressiveClauseStep? {
    val cleanTail = trailingTailText.trim()
    val existingId = openClauseId
    val existingSource = openSourceText
    openClauseId = null
    openSourceText = ""
    return when {
      existingId != null && cleanTail.isNotEmpty() -> {
        ProgressiveClauseStep(
          clauseId = existingId,
          fullSourceText =
            LiveTranslateSentenceStreamer.joinClauses(listOf(existingSource, cleanTail)),
          isExpandingExisting = true,
          shouldCloseAfterCommit = true,
        )
      }
      existingId != null -> {
        ProgressiveClauseStep(
          clauseId = existingId,
          fullSourceText = existingSource,
          isExpandingExisting = true,
          shouldCloseAfterCommit = true,
        )
      }
      cleanTail.isNotEmpty() -> {
        ProgressiveClauseStep(
          clauseId = allocateId(),
          fullSourceText = cleanTail,
          isExpandingExisting = false,
          shouldCloseAfterCommit = true,
        )
      }
      else -> null
    }
  }
}
