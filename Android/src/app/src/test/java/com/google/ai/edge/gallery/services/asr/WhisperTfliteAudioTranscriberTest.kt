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

import com.google.mediapipe.tasks.core.Delegate
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WhisperTfliteAudioTranscriberTest {

  @get:Rule val tempFolder = TemporaryFolder()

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

  @Test
  fun tfliteSignatureReader_parsesSignatureDefsAndRejectsMalformedFiles() {
    val tfliteFile = tempFolder.newFile("whisper_synth.tflite")
    tfliteFile.writeBytes(
      buildMinimalTfliteWithSignatures(
        listOf(
          Triple("encode", listOf("mel_in"), listOf("audio_out")),
          Triple("decode", listOf("audio_ctx", "token_ids", "mask"), listOf("logits")),
        )
      )
    )

    val signatures = TfliteSignatureReader.readSignatures(tfliteFile)
    assertNotNull(signatures)
    assertEquals(listOf("mel_in"), signatures!!["encode"]?.inputs)
    assertEquals(listOf("audio_out"), signatures["encode"]?.outputs)
    assertEquals(listOf("audio_ctx", "token_ids", "mask"), signatures["decode"]?.inputs)
    assertEquals(listOf("logits"), signatures["decode"]?.outputs)

    val invalidFile = tempFolder.newFile("truncated.tflite")
    invalidFile.writeBytes(byteArrayOf(1, 2, 3))
    assertNull(TfliteSignatureReader.readSignatures(invalidFile))
  }

  @Test
  fun openWithBackendFactories_prefersGpuAndFallsBackToCpuOnInitOrWarmUpFailure() {
    val vocab = 51_866
    val tokenizer = syntheticVocabTokenizer(mapOf(10 to "Hi"))
    val speech = FloatArray(3_200) { if (it % 2 == 0) 0.2f else -0.2f }

    // Case 1: GPU succeeds warm-up -> uses FallbackWhisperTfliteBackend wrapping GPU without triggering CPU.
    var cpuCalls = 0
    val gpuOk =
      FakeWhisperBackend(vocab = vocab) { tokenIds ->
        singleTokenLogits(vocab = vocab, tokenIds = tokenIds, emitToken = 10)
      }
    val transcriberGpu =
      WhisperTfliteAudioTranscriber.openWithBackendFactories(
        modelLabel = "whisper.tflite",
        tokenizer = tokenizer,
        candidateBackends = listOf(Delegate.GPU, Delegate.CPU),
        gpuFactory = { gpuOk },
        cpuFactory = {
          cpuCalls++
          FakeWhisperBackend(vocab = vocab) { singleTokenLogits(vocab = vocab, tokenIds = it, emitToken = 10) }
        },
      )
    assertEquals(0, cpuCalls)
    val fallbackWrapper = transcriberGpu.backend as FallbackWhisperTfliteBackend
    assertFalse(fallbackWrapper.isUsingFallback)
    assertEquals("Hi", transcriberGpu.transcribe(speech, endOfStream = true).segments().single().transcript())
    assertEquals(0, cpuCalls)
    transcriberGpu.close()
    assertTrue(gpuOk.closed)

    // Case 2: GPU init throws -> automatically uses CPU factory.
    val cpuOnInitFail =
      FakeWhisperBackend(vocab = vocab) { singleTokenLogits(vocab = vocab, tokenIds = it, emitToken = 10) }
    val transcriberInitFallback =
      WhisperTfliteAudioTranscriber.openWithBackendFactories(
        modelLabel = "whisper.tflite",
        tokenizer = tokenizer,
        candidateBackends = listOf(Delegate.GPU, Delegate.CPU),
        gpuFactory = { throw IllegalStateException("GPU delegate creation failed") },
        cpuFactory = { cpuOnInitFail },
      )
    assertEquals(
      "Hi",
      transcriberInitFallback.transcribe(speech, endOfStream = true).segments().single().transcript(),
    )
    transcriberInitFallback.close()
    assertTrue(cpuOnInitFail.closed)

    // Case 3: GPU creates, but warm-up returns NaN logits -> GPU closed and falls back cleanly to CPU.
    val nanGpu =
      FakeWhisperBackend(vocab = vocab) { FloatArray(128 * vocab) { Float.NaN } }
    val cpuOnWarmUpFail =
      FakeWhisperBackend(vocab = vocab) { singleTokenLogits(vocab = vocab, tokenIds = it, emitToken = 10) }
    val transcriberWarmUpFallback =
      WhisperTfliteAudioTranscriber.openWithBackendFactories(
        modelLabel = "whisper.tflite",
        tokenizer = tokenizer,
        candidateBackends = listOf(Delegate.GPU, Delegate.CPU),
        gpuFactory = { nanGpu },
        cpuFactory = { cpuOnWarmUpFail },
      )
    assertTrue(nanGpu.closed)
    assertEquals(
      "Hi",
      transcriberWarmUpFallback.transcribe(speech, endOfStream = true).segments().single().transcript(),
    )
    transcriberWarmUpFallback.close()
  }

  @Test
  fun openWithBackendFactories_switchesToCpuOnRuntimeEncodeOrDecodeFailureAndSkipsGpuOnCpuPreference() {
    val vocab = 51_866
    val tokenizer = syntheticVocabTokenizer(mapOf(10 to "World"))
    val speech = FloatArray(3_200) { if (it % 2 == 0) 0.25f else -0.25f }

    // Runtime encode failure after passing warm-up switches seamlessly to CPU and completes transcription.
    var encodeCalls = 0
    val flakyGpuEncode =
      FakeWhisperBackend(
        vocab = vocab,
        onEncode = {
          encodeCalls++
          if (encodeCalls >= 2) throw RuntimeException("CL_OUT_OF_RESOURCES during encode")
          ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
        },
        onDecode = { tokenIds -> singleTokenLogits(vocab = vocab, tokenIds = tokenIds, emitToken = 10) },
      )
    val cpuFallback =
      FakeWhisperBackend(vocab = vocab) { singleTokenLogits(vocab = vocab, tokenIds = it, emitToken = 10) }
    val transcriber =
      WhisperTfliteAudioTranscriber.openWithBackendFactories(
        modelLabel = "whisper.tflite",
        tokenizer = tokenizer,
        candidateBackends = listOf(Delegate.GPU, Delegate.CPU),
        gpuFactory = { flakyGpuEncode },
        cpuFactory = { cpuFallback },
      )
    transcriber.setLanguageCode("en-US")

    val result = transcriber.transcribe(speech, endOfStream = true)
    assertEquals("World", result.segments().single().transcript())
    assertTrue((transcriber.backend as FallbackWhisperTfliteBackend).isUsingFallback)
    assertTrue(flakyGpuEncode.closed)
    assertEquals(1, cpuFallback.encodeCalls)
    transcriber.close()

    // Runtime decode NaN after passing warm-up switches seamlessly to CPU during decodeGreedy.
    var decodeCalls = 0
    val flakyGpuDecode =
      FakeWhisperBackend(
        vocab = vocab,
        onDecode = { tokenIds ->
          decodeCalls++
          if (decodeCalls >= 2) {
            FloatArray(128 * vocab) { Float.NaN }
          } else {
            singleTokenLogits(vocab = vocab, tokenIds = tokenIds, emitToken = 10)
          }
        },
      )
    val cpuFallbackDecode =
      FakeWhisperBackend(vocab = vocab) { singleTokenLogits(vocab = vocab, tokenIds = it, emitToken = 10) }
    val transcriberDecode =
      WhisperTfliteAudioTranscriber.openWithBackendFactories(
        modelLabel = "whisper.tflite",
        tokenizer = tokenizer,
        candidateBackends = listOf(Delegate.GPU, Delegate.CPU),
        gpuFactory = { flakyGpuDecode },
        cpuFactory = { cpuFallbackDecode },
      )
    transcriberDecode.setLanguageCode("en-US")
    assertEquals(
      "World",
      transcriberDecode.transcribe(speech, endOfStream = true).segments().single().transcript(),
    )
    assertTrue((transcriberDecode.backend as FallbackWhisperTfliteBackend).isUsingFallback)
    assertTrue(flakyGpuDecode.closed)
    transcriberDecode.close()

    // Explicit CPU delegate list skips GPU factory completely.
    var gpuConstructed = 0
    val transcriberCpuOnly =
      WhisperTfliteAudioTranscriber.openWithBackendFactories(
        modelLabel = "whisper.tflite",
        tokenizer = tokenizer,
        candidateBackends = listOf(Delegate.CPU),
        gpuFactory = {
          gpuConstructed++
          error("Should not construct GPU backend when CPU is selected")
        },
        cpuFactory = {
          FakeWhisperBackend(vocab = vocab) { singleTokenLogits(vocab = vocab, tokenIds = it, emitToken = 10) }
        },
      )
    assertEquals(0, gpuConstructed)
    transcriberCpuOnly.close()
  }

  private fun singleTokenLogits(vocab: Int, tokenIds: IntArray, emitToken: Int): FloatArray {
    val logits = FloatArray(128 * vocab) { -10f }
    if (tokenIds[1] == 50_257) {
      logits[50_259] = 10f // <|en|>
    } else {
      val activePos = tokenIds.indexOfFirst { it == 50_257 }.let { if (it < 0) 128 else it }
      val nextTok = if (activePos <= 4) emitToken else 50_257
      logits[(activePos - 1) * vocab + nextTok] = 10f
    }
    return logits
  }

  private class FakeWhisperBackend(
    vocab: Int,
    private val onEncode: (() -> ByteBuffer)? = null,
    private val onDecode: (IntArray) -> FloatArray,
  ) : WhisperTfliteBackend {
    override val nMels = 128
    override val nFrames = 3_000
    override val seqLen = 128
    override val vocabSize = vocab
    var encodeCalls = 0
    var closed = false

    override fun encode(melSpectrogram: ByteBuffer): ByteBuffer {
      encodeCalls++
      return onEncode?.invoke() ?: ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
    }

    override fun decodeStep(
      audioEmbed: ByteBuffer,
      tokenIds: IntArray,
      maskBuffer: ByteBuffer,
    ): FloatArray = onDecode(tokenIds)

    override fun close() {
      closed = true
    }
  }

  private fun buildMinimalTfliteWithSignatures(
    signatures: List<Triple<String, List<String>, List<String>>>
  ): ByteArray {
    // Build bottom-up from the end of a scratch buffer so every FlatBuffer uoffset_t (target - slot)
    // is strictly forward/positive, matching Google's FlatBufferBuilder layout.
    val buf = ByteArray(8192)
    var head = buf.size

    fun writeInt32At(pos: Int, value: Int) {
      buf[pos] = (value and 0xFF).toByte()
      buf[pos + 1] = ((value ushr 8) and 0xFF).toByte()
      buf[pos + 2] = ((value ushr 16) and 0xFF).toByte()
      buf[pos + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    fun writeInt16At(pos: Int, value: Int) {
      buf[pos] = (value and 0xFF).toByte()
      buf[pos + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    fun align4() {
      head = head and 3.inv()
    }

    fun prep(size: Int) {
      head -= size
    }

    fun writeString(text: String): Int {
      val utf8 = text.toByteArray(Charsets.UTF_8)
      val payloadSize = 4 + utf8.size + 1
      prep(payloadSize)
      align4()
      writeInt32At(head, utf8.size)
      utf8.copyInto(buf, head + 4)
      buf[head + 4 + utf8.size] = 0
      return head
    }

    fun writeOffsetVector(targetPositions: List<Int>): Int {
      val byteSize = 4 + targetPositions.size * 4
      prep(byteSize)
      align4()
      writeInt32At(head, targetPositions.size)
      for (i in targetPositions.indices) {
        val slotPos = head + 4 + i * 4
        writeInt32At(slotPos, targetPositions[i] - slotPos)
      }
      return head
    }

    fun writeTableWithOffsetFields(numSlots: Int, presentFields: Map<Int, Int>): Int {
      val presentCount = presentFields.size
      val tableBytes = 4 + presentCount * 4
      prep(tableBytes)
      align4()
      val tablePos = head
      val sortedSlots = presentFields.keys.sorted()
      val fieldOffsets = IntArray(numSlots)
      for (idx in sortedSlots.indices) {
        val slot = sortedSlots[idx]
        val relOff = 4 + idx * 4
        fieldOffsets[slot] = relOff
        val fieldPos = tablePos + relOff
        writeInt32At(fieldPos, presentFields.getValue(slot) - fieldPos)
      }
      val vtableBytes = 4 + numSlots * 2
      prep(vtableBytes)
      align4()
      val vtablePos = head
      writeInt16At(vtablePos, vtableBytes)
      writeInt16At(vtablePos + 2, tableBytes)
      for (slot in 0 until numSlots) {
        writeInt16At(vtablePos + 4 + slot * 2, fieldOffsets[slot])
      }
      writeInt32At(tablePos, tablePos - vtablePos)
      return tablePos
    }

    fun writeTensorMap(name: String): Int {
      val namePos = writeString(name)
      return writeTableWithOffsetFields(numSlots = 1, presentFields = mapOf(0 to namePos))
    }

    val sigPositions =
      signatures.map { (key, inNames, outNames) ->
        val inVecPos = writeOffsetVector(inNames.map { writeTensorMap(it) })
        val outVecPos = writeOffsetVector(outNames.map { writeTensorMap(it) })
        val keyPos = writeString(key)
        writeTableWithOffsetFields(
          numSlots = 3,
          presentFields = mapOf(0 to inVecPos, 1 to outVecPos, 2 to keyPos),
        )
      }

    val sigDefsVecPos = writeOffsetVector(sigPositions)
    val modelPos = writeTableWithOffsetFields(numSlots = 8, presentFields = mapOf(7 to sigDefsVecPos))

    // File header: 4-byte root offset + 4-byte "TFL3" identifier immediately before model data.
    prep(8)
    align4()
    val fileStart = head
    writeInt32At(fileStart, modelPos - fileStart)
    "TFL3".toByteArray(Charsets.US_ASCII).copyInto(buf, fileStart + 4)
    return buf.copyOfRange(fileStart, buf.size)
  }
}
