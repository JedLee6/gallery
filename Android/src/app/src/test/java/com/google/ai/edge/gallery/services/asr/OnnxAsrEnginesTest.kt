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
import org.junit.Assert.assertFalse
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

  @Test
  fun nemoTdtOnnxTranscriber_adaptiveInterimAndSlidingSeamCommitWork() {
    val vocab =
      OnnxAsrVocab.parse(
        """
        ▁one 0
        ▁two 1
        ▁three 2
        ▁four 3
        ▁five 4
        ▁six 5
        ▁seven 6
        <blk> 7
        """.trimIndent()
      )
    val vocabSize = vocab.size
    fun logits(tok: Int, skip: Int = 1): FloatArray =
      FloatArray(vocabSize + 2) { -10f }.also {
        it[tok] = 10f
        it[vocabSize + skip] = 10f
      }

    var fakeMonoMs = 0L
    var simulatedDecodeDurationMs = 150L
    val recordedSampleSizes = mutableListOf<Int>()
    var windowPhase = 0
    val tokenQueue = ArrayDeque<Int>()
    val fakeBackend =
      object : NemoTdtOnnxBackend {
        override val stateDim = 2
        override val stateLayers = 1
        override val usesSeparateJoiner = true

        override fun encode(features: NemoMelFeatures): TdtEncodedFrames {
          recordedSampleSizes.add(features.validFrames * 160)
          fakeMonoMs += simulatedDecodeDurationMs
          tokenQueue.clear()
          when (windowPhase) {
            0 -> tokenQueue.addAll(listOf(0, 1)) // 0.6s -> "one two"
            1 -> tokenQueue.addAll(listOf(0, 1, 2, 3)) // +0.8s = 1.4s -> "one two three four"
            2 -> tokenQueue.addAll(listOf(0, 1, 2, 3, 4)) // heavy +1.4s -> "one two three four five"
            3 -> tokenQueue.addAll(listOf(0, 1, 2, 3, 4, 5)) // 6.0s slide -> "one two three four five six"
            else -> tokenQueue.addAll(listOf(4, 5, 6)) // post-slide overlap + final -> "five six seven"
          }
          windowPhase++
          return TdtEncodedFrames(
            frames = FloatArray(tokenQueue.size.coerceAtLeast(1)),
            numFrames = tokenQueue.size.coerceAtLeast(1),
            encDim = 1,
          )
        }

        override fun runDecoder(
          tokenId: Int,
          states: Pair<FloatArray, FloatArray>,
        ) = floatArrayOf(1f) to states

        override fun runJoiner(encFrame: FloatArray, decEmbedding: FloatArray): FloatArray =
          if (tokenQueue.isNotEmpty()) logits(tokenQueue.removeFirst(), skip = 1) else logits(7, skip = 1)

        override fun runDecoderJoint(
          encFrame: FloatArray,
          tokenId: Int,
          states: Pair<FloatArray, FloatArray>,
        ): TdtJoinerStepResult = error("Unused")

        override fun close() {}
      }

    val transcriber =
      NemoTdtOnnxAudioTranscriber(
        backend = fakeBackend,
        vocab = vocab,
        monotonicClockMs = { fakeMonoMs },
      )
    val speech = modulatedSpeechLikeWave(160_000)

    // First 500 ms -> no interim yet (< 600 ms floor).
    assertTrue(transcriber.transcribe(speech.copyOfRange(0, 8_000), endOfStream = false).segments().isEmpty())

    // At 600 ms (9_600 samples): first interim fires immediately! Decode took 150 ms -> next wait is max(800, 2*150)=800 ms.
    val pass1 = transcriber.transcribe(speech.copyOfRange(8_000, 9_600), endOfStream = false)
    assertEquals(1, pass1.segments().size)
    assertEquals("one two", pass1.segments()[0].transcript())
    assertFalse(pass1.segments()[0].isFinal())

    // +700 ms (11_200 samples < 800 ms) -> does not trigger yet.
    assertTrue(transcriber.transcribe(speech.copyOfRange(9_600, 20_800), endOfStream = false).segments().isEmpty())

    // +100 ms (total +800 ms since Pass #1) -> triggers Pass #2; simulate heavy 700 ms decode -> next wait becomes 1_400 ms!
    simulatedDecodeDurationMs = 700L
    val pass2 = transcriber.transcribe(speech.copyOfRange(20_800, 22_400), endOfStream = false)
    assertEquals("one two three four", pass2.segments().single().transcript())
    assertFalse(pass2.segments().single().isFinal())

    // +1_200 ms (< 1_400 ms adaptive backoff) -> skipped cleanly without overloading CPU.
    assertTrue(transcriber.transcribe(speech.copyOfRange(22_400, 41_600), endOfStream = false).segments().isEmpty())

    // +200 ms (total +1_400 ms) -> Pass #3 fires ("one two three four five").
    simulatedDecodeDurationMs = 150L
    val pass3 = transcriber.transcribe(speech.copyOfRange(41_600, 44_800), endOfStream = false)
    assertEquals("one two three four five", pass3.segments().single().transcript())

    // Fill up to 6.0 s (96_000 samples) -> triggers sliding seam commit!
    // Prefix agreement with Pass #3 commits "one two three four five" as final and emits "six" as interim.
    val slideResult = transcriber.transcribe(speech.copyOfRange(44_800, 96_000), endOfStream = false)
    assertEquals(2, slideResult.segments().size)
    assertEquals("one two three four five", slideResult.segments()[0].transcript())
    assertTrue(slideResult.segments()[0].isFinal())
    assertEquals("six", slideResult.segments()[1].transcript())
    assertFalse(slideResult.segments()[1].isFinal())

    // Remaining speech + finishStream(): backend outputs "five six seven" on the 1.5s-overlapped window,
    // seam dedup strips "five" (already committed), emitting final "six seven" cleanly with zero duplication!
    val finalOut = transcriber.transcribe(speech.copyOfRange(96_000, 112_000), endOfStream = true)
    assertEquals("six seven", finalOut.segments().single().transcript())
    assertTrue(finalOut.segments().single().isFinal())
    // Post-slide decode buffer retained 1.5 s overlap (24_000) + 1.0 s new (16_000) = 40_000 samples, NOT 112_000!
    assertEquals(40_000, recordedSampleSizes.last())
  }

  @Test
  fun cohereOnnxTranscriber_emitsLiveInterimUpdatesWhileTalking() {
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
        ▁Morgen 11
        """.trimIndent()
      )
    var calls = 0
    val fakeBackend =
      object : CohereOnnxBackend {
        override fun transcribe(
          features: NemoMelFeatures,
          promptIds: LongArray,
          eosTokenId: Int,
          noSpeechTokenId: Int?,
        ): List<Int> {
          calls++
          return if (calls == 1) listOf(10) else listOf(10, 11)
        }

        override fun close() {}
      }

    val transcriber =
      CohereOnnxAudioTranscriber(
        backend = fakeBackend,
        vocab = vocab,
        initialLanguageCode = "de-DE",
      )
    val speech = modulatedSpeechLikeWave(32_000)

    // At 600 ms with endOfStream=false, Cohere emits interim text live instead of waiting until speech finishes.
    val interim = transcriber.transcribe(speech.copyOfRange(0, 9_600), endOfStream = false)
    assertEquals("Guten", interim.segments().single().transcript())
    assertFalse(interim.segments().single().isFinal())

    val finalOut = transcriber.transcribe(speech.copyOfRange(9_600, 16_000), endOfStream = true)
    assertEquals("Guten Morgen", finalOut.segments().single().transcript())
    assertTrue(finalOut.segments().single().isFinal())
    assertEquals(2, calls)
  }

  @Test
  fun seamOverlapHelpers_stripBoundaryOverlapIncludingSplitFragment() {
    val committedTail = listOf("a", "b", "c", "d.")
    assertEquals(
      listOf("e", "f"),
      com.google.ai.edge.gallery.services.asr.onnx.OnnxBufferedAudioTranscriber.stripOverlapWords(
        committedTail,
        listOf("d", "e", "f"),
      ),
    )
    // Cut fragment "oo" followed by >= 2 matched tail words ("c", "d.") is stripped too.
    assertEquals(
      listOf("e", "f"),
      com.google.ai.edge.gallery.services.asr.onnx.OnnxBufferedAudioTranscriber.stripOverlapWords(
        committedTail,
        listOf("oo", "c", "d", "e", "f"),
      ),
    )
  }

  @Test
  fun cohereOnnxTranscriber_sharedEncoderDualDecoderProbesAndLocksWinnerByPureLogProb() {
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
        ▁Hallo 10
        ▁Ich 11
        ▁bin 12
        ▁Softwareentwickler 13
        ▁heute 14
        ▁Each 15
        ▁bean 16
        ▁soft 17
        ▁way 18
        """.trimIndent()
      )
    var dualCalls = 0
    var singleCalls = 0
    val singlePrompts = ArrayList<LongArray>()
    val fakeBackend =
      object : CohereOnnxBackend {
        override fun supportsDualPromptScoring(): Boolean = true

        override fun transcribe(
          features: NemoMelFeatures,
          promptIds: LongArray,
          eosTokenId: Int,
          noSpeechTokenId: Int?,
        ): List<Int> {
          singleCalls++
          singlePrompts.add(promptIds.copyOf())
          return listOf(11, 12, 13, 14) // "Ich bin Softwareentwickler heute"
        }

        override fun transcribeMultiplePrompts(
          features: NemoMelFeatures,
          promptIdsList: List<LongArray>,
          eosTokenId: Int,
          noSpeechTokenId: Int?,
        ): List<com.google.ai.edge.gallery.services.asr.onnx.CohereDecodeResult> {
          dualCalls++
          assertEquals(2, promptIdsList.size)
          return promptIdsList.map { prompt ->
            val isGerman = prompt.last() == 8L
            if (dualCalls == 1) {
              // First interim (600 ms): identical cognate "Hallo" on both branches -> must NOT lock yet.
              com.google.ai.edge.gallery.services.asr.onnx.CohereDecodeResult(
                tokenIds = listOf(10),
                tokenLogProbs = doubleArrayOf(if (isGerman) -0.25 else -0.45),
              )
            } else if (isGerman) {
              // Second interim (~1.5 s): high-confidence German hypothesis.
              com.google.ai.edge.gallery.services.asr.onnx.CohereDecodeResult(
                tokenIds = listOf(11, 12, 13, 14),
                tokenLogProbs = doubleArrayOf(-0.04, -0.05, -0.06, -0.05),
              )
            } else {
              // Diffuse English hypothesis.
              com.google.ai.edge.gallery.services.asr.onnx.CohereDecodeResult(
                tokenIds = listOf(15, 16, 17, 18),
                tokenLogProbs = doubleArrayOf(-0.65, -0.70, -0.60, -0.65),
              )
            }
          }
        }

        override fun close() {}
      }

    var fakeNowMs = 0L
    val transcriber =
      CohereOnnxAudioTranscriber(
        backend = fakeBackend,
        vocab = vocab,
        initialLanguageCode = AsrDefaults.AUTO_DETECT_LANGUAGE_CODE,
        monotonicClockMs = { fakeNowMs },
      )
    transcriber.setCandidateLanguageCodes(listOf("en-US", "de-DE"))

    val speech = modulatedSpeechLikeWave(40_000)

    // Pass 1 (600 ms): identical cognate "Hallo" -> probes both, emits interim, does NOT lock yet.
    val interim1 = transcriber.transcribe(speech.copyOfRange(0, 9_600), endOfStream = false)
    assertEquals("Hallo", interim1.segments().single().transcript())
    assertEquals(1, dualCalls)
    assertEquals(0, singleCalls)
    assertEquals(null, transcriber.latestDetectedLanguage())

    // Pass 2 (+800 ms -> 1.4 s): German wins with clear log-prob margin -> locks de-DE.
    val interim2 = transcriber.transcribe(speech.copyOfRange(9_600, 22_400), endOfStream = false)
    assertEquals("Ich bin Softwareentwickler heute", interim2.segments().single().transcript())
    assertEquals(2, dualCalls)
    assertEquals(0, singleCalls)
    assertEquals("de", transcriber.latestDetectedLanguage()?.languageCode)
    assertTrue((transcriber.latestDetectedLanguage()?.confidence ?: 0f) >= 0.65f)

    // Final pass: reuses locked de-DE with single-decoder path only (no more dual probing).
    val finalOut = transcriber.transcribe(speech.copyOfRange(22_400, 32_000), endOfStream = true)
    assertEquals("Ich bin Softwareentwickler heute", finalOut.segments().single().transcript())
    assertTrue(finalOut.segments().single().isFinal())
    assertEquals(2, dualCalls)
    assertEquals(1, singleCalls)
    assertEquals(8L, singlePrompts.single().last()) // <|de|>
    assertEquals("de", transcriber.latestDetectedLanguage()?.languageCode)

    // Verify Cohere computeTokenLogProb numerical accuracy.
    val sharpLogits = floatArrayOf(-10f, 10f, -10f)
    val lp = CohereOnnxAudioTranscriber.computeTokenLogProb(sharpLogits, 0, 3, 1)
    assertTrue(lp <= 0.0 && lp > -0.001)
  }

  @Test
  fun cohereOnnxTranscriber_blankWhitespaceTokenDoesNotLockDualProbe() {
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
    var dualCalls = 0
    val fakeBackend =
      object : CohereOnnxBackend {
        override fun supportsDualPromptScoring(): Boolean = true

        override fun transcribe(
          features: NemoMelFeatures,
          promptIds: LongArray,
          eosTokenId: Int,
          noSpeechTokenId: Int?,
        ): List<Int> = listOf(10, 11)

        override fun transcribeMultiplePrompts(
          features: NemoMelFeatures,
          promptIdsList: List<LongArray>,
          eosTokenId: Int,
          noSpeechTokenId: Int?,
        ): List<com.google.ai.edge.gallery.services.asr.onnx.CohereDecodeResult> {
          dualCalls++
          return promptIdsList.map { prompt ->
            val isGerman = prompt.last() == 8L
            // Emit whitespace-only piece "▁" (token 0) with high log-prob on both branches.
            com.google.ai.edge.gallery.services.asr.onnx.CohereDecodeResult(
              tokenIds = listOf(0),
              tokenLogProbs = doubleArrayOf(if (isGerman) -0.006 else -0.024),
            )
          }
        }

        override fun close() {}
      }

    var fakeNowMs = 0L
    val transcriber =
      CohereOnnxAudioTranscriber(
        backend = fakeBackend,
        vocab = vocab,
        initialLanguageCode = AsrDefaults.AUTO_DETECT_LANGUAGE_CODE,
        monotonicClockMs = { fakeNowMs },
      )
    transcriber.setCandidateLanguageCodes(listOf("en-US", "de-DE"))

    // Even past the extended 3.0 s deadline (48_000 samples), whitespace-only output must NOT lock.
    val speech = modulatedSpeechLikeWave(52_000)
    transcriber.transcribe(speech.copyOfRange(0, 48_000), endOfStream = false)
    assertEquals(1, dualCalls)
    assertEquals(null, transcriber.latestDetectedLanguage())
  }

  @Test
  fun onnxBufferedTranscriber_capsAdaptiveInterimIntervalAfterSlowDecode() {
    var fakeNowMs = 0L
    var decodeCalls = 0
    val transcriber =
      object :
        com.google.ai.edge.gallery.services.asr.onnx.OnnxBufferedAudioTranscriber(
          interimConfig =
            com.google.ai.edge.gallery.services.asr.onnx.OnnxInterimStreamingConfig(
              enabled = true,
              firstInterimMinSamples = 9_600,
              minSubsequentIntervalMs = 800L,
              maxSubsequentIntervalMs = 1_500L,
              decodeDurationMultiplier = 2L,
            ),
          monotonicClockMs = { fakeNowMs },
        ) {
        override fun transcribeSegment(samples: FloatArray, languageCode: String): String {
          decodeCalls++
          // Simulate a slow 2000 ms dual-probe decode on pass 1 (2 * 2000 = 4000 ms uncapped).
          if (decodeCalls == 1) {
            fakeNowMs += 2_000L
          } else {
            fakeNowMs += 300L
          }
          return "word$decodeCalls"
        }

        override fun closeBackend() {}
      }

    val speech = modulatedSpeechLikeWave(48_000)

    // Pass 1 at 600 ms (9600 samples): triggers decode #1, lastDecodeMs = 2000 ms -> capped to 1500 ms.
    transcriber.transcribe(speech.copyOfRange(0, 9_600), endOfStream = false)
    assertEquals(1, decodeCalls)

    // +1.0 s (16000 samples, total 25600): below 1500 ms cap -> should NOT decode yet.
    transcriber.transcribe(speech.copyOfRange(9_600, 25_600), endOfStream = false)
    assertEquals(1, decodeCalls)

    // +0.6 s (9600 samples, total 35200, +1.6 s since pass 1): exceeds 1500 ms cap (well below 4000 ms uncapped) -> MUST decode.
    transcriber.transcribe(speech.copyOfRange(25_600, 35_200), endOfStream = false)
    assertEquals(2, decodeCalls)
  }
}
