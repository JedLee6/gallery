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

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveChatAcousticBargeInDetectorTest {

  @Test
  fun startupGracePeriod_ignoresInitialTtsOnsetAndCalibratesEchoFloor() {
    val detector = LiveChatAcousticBargeInDetector(LiveChatBargeInSensitivity.MEDIUM)
    // Loud onset frames during the 350ms grace window must not false-trigger.
    for (i in 0 until 6) {
      assertFalse(
        detector.onAudioAmplitude(level = 0.65f, isTtsSpeaking = true, nowMs = 1_000L + i * 50L)
      )
    }
  }

  @Test
  fun steadyResidualTtsEcho_doesNotTriggerBargeIn() {
    val detector = LiveChatAcousticBargeInDetector(LiveChatBargeInSensitivity.MEDIUM)
    // Calibrate during grace period with steady 0.28f residual echo.
    var now = 1_000L
    repeat(8) {
      assertFalse(detector.onAudioAmplitude(level = 0.28f, isTtsSpeaking = true, nowMs = now))
      now += 50L
    }
    // Ongoing steady echo around 0.30f–0.35f stays below echoFloor + 0.18f margin (~0.46f).
    repeat(10) {
      assertFalse(detector.onAudioAmplitude(level = 0.34f, isTtsSpeaking = true, nowMs = now))
      now += 60L
    }
  }

  @Test
  fun sustainedUserSpeechOverLoudTts_triggersOncePerTurn() {
    val detector = LiveChatAcousticBargeInDetector(LiveChatBargeInSensitivity.MEDIUM)
    var now = 1_000L
    // Grace period with 0.22f residual echo floor.
    repeat(8) {
      assertFalse(detector.onAudioAmplitude(level = 0.22f, isTtsSpeaking = true, nowMs = now))
      now += 50L
    }
    // User speaks loudly (0.58f) over TTS for >= 4 frames and >= 180ms.
    assertFalse(detector.onAudioAmplitude(level = 0.58f, isTtsSpeaking = true, nowMs = now))
    now += 60L
    assertFalse(detector.onAudioAmplitude(level = 0.60f, isTtsSpeaking = true, nowMs = now))
    now += 60L
    assertFalse(detector.onAudioAmplitude(level = 0.62f, isTtsSpeaking = true, nowMs = now))
    now += 70L
    assertTrue(detector.onAudioAmplitude(level = 0.59f, isTtsSpeaking = true, nowMs = now))

    // Subsequent frames in the same TTS turn do not re-trigger.
    now += 60L
    assertFalse(detector.onAudioAmplitude(level = 0.70f, isTtsSpeaking = true, nowMs = now))
  }

  @Test
  fun briefSingleFrameSpike_doesNotTriggerBargeIn() {
    val detector = LiveChatAcousticBargeInDetector(LiveChatBargeInSensitivity.HIGH)
    var now = 1_000L
    repeat(8) {
      assertFalse(detector.onAudioAmplitude(level = 0.15f, isTtsSpeaking = true, nowMs = now))
      now += 50L
    }
    // Single loud click followed by quiet echo resets consecutive count.
    assertFalse(detector.onAudioAmplitude(level = 0.90f, isTtsSpeaking = true, nowMs = now))
    now += 50L
    assertFalse(detector.onAudioAmplitude(level = 0.15f, isTtsSpeaking = true, nowMs = now))
  }

  @Test
  fun sensitivityPresets_controlThresholdAndTriggerSpeed() {
    val high = LiveChatAcousticBargeInDetector(LiveChatBargeInSensitivity.HIGH)
    val low = LiveChatAcousticBargeInDetector(LiveChatBargeInSensitivity.LOW)

    var now = 1_000L
    // Grace period with quiet 0.05f echo floor (e.g. hardware + software AEC active).
    repeat(8) {
      high.onAudioAmplitude(level = 0.05f, isTtsSpeaking = true, nowMs = now)
      low.onAudioAmplitude(level = 0.05f, isTtsSpeaking = true, nowMs = now)
      now += 50L
    }

    // Soft conversational speech at 0.34f triggers HIGH after 3 frames / 140ms, but not LOW.
    assertFalse(high.onAudioAmplitude(level = 0.34f, isTtsSpeaking = true, nowMs = now))
    assertFalse(low.onAudioAmplitude(level = 0.34f, isTtsSpeaking = true, nowMs = now))
    now += 75L
    assertFalse(high.onAudioAmplitude(level = 0.34f, isTtsSpeaking = true, nowMs = now))
    assertFalse(low.onAudioAmplitude(level = 0.34f, isTtsSpeaking = true, nowMs = now))
    now += 75L
    assertTrue(high.onAudioAmplitude(level = 0.34f, isTtsSpeaking = true, nowMs = now))
    assertFalse(low.onAudioAmplitude(level = 0.34f, isTtsSpeaking = true, nowMs = now))
  }

  @Test
  fun rearmAfterFalseTrigger_respectsCooldownThenAllowsRealSpeechToTrigger() {
    val detector = LiveChatAcousticBargeInDetector(LiveChatBargeInSensitivity.MEDIUM)
    var now = 1_000L
    // Grace period with 0.15f residual echo.
    repeat(8) {
      assertFalse(detector.onAudioAmplitude(level = 0.15f, isTtsSpeaking = true, nowMs = now))
      now += 50L
    }

    // Transient spike triggers ducking window.
    repeat(4) {
      now += 65L
      detector.onAudioAmplitude(level = 0.60f, isTtsSpeaking = true, nowMs = now)
    }

    // ASR didn't confirm speech -> duck restores and detector rearms with 500ms cooldown.
    detector.rearmAfterFalseTrigger(nowMs = now, cooldownMs = 500L)

    // Residual tail inside cooldown does not immediately re-trigger.
    repeat(4) {
      now += 80L
      assertFalse(detector.onAudioAmplitude(level = 0.62f, isTtsSpeaking = true, nowMs = now))
    }

    // After cooldown expires (> 500ms), sustained real speech triggers cleanly.
    now += 250L
    var retriggered = false
    repeat(5) {
      if (detector.onAudioAmplitude(level = 0.62f, isTtsSpeaking = true, nowMs = now)) {
        retriggered = true
      }
      now += 60L
    }
    assertTrue(retriggered)
  }
}
