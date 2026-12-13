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

package com.google.ai.edge.gallery.services.asr

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftwareAcousticEchoCancellerTest {

  @Test
  fun externalHeadsetOrIdleTts_passesMicAudioUntouched() {
    val aec = SoftwareAcousticEchoCanceller()
    val original = FloatArray(320) { i -> 0.4f * sin((2.0 * PI * 440.0 * i) / 16000.0).toFloat() }

    val headsetCopy = original.copyOf()
    val suppressedHeadset =
      aec.processMicFrame(
        headsetCopy,
        state =
          EchoSuppressionState(
            isBuiltInSpeakerActive = false,
            speakerVolumeRatio = 1.0f,
            isDirectPlaybackActive = true,
          ),
      )
    assertFalse(suppressedHeadset)
    assertEquals(original[50], headsetCopy[50], 0.0001f)

    val idleCopy = original.copyOf()
    val suppressedIdle =
      aec.processMicFrame(
        idleCopy,
        state =
          EchoSuppressionState(
            isBuiltInSpeakerActive = true,
            speakerVolumeRatio = 1.0f,
            isPcmPlaybackActive = false,
            isDirectPlaybackActive = false,
            msSinceTtsStopped = 2_000L,
          ),
      )
    assertFalse(suppressedIdle)
    assertEquals(original[50], idleCopy[50], 0.0001f)
  }

  @Test
  fun directPlaybackOnBuiltInSpeaker_keepsMicOpenForVoiceBargeIn() {
    val aec = SoftwareAcousticEchoCanceller()
    val mic = FloatArray(320) { i -> 0.20f * sin((2.0 * PI * 300.0 * i) / 16000.0).toFloat() }
    val originalSample = mic[50]

    val suppressed =
      aec.processMicFrame(
        mic,
        state =
          EchoSuppressionState(
            isBuiltInSpeakerActive = true,
            speakerVolumeRatio = 0.85f,
            isDirectPlaybackActive = true,
          ),
      )

    assertFalse(suppressed)
    assertEquals(originalSample, mic[50], 0.0001f)
  }

  @Test
  fun pcmTtsEchoOnBuiltInSpeaker_suppressesCorrelatedAndNonlinearLoudEcho() {
    val aec = SoftwareAcousticEchoCanceller()
    val frameSize = 320
    val delaySamples = 960 // 60 ms speaker-to-mic lag

    // Generate continuous far-end TTS signal (~2s).
    val totalRef = 4_800
    val refSignal = FloatArray(totalRef) { i ->
      (0.35 * sin(2.0 * PI * 260.0 * i / 16000.0) + 0.25 * sin(2.0 * PI * 610.0 * i / 16000.0))
        .toFloat()
    }
    aec.pushReferenceSamplesAt16k(refSignal, playbackDelaySamples16k = delaySamples)

    // Mic hears loud clipped/distorted delayed speaker echo (high speaker volume coupling).
    val micStart = totalRef - delaySamples - frameSize
    val micEcho = FloatArray(frameSize) { n ->
      val echo = refSignal[micStart + n] * 1.4f
      echo.coerceIn(-0.75f, 0.75f) // nonlinear speaker clipping at high volume
    }

    val state =
      EchoSuppressionState(
        isBuiltInSpeakerActive = true,
        speakerVolumeRatio = 0.95f,
        isPcmPlaybackActive = true,
      )
    val suppressed = aec.processMicFrame(micEcho, state = state)

    assertTrue(suppressed)
    assertTrue(micEcho.all { it == 0f })
  }

  @Test
  fun pcmTtsDoubleTalk_cancelsEchoComponentAndPreservesUncorrelatedUserSpeech() {
    val aec = SoftwareAcousticEchoCanceller()
    val frameSize = 320
    val delaySamples = 640 // 40 ms lag

    val totalRef = 4_800
    val refSignal = FloatArray(totalRef) { i ->
      (0.22 * sin(2.0 * PI * 250.0 * i / 16000.0)).toFloat()
    }
    aec.pushReferenceSamplesAt16k(refSignal, playbackDelaySamples16k = delaySamples)

    val state =
      EchoSuppressionState(
        isBuiltInSpeakerActive = true,
        speakerVolumeRatio = 0.7f,
        isPcmPlaybackActive = true,
      )

    // Adapt for two pure-echo frames first.
    repeat(2) { step ->
      val start = totalRef - delaySamples - frameSize * (3 - step)
      val pureEcho = FloatArray(frameSize) { n -> refSignal[start + n] * 0.5f }
      assertTrue(aec.processMicFrame(pureEcho, state = state))
    }

    // Now user speaks at normal conversational volume (930 Hz, 0.14f) over louder TTS (0.22f).
    val micStart = totalRef - delaySamples - frameSize
    val doubleTalk = FloatArray(frameSize) { n ->
      val echo = refSignal[micStart + n] * 0.5f
      val userVoice = (0.14 * sin(2.0 * PI * 930.0 * n / 16000.0)).toFloat()
      echo + userVoice
    }

    val suppressed = aec.processMicFrame(doubleTalk, state = state)
    val outputRms = sqrt(doubleTalk.map { it * it }.average()).toFloat()

    assertFalse(suppressed)
    assertTrue("Expected conversational user voice to pass through, rms=$outputRms", outputRms > 0.06f)
  }

  @Test
  fun hardwareAecEnabledWithUncorrelatedUserSpeech_passesUntouched() {
    val aec = SoftwareAcousticEchoCanceller()
    val frameSize = 320
    val delaySamples = 640

    val refSignal = FloatArray(4_800) { i ->
      (0.30 * sin(2.0 * PI * 250.0 * i / 16000.0)).toFloat()
    }
    aec.pushReferenceSamplesAt16k(refSignal, playbackDelaySamples16k = delaySamples)

    // Hardware AEC already cancelled speaker echo, leaving clean uncorrelated soft user voice.
    val userVoice = FloatArray(frameSize) { n ->
      (0.05 * sin(2.0 * PI * 930.0 * n / 16000.0)).toFloat()
    }
    val originalSample = userVoice[42]

    val suppressed =
      aec.processMicFrame(
        userVoice,
        state =
          EchoSuppressionState(
            isBuiltInSpeakerActive = true,
            speakerVolumeRatio = 0.9f,
            isPcmPlaybackActive = true,
            isHardwareAecEnabled = true,
          ),
      )

    assertFalse(suppressed)
    assertEquals(originalSample, userVoice[42], 0.0001f)
  }
}
