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

package com.google.ai.edge.gallery.customtasks.livechat.models

import com.google.ai.edge.gallery.services.tts.TtsTextNormalizer
import java.util.Locale

/**
 * A single spoken Live Chat TTS segment with an optional explicit BCP-47 [languageCode] override
 * (e.g., `"de-DE"`, `"fr-FR"`). `null` indicates the user's configured default Live Chat TTS
 * language.
 */
data class LiveChatTtsSegment(
  val text: String,
  val languageCode: String? = null,
)

/**
 * Parses and strips inline `<lang code="...">...</lang>` tags emitted by the Live Chat model during
 * streaming and completion, and provides zero-dependency fallback detection when an on-device model
 * emits untagged quoted, colon-introduced, or foreign-language spans (for example `"And in French,
 * you could say: Bonjour, je m'appelle Peter."`), so TTS routes each segment to the matching
 * language engine/voice.
 */
object LiveChatLanguageFormatter {

  data class StreamingConsumeResult(
    val segments: List<LiveChatTtsSegment>,
    val consumedCharsDelta: Int,
    val nextActiveLangCode: String?,
    val nextSectionCueLang: String? = null,
  )

  private val LANG_TAG_REGEX = Regex("""(?is)<(/?)lang(?:\s+([^>]*))?>""")
  private val CODE_ATTR_REGEX = Regex("""(?i)(?:code|lang)\s*=\s*["']?([a-zA-Z0-9_-]+)["']?""")
  private val BARE_LANG_ARG_REGEX = Regex("""^\s*([a-zA-Z]{2,3}(?:[-_][a-zA-Z0-9]{2,4})?)\s*$""")
  private val TRAILING_PARTIAL_LANG_TAG_REGEX =
    Regex("""(?is)</?(?:l(?:a(?:n(?:g(?:\s+[^>]*)?)?)?)?)?$""")

  private val QUOTED_SPAN_REGEX =
    Regex(
      """"([^"\n]{2,140})"|\u201C([^\u201D\n]{2,140})\u201D|\u201E([^\u201C\n]{2,140})\u201C|«([^»\n]{2,140})»|「([^」\n]{2,140})」"""
    )
  private val WORD_SPLIT_REGEX = Regex("""[^\p{L}\p{N}'\u2019]+""")
  private val ELISION_PREFIX_REGEX = Regex("""(?i)^(?:j|m|t|s|l|d|n|c|qu)['\u2019]""")

  private const val MAX_HELD_UNCLOSED_QUOTE_CHARS = 180

  private val SHORT_CODE_DEFAULTS: Map<String, String> =
    mapOf(
      "en" to "en-US",
      "de" to "de-DE",
      "fr" to "fr-FR",
      "es" to "es-ES",
      "it" to "it-IT",
      "pt" to "pt-BR",
      "nl" to "nl-NL",
      "ja" to "ja-JP",
      "ko" to "ko-KR",
      "zh" to "zh-CN",
      "cmn" to "zh-CN",
      "ru" to "ru-RU",
      "hi" to "hi-IN",
      "ar" to "ar",
      "th" to "th-TH",
      "vi" to "vi-VN",
    )

  private val LANGUAGE_CUE_PATTERNS: List<Pair<Regex, String>> =
    listOf(
      Regex("""(?i)\b(?:in|to|into)\s+german\b|\bauf\s+deutsch\b|\bgerman\s*:""") to "de-DE",
      Regex("""(?i)\b(?:in|to|into)\s+french\b|\ben\s+fran[cç]ais\b|\bfrench\s*:""") to "fr-FR",
      Regex("""(?i)\b(?:in|to|into)\s+spanish\b|\ben\s+espa[nñ]ol\b|\bspanish\s*:""") to "es-ES",
      Regex("""(?i)\b(?:in|to|into)\s+italian\b|\bin\s+italiano\b|\bitalian\s*:""") to "it-IT",
      Regex("""(?i)\b(?:in|to|into)\s+portuguese\b|\bem\s+portugu[eê]s\b|\bportuguese\s*:""") to
        "pt-BR",
      Regex("""(?i)\b(?:in|to|into)\s+dutch\b|\bin\s+(?:het\s+)?nederlands\b|\bdutch\s*:""") to
        "nl-NL",
      Regex("""(?i)\b(?:in|to|into)\s+japanese\b|\bjapanese\s*:|日本語""") to "ja-JP",
      Regex("""(?i)\b(?:in|to|into)\s+korean\b|\bkorean\s*:|한국어""") to "ko-KR",
      Regex("""(?i)\b(?:in|to|into)\s+(?:chinese|mandarin)\b|\bchinese\s*:|中文|普通话""") to "zh-CN",
      Regex("""(?i)\b(?:in|to|into)\s+russian\b|\brussian\s*:""") to "ru-RU",
      Regex("""(?i)\b(?:in|to|into)\s+hindi\b|\bhindi\s*:""") to "hi-IN",
      Regex("""(?i)\b(?:in|to|into)\s+arabic\b|\barabic\s*:""") to "ar",
      Regex("""(?i)\b(?:in|to|into)\s+thai\b|\bthai\s*:""") to "th-TH",
      Regex("""(?i)\b(?:in|to|into)\s+vietnamese\b|\bvietnamese\s*:""") to "vi-VN",
    )

  private val SOURCE_ENGLISH_WORDS =
    setOf(
      "a", "an", "and", "another", "any", "are", "be", "can", "could", "do", "don't", "for",
      "from", "good", "have", "hello", "help", "here", "hi", "how", "i", "i'm", "if", "is", "it",
      "it's", "know", "let", "like", "me", "meet", "morning", "my", "nice", "no", "of", "other",
      "phrase", "please", "say", "sentence", "sentences", "thank", "thanks", "that", "that's",
      "the", "there", "this", "to", "translate", "translated", "translation", "we", "what", "when",
      "where", "who", "would", "yes", "you", "you'd", "your",
    )

  // Unambiguous high-frequency tokens per language (excluding homographs shared with English like
  // "in", "an", "man", "was", "hat", "will", "war", "die", "tag", "ans", "six").
  private val LATIN_STOPWORDS: Map<String, Set<String>> =
    mapOf(
      "de-DE" to
        setOf(
          "ich", "sie", "sich", "mir", "dir", "mich", "dich", "ihnen", "euch", "wir", "uns", "ist",
          "sind", "bin", "bist", "seid", "werden", "wird", "wie", "geht", "guten", "morgen",
          "abend", "nacht", "hallo", "tschüss", "tschuss", "danke", "bitte", "schön", "schon",
          "freut", "willkommen", "auf", "wiedersehen", "heißt", "heisst", "heiße", "sprechen",
          "sprichst", "verstehe", "möchte", "kannst", "können", "haben", "habe", "und", "oder",
          "aber", "nicht", "kein", "keine", "auch", "noch", "sehr", "gut", "alles", "nichts",
          "nein", "doch", "das", "der", "dem", "den", "des", "ein", "eine", "einen", "einem",
          "einer", "für", "mit", "von", "zu", "zum", "zur", "nach", "aus", "bei", "über", "treffen",
          "gerne", "gern", "entschuldigung",
        ),
      "fr-FR" to
        setOf(
          "je", "tu", "il", "elle", "nous", "vous", "ils", "elles", "bonjour", "bonsoir", "salut",
          "merci", "oui", "non", "très", "bien", "comment", "allez", "ça", "va", "enchanté",
          "enchantee", "au", "revoir", "plaît", "plait", "excusez", "moi", "pardon", "avec",
          "pour", "dans", "sur", "est", "sont", "suis", "êtes", "avoir", "être", "une", "des",
          "les", "du", "que", "qui", "quoi", "où", "quand", "pourquoi", "appelle", "ingénieur",
          "logiciel", "expérience", "voici", "pouvez", "dire",
        ),
      "es-ES" to
        setOf(
          "hola", "buenos", "días", "dias", "buenas", "tardes", "noches", "gracias", "por", "favor",
          "adiós", "adios", "hasta", "luego", "cómo", "como", "estás", "estas", "muy", "bien",
          "mucho", "gusto", "encantado", "encantada", "yo", "tú", "nosotros", "ustedes", "qué",
          "que", "quién", "dónde", "cuándo", "porque", "pero", "con", "sin", "una", "unos", "unas",
          "los", "las", "del", "eres", "somos", "estoy", "tengo", "quiero", "llamo", "nombre",
          "soy", "ingeniero", "años", "experiencia", "decir", "puedes",
        ),
      "it-IT" to
        setOf(
          "ciao", "buongiorno", "buonasera", "buonanotte", "arrivederci", "grazie", "prego",
          "scusa", "mi", "chiamo", "piacere", "come", "stai", "molto", "bene", "sono", "siamo",
          "sei", "voi", "noi", "che", "cosa", "dove", "quando", "perché", "perche", "con", "per",
          "una", "gli", "il", "lo", "della", "nella",
        ),
      "pt-BR" to
        setOf(
          "olá", "ola", "oi", "bom", "dia", "boa", "tarde", "noite", "obrigado", "obrigada",
          "por", "favor", "tudo", "bem", "muito", "prazer", "tchau", "adeus", "até", "logo",
          "como", "você", "voce", "estou", "estamos", "eu", "nós", "com", "sem", "uma", "uns",
          "umas", "dos", "das", "não", "nao", "sim",
        ),
      "nl-NL" to
        setOf(
          "hallo", "goedemorgen", "goedemiddag", "goedenavond", "dank", "wel", "alsjeblieft",
          "alstublieft", "tot", "ziens", "doei", "hoe", "gaat", "het", "met", "jou", "ik", "ben",
          "wij", "zijn", "jij", "u", "niet", "geen", "heel", "goed", "aangenaam", "een", "de",
        ),
    )

  /** Normalizes a raw `<lang>` code (e.g., `"de"`, `"de_DE"`, `"en-GB"`) to a BCP-47 tag. */
  fun normalizeLanguageCode(rawCode: String?): String? {
    val clean = rawCode?.trim()?.replace('_', '-')?.takeIf { it.isNotEmpty() } ?: return null
    val lower = clean.lowercase(Locale.ROOT)
    SHORT_CODE_DEFAULTS[lower]?.let { return it }

    val parts = clean.split('-').filter { it.isNotEmpty() }
    if (parts.isEmpty() || !parts[0].all { it.isLetter() } || parts[0].length !in 2..3) {
      return null
    }
    val language =
      when (val l = parts[0].lowercase(Locale.ROOT)) {
        "cmn" -> "zh"
        "iw" -> "he"
        "in" -> "id"
        "ji" -> "yi"
        else -> l
      }
    if (parts.size == 1) {
      return SHORT_CODE_DEFAULTS[language] ?: language
    }
    return buildString {
      append(language)
      for (idx in 1 until parts.size) {
        append('-')
        val sub = parts[idx]
        append(
          when (sub.length) {
            2 -> sub.uppercase(Locale.ROOT)
            4 -> sub.replaceFirstChar { it.titlecase(Locale.ROOT) }
            else -> sub
          }
        )
      }
    }
  }

  /**
   * Detects an explicit language-switching phrase such as `"in German"`, `"auf Deutsch"`, or
   * `"to French"`, returning its BCP-47 locale tag or `null`.
   */
  fun detectLanguageCue(text: String): String? {
    if (text.isBlank()) return null
    for ((pattern, langCode) in LANGUAGE_CUE_PATTERNS) {
      if (pattern.containsMatchIn(text)) {
        return langCode
      }
    }
    return null
  }

  /**
   * Returns [rawText] with `<lang ...>` / `</lang>` markup removed for UI display and history.
   * When [isComplete] is `false`, trailing incomplete tag fragments such as `<lang code="de` are also
   * suppressed so partial XML does not flicker in the transcript.
   */
  fun formatDisplayText(rawText: String, isComplete: Boolean = false): String {
    if (rawText.isEmpty()) return ""
    var result = LANG_TAG_REGEX.replace(rawText, "")
    result = result.replace(TRAILING_PARTIAL_LANG_TAG_REGEX, "")
    return if (isComplete) result.trim() else result.trimStart()
  }

  /**
   * Consumes speakable sentence/clause segments from [unconsumedRaw], splitting cleanly at
   * `<lang code="...">` / `</lang>` boundaries without emitting trailing incomplete XML fragments
   * when [isFinal] is `false`. When the LLM emits untagged text containing non-default language
   * scripts, colon-introduced translations, or quoted translations, [conversationTargetLang] and
   * [sectionCueLang] infer the target language segments automatically.
   */
  fun consumeStreamingSegments(
    unconsumedRaw: String,
    activeLangCode: String?,
    maxUnpunctuatedChars: Int,
    isFinal: Boolean,
    conversationTargetLang: String? = null,
    sectionCueLang: String? = null,
  ): StreamingConsumeResult {
    if (unconsumedRaw.isEmpty()) {
      return StreamingConsumeResult(
        segments = emptyList(),
        consumedCharsDelta = 0,
        nextActiveLangCode = if (isFinal) null else activeLangCode,
        nextSectionCueLang = if (isFinal) null else sectionCueLang,
      )
    }

    val processable =
      if (isFinal) {
        unconsumedRaw.replace(TRAILING_PARTIAL_LANG_TAG_REGEX, "")
      } else {
        val partialTail = TRAILING_PARTIAL_LANG_TAG_REGEX.find(unconsumedRaw)
        if (partialTail != null) {
          unconsumedRaw.substring(0, partialTail.range.first)
        } else {
          unconsumedRaw
        }
      }

    if (processable.isEmpty()) {
      return StreamingConsumeResult(
        segments = emptyList(),
        consumedCharsDelta = if (isFinal) unconsumedRaw.length else 0,
        nextActiveLangCode = if (isFinal) null else activeLangCode,
        nextSectionCueLang = if (isFinal) null else sectionCueLang,
      )
    }

    val segments = mutableListOf<LiveChatTtsSegment>()
    var currentLang = activeLangCode
    var currentCueLang = sectionCueLang
    var pos = 0
    var consumedUpTo = 0

    while (pos < processable.length) {
      val nextTag = LANG_TAG_REGEX.find(processable, pos)
      if (nextTag != null) {
        val beforeTag = processable.substring(pos, nextTag.range.first)
        currentCueLang =
          appendChunkedSegments(
            dest = segments,
            text = beforeTag,
            languageCode = currentLang,
            includeIncompleteTail = true,
            conversationTargetLang = conversationTargetLang,
            sectionCueLang = currentCueLang,
          )
        pos = nextTag.range.last + 1
        consumedUpTo = pos
        val isClosingTag = nextTag.groupValues[1] == "/"
        currentLang =
          if (isClosingTag) {
            null
          } else {
            extractNormalizedLangCode(nextTag.groupValues[2])
          }
        if (currentLang != null) {
          currentCueLang = null
        }
      } else {
        val tail = processable.substring(pos)
        if (isFinal) {
          currentCueLang =
            appendChunkedSegments(
              dest = segments,
              text = tail,
              languageCode = currentLang,
              includeIncompleteTail = true,
              conversationTargetLang = conversationTargetLang,
              sectionCueLang = currentCueLang,
            )
          consumedUpTo = unconsumedRaw.length
        } else {
          val sentenceChunks =
            TtsTextNormalizer.segmentTextIntoChunks(text = tail, includeIncompleteTail = false)
          val chunks =
            if (
              sentenceChunks.isEmpty() &&
                hasUnclosedQuote(tail) &&
                tail.length < MAX_HELD_UNCLOSED_QUOTE_CHARS
            ) {
              emptyList()
            } else {
              TtsTextNormalizer.segmentTextForLiveStreaming(
                text = tail,
                maxUnpunctuatedChars = maxUnpunctuatedChars,
              )
            }
          if (chunks.isNotEmpty()) {
            for (chunk in chunks) {
              if (TtsTextNormalizer.hasSpeakableContent(chunk.cleanSpokenText)) {
                currentCueLang =
                  appendAutoDetectedUntaggedOrExplicit(
                    dest = segments,
                    text = chunk.text,
                    explicitLang = currentLang,
                    conversationTargetLang = conversationTargetLang,
                    sectionCueLang = currentCueLang,
                  )
              }
            }
            consumedUpTo = pos + chunks.last().endIndex
          }
        }
        break
      }
    }

    if (isFinal && consumedUpTo < unconsumedRaw.length) {
      consumedUpTo = unconsumedRaw.length
    }

    return StreamingConsumeResult(
      segments = segments,
      consumedCharsDelta = consumedUpTo,
      nextActiveLangCode = if (isFinal) null else currentLang,
      nextSectionCueLang = if (isFinal) null else currentCueLang,
    )
  }

  private fun appendChunkedSegments(
    dest: MutableList<LiveChatTtsSegment>,
    text: String,
    languageCode: String?,
    includeIncompleteTail: Boolean,
    conversationTargetLang: String?,
    sectionCueLang: String?,
  ): String? {
    if (text.isBlank()) return sectionCueLang
    val chunks =
      TtsTextNormalizer.segmentTextIntoChunks(
        text = text,
        includeIncompleteTail = includeIncompleteTail,
      )
    var nextCueLang = sectionCueLang
    for (chunk in chunks) {
      if (TtsTextNormalizer.hasSpeakableContent(chunk.cleanSpokenText)) {
        nextCueLang =
          appendAutoDetectedUntaggedOrExplicit(
            dest = dest,
            text = chunk.text,
            explicitLang = languageCode,
            conversationTargetLang = conversationTargetLang,
            sectionCueLang = nextCueLang,
          )
      }
    }
    return nextCueLang
  }

  private fun appendAutoDetectedUntaggedOrExplicit(
    dest: MutableList<LiveChatTtsSegment>,
    text: String,
    explicitLang: String?,
    conversationTargetLang: String?,
    sectionCueLang: String?,
  ): String? {
    if (explicitLang != null) {
      dest.add(LiveChatTtsSegment(text = text, languageCode = explicitLang))
      return null
    }
    val split =
      splitUntaggedMultiLanguageWithState(
        text = text,
        conversationTargetLang = conversationTargetLang,
        sectionCueLang = sectionCueLang,
      )
    dest.addAll(split.first)
    return split.second
  }

  /**
   * Splits an untagged sentence into [LiveChatTtsSegment]s when it contains non-Latin scripts,
   * colon-introduced foreign spans (e.g., `"And in French, you could say: Bonjour..."`), foreign
   * quoted translations paired with a language cue, or whole foreign Latin-script sentences.
   */
  internal fun splitUntaggedMultiLanguageText(
    text: String,
    conversationTargetLang: String? = null,
    sectionCueLang: String? = null,
  ): List<LiveChatTtsSegment> =
    splitUntaggedMultiLanguageWithState(text, conversationTargetLang, sectionCueLang).first

  private fun splitUntaggedMultiLanguageWithState(
    text: String,
    conversationTargetLang: String? = null,
    sectionCueLang: String? = null,
  ): Pair<List<LiveChatTtsSegment>, String?> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList<LiveChatTtsSegment>() to sectionCueLang

    val sentenceCue = detectLanguageCue(trimmed)
    val quoteHint = sentenceCue ?: sectionCueLang ?: conversationTargetLang
    val quoteMatches = QUOTED_SPAN_REGEX.findAll(trimmed).toList()

    // 1. Handle quoted spans paired with an explicit cue or detected foreign language.
    if (quoteMatches.isNotEmpty()) {
      val result = mutableListOf<LiveChatTtsSegment>()
      var cursor = 0
      var splitAnyQuote = false
      var nextCue = sectionCueLang
      for (match in quoteMatches) {
        val inner =
          match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim().orEmpty()
        if (inner.isEmpty() || !TtsTextNormalizer.hasSpeakableContent(inner)) continue
        val innerScriptLang = detectScriptLanguage(inner)
        val innerLatinLang = detectExplicitLatinLanguage(inner)
        val beforeQuote = trimmed.substring(0, match.range.first)
        val effectiveQuoteLang =
          when {
            innerScriptLang != null -> innerScriptLang
            innerLatinLang != null -> innerLatinLang
            quoteHint != null &&
              quoteHint != "en-US" &&
              !isLikelyEnglishSourceQuote(beforeQuote, inner) -> quoteHint
            else -> null
          }
        if (effectiveQuoteLang != null) {
          splitAnyQuote = true
          nextCue = effectiveQuoteLang
          val before = trimmed.substring(cursor, match.range.first).trim()
          if (before.isNotEmpty() && TtsTextNormalizer.hasSpeakableContent(before)) {
            appendScriptOrWholeSegments(result, before, explicitLang = null)
          }
          appendScriptOrWholeSegments(result, inner, explicitLang = effectiveQuoteLang)
          cursor = match.range.last + 1
        }
      }
      if (splitAnyQuote) {
        if (cursor < trimmed.length) {
          val after = trimmed.substring(cursor).trim()
          if (after.isNotEmpty() && TtsTextNormalizer.hasSpeakableContent(after)) {
            appendScriptOrWholeSegments(result, after, explicitLang = null)
          }
        }
        return result to nextCue
      }
    }

    // 2. Handle colon-introduced language sections such as:
    //    "And in French, you could say: Bonjour, je m'appelle Peter."
    //    or line-ending "And in French, you could say:"
    val colonIndex = trimmed.indexOf(':')
    if (colonIndex >= 0) {
      val beforeColonWithPunct = trimmed.substring(0, colonIndex + 1).trim()
      val cueBeforeColon = detectLanguageCue(beforeColonWithPunct)
      if (cueBeforeColon != null) {
        val result = mutableListOf<LiveChatTtsSegment>()
        if (TtsTextNormalizer.hasSpeakableContent(beforeColonWithPunct)) {
          result.add(LiveChatTtsSegment(text = beforeColonWithPunct, languageCode = null))
        }
        val afterColon = trimmed.substring(colonIndex + 1).trim()
        if (afterColon.isNotEmpty() && TtsTextNormalizer.hasSpeakableContent(afterColon)) {
          val afterDetected =
            detectScriptLanguage(afterColon)
              ?: detectExplicitLatinLanguage(afterColon)
              ?: cueBeforeColon
          result.add(LiveChatTtsSegment(text = afterColon, languageCode = afterDetected))
          return result to afterDetected
        }
        return result to cueBeforeColon
      }
    }

    // 3. Handle unquoted non-Latin scripts or full-sentence Latin detection + active section cue.
    val scriptRuns = splitByNonLatinScripts(trimmed)
    if (scriptRuns.size > 1 || (scriptRuns.size == 1 && scriptRuns[0].languageCode != null)) {
      val lastScriptLang = scriptRuns.lastOrNull { it.languageCode != null }?.languageCode
      return scriptRuns to (lastScriptLang ?: sectionCueLang)
    }

    val latinDetected = detectExplicitLatinLanguage(trimmed)
    if (latinDetected != null) {
      return listOf(LiveChatTtsSegment(text = trimmed, languageCode = latinDetected)) to latinDetected
    }

    // If we are inside an active section cue (e.g., after "And in French, you could say:") and
    // this sentence is not clearly English, keep routing it under the section cue; otherwise clear
    // the cue when English resumes.
    if (sectionCueLang != null && !isLikelyEnglishSentence(trimmed)) {
      return listOf(LiveChatTtsSegment(text = trimmed, languageCode = sectionCueLang)) to
        sectionCueLang
    }

    val updatedCue = sentenceCue ?: if (isLikelyEnglishSentence(trimmed)) null else sectionCueLang
    return listOf(LiveChatTtsSegment(text = trimmed, languageCode = null)) to updatedCue
  }

  private fun appendScriptOrWholeSegments(
    dest: MutableList<LiveChatTtsSegment>,
    text: String,
    explicitLang: String?,
  ) {
    if (explicitLang != null) {
      dest.add(LiveChatTtsSegment(text = text, languageCode = explicitLang))
      return
    }
    val scriptRuns = splitByNonLatinScripts(text)
    if (scriptRuns.size > 1 || (scriptRuns.size == 1 && scriptRuns[0].languageCode != null)) {
      dest.addAll(scriptRuns)
      return
    }
    val latinDetected = detectExplicitLatinLanguage(text)
    dest.add(LiveChatTtsSegment(text = text, languageCode = latinDetected))
  }

  private fun detectScriptLanguage(text: String): String? {
    var hasKana = false
    var hasHangul = false
    var hasHan = false
    var hasCyrillic = false
    var hasArabic = false
    var hasDevanagari = false
    var hasThai = false
    var i = 0
    while (i < text.length) {
      val cp = text.codePointAt(i)
      i += Character.charCount(cp)
      val block = Character.UnicodeBlock.of(cp) ?: continue
      when (block) {
        Character.UnicodeBlock.HIRAGANA,
        Character.UnicodeBlock.KATAKANA,
        Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS -> hasKana = true
        Character.UnicodeBlock.HANGUL_SYLLABLES,
        Character.UnicodeBlock.HANGUL_JAMO,
        Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO -> hasHangul = true
        Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS,
        Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A,
        Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS -> hasHan = true
        Character.UnicodeBlock.CYRILLIC,
        Character.UnicodeBlock.CYRILLIC_SUPPLEMENTARY -> hasCyrillic = true
        Character.UnicodeBlock.ARABIC,
        Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A,
        Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B -> hasArabic = true
        Character.UnicodeBlock.DEVANAGARI -> hasDevanagari = true
        Character.UnicodeBlock.THAI -> hasThai = true
        else -> {}
      }
    }
    return when {
      hasKana -> "ja-JP"
      hasHangul -> "ko-KR"
      hasHan -> "zh-CN"
      hasCyrillic -> "ru-RU"
      hasArabic -> "ar"
      hasDevanagari -> "hi-IN"
      hasThai -> "th-TH"
      else -> null
    }
  }

  private fun splitByNonLatinScripts(text: String): List<LiveChatTtsSegment> {
    val result = mutableListOf<LiveChatTtsSegment>()
    val current = StringBuilder()
    var currentLang: String? = null
    var initialized = false

    var i = 0
    while (i < text.length) {
      val cp = text.codePointAt(i)
      val charCount = Character.charCount(cp)
      val block = Character.UnicodeBlock.of(cp)
      val charLang =
        when (block) {
          Character.UnicodeBlock.HIRAGANA,
          Character.UnicodeBlock.KATAKANA,
          Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS -> "ja-JP"
          Character.UnicodeBlock.HANGUL_SYLLABLES,
          Character.UnicodeBlock.HANGUL_JAMO,
          Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO -> "ko-KR"
          Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS,
          Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A,
          Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS -> "zh-CN"
          Character.UnicodeBlock.CYRILLIC,
          Character.UnicodeBlock.CYRILLIC_SUPPLEMENTARY -> "ru-RU"
          Character.UnicodeBlock.ARABIC,
          Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A,
          Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B -> "ar"
          Character.UnicodeBlock.DEVANAGARI -> "hi-IN"
          Character.UnicodeBlock.THAI -> "th-TH"
          else -> null
        }

      val isNeutral =
        !Character.isLetterOrDigit(cp) &&
          (block == Character.UnicodeBlock.BASIC_LATIN ||
            block == Character.UnicodeBlock.GENERAL_PUNCTUATION ||
            block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION)

      val effectiveLang =
        if (isNeutral && initialized) {
          currentLang
        } else {
          charLang
        }

      if (!initialized) {
        currentLang = effectiveLang
        initialized = true
      } else if (effectiveLang != currentLang && !isNeutral) {
        val flushed = current.toString().trim()
        if (flushed.isNotEmpty() && TtsTextNormalizer.hasSpeakableContent(flushed)) {
          result.add(LiveChatTtsSegment(flushed, currentLang))
        }
        current.clear()
        currentLang = effectiveLang
      }
      current.appendCodePoint(cp)
      i += charCount
    }

    val remaining = current.toString().trim()
    if (remaining.isNotEmpty() && TtsTextNormalizer.hasSpeakableContent(remaining)) {
      result.add(LiveChatTtsSegment(remaining, currentLang))
    }

    // Merge adjacent ja-JP and zh-CN (Kanji inside a Japanese sentence stays ja-JP).
    if (result.any { it.languageCode == "ja-JP" } && result.any { it.languageCode == "zh-CN" }) {
      val merged = mutableListOf<LiveChatTtsSegment>()
      for (seg in result) {
        val normalizedLang = if (seg.languageCode == "zh-CN") "ja-JP" else seg.languageCode
        val prev = merged.lastOrNull()
        if (prev != null && prev.languageCode == normalizedLang) {
          merged[merged.lastIndex] = prev.copy(text = "${prev.text}${seg.text}")
        } else {
          merged.add(seg.copy(languageCode = normalizedLang))
        }
      }
      return merged
    }
    return result
  }

  /**
   * Detects Latin-script non-English languages (German, French, Spanish, Italian, Portuguese, Dutch)
   * using unambiguous diacritics, apostrophe elisions (`m'appelle`, `d'expérience`), and
   * high-frequency stopwords vs English stopwords.
   */
  internal fun detectExplicitLatinLanguage(text: String): String? {
    val rawWords =
      text
        .lowercase(Locale.ROOT)
        .split(WORD_SPLIT_REGEX)
        .map { it.trim('\'', '\u2019', ' ') }
        .filter { it.isNotEmpty() }
    if (rawWords.isEmpty()) return null

    var englishScore = 0
    for (w in rawWords) {
      if (w in SOURCE_ENGLISH_WORDS) {
        englishScore += 2
      }
    }

    val normalizedTokens = mutableListOf<String>()
    var frenchElisionBonus = 0
    for (w in rawWords) {
      if (w !in SOURCE_ENGLISH_WORDS && ELISION_PREFIX_REGEX.containsMatchIn(w)) {
        val stem = ELISION_PREFIX_REGEX.replaceFirst(w, "")
        if (stem.length >= 2) {
          normalizedTokens.add(stem)
          frenchElisionBonus += 2
          continue
        }
      }
      normalizedTokens.add(w)
    }

    val scores = mutableMapOf<String, Int>()
    for ((lang, stopWords) in LATIN_STOPWORDS) {
      var s = 0
      for (w in normalizedTokens) {
        if (w in stopWords) {
          s += 3
        }
      }
      scores[lang] = s
    }
    if (frenchElisionBonus > 0 && (scores["fr-FR"] ?: 0) > 0) {
      scores["fr-FR"] = (scores["fr-FR"] ?: 0) + frenchElisionBonus
    }

    // Distinct character signals.
    if (text.any { it == 'ß' || it == 'ä' || it == 'ö' || it == 'ü' || it == 'Ä' || it == 'Ö' || it == 'Ü' }) {
      scores["de-DE"] = (scores["de-DE"] ?: 0) + 4
    }
    if (text.any { it == 'ñ' || it == '¿' || it == '¡' || it == 'á' || it == 'í' || it == 'ó' || it == 'ú' }) {
      scores["es-ES"] = (scores["es-ES"] ?: 0) + 3
    }
    if (text.any { it == 'ç' || it == 'œ' || it == 'ê' || it == 'è' || it == 'à' || it == 'ù' || it == 'î' || it == 'û' || it == 'é' }) {
      scores["fr-FR"] = (scores["fr-FR"] ?: 0) + 3
    }
    if (text.any { it == 'ã' || it == 'õ' }) {
      scores["pt-BR"] = (scores["pt-BR"] ?: 0) + 4
    }

    val best = scores.maxByOrNull { it.value } ?: return null
    if (best.value < 3) return null
    return if (best.value > englishScore) best.key else null
  }

  private fun isLikelyEnglishSentence(text: String): Boolean {
    val words =
      text
        .lowercase(Locale.ROOT)
        .split(WORD_SPLIT_REGEX)
        .map { it.trim('\'', '\u2019', ' ') }
        .filter { it.isNotEmpty() }
    if (words.isEmpty()) return false
    val englishHits = words.count { it in SOURCE_ENGLISH_WORDS }
    return englishHits >= 2
  }

  private fun isLikelyEnglishSourceQuote(beforeQuote: String, inner: String): Boolean {
    val trimmedBefore = beforeQuote.trim().lowercase(Locale.ROOT)
    val looksLikeSourcePrompt =
      trimmedBefore.endsWith("to say") ||
        trimmedBefore.endsWith("translate") ||
        trimmedBefore.endsWith("phrase")
    val words =
      inner
        .lowercase(Locale.ROOT)
        .split(WORD_SPLIT_REGEX)
        .filter { it.isNotEmpty() }
    if (words.isEmpty()) return false
    val englishHits = words.count { it in SOURCE_ENGLISH_WORDS }
    return looksLikeSourcePrompt && englishHits * 2 >= words.size
  }

  private fun hasUnclosedQuote(text: String): Boolean {
    if (text.count { it == '"' } % 2 == 1) return true
    if (text.count { it == '\u201E' } > text.count { it == '\u201C' }) return true
    if (text.count { it == '\u201C' } > text.count { it == '\u201D' } && !text.contains('\u201E')) {
      return true
    }
    if (text.count { it == '«' } > text.count { it == '»' }) return true
    if (text.count { it == '「' } > text.count { it == '」' }) return true
    return false
  }

  private fun extractNormalizedLangCode(attributesText: String): String? {
    val attrMatch = CODE_ATTR_REGEX.find(attributesText)
    if (attrMatch != null) {
      return normalizeLanguageCode(attrMatch.groupValues[1])
    }
    val bareMatch = BARE_LANG_ARG_REGEX.find(attributesText)
    return if (bareMatch != null) normalizeLanguageCode(bareMatch.groupValues[1]) else null
  }
}
