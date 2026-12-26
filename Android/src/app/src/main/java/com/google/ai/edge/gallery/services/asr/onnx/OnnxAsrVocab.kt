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

package com.google.ai.edge.gallery.services.asr.onnx

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Parses `tokens.txt` / `vocab.txt` (`<piece> <id>` per line) and decodes SentencePiece BPE token
 * sequences (including `▁` word boundaries and `<0xXX>` byte-fallback tokens) back into UTF-8.
 */
internal class OnnxAsrVocab(
  val idToToken: Array<String>,
  val tokenToId: Map<String, Int>,
  private val tokenCounts: Map<String, Int>,
) {
  val size: Int
    get() = idToToken.size

  val blankId: Int
    get() = tokenToId[BLANK_TOKEN] ?: (size - 1)

  fun tokenCount(piece: String): Int = tokenCounts[piece] ?: 0

  fun tokenId(piece: String): Int? = tokenToId[piece]

  fun isSpecialToken(id: Int): Boolean {
    if (id !in idToToken.indices) return true
    val piece = idToToken[id]
    return piece.isEmpty() ||
      (piece.startsWith("<|") && piece.endsWith("|>")) ||
      piece == UNK_TOKEN ||
      piece == PAD_TOKEN ||
      piece == BLANK_TOKEN
  }

  /**
   * Decodes predicted token [ids] into clean text, skipping control tokens and optionally removing
   * leading spaces before punctuation (used by NeMo Parakeet/TDT models).
   */
  fun decode(ids: List<Int>, stripSpaceBeforePunctuation: Boolean = false): String {
    if (ids.isEmpty()) return ""
    val bytes = ByteArrayOutputStream(ids.size * 4)
    for (id in ids) {
      if (isSpecialToken(id)) continue
      val piece = idToToken[id]
      val byteVal = parseByteFallbackToken(piece)
      if (byteVal != null) {
        bytes.write(byteVal)
      } else {
        val normalized = piece.replace(SENTENCEPIECE_SPACE, ' ')
        val utf8 = normalized.toByteArray(Charsets.UTF_8)
        bytes.write(utf8, 0, utf8.size)
      }
    }
    var text = bytes.toByteArray().toString(Charsets.UTF_8)
    if (stripSpaceBeforePunctuation) {
      text = SPACE_BEFORE_PUNCT_REGEX.replace(text, "$1")
    }
    return text.trimStart(' ').trim()
  }

  companion object {
    const val SENTENCEPIECE_SPACE = '\u2581'
    const val BLANK_TOKEN = "<blk>"
    const val UNK_TOKEN = "<unk>"
    const val PAD_TOKEN = "<pad>"

    private val SPACE_BEFORE_PUNCT_REGEX = Regex("""\s+([,.;:!?%)\]}»”’])""")

    fun load(file: File): OnnxAsrVocab = parse(file.readText(Charsets.UTF_8))

    fun parse(content: String): OnnxAsrVocab {
      val entries = ArrayList<Pair<String, Int>>(16_384)
      var maxId = -1
      for (rawLine in content.lineSequence()) {
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty()) continue
        val sepIdx = line.lastIndexOf(' ')
        if (sepIdx <= 0 || sepIdx >= line.length - 1) continue
        val token = line.substring(0, sepIdx)
        val id = line.substring(sepIdx + 1).toIntOrNull() ?: continue
        if (id < 0) continue
        entries.add(token to id)
        if (id > maxId) maxId = id
      }
      require(maxId >= 0) { "Vocabulary file contained no valid token entries" }

      val idToToken = Array(maxId + 1) { "" }
      val tokenToId = LinkedHashMap<String, Int>(entries.size)
      val counts = HashMap<String, Int>(entries.size)
      for ((token, id) in entries) {
        idToToken[id] = token
        tokenToId.putIfAbsent(token, id)
        counts[token] = (counts[token] ?: 0) + 1
      }
      return OnnxAsrVocab(
        idToToken = idToToken,
        tokenToId = tokenToId,
        tokenCounts = counts,
      )
    }

    internal fun parseByteFallbackToken(piece: String): Int? {
      if (piece.length != 6 || !piece.startsWith("<0x") || !piece.endsWith(">")) return null
      return piece.substring(3, 5).toIntOrNull(16)
    }
  }
}
