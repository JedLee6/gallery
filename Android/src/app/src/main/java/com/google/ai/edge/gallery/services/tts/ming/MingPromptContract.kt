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

package com.google.ai.edge.gallery.services.tts.ming

import java.util.Locale

/** Ming-3.0-tts-0.5B prompt contract with BCP-47 language normalization. */
internal object MingPromptContract {
  const val DEFAULT_TTS_PROMPT = "Please generate speech based on the following description.\n"

  private val LANG_NAMES =
    mapOf(
      "zh" to "Chinese",
      "zh-cn" to "Chinese",
      "chinese" to "Chinese",
      "en" to "English",
      "english" to "English",
      "ja" to "Japanese",
      "japanese" to "Japanese",
      "ko" to "Korean",
      "korean" to "Korean",
      "de" to "German",
      "german" to "German",
      "fr" to "French",
      "french" to "French",
      "es" to "Spanish",
      "spanish" to "Spanish",
      "yue" to "Chinese",
      "zh-yue" to "Chinese",
      "cantonese" to "Chinese",
    )

  private fun normalizeKey(languageId: String): String =
    languageId.trim().lowercase(Locale.ROOT).replace('_', '-')

  fun resolveLanguageName(languageId: String?): String? {
    if (languageId.isNullOrBlank()) return null
    val normalized = normalizeKey(languageId)
    return LANG_NAMES[normalized]
      ?: LANG_NAMES[normalized.substringBefore('-')]
      ?: languageId.trim()
  }

  fun ttsPrompt(languageId: String?): String {
    val langName = resolveLanguageName(languageId) ?: return DEFAULT_TTS_PROMPT
    return DEFAULT_TTS_PROMPT + "Target language: $langName.\n"
  }

  fun preserveMultilingualText(languageId: String?): Boolean {
    if (languageId.isNullOrBlank()) return false
    val primary = normalizeKey(languageId).substringBefore('-')
    return primary !in setOf("zh", "chinese", "en", "english")
  }

  fun ipInstruction(ip: String): String =
    "{\"audio_sequence\": [{\"序号\": 1, \"说话人\": \"speaker_1\", \"方言\": null, " +
      "\"风格\": null, \"语速\": null, \"基频\": null, \"音量\": null, \"情感\": null, " +
      "\"BGM\": {\"Genre\": null, \"Mood\": null, \"Instrument\": null, \"Theme\": null, " +
      "\"ENV\": null, \"SNR\": null}, \"IP\": ${jsonString(ip)}}]}"

  private fun jsonString(s: String): String {
    val sb = StringBuilder("\"")
    for (ch in s) {
      when {
        ch == '"' -> sb.append("\\\"")
        ch == '\\' -> sb.append("\\\\")
        ch == '\n' -> sb.append("\\n")
        ch == '\r' -> sb.append("\\r")
        ch == '\t' -> sb.append("\\t")
        ch == '\b' -> sb.append("\\b")
        ch == '\u000c' -> sb.append("\\f")
        ch < ' ' -> sb.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
        else -> sb.append(ch)
      }
    }
    return sb.append('"').toString()
  }

  class Ids(val ids: IntArray, val speakerPositions: IntArray)

  fun buildInputIds(
    tok: MingQwenTokenizer,
    prompt: String,
    text: String,
    instruction: String?,
  ): Ids {
    val out = MingIntList(256)
    fun enc(s: String) = out.addAll(tok.encode(s))
    enc("<|im_start|>system\nYou are a helpful assistant.<|im_end|>\n")
    enc("<|im_start|>user\n")
    enc(prompt)
    enc("  speaker_1:")
    enc("<|vision_start|>")
    enc("<|vision_pad|>")
    enc("<|vision_end|>\n")
    val bgm = listOf("Genre: ", "Mood: ", "Instrument: ", "Theme: ", "Duration: ")
    if (!bgm.all { text.contains(it) }) enc(" Text input:\n")
    enc(text)
    enc("<|im_end|>\n")
    enc("<|im_start|>assistant\n")
    if (instruction != null) {
      enc(instruction)
      enc("<|im_end|>")
    }
    enc("<audio>")
    val ids = out.toArray()
    val start = tok.tokenId("<|vision_start|>")
    val spk = MingIntList()
    for (i in ids.indices) if (ids[i] == start) spk.add(i + 1)
    check(spk.size == 1) { "Expected 1 speaker slot, found ${spk.size}" }
    return Ids(ids, spk.toArray())
  }
}
