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
import org.junit.Assert.assertNotEquals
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

  @Test
  fun nemoTdtOnnxEmitsAcousticWordTimestampsAndResetsOnPrewarm() {
    val tokens =
      arrayOf(
        "<unk>",
        "<blk>",
        "${OnnxAsrVocab.SENTENCEPIECE_SPACE}How",
        "'d",
        "${OnnxAsrVocab.SENTENCEPIECE_SPACE}you",
        "${OnnxAsrVocab.SENTENCEPIECE_SPACE}say",
        "${OnnxAsrVocab.SENTENCEPIECE_SPACE}hip",
        "po",
        ".",
      )
    val tokenToId = tokens.withIndex().associate { (i, tok) -> tok to i }
    val vocab = OnnxAsrVocab(tokens, tokenToId, tokens.associateWith { 1 })
    val vocabSize = vocab.size
    val blankId = vocab.blankId

    // 25 encoder frames over 2.0s audio (80 ms per frame).
    val totalFrames = 25
    val encDim = 4
    // Map frame -> list of (tokenId, skip) pairs emitted at that frame.
    val schedule =
      mapOf(
        2 to listOf(2 to 1), // ▁How at frame 2 -> frame 3
        3 to listOf(3 to 2), // 'd at frame 3 -> frame 5 ("How'd" spans 2..5)
        6 to listOf(4 to 3), // ▁you at frame 6 -> frame 9
        10 to listOf(5 to 0, 6 to 3), // ▁say & ▁hip both starting frame 10 -> subdivided
        13 to listOf(7 to 2), // po merges into "hippo" [10..15)
        16 to listOf(8 to 1), // punctuation '.' should not become a standalone spoken word
      )

    var cursorFrame = -1
    var cursorIdx = 0
    val fakeTdtBackend =
      object : NemoTdtOnnxBackend {
        override val stateDim: Int = 2
        override val stateLayers: Int = 1
        override val usesSeparateJoiner: Boolean = true

        override fun encode(features: NemoMelFeatures): TdtEncodedFrames {
          val frames = FloatArray(totalFrames * encDim)
          for (f in 0 until totalFrames) {
            frames[f * encDim] = f.toFloat()
          }
          return TdtEncodedFrames(frames = frames, numFrames = totalFrames, encDim = encDim)
        }

        override fun runDecoder(
          tokenId: Int,
          states: Pair<FloatArray, FloatArray>,
        ): Pair<FloatArray, Pair<FloatArray, FloatArray>> =
          FloatArray(encDim) to (FloatArray(2) to FloatArray(2))

        override fun runJoiner(encFrame: FloatArray, decEmbedding: FloatArray): FloatArray {
          val frame = encFrame[0].toInt()
          if (frame != cursorFrame) {
            cursorFrame = frame
            cursorIdx = 0
          }
          val emission = schedule[frame]?.getOrNull(cursorIdx++)
          val tok = emission?.first ?: blankId
          val dur = emission?.second ?: 1
          val numDurations = 5
          val logits = FloatArray(vocabSize + numDurations) { -10f }
          logits[tok] = 10f
          logits[vocabSize + dur.coerceIn(0, numDurations - 1)] = 10f
          return logits
        }

        override fun runDecoderJoint(
          encFrame: FloatArray,
          tokenId: Int,
          states: Pair<FloatArray, FloatArray>,
        ): TdtJoinerStepResult = error("unused in 3-graph test")

        override fun close() {}
      }

    val transcriber =
      NemoTdtOnnxAudioTranscriber(
        backend = fakeTdtBackend,
        vocab = vocab,
        interimConfig = OnnxInterimStreamingConfig(enabled = false),
      )

    val audio2s = modulatedSpeechTone(32_000)
    val mid = transcriber.transcribe(audio2s, endOfStream = false)
    assertTrue(mid.segments().isEmpty())

    val finalRes = transcriber.transcribe(FloatArray(0), endOfStream = true)
    assertEquals(1, finalRes.segments().size)
    assertEquals("How'd you say hippo.", finalRes.segments()[0].transcript())

    val words = transcriber.latestWordTimestamps()
    assertEquals(listOf("How'd", "you", "say", "hippo"), words.map { it.word })

    // Verify monotonic acoustic timings anchored to the 80ms conformer frames (2..20)
    assertEquals(160L, words[0].startMs) // frame 2 * 80ms = 160ms
    assertEquals(400L, words[0].endMs) // frame 5 * 80ms = 400ms
    assertEquals(480L, words[1].startMs) // frame 6 * 80ms = 480ms
    assertEquals(720L, words[1].endMs) // frame 9 * 80ms = 720ms
    assertTrue("say and hippo must have non-overlapping starts", words[3].startMs > words[2].startMs)
    assertNotEquals(words[2].startMs, words[3].startMs)
    assertEquals(1200L, words[3].endMs) // frame 15 * 80ms = 1200ms

    transcriber.prewarm()
    assertTrue("prewarm must clear cached word timestamps", transcriber.latestWordTimestamps().isEmpty())
  }
}
