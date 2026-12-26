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

package com.google.ai.edge.gallery.services.tts.magpie

import com.google.gson.JsonParser
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Text frontend and IPA/ByT5/Chars tokenizer matching NVIDIA Magpie-TTS Multilingual 357M
 * (`magpie_tokenizers.json` + NeMo pronunciation dictionaries across 10 languages).
 */
internal class MagpieTextFrontend private constructor(
  private val dir: File,
  private val eosId: Long,
  private val specs: Map<String, TokSpec>,
) {
  private data class TokSpec(
    val offset: Long,
    val kind: String,
    val tokens: List<String>,
    val punctList: Set<String>,
    val locale: String?,
    val graphemeCase: String,
    val graphemePrefix: String,
    val padWithSpace: Boolean,
    val dict: String?,
    val heteronyms: String?,
  )

  private enum class GraphemeCase {
    UPPER,
    LOWER,
    MIXED,
  }

  private val ipaCache = HashMap<String, IpaTokenizer>()

  fun encode(text: String, languageCode: String?): LongArray {
    val tokenizerName = tokenizerForLanguage(languageCode)
    val spec =
      specs[tokenizerName]
        ?: specs["english_phoneme"]
        ?: error("Missing Magpie tokenizer '$tokenizerName'")
    val offset = spec.offset
    val body =
      when (spec.kind) {
        "byt5" -> byt5Ids(text).map { it + offset }
        "chars" -> charsIds(text, spec)
        "ipa" -> ipaCache.getOrPut(tokenizerName) { IpaTokenizer(dir, spec) }.encode(text)
        else -> error("Unsupported Magpie tokenizer kind '${spec.kind}'")
      }
    return LongArray(body.size + 1) { idx -> if (idx < body.size) body[idx] else eosId }
  }

  private fun byt5Ids(text: String): List<Long> {
    val bytes = text.toByteArray(Charsets.UTF_8)
    val out = ArrayList<Long>(bytes.size + 1)
    for (b in bytes) out.add((b.toInt() and 0xFF).toLong() + 3L)
    out.add(1L)
    return out
  }

  private fun charsIds(text: String, spec: TokSpec): List<Long> {
    val map = HashMap<String, Long>(spec.tokens.size)
    for ((i, tok) in spec.tokens.withIndex()) map[tok] = spec.offset + i
    val cs = ArrayList<String>()
    for (cp in anyLocalePreprocess(text).codePoints().toArray()) {
      val s = String(Character.toChars(cp))
      if (cp == ' '.code) {
        if (cs.isNotEmpty() && cs.last() != " ") cs.add(s)
      } else if (s in map || s in spec.punctList) {
        cs.add(s)
      }
    }
    return finish(cs, spec.padWithSpace, map)
  }

  private class IpaTokenizer(dir: File, spec: TokSpec) {
    private val english = spec.locale == "en-US"
    private val gCase =
      when (spec.graphemeCase) {
        "lower" -> GraphemeCase.LOWER
        "mixed" -> GraphemeCase.MIXED
        else -> GraphemeCase.UPPER
      }
    private val prefix = spec.graphemePrefix
    private val dict: Map<String, String>
    private val heteronyms: Set<String>
    private val ids: Map<String, Long>
    private val punct = spec.punctList
    private val padWithSpace = spec.padWithSpace

    init {
      val dictFile = File(dir, File(requireNotNull(spec.dict)).name)
      dict = parseDict(dictFile, gCase)
      heteronyms =
        if (!spec.heteronyms.isNullOrBlank()) {
          val hFile = File(dir, File(spec.heteronyms).name)
          hFile.readLines(Charsets.UTF_8).map { applyCase(it.trimEnd(), gCase) }.toHashSet()
        } else {
          emptySet()
        }
      ids = HashMap<String, Long>(spec.tokens.size).apply {
        for ((i, t) in spec.tokens.withIndex()) put(t, spec.offset + i)
      }
    }

    fun encode(text: String): List<Long> {
      val pre = if (english) englishPreprocess(text) else anyLocalePreprocess(text)
      val g2p = g2p(pre)
      val symbols = g2p.filter { it in ids || it in punct }
      return finish(symbols, padWithSpace, ids)
    }

    private fun g2p(text: String): List<String> {
      val nfc = Normalizer.normalize(text, Normalizer.Form.NFC)
      val pieces = wordTokenize(nfc, english)
      val prons = ArrayList<String>()
      for (piece in pieces) {
        when (piece) {
          is Piece.Unchanged -> {
            for (w in piece.words) prons.add("$prefix$w")
          }
          is Piece.Token -> {
            val (pron, handled) = parseOneWord(piece.text)
            if (!handled && '-' in piece.text) {
              for ((k, sub) in piece.text.split('-').withIndex()) {
                if (k > 0) prons.add("-")
                prons.addAll(parseOneWord(sub).first)
              }
            } else {
              prons.addAll(pron)
            }
          }
        }
      }
      return prons
    }

    private fun withPrefix(word: String): List<String> =
      word.codePoints().toArray().map { cp -> "$prefix${String(Character.toChars(cp))}" }

    private fun lookup(word: String): List<String>? =
      dict[word]?.codePoints()?.toArray()?.map { String(Character.toChars(it)) }

    private fun parseOneWord(rawWord: String): Pair<List<String>, Boolean> {
      val word = applyCase(rawWord, gCase)
      val hasWordOrDigit =
        word.codePoints().anyMatch { cp -> isAnyLocaleWordChar(cp) || Character.isDigit(cp) }
      if (!hasWordOrDigit) {
        return word.codePoints().toArray().map { String(Character.toChars(it)) } to true
      }
      if (word in heteronyms) return withPrefix(word) to true
      if (english) {
        val cpCount = word.codePointCount(0, word.length)
        val upper = word.uppercase(Locale.ROOT)
        val absent = word !in dict && upper !in dict
        if (cpCount > 2 && (word.endsWith("'s") || word.endsWith("'S")) && absent) {
          val base = word.substring(0, word.length - 2)
          baseLookup(base)?.let { (found, pron) ->
            val mut = pron.toMutableList()
            when (found.lastOrNull()) {
              'T', 't' -> mut.add("s")
              'S', 's' -> {
                mut.add("ɪ")
                mut.add("z")
              }
              else -> mut.add("z")
            }
            return mut to true
          }
        }
        if (cpCount > 1 && (word.endsWith('s') || word.endsWith('S')) && absent) {
          val base = word.substring(0, word.length - 1)
          baseLookup(base)?.let { (found, pron) ->
            val mut = pron.toMutableList()
            mut.add(if (found.lastOrNull() == 'T' || found.lastOrNull() == 't') "s" else "z")
            return mut to true
          }
        }
      }
      lookup(word)?.let { return it to true }
      if (gCase == GraphemeCase.MIXED) {
        lookup(word.uppercase(Locale.ROOT))?.let { return it to true }
      }
      return withPrefix(word) to false
    }

    private fun baseLookup(base: String): Pair<String, List<String>>? {
      lookup(base)?.let { return base to it }
      val upper = base.uppercase(Locale.ROOT)
      return lookup(upper)?.let { upper to it }
    }
  }

  private sealed class Piece {
    class Token(val text: String) : Piece()
    class Unchanged(val words: List<String>) : Piece()
  }

  companion object {
    val SUPPORTED_BCP47_LANGUAGES: List<String> =
      listOf(
        "en-US",
        "de-DE",
        "es-ES",
        "fr-FR",
        "it-IT",
        "pt-BR",
        "hi-IN",
        "ar-SA",
        "ko-KR",
        "vi-VN",
      )

    fun load(dir: File): MagpieTextFrontend {
      val jsonText = File(dir, "magpie_tokenizers.json").readText(Charsets.UTF_8)
      return fromJson(dir, jsonText)
    }

    internal fun fromJson(dir: File, jsonText: String): MagpieTextFrontend {
      val root = JsonParser.parseString(jsonText).asJsonObject
      val eosId = root.get("eos_id").asLong
      val tokObj = root.getAsJsonObject("tokenizers")
      val map = LinkedHashMap<String, TokSpec>(tokObj.size())
      for (name in tokObj.keySet()) {
        val t = tokObj.getAsJsonObject(name)
        val tokens = t.getAsJsonArray("tokens")?.map { it.asString }.orEmpty()
        val punct = t.getAsJsonArray("punct_list")?.map { it.asString }?.toHashSet().orEmpty()
        map[name] =
          TokSpec(
            offset = t.get("offset").asLong,
            kind = t.get("kind").asString,
            tokens = tokens,
            punctList = punct,
            locale = t.get("locale")?.takeIf { !it.isJsonNull }?.asString,
            graphemeCase = t.get("grapheme_case")?.takeIf { !it.isJsonNull }?.asString ?: "upper",
            graphemePrefix = t.get("grapheme_prefix")?.takeIf { !it.isJsonNull }?.asString ?: "",
            padWithSpace = t.get("pad_with_space")?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
            dict = t.get("dict")?.takeIf { !it.isJsonNull }?.asString,
            heteronyms = t.get("heteronyms")?.takeIf { !it.isJsonNull }?.asString,
          )
      }
      return MagpieTextFrontend(dir, eosId, map)
    }

    fun tokenizerForLanguage(languageCode: String?): String {
      if (languageCode.isNullOrBlank()) return "english_phoneme"
      val lower = languageCode.trim().replace('_', '-').lowercase(Locale.ROOT)
      val parts = lower.split('-')
      val primary = parts.getOrElse(0) { "" }
      val region = parts.getOrElse(1) { "" }
      return when (primary) {
        "en" -> "english_phoneme"
        "de" -> "german_phoneme"
        "es" -> "spanish_phoneme"
        "pt" -> "portuguese_Brazilian_phoneme"
        "hi" -> "hindi_phoneme"
        "fr" -> "french_chartokenizer"
        "it" -> "italian_chartokenizer"
        "vi" -> "vietnamese_chartokenizer"
        "ko" -> "korean_chartokenizer"
        "ar" ->
          when (region) {
            "ae" -> "arabic_AE_chartokenizer"
            "sa" -> "arabic_SA_chartokenizer"
            else -> "arabic_MSA_chartokenizer"
          }
        else -> "english_phoneme"
      }
    }

    private fun finish(
      symbols: List<String>,
      padWithSpace: Boolean,
      map: Map<String, Long>,
    ): List<Long> {
      val list = symbols.toMutableList()
      while (list.isNotEmpty() && list.last() == " ") list.removeAt(list.lastIndex)
      if (padWithSpace) {
        list.add(0, " ")
        list.add(" ")
      }
      return list.mapNotNull { map[it] }
    }

    private fun englishPreprocess(text: String): String {
      val nfd = Normalizer.normalize(text, Normalizer.Form.NFD)
      val sb = StringBuilder(nfd.length)
      var i = 0
      while (i < nfd.length) {
        val cp = nfd.codePointAt(i)
        i += Character.charCount(cp)
        val type = Character.getType(cp)
        if (
          type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
        ) {
          continue
        }
        when (cp) {
          '\u2019'.code -> sb.append('\'')
          '\u201C'.code, '\u201D'.code -> sb.append('"')
          else -> sb.appendCodePoint(cp)
        }
      }
      return sb.toString()
    }

    private fun anyLocalePreprocess(text: String): String {
      val nfc = Normalizer.normalize(text, Normalizer.Form.NFC)
      return nfc.replace('\u2019', '\'')
    }

    private fun isEnglishWordChar(cp: Int): Boolean =
      (cp in 'A'.code..'Z'.code) || (cp in 'a'.code..'z'.code)

    private fun isAnyLocaleWordChar(cp: Int): Boolean =
      (cp in 'A'.code..'Z'.code) ||
        (cp in 'a'.code..'z'.code) ||
        (cp in 0xC0..0xD6) ||
        (cp in 0xD8..0xF6) ||
        (cp in 0xF8..0xFF) ||
        (cp in 0x900..0x963) ||
        (cp in 0x966..0x97F) ||
        (cp in 0x980..0x9FF) ||
        (cp in 0xB80..0xBFF) ||
        (cp in 0xC00..0xC7F) ||
        (cp in 0xC80..0xCFF) ||
        (cp in 0xA80..0xAFF) ||
        (cp in 0xAC00..0xD7A3) ||
        (cp in 0x1100..0x11FF) ||
        (cp in 0x3130..0x318F)

    private fun isDictLineStart(cp: Int): Boolean =
      cp == '\''.code || isAnyLocaleWordChar(cp)

    private fun applyCase(word: String, gCase: GraphemeCase): String =
      when (gCase) {
        GraphemeCase.UPPER -> word.uppercase(Locale.ROOT)
        GraphemeCase.LOWER -> word.lowercase(Locale.ROOT)
        GraphemeCase.MIXED -> word
      }

    private fun stripVariantSuffix(word: String): String {
      val sb = StringBuilder(word.length)
      var i = 0
      while (i < word.length) {
        if (word[i] == '(') {
          var j = i + 1
          while (j < word.length && word[j] in '0'..'9') j++
          if (j > i + 1 && j < word.length && word[j] == ')') {
            i = j + 1
            continue
          }
        }
        sb.append(word[i++])
      }
      return sb.toString()
    }

    private fun parseDict(file: File, gCase: GraphemeCase): Map<String, String> {
      val order = ArrayList<String>(4096)
      val first = HashMap<String, String>(4096)
      file.bufferedReader(Charsets.UTF_8).useLines { lines ->
        for (rawLine in lines) {
          val line = Normalizer.normalize(rawLine, Normalizer.Form.NFC)
          if (line.isEmpty() || !isDictLineStart(line.codePointAt(0))) continue
          val parts = line.trim().split(Regex("\\s+"))
          if (parts.size < 2) continue
          val word = stripVariantSuffix(parts[0])
          if (word !in first) {
            val pron = buildString { for (i in 1 until parts.size) append(parts[i]) }
            order.add(word)
            first[word] = pron
          }
        }
      }
      val out = HashMap<String, String>(order.size * 2)
      for (word in order) {
        val pron = first[word] ?: continue
        val cased = applyCase(word, gCase)
        if (gCase == GraphemeCase.MIXED) {
          val upper = cased.uppercase(Locale.ROOT)
          if (cased != upper) out[upper] = pron
        }
        out[cased] = pron
      }
      return out
    }

    private fun wordTokenize(text: String, english: Boolean): List<Piece> {
      val cps = text.codePoints().toArray()
      val n = cps.size
      val out = ArrayList<Piece>()
      var i = 0
      fun isW(cp: Int) = if (english) isEnglishWordChar(cp) else isAnyLocaleWordChar(cp)
      while (i < n) {
        val c = cps[i]
        if (isW(c)) {
          var j = i
          var lastWord = i
          while (j < n && (isW(cps[j]) || cps[j] == '-'.code || cps[j] == '\''.code)) {
            if (isW(cps[j])) lastWord = j
            j++
          }
          val word = String(cps, i, lastWord - i + 1)
          out.add(Piece.Token(if (english) word.lowercase(Locale.ROOT) else word))
          i = lastWord + 1
        } else if (c == '|'.code) {
          var close = -1
          for (k in i + 1 until n) {
            if (cps[k] == '|'.code) {
              close = k
              break
            }
          }
          if (close >= 0) {
            val inner = String(cps, i + 1, close - (i + 1))
            out.add(Piece.Unchanged(inner.split(' ')))
            i = close + 1
          } else {
            i++
          }
        } else {
          var j = i
          while (j < n && !isW(cps[j]) && cps[j] != '|'.code) j++
          out.add(Piece.Token(String(cps, i, j - i)))
          i = j
        }
      }
      return out
    }
  }
}
