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

package com.google.ai.edge.gallery.services.tts

import java.io.File
import java.text.Normalizer
import org.json.JSONObject

/**
 * Character-level normalizer + WordLevel tokenizer matching `onnx-community/Supertonic-TTS-ONNX`
 * `tokenizer.json`.
 */
internal class SupertonicTextTokenizer private constructor(
  private val vocab: Map<String, Long>,
  private val unkId: Long,
) {
  /** Tokenizes [text] into `input_ids` for `text_encoder.onnx`. */
  fun encode(text: String): LongArray {
    val nfkd = Normalizer.normalize(text, Normalizer.Form.NFKD)
    val collapsed = MULTI_SPACE_REGEX.replace(nfkd, " ")
    val dashed = DASH_REGEX.replace(collapsed, "-")
    val cleaned = ALLOWED_CHAR_FILTER_REGEX.replace(dashed, "").trim()
    if (cleaned.isEmpty()) return LongArray(0)
    // Ensure terminal punctuation so short clauses don't get clipped by duration prediction.
    val withTerminal =
      if (cleaned.last() in TERMINAL_PUNCT) cleaned else "$cleaned."
    val ids = LongArray(withTerminal.length)
    for (i in withTerminal.indices) {
      val key = withTerminal[i].toString()
      ids[i] = vocab[key] ?: unkId
    }
    return ids
  }

  companion object {
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val DASH_REGEX = Regex("[\u2013\u2014]")
    private val ALLOWED_CHAR_FILTER_REGEX = Regex("[^ -\"$-.0-;?A-Za-z£\u0301]")
    private val TERMINAL_PUNCT = setOf('.', '!', '?', ';', ':')

    private val DEFAULT_VOCAB: Map<String, Long> = buildMap {
      val tokens =
        listOf(
          " ", "!", "\"", "$", "%", "&", "'", "(", ")", "*", "+", ",", "-", ".",
          "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", ":", ";", "?",
          "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M",
          "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X", "Y", "Z",
          "a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k", "l", "m",
          "n", "o", "p", "q", "r", "s", "t", "u", "v", "w", "x", "y", "z",
          "£", "\u0301",
        )
      for ((idx, token) in tokens.withIndex()) {
        put(token, idx.toLong())
      }
    }

    fun load(tokenizerFile: File?): SupertonicTextTokenizer {
      if (tokenizerFile == null || !tokenizerFile.isFile) {
        return SupertonicTextTokenizer(DEFAULT_VOCAB, DEFAULT_VOCAB["\u0301"] ?: 80L)
      }
      return runCatching {
        val root = JSONObject(tokenizerFile.readText(Charsets.UTF_8))
        val model = root.getJSONObject("model")
        val vocabObj = model.getJSONObject("vocab")
        val map = LinkedHashMap<String, Long>(vocabObj.length())
        val keys = vocabObj.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          map[k] = vocabObj.getLong(k)
        }
        val unkToken = model.optString("unk_token", "\u0301")
        val unkId = map[unkToken] ?: 80L
        SupertonicTextTokenizer(map, unkId)
      }.getOrElse {
        SupertonicTextTokenizer(DEFAULT_VOCAB, DEFAULT_VOCAB["\u0301"] ?: 80L)
      }
    }
  }
}
