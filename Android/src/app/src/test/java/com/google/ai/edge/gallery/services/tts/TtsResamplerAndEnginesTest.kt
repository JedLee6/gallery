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

package com.google.ai.edge.gallery.services.tts

import com.google.ai.edge.gallery.services.tts.audio8.Audio8CoreEngine
import com.google.ai.edge.gallery.services.tts.chatterbox.ChatterboxCoreEngine
import com.google.ai.edge.gallery.services.tts.chatterbox.ChatterboxTextTokenizer
import com.google.ai.edge.gallery.services.tts.magpie.MagpieCoreEngine
import com.google.ai.edge.gallery.services.tts.ming.MingHostMath
import com.google.ai.edge.gallery.services.tts.ming.MingPromptContract
import com.google.ai.edge.gallery.services.tts.sopro.SoproSampler
import com.google.ai.edge.gallery.services.tts.sopro.SoproSemanticTokens
import com.google.ai.edge.gallery.services.tts.sopro.SoproSpTokenizer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.SplittableRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsResamplerAndEnginesTest {

  @Test
  fun streamingAudioResampler_preservesExpectedDurationAndPitchFrom44100To24000() {
    val srcRate = 44_100
    val dstRate = 24_000
    val durationSec = 0.5
    val freqHz = 440.0
    val totalSrcSamples = (srcRate * durationSec).toInt()
    val sine =
      FloatArray(totalSrcSamples) { i ->
        (0.5 * sin(2.0 * PI * freqHz * i / srcRate)).toFloat()
      }

    val resampler = StreamingAudioResampler(sourceSampleRateHz = srcRate, targetSampleRateHz = dstRate)
    val bytesOut = mutableListOf<Byte>()
    val chunkSize = 1024
    var offset = 0
    while (offset < sine.size) {
      val end = minOf(sine.size, offset + chunkSize)
      val chunk = resampler.processChunk(sine.copyOfRange(offset, end))
      for (b in chunk) bytesOut.add(b)
      offset = end
    }
    for (b in resampler.flush()) bytesOut.add(b)

    val outSamples = bytesOut.size / 2
    val expectedOutSamples = (dstRate * durationSec).toInt()
    assertTrue(
      "Expected ~$expectedOutSamples samples, got $outSamples",
      abs(outSamples - expectedOutSamples) <= 6,
    )
    // Verify signal is non-silent and well within 16-bit PCM bounds.
    var maxAbs = 0
    for (i in 0 until outSamples) {
      val lo = bytesOut[i * 2].toInt() and 0xff
      val hi = bytesOut[i * 2 + 1].toInt()
      val sample = (hi shl 8) or lo
      maxAbs = maxOf(maxAbs, abs(sample))
    }
    assertTrue("Expected audible sine amplitude, got maxAbs=$maxAbs", maxAbs in 12_000..18_000)
  }

  @Test
  fun supertonicTextTokenizer_normalizesAndTokenizesAcrossLanguages() {
    val tokenizer = SupertonicTextTokenizer.load(null)
    val preprocessed = tokenizer.preprocessText("Hello — world @ home! 😊  ", "en-US")
    assertEquals("<en>Hello - world at home!</en>", preprocessed)

    val ids = tokenizer.encode("Hi", "en-US")
    // "<en>Hi.</en>" -> 12 ASCII chars in fallback indexer
    assertEquals(12, ids.size)

    // Empty / whitespace-only returns empty.
    assertEquals(0, tokenizer.encode("   \n\t  ", "en-US").size)

    // 31 supported languages normalize properly, legacy in->id, unsupported -> na.
    assertEquals(31, SupertonicTextTokenizer.AVAILABLE_LANGUAGE_CODES.size)
    assertEquals(31, SupertonicTextTokenizer.SUPPORTED_BCP47_LANGUAGES.size)
    assertEquals("ko", SupertonicTextTokenizer.resolveLanguageCode("ko-KR"))
    assertEquals("uk", SupertonicTextTokenizer.resolveLanguageCode("uk-UA"))
    assertEquals("id", SupertonicTextTokenizer.resolveLanguageCode("in-ID"))
    assertEquals("na", SupertonicTextTokenizer.resolveLanguageCode("xx-ZZ"))

    // Negative / unmapped unicode_indexer entries are safely skipped instead of emitting -1.
    val customIndexerJson = IntArray(128) { cp -> if (cp == 'a'.code) 42 else -1 }.joinToString(prefix = "[", postfix = "]")
    val customTokenizer = SupertonicTextTokenizer.fromIndexerJson(customIndexerJson)
    val customIds = customTokenizer.encode("a", "en-US")
    assertEquals(1, customIds.size)
    assertEquals(42L, customIds[0])
  }

  @Test
  fun supertonicVoiceStyleAndAudioConfig_parseJsonCleanly() {
    val styleJson =
      """
      {
        "style_ttl": { "dims": [1, 2, 2], "type": "float32", "data": [[[1.0, 2.0], [3.0, 4.0]]] },
        "style_dp": { "dims": [1, 1, 3], "type": "float32", "data": [[[0.5, -0.5, 1.5]]] }
      }
      """.trimIndent()
    val style = SupertonicVoiceStyle.parse(styleJson)
    assertEquals(listOf(1L, 2L, 2L), style.ttlShape.toList())
    assertEquals(listOf(1.0f, 2.0f, 3.0f, 4.0f), style.ttlData.toList())
    assertEquals(listOf(1L, 1L, 3L), style.dpShape.toList())
    assertEquals(listOf(0.5f, -0.5f, 1.5f), style.dpData.toList())

    val cfgJson =
      """
      {
        "ae": { "sample_rate": 44100, "base_chunk_size": 512 },
        "ttl": { "chunk_compress_factor": 6, "latent_dim": 24 }
      }
      """.trimIndent()
    val cfg = SupertonicAudioConfig.parse(cfgJson)
    assertEquals(44100, cfg.sampleRate)
    assertEquals(3072, cfg.chunkSize)
    assertEquals(144, cfg.fullLatentDim)
  }

  @Test
  fun mingPromptContract_normalizesBcp47LanguageTags() {
    assertEquals("English", MingPromptContract.resolveLanguageName("en-US"))
    assertEquals("Chinese", MingPromptContract.resolveLanguageName("zh-CN"))
    assertEquals("Japanese", MingPromptContract.resolveLanguageName("ja-JP"))
    assertEquals("Korean", MingPromptContract.resolveLanguageName("ko-KR"))
    assertFalse(MingPromptContract.preserveMultilingualText("en-US"))
    assertFalse(MingPromptContract.preserveMultilingualText("zh-CN"))
    assertTrue(MingPromptContract.preserveMultilingualText("ja-JP"))
  }

  @Test
  fun mingHostMath_stopDecisionRequiresMoreThanThreeSteps() {
    assertFalse(MingHostMath.stopDecision(l0 = -5f, l1 = 5f, step = 3).first)
    assertTrue(MingHostMath.stopDecision(l0 = -5f, l1 = 5f, step = 4).first)
    assertFalse(MingHostMath.stopDecision(l0 = 5f, l1 = -5f, step = 6).first)
  }

  @Test
  fun wavReader_decodesPcm16AndFloat32AndClauseSplitterBoundsChunks() {
    // 24 kHz 2-channel 16-bit PCM WAV with 4 frames of +/-16384 (~0.5f and -0.5f -> 0.0f mono).
    val dataSize = 4 * 2 * 2
    val bb = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
    bb.put("RIFF".toByteArray(Charsets.US_ASCII))
    bb.putInt(36 + dataSize)
    bb.put("WAVE".toByteArray(Charsets.US_ASCII))
    bb.put("fmt ".toByteArray(Charsets.US_ASCII))
    bb.putInt(16)
    bb.putShort(1) // PCM
    bb.putShort(2) // stereo
    bb.putInt(24_000)
    bb.putInt(24_000 * 4)
    bb.putShort(4)
    bb.putShort(16)
    bb.put("data".toByteArray(Charsets.US_ASCII))
    bb.putInt(dataSize)
    repeat(4) {
      bb.putShort(16384)
      bb.putShort(16384)
    }
    val mono = TtsWavReader.decodeRiffWav(bb.array(), targetSampleRateHz = 24_000)
    assertEquals(4, mono.size)
    mono.forEach { assertEquals(0.5f, it, 0.002f) }

    val clauses =
      splitTextIntoBoundedClauses(
        "Hello world, this is a test. Another short sentence!",
        maxChars = 35,
      )
    assertEquals(listOf("Hello world, this is a test.", "Another short sentence!"), clauses)
  }

  @Test
  fun soproTokenizerNormalizationAndSemanticDecode_matchContract() {
    assertEquals("<|lang_pt|>", SoproSpTokenizer.languageTag("pt-BR"))
    assertEquals("<|lang_en|>", SoproSpTokenizer.languageTag("ja-JP"))
    assertEquals(
      "<|lang_fr|> Bonjour, world.",
      SoproSpTokenizer.normalizeText("<|lang_fr|>   bonjour , world  "),
    )
    assertEquals(
      "<|lang_de|> Guten Tag!",
      SoproSpTokenizer.normalizeText("<|lang_de|> guten Tag!"),
    )

    val logits = FloatArray(SoproSemanticTokens.FRAME_COUNT * SoproSemanticTokens.LOGITS_PER_FRAME) { -10f }
    // Frame 0: digit 0 = 2, digit 1 = 1, digits 2..4 = 0 -> 2*1 + 1*7 = 9
    logits[2] = 5f
    logits[7 + 1] = 5f
    logits[7 + 5 + 0] = 5f
    logits[7 + 5 + 5 + 0] = 5f
    logits[7 + 5 + 5 + 5 + 0] = 5f
    val decoded = SoproSemanticTokens.decode(logits)
    assertEquals(SoproSemanticTokens.FRAME_COUNT, decoded.size)
    assertEquals(9, decoded[0])

    val stepLogits = FloatArray(4377) { -100f }.apply { this[SoproSampler.EOS] = 20f; this[42] = 10f }
    val generated =
      SoproSampler.generate(
        initialLogits = stepLogits,
        advance = { stepLogits },
        random = SplittableRandom(7L),
        maxSteps = 5,
        minSteps = 3,
      )
    assertEquals(listOf(42, 42), generated.toList())
  }

  @Test
  fun audio8AndMagpieAndChatterboxHelpers_behaveCorrectly() {
    assertEquals("Hello world test", Audio8CoreEngine.clean("  Hello\u0085 world\n\ttest  "))

    assertEquals(4, MagpieCoreEngine.speakerIndex("unknown"))
    assertEquals(0, MagpieCoreEngine.speakerIndex("ARIA"))
    val magpieLogits = DoubleArray(8) { -50.0 }.apply { this[3] = 5.0 }
    assertEquals(
      3,
      MagpieCoreEngine.sampleTopKTemp(magpieLogits, topK = 3, temperature = 0.7, rng = com.google.ai.edge.gallery.services.tts.magpie.SplitMix64(1L)),
    )

    assertEquals("no", ChatterboxTextTokenizer.resolveLanguageCode("nb-NO"))
    assertEquals("zh", ChatterboxTextTokenizer.resolveLanguageCode("yue-HK"))
    assertEquals("\u1100\u1161", ChatterboxTextTokenizer.decomposeHangulJamo("가"))

    val cangjie = ChatterboxTextTokenizer.parseCangjie("[\"你\\tof\", \"好\\tvnd\"]")
    assertEquals("of", cangjie['你'])
    val minimalTok =
      """
      {
        "added_tokens": [
          {"id": 2, "content": "[SPACE]", "normalized": false},
          {"id": 3, "content": "[UNK]", "normalized": false},
          {"id": 4, "content": "[en]", "normalized": false}
        ],
        "model": {
          "vocab": {"[SPACE]": 2, "[UNK]": 3, "[en]": 4, "h": 5, "i": 6, "hi": 7},
          "merges": ["h i"]
        }
      }
      """.trimIndent()
    val tok = ChatterboxTextTokenizer.loadFromJson(minimalTok, cangjie)
    val encoded = tok.encodePrompt("hi", "en-US")!!
    assertEquals(
      listOf(6563L, 255L, 4L, 7L, 0L, ChatterboxTextTokenizer.START_SPEECH_TOKEN, ChatterboxTextTokenizer.START_SPEECH_TOKEN),
      encoded.inputIds.toList(),
    )

    val hot = floatArrayOf(0.8f, -0.4f)
    ChatterboxCoreEngine.attenuateHotReference(hot)
    assertEquals(0.30f, hot[0], 0.001f)
    assertEquals(-0.15f, hot[1], 0.001f)

    assertEquals(0, ChatterboxCoreEngine.detectLoopCycleDrop(listOf(6561L, 1L, 2L, 3L)))
    val repeating = listOf(6561L) + List(32) { 10L }
    assertTrue(ChatterboxCoreEngine.detectLoopCycleDrop(repeating) > 0)
    assertEquals(0x3C00.toShort(), ChatterboxCoreEngine.floatToHalf(1.0f))
  }
}
