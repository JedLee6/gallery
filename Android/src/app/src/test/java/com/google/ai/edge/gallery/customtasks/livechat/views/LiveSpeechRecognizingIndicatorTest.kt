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

package com.google.ai.edge.gallery.customtasks.livechat.views

import com.google.ai.edge.gallery.customtasks.livechat.models.LiveSpeechEndpointUiPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSpeechRecognizingIndicatorTest {

  @Test
  fun formatSilenceCountdownSeconds_formatsTenthsCleanly() {
    assertEquals("1.2s", formatSilenceCountdownSeconds(1_250L))
    assertEquals("1.2s", formatSilenceCountdownSeconds(1_200L))
    assertEquals("1.0s", formatSilenceCountdownSeconds(1_000L))
    assertEquals("0.5s", formatSilenceCountdownSeconds(550L))
    assertEquals("0.1s", formatSilenceCountdownSeconds(120L))
    assertEquals("0.1s", formatSilenceCountdownSeconds(40L))
    assertEquals("0.0s", formatSilenceCountdownSeconds(0L))
  }

  @Test
  fun buildLiveRecognizingAnnotatedText_appendsInlineIndicatorAtEndOfDraftText() {
    val loadingText =
      buildLiveRecognizingAnnotatedText(
        text = "Testing live ASR",
        isStreaming = true,
        status =
          SilenceEndpointStatus(
            phase = LiveSpeechEndpointUiPhase.RECOGNIZING,
            remainingMs = 1_250L,
          ),
      )
    assertTrue(loadingText.text.startsWith("Testing live ASR "))
    val loadingAnnotations = loadingText.getStringAnnotations(0, loadingText.length)
    assertEquals(1, loadingAnnotations.size)
    assertEquals(LIVE_ASR_LOADING_INLINE_ID, loadingAnnotations.single().item)

    val countdownText =
      buildLiveRecognizingAnnotatedText(
        text = "Testing quiet countdown",
        isStreaming = true,
        status =
          SilenceEndpointStatus(
            phase = LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN,
            remainingMs = 950L,
          ),
      )
    assertTrue(countdownText.text.startsWith("Testing quiet countdown "))
    val countdownAnnotations = countdownText.getStringAnnotations(0, countdownText.length)
    assertEquals(1, countdownAnnotations.size)
    assertEquals(LIVE_ASR_COUNTDOWN_INLINE_ID, countdownAnnotations.single().item)

    val completedText =
      buildLiveRecognizingAnnotatedText(
        text = "Completed turn",
        isStreaming = false,
        status =
          SilenceEndpointStatus(
            phase = LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN,
            remainingMs = 500L,
          ),
      )
    assertEquals("Completed turn", completedText.text)
    assertTrue(completedText.getStringAnnotations(0, completedText.length).isEmpty())
  }
}
