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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class LiveChatVoiceClipRecorderTest {

  @Test
  fun consumeUtterance_keepsPreRollAndSpeechAndTrimsLongTrailingSilence() {
    val recorder =
      LiveChatVoiceClipRecorder(
        speechAmplitudeThreshold = 0.05f,
        preRollMaxBytes = 400,
        tailSilenceBytes = 100,
        minClipBytes = 200,
        maxClipBytes = 10_000,
      )

    // Older pre-roll bytes get evicted once total pre-roll exceeds 400.
    recorder.onAudioChunk(ByteArray(300) { 1 }, amplitude = 0.01f)
    recorder.onAudioChunk(ByteArray(300) { 2 }, amplitude = 0.01f)
    // Active speech chunks.
    recorder.onAudioChunk(ByteArray(500) { 3 }, amplitude = 0.25f)
    // Extended trailing silence beyond tailSilenceBytes (100).
    recorder.onAudioChunk(ByteArray(1000) { 0 }, amplitude = 0.005f)

    val captured = recorder.consumeUtterance()

    assertNotNull(captured)
    // Pre-roll evicts the oldest 300-byte chunk once adding the second would exceed 400:
    // 300 (kept pre-roll) + 500 (speech) + 100 (tail) = 900 bytes.
    assertEquals(900, captured!!.size)
    assertEquals(2.toByte(), captured[0])
    assertNull(recorder.consumeUtterance())
  }

  @Test
  fun markSpeechActivity_capturesQuietUtteranceWhenTranscriptArrives() {
    val recorder =
      LiveChatVoiceClipRecorder(
        speechAmplitudeThreshold = 0.1f,
        preRollMaxBytes = 1000,
        tailSilenceBytes = 100,
        minClipBytes = 200,
        maxClipBytes = 10_000,
      )

    recorder.onAudioChunk(ByteArray(400) { 5 }, amplitude = 0.02f)
    recorder.markSpeechActivity()
    recorder.onAudioChunk(ByteArray(400) { 6 }, amplitude = 0.02f)
    recorder.markSpeechActivity()

    val captured = recorder.consumeUtterance()

    assertNotNull(captured)
    assertEquals(800, captured!!.size)
  }

  @Test
  fun consumeUtterance_returnsNullForSilenceOnly() {
    val recorder =
      LiveChatVoiceClipRecorder(
        speechAmplitudeThreshold = 0.05f,
        preRollMaxBytes = 1000,
        tailSilenceBytes = 100,
        minClipBytes = 200,
        maxClipBytes = 10_000,
      )

    recorder.onAudioChunk(ByteArray(600) { 0 }, amplitude = 0.01f)

    assertNull(recorder.consumeUtterance())
  }

  @Test
  fun pcmClipBuffer_enforcesCapacityAndMinBytesWithEvenAlignment() {
    val buffer = LiveChatPcmClipBuffer(minClipBytes = 4, maxClipBytes = 10)

    buffer.append(ByteArray(7) { 1 }, lengthBytes = 7) // aligns to 6
    buffer.append(ByteArray(8) { 2 }, lengthBytes = 8) // only 4 remaining

    val bytes = buffer.consume()
    assertNotNull(bytes)
    assertEquals(10, bytes!!.size)
    assertNull(buffer.consume())
  }

  @Test
  fun consumeUtterance_trimsLongInteriorSilentGapsBetweenPhrases() {
    val recorder =
      LiveChatVoiceClipRecorder(
        speechAmplitudeThreshold = 0.05f,
        preRollMaxBytes = 200,
        tailSilenceBytes = 100,
        minClipBytes = 200,
        maxClipBytes = 20_000,
      )

    // Initial silence (> preRollMaxBytes) gets trimmed to 200B lead-in.
    recorder.onAudioChunk(ByteArray(1000) { 0 }, amplitude = 0.005f)
    // First spoken phrase: 400B
    recorder.onAudioChunk(ByteArray(400) { 3 }, amplitude = 0.30f)
    // 2000B silent gap in the middle of the turn -> should keep only 100B tail + 200B lead-in.
    recorder.onAudioChunk(ByteArray(600) { 0 }, amplitude = 0.005f)
    recorder.onAudioChunk(ByteArray(600) { 0 }, amplitude = 0.005f)
    recorder.onAudioChunk(ByteArray(800) { 0 }, amplitude = 0.005f)
    // Second spoken phrase: 400B
    recorder.onAudioChunk(ByteArray(400) { 4 }, amplitude = 0.30f)
    // Trailing silence: only 100B tail kept.
    recorder.onAudioChunk(ByteArray(1000) { 0 }, amplitude = 0.005f)

    val captured = recorder.consumeUtterance()
    assertNotNull(captured)
    // 200 lead-in + 400 phrase1 + 100 tail + 200 lead-in + 400 phrase2 + 100 tail = 1400B
    // (total raw silent gap of 4000B trimmed down to 700B boundary padding).
    assertEquals(1400, captured!!.size)
  }
}
