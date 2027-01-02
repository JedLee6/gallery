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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveChatSilenceEndpointDetectorTest {

  @Test
  fun duplicateTranscriptEmission_doesNotResetSilenceDeadline() {
    val detector = LiveChatSilenceEndpointDetector(silenceThresholdMs = 1_250L)

    assertTrue(detector.onUserTranscriptUpdated("hello world", nowMs = 1_000L))
    assertEquals(1_250L, detector.remainingDelayMs(nowMs = 1_000L))

    // Identical or whitespace-equivalent final emission at t=1_700 must not extend deadline.
    assertFalse(detector.onUserTranscriptUpdated("  hello   world ", nowMs = 1_700L))
    assertEquals(550L, detector.remainingDelayMs(nowMs = 1_700L))
    assertEquals(0L, detector.remainingDelayMs(nowMs = 2_250L))
  }

  @Test
  fun newWords_resetSilenceDeadline() {
    val detector = LiveChatSilenceEndpointDetector(silenceThresholdMs = 1_250L)

    assertTrue(detector.onUserTranscriptUpdated("hello", nowMs = 1_000L))
    assertEquals(750L, detector.remainingDelayMs(nowMs = 1_500L))

    assertTrue(detector.onUserTranscriptUpdated("hello there", nowMs = 1_500L))
    assertEquals(1_250L, detector.remainingDelayMs(nowMs = 1_500L))
    assertEquals(0L, detector.remainingDelayMs(nowMs = 2_750L))
  }

  @Test
  fun ambientNoiseBelowAdaptiveFloor_doesNotResetSilenceDeadline() {
    val detector = LiveChatSilenceEndpointDetector(silenceThresholdMs = 1_250L)

    // Train ambient noise floor while idle at ~0.20f (e.g. AGC mic noise).
    repeat(20) { idx ->
      assertFalse(
        detector.onAudioAmplitude(
          level = 0.20f,
          hasPendingTranscript = false,
          nowMs = idx * 100L,
        )
      )
    }

    assertTrue(detector.onUserTranscriptUpdated("what time is it", nowMs = 3_000L))
    // Room noise around 0.25f stays below threshold (~0.31f) -> does not delay submit.
    repeat(5) { idx ->
      assertFalse(
        detector.onAudioAmplitude(
          level = 0.25f,
          hasPendingTranscript = true,
          nowMs = 3_200L + idx * 100L,
        )
      )
    }
    assertEquals(0L, detector.remainingDelayMs(nowMs = 4_250L))
  }

  @Test
  fun sustainedVocalEnergyExtendsTurnWithinBound_whileSingleSpikeDoesNot() {
    val detector =
      LiveChatSilenceEndpointDetector(
        silenceThresholdMs = 1_250L,
        sustainedVoiceFramesRequired = 2,
        maxAmplitudeExtensionAfterTranscriptMs = 1_500L,
      )

    assertTrue(detector.onUserTranscriptUpdated("let me think", nowMs = 1_000L))

    // Single isolated frame spike must not reset timer.
    assertFalse(detector.onAudioAmplitude(level = 0.65f, hasPendingTranscript = true, nowMs = 1_400L))
    assertEquals(850L, detector.remainingDelayMs(nowMs = 1_400L))

    // Drop back to quiet resets consecutive counter.
    assertFalse(detector.onAudioAmplitude(level = 0.05f, hasPendingTranscript = true, nowMs = 1_500L))

    // Two consecutive loud frames within maxAmplitudeExtensionAfterTranscriptMs extend deadline.
    assertFalse(detector.onAudioAmplitude(level = 0.70f, hasPendingTranscript = true, nowMs = 1_800L))
    assertTrue(detector.onAudioAmplitude(level = 0.72f, hasPendingTranscript = true, nowMs = 1_900L))
    assertEquals(1_250L, detector.remainingDelayMs(nowMs = 1_900L))

    // Past maxAmplitudeExtensionAfterTranscriptMs (1000 + 1500 = 2500), amplitude can no longer hold turn.
    assertFalse(detector.onAudioAmplitude(level = 0.75f, hasPendingTranscript = true, nowMs = 2_600L))
  }

  @Test
  fun continuousConversationalSpeechBeyondShortGap_keepsExtendingAcrossStatefulAsrWindows() {
    val detector = LiveChatSilenceEndpointDetector()

    // Initial transcript arrives at t=1_000ms (e.g., first decoded chunk of a 5s stateful Parakeet window).
    assertTrue(detector.onUserTranscriptUpdated("i would like to explain", nowMs = 1_000L))

    // User keeps speaking continuously for 5 seconds at conversational VOICE_COMMUNICATION level
    // (0.24f..0.38f) before Parakeet emits the next transcript update.
    var extendedCount = 0
    for (step in 1..50) {
      val nowMs = 1_000L + step * 100L
      val level = if (step % 3 == 0) 0.24f else 0.34f
      if (detector.onAudioAmplitude(level = level, hasPendingTranscript = true, nowMs = nowMs)) {
        extendedCount++
      }
      assertTrue(
        "Turn should not auto-submit while user speaks continuously at t=$nowMs",
        detector.remainingDelayMs(nowMs) > 0L,
      )
    }
    assertTrue(extendedCount > 0)
    assertEquals(1_250L, detector.remainingDelayMs(nowMs = 6_000L))

    // Once the user genuinely stops speaking (quiet frames), submit countdown expires after 1_250ms.
    assertFalse(detector.onAudioAmplitude(level = 0.04f, hasPendingTranscript = true, nowMs = 6_200L))
    assertEquals(0L, detector.remainingDelayMs(nowMs = 7_250L))
  }

  @Test
  fun longTwelveSecondContinuousSpeechIncludingSofterSyllablesAndSaturation_doesNotCutoffEarly() {
    val detector = LiveChatSilenceEndpointDetector()
    assertTrue(detector.onUserTranscriptUpdated("let me tell you a long story", nowMs = 1_000L))

    // 12 seconds of continuous speech mixing softer syllables (0.19f) and saturated loud speech (1.0f)
    // with no new transcript update yet from the windowed ASR engine.
    for (step in 1..120) {
      val nowMs = 1_000L + step * 100L
      val level =
        when (step % 4) {
          0 -> 0.19f
          1 -> 1.0f
          2 -> 1.0f
          else -> 0.30f
        }
      detector.onAudioAmplitude(level = level, hasPendingTranscript = true, nowMs = nowMs)
      assertTrue(
        "Turn should remain open during continuous speech at t=$nowMs",
        detector.remainingDelayMs(nowMs) > 0L,
      )
    }
    assertEquals(1_250L, detector.remainingDelayMs(nowMs = 13_000L))

    // True silence after finishing submits after 1_250ms.
    assertFalse(detector.onAudioAmplitude(level = 0.03f, hasPendingTranscript = true, nowMs = 13_200L))
    assertEquals(0L, detector.remainingDelayMs(nowMs = 14_250L))
  }

  @Test
  fun status_transitionsBetweenRecognizingQuietCountdownAndFinalizing() {
    val detector =
      LiveChatSilenceEndpointDetector(
        silenceThresholdMs = 1_250L,
        recognizingToCountdownGraceMs = 180L,
      )

    // Without pending transcript, indicator is NONE.
    val idleStatus =
      detector.status(hasPendingTranscript = false, isFinalizingAsr = false, nowMs = 1_000L)
    assertEquals(LiveSpeechEndpointUiPhase.NONE, idleStatus.phase)

    // Immediately upon transcript update, indicator starts in RECOGNIZING.
    assertTrue(detector.onUserTranscriptUpdated("hello", nowMs = 1_000L))
    val initialRecognizing =
      detector.status(hasPendingTranscript = true, isFinalizingAsr = false, nowMs = 1_050L)
    assertEquals(LiveSpeechEndpointUiPhase.RECOGNIZING, initialRecognizing.phase)

    // Active vocal amplitude keeps it in RECOGNIZING.
    detector.onAudioAmplitude(level = 0.45f, hasPendingTranscript = true, nowMs = 1_200L)
    val activeVoice =
      detector.status(hasPendingTranscript = true, isFinalizingAsr = false, nowMs = 1_250L)
    assertEquals(LiveSpeechEndpointUiPhase.RECOGNIZING, activeVoice.phase)

    // Once voice goes quiet past graceMs, indicator switches to QUIET_COUNTDOWN with remaining ms.
    detector.onAudioAmplitude(level = 0.02f, hasPendingTranscript = true, nowMs = 1_300L)
    val countdown =
      detector.status(hasPendingTranscript = true, isFinalizingAsr = false, nowMs = 1_500L)
    assertEquals(LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN, countdown.phase)
    assertEquals(750L, countdown.remainingMs)
    assertEquals(1_250L, countdown.totalMs)

    // When ASR begins finalizing the utterance on timeout/send, indicator switches back to RECOGNIZING.
    val finalizing =
      detector.status(hasPendingTranscript = true, isFinalizingAsr = true, nowMs = 2_250L)
    assertEquals(LiveSpeechEndpointUiPhase.RECOGNIZING, finalizing.phase)
  }

  @Test
  fun dispatchedSentenceFollowedByNextSentence_keepsFullSilenceWindowAlive() {
    val detector = LiveChatSilenceEndpointDetector(silenceThresholdMs = 1_250L)

    // Confirmed first sentence emitted directly and dispatched; remaining draft becomes empty.
    assertTrue(detector.onUserTranscriptUpdated("First sentence.", nowMs = 1_000L))
    assertEquals(1_250L, detector.remainingDelayMs(nowMs = 1_000L))
    // No draft countdown should be shown while remaining draft is empty.
    assertEquals(
      LiveSpeechEndpointUiPhase.NONE,
      detector.status(hasPendingTranscript = false, isFinalizingAsr = false, nowMs = 1_200L).phase,
    )
    // Timer must still wait the full 1.25s instead of collapsing to 0ms.
    assertEquals(750L, detector.remainingDelayMs(nowMs = 1_500L))

    // Second sentence starts before 1.25s elapses, resetting the window cleanly.
    assertTrue(detector.onUserTranscriptUpdated("Second sentence", nowMs = 1_500L))
    assertEquals(1_250L, detector.remainingDelayMs(nowMs = 1_500L))
    assertEquals(0L, detector.remainingDelayMs(nowMs = 2_750L))
  }

  @Test
  fun quietDurationMs_tracksTimeSinceLastSpeechActivityCleanly() {
    val detector = LiveChatSilenceEndpointDetector(silenceThresholdMs = 1_250L)

    assertEquals(0L, detector.quietDurationMs(nowMs = 5_000L))

    assertTrue(detector.onUserTranscriptUpdated("speaking now", nowMs = 10_000L))
    assertEquals(0L, detector.quietDurationMs(nowMs = 10_000L))
    assertEquals(450L, detector.quietDurationMs(nowMs = 10_450L))

    // New speech resets quiet duration back to zero.
    assertTrue(detector.onUserTranscriptUpdated("speaking now again", nowMs = 10_500L))
    assertEquals(0L, detector.quietDurationMs(nowMs = 10_500L))
    assertEquals(250L, detector.quietDurationMs(nowMs = 10_750L))

    detector.reset()
    assertEquals(0L, detector.quietDurationMs(nowMs = 11_000L))
  }

  @Test
  fun setSilenceThresholdMs_updatesCutoffDynamicallyAndClampsToSupportedRange() {
    val detector = LiveChatSilenceEndpointDetector()
    assertEquals(1_250L, detector.currentSilenceThresholdMs())

    detector.setSilenceThresholdMs(-50L)
    assertEquals(100L, detector.currentSilenceThresholdMs())
    assertEquals(LiveChatSilenceEndpointDetector.MIN_SILENCE_SUBMIT_DELAY_MS, detector.currentSilenceThresholdMs())

    detector.setSilenceThresholdMs(0L)
    assertEquals(100L, detector.currentSilenceThresholdMs())
    assertEquals(100L, LiveChatSilenceEndpointDetector.snapSecondsToMs(0.0f))

    detector.setSilenceThresholdMs(100L)
    assertEquals(100L, detector.currentSilenceThresholdMs())
    assertEquals(100L, LiveChatSilenceEndpointDetector.snapSecondsToMs(0.1f))
    assertEquals(600L, DEFAULT_LIVE_CHAT_SILENCE_THRESHOLD_MS)
    assertEquals(600L, LiveChatSilenceEndpointDetector.snapSecondsToMs(0.6f))
    assertEquals(600L, LiveChatUiState().silenceThresholdMs)
    assertEquals(600L, LiveChatUiState().silenceEndpointStatus.totalMs)
    assertEquals(1_250L, LiveChatSilenceEndpointDetector.snapSecondsToMs(1.25f))
    assertEquals(2_000L, LiveChatSilenceEndpointDetector.snapSecondsToMs(2.0f))

    detector.setSilenceThresholdMs(5_000L)
    assertEquals(2_000L, detector.currentSilenceThresholdMs())
    assertEquals(LiveChatSilenceEndpointDetector.MAX_SILENCE_SUBMIT_DELAY_MS, detector.currentSilenceThresholdMs())

    assertTrue(detector.onUserTranscriptUpdated("ultra fast test", nowMs = 500L))
    detector.setSilenceThresholdMs(100L)
    // With effectiveGraceMs capped at half of threshold (50ms), 100ms cutoff still enters QUIET_COUNTDOWN before firing.
    assertEquals(
      LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN,
      detector.status(hasPendingTranscript = true, isFinalizingAsr = false, nowMs = 560L).phase,
    )
    assertEquals(0L, detector.remainingDelayMs(nowMs = 600L))

    detector.setSilenceThresholdMs(400L)
    assertTrue(detector.onUserTranscriptUpdated("quick test", nowMs = 1_000L))
    assertEquals(400L, detector.remainingDelayMs(nowMs = 1_000L))
    assertEquals(0L, detector.remainingDelayMs(nowMs = 1_400L))

    detector.setSilenceThresholdMs(1_800L)
    assertEquals(1_400L, detector.remainingDelayMs(nowMs = 1_400L))
    assertEquals(
      1_800L,
      detector.status(hasPendingTranscript = true, isFinalizingAsr = false, nowMs = 1_700L).totalMs,
    )
  }
}
