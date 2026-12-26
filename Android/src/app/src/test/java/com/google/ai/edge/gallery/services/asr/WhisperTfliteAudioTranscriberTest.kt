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

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhisperTfliteAudioTranscriberTest {

  private fun syntheticVocabTokenizer(overrides: Map<Int, String> = emptyMap()): WhisperTokenizer {
    val baos = ByteArrayOutputStream()
    GZIPOutputStream(baos).use { gzip ->
      val dos = DataOutputStream(gzip)
      for (i in 0 until 50_257) {
        val token = overrides[i] ?: ""
        val bytes = token.toByteArray(Charsets.UTF_8)
        dos.writeByte(bytes.size and 0xFF)
        dos.writeByte((bytes.size ushr 8) and 0xFF)
        dos.write(bytes)
      }
    }
    return WhisperTokenizer.fromGzipStream(baos.toByteArray().inputStream())
  }

  @Test
  fun slaneyMelExtractor_producesExpectedShapeAndNormalizedRange() {
    val extractor = WhisperMelExtractor(nMels = 128, nFrames = 3_000)
    val tone =
      FloatArray(16_000) { i -> (0.2 * sin(2.0 * PI * 440.0 * i / 16_000.0)).toFloat() }
    val mel = extractor.extractFloatArray(tone)

    assertEquals(128 * 3_000, mel.size)
    // Max logspec is mapped to (maxLog + 4) / 4; dynamic floor clamp guarantees min <= max <= ~3.
    var minVal = Float.POSITIVE_INFINITY
    var maxVal = Float.NEGATIVE_INFINITY
    for (v in mel) {
      if (v < minVal) minVal = v
      if (v > maxVal) maxVal = v
    }
    assertTrue("Expected non-flat spectrogram, got min=$minVal max=$maxVal", maxVal > minVal + 0.5f)
  }

  @Test
  fun tokenizerAsset_loadsAll50257TokensAndDecodesUtf8ByteLevelBpe() {
    val candidates =
      listOf(
        File("src/main/assets/whisper_vocab_50257.bin.gz"),
        File("app/src/main/assets/whisper_vocab_50257.bin.gz"),
      )
    val assetFile = candidates.firstOrNull { it.isFile }
    assertTrue("Missing whisper_vocab_50257.bin.gz asset in ${candidates.map { it.path }}", assetFile != null)

    val tokenizer = assetFile!!.inputStream().use { WhisperTokenizer.fromGzipStream(it) }
    // Whisper vocab IDs: 15947="Hello", 11=",", 1002=" world", 13=".".
    val decoded = tokenizer.decode(listOf(15947, 11, 1002, 13))
    assertEquals("Hello, world.", decoded)

    // Also verify uncompressed stream (matching AAPT2 stripping .gz inside packaged APKs).
    val rawUncompressed = GZIPInputStream(assetFile.inputStream()).use { it.readBytes() }
    val uncompressedTokenizer =
      rawUncompressed.inputStream().use { WhisperTokenizer.fromGzipStream(it) }
    assertEquals("Hello, world.", uncompressedTokenizer.decode(listOf(15947, 11, 1002, 13)))

    // Multi-byte UTF-8 CJK bytes reconstructed across individual byte-level BPE tokens ("你好").
    assertEquals("你好", tokenizer.decode(listOf(160, 121, 254, 161, 98, 121)))
  }

  @Test
  fun whisperTranscriber_detectsLanguageOnAutoAndStopsAtEot() {
    val calls = mutableListOf<List<Int>>()
    val vocab = 51_866
    val seqLen = 128
    val stepOutputs = ArrayDeque(listOf(10, 20, 50_257))

    val fakeBackend =
      object : WhisperTfliteBackend {
        override val nMels = 128
        override val nFrames = 3_000
        override val seqLen = seqLen
        override val vocabSize = vocab

        override fun encode(melSpectrogram: ByteBuffer): ByteBuffer = ByteBuffer.allocate(16)

        override fun decodeStep(
          audioEmbed: ByteBuffer,
          tokenIds: IntArray,
          maskBuffer: ByteBuffer,
        ): FloatArray {
          calls.add(tokenIds.copyOfRange(0, 6).toList())
          val logits = FloatArray(seqLen * vocab) { -10f }
          if (tokenIds[1] == 50_257) {
            // Language-detection call at pos=0 -> select Japanese (<|ja|> = 50266)
            logits[50_266] = 10f
          } else {
            val activePos = tokenIds.indexOfFirst { it == 50_257 }.let { if (it < 0) seqLen else it }
            val nextTok = stepOutputs.removeFirst()
            logits[(activePos - 1) * vocab + nextTok] = 10f
          }
          return logits
        }
      }

    val tokenizer = syntheticVocabTokenizer(mapOf(10 to "Hi", 20 to "Ġthere"))
    val transcriber = WhisperTfliteAudioTranscriber(backend = fakeBackend, tokenizer = tokenizer)

    val speech = FloatArray(3_200) { if (it % 2 == 0) 0.2f else -0.2f }
    val result = transcriber.transcribe(speech, endOfStream = true)

    assertEquals(1, result.segments().size)
    assertEquals("Hi there", result.segments()[0].transcript())
    // Call 0 detected language (pos=0: [50258, 50257...]); call 1+ used [50258, 50266, 50360, 50364, ...]
    assertEquals(listOf(50_258, 50_266, 50_360, 50_364, 50_257, 50_257), calls[1])
  }

  @Test
  fun whisperTranscriber_usesForcedLanguageDirectlyWithoutDetectionStep() {
    val calls = mutableListOf<List<Int>>()
    val vocab = 51_866
    val seqLen = 128
    val fakeBackend =
      object : WhisperTfliteBackend {
        override val nMels = 128
        override val nFrames = 3_000
        override val seqLen = seqLen
        override val vocabSize = vocab

        override fun encode(melSpectrogram: ByteBuffer): ByteBuffer = ByteBuffer.allocate(16)

        override fun decodeStep(
          audioEmbed: ByteBuffer,
          tokenIds: IntArray,
          maskBuffer: ByteBuffer,
        ): FloatArray {
          calls.add(tokenIds.copyOfRange(0, 6).toList())
          val logits = FloatArray(seqLen * vocab) { -10f }
          val activePos = tokenIds.indexOfFirst { it == 50_257 }
          val nextTok = if (activePos == 4) 10 else 50_257
          logits[(activePos - 1) * vocab + nextTok] = 10f
          return logits
        }
      }

    val tokenizer = syntheticVocabTokenizer(mapOf(10 to "Guten"))
    val transcriber = WhisperTfliteAudioTranscriber(backend = fakeBackend, tokenizer = tokenizer)
    transcriber.setLanguageCode("de-DE")

    val speech = FloatArray(3_200) { if (it % 2 == 0) 0.2f else -0.2f }
    val result = transcriber.transcribe(speech, endOfStream = true)

    assertEquals("Guten", result.segments().single().transcript())
    assertEquals(2, calls.size) // 1 token step + 1 EOT step (skipped lang detection pass)
    assertEquals(listOf(50_258, 50_261, 50_360, 50_364, 50_257, 50_257), calls[0])
    assertNull(WhisperTfliteAudioTranscriber.resolveLanguageTokenId("auto", vocab))
  }
}
