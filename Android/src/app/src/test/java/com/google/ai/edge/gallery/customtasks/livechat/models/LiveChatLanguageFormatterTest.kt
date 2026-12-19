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
  fun normalizeLanguageCode_handlesIsoCodesRegionalTagsAndUndetermined() {
    assertEquals("de-DE", LiveChatLanguageFormatter.normalizeLanguageCode("de"))
    assertEquals("de-DE", LiveChatLanguageFormatter.normalizeLanguageCode("de_de"))
    assertEquals("en-GB", LiveChatLanguageFormatter.normalizeLanguageCode("en_gb"))
    assertEquals("fr-FR", LiveChatLanguageFormatter.normalizeLanguageCode("FR"))
    assertEquals("zh-CN", LiveChatLanguageFormatter.normalizeLanguageCode("cmn"))
    assertEquals("id-ID", LiveChatLanguageFormatter.normalizeLanguageCode("in"))
    assertEquals("id-ID", LiveChatLanguageFormatter.normalizeLanguageCode("id"))
    assertNull(LiveChatLanguageFormatter.normalizeLanguageCode("und"))
    assertNull(LiveChatLanguageFormatter.normalizeLanguageCode("hi-Latn"))
    assertNull(LiveChatLanguageFormatter.normalizeLanguageCode("ja-Latn"))
    assertNull(LiveChatLanguageFormatter.normalizeLanguageCode("   "))
  }

  @Test
  fun splitSentenceByCommonSymbols_splitsMultiLanguageClausesQuotesAndScripts() {
    assertEquals(
      listOf("In German,", "you say:", "Guten Morgen!", "And in French,", "Bonjour,", "comment ça va?"),
      LiveChatLanguageFormatter.splitSentenceByCommonSymbols(
        "In German, you say: \"Guten Morgen!\" And in French, \"Bonjour, comment ça va?\""
      ),
    )

    assertEquals(
      listOf("You can say", "Guten Morgen", "in German,", "or", "Bonjour", "in French."),
      LiveChatLanguageFormatter.splitSentenceByCommonSymbols(
        "You can say \"Guten Morgen\" in German, or \"Bonjour\" in French."
      ),
    )

    assertEquals(
      listOf("Hello", "你好", "こんにちは"),
      LiveChatLanguageFormatter.splitSentenceByCommonSymbols("Hello 你好 こんにちは"),
    )

    assertEquals(
      listOf("今日はいい天気ですね。", "明天见！"),
      LiveChatLanguageFormatter.splitSentenceByCommonSymbols("今日はいい天気ですね。明天见！"),
    )
  }

  @Test
  fun splitSentenceByCommonSymbols_preservesNumbersTimesAndAbbreviations() {
    assertEquals(
      listOf("Dr. Smith paid 1,000 dollars at 10:30 for 3.14 kg."),
      LiveChatLanguageFormatter.splitSentenceByCommonSymbols(
        "Dr. Smith paid 1,000 dollars at 10:30 for 3.14 kg."
      ),
    )
  }

  @Test
  fun consumeStreamingSegments_emitsSymbolSplitChunksIncrementallyWithoutLangTags() {
    val tokens =
      listOf(
        "Sure! In German, ",
        "you say: Guten ",
        "Morgen! And in",
        " French, Bonjour. Ho",
        "pe that helps.",
      )

    val emitted = mutableListOf<LiveChatTtsSegment>()
    val buffer = StringBuilder()
    var consumedChars = 0

    for (token in tokens) {
      buffer.append(token)
      val accumulated = buffer.toString()
      if (accumulated.length > consumedChars) {
        val res =
          LiveChatLanguageFormatter.consumeStreamingSegments(
            unconsumedRaw = accumulated.substring(consumedChars),
            maxUnpunctuatedChars = TtsTextNormalizer.LIVE_STREAMING_CLAUSE_TRIGGER_CHARS,
            isFinal = false,
          )
        emitted.addAll(res.segments)
        consumedChars += res.consumedCharsDelta
      }
    }

    if (buffer.length > consumedChars) {
      val finalRes =
        LiveChatLanguageFormatter.consumeStreamingSegments(
          unconsumedRaw = buffer.substring(consumedChars),
          maxUnpunctuatedChars = TtsTextNormalizer.LIVE_STREAMING_CONTINUATION_CLAUSE_TRIGGER_CHARS,
          isFinal = true,
        )
      emitted.addAll(finalRes.segments)
    }

    assertEquals(
      listOf(
        LiveChatTtsSegment("Sure!", null),
        LiveChatTtsSegment("In German,", null),
        LiveChatTtsSegment("you say:", null),
        LiveChatTtsSegment("Guten Morgen!", null),
        LiveChatTtsSegment("And in French,", null),
        LiveChatTtsSegment("Bonjour.", null),
        LiveChatTtsSegment("Hope that helps.", null),
      ),
      emitted,
    )
  }

  @Test
  fun consumeStreamingSegments_handlesMultilingualTerminators() {
    val res =
      LiveChatLanguageFormatter.consumeStreamingSegments(
        unconsumedRaw = "こんにちは！今日は元気ですか？ trailing",
        maxUnpunctuatedChars = TtsTextNormalizer.LIVE_STREAMING_CLAUSE_TRIGGER_CHARS,
        isFinal = false,
      )
    assertEquals(
      listOf(LiveChatTtsSegment("こんにちは！", null), LiveChatTtsSegment("今日は元気ですか？", null)),
      res.segments,
    )
    assertEquals("こんにちは！今日は元気ですか？".length, res.consumedCharsDelta)
  }
}
