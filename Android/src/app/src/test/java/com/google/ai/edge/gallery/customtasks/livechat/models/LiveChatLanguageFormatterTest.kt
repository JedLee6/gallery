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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveChatLanguageFormatterTest {

  @Test
  fun normalizeLanguageCode_handlesShortCodesAndRegionalTags() {
    assertEquals("de-DE", LiveChatLanguageFormatter.normalizeLanguageCode("de"))
    assertEquals("de-DE", LiveChatLanguageFormatter.normalizeLanguageCode("de_de"))
    assertEquals("en-GB", LiveChatLanguageFormatter.normalizeLanguageCode("en_gb"))
    assertEquals("fr-FR", LiveChatLanguageFormatter.normalizeLanguageCode("FR"))
    assertEquals("zh-CN", LiveChatLanguageFormatter.normalizeLanguageCode("cmn"))
    assertNull(LiveChatLanguageFormatter.normalizeLanguageCode("   "))
  }

  @Test
  fun formatDisplayText_stripsTagsAndHidesTrailingPartialTagWhileStreaming() {
    val streamingWithPartial = "In German you say <lang code=\"de-DE\">Guten Morgen.</lang> And </la"
    assertEquals(
      "In German you say Guten Morgen. And ",
      LiveChatLanguageFormatter.formatDisplayText(streamingWithPartial, isComplete = false),
    )

    val completeWithTags = "  In German: <lang code=\"de-DE\">Guten Morgen!</lang> See you soon.  "
    assertEquals(
      "In German: Guten Morgen! See you soon.",
      LiveChatLanguageFormatter.formatDisplayText(completeWithTags, isComplete = true),
    )
  }

  @Test
  fun consumeStreamingSegments_incrementalTokenStreamRoutesLanguagesCleanly() {
    val fullResponse =
      "Sure! In German, you say <lang code=\"de-DE\">Guten Morgen!</lang> And in French, <lang code=\"fr\">Bonjour.</lang> Hope that helps."
    val tokens = listOf(
      "Sure! In German, ",
      "you say <la",
      "ng code=\"de-DE\">Guten ",
      "Morgen!</lang> And in",
      " French, <lang code=\"fr\">Bonjour.</lang> Ho",
      "pe that helps.",
    )

    val emitted = mutableListOf<LiveChatTtsSegment>()
    val buffer = StringBuilder()
    var consumedChars = 0
    var activeLang: String? = null

    for (token in tokens) {
      buffer.append(token)
      val accumulated = buffer.toString()
      if (accumulated.length > consumedChars) {
        val res =
          LiveChatLanguageFormatter.consumeStreamingSegments(
            unconsumedRaw = accumulated.substring(consumedChars),
            activeLangCode = activeLang,
            maxUnpunctuatedChars = TtsTextNormalizer.LIVE_STREAMING_CLAUSE_TRIGGER_CHARS,
            isFinal = false,
          )
        emitted.addAll(res.segments)
        consumedChars += res.consumedCharsDelta
        activeLang = res.nextActiveLangCode
      }
    }

    if (buffer.length > consumedChars) {
      val finalRes =
        LiveChatLanguageFormatter.consumeStreamingSegments(
          unconsumedRaw = buffer.substring(consumedChars),
          activeLangCode = activeLang,
          maxUnpunctuatedChars = TtsTextNormalizer.LIVE_STREAMING_CONTINUATION_CLAUSE_TRIGGER_CHARS,
          isFinal = true,
        )
      emitted.addAll(finalRes.segments)
    }

    assertEquals(fullResponse, buffer.toString())
    assertEquals(
      listOf(
        LiveChatTtsSegment("Sure!", null),
        LiveChatTtsSegment("In German, you say", null),
        LiveChatTtsSegment("Guten Morgen!", "de-DE"),
        LiveChatTtsSegment("And in French,", null),
        LiveChatTtsSegment("Bonjour.", "fr-FR"),
        LiveChatTtsSegment("Hope that helps.", null),
      ),
      emitted,
    )
  }

  @Test
  fun consumeStreamingSegments_longUnclosedLangSpanPreservesActiveLangAcrossSentences() {
    val part1 = "<lang code=\"de-DE\">Guten Morgen. Wie geht es dir"
    val res1 =
      LiveChatLanguageFormatter.consumeStreamingSegments(
        unconsumedRaw = part1,
        activeLangCode = null,
        maxUnpunctuatedChars = 60,
        isFinal = false,
      )
    assertEquals(listOf(LiveChatTtsSegment("Guten Morgen.", "de-DE")), res1.segments)
    assertEquals("de-DE", res1.nextActiveLangCode)

    val part2 = part1.substring(res1.consumedCharsDelta) + " heute?</lang> Ready!"
    val res2 =
      LiveChatLanguageFormatter.consumeStreamingSegments(
        unconsumedRaw = part2,
        activeLangCode = res1.nextActiveLangCode,
        maxUnpunctuatedChars = 60,
        isFinal = true,
      )
    assertEquals(
      listOf(
        LiveChatTtsSegment("Wie geht es dir heute?", "de-DE"),
        LiveChatTtsSegment("Ready!", null),
      ),
      res2.segments,
    )
    assertNull(res2.nextActiveLangCode)
  }

  @Test
  fun consumeStreamingSegments_untaggedSingleLanguagePassesThroughWithNullLocale() {
    val res =
      LiveChatLanguageFormatter.consumeStreamingSegments(
        unconsumedRaw = "Hello there. Everything sounds great today.",
        activeLangCode = null,
        maxUnpunctuatedChars = 60,
        isFinal = true,
      )
    assertEquals(
      listOf(
        LiveChatTtsSegment("Hello there.", null),
        LiveChatTtsSegment("Everything sounds great today.", null),
      ),
      res.segments,
    )
  }

  @Test
  fun consumeStreamingSegments_untaggedScreenshotGermanQuoteCase_routesQuoteToGerman() {
    val tokens = listOf("You would say ", "\"Nest, treffen ", "Sie sich\" in ", "German.")
    val emitted = mutableListOf<LiveChatTtsSegment>()
    val buffer = StringBuilder()
    var consumedChars = 0
    var activeLang: String? = null
    val userHint = LiveChatLanguageFormatter.detectLanguageCue("How do you say Nest to meet you in German?")

    for (token in tokens) {
      buffer.append(token)
      val accumulated = buffer.toString()
      if (accumulated.length > consumedChars) {
        val res =
          LiveChatLanguageFormatter.consumeStreamingSegments(
            unconsumedRaw = accumulated.substring(consumedChars),
            activeLangCode = activeLang,
            maxUnpunctuatedChars = 40,
            isFinal = false,
            conversationTargetLang = userHint,
          )
        emitted.addAll(res.segments)
        consumedChars += res.consumedCharsDelta
        activeLang = res.nextActiveLangCode
      }
    }

    if (buffer.length > consumedChars) {
      val finalRes =
        LiveChatLanguageFormatter.consumeStreamingSegments(
          unconsumedRaw = buffer.substring(consumedChars),
          activeLangCode = activeLang,
          maxUnpunctuatedChars = 40,
          isFinal = true,
          conversationTargetLang = userHint,
        )
      emitted.addAll(finalRes.segments)
    }

    assertEquals(
      listOf(
        LiveChatTtsSegment("You would say", null),
        LiveChatTtsSegment("Nest, treffen Sie sich", "de-DE"),
        LiveChatTtsSegment("in German.", null),
      ),
      emitted,
    )
  }

  @Test
  fun splitUntaggedMultiLanguageText_handlesEnglishSourceQuoteAndUnquotedGermanAndJapanese() {
    val twoQuotes =
      LiveChatLanguageFormatter.splitUntaggedMultiLanguageText(
        "To say \"nice to meet you\" in German, say \"Freut mich.\"",
        conversationTargetLang = "de-DE",
      )
    assertEquals(
      listOf(
        LiveChatTtsSegment("To say \"nice to meet you\" in German, say", null),
        LiveChatTtsSegment("Freut mich.", "de-DE"),
      ),
      twoQuotes,
    )

    val unquotedGerman =
      LiveChatLanguageFormatter.splitUntaggedMultiLanguageText(
        "Guten Morgen! Wie geht es Ihnen heute?",
      )
    assertEquals(
      listOf(LiveChatTtsSegment("Guten Morgen! Wie geht es Ihnen heute?", "de-DE")),
      unquotedGerman,
    )

    val mixedJapanese =
      LiveChatLanguageFormatter.splitUntaggedMultiLanguageText(
        "In Japanese you say おはようございます.",
      )
    assertEquals(
      listOf(
        LiveChatTtsSegment("In Japanese you say", null),
        LiveChatTtsSegment("おはようございます.", "ja-JP"),
      ),
      mixedJapanese,
    )
  }

  @Test
  fun consumeStreamingSegments_untaggedSpanishAndFrenchWithColonAndContractions_routesCorrectly() {
    val tokens =
      listOf(
        "In Spanish, you could say:\n",
        "Hola, mi nombre es Peter. ",
        "Soy ingeniero de software con seis años de experiencia.\n\n",
        "And in French, you could say: ",
        "Bonjour, je m'appelle ",
        "Peter. Je suis ingénieur ",
        "logiciel avec six ans d'expérience.\n\n",
        "Let me know if you have ",
        "any other sentences you'd like translated!",
      )

    val emitted = mutableListOf<LiveChatTtsSegment>()
    val buffer = StringBuilder()
    var consumedChars = 0
    var activeLang: String? = null
    var sectionCue: String? = null
    val userHint =
      LiveChatLanguageFormatter.detectLanguageCue(
        "Translate Hello my name is Peter into Spanish and French"
      )

    for (token in tokens) {
      buffer.append(token)
      val accumulated = buffer.toString()
      if (accumulated.length > consumedChars) {
        val res =
          LiveChatLanguageFormatter.consumeStreamingSegments(
            unconsumedRaw = accumulated.substring(consumedChars),
            activeLangCode = activeLang,
            maxUnpunctuatedChars = 95,
            isFinal = false,
            conversationTargetLang = userHint,
            sectionCueLang = sectionCue,
          )
        emitted.addAll(res.segments)
        consumedChars += res.consumedCharsDelta
        activeLang = res.nextActiveLangCode
        sectionCue = res.nextSectionCueLang
      }
    }

    if (buffer.length > consumedChars) {
      val finalRes =
        LiveChatLanguageFormatter.consumeStreamingSegments(
          unconsumedRaw = buffer.substring(consumedChars),
          activeLangCode = activeLang,
          maxUnpunctuatedChars = 180,
          isFinal = true,
          conversationTargetLang = userHint,
          sectionCueLang = sectionCue,
        )
      emitted.addAll(finalRes.segments)
    }

    assertEquals(
      listOf(
        LiveChatTtsSegment("In Spanish, you could say:", null),
        LiveChatTtsSegment("Hola, mi nombre es Peter.", "es-ES"),
        LiveChatTtsSegment("Soy ingeniero de software con seis años de experiencia.", "es-ES"),
        LiveChatTtsSegment("And in French, you could say:", null),
        LiveChatTtsSegment("Bonjour, je m'appelle Peter.", "fr-FR"),
        LiveChatTtsSegment("Je suis ingénieur logiciel avec six ans d'expérience.", "fr-FR"),
        LiveChatTtsSegment(
          "Let me know if you have any other sentences you'd like translated!",
          null,
        ),
      ),
      emitted,
    )
  }
}
