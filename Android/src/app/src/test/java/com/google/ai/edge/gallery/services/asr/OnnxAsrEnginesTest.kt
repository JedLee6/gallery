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

import com.google.ai.edge.gallery.services.asr.onnx.CanaryOnnxAudioTranscriber
import com.google.ai.edge.gallery.services.asr.onnx.CanaryOnnxBackend
import com.google.ai.edge.gallery.services.asr.onnx.CohereOnnxAudioTranscriber
import com.google.ai.edge.gallery.services.asr.onnx.CohereOnnxBackend
import com.google.ai.edge.gallery.services.asr.onnx.NemoMelExtractor
import com.google.ai.edge.gallery.services.asr.onnx.NemoMelFeatures
import com.google.ai.edge.gallery.services.asr.onnx.NemoTdtOnnxAudioTranscriber
import com.google.ai.edge.gallery.services.asr.onnx.NemoTdtOnnxBackend
import com.google.ai.edge.gallery.services.asr.onnx.OnnxAsrRuntime
import com.google.ai.edge.gallery.services.asr.onnx.OnnxAsrVocab
import com.google.ai.edge.gallery.services.asr.onnx.TdtEncodedFrames
import com.google.ai.edge.gallery.services.asr.onnx.TdtJoinerStepResult
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnnxAsrEnginesTest {

  private fun modulatedSpeechLikeWave(numSamples: Int = 16_000): FloatArray =
    FloatArray(numSamples) { i ->
      val t = i / 16_000.0
      val env = 0.25 + 0.2 * sin(2.0 * PI * 3.0 * t)
      (env * sin(2.0 * PI * (300.0 + 900.0 * t) * t)).toFloat()
    }

  @Test
  fun nemoMelExtractor_extractsNormalizedSlaneyFeaturesAndTrailingFrame() {
    val extractor = NemoMelExtractor(nMels = 128)
    val signal = modulatedSpeechLikeWave(16_000)

    val withTrailing = extractor.extract(signal, includeTrailingFrame = true)
    assertEquals(128, withTrailing.nMels)
    assertEquals(100, withTrailing.validFrames)
    assertEquals(101, withTrailing.numFrames)
    assertEquals(128 * 101, withTrailing.data.size)
    assertTrue("Expected dynamic features, got maxAbs=${withTrailing.maxAbsValue}", withTrailing.maxAbsValue > 1.0f)

    // Trailing frame (index 100) must be zeroed out across all mel bins.
    for (m in 0 until 128) {
      assertEquals(0f, withTrailing.data[m * withTrailing.numFrames + 100], 0f)
    }

    // Each mel bin should be zero-mean normalized across validFrames.
    for (m in 0 until 128) {
      var sum = 0.0
      for (t in 0 until withTrailing.validFrames) {
        sum += withTrailing.data[m * withTrailing.numFrames + t]
      }
      val mean = (sum / withTrailing.validFrames).toFloat()
      assertEquals("Mel bin $m mean not ~0", 0f, mean, 1e-3f)
    }

    val withoutTrailing = extractor.extract(signal, includeTrailingFrame = false)
    assertEquals(100, withoutTrailing.validFrames)
    assertEquals(100, withoutTrailing.numFrames)
    assertEquals(128 * 100, withoutTrailing.data.size)

    val empty = extractor.extract(FloatArray(0))
    assertEquals(0, empty.validFrames)
    assertEquals(0f, empty.maxAbsValue, 0f)
  }

  @Test
  fun onnxAsrVocab_decodesUtf8ByteFallbackAndStripsPunctuationSpaces() {
    val vocabText =
      """
      <unk> 0
      <|endoftext|> 1
      <blk> 2
      ▁Hallo 3
      ▁Welt 4
      ▁Gr 5
      <0xC3> 6
      <0xBC> 7
      ße 8
      ▁! 9
      """.trimIndent()
    val vocab = OnnxAsrVocab.parse(vocabText)

    assertEquals(2, vocab.blankId)
    assertEquals("Hallo Welt Grüße !", vocab.decode(listOf(3, 4, 5, 6, 7, 8, 9), stripSpaceBeforePunctuation = false))
    assertEquals("Hallo Welt Grüße!", vocab.decode(listOf(3, 4, 5, 6, 7, 8, 9), stripSpaceBeforePunctuation = true))
    assertEquals("Hallo", vocab.decode(listOf(0, 1, 2, 3), stripSpaceBeforePunctuation = true))
  }

  @Test
  fun onnxAsrRuntime_normalizesBcp47TagsAndArgmax() {
    assertNull(OnnxAsrRuntime.normalizeIso639_1("auto"))
    assertNull(OnnxAsrRuntime.normalizeIso639_1("  "))
    assertEquals("de", OnnxAsrRuntime.normalizeIso639_1("de-DE"))
    assertEquals("zh", OnnxAsrRuntime.normalizeIso639_1("cmn-Hans-CN"))
    assertEquals("he", OnnxAsrRuntime.normalizeIso639_1("iw-IL"))
    assertEquals("id", OnnxAsrRuntime.normalizeIso639_1("in-ID"))
    assertEquals("en", OnnxAsrRuntime.normalizeIso639_1("en-US"))

    val scores = floatArrayOf(-1f, 3f, 2f, 9f, 4f)
    assertEquals(2, OnnxAsrRuntime.argmax(scores, offset = 1, count = 3))
  }

  @Test
  fun cohereOnnxTranscriber_buildsAutoAndForcedPromptsAndGatesSilence() {
    val vocab =
      OnnxAsrVocab.parse(
        """
        ▁ 0
        <|startofcontext|> 1
        <|startoftranscript|> 2
        <|endoftext|> 3
        <|pnc|> 4
        <|verbatim|> 5
        <|unklang|> 6
        <|en|> 7
        <|de|> 8
        <|nospeech|> 9
        ▁Guten 10
        ▁Tag 11
        """.trimIndent()
      )

    assertArrayEquals(
      longArrayOf(0L, 1L, 2L, 4L, 5L, 6L),
      CohereOnnxAudioTranscriber.buildPromptIds(vocab, "auto"),
    )
    assertArrayEquals(
      longArrayOf(0L, 1L, 2L, 4L, 5L, 8L),
      CohereOnnxAudioTranscriber.buildPromptIds(vocab, "de-DE"),
    )

    val recordedPrompts = mutableListOf<LongArray>()
    val fakeBackend =
      object : CohereOnnxBackend {
        override fun transcribe(
          features: NemoMelFeatures,
          promptIds: LongArray,
          eosTokenId: Int,
          noSpeechTokenId: Int?,
        ): List<Int> {
          recordedPrompts.add(promptIds)
          assertEquals(3, eosTokenId)
          assertEquals(9, noSpeechTokenId)
          return listOf(10, 11)
        }

        override fun close() {}
      }

    val transcriber =
      CohereOnnxAudioTranscriber(
        backend = fakeBackend,
        vocab = vocab,
        initialLanguageCode = "auto",
        clockMs = { 1_234L },
      )

    // Digital silence and constant 1-frame signal (maxAbsValue <= 1.0f) must skip backend.
    assertTrue(transcriber.transcribe(FloatArray(3_200), endOfStream = true).segments().isEmpty())
    assertTrue(
      transcriber.transcribe(FloatArray(240) { 0.2f }, endOfStream = true).segments().isEmpty()
    )
    assertEquals(0, recordedPrompts.size)

    // Buffered streaming waits for endOfStream, then runs with forced language.
    transcriber.setLanguageCode("de-DE")
    val wave = modulatedSpeechLikeWave(16_000)
    assertTrue(transcriber.transcribe(wave.copyOfRange(0, 8_000), endOfStream = false).segments().isEmpty())
    val result = transcriber.transcribe(wave.copyOfRange(8_000, 16_000), endOfStream = true)

    assertEquals(1, recordedPrompts.size)
    assertArrayEquals(longArrayOf(0L, 1L, 2L, 4L, 5L, 8L), recordedPrompts.single())
    assertEquals("Guten Tag", result.segments().single().transcript())
    assertTrue(result.segments().single().isFinal())
    assertEquals(1_234L, result.timestampMs())
  }

  @Test
  fun nemoTdtOnnxTranscriber_supportsThreeGraphDurationSkipAndTwoGraphMaxTokenAdvance() {
    val vocab =
      OnnxAsrVocab.parse(
        """
        ▁Hallo 0
        ▁Welt 1
        ▁, 2
        <blk> 3
        """.trimIndent()
      )
    val vocabSize = vocab.size // 4
    val numDurations = 3 // skips 0, 1, 2
    fun tdtLogits(tokenId: Int, durationSkip: Int): FloatArray =
      FloatArray(vocabSize + numDurations) { -10f }.also {
        it[tokenId] = 10f
        it[vocabSize + durationSkip] = 10f
      }

    // Case 1: 3-graph (usesSeparateJoiner = true) with duration skip 2 jumping past frame 1.
    val joinerFramesSeen = mutableListOf<Float>()
    val decoderTokensSeen = mutableListOf<Int>()
    var t0Emitted = false
    var t2EmittedHallo = false
    val threeGraphBackend =
      object : NemoTdtOnnxBackend {
        override val stateDim = 2
        override val stateLayers = 1
        override val usesSeparateJoiner = true

        override fun encode(features: NemoMelFeatures): TdtEncodedFrames =
          TdtEncodedFrames(frames = floatArrayOf(0f, 1f, 2f), numFrames = 3, encDim = 1)

        override fun runDecoder(
          tokenId: Int,
          states: Pair<FloatArray, FloatArray>,
        ): Pair<FloatArray, Pair<FloatArray, FloatArray>> {
          decoderTokensSeen.add(tokenId)
          return floatArrayOf(tokenId.toFloat()) to states
        }

        override fun runJoiner(encFrame: FloatArray, decEmbedding: FloatArray): FloatArray {
          val frameTag = encFrame[0]
          joinerFramesSeen.add(frameTag)
          return when {
            abs(frameTag - 0f) < 0.01f && !t0Emitted -> {
              t0Emitted = true
              tdtLogits(tokenId = 0, durationSkip = 0) // "Hallo", stay on t=0
            }
            abs(frameTag - 0f) < 0.01f -> {
              tdtLogits(tokenId = 3, durationSkip = 2) // <blk>, skip to t=2
            }
            abs(frameTag - 2f) < 0.01f && !t2EmittedHallo -> {
              t2EmittedHallo = true
              tdtLogits(tokenId = 1, durationSkip = 0) // "Welt", stay on t=2
            }
            else -> tdtLogits(tokenId = 2, durationSkip = 1) // ",", advance to t=3 (end)
          }
        }

        override fun runDecoderJoint(
          encFrame: FloatArray,
          tokenId: Int,
          states: Pair<FloatArray, FloatArray>,
        ): TdtJoinerStepResult = error("Unexpected 2-graph call")

        override fun close() {}
      }

    val threeGraphTranscriber = NemoTdtOnnxAudioTranscriber(backend = threeGraphBackend, vocab = vocab)
    val threeGraphOut =
      threeGraphTranscriber.transcribe(modulatedSpeechLikeWave(8_000), endOfStream = true)
    assertEquals("Hallo Welt,", threeGraphOut.segments().single().transcript())
    assertEquals(listOf(0f, 0f, 2f, 2f), joinerFramesSeen)
    assertEquals(listOf(3, 0, 1, 2), decoderTokensSeen)

    // Case 2: 2-graph (usesSeparateJoiner = false) hitting maxTokensPerFrame=2 and blank skip=0.
    val twoGraphFramesSeen = mutableListOf<Float>()
    val twoGraphBackend =
      object : NemoTdtOnnxBackend {
        override val stateDim = 2
        override val stateLayers = 1
        override val usesSeparateJoiner = false

        override fun encode(features: NemoMelFeatures): TdtEncodedFrames =
          TdtEncodedFrames(frames = floatArrayOf(0f, 1f), numFrames = 2, encDim = 1)

        override fun runDecoder(
          tokenId: Int,
          states: Pair<FloatArray, FloatArray>,
        ) = error("Unexpected 3-graph call")

        override fun runJoiner(encFrame: FloatArray, decEmbedding: FloatArray): FloatArray =
          error("Unexpected 3-graph call")

        override fun runDecoderJoint(
          encFrame: FloatArray,
          tokenId: Int,
          states: Pair<FloatArray, FloatArray>,
        ): TdtJoinerStepResult {
          val frameTag = encFrame[0]
          twoGraphFramesSeen.add(frameTag)
          val logits =
            if (abs(frameTag - 0f) < 0.01f) {
              tdtLogits(tokenId = 0, durationSkip = 0) // repeats "Hallo" with skip=0
            } else {
              tdtLogits(tokenId = 3, durationSkip = 0) // blank with skip=0 must still advance!
            }
          return TdtJoinerStepResult(logits = logits, nextStates = states)
        }

        override fun close() {}
      }

    val twoGraphTranscriber =
      NemoTdtOnnxAudioTranscriber(
        backend = twoGraphBackend,
        vocab = vocab,
        maxTokensPerFrame = 2,
      )
    val twoGraphOut =
      twoGraphTranscriber.transcribe(modulatedSpeechLikeWave(8_000), endOfStream = true)
    assertEquals("Hallo Hallo", twoGraphOut.segments().single().transcript())
    assertEquals(listOf(0f, 0f, 1f), twoGraphFramesSeen)
  }

  @Test
  fun canaryOnnxTranscriber_buildsTranscriptionOnlyPromptsForSingleAndMergedVocabs() {
    val sharedTags =
      """
      <|startofcontext|> 1
      <|startoftranscript|> 2
      <|endoftext|> 3
      <|emo:undefined|> 4
      <|pnc|> 5
      <|noitn|> 6
      <|notimestamp|> 7
      <|nodiarize|> 8
      <|en|> 9
      <|de|> 10
      ▁Guten 11
      ▁Abend 12
      """.trimIndent()

    // Canary 1B v2: single SentencePiece space piece -> prepended at index 0.
    val canary1bVocab = OnnxAsrVocab.parse("▁ 0\n$sharedTags")
    assertArrayEquals(
      longArrayOf(0L, 1L, 2L, 4L, 10L, 10L, 5L, 6L, 7L, 8L),
      CanaryOnnxAudioTranscriber.buildTranscriptionPromptIds(canary1bVocab, "de-DE"),
    )
    // Unsupported language falls back to <|en|>, still enforcing target == source.
    assertArrayEquals(
      longArrayOf(0L, 1L, 2L, 4L, 9L, 9L, 5L, 6L, 7L, 8L),
      CanaryOnnxAudioTranscriber.buildTranscriptionPromptIds(canary1bVocab, "ja-JP"),
    )

    // Canary 180M Flash: multiple '▁' pieces -> omits leading prefix token.
    val canary180mVocab = OnnxAsrVocab.parse("▁ 0\n▁ 13\n$sharedTags")
    assertArrayEquals(
      longArrayOf(1L, 2L, 4L, 10L, 10L, 5L, 6L, 7L, 8L),
      CanaryOnnxAudioTranscriber.buildTranscriptionPromptIds(canary180mVocab, "de-DE"),
    )

    val capturedPrompts = mutableListOf<LongArray>()
    val fakeCanaryBackend =
      object : CanaryOnnxBackend {
        override fun transcribe(
          features: NemoMelFeatures,
          promptIds: LongArray,
          eosTokenId: Int,
          maxSequenceLength: Int,
        ): List<Int> {
          capturedPrompts.add(promptIds)
          assertEquals(3, eosTokenId)
          assertEquals(512, maxSequenceLength)
          assertEquals(101, features.numFrames) // Canary uses includeTrailingFrame = true
          return listOf(11, 12)
        }

        override fun close() {}
      }

    val transcriber =
      CanaryOnnxAudioTranscriber(
        backend = fakeCanaryBackend,
        vocab = canary1bVocab,
        maxSequenceLength = 512,
        initialLanguageCode = "de-DE",
      )
    val result = transcriber.transcribe(modulatedSpeechLikeWave(16_000), endOfStream = true)
    assertEquals("Guten Abend", result.segments().single().transcript())
    assertArrayEquals(
      longArrayOf(0L, 1L, 2L, 4L, 10L, 10L, 5L, 6L, 7L, 8L),
      capturedPrompts.single(),
    )
  }

  @Test
  fun cohereSelfCacheResolution_andLastTokenLogitOffset_andQuietSpeechGateWork() {
    // Dynamic batch dim (-1) exported by sherpa-onnx Cohere Nano must resolve concretely to 1L.
    assertArrayEquals(
      longArrayOf(4L, 1L, 4L, 1024L, 128L),
      CohereOnnxAudioTranscriber.resolveSelfCacheShape(longArrayOf(4L, -1L, 4L, 1024L, 128L)),
    )
    assertArrayEquals(
      longArrayOf(8L, 1L, 4L, 1024L, 128L),
      CohereOnnxAudioTranscriber.resolveSelfCacheShape(longArrayOf(8L, 1L, 4L, -1L, 128L)),
    )

    // Last-token logit offset handles both [1, 1, V] (Canary v2 / Flash) and [1, promptLen, V].
    assertEquals(
      0,
      OnnxAsrRuntime.lastTokenLogitOffset(
        logitsSize = 5248,
        vocabSize = 5248,
        logitsShape = longArrayOf(1L, 1L, 5248L),
      ),
    )
    assertEquals(
      5 * 5248,
      OnnxAsrRuntime.lastTokenLogitOffset(
        logitsSize = 6 * 5248,
        vocabSize = 5248,
        logitsShape = longArrayOf(1L, 6L, 5248L),
      ),
    )

    // Quiet audible speech (~0.00105 RMS, e.g. unscaled en_test.wav) still transcribes through ONNX gate.
    val vocab =
      OnnxAsrVocab.parse(
        """
        <|startofcontext|> 1
        <|startoftranscript|> 2
        <|endoftext|> 3
        <|emo:undefined|> 4
        <|pnc|> 5
        <|noitn|> 6
        <|notimestamp|> 7
        <|nodiarize|> 8
        <|en|> 9
        ▁hello 10
        """.trimIndent()
      )
    var calls = 0
    val canary =
      CanaryOnnxAudioTranscriber(
        backend =
          object : CanaryOnnxBackend {
            override fun transcribe(
              features: NemoMelFeatures,
              promptIds: LongArray,
              eosTokenId: Int,
              maxSequenceLength: Int,
            ): List<Int> {
              calls++
              return listOf(10)
            }

            override fun close() {}
          },
        vocab = vocab,
      )
    val quietWave = modulatedSpeechLikeWave(16_000).let { w -> FloatArray(w.size) { w[it] * 0.005f } }
    val out = canary.transcribe(quietWave, endOfStream = true)
    assertEquals(1, calls)
    assertEquals("hello", out.segments().single().transcript())
  }
}
