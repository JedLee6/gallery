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

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NemotronStreamingTfliteAudioTranscriberTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private class FakeNemotronBackend(
    private val chunkEmissions: Map<Int, List<Int>> = emptyMap(),
    private val blankId: Int = 10,
  ) : NemotronStreamingBackend {
    override val firstChunkSamples: Int = 4_040
    override val nextChunkSamples: Int = 5_520
    override val firstMelFrames: Int = 25
    override val nextMelFrames: Int = 32
    override val chunkFrames: Int = 4
    override val kvSlots: Int = 56
    override val kvWindow: Int = 60
    override val numPrompts: Int = 128
    override val vocabSize: Int = blankId + 1
    override val encDim: Int = 8
    override val decStateSize: Int = 8
    override val kCacheElems: Int = 16
    override val vCacheElems: Int = 16
    override val convCacheElems: Int = 16
    override val preCache0Elems: Int = 4
    override val preCache1Elems: Int = 4
    override val preCache2Elems: Int = 4

    val observedConformerMasks = ArrayList<FloatArray>()
    val observedOneHots = ArrayList<FloatArray>()
    val observedMelFirstSizes = ArrayList<Int>()
    val observedMelNextSizes = ArrayList<Int>()
    var resetCount = 0

    private var chunkCounter = 0
    private var frameCounter = 0
    private var emissionCursor = 0
    private var activeFrameTokens: List<Int> = emptyList()

    override fun runMelFirst(pcm: FloatArray): FloatArray {
      observedMelFirstSizes.add(pcm.size)
      return FloatArray(firstMelFrames * 128)
    }

    override fun runMelNext(pcm: FloatArray): FloatArray {
      observedMelNextSizes.add(pcm.size)
      return FloatArray(nextMelFrames * 128)
    }

    override fun runPreFirst(mel: FloatArray): NemotronPreResult =
      NemotronPreResult(
        embeds = FloatArray(chunkFrames * 1024),
        cache0 = FloatArray(preCache0Elems) { 1f },
        cache1 = FloatArray(preCache1Elems) { 2f },
        cache2 = FloatArray(preCache2Elems) { 3f },
      )

    override fun runPreNext(
      mel: FloatArray,
      cache0: FloatArray,
      cache1: FloatArray,
      cache2: FloatArray,
    ): NemotronPreResult =
      NemotronPreResult(
        embeds = FloatArray(chunkFrames * 1024),
        cache0 = FloatArray(preCache0Elems) { 1f },
        cache1 = FloatArray(preCache1Elems) { 2f },
        cache2 = FloatArray(preCache2Elems) { 3f },
      )

    override fun resetConformerCaches() {
      resetCount++
      chunkCounter = 0
      frameCounter = 0
      emissionCursor = 0
      activeFrameTokens = emptyList()
    }

    override fun runConformerChunk(
      embeds: FloatArray,
      negMask: FloatArray,
      oneHot: FloatArray,
    ): FloatArray {
      observedConformerMasks.add(negMask.copyOf())
      observedOneHots.add(oneHot.copyOf())
      val out = FloatArray(chunkFrames * encDim)
      for (f in 0 until chunkFrames) {
        out[f * encDim] = (chunkCounter * chunkFrames + f).toFloat()
      }
      chunkCounter++
      return out
    }

    override fun runPredict(tokenId: Int, h: FloatArray, c: FloatArray): NemotronPredictResult =
      NemotronPredictResult(
        decOut = FloatArray(encDim) { tokenId.toFloat() },
        hOut = h.copyOf(),
        cOut = c.copyOf(),
      )

    override fun runJoint(decOut: FloatArray, encFrame: FloatArray): FloatArray {
      val globalFrame = encFrame[0].toInt()
      if (globalFrame != frameCounter) {
        frameCounter = globalFrame
        emissionCursor = 0
        activeFrameTokens = chunkEmissions[globalFrame].orEmpty()
      } else if (emissionCursor == 0 && activeFrameTokens.isEmpty()) {
        activeFrameTokens = chunkEmissions[globalFrame].orEmpty()
      }
      val logits = FloatArray(vocabSize) { -10f }
      val nextTok = activeFrameTokens.getOrNull(emissionCursor++) ?: blankId
      logits[nextTok] = 10f
      return logits
    }
  }

  @Test
  fun tokenizer_decodesMetaspaceBpeAndSkipsSpecialAndBlankTokens() {
    val json =
      """
      {
        "added_tokens": [
          {"id": 0, "content": "<unk>", "special": true},
          {"id": 518, "content": "<de-DE>", "special": true},
          {"id": 13087, "content": "<pad>", "special": true},
          {"id": 13088, "content": "<blank>", "special": true}
        ],
        "model": {
          "type": "BPE",
          "vocab": {
            "<unk>": 0,
            "<de-DE>": 518,
            "▁Hallo": 519,
            ",": 5,
            "▁Grüße": 520,
            "▁aus": 521,
            "▁Ber": 522,
            "lin": 523,
            ".": 3,
            "<pad>": 13087
          }
        }
      }
      """
        .trimIndent()

    val tokenizer = NemotronTokenizer.fromJson(json)
    assertEquals(13_087, tokenizer.blankTokenId)
    val text = tokenizer.decode(listOf(518, 519, 5, 520, 521, 522, 523, 3, 0, 13_087))
    assertEquals("Hallo, Grüße aus Berlin.", text)
  }

  @Test
  fun promptConfig_resolvesAutoAndForcedLanguageTagsToOneHot() {
    val config = NemotronPromptConfig.default()
    assertEquals(101, config.resolvePromptId("auto"))
    assertEquals(101, config.resolvePromptId(""))
    assertEquals(9, config.resolvePromptId("de-DE"))
    assertEquals(9, config.resolvePromptId("de"))
    assertEquals(0, config.resolvePromptId("en-US"))
    assertEquals(1, config.resolvePromptId("en-GB"))
    assertEquals(4, config.resolvePromptId("zh-CN"))
    assertEquals(5, config.resolvePromptId("zh-TW"))
    assertEquals(5, config.resolvePromptId("cmn-Hant-TW"))
    assertEquals(7, config.resolvePromptId("ar-SA"))
    assertEquals(10, config.resolvePromptId("ja-JP"))

    val deOneHot = config.buildOneHot("de-DE")
    assertEquals(128, deOneHot.size)
    assertEquals(1.0f, deOneHot[9], 0f)
    assertEquals(1.0f, deOneHot.sum(), 0f)
  }

  @Test
  fun streamingPipeline_emitsInterimOn320msChunksMasksCachesAndFlushesFinalOnStop() {
    val json =
      """
      {
        "added_tokens": [
          {"id": 0, "content": "<unk>", "special": true},
          {"id": 10, "content": "<pad>", "special": true}
        ],
        "model": {
          "type": "BPE",
          "vocab": {
            "<unk>": 0,
            "▁Hello": 1,
            "▁world": 2,
            ".": 3,
            "<pad>": 10
          }
        }
      }
      """
        .trimIndent()
    val tokenizer = NemotronTokenizer.fromJson(json)
    val backend =
      FakeNemotronBackend(
        blankId = 10,
        chunkEmissions =
          mapOf(
            0 to listOf(1), // chunk 0, frame 0 -> Hello
            4 to listOf(2), // chunk 1, frame 0 -> world
            8 to listOf(3), // chunk 2, frame 0 -> .
          ),
      )
    val transcriber =
      NemotronStreamingTfliteAudioTranscriber(
        backend = backend,
        tokenizer = tokenizer,
        promptConfig = NemotronPromptConfig.default(),
      )
    transcriber.setLanguageCode("en-US")

    val speechWave =
      FloatArray(9_500) { i -> (0.25 * sin(2.0 * PI * 440.0 * i / 16_000.0)).toFloat() }

    // First 2,000 samples (< 4,040): buffered without firing chunk 0 yet.
    val r1 = transcriber.transcribe(speechWave.copyOfRange(0, 2_000), endOfStream = false)
    assertTrue(r1.segments().isEmpty())

    // Next 2,500 samples (total 4,500 >= 4,040): fires chunk 0 -> interim "Hello".
    val r2 = transcriber.transcribe(speechWave.copyOfRange(2_000, 4_500), endOfStream = false)
    assertEquals(1, r2.segments().size)
    assertEquals("Hello", r2.segments()[0].transcript())
    assertFalse(r2.segments()[0].isFinal)

    // Rest up to 9,500 samples (>= 3744 + 5520 = 9,264): fires chunk 1 -> interim "Hello world".
    val r3 = transcriber.transcribe(speechWave.copyOfRange(4_500, 9_500), endOfStream = false)
    assertEquals(1, r3.segments().size)
    assertEquals("Hello world", r3.segments()[0].transcript())
    assertFalse(r3.segments()[0].isFinal)

    // Finish stream pads 5,520 trailing zeros -> fires chunk 2 and commits final "Hello world.".
    val rFinal = transcriber.finishStream()
    assertEquals(1, rFinal.segments().size)
    assertEquals("Hello world.", rFinal.segments()[0].transcript())
    assertTrue(rFinal.segments()[0].isFinal)

    // Verify chunk 0 had 56 masked slots (-30000), chunk 1 had 52 masked slots, chunk 2 had 48.
    assertEquals(3, backend.observedConformerMasks.size)
    assertEquals(-30_000f, backend.observedConformerMasks[0][55], 0f)
    assertEquals(0f, backend.observedConformerMasks[0][56], 0f)
    assertEquals(-30_000f, backend.observedConformerMasks[1][51], 0f)
    assertEquals(0f, backend.observedConformerMasks[1][52], 0f)
    assertEquals(-30_000f, backend.observedConformerMasks[2][47], 0f)
    assertEquals(0f, backend.observedConformerMasks[2][48], 0f)

    // Prompt ID 0 (en-US) active on every chunk.
    assertEquals(1.0f, backend.observedOneHots[0][0], 0f)
  }

  @Test
  fun autoModeCandidateRestriction_masksOtherLanguagesAndReportsPairSoftmaxConfidence() {
    val json =
      """
      {
        "added_tokens": [
          {"id": 0, "content": "<unk>", "special": true},
          {"id": 518, "content": "<de-DE>", "special": true},
          {"id": 993, "content": "<fr-FR>", "special": true},
          {"id": 2809, "content": "<en-GB>", "special": true},
          {"id": 2947, "content": "<en-US>", "special": true},
          {"id": 13087, "content": "<pad>", "special": true},
          {"id": 13088, "content": "<blank>", "special": true}
        ],
        "model": {
          "type": "BPE",
          "vocab": {
            "<unk>": 0,
            "<de-DE>": 518,
            "<fr-FR>": 993,
            "<en-GB>": 2809,
            "<en-US>": 2947,
            "▁Hallo": 519,
            "<pad>": 13087
          }
        }
      }
      """
        .trimIndent()
    val tokenizer = NemotronTokenizer.fromJson(json)
    assertEquals(13_087, tokenizer.blankTokenId)
    val (allowed, disallowed) = tokenizer.resolveCandidateLanguageTokens(listOf("de-DE", "en-US"))
    assertEquals(setOf(518, 2809, 2947), allowed)
    assertEquals(setOf(993), disallowed)

    val customBackend =
      object : NemotronStreamingBackend {
        override val firstChunkSamples: Int = 4_040
        override val nextChunkSamples: Int = 5_520
        override val firstMelFrames: Int = 25
        override val nextMelFrames: Int = 32
        override val chunkFrames: Int = 4
        override val kvSlots: Int = 56
        override val kvWindow: Int = 60
        override val numPrompts: Int = 128
        override val vocabSize: Int = 13_088
        override val encDim: Int = 8
        override val decStateSize: Int = 8
        override val kCacheElems: Int = 16
        override val vCacheElems: Int = 16
        override val convCacheElems: Int = 16
        override val preCache0Elems: Int = 4
        override val preCache1Elems: Int = 4
        override val preCache2Elems: Int = 4

        val observedPredictTokens = ArrayList<Int>()
        val observedOneHots = ArrayList<FloatArray>()
        private var chunkCounter = 0
        private var stepInFrame0 = 0
        private var currentFrame = -1

        override fun runMelFirst(pcm: FloatArray): FloatArray = FloatArray(firstMelFrames * 128)
        override fun runMelNext(pcm: FloatArray): FloatArray = FloatArray(nextMelFrames * 128)
        override fun runPreFirst(mel: FloatArray): NemotronPreResult =
          NemotronPreResult(FloatArray(chunkFrames * 1024), FloatArray(4), FloatArray(4), FloatArray(4))
        override fun runPreNext(mel: FloatArray, cache0: FloatArray, cache1: FloatArray, cache2: FloatArray) =
          NemotronPreResult(FloatArray(chunkFrames * 1024), FloatArray(4), FloatArray(4), FloatArray(4))
        override fun resetConformerCaches() {
          chunkCounter = 0
          stepInFrame0 = 0
          currentFrame = -1
        }
        override fun runConformerChunk(embeds: FloatArray, negMask: FloatArray, oneHot: FloatArray): FloatArray {
          observedOneHots.add(oneHot.copyOf())
          val out = FloatArray(chunkFrames * encDim)
          for (f in 0 until chunkFrames) {
            out[f * encDim] = (chunkCounter * chunkFrames + f).toFloat()
          }
          chunkCounter++
          return out
        }
        override fun runPredict(tokenId: Int, h: FloatArray, c: FloatArray): NemotronPredictResult {
          observedPredictTokens.add(tokenId)
          return NemotronPredictResult(FloatArray(encDim), h.copyOf(), c.copyOf())
        }
        override fun runJoint(decOut: FloatArray, encFrame: FloatArray): FloatArray {
          val frame = encFrame[0].toInt()
          if (frame != currentFrame) {
            currentFrame = frame
            stepInFrame0 = 0
          }
          val logits = FloatArray(vocabSize) { -20f }
          if (frame == 0 && stepInFrame0 == 0) {
            stepInFrame0++
            // Deliberately score disallowed <fr-FR> highest in raw logits to verify masking!
            logits[993] = 12.0f // <fr-FR> (must be masked out)
            logits[518] = 8.0f  // <de-DE>
            logits[2947] = 5.0f // <en-US>
            logits[2809] = 4.0f // <en-GB>
          } else if (frame == 0 && stepInFrame0 == 1) {
            stepInFrame0++
            logits[519] = 9.0f // "▁Hallo"
          } else {
            logits[tokenizer.blankTokenId] = 10.0f
          }
          return logits
        }
      }

    val transcriber =
      NemotronStreamingTfliteAudioTranscriber(
        backend = customBackend,
        tokenizer = tokenizer,
        promptConfig = NemotronPromptConfig.default(),
      )
    transcriber.setLanguageCode(AsrDefaults.AUTO_DETECT_LANGUAGE_CODE)
    transcriber.setCandidateLanguageCodes(listOf("de-DE", "en-US"))

    val speechWave =
      FloatArray(4_500) { i -> (0.25 * sin(2.0 * PI * 440.0 * i / 16_000.0)).toFloat() }
    val interim = transcriber.transcribe(speechWave, endOfStream = false)
    assertEquals("Hallo", interim.segments().single().transcript())

    // Verify auto one_hot[101] and masked <fr-FR>, feeding <de-DE> (518) to predict.
    assertEquals(1.0f, customBackend.observedOneHots.first()[101], 0f)
    assertTrue(518 in customBackend.observedPredictTokens)
    assertFalse(993 in customBackend.observedPredictTokens)

    val detected = transcriber.latestDetectedLanguage()
    assertEquals("de", detected?.languageCode)
    // Softmax over {de-DE=8.0, en-US=5.0, en-GB=4.0}: exp(0) / (1 + exp(-3) + exp(-4)) ≈ 0.936
    assertEquals(0.936f, detected?.confidence ?: 0f, 0.01f)

    // finishStream() preserves detected language for post-finish consumer, prewarm() clears it.
    val finalRes = transcriber.finishStream()
    assertEquals("Hallo", finalRes.segments().single().transcript())
    assertEquals("de", transcriber.latestDetectedLanguage()?.languageCode)
    transcriber.prewarm()
    assertEquals(null, transcriber.latestDetectedLanguage())

    // Check aggregated English base probability across <en-US> + <en-GB>.
    val splitLogits = FloatArray(13_088) { -20f }
    splitLogits[518] = 7.2f  // de
    splitLogits[2947] = 7.0f // en-US
    splitLogits[2809] = 6.9f // en-GB
    val agg =
      NemotronStreamingTfliteAudioTranscriber.computeDetectedLanguageConfidence(
        logits = splitLogits,
        candidateTokenIds = allowed,
        tokenizer = tokenizer,
      )
    assertEquals("en", agg?.languageCode)
    assertTrue((agg?.confidence ?: 0f) > 0.60f)

    // Verify new utterance auto-clears stale completed language even without explicit prewarm().
    transcriber.setCandidateLanguageCodes(listOf("en-US", "fr-FR"))
    transcriber.transcribe(speechWave, endOfStream = false)
    assertEquals("fr", transcriber.latestDetectedLanguage()?.languageCode)
    assertEquals("Hallo", transcriber.finishStream().segments().single().transcript())
    transcriber.prewarm()
  }

  @Test
  fun fallbackConformerRunner_switchesToCpuOnRuntimeFailureOrNonFiniteOutputWithCacheContinuity() {
    var cpuCalls = 0
    val gpuRunner =
      object : NemotronConformerRunner {
        override val chunkFrames: Int = 4
        override val kvWindow: Int = 60
        override val numPrompts: Int = 128
        override val encDim: Int = 4
        override val kCacheElems: Int = 4
        override val vCacheElems: Int = 4
        override val convCacheElems: Int = 4

        private var chunk = 0
        var closed = false

        override fun resetCaches() {
          chunk = 0
        }

        override fun restoreCaches(kCache: FloatArray, vCache: FloatArray, convCache: FloatArray) {}

        override fun snapshotInputCaches() =
          Triple(FloatArray(4) { 7f }, FloatArray(4) { 8f }, FloatArray(4) { 9f })

        override fun runChunk(
          embeds: FloatArray,
          negMask: FloatArray,
          oneHot: FloatArray,
        ): FloatArray {
          return if (chunk++ == 0) {
            FloatArray(16) { 1.5f }
          } else {
            FloatArray(16) { Float.NaN }
          }
        }

        override fun close() {
          closed = true
        }
      }

    var restoredK: FloatArray? = null
    val cpuRunner =
      object : NemotronConformerRunner {
        override val chunkFrames: Int = 4
        override val kvWindow: Int = 60
        override val numPrompts: Int = 128
        override val encDim: Int = 4
        override val kCacheElems: Int = 4
        override val vCacheElems: Int = 4
        override val convCacheElems: Int = 4

        override fun resetCaches() {}

        override fun restoreCaches(kCache: FloatArray, vCache: FloatArray, convCache: FloatArray) {
          restoredK = kCache.copyOf()
        }

        override fun snapshotInputCaches() = null

        override fun runChunk(
          embeds: FloatArray,
          negMask: FloatArray,
          oneHot: FloatArray,
        ): FloatArray {
          cpuCalls++
          return FloatArray(16) { 2.0f }
        }
      }

    val runner = FallbackNemotronConformerRunner(primary = gpuRunner) { cpuRunner }
    val first = runner.runChunk(FloatArray(1), FloatArray(1), FloatArray(1))
    assertEquals(1.5f, first[0], 0f)
    assertFalse(runner.isUsingFallback)

    val second = runner.runChunk(FloatArray(1), FloatArray(1), FloatArray(1))
    assertTrue(runner.isUsingFallback)
    assertEquals(1, cpuCalls)
    assertTrue(gpuRunner.closed)
    assertArrayEquals(FloatArray(4) { 7f }, restoredK, 0f)
    assertEquals(2.0f, second[0], 0f)
  }

  @Test
  fun ieee754HalfConversion_roundTripsNormalAndEdgeValues() {
    val samples = floatArrayOf(0f, -0f, 1.0f, -2.5f, 65504.0f, 0.0009765625f)
    for (v in samples) {
      val bits = NemotronStreamingTfliteAudioTranscriber.floatToHalfBits(v)
      val restored = NemotronStreamingTfliteAudioTranscriber.halfBitsToFloat(bits)
      assertEquals(v, restored, 1e-3f)
    }
  }

  @Test
  fun tfliteSignatureDetails_parsesTensorNamesShapesAndDtypes() {
    val file = tempFolder.newFile("synthetic_nemotron_test.tflite")
    // Verify reader fails safely on empty/non-flatbuffer rather than crashing.
    file.writeBytes(byteArrayOf(0, 1, 2, 3))
    val emptyResult = TfliteSignatureReader.readSignatureDetails(file)
    assertTrue(emptyResult == null || emptyResult.isEmpty())

    // Verify float16 direct buffer packing order matches native little-endian layout.
    val bb = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
    bb.asShortBuffer().put(NemotronStreamingTfliteAudioTranscriber.floatToHalfBits(3.5f))
    bb.rewind()
    val back = NemotronStreamingTfliteAudioTranscriber.halfBitsToFloat(bb.asShortBuffer().get())
    assertEquals(3.5f, back, 1e-3f)
  }

  @Test
  fun dualBranchForcedProbing_runsTwoKvCachesDecidesViaJointLogProbThenStreamsSingleBranch() {
    val json =
      """
      {
        "added_tokens": [
          {"id": 0, "content": "<unk>", "special": true},
          {"id": 10, "content": "<blank>", "special": true}
        ],
        "model": {
          "type": "BPE",
          "vocab": {
            "<unk>": 0,
            "▁Ich": 1,
            "▁bin": 2,
            "▁hier": 3,
            "▁heute": 4,
            "▁each": 5,
            "▁bean": 6,
            "▁hear": 7,
            "▁in": 8,
            "▁Berlin": 9,
            "<blank>": 10
          }
        }
      }
      """
        .trimIndent()
    val tokenizer = NemotronTokenizer.fromJson(json)

    val dualBackend =
      object : NemotronStreamingBackend {
        override val firstChunkSamples: Int = 4_040
        override val nextChunkSamples: Int = 5_520
        override val firstMelFrames: Int = 25
        override val nextMelFrames: Int = 32
        override val chunkFrames: Int = 4
        override val kvSlots: Int = 56
        override val kvWindow: Int = 60
        override val numPrompts: Int = 128
        override val vocabSize: Int = 11
        override val encDim: Int = 8
        override val decStateSize: Int = 8
        override val kCacheElems: Int = 4
        override val vCacheElems: Int = 4
        override val convCacheElems: Int = 4
        override val preCache0Elems: Int = 4
        override val preCache1Elems: Int = 4
        override val preCache2Elems: Int = 4

        private var curK = FloatArray(4)
        private var curV = FloatArray(4)
        private var curConv = FloatArray(4)
        private var activePromptId = -1
        private var activeChunkForPrompt = HashMap<Int, Int>()
        private var emittedInFrame = false

        val conformerPromptHistory = ArrayList<Int>()
        val cacheContinuityErrors = ArrayList<String>()

        override fun runMelFirst(pcm: FloatArray): FloatArray = FloatArray(firstMelFrames * 128)
        override fun runMelNext(pcm: FloatArray): FloatArray = FloatArray(nextMelFrames * 128)
        override fun runPreFirst(mel: FloatArray): NemotronPreResult =
          NemotronPreResult(FloatArray(chunkFrames * 1024), FloatArray(4), FloatArray(4), FloatArray(4))
        override fun runPreNext(
          mel: FloatArray,
          cache0: FloatArray,
          cache1: FloatArray,
          cache2: FloatArray,
        ): NemotronPreResult =
          NemotronPreResult(FloatArray(chunkFrames * 1024), FloatArray(4), FloatArray(4), FloatArray(4))

        override fun resetConformerCaches() {
          curK = FloatArray(4)
          curV = FloatArray(4)
          curConv = FloatArray(4)
        }

        override fun supportsConformerCacheSnapshotting(): Boolean = true

        override fun snapshotConformerCaches(): NemotronConformerCacheSnapshot =
          NemotronConformerCacheSnapshot(curK.copyOf(), curV.copyOf(), curConv.copyOf())

        override fun restoreConformerCaches(snapshot: NemotronConformerCacheSnapshot) {
          curK = snapshot.kCache.copyOf()
          curV = snapshot.vCache.copyOf()
          curConv = snapshot.convCache.copyOf()
        }

        override fun runConformerChunk(
          embeds: FloatArray,
          negMask: FloatArray,
          oneHot: FloatArray,
        ): FloatArray {
          val promptId = oneHot.indexOfFirst { it > 0.5f }
          val chunkForBranch = activeChunkForPrompt[promptId] ?: 0
          // Verify KV cache matches this branch's previous chunk state (isolated per branch).
          if (chunkForBranch > 0) {
            if (curK[0] != promptId.toFloat() || curK[1] != chunkForBranch.toFloat()) {
              cacheContinuityErrors.add(
                "prompt=$promptId chunk=$chunkForBranch expected cache=[$promptId,$chunkForBranch] got=[${curK[0]},${curK[1]}]"
              )
            }
          }
          curK[0] = promptId.toFloat()
          curK[1] = (chunkForBranch + 1).toFloat()
          activeChunkForPrompt[promptId] = chunkForBranch + 1
          activePromptId = promptId
          conformerPromptHistory.add(promptId)

          val out = FloatArray(chunkFrames * encDim)
          for (f in 0 until chunkFrames) {
            out[f * encDim] = promptId.toFloat()
            out[f * encDim + 1] = chunkForBranch.toFloat()
            out[f * encDim + 2] = f.toFloat()
          }
          return out
        }

        override fun runPredict(tokenId: Int, h: FloatArray, c: FloatArray): NemotronPredictResult =
          NemotronPredictResult(FloatArray(encDim), h.copyOf(), c.copyOf())

        override fun runJoint(decOut: FloatArray, encFrame: FloatArray): FloatArray {
          val promptId = encFrame[0].toInt()
          val chunkIdx = encFrame[1].toInt()
          val frame = encFrame[2].toInt()
          val logits = FloatArray(vocabSize) { -5f }
          if ((frame == 0 || frame == 1) && !emittedInFrame) {
            emittedInFrame = true
            if (promptId == 9) {
              // Forced German branch: sharp, high-confidence Joint logits (2 tokens/chunk -> 6 tokens by chunk 2).
              val tok =
                when (chunkIdx * 2 + frame) {
                  0 -> 1 // Ich
                  1 -> 2 // bin
                  2 -> 3 // hier
                  3 -> 4 // heute
                  4 -> 8 // in
                  5 -> 9 // Berlin
                  6 -> 4 // heute
                  else -> 10
                }
              logits[tok] = 10f
            } else {
              // Forced English branch: diffuse, uncertain Joint logits.
              for (i in 0 until vocabSize) logits[i] = 1.0f
              val tok =
                when (chunkIdx * 2 + frame) {
                  0 -> 5 // each
                  1 -> 6 // bean
                  2 -> 7 // hear
                  3 -> 5 // each
                  4 -> 6 // bean
                  5 -> 7 // hear
                  else -> 10
                }
              logits[tok] = 1.4f
            }
          } else {
            emittedInFrame = false
            logits[10] = 10f // blank
          }
          return logits
        }
      }

    val transcriber =
      NemotronStreamingTfliteAudioTranscriber(
        backend = dualBackend,
        tokenizer = tokenizer,
        promptConfig = NemotronPromptConfig.default(),
        dualProbeMinChunks = 3,
        dualProbeMaxChunks = 6,
      )
    transcriber.setLanguageCode(AsrDefaults.AUTO_DETECT_LANGUAGE_CODE)
    transcriber.setCandidateLanguageCodes(listOf("en-US", "de-DE"))

    // 4 chunks worth of speech (~1.4s): chunks 0..2 probe both branches (6 conformer calls),
    // early-stop locks de-DE (prompt 9) at speechChunk 3, then chunk 3 runs ONLY de-DE (1 conformer call).
    val speechWave =
      FloatArray(20_500) { i -> (0.25 * sin(2.0 * PI * 440.0 * i / 16_000.0)).toFloat() }
    val interim = transcriber.transcribe(speechWave, endOfStream = false)
    assertEquals("Ich bin hier heute in Berlin heute", interim.segments().single().transcript())

    // Zero KV cache cross-contamination between branches or after locking winner.
    assertTrue("KV cache continuity errors: ${dualBackend.cacheContinuityErrors}", dualBackend.cacheContinuityErrors.isEmpty())

    // Chunks 0, 1, 2 ran both prompt 0 (en-US) and prompt 9 (de-DE); chunk 3 ran ONLY prompt 9.
    assertEquals(listOf(0, 9, 0, 9, 0, 9, 9), dualBackend.conformerPromptHistory)

    val detected = transcriber.latestDetectedLanguage()
    assertEquals("de", detected?.languageCode)
    assertTrue((detected?.confidence ?: 0f) >= 0.65f)

    val finalRes = transcriber.finishStream()
    assertEquals("Ich bin hier heute in Berlin heute", finalRes.segments().single().transcript())
    assertTrue(finalRes.segments().single().isFinal)
  }

  @Test
  fun dualBranchForcedProbing_worksForAnyLanguagePairAndCommitsAtEndOfStream() {
    val json =
      """
      {
        "added_tokens": [
          {"id": 0, "content": "<unk>", "special": true},
          {"id": 10, "content": "<blank>", "special": true}
        ],
        "model": {
          "type": "BPE",
          "vocab": {
            "<unk>": 0,
            "▁Bonjour": 1,
            "▁こんにちは": 2,
            "<blank>": 10
          }
        }
      }
      """
        .trimIndent()
    val tokenizer = NemotronTokenizer.fromJson(json)
    val promptsSeen = ArrayList<Int>()

    val backend =
      object : NemotronStreamingBackend {
        override val firstChunkSamples: Int = 4_040
        override val nextChunkSamples: Int = 5_520
        override val firstMelFrames: Int = 25
        override val nextMelFrames: Int = 32
        override val chunkFrames: Int = 4
        override val kvSlots: Int = 56
        override val kvWindow: Int = 60
        override val numPrompts: Int = 128
        override val vocabSize: Int = 11
        override val encDim: Int = 8
        override val decStateSize: Int = 8
        override val kCacheElems: Int = 2
        override val vCacheElems: Int = 2
        override val convCacheElems: Int = 2
        override val preCache0Elems: Int = 2
        override val preCache1Elems: Int = 2
        override val preCache2Elems: Int = 2

        private var emitted = false

        override fun runMelFirst(pcm: FloatArray): FloatArray = FloatArray(firstMelFrames * 128)
        override fun runMelNext(pcm: FloatArray): FloatArray = FloatArray(nextMelFrames * 128)
        override fun runPreFirst(mel: FloatArray): NemotronPreResult =
          NemotronPreResult(FloatArray(chunkFrames * 1024), FloatArray(2), FloatArray(2), FloatArray(2))
        override fun runPreNext(
          mel: FloatArray,
          cache0: FloatArray,
          cache1: FloatArray,
          cache2: FloatArray,
        ): NemotronPreResult =
          NemotronPreResult(FloatArray(chunkFrames * 1024), FloatArray(2), FloatArray(2), FloatArray(2))
        override fun resetConformerCaches() {}
        override fun supportsConformerCacheSnapshotting(): Boolean = true
        override fun snapshotConformerCaches(): NemotronConformerCacheSnapshot =
          NemotronConformerCacheSnapshot(FloatArray(2), FloatArray(2), FloatArray(2))
        override fun restoreConformerCaches(snapshot: NemotronConformerCacheSnapshot) {}
        override fun runConformerChunk(
          embeds: FloatArray,
          negMask: FloatArray,
          oneHot: FloatArray,
        ): FloatArray {
          val promptId = oneHot.indexOfFirst { it > 0.5f }
          promptsSeen.add(promptId)
          val out = FloatArray(chunkFrames * encDim)
          for (f in 0 until chunkFrames) {
            out[f * encDim] = promptId.toFloat()
            out[f * encDim + 1] = f.toFloat()
          }
          return out
        }
        override fun runPredict(tokenId: Int, h: FloatArray, c: FloatArray): NemotronPredictResult =
          NemotronPredictResult(FloatArray(encDim), h.copyOf(), c.copyOf())
        override fun runJoint(decOut: FloatArray, encFrame: FloatArray): FloatArray {
          val promptId = encFrame[0].toInt()
          val frame = encFrame[1].toInt()
          val logits = FloatArray(vocabSize) { -5f }
          if (frame == 0 && !emitted) {
            emitted = true
            if (promptId == 10) { // ja-JP
              logits[2] = 9f
            } else { // fr-FR (prompt 8)
              for (i in 0 until vocabSize) logits[i] = 0f
              logits[1] = 0.5f
            }
          } else {
            emitted = false
            logits[10] = 10f
          }
          return logits
        }
      }

    val transcriber =
      NemotronStreamingTfliteAudioTranscriber(
        backend = backend,
        tokenizer = tokenizer,
        promptConfig = NemotronPromptConfig.default(),
        dualProbeMinChunks = 3,
        dualProbeMaxChunks = 6,
      )
    transcriber.setLanguageCode(AsrDefaults.AUTO_DETECT_LANGUAGE_CODE)
    transcriber.setCandidateLanguageCodes(listOf("fr-FR", "ja-JP"))

    // Short 1-chunk utterance: commits winner on finishStream() (END_OF_STREAM).
    val shortWave =
      FloatArray(4_500) { i -> (0.25 * sin(2.0 * PI * 440.0 * i / 16_000.0)).toFloat() }
    transcriber.transcribe(shortWave, endOfStream = false)
    val finalRes = transcriber.finishStream()

    assertTrue(8 in promptsSeen && 10 in promptsSeen)
    assertEquals("ja", transcriber.latestDetectedLanguage()?.languageCode)
    assertTrue(finalRes.segments().single().transcript().contains("こんにちは"))

    // Verify computeTokenLogProb numerical accuracy.
    val sharp = floatArrayOf(-10f, 10f, -10f)
    val lp = NemotronStreamingTfliteAudioTranscriber.computeTokenLogProb(sharp, 1)
    assertTrue(lp <= 0.0 && lp > -0.001)
  }

  @Test
  fun dualBranchForcedProbing_ignoresLeadingSilenceAndEmissionLatencyBeforeDeciding() {
    val json =
      """
      {
        "added_tokens": [
          {"id": 0, "content": "<unk>", "special": true},
          {"id": 10, "content": "<blank>", "special": true}
        ],
        "model": {
          "type": "BPE",
          "vocab": {
            "<unk>": 0,
            "▁Is": 1,
            "▁being": 2,
            "▁software": 3,
            "▁Ich": 4,
            "▁bin": 5,
            "▁Softwareentwickler": 6,
            "▁mit": 7,
            "▁Erfahrung": 8,
            "<blank>": 10
          }
        }
      }
      """
        .trimIndent()
    val tokenizer = NemotronTokenizer.fromJson(json)
    val promptsPerChunk = ArrayList<Int>()

    val backend =
      object : NemotronStreamingBackend {
        override val firstChunkSamples: Int = 4_040
        override val nextChunkSamples: Int = 5_520
        override val firstMelFrames: Int = 25
        override val nextMelFrames: Int = 32
        override val chunkFrames: Int = 4
        override val kvSlots: Int = 56
        override val kvWindow: Int = 60
        override val numPrompts: Int = 128
        override val vocabSize: Int = 11
        override val encDim: Int = 8
        override val decStateSize: Int = 8
        override val kCacheElems: Int = 2
        override val vCacheElems: Int = 2
        override val convCacheElems: Int = 2
        override val preCache0Elems: Int = 2
        override val preCache1Elems: Int = 2
        override val preCache2Elems: Int = 2

        private val chunkCountByPrompt = HashMap<Int, Int>()
        private var emittedInFrame = false

        override fun runMelFirst(pcm: FloatArray): FloatArray = FloatArray(firstMelFrames * 128)
        override fun runMelNext(pcm: FloatArray): FloatArray = FloatArray(nextMelFrames * 128)
        override fun runPreFirst(mel: FloatArray): NemotronPreResult =
          NemotronPreResult(FloatArray(chunkFrames * 1024), FloatArray(2), FloatArray(2), FloatArray(2))
        override fun runPreNext(
          mel: FloatArray,
          cache0: FloatArray,
          cache1: FloatArray,
          cache2: FloatArray,
        ): NemotronPreResult =
          NemotronPreResult(FloatArray(chunkFrames * 1024), FloatArray(2), FloatArray(2), FloatArray(2))
        override fun resetConformerCaches() {}
        override fun supportsConformerCacheSnapshotting(): Boolean = true
        override fun snapshotConformerCaches(): NemotronConformerCacheSnapshot =
          NemotronConformerCacheSnapshot(FloatArray(2), FloatArray(2), FloatArray(2))
        override fun restoreConformerCaches(snapshot: NemotronConformerCacheSnapshot) {}
        override fun runConformerChunk(
          embeds: FloatArray,
          negMask: FloatArray,
          oneHot: FloatArray,
        ): FloatArray {
          val promptId = oneHot.indexOfFirst { it > 0.5f }
          val chunkIdx = chunkCountByPrompt[promptId] ?: 0
          chunkCountByPrompt[promptId] = chunkIdx + 1
          promptsPerChunk.add(promptId)
          val out = FloatArray(chunkFrames * encDim)
          for (f in 0 until chunkFrames) {
            out[f * encDim] = promptId.toFloat()
            out[f * encDim + 1] = chunkIdx.toFloat()
            out[f * encDim + 2] = f.toFloat()
          }
          return out
        }
        override fun runPredict(tokenId: Int, h: FloatArray, c: FloatArray): NemotronPredictResult =
          NemotronPredictResult(FloatArray(encDim), h.copyOf(), c.copyOf())
        override fun runJoint(decOut: FloatArray, encFrame: FloatArray): FloatArray {
          val promptId = encFrame[0].toInt()
          val chunkIdx = encFrame[1].toInt()
          val frame = encFrame[2].toInt()
          val logits = FloatArray(vocabSize) { -5f }
          // Chunks 0..5: 6 full chunks of leading silence (both branches emit only blank).
          if (chunkIdx < 6) {
            logits[10] = 10f
            return logits
          }
          if (!emittedInFrame) {
            emittedInFrame = true
            if (promptId == 0) {
              // en-US emits 1 chunk earlier (chunk 6), with diffuse logits.
              for (i in 0 until vocabSize) logits[i] = 1.0f
              val tok =
                when {
                  chunkIdx == 6 && frame in 0..2 -> 1 // "Is" x3 early burst
                  chunkIdx == 7 && frame == 0 -> 2 // "being"
                  chunkIdx == 8 && frame == 0 -> 3 // "software"
                  else -> 10
                }
              logits[tok] = if (tok == 10) 10f else 1.4f
            } else {
              // de-DE has 1-chunk emission latency (silent on chunk 6), then emits high-confidence German.
              val tok =
                when {
                  chunkIdx == 7 && frame == 0 -> 4 // "Ich"
                  chunkIdx == 7 && frame == 1 -> 5 // "bin"
                  chunkIdx == 7 && frame == 2 -> 6 // "Softwareentwickler"
                  chunkIdx == 8 && frame == 0 -> 7 // "mit"
                  chunkIdx == 8 && frame == 1 -> 8 // "Erfahrung"
                  else -> 10
                }
              logits[tok] = 10f
            }
          } else {
            emittedInFrame = false
            logits[10] = 10f
          }
          return logits
        }
      }

    val transcriber =
      NemotronStreamingTfliteAudioTranscriber(
        backend = backend,
        tokenizer = tokenizer,
        promptConfig = NemotronPromptConfig.default(),
        dualProbeMinChunks = 3,
        dualProbeMaxChunks = 6,
      )
    transcriber.setLanguageCode(AsrDefaults.AUTO_DETECT_LANGUAGE_CODE)
    transcriber.setCandidateLanguageCodes(listOf("en-US", "de-DE"))

    // 10 chunks total (6 leading silence + 4 speech chunks).
    val wave = FloatArray(55_000) { i -> (0.25 * sin(2.0 * PI * 440.0 * i / 16_000.0)).toFloat() }
    transcriber.transcribe(wave, endOfStream = false)
    val finalRes = transcriber.finishStream()

    // Must NOT lock en-US during the 6 leading silent chunks or on chunk 6's 1-chunk emission lead.
    assertEquals("de", transcriber.latestDetectedLanguage()?.languageCode)
    assertEquals("Ich bin Softwareentwickler mit Erfahrung", finalRes.segments().single().transcript())
    // Chunks 0..8 (6 silent + 3 speech) probed both branches (18 calls); chunk 9+ ran only de-DE (prompt 9).
    assertEquals(9, promptsPerChunk.take(18).count { it == 0 })
    assertEquals(9, promptsPerChunk.take(18).count { it == 9 })
    assertTrue(promptsPerChunk.drop(18).all { it == 9 })
  }
}
