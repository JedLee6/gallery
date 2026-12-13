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

package com.google.ai.edge.gallery.services.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsTextNormalizerLiveStreamingTest {

  @Test
  fun hasSpeakableContent_rejectsPurePunctuationAndWhitespace() {
    assertFalse(TtsTextNormalizer.hasSpeakableContent(""))
    assertFalse(TtsTextNormalizer.hasSpeakableContent("   ... --- ***  "))
    assertFalse(TtsTextNormalizer.hasSpeakableContent("？！。"))
    assertTrue(TtsTextNormalizer.hasSpeakableContent("Hi!"))
    assertTrue(TtsTextNormalizer.hasSpeakableContent("42"))
    assertTrue(TtsTextNormalizer.hasSpeakableContent("你好，"))
  }

  @Test
  fun segmentTextForLiveStreaming_holdsShortCommaFragmentsUntilSentenceEnd() {
    val shortClause = "Yes, of course, I can look into"
    val chunks = TtsTextNormalizer.segmentTextForLiveStreaming(shortClause)
    assertTrue(chunks.isEmpty())
  }

  @Test
  fun segmentTextForLiveStreaming_flushesLongUnpunctuatedClauseAtNaturalDelimiter() {
    val streamingText =
      "Let me walk through the exact configuration steps carefully, because first you need to open the system settings"
    val chunks = TtsTextNormalizer.segmentTextForLiveStreaming(streamingText)
    assertEquals(1, chunks.size)
    assertEquals("Let me walk through the exact configuration steps carefully,", chunks[0].text)
    assertEquals(chunks[0].text, streamingText.substring(chunks[0].startIndex, chunks[0].endIndex))
  }

  @Test
  fun segmentTextForLiveStreaming_emitsCompletedSentencesAndFlushesLongTrailingClause() {
    val streamingText =
      "Got it! First let us inspect every jitter buffer in your streaming path carefully, and make sure we never drain early"
    val chunks = TtsTextNormalizer.segmentTextForLiveStreaming(streamingText)
    assertEquals(2, chunks.size)
    assertEquals("Got it!", chunks[0].text)
    assertEquals(
      "First let us inspect every jitter buffer in your streaming path carefully,",
      chunks[1].text,
    )
    assertEquals(chunks[1].text, streamingText.substring(chunks[1].startIndex, chunks[1].endIndex))
  }

  @Test
  fun segmentTextForLiveStreaming_doesNotSplitNumbersWithCommas() {
    val numberText = "There are roughly 1,000,000 samples in that long recording without pauses yet"
    val chunks = TtsTextNormalizer.segmentTextForLiveStreaming(numberText)
    assertTrue(chunks.isEmpty())
  }

  @Test
  fun trimExcessEndOfUtteranceSilenceRangeImpl_capsLongTrailingDigitalSilenceTo100ms() {
    val voiced = FloatArray(1_000) { 0.4f }
    val longSilenceTail = FloatArray(10_000) { 0.0f } // ~417 ms EOS silence
    val samples = voiced + longSilenceTail

    val range = trimExcessEndOfUtteranceSilenceRangeImpl(samples)
    assertEquals(0, range.first)
    assertEquals(1_000 + FINAL_UTTERANCE_PAUSE_SAMPLES - 1, range.last)
  }
}
