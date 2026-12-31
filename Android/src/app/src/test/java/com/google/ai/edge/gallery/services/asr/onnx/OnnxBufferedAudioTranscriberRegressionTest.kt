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

package com.google.ai.edge.gallery.services.asr.onnx

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnnxBufferedAudioTranscriberRegressionTest {

  private fun buildCohereTestVocab(extraWords: List<String>): Pair<OnnxAsrVocab, Map<String, Int>> {
    val tokens =
      mutableListOf(
        "<unk>",
        "<|endoftext|>",
        "<|nospeech|>",
        OnnxAsrVocab.SENTENCEPIECE_SPACE.toString(),
        "<|startofcontext|>",
        "<|startoftranscript|>",
        "<|pnc|>",
        "<|verbatim|>",
        "<|en|>",
        "<|unklang|>",
      )
    val wordTokenIds = linkedMapOf<String, Int>()
    for (word in extraWords) {
      val piece = "${OnnxAsrVocab.SENTENCEPIECE_SPACE}$word"
      wordTokenIds[word] = tokens.size
      tokens.add(piece)
    }
    val idToToken = tokens.toTypedArray()
    val tokenToId = idToToken.withIndex().associate { (idx, tok) -> tok to idx }
    val tokenCounts = idToToken.associateWith { 1 }
    return OnnxAsrVocab(idToToken, tokenToId, tokenCounts) to wordTokenIds
  }

  private fun modulatedSpeechTone(sampleCount: Int): FloatArray {
    val sampleRate = 16_000.0
    return FloatArray(sampleCount) { i ->
      val t = i / sampleRate
      val carrier = sin(2.0 * PI * 440.0 * t) + 0.5 * sin(2.0 * PI * 880.0 * t)
      val envelope = 0.05 + 0.20 * (0.5 + 0.5 * sin(2.0 * PI * 3.0 * t))
      (envelope * carrier).toFloat()
    }
  }

  @Test
  fun selectCommitWordCountPreservesMiddleWordsWhenPreviousInterimLagged() {
    val previousWords = listOf("How")
    val newWindowWords =
      listOf("How", "do", "you", "say", "hippo", "in", "Chinese", "River", "Horse.")

    // 6.0s window keeping 1.5s trailing seam overlap discards 75% (4.5s) on the left.
    val commitCount =
      OnnxBufferedAudioTranscriber.selectCommitWordCount(
        previousWords = previousWords,
        newWindowWords = newWindowWords,
        windowSampleCount = 96_000,
        overlapSampleCount = 24_000,
      )

    assertTrue(
      "Must commit proportional left words instead of freezing at lagged lcpCount=1 (got $commitCount)",
      commitCount >= 6,
    )
    assertTrue("Must keep at least one trailing seam word", commitCount < newWindowWords.size)
  }

  @Test
  fun cohereSingleSegmentModeTranscribesLongSegmentWithoutMidWindowTruncation() {
    val expectedWords =
      listOf(
        "How'd",
        "you",
        "say",
        "girl",
        "in",
        "Chinese",
        "long",
        "neck",
        "deer?",
        "Okay,",
        "what",
        "about",
        "hippo",
        "river",
        "horse.",
      )
    val (vocab, wordIds) = buildCohereTestVocab(expectedWords)
    val emittedIds = expectedWords.map { wordIds.getValue(it) }

    var backendCalls = 0
    val fakeBackend =
      object : CohereOnnxBackend {
        override fun transcribe(
          features: NemoMelFeatures,
          promptIds: LongArray,
          eosTokenId: Int,
          noSpeechTokenId: Int?,
        ): List<Int> {
          backendCalls++
          return emittedIds
        }

        override fun close() {}
      }

    var fakeNowMs = 1_000L
    val transcriber =
      CohereOnnxAudioTranscriber(
        backend = fakeBackend,
        vocab = vocab,
        initialLanguageCode = "en-US",
        clockMs = { fakeNowMs },
        monotonicClockMs = { fakeNowMs },
      )
    transcriber.setStreamingInterimEnabled(false)

    // Stream 6.75s (> 6.0s maxActiveWindowSamples) in 100ms chunks.
    val audio = modulatedSpeechTone(sampleCount = 108_000)
    var offset = 0
    while (offset < audio.size) {
      val chunk = audio.copyOfRange(offset, minOf(offset + 1_600, audio.size))
      val res = transcriber.transcribe(chunk, endOfStream = false)
      assertTrue("Single-segment mode must not emit partial seam commits mid-segment", res.segments().isEmpty())
      fakeNowMs += 100L
      offset += chunk.size
    }
    assertEquals("Backend must wait until endOfStream in single-segment mode", 0, backendCalls)

    val finalResult = transcriber.transcribe(FloatArray(0), endOfStream = true)
    assertEquals("Backend should decode the whole segment in a single pass", 1, backendCalls)
    assertEquals(1, finalResult.segments().size)
    assertTrue(finalResult.segments()[0].isFinal)
    assertEquals(expectedWords.joinToString(" "), finalResult.segments()[0].transcript())
  }

  @Test
  fun prewarmRestoresAdaptiveStreamingAfterSingleSegmentMode() {
    val words = listOf("First", "clause", "middle", "part", "trailing", "word")
    val (vocab, wordIds) = buildCohereTestVocab(words)
    var backendCalls = 0
    val fakeBackend =
      object : CohereOnnxBackend {
        override fun transcribe(
          features: NemoMelFeatures,
          promptIds: LongArray,
          eosTokenId: Int,
          noSpeechTokenId: Int?,
        ): List<Int> {
          backendCalls++
          return words.map { wordIds.getValue(it) }
        }

        override fun close() {}
      }

    var fakeNowMs = 1_000L
    val transcriber =
      CohereOnnxAudioTranscriber(
        backend = fakeBackend,
        vocab = vocab,
        initialLanguageCode = "en-US",
        clockMs = { fakeNowMs },
        monotonicClockMs = { fakeNowMs },
      )

    // Simulate a file-ASR turn followed by prewarm() before resuming live streaming.
    transcriber.setStreamingInterimEnabled(false)
    transcriber.prewarm()

    val audio = modulatedSpeechTone(sampleCount = 96_000)
    var interimCount = 0
    var offset = 0
    while (offset < audio.size) {
      val chunk = audio.copyOfRange(offset, minOf(offset + 1_600, audio.size))
      val res = transcriber.transcribe(chunk, endOfStream = false)
      if (res.segments().isNotEmpty()) {
        interimCount += res.segments().size
      }
      fakeNowMs += 100L
      offset += chunk.size
    }

    assertTrue("Adaptive streaming must re-enable after prewarm()", interimCount > 0)
    assertTrue("Backend should run during restored adaptive streaming", backendCalls > 0)
  }
}
