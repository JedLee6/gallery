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

import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.data.SpeechEngineErrorCause
import com.google.ai.edge.gallery.data.SpeechEngineKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveChatBargeInEvaluatorTest {

  @Test
  fun blankOrAlreadyIgnoredTranscript_isIgnored() {
    val blank =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "   ",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText = "Hello there",
      )
    assertTrue(blank is LiveChatAsrEvaluation.Ignore)

    val unchangedEcho =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "Hello there, how can I help?",
        ignoredEchoPrefix = "Hello there, how can I help?",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText = "Hello there, how can I help you today?",
      )
    assertTrue(unchangedEcho is LiveChatAsrEvaluation.Ignore)
  }

  @Test
  fun residualTtsEchoWhileSpeaking_isSuppressedAndUpdatesIgnoredPrefix() {
    val result =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "Sure, I can explain how photosynthesis works",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText =
          "Sure, I can explain how photosynthesis works in plants during sunlight.",
      )

    assertTrue(result is LiveChatAsrEvaluation.EchoSuppressed)
    val suppressed = result as LiveChatAsrEvaluation.EchoSuppressed
    assertEquals("Sure, I can explain how photosynthesis works", suppressed.ignoredEchoPrefix)
  }

  @Test
  fun newUserSpeechAfterIgnoredEchoPrefix_triggersBargeInWithOnlyUserWords() {
    val result =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "Sure, I can explain how Wait, give me the short version",
        ignoredEchoPrefix = "Sure, I can explain how",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText = "Sure, I can explain how photosynthesis works in plants.",
      )

    assertTrue(result is LiveChatAsrEvaluation.BargeIn)
    val bargeIn = result as LiveChatAsrEvaluation.BargeIn
    assertEquals("Wait, give me the short version", bargeIn.userText)
  }

  @Test
  fun explicitInterruptWordNotInTts_triggersImmediateBargeIn() {
    val result =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "stop",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText = "The train departs from platform nine at six thirty.",
      )

    assertTrue(result is LiveChatAsrEvaluation.BargeIn)
    assertEquals("stop", (result as LiveChatAsrEvaluation.BargeIn).userText)
  }

  @Test
  fun explicitInterruptWordIfPartOfTts_isStillTreatedAsEcho() {
    val result =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "wait",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText = "Please wait a moment while I check.",
      )

    assertTrue(result is LiveChatAsrEvaluation.EchoSuppressed)
  }

  @Test
  fun speechAfterTtsAndEchoTailFinish_isAcceptedAsNormalUserSpeech() {
    val result =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "Tell me more about mars",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = false,
        recentSpokenTtsText = "Mars is the fourth planet from the sun.",
      )

    assertTrue(result is LiveChatAsrEvaluation.UserSpeech)
    assertEquals("Tell me more about mars", (result as LiveChatAsrEvaluation.UserSpeech).userText)
  }

  @Test
  fun stripIgnoredPrefix_handlesWordBoundaryNormalization() {
    val stripped =
      LiveChatBargeInEvaluator.stripIgnoredPrefix(
        rawText = "Hello world actually tell me a joke",
        ignoredPrefix = "Hello, world!",
      )
    assertEquals("actually tell me a joke", stripped)
  }

  @Test
  fun liveChatUiStateAndInitSteps_reflectReadinessAndErrors() {
    val warmingSteps =
      liveChatInitSteps(
        mainModelStatus = LiveChatInitStepStatus.READY,
        asrReadiness = SpeechEngineReadiness.WARMING,
        ttsReadiness = SpeechEngineReadiness.ERROR,
      )
    assertEquals(LiveChatInitStepStatus.READY, warmingSteps[0].status)
    assertEquals(LiveChatInitStepStatus.IN_PROGRESS, warmingSteps[1].status)
    assertEquals(LiveChatInitStepStatus.FAILED, warmingSteps[2].status)

    val asrErrorState =
      LiveChatUiState(
        asrReadiness = SpeechEngineReadiness.ERROR,
        asrErrorCause = SpeechEngineErrorCause.LANGUAGE_NOT_INSTALLED,
        ttsReadiness = SpeechEngineReadiness.READY,
      )
    assertTrue(asrErrorState.hasSpeechEngineError)
    assertEquals(SpeechEngineKind.SPEECH_RECOGNITION, asrErrorState.speechEngineError?.kind)
    assertEquals(
      SpeechEngineErrorCause.LANGUAGE_NOT_INSTALLED,
      asrErrorState.speechEngineError?.cause,
    )

    val dismissedState = asrErrorState.copy(isSpeechEngineErrorDismissed = true)
    assertTrue(dismissedState.hasSpeechEngineError)
    assertNull(dismissedState.speechEngineError)

    val healthyState = LiveChatUiState()
    assertFalse(healthyState.hasSpeechEngineError)
    assertNull(healthyState.speechEngineError)
  }
}
