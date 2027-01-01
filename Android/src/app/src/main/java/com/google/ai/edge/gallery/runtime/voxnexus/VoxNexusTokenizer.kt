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

package com.google.ai.edge.gallery.runtime.voxnexus

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.File
import java.io.Reader
import java.util.Locale

/**
 * Pure-Kotlin HuggingFace BPE tokenizer tailored for VoxNexus-MT-0.6B `tokenizer.json`.
 *
 * Implements the verified Gemma-derived VoxNexus tokenization pipeline:
 * 1. Match non-normalized `added_tokens` (`<bos>`, `<eos>`, `<pad>`, `<src=...>`, `<tgt=...>`, etc.).
 * 2. Normalize spaces (`" " -> "\u2581"` / `U+2581`).
 * 3. Split plain text into characters/graphemes with UTF-8 `<0xXX>` byte fallback for unknown chars.
 * 4. Iteratively apply ranked BPE merges using O(1) packed `(idA, idB) -> (rank, mergedId)` lookups.
 * 5. Stream-decode generated token IDs with multi-byte UTF-8 `<0xXX>` accumulation and `U+2581 -> " "`.
 */
internal class VoxNexusTokenizer
private constructor(
  private val vocab: Map<String, Int>,
  private val idToToken: Map<Int, String>,
  private val mergeTable: Map<Long, Long>,
  private val nonNormalizedAdded: List<Pair<String, Int>>,
  private val specialTokenIds: Set<Int>,
  val bosTokenId: Int,
  val eosTokenId: Int,
  val padTokenId: Int,
  val unkTokenId: Int,
  private val maxEncodeTokensPerPass: Int = DEFAULT_MAX_TOKENS,
) {

  /** Encodes text (without wrapping `<bos>`/`<eos>`) into token IDs. */
  fun encodeText(text: String): IntArray {
    if (text.isEmpty()) return IntArray(0)
    val out = ArrayList<Int>(text.length / 2 + 8)
    var chunkStart = 0
    var i = 0
    while (i < text.length) {
      var matchedId = -1
      var matchedLen = 0
      for ((tokenStr, tokenId) in nonNormalizedAdded) {
        if (tokenStr.isNotEmpty() && text.startsWith(tokenStr, startIndex = i)) {
          matchedId = tokenId
          matchedLen = tokenStr.length
          break
        }
      }
      if (matchedId >= 0) {
        if (i > chunkStart) {
          encodePlainSegment(text.substring(chunkStart, i), out)
        }
        out.add(matchedId)
        i += matchedLen
        chunkStart = i
      } else {
        i++
      }
    }
    if (chunkStart < text.length) {
      encodePlainSegment(text.substring(chunkStart), out)
    }
    return out.toIntArray()
  }

  /**
   * Builds the full VoxNexus encoder sequence: `[<bos>, <src=CODE>, <tgt=CODE>, *tokens(text),
   * <eos>]`.
   */
  fun buildTranslationInputIds(
    text: String,
    srcFloresCode: String,
    tgtFloresCode: String,
  ): LongArray {
    val srcTag = "<src=$srcFloresCode>"
    val tgtTag = "<tgt=$tgtFloresCode>"
    val srcId =
      vocab[srcTag]
        ?: throw IllegalArgumentException("Unsupported VoxNexus source language: $srcFloresCode")
    val tgtId =
      vocab[tgtTag]
        ?: throw IllegalArgumentException("Unsupported VoxNexus target language: $tgtFloresCode")

    val textIds = encodeText(text)
    val maxBodyLen = (maxEncodeTokensPerPass - 4).coerceAtLeast(1)
    val bodyLen = minOf(textIds.size, maxBodyLen)
    return LongArray(4 + bodyLen).apply {
      this[0] = bosTokenId.toLong()
      this[1] = srcId.toLong()
      this[2] = tgtId.toLong()
      for (idx in 0 until bodyLen) {
        this[3 + idx] = textIds[idx].toLong()
      }
      this[3 + bodyLen] = eosTokenId.toLong()
    }
  }

  /** Returns `true` when [floresCode] has both `<src=...>` and `<tgt=...>` tags in the vocab. */
  fun supportsFloresLanguage(floresCode: String): Boolean =
    vocab.containsKey("<src=$floresCode>") && vocab.containsKey("<tgt=$floresCode>")

  /** Decodes a complete token ID sequence into text, skipping special tokens. */
  fun decode(tokenIds: List<Int>): String {
    val decoder = createStreamingDecoder()
    val sb = StringBuilder(tokenIds.size * 3)
    for (id in tokenIds) {
      val piece = decoder.accept(id)
      if (piece.isNotEmpty()) sb.append(piece)
    }
    val tail = decoder.flush()
    if (tail.isNotEmpty()) sb.append(tail)
    return sb.toString()
  }

  /** Creates a stateful incremental decoder that keeps partial UTF-8 byte sequences intact. */
  fun createStreamingDecoder(): StreamingDecoder = StreamingDecoder()

  private fun encodePlainSegment(raw: String, out: ArrayList<Int>) {
    if (raw.isEmpty()) return
    val normalized = raw.replace(' ', METASAPCE_CHAR)
    val initialIds = ArrayList<Int>(normalized.length)
    var index = 0
    while (index < normalized.length) {
      val cp = normalized.codePointAt(index)
      val charCount = Character.charCount(cp)
      val glyph = normalized.substring(index, index + charCount)
      val directId = vocab[glyph]
      if (directId != null) {
        initialIds.add(directId)
      } else {
        val utf8 = glyph.toByteArray(Charsets.UTF_8)
        for (b in utf8) {
          val byteToken = BYTE_FALLBACK_TOKENS[b.toInt() and 0xFF]
          initialIds.add(vocab[byteToken] ?: unkTokenId)
        }
      }
      index += charCount
    }
    if (initialIds.isEmpty()) return

    val ids = initialIds.toIntArray()
    var n = ids.size
    while (n > 1) {
      var bestRank = Int.MAX_VALUE
      var bestPairA = -1
      var bestPairB = -1
      var bestMergedId = -1
      for (j in 0 until n - 1) {
        val a = ids[j]
        val b = ids[j + 1]
        val packed = mergeTable[pairKey(a, b)] ?: continue
        val rank = (packed ushr 32).toInt()
        if (rank < bestRank) {
          bestRank = rank
          bestPairA = a
          bestPairB = b
          bestMergedId = packed.toInt()
        }
      }
      if (bestMergedId < 0) break

      var write = 0
      var read = 0
      while (read < n) {
        if (read + 1 < n && ids[read] == bestPairA && ids[read + 1] == bestPairB) {
          ids[write++] = bestMergedId
          read += 2
        } else {
          ids[write++] = ids[read++]
        }
      }
      n = write
    }
    for (k in 0 until n) {
      out.add(ids[k])
    }
  }

  /**
   * Decodes output token IDs one step at a time while preserving valid UTF-8 characters when
   * byte-fallback tokens (`<0xXX>`) span 2–4 model output steps.
   */
  internal inner class StreamingDecoder {
    private val pendingBytes = ArrayList<Byte>(8)

    fun accept(tokenId: Int): String {
      if (tokenId in specialTokenIds) return ""
      val token = idToToken[tokenId] ?: return ""
      val byteVal = parseByteFallbackToken(token)
      if (byteVal >= 0) {
        pendingBytes.add(byteVal.toByte())
        return flushCompleteUtf8Prefix()
      }
      val prefix = flushAllPendingBytes()
      val text = token.replace(METASAPCE_CHAR, ' ')
      return if (prefix.isEmpty()) text else prefix + text
    }

    fun flush(): String = flushAllPendingBytes()

    private fun flushCompleteUtf8Prefix(): String {
      if (pendingBytes.isEmpty()) return ""
      var completeEnd = 0
      while (completeEnd < pendingBytes.size) {
        val b0 = pendingBytes[completeEnd].toInt() and 0xFF
        val expectedLen =
          when {
            b0 < 0x80 -> 1
            (b0 and 0xE0) == 0xC0 -> 2
            (b0 and 0xF0) == 0xE0 -> 3
            (b0 and 0xF8) == 0xF0 -> 4
            else -> 1 // Stray continuation or invalid lead byte: emit immediately as U+FFFD.
          }
        if (completeEnd + expectedLen > pendingBytes.size) {
          break
        }
        completeEnd += expectedLen
      }
      if (completeEnd == 0) return ""
      val chunk = ByteArray(completeEnd) { idx -> pendingBytes[idx] }
      repeat(completeEnd) { pendingBytes.removeAt(0) }
      return String(chunk, Charsets.UTF_8)
    }

    private fun flushAllPendingBytes(): String {
      if (pendingBytes.isEmpty()) return ""
      val bytes = ByteArray(pendingBytes.size) { idx -> pendingBytes[idx] }
      pendingBytes.clear()
      return String(bytes, Charsets.UTF_8)
    }
  }

  companion object {
    const val DEFAULT_MAX_TOKENS = 512
    const val METASAPCE_CHAR = '\u2581'

    private val BYTE_FALLBACK_TOKENS: Array<String> =
      Array(256) { byteIdx -> String.format(Locale.US, "<0x%02X>", byteIdx) }

    private fun pairKey(a: Int, b: Int): Long = (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)

    internal fun parseByteFallbackToken(token: String): Int {
      if (token.length != 6 || !token.startsWith("<0x") || token[5] != '>') return -1
      val hi = hexNibble(token[3])
      val lo = hexNibble(token[4])
      return if (hi >= 0 && lo >= 0) (hi shl 4) or lo else -1
    }

    private fun hexNibble(ch: Char): Int =
      when (ch) {
        in '0'..'9' -> ch - '0'
        in 'A'..'F' -> ch - 'A' + 10
        in 'a'..'f' -> ch - 'a' + 10
        else -> -1
      }

    fun load(modelDir: File): VoxNexusTokenizer {
      val tokenizerFile = File(modelDir, "tokenizer.json")
      require(tokenizerFile.isFile) { "Missing tokenizer.json in ${modelDir.absolutePath}" }
      val configFile = File(modelDir, "tokenizer_config.json")
      val defaults =
        if (configFile.isFile) {
          configFile.bufferedReader(Charsets.UTF_8).use(::parseTokenizerConfig)
        } else {
          TokenizerDefaults()
        }
      return tokenizerFile.bufferedReader(Charsets.UTF_8).use { reader ->
        loadFromReader(reader, defaults)
      }
    }

    internal data class TokenizerDefaults(
      val bosToken: String = "<bos>",
      val eosToken: String = "<eos>",
      val padToken: String = "<pad>",
      val unkToken: String = "<unk>",
    )

    internal fun parseTokenizerConfig(reader: Reader): TokenizerDefaults {
      var bos = "<bos>"
      var eos = "<eos>"
      var pad = "<pad>"
      var unk = "<unk>"
      JsonReader(reader).use { r ->
        if (r.peek() != JsonToken.BEGIN_OBJECT) return TokenizerDefaults()
        r.beginObject()
        while (r.hasNext()) {
          when (r.nextName()) {
            "bos_token" -> if (r.peek() == JsonToken.STRING) bos = r.nextString() else r.skipValue()
            "eos_token" -> if (r.peek() == JsonToken.STRING) eos = r.nextString() else r.skipValue()
            "pad_token" -> if (r.peek() == JsonToken.STRING) pad = r.nextString() else r.skipValue()
            "unk_token" -> if (r.peek() == JsonToken.STRING) unk = r.nextString() else r.skipValue()
            else -> r.skipValue()
          }
        }
        r.endObject()
      }
      return TokenizerDefaults(bosToken = bos, eosToken = eos, padToken = pad, unkToken = unk)
    }

    internal fun loadFromJson(jsonText: String): VoxNexusTokenizer =
      loadFromReader(jsonText.reader(), TokenizerDefaults())

    internal fun loadFromReader(
      reader: Reader,
      defaults: TokenizerDefaults = TokenizerDefaults(),
    ): VoxNexusTokenizer {
      val vocab = HashMap<String, Int>(131072)
      val idToToken = HashMap<Int, String>(131072)
      val specialTokenIds = HashSet<Int>(256)
      val nonNormAdded = ArrayList<Pair<String, Int>>(256)
      val mergeLeft = ArrayList<String>(262144)
      val mergeRight = ArrayList<String>(262144)
      var unkToken = defaults.unkToken

      JsonReader(reader).use { r ->
        r.beginObject()
        while (r.hasNext()) {
          when (r.nextName()) {
            "added_tokens" -> {
              r.beginArray()
              while (r.hasNext()) {
                var id = -1
                var content: String? = null
                var normalized = false
                var special = false
                r.beginObject()
                while (r.hasNext()) {
                  when (r.nextName()) {
                    "id" -> id = r.nextInt()
                    "content" -> content = r.nextString()
                    "normalized" -> normalized = r.nextBoolean()
                    "special" -> special = r.nextBoolean()
                    else -> r.skipValue()
                  }
                }
                r.endObject()
                if (content != null && id >= 0) {
                  vocab[content] = id
                  idToToken[id] = content
                  if (special || content.startsWith("<src=") || content.startsWith("<tgt=")) {
                    specialTokenIds.add(id)
                  }
                  if (special || !normalized) {
                    nonNormAdded.add(content to id)
                  }
                }
              }
              r.endArray()
            }
            "model" -> {
              r.beginObject()
              while (r.hasNext()) {
                when (r.nextName()) {
                  "unk_token" -> {
                    if (r.peek() == JsonToken.STRING) unkToken = r.nextString() else r.skipValue()
                  }
                  "vocab" -> {
                    r.beginObject()
                    while (r.hasNext()) {
                      val token = r.nextName()
                      val id = r.nextInt()
                      vocab.putIfAbsent(token, id)
                      idToToken.putIfAbsent(id, token)
                    }
                    r.endObject()
                  }
                  "merges" -> {
                    r.beginArray()
                    while (r.hasNext()) {
                      if (r.peek() == JsonToken.BEGIN_ARRAY) {
                        r.beginArray()
                        val a = r.nextString()
                        val b = r.nextString()
                        r.endArray()
                        mergeLeft.add(a)
                        mergeRight.add(b)
                      } else {
                        val line = r.nextString()
                        val sp = line.indexOf(' ')
                        if (sp > 0) {
                          mergeLeft.add(line.substring(0, sp))
                          mergeRight.add(line.substring(sp + 1))
                        }
                      }
                    }
                    r.endArray()
                  }
                  else -> r.skipValue()
                }
              }
              r.endObject()
            }
            else -> r.skipValue()
          }
        }
        r.endObject()
      }

      nonNormAdded.sortByDescending { it.first.length }
      val mergeTable = HashMap<Long, Long>(mergeLeft.size)
      for (rank in mergeLeft.indices) {
        val left = mergeLeft[rank]
        val right = mergeRight[rank]
        val aId = vocab[left] ?: continue
        val bId = vocab[right] ?: continue
        val mergedId = vocab[left + right] ?: continue
        val packedVal = (rank.toLong() shl 32) or (mergedId.toLong() and 0xFFFFFFFFL)
        mergeTable.putIfAbsent(pairKey(aId, bId), packedVal)
      }

      val bosId = vocab[defaults.bosToken] ?: 2
      val eosId = vocab[defaults.eosToken] ?: 1
      val padId = vocab[defaults.padToken] ?: 0
      val unkId = vocab[unkToken] ?: 3
      specialTokenIds.add(bosId)
      specialTokenIds.add(eosId)
      specialTokenIds.add(padId)

      return VoxNexusTokenizer(
        vocab = vocab,
        idToToken = idToToken,
        mergeTable = mergeTable,
        nonNormalizedAdded = nonNormAdded,
        specialTokenIds = specialTokenIds,
        bosTokenId = bosId,
        eosTokenId = eosId,
        padTokenId = padId,
        unkTokenId = unkId,
      )
    }
  }
}
