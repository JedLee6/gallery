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

package com.google.ai.edge.gallery.customtasks.livechat.services

import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTtsSegment
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveChatTtsCoalescingTest {

  @Test
  fun coalesceReadyAudioStreamSegments_combinesSameLanguageWithinLimitAndPreservesOverflow() {
    val channel = Channel<LiveChatTtsSegment>(capacity = Channel.UNLIMITED)
    channel.trySend(LiveChatTtsSegment("Second sentence."))
    channel.trySend(LiveChatTtsSegment("   ...   ")) // Non-speakable skipped
    channel.trySend(LiveChatTtsSegment("Third sentence."))
    channel.trySend(
      LiveChatTtsSegment("Fourth very long sentence that pushes past the cap cleanly.")
    )

    val (coalesced, overflow) =
      coalesceReadyAudioStreamSegments(
        firstSegment = LiveChatTtsSegment("First sentence."),
        segmentChannel = channel,
        maxChars = 60,
      )

    assertEquals("First sentence. Second sentence. Third sentence.", coalesced)
    assertEquals(
      LiveChatTtsSegment("Fourth very long sentence that pushes past the cap cleanly."),
      overflow,
    )
    assertNull(channel.tryReceive().getOrNull())
  }

  @Test
  fun coalesceReadyAudioStreamSegments_stopsAtLanguageBoundary() {
    val channel = Channel<LiveChatTtsSegment>(capacity = Channel.UNLIMITED)
    channel.trySend(LiveChatTtsSegment("Here is the German phrase.", languageCode = "en-US"))
    channel.trySend(LiveChatTtsSegment("Guten Morgen!", languageCode = "de-DE"))

    val (coalesced, overflow) =
      coalesceReadyAudioStreamSegments(
        firstSegment = LiveChatTtsSegment("Sure.", languageCode = "en-US"),
        segmentChannel = channel,
        maxChars = 240,
      )

    assertEquals("Sure. Here is the German phrase.", coalesced)
    assertEquals(LiveChatTtsSegment("Guten Morgen!", languageCode = "de-DE"), overflow)
    assertNull(channel.tryReceive().getOrNull())
  }

  @Test
  fun coalesceReadyAudioStreamSegments_returnsImmediatelyWhenQueueEmpty() {
    val channel = Channel<LiveChatTtsSegment>(capacity = Channel.UNLIMITED)
    val (coalesced, overflow) =
      coalesceReadyAudioStreamSegments(
        firstSegment = LiveChatTtsSegment("Only sentence ready."),
        segmentChannel = channel,
        maxChars = 240,
      )

    assertEquals("Only sentence ready.", coalesced)
    assertNull(overflow)
  }

  @Test
  fun resolveSegmentLanguageAndVoice_switchesSupportedLocaleAndClearsIncompatibleVoice() {
    val pocketLanguages = listOf("en-US", "fr-FR", "de-DE", "es-ES")
    assertEquals(
      "de-DE" to null,
      resolveSegmentLanguageAndVoice(
        requestedLanguageCode = "de-DE",
        defaultLanguageCode = "en-US",
        defaultVoiceId = "alba",
        isSystemEngine = false,
        supportedLanguages = pocketLanguages,
      ),
    )
    assertEquals(
      "en-US" to "alba",
      resolveSegmentLanguageAndVoice(
        requestedLanguageCode = "en",
        defaultLanguageCode = "en-US",
        defaultVoiceId = "alba",
        isSystemEngine = false,
        supportedLanguages = pocketLanguages,
      ),
    )

    // Unsupported language on Kokoro (e.g., German) falls back cleanly to default language & voice.
    val kokoroLanguages = listOf("en-US", "fr-FR", "es-ES", "ja-JP", "zh-CN")
    assertEquals(
      "en-US" to "af_sky",
      resolveSegmentLanguageAndVoice(
        requestedLanguageCode = "de-DE",
        defaultLanguageCode = "en-US",
        defaultVoiceId = "af_sky",
        isSystemEngine = false,
        supportedLanguages = kokoroLanguages,
      ),
    )

    // System TTS forwards requested non-default language while clearing English voice override.
    assertEquals(
      "de-DE" to null,
      resolveSegmentLanguageAndVoice(
        requestedLanguageCode = "de",
        defaultLanguageCode = null,
        defaultVoiceId = "en-us-x-sfg-local",
        isSystemEngine = true,
        supportedLanguages = emptyList(),
      ),
    )

    // ML Kit ISO 2-letter codes map cleanly onto supported TTS locales (including legacy "in" -> "id").
    val mlKitLanguages = listOf("en-US", "de-DE", "id-ID", "zh-CN", "ja-JP")
    assertEquals(
      "de-DE" to null,
      resolveSegmentLanguageAndVoice(
        requestedLanguageCode = "de",
        defaultLanguageCode = "en-US",
        defaultVoiceId = "en-voice",
        isSystemEngine = false,
        supportedLanguages = mlKitLanguages,
      ),
    )
    assertEquals(
      "id-ID" to null,
      resolveSegmentLanguageAndVoice(
        requestedLanguageCode = "in",
        defaultLanguageCode = "en-US",
        defaultVoiceId = "en-voice",
        isSystemEngine = false,
        supportedLanguages = mlKitLanguages,
      ),
    )
    assertEquals(
      "en-US" to "en-voice",
      resolveSegmentLanguageAndVoice(
        requestedLanguageCode = "und",
        defaultLanguageCode = "en-US",
        defaultVoiceId = "en-voice",
        isSystemEngine = false,
        supportedLanguages = mlKitLanguages,
      ),
    )
  }

  @Test
  fun coalesceReadyAudioStreamSegmentsAsync_stopsAtDetectedLanguageBoundaryAndPreservesTag() {
    kotlinx.coroutines.runBlocking {
      val channel = Channel<LiveChatTtsSegment>(capacity = Channel.UNLIMITED)
      channel.trySend(LiveChatTtsSegment("you say:"))
      channel.trySend(LiveChatTtsSegment("Guten Morgen!"))

      val (coalesced, overflow) =
        coalesceReadyAudioStreamSegmentsAsync(
          firstSegment = LiveChatTtsSegment("In German,", languageCode = "en-US"),
          segmentChannel = channel,
          maxChars = 240,
          resolveEffectiveLanguage = { seg ->
            if (seg.text.contains("Guten")) "de-DE" else "en-US"
          },
        )

      assertEquals("In German, you say:", coalesced)
      assertEquals(LiveChatTtsSegment("Guten Morgen!", languageCode = "de-DE"), overflow)
    }
  }
}
