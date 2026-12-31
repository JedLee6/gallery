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

package com.google.ai.edge.gallery.services.asr

import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Raw emitted subword/BPE token paired with its decoded acoustic window `[startMs, endMs]`.
 */
internal data class TimedSubwordToken(
  val tokenId: Int,
  val startMs: Long,
  val endMs: Long,
)

/**
 * Groups BPE/SentencePiece subword tokens (including `<0xXX>` byte-fallback UTF-8 sequences and
 * `▁` word boundaries) paired with acoustic timestamps into word/CJK-character [AsrWordTimestamp]s.
 */
internal object TokenWordTimestampBuilder {

  private const val SENTENCEPIECE_SPACE = '\u2581'

  /**
   * Decodes [tokens] using [isSpecialToken] and [pieceForToken], producing monotonically ordered
   * [AsrWordTimestamp] entries in milliseconds.
   */
  fun buildWordTimestamps(
    tokens: List<TimedSubwordToken>,
    isSpecialToken: (Int) -> Boolean,
    pieceForToken: (Int) -> String?,
  ): List<AsrWordTimestamp> {
    if (tokens.isEmpty()) return emptyList()

    // Step 1: Resolve byte-fallback UTF-8 runs cleanly without corrupting multi-byte characters.
    val decodedPieces = ArrayList<Triple<String, Long, Long>>(tokens.size)
    val pendingBytes = ByteArrayOutputStream(8)
    var expectedUtf8Len = 0
    var byteRunStartMs = 0L
    var byteRunEndMs = 0L

    fun flushPendingBytes() {
      if (pendingBytes.size() > 0) {
        val text = String(pendingBytes.toByteArray(), Charsets.UTF_8)
        decodedPieces.add(Triple(text, byteRunStartMs, byteRunEndMs))
        pendingBytes.reset()
      }
      expectedUtf8Len = 0
    }

    for (tok in tokens) {
      if (isSpecialToken(tok.tokenId)) continue
      val piece = pieceForToken(tok.tokenId) ?: continue
      val safeStart = tok.startMs.coerceAtLeast(0L)
      val safeEnd = max(safeStart + 1L, tok.endMs)

      val byteVal = parseByteFallbackToken(piece)
      if (byteVal != null) {
        if (pendingBytes.size() == 0) {
          byteRunStartMs = safeStart
          expectedUtf8Len = utf8SequenceLength(byteVal)
        }
        pendingBytes.write(byteVal)
        byteRunEndMs = max(byteRunEndMs, safeEnd)
        if (pendingBytes.size() >= expectedUtf8Len) {
          flushPendingBytes()
        }
        continue
      }

      flushPendingBytes()
      val normalized = piece.replace(SENTENCEPIECE_SPACE, ' ')
      if (normalized.isNotEmpty()) {
        decodedPieces.add(Triple(normalized, safeStart, safeEnd))
      }
    }
    flushPendingBytes()

    // Step 2: Walk character stream and group into speakable words / CJK characters.
    val rawWords = ArrayList<AsrWordTimestamp>(decodedPieces.size)
    val wordBuf = StringBuilder()
    var wordStartMs = 0L
    var wordEndMs = 0L

    fun flushWord() {
      if (wordBuf.isNotEmpty()) {
        val word = wordBuf.toString()
        rawWords.add(
          AsrWordTimestamp(
            word = word,
            startMs = wordStartMs,
            endMs = max(wordStartMs + 1L, wordEndMs),
          )
        )
        wordBuf.setLength(0)
      }
    }

    for ((pieceText, startMs, endMs) in decodedPieces) {
      for (idx in pieceText.indices) {
        val ch = pieceText[idx]
        when {
          ch.isWhitespace() -> flushWord()
          isCjkChar(ch) -> {
            flushWord()
            rawWords.add(
              AsrWordTimestamp(
                word = ch.toString(),
                startMs = startMs,
                endMs = max(startMs + 1L, endMs),
              )
            )
          }
          ch.isLetterOrDigit() -> {
            if (wordBuf.isEmpty()) {
              wordStartMs = startMs
              wordEndMs = endMs
            } else {
              wordEndMs = max(wordEndMs, endMs)
            }
            wordBuf.append(ch)
          }
          (ch == '\'' || ch == '’' || ch == '-') && wordBuf.isNotEmpty() -> {
            // Keep apostrophes/hyphens only if attached inside a word; strip if trailing at flush.
            val nextIsWordChar = idx + 1 < pieceText.length && pieceText[idx + 1].let { it.isLetterOrDigit() && !isCjkChar(it) }
            val couldBeContraction = nextIsWordChar || idx == pieceText.lastIndex
            if (couldBeContraction) {
              wordEndMs = max(wordEndMs, endMs)
              wordBuf.append(ch)
            } else {
              flushWord()
            }
          }
          else -> flushWord()
        }
      }
    }
    flushWord()

    // Trim any stray trailing apostrophe/hyphen left when no continuation token followed.
    val cleaned =
      rawWords.mapNotNull { entry ->
        val trimmed = entry.word.trimEnd('\'', '’', '-')
        if (trimmed.isEmpty()) null else entry.copy(word = trimmed)
      }
    return subdivideSameStartWords(cleaned)
  }

  /**
   * When fast speech causes multiple separate words to emit starting inside the same encoder
   * frame timestamp `s`, subdivides the shared initial frame `[s, minEnd]` monotonically across
   * them while preserving later continuation end times on merged multi-subword trailing words.
   */
  private fun subdivideSameStartWords(words: List<AsrWordTimestamp>): List<AsrWordTimestamp> {
    if (words.size <= 1) return words
    val out = ArrayList<AsrWordTimestamp>(words.size)
    var i = 0
    while (i < words.size) {
      val s = words[i].startMs
      var j = i + 1
      var minEnd = words[i].endMs
      while (j < words.size && words[j].startMs == s) {
        if (words[j].endMs < minEnd) minEnd = words[j].endMs
        j++
      }
      val groupCount = j - i
      if (groupCount == 1) {
        out.add(words[i])
      } else {
        val sharedSpan = max(groupCount.toLong(), minEnd - s)
        for (k in 0 until groupCount) {
          val subStart = s + (sharedSpan * k) / groupCount
          val originalEnd = words[i + k].endMs
          val nextStart =
            if (k < groupCount - 1) s + (sharedSpan * (k + 1)) / groupCount else originalEnd
          val subEnd =
            if (k < groupCount - 1) {
              max(subStart + 1L, nextStart)
            } else {
              max(subStart + 1L, originalEnd)
            }
          out.add(words[i + k].copy(startMs = subStart, endMs = subEnd))
        }
      }
      i = j
    }
    return out
  }

  private fun parseByteFallbackToken(piece: String): Int? {
    if (piece.length != 6 || !piece.startsWith("<0x") || !piece.endsWith(">")) return null
    return piece.substring(3, 5).toIntOrNull(16)
  }

  private fun utf8SequenceLength(firstByte: Int): Int =
    when {
      (firstByte and 0x80) == 0 -> 1
      (firstByte and 0xE0) == 0xC0 -> 2
      (firstByte and 0xF0) == 0xE0 -> 3
      (firstByte and 0xF8) == 0xF0 -> 4
      else -> 1
    }

  internal fun isCjkChar(ch: Char): Boolean {
    val block = Character.UnicodeBlock.of(ch)
    return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
      block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
      block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
      block == Character.UnicodeBlock.HIRAGANA ||
      block == Character.UnicodeBlock.KATAKANA ||
      block == Character.UnicodeBlock.HANGUL_SYLLABLES
  }
}
