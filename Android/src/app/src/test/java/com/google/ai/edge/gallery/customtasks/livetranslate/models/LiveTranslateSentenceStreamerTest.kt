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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTranslateSentenceStreamerTest {

  @Test
  fun extractCompletedSentences_emitsConfirmedPunctuatedSentenceImmediately() {
    val sentences =
      LiveTranslateSentenceStreamer.extractCompletedSentences(
        remainingConfirmedText = "First sentence is done.",
        remainingFullText = "First sentence is done. Second clause still being spoken",
      )
    assertEquals(listOf("First sentence is done."), sentences)
  }

  @Test
  fun extractCompletedSentences_emitsInterimCompletedSentenceOnceNextSentenceStarts() {
    val sentences =
      LiveTranslateSentenceStreamer.extractCompletedSentences(
        remainingConfirmedText = "",
        remainingFullText = "Can you translate live? Yes, keep speaking the next sentence",
      )
    assertEquals(listOf("Can you translate live?"), sentences)
  }

  @Test
  fun extractCompletedSentences_waitsForIncompleteSentenceWithoutFollowupSpeech() {
    val sentences =
      LiveTranslateSentenceStreamer.extractCompletedSentences(
        remainingConfirmedText = "",
        remainingFullText = "Still speaking my first thought.",
      )
    assertTrue(sentences.isEmpty())
  }

  @Test
  fun extractCompletedSentences_respectsDecimalsAndAbbreviations() {
    val sentences =
      LiveTranslateSentenceStreamer.extractCompletedSentences(
        remainingConfirmedText = "Dr. Smith paid 3.14 dollars today. Thank you!",
        remainingFullText = "Dr. Smith paid 3.14 dollars today. Thank you! Next line",
      )
    assertEquals(listOf("Dr. Smith paid 3.14 dollars today.", "Thank you!"), sentences)
  }

  @Test
  fun stripDispatchedWords_stripsCompletedPrefixAndLeavesTailIntact() {
    val stripped =
      LiveTranslateSentenceStreamer.stripDispatchedWords(
        fullText = "First sentence done. Second sentence in progress",
        confirmedText = "First sentence done.",
        interimText = "Second sentence in progress",
        dispatchedWordCount = 3,
      )
    assertEquals("Second sentence in progress", stripped.remainingFullText)
    assertEquals("", stripped.remainingConfirmedText)
    assertEquals("Second sentence in progress", stripped.remainingInterimText)
  }

  @Test
  fun stripDispatchedWords_handlesMinorPunctuationRevisionInsideCommittedWords() {
    val stripped =
      LiveTranslateSentenceStreamer.stripDispatchedWords(
        fullText = "First, sentence done! Second clause now",
        confirmedText = "First, sentence done!",
        interimText = "Second clause now",
        dispatchedWordCount = 3,
      )
    assertEquals("Second clause now", stripped.remainingFullText)
    assertEquals("Second clause now", stripped.remainingInterimText)
  }
}
