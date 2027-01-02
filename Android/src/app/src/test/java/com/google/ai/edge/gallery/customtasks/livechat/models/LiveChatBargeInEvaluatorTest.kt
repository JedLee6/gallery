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

  @Test
  fun cjkResidualTtsEcho_isSuppressedWhileGenuineCjkSpeechBargesIn() {
    val suppressed =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "今天天气不错我可以帮",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText = "你好，今天天气真不错，我可以帮你做点什么？",
      )
    assertTrue(suppressed is LiveChatAsrEvaluation.EchoSuppressed)

    val bargeIn =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "等一下换个话题",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText = "你好，今天天气真不错，我可以帮你做点什么？",
      )
    assertTrue(bargeIn is LiveChatAsrEvaluation.BargeIn)
  }

  @Test
  fun fuzzyMisheardOrSplitEchoWords_areSuppressedDuringTts() {
    val splitCompoundEcho =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "explain photo synthesis",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText = "Sure, I can explain photosynthesis in detail.",
      )
    assertTrue(splitCompoundEcho is LiveChatAsrEvaluation.EchoSuppressed)

    val slightlyMisheardEcho =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "question today",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText = "That is a great questions to ask today.",
      )
    assertTrue(slightlyMisheardEcho is LiveChatAsrEvaluation.EchoSuppressed)
  }

  @Test
  fun singleTransientFillerNoise_isSuppressedDuringTts() {
    val noiseFiller =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "the",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText = "Hello! How can I assist you?",
      )
    assertTrue(noiseFiller is LiveChatAsrEvaluation.EchoSuppressed)
  }

  @Test
  fun leadingTtsEchoWordsBeforeUserSpeech_areStrippedOnBargeIn() {
    val result =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "I can explain Wait tell me a joke instead",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText = "Sure, I can explain quantum physics.",
      )
    assertTrue(result is LiveChatAsrEvaluation.BargeIn)
    assertEquals("wait tell me a joke instead", (result as LiveChatAsrEvaluation.BargeIn).userText)
  }

  @Test
  fun userSentenceSharingIsolatedCommonWordsWithTts_stillBargesIn() {
    val result =
      LiveChatBargeInEvaluator.evaluateAsrEmission(
        rawTranscript = "Wait what are you talking about",
        ignoredEchoPrefix = "",
        isTtsSpeakingOrTail = true,
        recentSpokenTtsText =
          "What you see here are powerful states. Wait until you hear what came next about history.",
      )
    assertTrue(result is LiveChatAsrEvaluation.BargeIn)
  }

  @Test
  fun micMuteAndUnmute_doNotInterruptSpeakingOrThinkingAi() {
    val speakingWithMicOn =
      LiveChatUiState(
        phase = LiveChatPhase.SPEAKING,
        isLiveSessionActive = true,
        isSpeakingTts = true,
        isRunningInference = false,
        isEchoCancellationActive = true,
        liveTranscript = "partial words",
        audioLevel = 0.6f,
      )

    val speakingMuted = speakingWithMicOn.withMicMuted()
    assertFalse(speakingMuted.isLiveSessionActive)
    assertFalse(speakingMuted.isEchoCancellationActive)
    assertTrue(speakingMuted.isSpeakingTts)
    assertEquals(LiveChatPhase.SPEAKING, speakingMuted.phase)
    assertEquals("", speakingMuted.liveTranscript)
    assertEquals(0f, speakingMuted.audioLevel, 0.0001f)

    val speakingUnmuted = speakingMuted.withMicUnmuted(isHardwareAecSupported = true)
    assertTrue(speakingUnmuted.isLiveSessionActive)
    assertTrue(speakingUnmuted.isEchoCancellationActive)
    assertTrue(speakingUnmuted.isSpeakingTts)
    assertEquals(LiveChatPhase.SPEAKING, speakingUnmuted.phase)

    val thinkingMuted =
      LiveChatUiState(
        phase = LiveChatPhase.THINKING,
        isLiveSessionActive = true,
        isRunningInference = true,
      ).withMicMuted()
    assertFalse(thinkingMuted.isLiveSessionActive)
    assertTrue(thinkingMuted.isRunningInference)
    assertEquals(LiveChatPhase.THINKING, thinkingMuted.phase)

    val idleMuted =
      LiveChatUiState(phase = LiveChatPhase.LISTENING, isLiveSessionActive = true).withMicMuted()
    assertFalse(idleMuted.isLiveSessionActive)
    assertEquals(LiveChatPhase.PAUSED, idleMuted.phase)
  }

  @Test
  fun ttsSpeedNormalization_andAudioRoutePreference_clampAndMapCleanly() {
    assertEquals(0.2f, normalizeLiveChatTtsSpeed(0.05f), 0.001f)
    assertEquals(3.0f, normalizeLiveChatTtsSpeed(4.2f), 0.001f)
    assertEquals(1.25f, normalizeLiveChatTtsSpeed(1.24f), 0.001f)
    assertEquals(1.0f, normalizeLiveChatTtsSpeed(1.0f), 0.001f)

    val controller =
      com.google.ai.edge.gallery.customtasks.livechat.services.NoOpLiveChatAudioSessionController
    controller.setAudioRoutePreference(LiveChatAudioRoutePreference.EARPIECE)
    assertEquals(LiveChatAudioRoute.EARPIECE, controller.audioRouteState.value.activeRoute)
    controller.setAudioRoutePreference(LiveChatAudioRoutePreference.BLUETOOTH)
    assertEquals(LiveChatAudioRoute.BLUETOOTH, controller.audioRouteState.value.activeRoute)
    controller.setAudioRoutePreference(LiveChatAudioRoutePreference.AUTO)
    assertEquals(LiveChatAudioRoute.SPEAKER, controller.audioRouteState.value.activeRoute)
  }
}
