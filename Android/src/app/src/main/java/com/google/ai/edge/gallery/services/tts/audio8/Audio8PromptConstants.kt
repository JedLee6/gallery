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

package com.google.ai.edge.gallery.services.tts.audio8

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/** Fixed chat-template token sequences and control IDs matching `Audio8-TTS-Realistic-0.6b`. */
internal object Audio8PromptConstants {
  const val SEM_BEGIN = 151678
  const val SEM_END = 155773
  const val EOS = 151645

  val FRAGMENTS: Map<String, IntArray> =
    mapOf(
      "sys_open" to intArrayOf(151644, 8948, 198),
      "sys_noref" to intArrayOf(14166, 279, 3897, 1467, 311, 8806),
      "sys_ref" to
        intArrayOf(
          14166, 279, 3897, 1467, 311, 8806, 5785, 311, 279, 2701, 1447, 1178, 510,
        ),
      "speech" to intArrayOf(271, 55625, 510),
      "im_end_nl" to intArrayOf(151645, 198),
      "user_open" to intArrayOf(151644, 872, 198),
      "asst_voice" to intArrayOf(151644, 77091, 198, 151673),
    )

  /**
   * Maximum input text tokens per synthesis call so prompt + 512 generated frames fit comfortably
   * within the 1,024-position KV cache and avoid mid-sentence truncation.
   */
  const val MAX_TEXT_TOKENS = 49

  val SUPPORTED_BCP47_LANGUAGES: List<String> =
    listOf(
      "zh-CN",
      "en-US",
      "ja-JP",
      "ko-KR",
      "de-DE",
      "fr-FR",
      "es-ES",
      "it-IT",
      "ru-RU",
      "ar-SA",
      "fi-FI",
      "hi-IN",
      "id-ID",
      "ms-MY",
      "nl-NL",
      "nb-NO",
      "pl-PL",
      "pt-PT",
      "sv-SE",
      "th-TH",
      "tr-TR",
      "vi-VN",
      "yue-HK",
    )
}

/** Byte-level Qwen2 BPE tokenizer streaming HuggingFace `tokenizer.json` via Gson `JsonReader`. */
internal class Audio8QwenBpeTokenizer(file: File) {
  private val vocab = HashMap<String, Int>(160_000)
  private val ranks = HashMap<Long, Int>(160_000)
  private val added = HashMap<String, Int>()
  private val addedLengths: IntArray
  private val byteToChar = CharArray(256)

  private val pretokenize =
    Regex(
      "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+|\\p{N}|" +
        " ?[^\\s\\p{L}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+"
    )

  init {
    val direct = (('!'.code..'~'.code) + ('¡'.code..'¬'.code) + ('®'.code..'ÿ'.code)).toHashSet()
    var next = 256
    for (b in 0 until 256) {
      byteToChar[b] = if (b in direct) b.toChar() else (next++).toChar()
    }
    val pendingMerges = ArrayList<Pair<String, String>>(160_000)
    JsonReader(file.bufferedReader(Charsets.UTF_8, 1 shl 16)).use { r ->
      r.beginObject()
      while (r.hasNext()) {
        when (r.nextName()) {
          "added_tokens" -> {
            r.beginArray()
            while (r.hasNext()) {
              var id = -1
              var content: String? = null
              r.beginObject()
              while (r.hasNext()) {
                when (r.nextName()) {
                  "id" -> id = r.nextInt()
                  "content" -> content = r.nextString()
                  else -> r.skipValue()
                }
              }
              r.endObject()
              if (content != null && id >= 0) added[content] = id
            }
            r.endArray()
          }
          "model" -> {
            r.beginObject()
            while (r.hasNext()) {
              when (r.nextName()) {
                "vocab" -> {
                  r.beginObject()
                  while (r.hasNext()) {
                    val k = r.nextName()
                    vocab[k] = r.nextInt()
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
                      pendingMerges.add(a to b)
                    } else {
                      val line = r.nextString()
                      val sp = line.indexOf(' ')
                      pendingMerges.add(line.substring(0, sp) to line.substring(sp + 1))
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
    for ((rank, m) in pendingMerges.withIndex()) {
      val a = vocab[m.first] ?: continue
      val b = vocab[m.second] ?: continue
      ranks.putIfAbsent(pairKey(a, b), rank)
    }
    addedLengths = added.keys.map { it.length }.distinct().sortedDescending().toIntArray()
  }

  private fun pairKey(a: Int, b: Int): Long = (a.toLong() shl 32) or (b.toLong() and 0xffffffffL)

  fun encode(text: String): IntArray {
    val out = ArrayList<Int>(text.length / 2 + 8)
    var start = 0
    var i = 0
    while (i < text.length) {
      var matchedId = -1
      var matchedLen = 0
      for (len in addedLengths) {
        if (i + len <= text.length) {
          val id = added[text.substring(i, i + len)]
          if (id != null) {
            matchedId = id
            matchedLen = len
            break
          }
        }
      }
      if (matchedId >= 0) {
        if (i > start) encodePlain(text.substring(start, i), out)
        out.add(matchedId)
        i += matchedLen
        start = i
      } else {
        i++
      }
    }
    if (start < text.length) encodePlain(text.substring(start), out)
    return out.toIntArray()
  }

  private fun encodePlain(raw: String, out: ArrayList<Int>) {
    val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)
    for (match in pretokenize.findAll(nfc)) {
      bpeWord(match.value, out)
    }
  }

  private fun bpeWord(piece: String, out: ArrayList<Int>) {
    val bytes = piece.toByteArray(Charsets.UTF_8)
    if (bytes.isEmpty()) return
    val ids = IntArray(bytes.size) { idx ->
      val ch = byteToChar[bytes[idx].toInt() and 0xFF].toString()
      vocab[ch] ?: 0
    }
    var n = ids.size
    while (n > 1) {
      var bestRank = Int.MAX_VALUE
      var bestIdx = -1
      var bestMerged = -1
      for (j in 0 until n - 1) {
        val rank = ranks[pairKey(ids[j], ids[j + 1])] ?: continue
        if (rank < bestRank) {
          bestRank = rank
          bestIdx = j
        }
      }
      if (bestIdx < 0) break
      val aKey = vocab.entries.firstOrNull { it.value == ids[bestIdx] }?.key
      val bKey = vocab.entries.firstOrNull { it.value == ids[bestIdx + 1] }?.key
      bestMerged = if (aKey != null && bKey != null) (vocab[aKey + bKey] ?: -1) else -1
      if (bestMerged < 0) break
      ids[bestIdx] = bestMerged
      System.arraycopy(ids, bestIdx + 2, ids, bestIdx + 1, n - bestIdx - 2)
      n--
    }
    for (j in 0 until n) out.add(ids[j])
  }
}

/** Minimal NumPy `.npy` int reader for Audio8 pre-encoded voice codec tables. */
internal object Audio8NpyReader {
  class Ints(val shape: IntArray, val data: IntArray)

  fun loadInts(file: File): Ints {
    val bytes = file.readBytes()
    require(bytes.size > 10 && bytes[0] == 0x93.toByte() && String(bytes, 1, 5) == "NUMPY") {
      "Not an .npy file: $file"
    }
    val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val (headerLen, headerStart) =
      if (bytes[6].toInt() == 1) (bb.getShort(8).toInt() and 0xFFFF) to 10
      else bb.getInt(8) to 12
    val header = String(bytes, headerStart, headerLen)
    val descr =
      Regex("'descr':\\s*'([^']+)'").find(header)?.groupValues?.get(1) ?: error("No descr in $file")
    val shape =
      Regex("'shape':\\s*\\(([^)]*)\\)")
        .find(header)!!
        .groupValues[1]
        .split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { it.toInt() }
        .toIntArray()
    val count = shape.fold(1) { a, b -> a * b }
    val off = headerStart + headerLen
    val data = IntArray(count)
    when (descr) {
      "<u2" -> for (i in 0 until count) data[i] = bb.getShort(off + 2 * i).toInt() and 0xFFFF
      "<i2" -> for (i in 0 until count) data[i] = bb.getShort(off + 2 * i).toInt()
      "<i4" -> for (i in 0 until count) data[i] = bb.getInt(off + 4 * i)
      "<i8" -> for (i in 0 until count) data[i] = bb.getLong(off + 8 * i).toInt()
      else -> error("Unsupported .npy dtype $descr in $file")
    }
    return Ints(shape, data)
  }
}

internal class Audio8Voice(val id: String, val transcript: String, val codes: Array<IntArray>) {
  companion object {
    fun load(metaFile: File, codesFile: File, id: String): Audio8Voice {
      val root: JsonObject = JsonParser.parseString(metaFile.readText(Charsets.UTF_8)).asJsonObject
      val text = root.get("reference_text").asString
      val npy = Audio8NpyReader.loadInts(codesFile)
      require(npy.shape.size == 2 && npy.shape[0] == 10) {
        "codes.npy shape ${npy.shape.toList()} expected [10, N]"
      }
      val n = npy.shape[1]
      return Audio8Voice(id, text, Array(10) { q -> IntArray(n) { npy.data[q * n + it] } })
    }
  }
}
