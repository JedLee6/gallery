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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteRtLmAudioTranscriberTest {

  @Test
  fun silentChunks_doNotInvokeBackendAndReturnEmpty() {
    var calls = 0
    val transcriber =
      LiteRtLmAudioTranscriber(
        backend =
          AudioLlmTranscriberBackend { _, _ ->
            calls++
            "should not happen"
          }
      )

    val partial = transcriber.transcribe(FloatArray(1600), endOfStream = false)
    val ended = transcriber.finishStream()

    assertTrue(partial.segments().isEmpty())
    assertTrue(ended.segments().isEmpty())
    assertEquals(0, calls)
  }

  @Test
  fun activeSpeech_buffersUntilFinishStreamThenEmitsFinalSegment() {
    var capturedBytes: ByteArray? = null
    var capturedPrompt: String? = null
    val transcriber =
      LiteRtLmAudioTranscriber(
        backend =
          AudioLlmTranscriberBackend { wav, prompt ->
            capturedBytes = wav
            capturedPrompt = prompt
            "  <|end_of_text|>Hello world.  "
          }
      )

    val activeChunk = FloatArray(3200) { if (it % 2 == 0) 0.25f else -0.25f }
    val interim = transcriber.transcribe(activeChunk, endOfStream = false)
    assertTrue(interim.segments().isEmpty())
    assertNull(capturedBytes)

    val finished = transcriber.finishStream()
    assertEquals(1, finished.segments().size)
    assertEquals("Hello world.", finished.segments()[0].transcript())
    assertTrue(finished.segments()[0].isFinal())
    assertEquals(LiteRtLmAudioTranscriber.DEFAULT_TRANSCRIPTION_PROMPT, capturedPrompt)

    val wav = capturedBytes!!
    assertEquals(44 + 3200 * 2, wav.size)
    assertEquals('R'.code.toByte(), wav[0])
    assertEquals('W'.code.toByte(), wav[8])
    assertEquals('d'.code.toByte(), wav[36])
  }

  @Test
  fun discardStream_dropsBufferedSamplesWithoutRunningInference() {
    var calls = 0
    val transcriber =
      LiteRtLmAudioTranscriber(
        backend =
          AudioLlmTranscriberBackend { _, _ ->
            calls++
            "should not run"
          }
      )

    transcriber.transcribe(FloatArray(3200) { 0.3f }, endOfStream = false)
    assertNull(transcriber.discardStream())
    val postDiscard = transcriber.finishStream()

    assertEquals(0, calls)
    assertTrue(postDiscard.segments().isEmpty())
  }

  @Test
  fun maxSegmentSamples_flushesSpeechBeforeBufferGrowsUnbounded() {
    var calls = 0
    val transcriber =
      LiteRtLmAudioTranscriber(
        backend =
          AudioLlmTranscriberBackend { _, _ ->
            calls++
            "segment $calls"
          },
        maxSegmentSamples = 3200,
      )

    val result = transcriber.transcribe(FloatArray(3200) { 0.2f }, endOfStream = false)

    assertEquals(1, calls)
    assertEquals(listOf("segment 1"), result.segments().map { it.transcript() })
    assertTrue(transcriber.finishStream().segments().isEmpty())
  }

  @Test
  fun cleanTranscript_removesControlTokensAndRolePrefix() {
    assertEquals(
      "Good morning, everyone.",
      LiteRtLmAudioTranscriber.cleanTranscript("ASSISTANT: Good morning,\n everyone.<|end_of_text|>"),
    )
    assertFalse(LiteRtLmAudioTranscriber.hasVoiceEnergy(FloatArray(3200)))
  }

  @Test
  fun forcedLanguageCode_updatesPromptDynamicallyBetweenAutoAndForced() {
    val prompts = mutableListOf<String>()
    val transcriber =
      LiteRtLmAudioTranscriber(
        backend =
          AudioLlmTranscriberBackend { _, prompt ->
            prompts += prompt
            "ok"
          }
      )

    val speech = FloatArray(3200) { if (it % 2 == 0) 0.25f else -0.25f }

    // Default auto-detect
    transcriber.transcribe(speech, endOfStream = true)
    assertEquals(LiteRtLmAudioTranscriber.DEFAULT_TRANSCRIPTION_PROMPT, prompts.last())

    // Force German without reconstructing transcriber
    transcriber.setLanguageCode("de-DE")
    transcriber.transcribe(speech, endOfStream = true)
    assertTrue(prompts.last().contains("The speech is in German."))
    assertTrue(prompts.last().contains("do not translate"))

    // Force Japanese
    transcriber.setLanguageCode("ja-JP")
    transcriber.transcribe(speech, endOfStream = true)
    assertTrue(prompts.last().contains("The speech is in Japanese."))

    // Switch back to Auto-detect
    transcriber.setLanguageCode(AsrDefaults.AUTO_DETECT_LANGUAGE_CODE)
    transcriber.transcribe(speech, endOfStream = true)
    assertEquals(LiteRtLmAudioTranscriber.DEFAULT_TRANSCRIPTION_PROMPT, prompts.last())
  }
}
