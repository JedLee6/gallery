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
import com.google.ai.edge.gallery.services.tts.TtsModelIdentifier
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

  @Test
  fun shouldWaitForPriorPlaybackBeforeSegment_requiresDrainOnEngineOrLanguageSwitch() {
    // First segment has no prior playback to wait for.
    assertFalse(
      shouldWaitForPriorPlaybackBeforeSegment(
        previousModelId = null,
        nextModelId = TtsModelIdentifier.MEDIAPIPE_KOKORO_82M,
        previousLanguageCode = null,
        nextLanguageCode = "en-US",
      )
    )

    // Same engine and same language stream continuously without draining.
    assertFalse(
      shouldWaitForPriorPlaybackBeforeSegment(
        previousModelId = TtsModelIdentifier.MEDIAPIPE_KOKORO_82M,
        nextModelId = TtsModelIdentifier.MEDIAPIPE_KOKORO_82M,
        previousLanguageCode = "en-US",
        nextLanguageCode = "en-us",
      )
    )

    // Switching from Kokoro (en-US) to Android System TTS (de-DE) must wait and drain AudioTrack.
    assertTrue(
      shouldWaitForPriorPlaybackBeforeSegment(
        previousModelId = TtsModelIdentifier.MEDIAPIPE_KOKORO_82M,
        nextModelId = TtsModelIdentifier.ANDROID_NATIVE,
        previousLanguageCode = "en-US",
        nextLanguageCode = "de-DE",
      )
    )

    // Switching language on the same engine also waits for prior playback.
    assertTrue(
      shouldWaitForPriorPlaybackBeforeSegment(
        previousModelId = TtsModelIdentifier.ANDROID_NATIVE,
        nextModelId = TtsModelIdentifier.ANDROID_NATIVE,
        previousLanguageCode = "en-US",
        nextLanguageCode = "de-DE",
      )
    )
  }

  @Test
  fun languageSmoother_anchorsTurnWithAsrAndPreventsFlickerOnLoanwordsAndShortClauses() {
    val smoother = LiveChatTtsLanguageSmoother(asrLanguageHint = "de-DE", fallbackLanguageTag = "en-US")

    // First clause has ambiguous scores where English slightly leads due to a brand name,
    // while German (user ASR anchor) is still a plausible candidate -> holds German anchor.
    assertEquals(
      "de-DE",
      smoother.resolveNextSegmentLanguage(
        text = "Klar, das neue Pixel Studio.",
        candidates = listOf(TtsLanguageCandidate("en-US", 0.56f), TtsLanguageCandidate("de-DE", 0.34f)),
      ),
    )

    // Short English brand/loanword clause mid-turn must NOT flicker TTS voice away from German.
    assertEquals(
      "de-DE",
      smoother.resolveNextSegmentLanguage(
        text = "Open Google Maps!",
        candidates = listOf(TtsLanguageCandidate("en-US", 0.91f)),
      ),
    )

    // Two consecutive long high-confidence English clauses can smoothly switch when intended.
    assertEquals(
      "de-DE",
      smoother.resolveNextSegmentLanguage(
        text = "Here is the full detailed weather forecast for this week.",
        candidates = listOf(TtsLanguageCandidate("en-US", 0.82f), TtsLanguageCandidate("de-DE", 0.05f)),
      ),
    )
    assertEquals(
      "en-US",
      smoother.resolveNextSegmentLanguage(
        text = "Tomorrow morning will remain sunny with light winds throughout.",
        candidates = listOf(TtsLanguageCandidate("en-US", 0.84f), TtsLanguageCandidate("de-DE", 0.04f)),
      ),
    )
  }

  @Test
  fun languageSmoother_allowsImmediateSwitchForDistinctNonLatinScriptOrClearTranslation() {
    val smoother = LiveChatTtsLanguageSmoother(asrLanguageHint = "en-US", fallbackLanguageTag = "en-US")
    // User asked to translate to Japanese; first clause is unmistakably Japanese script.
    assertEquals(
      "ja-JP",
      smoother.resolveNextSegmentLanguage(
        text = "おはようございます、お元気ですか。",
        candidates = listOf(TtsLanguageCandidate("ja-JP", 0.96f)),
      ),
    )
  }
}
