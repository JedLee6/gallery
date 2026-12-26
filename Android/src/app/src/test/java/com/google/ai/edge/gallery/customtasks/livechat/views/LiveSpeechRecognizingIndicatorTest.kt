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

import androidx.compose.ui.graphics.Color
import com.google.ai.edge.gallery.customtasks.livecaption.views.buildLiveCaptionSourceAnnotatedText
import com.google.ai.edge.gallery.customtasks.livecaption.views.buildLiveCaptionTranslationAnnotatedText
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveSpeechEndpointUiPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.livetranslate.views.buildLiveTranslateSourceAnnotatedText
import com.google.ai.edge.gallery.customtasks.livetranslate.views.buildLiveTranslateTranslationAnnotatedText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    assertFalse(completedText.hasLiveSpeechInlineContent())
  }

  @Test
  fun liveTranslateSourceAndTranslationBuilders_useNonEmptyAlternateTextAcrossAllPhases() {
    val recognizingSource =
      buildLiveTranslateSourceAnnotatedText(
        finishedSourceText = "Hallo",
        interimSourceText = "wie geht es",
        endpointPhase = LiveSpeechEndpointUiPhase.RECOGNIZING,
        remainingMs = 1_250L,
        waitingLabel = "Listening…",
      )
    assertTrue(recognizingSource.hasLiveSpeechInlineContent())
    assertTrue(recognizingSource.text.endsWith("…"))

    val emptyRecognizingSource =
      buildLiveTranslateSourceAnnotatedText(
        finishedSourceText = "",
        interimSourceText = "",
        endpointPhase = LiveSpeechEndpointUiPhase.RECOGNIZING,
        remainingMs = 1_250L,
        waitingLabel = "Listening…",
      )
    assertTrue(emptyRecognizingSource.hasLiveSpeechInlineContent())
    assertTrue(emptyRecognizingSource.text.startsWith("Listening…"))

    val countdownSource =
      buildLiveTranslateSourceAnnotatedText(
        finishedSourceText = "Hallo",
        interimSourceText = "",
        endpointPhase = LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN,
        remainingMs = 800L,
        waitingLabel = "Listening…",
      )
    assertTrue(countdownSource.hasLiveSpeechInlineContent())
    assertTrue(countdownSource.text.endsWith("(0.8s)"))

    val idleSource =
      buildLiveTranslateSourceAnnotatedText(
        finishedSourceText = "Hallo Welt.",
        interimSourceText = "",
        endpointPhase = LiveSpeechEndpointUiPhase.NONE,
        remainingMs = 0L,
        waitingLabel = "Listening…",
      )
    assertFalse(idleSource.hasLiveSpeechInlineContent())
    assertEquals("Hallo Welt.", idleSource.text)

    val loadingPlaceholderTx =
      buildLiveTranslateTranslationAnnotatedText(
        combinedTranslation = "",
        showTranslationLoading = true,
        translatingPlaceholder = "Translating…",
      )
    assertTrue(loadingPlaceholderTx.hasLiveSpeechInlineContent())
    assertEquals("Translating… …", loadingPlaceholderTx.text)

    val streamingPartialTx =
      buildLiveTranslateTranslationAnnotatedText(
        combinedTranslation = "Hello",
        showTranslationLoading = true,
        translatingPlaceholder = "Translating…",
      )
    assertTrue(streamingPartialTx.hasLiveSpeechInlineContent())
    assertEquals("Hello …", streamingPartialTx.text)

    val finishedTx =
      buildLiveTranslateTranslationAnnotatedText(
        combinedTranslation = "Hello world.",
        showTranslationLoading = false,
        translatingPlaceholder = "Translating…",
      )
    assertFalse(finishedTx.hasLiveSpeechInlineContent())
    assertEquals("Hello world.", finishedTx.text)
  }

  @Test
  fun liveCaptionSourceAndTranslationBuilders_useNonEmptyAlternateTextAcrossAllPhases() {
    val recognizingSource =
      buildLiveCaptionSourceAnnotatedText(
        confirmedText = "Sentence one.",
        interimText = "Sentence two",
        endpointPhase = LiveSpeechEndpointUiPhase.RECOGNIZING,
        remainingMs = 1_250L,
        sourceTextColor = Color.White,
        interimColor = Color.Gray,
        waitingLabel = "Listening…",
      )
    assertTrue(recognizingSource.hasLiveSpeechInlineContent())
    assertTrue(recognizingSource.text.endsWith("…"))

    val countdownSource =
      buildLiveCaptionSourceAnnotatedText(
        confirmedText = "Sentence one.",
        interimText = "",
        endpointPhase = LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN,
        remainingMs = 450L,
        sourceTextColor = Color.White,
        interimColor = Color.Gray,
        waitingLabel = "Listening…",
      )
    assertTrue(countdownSource.hasLiveSpeechInlineContent())
    assertTrue(countdownSource.text.endsWith("(0.4s)"))

    val loadingPlaceholderTx =
      buildLiveCaptionTranslationAnnotatedText(
        combinedTranslation = "",
        showTranslationLoading = true,
        translatingLabel = "Translating…",
        indicatorColor = Color.Cyan,
      )
    assertTrue(loadingPlaceholderTx.hasLiveSpeechInlineContent())
    assertEquals("Translating… …", loadingPlaceholderTx.text)

    val streamingPartialTx =
      buildLiveCaptionTranslationAnnotatedText(
        combinedTranslation = "Erster Satz.",
        showTranslationLoading = true,
        translatingLabel = "Translating…",
        indicatorColor = Color.Cyan,
      )
    assertTrue(streamingPartialTx.hasLiveSpeechInlineContent())
    assertEquals("Erster Satz. …", streamingPartialTx.text)

    val finishedTx =
      buildLiveCaptionTranslationAnnotatedText(
        combinedTranslation = "Erster Satz.",
        showTranslationLoading = false,
        translatingLabel = "Translating…",
        indicatorColor = Color.Cyan,
      )
    assertFalse(finishedTx.hasLiveSpeechInlineContent())
    assertEquals("Erster Satz.", finishedTx.text)
  }
}
