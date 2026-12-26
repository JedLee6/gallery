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

package com.google.ai.edge.gallery.services.tts.chatterbox

import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.File
import java.util.Locale

/**
 * Text normalizer and BPE tokenizer matching `onnx-community/chatterbox-multilingual-ONNX`
 * (`tokenizer.json` + `Cangjie5_TC.json` + Korean Hangul Jamo decomposition across 23 languages).
 */
internal class ChatterboxTextTokenizer private constructor(
  private val vocab: Map<String, Long>,
  private val idToToken: Map<Long, String>,
  private val mergeRanks: Map<Long, Int>,
  private val nonNormalizedAdded: List<Pair<String, Long>>,
  private val spaceId: Long,
  private val unkId: Long,
  private val cangjieMap: Map<Char, String>,
) {

  data class EncodedPrompt(val inputIds: LongArray, val positionIds: LongArray)

  fun encodePrompt(text: String, languageCode: String?): EncodedPrompt? {
    val lang = resolveLanguageCode(languageCode)
    var processed = text.trim()
    if (processed.isEmpty()) return null

    if (lang == "zh" && cangjieMap.isNotEmpty()) {
      processed = applyCangjie(processed)
    } else if (lang == "ko") {
      processed = decomposeHangulJamo(processed)
    }

    val tagged = "[$lang]$processed"
    val body = encodeSequence(tagged)
    if (body.isEmpty()) return null

    val full = LongArray(body.size + 5)
    full[0] = EXAGGERATION_TOKEN_ID
    full[1] = BOS_TOKEN_ID
    for (i in body.indices) full[i + 2] = body[i]
    full[body.size + 2] = EOS_TOKEN_ID
    full[body.size + 3] = START_SPEECH_TOKEN
    full[body.size + 4] = START_SPEECH_TOKEN

    val pos = LongArray(full.size) { idx ->
      if (full[idx] >= START_SPEECH_TOKEN) 0L else idx.toLong() - 1L
    }
    return EncodedPrompt(full, pos)
  }

  private fun applyCangjie(text: String): String {
    val sb = StringBuilder(text.length * 2)
    for (ch in text) {
      val code = cangjieMap[ch]
      if (code != null) {
        for (c in code) sb.append("[cj_").append(c).append(']')
        sb.append("[cj_.]")
      } else {
        sb.append(ch)
      }
    }
    return sb.toString()
  }

  private fun encodeSequence(text: String): LongArray {
    val out = ArrayList<Long>(text.length)
    var pos = 0
    var i = 0
    while (i < text.length) {
      var hit: Pair<String, Long>? = null
      for (entry in nonNormalizedAdded) {
        if (text.startsWith(entry.first, i)) {
          hit = entry
          break
        }
      }
      if (hit != null) {
        if (i > pos) encodeNormalizedSegment(text.substring(pos, i), out)
        out.add(hit.second)
        i += hit.first.length
        pos = i
      } else {
        i++
      }
    }
    if (pos < text.length) encodeNormalizedSegment(text.substring(pos), out)
    return out.toLongArray()
  }

  private fun encodeNormalizedSegment(raw: String, out: ArrayList<Long>) {
    // Match normalizer: Replace(" " -> "[SPACE]")
    val replaced = raw.replace(" ", "[SPACE]")
    var pos = 0
    var idx = replaced.indexOf("[SPACE]", pos)
    while (idx >= 0) {
      if (idx > pos) encodePreTokenized(replaced.substring(pos, idx), out)
      out.add(spaceId)
      pos = idx + 7
      idx = replaced.indexOf("[SPACE]", pos)
    }
    if (pos < replaced.length) encodePreTokenized(replaced.substring(pos), out)
  }

  private fun encodePreTokenized(segment: String, out: ArrayList<Long>) {
    for (match in WHITESPACE_PRETOKENIZER.findAll(segment)) {
      bpeWord(match.value, out)
    }
  }

  private fun bpeWord(word: String, out: ArrayList<Long>) {
    if (word.isEmpty()) return
    vocab[word]?.let {
      out.add(it)
      return
    }
    val ids = LongArray(word.length) { i -> vocab[word[i].toString()] ?: unkId }
    var n = ids.size
    while (n > 1) {
      var bestRank = Int.MAX_VALUE
      var bestIdx = -1
      var bestMerged = -1L
      for (j in 0 until n - 1) {
        val rank = mergeRanks[pairKey(ids[j], ids[j + 1])] ?: continue
        if (rank < bestRank) {
          val aStr = idToToken[ids[j]] ?: continue
          val bStr = idToToken[ids[j + 1]] ?: continue
          val merged = vocab[aStr + bStr] ?: continue
          bestRank = rank
          bestIdx = j
          bestMerged = merged
        }
      }
      if (bestIdx < 0) break
      ids[bestIdx] = bestMerged
      System.arraycopy(ids, bestIdx + 2, ids, bestIdx + 1, n - bestIdx - 2)
      n--
    }
    for (j in 0 until n) out.add(ids[j])
  }

  companion object {
    const val START_SPEECH_TOKEN = 6561L
    const val STOP_SPEECH_TOKEN = 6562L
    private const val EXAGGERATION_TOKEN_ID = 6563L
    private const val BOS_TOKEN_ID = 255L
    private const val EOS_TOKEN_ID = 0L

    private val WHITESPACE_PRETOKENIZER = Regex("\\w+|[^\\w\\s]+")

    val SUPPORTED_LANGUAGE_CODES: Set<String> =
      setOf(
        "ar",
        "da",
        "de",
        "el",
        "en",
        "es",
        "fi",
        "fr",
        "he",
        "hi",
        "it",
        "ja",
        "ko",
        "ms",
        "nl",
        "no",
        "pl",
        "pt",
        "ru",
        "sv",
        "sw",
        "tr",
        "zh",
      )

    val SUPPORTED_BCP47_LANGUAGES: List<String> =
      listOf(
        "en-US",
        "zh-CN",
        "ja-JP",
        "ko-KR",
        "de-DE",
        "fr-FR",
        "es-ES",
        "it-IT",
        "pt-PT",
        "ru-RU",
        "ar-SA",
        "hi-IN",
        "nl-NL",
        "pl-PL",
        "tr-TR",
        "sv-SE",
        "da-DK",
        "fi-FI",
        "nb-NO",
        "el-GR",
        "he-IL",
        "ms-MY",
        "sw-KE",
      )

    fun resolveLanguageCode(languageCode: String?): String {
      if (languageCode.isNullOrBlank()) return "en"
      val primary = languageCode.trim().replace('_', '-').lowercase(Locale.ROOT).substringBefore('-')
      return when (primary) {
        "nb", "nn" -> "no"
        "iw" -> "he"
        "yue" -> "zh"
        in SUPPORTED_LANGUAGE_CODES -> primary
        else -> "en"
      }
    }

    internal fun decomposeHangulJamo(text: String): String {
      val sb = StringBuilder(text.length * 3)
      for (ch in text) {
        if (ch in '\uAC00'..'\uD7A3') {
          val base = ch.code - 0xAC00
          val initial = (0x1100 + base / (21 * 28)).toChar()
          val medial = (0x1161 + (base % (21 * 28)) / 28).toChar()
          val finalIdx = base % 28
          sb.append(initial).append(medial)
          if (finalIdx > 0) sb.append((0x11A7 + finalIdx).toChar())
        } else {
          sb.append(ch)
        }
      }
      return sb.toString()
    }

    private fun pairKey(a: Long, b: Long): Long = (a shl 32) or (b and 0xFFFFFFFFL)

    fun load(dir: File): ChatterboxTextTokenizer {
      val tokFile = File(dir, "tokenizer.json")
      val cangjieFile = File(dir, "Cangjie5_TC.json")
      val cangjie =
        if (cangjieFile.isFile) parseCangjie(cangjieFile.readText(Charsets.UTF_8)) else emptyMap()
      return loadFromJson(tokFile.readText(Charsets.UTF_8), cangjie)
    }

    internal fun parseCangjie(jsonText: String): Map<Char, String> {
      val arr = JsonParser.parseString(jsonText).asJsonArray
      val map = HashMap<Char, String>(arr.size())
      val seenCodes = HashMap<String, Int>(arr.size())
      for (elem in arr) {
        val parts = elem.asString.split('\t')
        if (parts.size >= 2 && parts[0].length == 1) {
          val glyph = parts[0][0]
          val code = parts[1]
          val idx = seenCodes.getOrDefault(code, 0)
          seenCodes[code] = idx + 1
          map[glyph] = if (idx > 0) "$code$idx" else code
        }
      }
      return map
    }

    internal fun loadFromJson(
      tokenizerJson: String,
      cangjie: Map<Char, String> = emptyMap(),
    ): ChatterboxTextTokenizer {
      val vocab = HashMap<String, Long>(4096)
      val idToToken = HashMap<Long, String>(4096)
      val nonNormAdded = ArrayList<Pair<String, Long>>(128)
      val rawMerges = ArrayList<Pair<String, String>>(512)
      var spaceId = 2L
      var unkToken = "[UNK]"

      JsonReader(tokenizerJson.reader()).use { r ->
        r.beginObject()
        while (r.hasNext()) {
          when (r.nextName()) {
            "added_tokens" -> {
              r.beginArray()
              while (r.hasNext()) {
                var id = -1L
                var content: String? = null
                var normalized = false
                r.beginObject()
                while (r.hasNext()) {
                  when (r.nextName()) {
                    "id" -> id = r.nextLong()
                    "content" -> content = r.nextString()
                    "normalized" -> normalized = r.nextBoolean()
                    else -> r.skipValue()
                  }
                }
                r.endObject()
                if (content != null && id >= 0L) {
                  vocab[content] = id
                  idToToken[id] = content
                  if (content == "[SPACE]") spaceId = id
                  if (!normalized) nonNormAdded.add(content to id)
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
                      val k = r.nextName()
                      val id = r.nextLong()
                      vocab.putIfAbsent(k, id)
                      idToToken.putIfAbsent(id, k)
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
                        rawMerges.add(a to b)
                      } else {
                        val line = r.nextString()
                        val sp = line.indexOf(' ')
                        if (sp > 0) {
                          rawMerges.add(line.substring(0, sp) to line.substring(sp + 1))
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
      val mergeRanks = HashMap<Long, Int>(rawMerges.size)
      for ((rank, m) in rawMerges.withIndex()) {
        val a = vocab[m.first] ?: continue
        val b = vocab[m.second] ?: continue
        mergeRanks.putIfAbsent(pairKey(a, b), rank)
      }
      val unkId = vocab[unkToken] ?: 1L
      return ChatterboxTextTokenizer(
        vocab = vocab,
        idToToken = idToToken,
        mergeRanks = mergeRanks,
        nonNormalizedAdded = nonNormAdded,
        spaceId = spaceId,
        unkId = unkId,
        cangjieMap = cangjie,
      )
    }
  }
}
