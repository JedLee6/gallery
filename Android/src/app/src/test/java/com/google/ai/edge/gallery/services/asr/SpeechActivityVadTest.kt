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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechActivityVadTest {

  private fun voicedSpeechChunk(amplitude: Float = 0.08f, freqHz: Double = 320.0): FloatArray =
    FloatArray(1_600) { i ->
      (amplitude * sin(2.0 * PI * freqHz * i / 16000.0)).toFloat()
    }

  private fun quietNoiseChunk(amplitude: Float = 0.003f): FloatArray =
    FloatArray(1_600) { i ->
      (amplitude * sin(2.0 * PI * 220.0 * i / 16000.0)).toFloat()
    }

  @Test
  fun silenceAndDigitalZeros_areSkippedWithoutOpeningVad() {
    val vad = SpeechActivityVad()
    val zeros = FloatArray(1_600)

    repeat(10) {
      assertEquals(SpeechVadDecision.Skip, vad.processChunk(zeros))
      assertEquals(SpeechVadDecision.Skip, vad.processChunk(quietNoiseChunk()))
    }
    assertFalse(vad.isActive)
  }

  @Test
  fun briefSwallowClickOrHighFreqSlurp_isRejected() {
    val vad = SpeechActivityVad()

    // Single brief voiced-like 100ms gulp followed by silence must not open VAD.
    assertEquals(SpeechVadDecision.Skip, vad.processChunk(voicedSpeechChunk(amplitude = 0.09f)))
    assertEquals(SpeechVadDecision.Skip, vad.processChunk(quietNoiseChunk()))
    assertFalse(vad.isActive)

    // Sharp impulsive click/clink (high crest factor > 6.8) even across 2 chunks must not open.
    val clickChunk = FloatArray(1_600).apply {
      this[200] = 0.75f
      this[201] = -0.70f
    }
    assertEquals(SpeechVadDecision.Skip, vad.processChunk(clickChunk))
    assertEquals(SpeechVadDecision.Skip, vad.processChunk(clickChunk.copyOf()))
    assertFalse(vad.isActive)

    // Sustained high-frequency hiss/slurp (e.g., 5500 Hz -> ZCR ~0.68 > 0.42) must not open.
    val slurpChunk = voicedSpeechChunk(amplitude = 0.12f, freqHz = 5500.0)
    assertEquals(SpeechVadDecision.Skip, vad.processChunk(slurpChunk))
    assertEquals(SpeechVadDecision.Skip, vad.processChunk(slurpChunk.copyOf()))
    assertFalse(vad.isActive)
  }

  @Test
  fun sustainedSpeech_opensWithPreRollAndEmitsEndSegmentAfterHangover() {
    val vad = SpeechActivityVad()
    val quietLead = quietNoiseChunk()
    val speech1 = voicedSpeechChunk(amplitude = 0.08f)
    val speech2 = voicedSpeechChunk(amplitude = 0.09f)

    assertEquals(SpeechVadDecision.Skip, vad.processChunk(quietLead))
    assertEquals(SpeechVadDecision.Skip, vad.processChunk(speech1))

    // Second consecutive voiced chunk opens VAD and includes pre-roll chunks.
    val openDecision = vad.processChunk(speech2)
    assertTrue(openDecision is SpeechVadDecision.Feed)
    val fed = (openDecision as SpeechVadDecision.Feed).chunks
    assertEquals(3, fed.size)
    assertTrue(vad.isActive)

    // Hangover feeds trailing silence chunks (default 15), then emits EndSegment on the 16th.
    repeat(SpeechActivityVad.DEFAULT_HANGOVER_CHUNKS) {
      assertTrue(vad.processChunk(FloatArray(1_600)) is SpeechVadDecision.Feed)
      assertTrue(vad.isActive)
    }
    assertEquals(SpeechVadDecision.EndSegment, vad.processChunk(FloatArray(1_600)))
    assertFalse(vad.isActive)
  }

  @Test
  fun speechWithBriefConsonantOrAecDip_opensViaTwoOfThreeWindow() {
    val vad = SpeechActivityVad()
    val speech1 = voicedSpeechChunk(amplitude = 0.05f)
    val briefDip = quietNoiseChunk(amplitude = 0.002f)
    val speech2 = voicedSpeechChunk(amplitude = 0.05f)

    assertEquals(SpeechVadDecision.Skip, vad.processChunk(speech1))
    assertEquals(SpeechVadDecision.Skip, vad.processChunk(briefDip))
    val openDecision = vad.processChunk(speech2)
    assertTrue(openDecision is SpeechVadDecision.Feed)
    assertTrue(vad.isActive)
  }

  @Test
  fun activeSpeechWithFricativesAndBriefPause_continuesWithoutSplittingSegment() {
    val vad = SpeechActivityVad()
    assertEquals(SpeechVadDecision.Skip, vad.processChunk(voicedSpeechChunk(amplitude = 0.07f)))
    assertTrue(vad.processChunk(voicedSpeechChunk(amplitude = 0.07f)) is SpeechVadDecision.Feed)
    assertTrue(vad.isActive)

    // Unvoiced fricatives/sibilants (high frequency / ZCR > 0.42) mid-sentence must stay active
    // even across more than 10 consecutive chunks without prematurely triggering EndSegment.
    val fricativeChunk = voicedSpeechChunk(amplitude = 0.015f, freqHz = 4500.0)
    repeat(15) {
      val decision = vad.processChunk(fricativeChunk)
      assertTrue(decision is SpeechVadDecision.Feed)
      assertTrue(vad.isActive)
    }

    // Brief 1.2s pause (below 1.5s hangover) followed by speech must stay in the same segment.
    repeat(12) {
      assertTrue(vad.processChunk(quietNoiseChunk()) is SpeechVadDecision.Feed)
    }
    assertTrue(vad.processChunk(voicedSpeechChunk(amplitude = 0.06f)) is SpeechVadDecision.Feed)
    assertTrue(vad.isActive)
  }

  @Test
  fun softVoiceAttenuatedByAec_opensResponsiveVadWhileQuietNoiseRemainsFiltered() {
    val vad = SpeechActivityVad()
    // ~0.0057 RMS (~ -45 dBFS): attenuated soft voice should still open reliably within 2 chunks.
    val softVoice1 = voicedSpeechChunk(amplitude = 0.008f)
    val softVoice2 = voicedSpeechChunk(amplitude = 0.008f)

    assertEquals(SpeechVadDecision.Skip, vad.processChunk(quietNoiseChunk(amplitude = 0.003f)))
    assertEquals(SpeechVadDecision.Skip, vad.processChunk(softVoice1))
    assertTrue(vad.processChunk(softVoice2) is SpeechVadDecision.Feed)
    assertTrue(vad.isActive)
  }
}
