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

import android.util.Log
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.localeTagToLanguage
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toIsoLanguageCode
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.proto.Language
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import java.util.Locale
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val TAG = "VoxNexusLangMapper"

/** Returns `true` when [model] is one of the VoxNexus-MT ONNX translation models. */
fun isVoxNexusMtModel(model: Model): Boolean =
  model.modelId.contains("voxnexus-mt", ignoreCase = true) ||
    model.name.contains("VoxNexus-MT", ignoreCase = true)

/**
 * Structured request parameters passed via [com.google.ai.edge.gallery.runtime.LlmModelHelper.runInference]'s
 * `extraContext` so translation engines receive clean source text + explicit/auto language metadata
 * instead of needing to reverse-engineer LLM wrapper prompts.
 */
object VoxNexusTranslationContext {
  const val KEY_SOURCE_TEXT = "voxnexus_source_text"
  const val KEY_SOURCE_LANGUAGE = "voxnexus_source_lang"
  const val KEY_TARGET_LANGUAGE = "voxnexus_target_lang"

  fun create(
    sourceText: String,
    targetLanguage: Language,
    sourceLanguage: Language? = null,
    sourceLanguageTag: String? = null,
  ): Map<String, String> = buildMap {
    put(KEY_SOURCE_TEXT, sourceText)
    put(KEY_TARGET_LANGUAGE, targetLanguage.toIsoLanguageCode())
    val resolvedSourceTag =
      sourceLanguageTag?.trim()?.takeIf { it.isNotEmpty() }
        ?: sourceLanguage?.takeIf { it != Language.LANGUAGE_UNSPECIFIED }?.toIsoLanguageCode()
    if (resolvedSourceTag != null) {
      put(KEY_SOURCE_LANGUAGE, resolvedSourceTag)
    }
  }
}

/** Parsed translation request ready for language resolution and chunking. */
internal data class VoxNexusTranslationRequest(
  val sourceText: String,
  val targetFloresCode: String,
  val targetLabel: String,
  val explicitSourceFloresCode: String?,
)

/**
 * Maps Gallery [Language] values, BCP-47 tags, prompt text, and Unicode/ML Kit language detection
 * outputs onto the 33 FLORES-200 tags supported by `VoxNexus-MT-0.6B`.
 */
internal object VoxNexusLanguageMapper {

  /** All 33 FLORES codes supported by `csukuangfj/sherpa-onnx-voxnexus-mt-0.6b-int4` and `-int8`. */
  val SUPPORTED_FLORES_CODES: Set<String> =
    linkedSetOf(
      "arb_Arab",
      "ben_Beng",
      "ces_Latn",
      "deu_Latn",
      "eng_Latn",
      "fra_Latn",
      "guj_Gujr",
      "heb_Hebr",
      "hin_Deva",
      "ind_Latn",
      "ita_Latn",
      "jpn_Jpan",
      "khm_Khmr",
      "kor_Hang",
      "mar_Deva",
      "mya_Mymr",
      "nld_Latn",
      "pes_Arab",
      "pol_Latn",
      "por_Latn",
      "rus_Cyrl",
      "spa_Latn",
      "tam_Taml",
      "tel_Telu",
      "tgl_Latn",
      "tha_Thai",
      "tur_Latn",
      "ukr_Cyrl",
      "urd_Arab",
      "vie_Latn",
      "zho_Hans",
      "zho_Hant",
      "zsm_Latn",
    )

  private val PRIMARY_ISO_TO_FLORES: Map<String, String> =
    mapOf(
      "ar" to "arb_Arab",
      "arb" to "arb_Arab",
      "bn" to "ben_Beng",
      "ben" to "ben_Beng",
      "cs" to "ces_Latn",
      "ces" to "ces_Latn",
      "cze" to "ces_Latn",
      "de" to "deu_Latn",
      "deu" to "deu_Latn",
      "ger" to "deu_Latn",
      "en" to "eng_Latn",
      "eng" to "eng_Latn",
      "fr" to "fra_Latn",
      "fra" to "fra_Latn",
      "fre" to "fra_Latn",
      "gu" to "guj_Gujr",
      "guj" to "guj_Gujr",
      "he" to "heb_Hebr",
      "iw" to "heb_Hebr",
      "heb" to "heb_Hebr",
      "hi" to "hin_Deva",
      "hin" to "hin_Deva",
      "id" to "ind_Latn",
      "in" to "ind_Latn",
      "ind" to "ind_Latn",
      "it" to "ita_Latn",
      "ita" to "ita_Latn",
      "ja" to "jpn_Jpan",
      "jpn" to "jpn_Jpan",
      "km" to "khm_Khmr",
      "khm" to "khm_Khmr",
      "ko" to "kor_Hang",
      "kor" to "kor_Hang",
      "mr" to "mar_Deva",
      "mar" to "mar_Deva",
      "my" to "mya_Mymr",
      "mya" to "mya_Mymr",
      "bur" to "mya_Mymr",
      "nl" to "nld_Latn",
      "nld" to "nld_Latn",
      "dut" to "nld_Latn",
      "fa" to "pes_Arab",
      "pes" to "pes_Arab",
      "fas" to "pes_Arab",
      "per" to "pes_Arab",
      "pl" to "pol_Latn",
      "pol" to "pol_Latn",
      "pt" to "por_Latn",
      "por" to "por_Latn",
      "ru" to "rus_Cyrl",
      "rus" to "rus_Cyrl",
      "es" to "spa_Latn",
      "spa" to "spa_Latn",
      "ta" to "tam_Taml",
      "tam" to "tam_Taml",
      "te" to "tel_Telu",
      "tel" to "tel_Telu",
      "tl" to "tgl_Latn",
      "fil" to "tgl_Latn",
      "tgl" to "tgl_Latn",
      "th" to "tha_Thai",
      "tha" to "tha_Thai",
      "tr" to "tur_Latn",
      "tur" to "tur_Latn",
      "uk" to "ukr_Cyrl",
      "ukr" to "ukr_Cyrl",
      "ur" to "urd_Arab",
      "urd" to "urd_Arab",
      "vi" to "vie_Latn",
      "vie" to "vie_Latn",
      "zh" to "zho_Hans",
      "cmn" to "zho_Hans",
      "zho" to "zho_Hans",
      "yue" to "zho_Hant",
      "ms" to "zsm_Latn",
      "zsm" to "zsm_Latn",
      "msa" to "zsm_Latn",
      "may" to "zsm_Latn",
    )

  private val LANGUAGE_NAME_TO_FLORES: Map<String, String> =
    mapOf(
      "arabic" to "arb_Arab",
      "bengali" to "ben_Beng",
      "bangla" to "ben_Beng",
      "czech" to "ces_Latn",
      "german" to "deu_Latn",
      "english" to "eng_Latn",
      "french" to "fra_Latn",
      "gujarati" to "guj_Gujr",
      "hebrew" to "heb_Hebr",
      "hindi" to "hin_Deva",
      "indonesian" to "ind_Latn",
      "italian" to "ita_Latn",
      "japanese" to "jpn_Jpan",
      "khmer" to "khm_Khmr",
      "korean" to "kor_Hang",
      "marathi" to "mar_Deva",
      "burmese" to "mya_Mymr",
      "myanmar" to "mya_Mymr",
      "dutch" to "nld_Latn",
      "persian" to "pes_Arab",
      "farsi" to "pes_Arab",
      "polish" to "pol_Latn",
      "portuguese" to "por_Latn",
      "russian" to "rus_Cyrl",
      "spanish" to "spa_Latn",
      "tamil" to "tam_Taml",
      "telugu" to "tel_Telu",
      "tagalog" to "tgl_Latn",
      "filipino" to "tgl_Latn",
      "thai" to "tha_Thai",
      "turkish" to "tur_Latn",
      "ukrainian" to "ukr_Cyrl",
      "urdu" to "urd_Arab",
      "vietnamese" to "vie_Latn",
      "chinese" to "zho_Hans",
      "simplified chinese" to "zho_Hans",
      "traditional chinese" to "zho_Hant",
      "mandarin" to "zho_Hans",
      "cantonese" to "zho_Hant",
      "malay" to "zsm_Latn",
    )

  private val SOURCE_TAG_REGEX = Regex("""(?is)<(source_text|utterance)>\s*(.*?)\s*</\1>""")
  private val SPOKEN_SRC_PROMPT_REGEX =
    Regex("""(?is)\bspoken\s+([A-Za-z][A-Za-z\s()-]{1,30}?)\s+text\b""")
  private val SRC_DEST_PROMPT_REGEX =
    Regex(
      """(?is)\bfrom\s+([A-Za-z][A-Za-z\s()-]{1,30}?)\s+into\s+(?:natural(?:,\s*conversational)?\s+)?([A-Za-z][A-Za-z\s()-]{1,30}?)(?:[.,:\n]|\s+translation|$)"""
    )
  private val TARGET_ONLY_PROMPT_REGEX =
    Regex(
      """(?is)\binto\s+(?:natural(?:,\s*conversational)?\s+)?([A-Za-z][A-Za-z\s()-]{1,30}?)(?:\.\s|\s+translation|[.,:\n]|$)"""
    )

  private val SENTENCE_SPLIT_REGEX = Regex("""(?<=[。！？!?.\n])\s*""")

  /** Resolves a proto [Language] enum onto its FLORES-200 tag. */
  fun toFloresCode(language: Language): String? =
    if (language == Language.LANGUAGE_UNSPECIFIED) {
      null
    } else {
      toFloresCode(language.toIsoLanguageCode())
    }

  /** Resolves a FLORES code, BCP-47 tag, ISO-639 code, or English language name to FLORES-200. */
  fun toFloresCode(tagOrName: String?): String? {
    val raw = tagOrName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (raw.equals("auto", ignoreCase = true) || raw.equals("und", ignoreCase = true)) {
      return null
    }
    SUPPORTED_FLORES_CODES.firstOrNull { it.equals(raw, ignoreCase = true) }?.let {
      return it
    }
    val lowered = raw.lowercase(Locale.ROOT)
    LANGUAGE_NAME_TO_FLORES[lowered]?.let {
      return it
    }

    val normalizedTag = lowered.replace('_', '-')
    val subtags = normalizedTag.split('-').filter { it.isNotEmpty() }
    val primary = subtags.firstOrNull() ?: return null
    if (primary == "zh" || primary == "cmn" || primary == "zho") {
      val isTraditional =
        subtags.any { sub -> sub == "hant" || sub == "tw" || sub == "hk" || sub == "mo" }
      return if (isTraditional) "zho_Hant" else "zho_Hans"
    }
    return PRIMARY_ISO_TO_FLORES[primary]
  }

  /** Parses structured `extraContext` first, then falls back cleanly to LLM prompt templates. */
  internal fun extractRequest(
    input: String,
    extraContext: Map<String, String>,
  ): VoxNexusTranslationRequest {
    val ctxSourceText = extraContext[VoxNexusTranslationContext.KEY_SOURCE_TEXT]?.trim()
    val ctxTargetRaw = extraContext[VoxNexusTranslationContext.KEY_TARGET_LANGUAGE]?.trim()
    val ctxSourceRaw = extraContext[VoxNexusTranslationContext.KEY_SOURCE_LANGUAGE]?.trim()

    if (!ctxTargetRaw.isNullOrEmpty()) {
      val targetFlores =
        toFloresCode(ctxTargetRaw)
          ?: throw IllegalArgumentException(
            "VoxNexus-MT-0.6B does not support target language '$ctxTargetRaw'."
          )
      val sourceText = ctxSourceText ?: extractBodyFromPrompt(input)
      return VoxNexusTranslationRequest(
        sourceText = sourceText,
        targetFloresCode = targetFlores,
        targetLabel = ctxTargetRaw,
        explicitSourceFloresCode = toFloresCode(ctxSourceRaw),
      )
    }

    val srcDestMatch = SRC_DEST_PROMPT_REGEX.find(input)
    val explicitSrc =
      srcDestMatch?.let { toFloresCode(it.groupValues[1]) }
        ?: SPOKEN_SRC_PROMPT_REGEX.find(input)?.let { toFloresCode(it.groupValues[1]) }
    val parsedTargetRaw =
      srcDestMatch?.groupValues?.get(2)?.trim()
        ?: TARGET_ONLY_PROMPT_REGEX.find(input)?.groupValues?.get(1)?.trim()
        ?: "en"
    val targetFlores =
      toFloresCode(parsedTargetRaw)
        ?: throw IllegalArgumentException(
          "VoxNexus-MT-0.6B does not support target language '$parsedTargetRaw'."
        )
    return VoxNexusTranslationRequest(
      sourceText = extractBodyFromPrompt(input),
      targetFloresCode = targetFlores,
      targetLabel = parsedTargetRaw,
      explicitSourceFloresCode = explicitSrc,
    )
  }

  private fun extractBodyFromPrompt(input: String): String {
    val tagged = SOURCE_TAG_REGEX.find(input)?.groupValues?.get(2)?.trim()
    if (!tagged.isNullOrEmpty()) return tagged
    return input.trim()
  }

  /**
   * Resolves the FLORES source language tag:
   * 1. Explicit hint when provided (`!= null`).
   * 2. Unambiguous non-Latin script classification (Arabic/Persian/Urdu, CJK/Kana/Hangul,
   *    Cyrillic/Ukrainian, Indic/Southeast Asian/Hebrew scripts).
   * 3. Optional ML Kit `LanguageIdentification` for Latin scripts and finer disambiguation.
   * 4. Deterministic Latin stopword / fallback resolution when ML Kit returns `und` or is absent
   *    (e.g. local JVM unit tests).
   */
  suspend fun resolveSourceFloresCode(
    text: String,
    explicitSourceFlores: String?,
    targetFloresCode: String,
    mlKitIdentifier: suspend (String) -> String? = ::identifyLanguageWithMlKit,
  ): String {
    if (!explicitSourceFlores.isNullOrBlank()) {
      return explicitSourceFlores
    }

    val scriptHint = detectFloresByScript(text)
    if (scriptHint != null && scriptHint != "zho_Hans") {
      // Non-CJK scripts other than Arabic-Persian-Urdu / Cyrillic already map 1:1 or are refined
      // immediately below, while CJK / Arabic / Cyrillic still allow ML Kit refinement when helpful.
      if (scriptHint !in AMBIGUOUS_NON_LATIN_SCRIPTS) {
        return scriptHint
      }
    }

    val mlKitTag = runCatching { mlKitIdentifier(text) }.getOrNull()
    val mlKitFlores = toFloresCode(mlKitTag)
    if (mlKitFlores != null) {
      if (mlKitFlores == "zho_Hans" && containsTraditionalHeavyHint(text)) {
        return "zho_Hant"
      }
      return mlKitFlores
    }

    if (scriptHint != null) {
      return scriptHint
    }

    // Latin stopword fallback reuses LiveTranslateLanguageHelper's deterministic scoring across the
    // most common Latin languages before defaulting cleanly.
    val stopwordLang = detectLatinStopwordFlores(text)
    if (stopwordLang != null) {
      return stopwordLang
    }

    return if (targetFloresCode == "eng_Latn") {
      localeTagToLanguage(Locale.getDefault().toLanguageTag())
        ?.takeIf { it != Language.LANGUAGE_ENGLISH }
        ?.let(::toFloresCode)
        ?: "eng_Latn"
    } else {
      "eng_Latn"
    }
  }

  private suspend fun identifyLanguageWithMlKit(text: String): String? {
    val sample = text.trim().take(500)
    if (sample.length < 2) return null
    return suspendCancellableCoroutine { cont ->
      val client =
        LanguageIdentification.getClient(
          LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.30f).build()
        )
      client
        .identifyLanguage(sample)
        .addOnSuccessListener { tag ->
          runCatching { client.close() }
          if (cont.isActive) {
            val cleaned = tag?.takeIf { !it.equals("und", ignoreCase = true) }
            cont.resume(cleaned)
          }
        }
        .addOnFailureListener { err ->
          safeLogD("ML Kit language ID unavailable/failed: ${err.message}")
          runCatching { client.close() }
          if (cont.isActive) cont.resume(null)
        }
    }
  }

  private fun safeLogD(message: String) {
    runCatching { Log.d(TAG, message) }
  }

  /** Fast pure-Kotlin script classifier for unambiguous non-Latin scripts + Cyrillic/Arabic hints. */
  internal fun detectFloresByScript(text: String): String? {
    var han = 0
    var kana = 0
    var hangul = 0
    var devanagari = 0
    var bengali = 0
    var gujarati = 0
    var tamil = 0
    var telugu = 0
    var thai = 0
    var khmer = 0
    var myanmar = 0
    var hebrew = 0
    var arabic = 0
    var persianSpecific = 0
    var urduSpecific = 0
    var cyrillic = 0
    var ukrainianSpecific = 0

    for (ch in text) {
      when {
        ch in '\u3040'..'\u30FF' || ch in '\u31F0'..'\u31FF' -> kana++
        ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF' -> hangul++
        ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' -> han++
        ch in '\u0900'..'\u097F' -> devanagari++
        ch in '\u0980'..'\u09FF' -> bengali++
        ch in '\u0A80'..'\u0AFF' -> gujarati++
        ch in '\u0B80'..'\u0BFF' -> tamil++
        ch in '\u0C00'..'\u0C7F' -> telugu++
        ch in '\u0E00'..'\u0E7F' -> thai++
        ch in '\u1780'..'\u17FF' -> khmer++
        ch in '\u1000'..'\u109F' -> myanmar++
        ch in '\u0590'..'\u05FF' -> hebrew++
        ch in '\u0600'..'\u06FF' || ch in '\u0750'..'\u077F' -> {
          arabic++
          if (ch == '\u067E' || ch == '\u0686' || ch == '\u0698' || ch == '\u06AF' || ch == '\u06CC' || ch == '\u06A9') {
            persianSpecific++
          }
          if (ch == '\u0679' || ch == '\u0688' || ch == '\u0691' || ch == '\u06BA' || ch == '\u06D2' || ch == '\u06C1') {
            urduSpecific++
          }
        }
        ch in '\u0400'..'\u04FF' -> {
          cyrillic++
          if (ch == 'і' || ch == 'ї' || ch == 'є' || ch == 'ґ' || ch == 'І' || ch == 'Ї' || ch == 'Є' || ch == 'Ґ') {
            ukrainianSpecific++
          }
        }
      }
    }

    return when {
      hangul > 0 && hangul >= kana -> "kor_Hang"
      kana > 0 -> "jpn_Jpan"
      han > 0 -> "zho_Hans"
      thai > 0 -> "tha_Thai"
      khmer > 0 -> "khm_Khmr"
      myanmar > 0 -> "mya_Mymr"
      bengali > 0 -> "ben_Beng"
      gujarati > 0 -> "guj_Gujr"
      tamil > 0 -> "tam_Taml"
      telugu > 0 -> "tel_Telu"
      devanagari > 0 -> "hin_Deva"
      hebrew > 0 -> "heb_Hebr"
      arabic > 0 ->
        when {
          urduSpecific > 0 -> "urd_Arab"
          persianSpecific > 0 -> "pes_Arab"
          else -> "arb_Arab"
        }
      cyrillic > 0 -> if (ukrainianSpecific > 0) "ukr_Cyrl" else "rus_Cyrl"
      else -> null
    }
  }

  private fun containsTraditionalHeavyHint(text: String): Boolean {
    for (ch in text) {
      if (ch in TRADITIONAL_CHINESE_SAMPLE_CHARS) return true
    }
    return false
  }

  private fun detectLatinStopwordFlores(text: String): String? {
    val candidates =
      listOf(
        Language.LANGUAGE_ENGLISH,
        Language.LANGUAGE_FRENCH,
        Language.LANGUAGE_SPANISH,
        Language.LANGUAGE_GERMAN,
        Language.LANGUAGE_ITALIAN,
        Language.LANGUAGE_PORTUGUESE,
        Language.LANGUAGE_VIETNAMESE,
      )
    var bestLang: Language? = null
    var bestHits = 0
    for (lang in candidates) {
      val hits =
        LiveTranslateLanguageHelper.scoreLanguageMatch(
          text = text,
          language = lang,
        )
      if (hits > bestHits) {
        bestHits = hits
        bestLang = lang
      }
    }
    return if (bestHits >= 1) bestLang?.let(::toFloresCode) else null
  }

  /**
   * Splits [text] along paragraph -> sentence -> whitespace boundaries so every chunk stays under
   * [maxBodyTokens] encoded tokens (safely within VoxNexus's `cache_capacity = 512` window).
   */
  internal fun splitTextForTokenBudget(
    text: String,
    tokenCounter: (String) -> Int,
    maxBodyTokens: Int = DEFAULT_MAX_CHUNK_TOKENS,
  ): List<String> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()
    if (tokenCounter(trimmed) <= maxBodyTokens) return listOf(trimmed)

    val out = mutableListOf<String>()
    val current = StringBuilder()

    fun flushCurrent() {
      val piece = current.toString().trim()
      if (piece.isNotEmpty()) out.add(piece)
      current.setLength(0)
    }

    val sentences = SENTENCE_SPLIT_REGEX.split(trimmed).filter { it.isNotBlank() }
    for (sentence in sentences) {
      val cleanSentence = sentence.trim()
      if (tokenCounter(cleanSentence) > maxBodyTokens) {
        flushCurrent()
        appendOversizedUnit(cleanSentence, tokenCounter, maxBodyTokens, out)
        continue
      }
      val candidate =
        if (current.isEmpty()) cleanSentence else "${current}\n$cleanSentence"
      if (tokenCounter(candidate) <= maxBodyTokens) {
        if (current.isNotEmpty()) current.append(' ')
        current.append(cleanSentence)
      } else {
        flushCurrent()
        current.append(cleanSentence)
      }
    }
    flushCurrent()
    return out
  }

  private fun appendOversizedUnit(
    unit: String,
    tokenCounter: (String) -> Int,
    maxBodyTokens: Int,
    out: MutableList<String>,
  ) {
    val words = unit.split(Regex("""\s+""")).filter { it.isNotEmpty() }
    if (words.size > 1) {
      val sb = StringBuilder()
      for (word in words) {
        val candidate = if (sb.isEmpty()) word else "$sb $word"
        if (tokenCounter(candidate) <= maxBodyTokens) {
          if (sb.isNotEmpty()) sb.append(' ')
          sb.append(word)
        } else {
          if (sb.isNotEmpty()) {
            out.add(sb.toString())
            sb.setLength(0)
          }
          if (tokenCounter(word) <= maxBodyTokens) {
            sb.append(word)
          } else {
            splitByCharacters(word, tokenCounter, maxBodyTokens, out)
          }
        }
      }
      if (sb.isNotEmpty()) out.add(sb.toString())
    } else {
      splitByCharacters(unit, tokenCounter, maxBodyTokens, out)
    }
  }

  private fun splitByCharacters(
    text: String,
    tokenCounter: (String) -> Int,
    maxBodyTokens: Int,
    out: MutableList<String>,
  ) {
    var start = 0
    while (start < text.length) {
      var low = 1
      var high = text.length - start
      var best = 1
      while (low <= high) {
        val mid = (low + high) ushr 1
        val sub = text.substring(start, start + mid)
        if (tokenCounter(sub) <= maxBodyTokens) {
          best = mid
          low = mid + 1
        } else {
          high = mid - 1
        }
      }
      out.add(text.substring(start, start + best))
      start += best
    }
  }

  private const val DEFAULT_MAX_CHUNK_TOKENS = 280
  private val AMBIGUOUS_NON_LATIN_SCRIPTS = setOf("arb_Arab", "rus_Cyrl", "zho_Hans", "hin_Deva")
  private val TRADITIONAL_CHINESE_SAMPLE_CHARS =
    setOf('體', '國', '語', '繁', '學', '說', '這', '個', '們', '為', '與', '東', '車', '書', '時', '會')

  /** Human-readable English display name for validation errors when [Language.toEnglishName] isn't applicable. */
  internal fun displayNameForFlores(floresCode: String): String =
    when (floresCode) {
      "zho_Hans" -> "Chinese (Simplified)"
      "zho_Hant" -> "Chinese (Traditional)"
      else -> floresCode
    }
}
