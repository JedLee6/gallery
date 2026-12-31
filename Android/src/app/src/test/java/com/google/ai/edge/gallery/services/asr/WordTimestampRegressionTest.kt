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

class WordTimestampRegressionTest {

  @Test
  fun tokenWordTimestampBuilderAssemblesUtf8BytesContractionsAndSubdividesSameFrame() {
    // 0: <blank>, 1: <|en|>, 2: ▁How, 3: 'd, 4..6: "中" (<0xE4><0xB8><0xAD>), 7..9: "文",
    // 10: ▁in, 11: ▁a
    val vocabPieces =
      arrayOf(
        "<blank>",
        "<|en|>",
        "\u2581How",
        "'d",
        "<0xE4>",
        "<0xB8>",
        "<0xAD>",
        "<0xE6>",
        "<0x96>",
        "<0x87>",
        "\u2581in",
        "\u2581a",
      )
    val tokens =
      listOf(
        TimedSubwordToken(tokenId = 1, startMs = 0L, endMs = 80L),
        TimedSubwordToken(tokenId = 0, startMs = 80L, endMs = 160L),
        TimedSubwordToken(tokenId = 2, startMs = 160L, endMs = 240L),
        TimedSubwordToken(tokenId = 3, startMs = 240L, endMs = 320L),
        TimedSubwordToken(tokenId = 4, startMs = 400L, endMs = 480L),
        TimedSubwordToken(tokenId = 5, startMs = 400L, endMs = 480L),
        TimedSubwordToken(tokenId = 6, startMs = 480L, endMs = 560L),
        TimedSubwordToken(tokenId = 7, startMs = 640L, endMs = 720L),
        TimedSubwordToken(tokenId = 8, startMs = 640L, endMs = 720L),
        TimedSubwordToken(tokenId = 9, startMs = 640L, endMs = 720L),
        TimedSubwordToken(tokenId = 10, startMs = 800L, endMs = 900L),
        TimedSubwordToken(tokenId = 11, startMs = 800L, endMs = 900L),
      )

    val words =
      TokenWordTimestampBuilder.buildWordTimestamps(
        tokens = tokens,
        isSpecialToken = { it == 0 || it == 1 },
        pieceForToken = { id -> vocabPieces.getOrNull(id) },
      )

    assertEquals(listOf("How'd", "中", "文", "in", "a"), words.map { it.word })
    assertEquals(160L, words[0].startMs)
    assertEquals(320L, words[0].endMs)
    assertEquals(400L, words[1].startMs)
    assertEquals(560L, words[1].endMs)
    assertEquals(640L, words[2].startMs)
    assertEquals(720L, words[2].endMs)
    assertEquals(800L, words[3].startMs)
    assertEquals(850L, words[3].endMs)
    assertEquals(850L, words[4].startMs)
    assertEquals(900L, words[4].endMs)
  }

  @Test
  fun asrModelRegistrySupportsWordTimestampsMatchesOnlyTransducerModels() {
    assertTrue(AsrModelRegistry.supportsWordTimestamps("Parakeet Ultra 0.6B (ONNX)"))
    assertTrue(
      AsrModelRegistry.supportsWordTimestamps(
        "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-ultra-int8"
      )
    )
    assertTrue(AsrModelRegistry.supportsWordTimestamps("Nemotron 3.5 Streaming 0.6B (LiteRT)"))
    assertTrue(
      AsrModelRegistry.supportsWordTimestamps("litert-community/nemotron-3.5-asr-streaming-0.6b")
    )

    assertFalse(AsrModelRegistry.supportsWordTimestamps("Cohere Transcribe 2.0 (ONNX)"))
    assertFalse(
      AsrModelRegistry.supportsWordTimestamps("csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8")
    )
    assertFalse(AsrModelRegistry.supportsWordTimestamps("Parakeet TDT 0.6B ASR"))
    assertFalse(AsrModelRegistry.supportsWordTimestamps("litert-community/parakeet-tdt-0.6b-v3"))
    assertFalse(AsrModelRegistry.supportsWordTimestamps("Qwen3-ASR 1.7B"))
    assertFalse(AsrModelRegistry.supportsWordTimestamps("Whisper Large v3 Turbo (int4)"))
    assertFalse(AsrModelRegistry.supportsWordTimestamps("Canary 1B v2 (ONNX)"))
    assertFalse(AsrModelRegistry.supportsWordTimestamps(AsrModelIdentifier.MLKIT_BASIC))
    assertFalse(AsrModelRegistry.supportsWordTimestamps(AsrModelIdentifier.SYSTEM_DEFAULT))
  }

  @Test
  fun nemotronStreamingEmitsAcousticWordTimestampsAcrossChunks() {
    val json =
      """
      {
        "added_tokens": [
          {"id": 0, "content": "<unk>", "special": true},
          {"id": 1, "content": "<en-US>", "special": true},
          {"id": 10, "content": "<blank>", "special": true}
        ],
        "model": {
          "type": "BPE",
          "vocab": {
            "<unk>": 0,
            "<en-US>": 1,
            "▁Hello": 2,
            "▁wor": 3,
            "ld": 4,
            "!": 5,
            "<blank>": 10
          }
        }
      }
      """
        .trimIndent()
    val tokenizer = NemotronTokenizer.fromJson(json)
    val chunkEmissions =
      mapOf(
        1 to listOf(1, 2), // <en-US>, ▁Hello at chunk 0 frame 1
        5 to listOf(3), // ▁wor at chunk 1 frame 1
        6 to listOf(4, 5), // ld, ! at chunk 1 frame 2
      )

    var frameCounter = -1
    var emissionCursor = 0
    var chunkCounter = 0
    val fakeBackend =
      object : NemotronStreamingBackend {
        override val firstChunkSamples: Int = 5_120
        override val nextChunkSamples: Int = 5_120
        override val firstMelFrames: Int = 34 // 34*160 - 256 = 5184 samples (~324 ms)
        override val nextMelFrames: Int = 32 // 32*160 = 5120 samples (320 ms)
        override val chunkFrames: Int = 4 // ~80 ms per frame
        override val kvSlots: Int = 16
        override val kvWindow: Int = 20
        override val numPrompts: Int = 128
        override val vocabSize: Int = 11
        override val encDim: Int = 8
        override val decStateSize: Int = 8
        override val kCacheElems: Int = 4
        override val vCacheElems: Int = 4
        override val convCacheElems: Int = 4
        override val preCache0Elems: Int = 2
        override val preCache1Elems: Int = 2
        override val preCache2Elems: Int = 2

        override fun runMelFirst(pcm: FloatArray): FloatArray = FloatArray(firstMelFrames * 128)

        override fun runMelNext(pcm: FloatArray): FloatArray = FloatArray(nextMelFrames * 128)

        override fun runPreFirst(mel: FloatArray): NemotronPreResult =
          NemotronPreResult(
            FloatArray(chunkFrames * 1024),
            FloatArray(preCache0Elems),
            FloatArray(preCache1Elems),
            FloatArray(preCache2Elems),
          )

        override fun runPreNext(
          mel: FloatArray,
          cache0: FloatArray,
          cache1: FloatArray,
          cache2: FloatArray,
        ): NemotronPreResult =
          NemotronPreResult(
            FloatArray(chunkFrames * 1024),
            FloatArray(preCache0Elems),
            FloatArray(preCache1Elems),
            FloatArray(preCache2Elems),
          )

        override fun resetConformerCaches() {
          chunkCounter = 0
          frameCounter = -1
          emissionCursor = 0
        }

        override fun runConformerChunk(
          embeds: FloatArray,
          negMask: FloatArray,
          oneHot: FloatArray,
        ): FloatArray {
          val out = FloatArray(chunkFrames * encDim)
          for (f in 0 until chunkFrames) {
            out[f * encDim] = (chunkCounter * chunkFrames + f).toFloat()
          }
          chunkCounter++
          return out
        }

        override fun runPredict(tokenId: Int, h: FloatArray, c: FloatArray): NemotronPredictResult =
          NemotronPredictResult(FloatArray(encDim), h.copyOf(), c.copyOf())

        override fun runJoint(decOut: FloatArray, encFrame: FloatArray): FloatArray {
          val globalFrame = encFrame[0].toInt()
          if (globalFrame != frameCounter) {
            frameCounter = globalFrame
            emissionCursor = 0
          }
          val logits = FloatArray(vocabSize) { -10f }
          val nextTok = chunkEmissions[globalFrame]?.getOrNull(emissionCursor++) ?: tokenizer.blankTokenId
          logits[nextTok] = 10f
          return logits
        }

        override fun close() {}
      }

    val transcriber =
      NemotronStreamingTfliteAudioTranscriber(
        backend = fakeBackend,
        tokenizer = tokenizer,
        promptConfig = NemotronPromptConfig.default(),
      )
    transcriber.setLanguageCode("en-US")

    val tone =
      FloatArray(16_000) { i ->
        (0.25 * sin(2.0 * PI * 440.0 * i / 16_000.0)).toFloat()
      }
    transcriber.transcribe(tone, endOfStream = false)
    val finalRes = transcriber.transcribe(FloatArray(0), endOfStream = true)

    assertEquals(1, finalRes.segments().size)
    assertEquals("Hello world!", finalRes.segments()[0].transcript())

    val words = transcriber.latestWordTimestamps()
    assertEquals(listOf("Hello", "world"), words.map { it.word })
    assertTrue("Hello should occur inside chunk 0 (~81..162ms): ${words[0]}", words[0].startMs in 50L..120L)
    assertTrue("world should start in chunk 1 after Hello: ${words[1]}", words[1].startMs >= 380L)
    assertTrue("world merges '▁wor' and 'ld' across frames 5..6", words[1].endMs > words[1].startMs + 80L)

    transcriber.prewarm()
    assertTrue("prewarm must clear cached word timestamps", transcriber.latestWordTimestamps().isEmpty())
  }
}
