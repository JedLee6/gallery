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

import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.localeTagToLanguage
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toEnglishName
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toIsoLanguageCode
import com.google.ai.edge.gallery.proto.Language
import java.util.Locale

/**
 * Result of resolving the spoken source language & target translation language for an utterance.
 */
data class ResolvedTranslationDirection(
  val sourceLanguage: Language,
  val targetLanguage: Language,
  val speakerSide: LiveTranslateSpeakerSide,
)

/**
 * Deterministic, zero-dependency bilingual language detector and strict translation prompt/output
 * formatter for Live Translate Conversation mode.
 */
object LiveTranslateLanguageHelper {

  /** Acoustic confidence at or above which ASR audio language ID routes immediately. */
  const val ACOUSTIC_HIGH_CONFIDENCE_THRESHOLD = 0.65f

  /** Acoustic confidence threshold below which strong opposing script beats acoustic tag. */
  private const val ACOUSTIC_SCRIPT_OVERRIDE_MAX_CONFIDENCE = 0.85f

  /** Minimum ML Kit candidate confidence considered reliable when filtered to the active pair. */
  const val MLKIT_MIN_CONFIDENCE_THRESHOLD = 0.25f

  /** Minimum margin between the two chosen languages for ML Kit candidate routing. */
  private const val MLKIT_MIN_MARGIN_THRESHOLD = 0.10f

  /** Confidence above which ML Kit overrides borderline acoustic LID or carries over. */
  private const val MLKIT_STRONG_OVERRIDE_CONFIDENCE = 0.45f
  private const val MLKIT_STRONG_OVERRIDE_MARGIN = 0.20f

  /** Minimum confidence to translate a typed 3rd language outside `{theirLanguage, yourLanguage}`. */
  private const val TYPED_THIRD_LANGUAGE_MIN_CONFIDENCE = 0.55f
  private const val TYPED_THIRD_LANGUAGE_PAIR_MAX_CONFIDENCE = 0.20f

  /** Threshold passed to ML Kit [LanguageIdentificationOptions] so pair filtering sees candidates. */
  const val MLKIT_CLIENT_THRESHOLD = 0.15f

  private val WORD_SPLIT_REGEX = Regex("""[^\p{L}\p{N}'\u2019]+""")
  private val ELISION_PREFIX_REGEX = Regex("""(?i)^(?:j|m|t|s|l|d|n|c|qu)['\u2019]""")
  private val OUTPUT_TAG_REGEX =
    Regex("""(?is)</?(?:translation|translated_text|source_text|output|lang)(?:\s+[^>]*)?>""")
  private val SURROUNDING_PAIR_QUOTES =
    listOf('"' to '"', '\u201C' to '\u201D', '\u201E' to '\u201C', '«' to '»', '「' to '」')

  private val LATIN_STOPWORDS: Map<String, Set<String>> =
    mapOf(
      "en" to
        setOf(
          "i", "i'm", "you", "you're", "we", "they", "he", "she", "it", "it's", "my", "your", "our",
          "their", "the", "is", "are", "am", "was", "were", "be", "have", "has", "had", "do",
          "does", "did", "can", "could", "would", "should", "will", "this", "that", "these",
          "those", "and", "with", "for", "from", "to", "of", "hello", "hi", "hey", "nice", "meet",
          "years", "old", "what", "when", "where", "who", "how", "why", "please", "thanks", "thank",
          "sorry", "yes", "name",
        ),
      "de" to
        setOf(
          "ich", "du", "er", "sie", "es", "wir", "ihr", "ihnen", "mich", "mir", "dich", "dir",
          "sich", "mein", "meine", "meinen", "dein", "deine", "bin", "bist", "ist", "sind", "seid",
          "habe", "hast", "hat", "haben", "habt", "werden", "wird", "und", "oder", "aber", "mit",
          "für", "auf", "von", "zu", "zum", "zur", "bei", "nach", "wie", "geht", "hallo", "guten",
          "morgen", "tag", "abend", "danke", "bitte", "ja", "nein", "nicht", "kein", "keine",
          "ein", "eine", "einen", "einem", "der", "die", "das", "den", "dem", "des", "jahre",
          "jahren", "alt", "schön", "kennenzulernen", "heiße", "erfahrung",
        ),
      "fr" to
        setOf(
          "je", "tu", "il", "elle", "nous", "vous", "ils", "elles", "mon", "ma", "mes", "ton",
          "ta", "tes", "suis", "es", "est", "sommes", "êtes", "sont", "ai", "as", "avez", "ont",
          "et", "ou", "mais", "avec", "pour", "dans", "sur", "sous", "chez", "par", "de", "du",
          "des", "le", "la", "les", "un", "une", "bonjour", "salut", "bonsoir", "merci",
          "enchanté", "enchantée", "oui", "non", "pas", "ne", "que", "qui", "quoi", "comment",
          "ans", "nom", "appelle",
        ),
      "es" to
        setOf(
          "yo", "tú", "él", "ella", "nosotros", "ustedes", "ellos", "mi", "mis", "tu", "tus",
          "soy", "eres", "somos", "son", "estoy", "estás", "está", "estamos", "están", "tengo",
          "tienes", "tiene", "y", "o", "pero", "con", "para", "por", "en", "sobre", "el", "la",
          "los", "las", "un", "una", "unos", "unas", "hola", "buenos", "días", "tardes", "noches",
          "gracias", "favor", "sí", "cómo", "qué", "dónde", "cuándo", "años", "llamo", "nombre",
          "mucho", "gusto",
        ),
      "it" to
        setOf(
          "io", "tu", "lui", "lei", "noi", "voi", "loro", "mio", "mia", "tuo", "tua", "sono",
          "sei", "è", "siamo", "siete", "ho", "hai", "ha", "abbiamo", "hanno", "e", "o", "ma",
          "con", "per", "di", "da", "il", "lo", "la", "gli", "le", "un", "una", "ciao",
          "buongiorno", "buonasera", "grazie", "prego", "sì", "come", "dove", "quando", "anni",
          "chiamo", "piacere",
        ),
      "pt" to
        setOf(
          "eu", "tu", "ele", "ela", "nós", "você", "vocês", "eles", "elas", "meu", "minha", "seu",
          "sua", "sou", "és", "é", "somos", "são", "estou", "está", "estamos", "tenho", "tem",
          "com", "para", "por", "em", "no", "na", "os", "as", "um", "uma", "olá", "oi", "bom",
          "dia", "tarde", "noite", "obrigado", "obrigada", "sim", "não", "como", "onde", "anos",
          "chamo", "prazer",
        ),
      "vi" to
        setOf(
          "tôi", "bạn", "anh", "chị", "em", "của", "và", "là", "có", "không", "xin", "chào",
          "cảm", "ơn", "với", "cho", "trong", "này", "đó", "tên", "tuổi", "rất", "vui",
        ),
    )

  /**
   * Resolves `[sourceLanguage -> targetLanguage]` for [utterance] between [theirLanguage] and
   * [yourLanguage] using 3-tier hybrid routing:
   * 1. **Acoustic LID** from the streaming ASR engine (restricted to `{theirLanguage, yourLanguage}`).
   * 2. **Text LID** combining non-Latin script check, ML Kit `identifyPossibleLanguages` scores
   *    (filtered to `{theirLanguage, yourLanguage}`), and heuristic stopword/diacritic scoring.
   * 3. **Conversation turn alternation** opposite [lastSpeakerSide] when both audio and text are tied.
   */
  fun resolveDirection(
    utterance: String,
    theirLanguage: Language,
    yourLanguage: Language,
    mode: LiveTranslateMode,
    singleLocaleActiveSide: LiveTranslateSpeakerSide? = null,
    lastSpeakerSide: LiveTranslateSpeakerSide? = null,
    asrDetectedLanguageCode: String? = null,
    asrDetectedConfidence: Float = 0f,
    textLanguageConfidences: Map<String, Float> = emptyMap(),
  ): ResolvedTranslationDirection =
    resolveDirectionWithTrace(
        utterance = utterance,
        theirLanguage = theirLanguage,
        yourLanguage = yourLanguage,
        mode = mode,
        singleLocaleActiveSide = singleLocaleActiveSide,
        lastSpeakerSide = lastSpeakerSide,
        asrDetectedLanguageCode = asrDetectedLanguageCode,
        asrDetectedConfidence = asrDetectedConfidence,
        textLanguageConfidences = textLanguageConfidences,
      )
      .direction

  internal data class DirectionResolutionTrace(
    val direction: ResolvedTranslationDirection,
    val tier: String,
    val detail: String,
  )

  internal fun resolveDirectionWithTrace(
    utterance: String,
    theirLanguage: Language,
    yourLanguage: Language,
    mode: LiveTranslateMode,
    singleLocaleActiveSide: LiveTranslateSpeakerSide? = null,
    lastSpeakerSide: LiveTranslateSpeakerSide? = null,
    asrDetectedLanguageCode: String? = null,
    asrDetectedConfidence: Float = 0f,
    textLanguageConfidences: Map<String, Float> = emptyMap(),
  ): DirectionResolutionTrace {
    if (!mode.isTwoWay) {
      return DirectionResolutionTrace(
        direction =
          ResolvedTranslationDirection(
            sourceLanguage = theirLanguage,
            targetLanguage = yourLanguage,
            speakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE,
          ),
        tier = "ONE_WAY_FIXED",
        detail = "mode=$mode",
      )
    }

    if (singleLocaleActiveSide != null) {
      return DirectionResolutionTrace(
        direction = directionForSide(singleLocaleActiveSide, theirLanguage, yourLanguage),
        tier = "SINGLE_LOCALE_ACTIVE_SIDE",
        detail = "activeSide=$singleLocaleActiveSide",
      )
    }

    if (theirLanguage == yourLanguage) {
      return DirectionResolutionTrace(
        direction = directionForSide(LiveTranslateSpeakerSide.THEIR_LANGUAGE, theirLanguage, yourLanguage),
        tier = "SAME_LANGUAGE_PAIR",
        detail = "lang=$theirLanguage",
      )
    }

    val asrSide = sideForLanguageCode(asrDetectedLanguageCode, theirLanguage, yourLanguage)
    val exclusiveScriptSide = detectExclusiveScriptSide(utterance, theirLanguage, yourLanguage)

    // Tier 1: Trust confident acoustic LID from ASR unless exclusive non-Latin script contradicts a
    // borderline acoustic score (e.g. Hanzi text written against an uncertain Latin tag).
    if (asrSide != null && asrDetectedConfidence >= ACOUSTIC_HIGH_CONFIDENCE_THRESHOLD) {
      val scriptOverride =
        exclusiveScriptSide != null &&
          exclusiveScriptSide != asrSide &&
          asrDetectedConfidence < ACOUSTIC_SCRIPT_OVERRIDE_MAX_CONFIDENCE
      val chosen = if (scriptOverride) exclusiveScriptSide!! else asrSide
      return DirectionResolutionTrace(
        direction = directionForSide(chosen, theirLanguage, yourLanguage),
        tier = if (scriptOverride) "TIER_1_SCRIPT_OVERRIDE" else "TIER_1_ACOUSTIC_LID",
        detail =
          "asrLang=$asrDetectedLanguageCode asrSide=$asrSide conf=${String.format(Locale.US, "%.3f", asrDetectedConfidence)} >= $ACOUSTIC_HIGH_CONFIDENCE_THRESHOLD exclusiveScript=$exclusiveScriptSide",
      )
    }

    // Tier 2: Text LID (exclusive script -> ML Kit candidate scores -> stopword/diacritic score).
    if (exclusiveScriptSide != null) {
      return DirectionResolutionTrace(
        direction = directionForSide(exclusiveScriptSide, theirLanguage, yourLanguage),
        tier = "TIER_2_EXCLUSIVE_SCRIPT",
        detail = "exclusiveScript=$exclusiveScriptSide asrSide=$asrSide asrConf=${String.format(Locale.US, "%.3f", asrDetectedConfidence)}",
      )
    }

    val mlKitPair = detectSideByTextConfidences(textLanguageConfidences, theirLanguage, yourLanguage)
    val theirHeuristic = scoreLanguageMatch(utterance, theirLanguage)
    val yourHeuristic = scoreLanguageMatch(utterance, yourLanguage)
    val heuristicSide =
      detectSideByContent(
        utterance = utterance,
        theirLanguage = theirLanguage,
        yourLanguage = yourLanguage,
      )
    val textSide = mlKitPair?.side ?: heuristicSide

    // When ASR emitted a low-confidence acoustic hint, let clear text evidence break the tie or
    // override, otherwise keep the weak acoustic hint instead of blindly alternating.
    if (asrSide != null) {
      val strongMlKit =
        mlKitPair != null &&
          mlKitPair.winnerConfidence >= MLKIT_STRONG_OVERRIDE_CONFIDENCE &&
          mlKitPair.margin >= MLKIT_STRONG_OVERRIDE_MARGIN
      val strongHeuristic =
        heuristicSide != null && kotlin.math.abs(theirHeuristic - yourHeuristic) >= 3
      val (chosen, subReason) =
        when {
          strongMlKit -> mlKitPair!!.side to "strongMlKit"
          strongHeuristic -> heuristicSide!! to "strongHeuristic"
          textSide != null && textSide == asrSide -> asrSide to "textConfirmsWeakAcoustic"
          textSide != null -> textSide to "textOverridesWeakAcoustic"
          else -> asrSide to "weakAcousticFallback"
        }
      return DirectionResolutionTrace(
        direction = directionForSide(chosen, theirLanguage, yourLanguage),
        tier = "TIER_2_LOW_CONF_ACOUSTIC_PLUS_TEXT",
        detail =
          "reason=$subReason asrSide=$asrSide asrConf=${String.format(Locale.US, "%.3f", asrDetectedConfidence)} mlKit=$mlKitPair heuristic(their=$theirHeuristic,your=$yourHeuristic,side=$heuristicSide)",
      )
    }

    val (chosenSide, tier) =
      when {
        mlKitPair != null -> mlKitPair.side to "TIER_2_TEXT_MLKIT"
        heuristicSide != null -> heuristicSide to "TIER_2_TEXT_HEURISTIC"
        else ->
          when (lastSpeakerSide) {
            LiveTranslateSpeakerSide.THEIR_LANGUAGE -> LiveTranslateSpeakerSide.YOUR_LANGUAGE
            LiveTranslateSpeakerSide.YOUR_LANGUAGE -> LiveTranslateSpeakerSide.THEIR_LANGUAGE
            null -> LiveTranslateSpeakerSide.THEIR_LANGUAGE
          } to "TIER_3_TURN_ALTERNATION"
      }
    return DirectionResolutionTrace(
      direction = directionForSide(chosenSide, theirLanguage, yourLanguage),
      tier = tier,
      detail =
        "asrSide=null mlKit=$mlKitPair heuristic(their=$theirHeuristic,your=$yourHeuristic,side=$heuristicSide) lastSpeaker=$lastSpeakerSide",
    )
  }

  /**
   * Resolves `[sourceLanguage -> targetLanguage]` for manually typed text according to [typedInputMode].
   *
   * - [LiveTranslateTypedInputMode.THEIR_TO_YOUR]: forces `theirLanguage -> yourLanguage`.
   * - [LiveTranslateTypedInputMode.YOUR_TO_THEIR]: forces `yourLanguage -> theirLanguage`.
   * - [LiveTranslateTypedInputMode.AUTO]: detects the language of the typed text regardless of
   *   microphone single-locale/1-way constraints, supporting both `{theirLanguage, yourLanguage}`
   *   and any confidently detected 3rd language (translated into [yourLanguage]).
   */
  internal fun resolveTypedInputDirection(
    utterance: String,
    theirLanguage: Language,
    yourLanguage: Language,
    typedInputMode: LiveTranslateTypedInputMode,
    lastSpeakerSide: LiveTranslateSpeakerSide? = null,
    textLanguageConfidences: Map<String, Float> = emptyMap(),
    resolveThirdLanguage: (String) -> Language? = ::localeTagToLanguage,
  ): ResolvedTranslationDirection {
    when (typedInputMode) {
      LiveTranslateTypedInputMode.THEIR_TO_YOUR ->
        return directionForSide(LiveTranslateSpeakerSide.THEIR_LANGUAGE, theirLanguage, yourLanguage)
      LiveTranslateTypedInputMode.YOUR_TO_THEIR ->
        return directionForSide(LiveTranslateSpeakerSide.YOUR_LANGUAGE, theirLanguage, yourLanguage)
      LiveTranslateTypedInputMode.AUTO -> Unit
    }

    val trimmed = utterance.trim()
    val theirIso = theirLanguage.toIsoLanguageCode()
    val yourIso = yourLanguage.toIsoLanguageCode()
    val exclusivePairScriptSide = detectExclusiveScriptSide(trimmed, theirLanguage, yourLanguage)

    if (exclusivePairScriptSide != null) {
      return directionForSide(exclusivePairScriptSide, theirLanguage, yourLanguage)
    }

    val detectedThird =
      detectConfidentThirdLanguage(
        utterance = trimmed,
        theirIso = theirIso,
        yourIso = yourIso,
        textLanguageConfidences = textLanguageConfidences,
        resolveLanguage = resolveThirdLanguage,
      )
    if (detectedThird != null) {
      val target =
        if (yourLanguage != detectedThird) yourLanguage else theirLanguage
      return ResolvedTranslationDirection(
        sourceLanguage = detectedThird,
        targetLanguage = target,
        speakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE,
      )
    }

    return resolveDirectionWithTrace(
        utterance = trimmed,
        theirLanguage = theirLanguage,
        yourLanguage = yourLanguage,
        mode = LiveTranslateMode.CONVERSATION,
        singleLocaleActiveSide = null,
        lastSpeakerSide = lastSpeakerSide,
        asrDetectedLanguageCode = null,
        asrDetectedConfidence = 0f,
        textLanguageConfidences = textLanguageConfidences,
      )
      .direction
  }

  private fun detectConfidentThirdLanguage(
    utterance: String,
    theirIso: String,
    yourIso: String,
    textLanguageConfidences: Map<String, Float>,
    resolveLanguage: (String) -> Language?,
  ): Language? {
    if (utterance.isEmpty()) return null
    var topIso = ""
    var topConf = 0f
    var pairMaxConf = 0f
    for ((rawTag, conf) in textLanguageConfidences) {
      if (!conf.isFinite() || conf <= 0f) continue
      val iso = normalizeLanguageIsoCode(rawTag)
      if (iso.isEmpty()) continue
      if (iso == theirIso || iso == yourIso) {
        if (conf > pairMaxConf) pairMaxConf = conf
      } else if (conf > topConf) {
        topConf = conf
        topIso = iso
      }
    }
    if (
      topIso.isNotEmpty() &&
        topConf >= TYPED_THIRD_LANGUAGE_MIN_CONFIDENCE &&
        pairMaxConf < TYPED_THIRD_LANGUAGE_PAIR_MAX_CONFIDENCE &&
        topConf - pairMaxConf >= 0.35f
    ) {
      resolveLanguage(topIso)?.let { return it }
    }

    val uniqueScriptIso = detectDistinctNonPairScriptIso(utterance, theirIso, yourIso)
    return uniqueScriptIso?.let(resolveLanguage)
  }

  private fun detectDistinctNonPairScriptIso(
    text: String,
    theirIso: String,
    yourIso: String,
  ): String? {
    val hasKana =
      text.any { ch ->
        val script = Character.UnicodeScript.of(ch.code)
        script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA
      }
    if (hasKana && theirIso != "ja" && yourIso != "ja") {
      return "ja"
    }
    val candidateIsos = listOf("ko", "ru", "ar", "hi", "th", "zh")
    for (iso in candidateIsos) {
      if (iso == theirIso || iso == yourIso) continue
      if (countScriptCharacters(text, iso) > 0) {
        if (iso == "zh" && (theirIso == "ja" || yourIso == "ja")) continue
        return iso
      }
    }
    return null
  }

  /** Normalizes a BCP-47 tag (e.g. `"en-US"`, `"cmn-Hans-CN"`, `"ar-AR"`) to ISO 639-1 base. */
  fun normalizeLanguageIsoCode(rawTag: String?): String {
    if (rawTag.isNullOrBlank()) return ""
    val sanitized = rawTag.trim().removePrefix("<").removeSuffix(">").trim().replace('_', '-')
    if (sanitized.isEmpty() || sanitized.equals("auto", ignoreCase = true)) return ""
    val primary =
      Locale.forLanguageTag(sanitized).language.lowercase(Locale.ROOT).ifEmpty {
        sanitized.substringBefore('-').lowercase(Locale.ROOT)
      }
    return when (primary) {
      "cmn" -> "zh"
      "iw" -> "he"
      "in" -> "id"
      "ji" -> "yi"
      else -> primary
    }
  }

  /** Returns whether [utterance] has enough non-heuristic text or acoustic info to skip ML Kit. */
  internal fun hasHighConfidenceAcousticDirection(
    theirLanguage: Language,
    yourLanguage: Language,
    mode: LiveTranslateMode,
    singleLocaleActiveSide: LiveTranslateSpeakerSide?,
    asrDetectedLanguageCode: String?,
    asrDetectedConfidence: Float,
  ): Boolean {
    if (!mode.isTwoWay || singleLocaleActiveSide != null || theirLanguage == yourLanguage) {
      return true
    }
    return sideForLanguageCode(asrDetectedLanguageCode, theirLanguage, yourLanguage) != null &&
      asrDetectedConfidence >= ACOUSTIC_HIGH_CONFIDENCE_THRESHOLD
  }

  private fun sideForLanguageCode(
    languageCode: String?,
    theirLanguage: Language,
    yourLanguage: Language,
  ): LiveTranslateSpeakerSide? {
    val iso = normalizeLanguageIsoCode(languageCode)
    if (iso.isEmpty()) return null
    val theirIso = theirLanguage.toIsoLanguageCode()
    val yourIso = yourLanguage.toIsoLanguageCode()
    return when (iso) {
      theirIso -> LiveTranslateSpeakerSide.THEIR_LANGUAGE
      yourIso -> LiveTranslateSpeakerSide.YOUR_LANGUAGE
      else -> null
    }
  }

  private data class TextConfidenceDecision(
    val side: LiveTranslateSpeakerSide,
    val winnerConfidence: Float,
    val margin: Float,
  )

  private fun detectSideByTextConfidences(
    textLanguageConfidences: Map<String, Float>,
    theirLanguage: Language,
    yourLanguage: Language,
  ): TextConfidenceDecision? {
    if (textLanguageConfidences.isEmpty() || theirLanguage == yourLanguage) return null
    val theirIso = theirLanguage.toIsoLanguageCode()
    val yourIso = yourLanguage.toIsoLanguageCode()
    var theirScore = 0f
    var yourScore = 0f
    for ((rawTag, conf) in textLanguageConfidences) {
      if (!conf.isFinite() || conf <= 0f) continue
      when (normalizeLanguageIsoCode(rawTag)) {
        theirIso -> if (conf > theirScore) theirScore = conf
        yourIso -> if (conf > yourScore) yourScore = conf
      }
    }
    val winner = maxOf(theirScore, yourScore)
    val runnerUp = minOf(theirScore, yourScore)
    val margin = winner - runnerUp
    if (winner < MLKIT_MIN_CONFIDENCE_THRESHOLD || margin < MLKIT_MIN_MARGIN_THRESHOLD) {
      return null
    }
    val side =
      if (theirScore > yourScore) LiveTranslateSpeakerSide.THEIR_LANGUAGE
      else LiveTranslateSpeakerSide.YOUR_LANGUAGE
    return TextConfidenceDecision(side = side, winnerConfidence = winner, margin = margin)
  }

  private fun detectExclusiveScriptSide(
    utterance: String,
    theirLanguage: Language,
    yourLanguage: Language,
  ): LiveTranslateSpeakerSide? {
    val trimmed = utterance.trim()
    if (trimmed.isEmpty()) return null
    val theirHits = countScriptCharacters(trimmed, theirLanguage.toIsoLanguageCode())
    val yourHits = countScriptCharacters(trimmed, yourLanguage.toIsoLanguageCode())
    return when {
      theirHits > 0 && yourHits == 0 -> LiveTranslateSpeakerSide.THEIR_LANGUAGE
      yourHits > 0 && theirHits == 0 -> LiveTranslateSpeakerSide.YOUR_LANGUAGE
      else -> null
    }
  }

  private fun directionForSide(
    side: LiveTranslateSpeakerSide,
    theirLanguage: Language,
    yourLanguage: Language,
  ): ResolvedTranslationDirection =
    when (side) {
      LiveTranslateSpeakerSide.THEIR_LANGUAGE ->
        ResolvedTranslationDirection(
          sourceLanguage = theirLanguage,
          targetLanguage = yourLanguage,
          speakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE,
        )
      LiveTranslateSpeakerSide.YOUR_LANGUAGE ->
        ResolvedTranslationDirection(
          sourceLanguage = yourLanguage,
          targetLanguage = theirLanguage,
          speakerSide = LiveTranslateSpeakerSide.YOUR_LANGUAGE,
        )
    }

  internal fun detectSideByContent(
    utterance: String,
    theirLanguage: Language,
    yourLanguage: Language,
  ): LiveTranslateSpeakerSide? {
    if (theirLanguage == yourLanguage) return LiveTranslateSpeakerSide.THEIR_LANGUAGE
    val trimmed = utterance.trim()
    if (trimmed.isEmpty()) return null

    val theirScore = scoreLanguageMatch(trimmed, theirLanguage)
    val yourScore = scoreLanguageMatch(trimmed, yourLanguage)
    if (theirScore == yourScore) return null
    return if (theirScore > yourScore) {
      LiveTranslateSpeakerSide.THEIR_LANGUAGE
    } else {
      LiveTranslateSpeakerSide.YOUR_LANGUAGE
    }
  }

  internal fun scoreLanguageMatch(text: String, language: Language): Int {
    val iso = language.toIsoLanguageCode()
    val scriptHits = countScriptCharacters(text, iso)
    val rawTokens =
      text
        .lowercase(Locale.ROOT)
        .split(WORD_SPLIT_REGEX)
        .filter { it.isNotEmpty() }
    val stopwords = LATIN_STOPWORDS[iso].orEmpty()

    var tokenScore = 0
    for (token in rawTokens) {
      val stripped = token.replace(ELISION_PREFIX_REGEX, "")
      if (token in stopwords || stripped in stopwords) {
        tokenScore += 2
      }
      if (hasLanguageSpecificLatinCharacters(token, iso)) {
        tokenScore += 3
      }
    }
    return scriptHits * 4 + tokenScore
  }

  private fun countScriptCharacters(text: String, iso: String): Int {
    var count = 0
    for (ch in text) {
      val matches =
        when (iso) {
          "zh" -> Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN
          "ja" -> {
            val script = Character.UnicodeScript.of(ch.code)
            script == Character.UnicodeScript.HIRAGANA ||
              script == Character.UnicodeScript.KATAKANA ||
              script == Character.UnicodeScript.HAN
          }
          "ko" -> Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HANGUL
          "ru" -> Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.CYRILLIC
          "ar" -> Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.ARABIC
          "hi" -> Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.DEVANAGARI
          "th" -> Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.THAI
          else -> false
        }
      if (matches) count++
    }
    return count
  }

  private fun hasLanguageSpecificLatinCharacters(token: String, iso: String): Boolean =
    when (iso) {
      "de" -> token.any { it in "äöüß" }
      "fr" -> token.any { it in "àâæçéèêëîïôœùûüÿ" }
      "es" -> token.any { it in "ñáéíóúü¿¡" }
      "it" -> token.any { it in "àèéìòóù" }
      "pt" -> token.any { it in "ãõçáàâéêíóôú" }
      "vi" -> token.any { it in "ăâđêôơư" || it.code in 0x1EA0..0x1EF9 }
      else -> false
    }

  /** Builds a strict single-turn prompt instructing the LLM to output only the translation. */
  fun buildTranslationPrompt(
    sourceText: String,
    sourceLanguage: Language,
    targetLanguage: Language,
  ): String {
    val sourceName = sourceLanguage.toEnglishName()
    val targetName = targetLanguage.toEnglishName()
    return buildString {
      append("Translate the following spoken ")
      append(sourceName)
      append(" text into natural, conversational ")
      append(targetName)
      append(". Output ONLY the ")
      append(targetName)
      append(" translation with no extra commentary or surrounding quotes.\n\n")
      append("<source_text>\n")
      append(sourceText.trim())
      append("\n</source_text>")
    }
  }

  /** Cleans accidental XML tags or unrequested outer wrapping quotes from LLM translation output. */
  fun sanitizeTranslationOutput(rawOutput: String, sourceText: String): String {
    var cleaned = OUTPUT_TAG_REGEX.replace(rawOutput, "").trim()
    val trimmedSource = sourceText.trim()
    val sourceWasQuoted =
      SURROUNDING_PAIR_QUOTES.any { (open, close) ->
        trimmedSource.startsWith(open) && trimmedSource.endsWith(close)
      }
    if (!sourceWasQuoted && cleaned.length >= 2) {
      for ((open, close) in SURROUNDING_PAIR_QUOTES) {
        if (cleaned.startsWith(open) && cleaned.endsWith(close)) {
          cleaned = cleaned.substring(1, cleaned.length - 1).trim()
          break
        }
      }
    }
    return cleaned
  }

  /**
   * Formats the conversation start timestamp with year, month, day, hour, minute, and second for
   * the Live Translate history list and session detail views.
   */
  fun formatSessionStartTimestamp(
    timestampMs: Long,
    zoneId: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    locale: java.util.Locale = java.util.Locale.getDefault(),
  ): String {
    if (timestampMs <= 0L) return ""
    val instant = java.time.Instant.ofEpochMilli(timestampMs)
    val formatter =
      java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", locale).withZone(zoneId)
    return formatter.format(instant)
  }

  /**
   * Builds a session title from its first transcribed utterance while preserving multi-line copy
   * so the history UI can fold it up to 4 lines cleanly.
   */
  fun buildSessionTitle(firstTranscribedText: String): String =
    firstTranscribedText.trim().replace(Regex("\\s+"), " ")
}
