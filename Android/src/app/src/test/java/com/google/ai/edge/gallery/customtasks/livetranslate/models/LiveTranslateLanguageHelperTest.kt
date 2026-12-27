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

import com.google.ai.edge.gallery.customtasks.livetranslate.services.resolveLiveTranslateAsrLanguageConfig
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTranslateLanguageHelperTest {

  @Test
  fun resolveDirection_detectsGermanVsEnglishTurnsFromScreenshotExample() {
    val germanUtterance =
      "Hallo, ich bin Jay. 27 Jahre alt. Ich bin Softwareentwickler mit 6 Jahren Erfahrung."
    val first =
      LiveTranslateLanguageHelper.resolveDirection(
        utterance = germanUtterance,
        theirLanguage = Language.LANGUAGE_GERMAN,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        mode = LiveTranslateMode.CONVERSATION,
      )
    assertEquals(Language.LANGUAGE_GERMAN, first.sourceLanguage)
    assertEquals(Language.LANGUAGE_ENGLISH, first.targetLanguage)
    assertEquals(LiveTranslateSpeakerSide.THEIR_LANGUAGE, first.speakerSide)

    val englishUtterance = "Hi, my name is Emily. I'm 30 years old. Nice to meet you."
    val second =
      LiveTranslateLanguageHelper.resolveDirection(
        utterance = englishUtterance,
        theirLanguage = Language.LANGUAGE_GERMAN,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        mode = LiveTranslateMode.CONVERSATION,
        lastSpeakerSide = first.speakerSide,
      )
    assertEquals(Language.LANGUAGE_ENGLISH, second.sourceLanguage)
    assertEquals(Language.LANGUAGE_GERMAN, second.targetLanguage)
    assertEquals(LiveTranslateSpeakerSide.YOUR_LANGUAGE, second.speakerSide)
  }

  @Test
  fun resolveDirection_detectsCjkAndNonLatinScriptsAgainstEnglish() {
    val chineseTurn =
      LiveTranslateLanguageHelper.resolveDirection(
        utterance = "你好，我叫李军德。",
        theirLanguage = Language.LANGUAGE_CHINESE,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        mode = LiveTranslateMode.CONVERSATION,
      )
    assertEquals(Language.LANGUAGE_CHINESE, chineseTurn.sourceLanguage)
    assertEquals(Language.LANGUAGE_ENGLISH, chineseTurn.targetLanguage)

    val japaneseTurn =
      LiveTranslateLanguageHelper.resolveDirection(
        utterance = "こんにちは、お元気ですか？",
        theirLanguage = Language.LANGUAGE_JAPANESE,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        mode = LiveTranslateMode.CONVERSATION,
      )
    assertEquals(Language.LANGUAGE_JAPANESE, japaneseTurn.sourceLanguage)
    assertEquals(Language.LANGUAGE_ENGLISH, japaneseTurn.targetLanguage)
  }

  @Test
  fun resolveDirection_listeningModeAlwaysTranslatesTheirToYourLanguage() {
    val dir =
      LiveTranslateLanguageHelper.resolveDirection(
        utterance = "Hello, nice to meet you.",
        theirLanguage = Language.LANGUAGE_GERMAN,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        mode = LiveTranslateMode.LISTENING,
      )
    assertEquals(Language.LANGUAGE_GERMAN, dir.sourceLanguage)
    assertEquals(Language.LANGUAGE_ENGLISH, dir.targetLanguage)
    assertEquals(LiveTranslateSpeakerSide.THEIR_LANGUAGE, dir.speakerSide)
  }

  @Test
  fun resolveDirection_singleLocaleHintHonorsActiveSpeakerSide() {
    val dir =
      LiveTranslateLanguageHelper.resolveDirection(
        utterance = "OK",
        theirLanguage = Language.LANGUAGE_FRENCH,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        mode = LiveTranslateMode.CONVERSATION,
        singleLocaleActiveSide = LiveTranslateSpeakerSide.YOUR_LANGUAGE,
      )
    assertEquals(Language.LANGUAGE_ENGLISH, dir.sourceLanguage)
    assertEquals(Language.LANGUAGE_FRENCH, dir.targetLanguage)
    assertEquals(LiveTranslateSpeakerSide.YOUR_LANGUAGE, dir.speakerSide)
  }

  @Test
  fun resolveDirection_neutralUtteranceAlternatesSpeakerInAutoConversation() {
    val dir =
      LiveTranslateLanguageHelper.resolveDirection(
        utterance = "OK, 123",
        theirLanguage = Language.LANGUAGE_GERMAN,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        mode = LiveTranslateMode.CONVERSATION,
        lastSpeakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE,
      )
    assertEquals(LiveTranslateSpeakerSide.YOUR_LANGUAGE, dir.speakerSide)
    assertEquals(Language.LANGUAGE_ENGLISH, dir.sourceLanguage)
    assertEquals(Language.LANGUAGE_GERMAN, dir.targetLanguage)
  }

  @Test
  fun buildAndSanitizeTranslation_stripsUnrequestedWrapperTagsAndQuotes() {
    val prompt =
      LiveTranslateLanguageHelper.buildTranslationPrompt(
        sourceText = "Hallo, mein Name ist Emily.",
        sourceLanguage = Language.LANGUAGE_GERMAN,
        targetLanguage = Language.LANGUAGE_ENGLISH,
      )
    assertTrue(prompt.contains("German"))
    assertTrue(prompt.contains("English"))
    assertTrue(prompt.contains("<source_text>\nHallo, mein Name ist Emily.\n</source_text>"))

    val cleaned =
      LiveTranslateLanguageHelper.sanitizeTranslationOutput(
        rawOutput = "<translation>\"Hello, my name is Emily.\"</translation>",
        sourceText = "Hallo, mein Name ist Emily.",
      )
    assertEquals("Hello, my name is Emily.", cleaned)
  }

  @Test
  fun formatSessionStartTimestamp_includesYearMonthDayHourMinuteSecond() {
    val instant = Instant.parse("2026-12-26T19:54:03Z")
    val formatted =
      LiveTranslateLanguageHelper.formatSessionStartTimestamp(
        timestampMs = instant.toEpochMilli(),
        zoneId = ZoneOffset.UTC,
        locale = Locale.US,
      )
    assertEquals("2026-12-26 19:54:03", formatted)
    assertEquals("", LiveTranslateLanguageHelper.formatSessionStartTimestamp(0L))
  }

  @Test
  fun buildSessionTitle_collapsesWhitespaceWithoutArbitraryLengthCut() {
    val longUtterance =
      "First sentence transcribed in full.   Second line continues with a detailed explanation that spans multiple lines."
    assertEquals(
      "First sentence transcribed in full. Second line continues with a detailed explanation that spans multiple lines.",
      LiveTranslateLanguageHelper.buildSessionTitle(longUtterance),
    )
  }

  @Test
  fun resolveDirection_hybridPrefersConfidentAcousticLidEvenOnNeutralShortUtterance() {
    val dir =
      LiveTranslateLanguageHelper.resolveDirection(
        utterance = "Guten Morgen",
        theirLanguage = Language.LANGUAGE_GERMAN,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        mode = LiveTranslateMode.CONVERSATION,
        lastSpeakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE, // opposite alternation!
        asrDetectedLanguageCode = "de",
        asrDetectedConfidence = 0.91f,
      )
    assertEquals(Language.LANGUAGE_GERMAN, dir.sourceLanguage)
    assertEquals(Language.LANGUAGE_ENGLISH, dir.targetLanguage)
    assertEquals(LiveTranslateSpeakerSide.THEIR_LANGUAGE, dir.speakerSide)
  }

  @Test
  fun resolveDirection_hybridUsesMlKitCandidatePairAndIgnoresThirdLanguage() {
    val dir =
      LiveTranslateLanguageHelper.resolveDirection(
        utterance = "Guten Morgen Berlin",
        theirLanguage = Language.LANGUAGE_GERMAN,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        mode = LiveTranslateMode.CONVERSATION,
        lastSpeakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE,
        asrDetectedLanguageCode = "en",
        asrDetectedConfidence = 0.52f, // borderline/low acoustic hint
        textLanguageConfidences = mapOf("fr" to 0.95f, "de" to 0.84f, "en" to 0.11f),
      )
    assertEquals(Language.LANGUAGE_GERMAN, dir.sourceLanguage)
    assertEquals(Language.LANGUAGE_ENGLISH, dir.targetLanguage)
    assertEquals(LiveTranslateSpeakerSide.THEIR_LANGUAGE, dir.speakerSide)
  }

  @Test
  fun resolveDirection_hybridExclusiveScriptOverridesBorderlineAcousticMismatch() {
    val dir =
      LiveTranslateLanguageHelper.resolveDirection(
        utterance = "你好，请帮我翻译一下。",
        theirLanguage = Language.LANGUAGE_CHINESE,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        mode = LiveTranslateMode.CONVERSATION,
        asrDetectedLanguageCode = "en",
        asrDetectedConfidence = 0.70f,
      )
    assertEquals(Language.LANGUAGE_CHINESE, dir.sourceLanguage)
    assertEquals(Language.LANGUAGE_ENGLISH, dir.targetLanguage)
  }

  @Test
  fun resolveAsrLanguageConfig_wiresAutoAndCandidatePairForMultilingualConversation() {
    val convConfig =
      resolveLiveTranslateAsrLanguageConfig(
        controlMode = AsrLanguageControlMode.AUTO_OR_FORCED,
        isSingleLocaleEngine = false,
        mode = LiveTranslateMode.CONVERSATION,
        theirLanguage = Language.LANGUAGE_GERMAN,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        activeListeningLanguage = Language.LANGUAGE_GERMAN,
      )
    assertEquals(AsrDefaults.AUTO_DETECT_LANGUAGE_CODE, convConfig.languageCode)
    assertEquals(listOf("de-DE", "en-US"), convConfig.candidateLanguageCodes)

    val listeningConfig =
      resolveLiveTranslateAsrLanguageConfig(
        controlMode = AsrLanguageControlMode.AUTO_OR_FORCED,
        isSingleLocaleEngine = false,
        mode = LiveTranslateMode.LISTENING,
        theirLanguage = Language.LANGUAGE_GERMAN,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        activeListeningLanguage = Language.LANGUAGE_GERMAN,
      )
    assertEquals("de-DE", listeningConfig.languageCode)
    assertTrue(listeningConfig.candidateLanguageCodes.isEmpty())

    val forcedSingleConfig =
      resolveLiveTranslateAsrLanguageConfig(
        controlMode = AsrLanguageControlMode.FORCED_SINGLE,
        isSingleLocaleEngine = true,
        mode = LiveTranslateMode.CONVERSATION,
        theirLanguage = Language.LANGUAGE_GERMAN,
        yourLanguage = Language.LANGUAGE_ENGLISH,
        activeListeningLanguage = Language.LANGUAGE_ENGLISH,
      )
    assertEquals("en-US", forcedSingleConfig.languageCode)
    assertTrue(forcedSingleConfig.candidateLanguageCodes.isEmpty())

    // Any arbitrary chosen language pair (e.g. Japanese <-> French) passes both candidate locales.
    val jaFrConfig =
      resolveLiveTranslateAsrLanguageConfig(
        controlMode = AsrLanguageControlMode.AUTO_OR_FORCED,
        isSingleLocaleEngine = false,
        mode = LiveTranslateMode.TEXT_ONLY,
        theirLanguage = Language.LANGUAGE_JAPANESE,
        yourLanguage = Language.LANGUAGE_FRENCH,
        activeListeningLanguage = Language.LANGUAGE_JAPANESE,
      )
    assertEquals(AsrDefaults.AUTO_DETECT_LANGUAGE_CODE, jaFrConfig.languageCode)
    assertEquals(listOf("ja-JP", "fr-FR"), jaFrConfig.candidateLanguageCodes)
  }
}
