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
   * [yourLanguage].
   */
  fun resolveDirection(
    utterance: String,
    theirLanguage: Language,
    yourLanguage: Language,
    mode: LiveTranslateMode,
    singleLocaleActiveSide: LiveTranslateSpeakerSide? = null,
    lastSpeakerSide: LiveTranslateSpeakerSide? = null,
  ): ResolvedTranslationDirection {
    if (!mode.isTwoWay) {
      return ResolvedTranslationDirection(
        sourceLanguage = theirLanguage,
        targetLanguage = yourLanguage,
        speakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE,
      )
    }

    if (singleLocaleActiveSide != null) {
      return directionForSide(singleLocaleActiveSide, theirLanguage, yourLanguage)
    }

    val detectedSide =
      detectSideByContent(
        utterance = utterance,
        theirLanguage = theirLanguage,
        yourLanguage = yourLanguage,
      )
    val chosenSide =
      detectedSide
        ?: when (lastSpeakerSide) {
          LiveTranslateSpeakerSide.THEIR_LANGUAGE -> LiveTranslateSpeakerSide.YOUR_LANGUAGE
          LiveTranslateSpeakerSide.YOUR_LANGUAGE -> LiveTranslateSpeakerSide.THEIR_LANGUAGE
          null -> LiveTranslateSpeakerSide.THEIR_LANGUAGE
        }
    return directionForSide(chosenSide, theirLanguage, yourLanguage)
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
