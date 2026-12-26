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

import android.content.Context
import android.util.Log
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriberResult
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.PushbackInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

private const val TAG = "AGWhisperTfliteAsr"

/** Backend interface for running 30 s Whisper TFLite encode + decode passes on 16 kHz PCM. */
internal interface WhisperTfliteBackend : AutoCloseable {
  val nMels: Int
  val nFrames: Int
  val seqLen: Int
  val vocabSize: Int

  fun encode(melSpectrogram: ByteBuffer): ByteBuffer

  fun decodeStep(audioEmbed: ByteBuffer, tokenIds: IntArray, maskBuffer: ByteBuffer): FloatArray

  override fun close() {}
}

/**
 * [Interpreter]-backed implementation of [WhisperTfliteBackend] binding `encode` and `decode`
 * signatures dynamically by tensor shape and data type.
 */
private class InterpreterWhisperBackend(
  private val interpreter: Interpreter,
  override val nMels: Int,
  override val nFrames: Int,
  override val seqLen: Int,
  override val vocabSize: Int,
  private val encodeInputName: String,
  private val encodeOutputName: String,
  private val decodeAudioName: String,
  private val decodeTokensName: String,
  private val decodeMaskName: String,
  private val decodeOutputName: String,
  private val encodeOutputShape: IntArray,
) : WhisperTfliteBackend {

  private val encodeOutputBuffer: ByteBuffer =
    ByteBuffer.allocateDirect(encodeOutputShape.fold(4) { acc, dim -> acc * dim })
      .order(ByteOrder.nativeOrder())
  private val decodeTokenBuffer: ByteBuffer =
    ByteBuffer.allocateDirect(seqLen * 4).order(ByteOrder.nativeOrder())
  private val decodeOutputBuffer: ByteBuffer =
    ByteBuffer.allocateDirect(seqLen * vocabSize * 4).order(ByteOrder.nativeOrder())
  private val logitsArray = FloatArray(seqLen * vocabSize)

  override fun encode(melSpectrogram: ByteBuffer): ByteBuffer {
    melSpectrogram.rewind()
    encodeOutputBuffer.clear()
    interpreter.runSignature(
      mapOf(encodeInputName to melSpectrogram),
      mapOf(encodeOutputName to encodeOutputBuffer),
      SIGNATURE_ENCODE,
    )
    encodeOutputBuffer.rewind()
    return encodeOutputBuffer
  }

  override fun decodeStep(
    audioEmbed: ByteBuffer,
    tokenIds: IntArray,
    maskBuffer: ByteBuffer,
  ): FloatArray {
    audioEmbed.rewind()
    maskBuffer.rewind()
    decodeTokenBuffer.clear()
    decodeTokenBuffer.asIntBuffer().put(tokenIds, 0, seqLen)
    decodeTokenBuffer.rewind()
    decodeOutputBuffer.clear()

    interpreter.runSignature(
      mapOf(
        decodeAudioName to audioEmbed,
        decodeTokensName to decodeTokenBuffer,
        decodeMaskName to maskBuffer,
      ),
      mapOf(decodeOutputName to decodeOutputBuffer),
      SIGNATURE_DECODE,
    )
    decodeOutputBuffer.rewind()
    decodeOutputBuffer.asFloatBuffer().get(logitsArray)
    return logitsArray
  }

  override fun close() {
    interpreter.close()
  }

  companion object {
    const val SIGNATURE_ENCODE = "encode"
    const val SIGNATURE_DECODE = "decode"

    fun create(modelFile: File): InterpreterWhisperBackend {
      val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
      val options =
        Interpreter.Options().apply {
          numThreads = threads
          useXNNPACK = true
        }
      val interpreter = Interpreter(modelFile, options)
      try {
        val signatures = interpreter.signatureKeys.toSet()
        require(SIGNATURE_ENCODE in signatures && SIGNATURE_DECODE in signatures) {
          "Expected '$SIGNATURE_ENCODE' and '$SIGNATURE_DECODE' signatures, found: $signatures"
        }

        val encInNames = interpreter.getSignatureInputs(SIGNATURE_ENCODE)
        val encOutNames = interpreter.getSignatureOutputs(SIGNATURE_ENCODE)
        val encodeInputName =
          encInNames.firstOrNull {
            interpreter.getInputTensorFromSignature(it, SIGNATURE_ENCODE).shape().size == 3
          } ?: encInNames.first()
        val encodeOutputName = encOutNames.first()
        val encodeInputShape =
          interpreter.getInputTensorFromSignature(encodeInputName, SIGNATURE_ENCODE).shape()
        val encodeOutputShape =
          interpreter.getOutputTensorFromSignature(encodeOutputName, SIGNATURE_ENCODE).shape()
        val nMels = encodeInputShape[1]
        val nFrames = encodeInputShape[2]

        val decInNames = interpreter.getSignatureInputs(SIGNATURE_DECODE)
        val decOutNames = interpreter.getSignatureOutputs(SIGNATURE_DECODE)
        var decodeAudioName: String? = null
        var decodeTokensName: String? = null
        var decodeMaskName: String? = null
        for (name in decInNames) {
          val tensor = interpreter.getInputTensorFromSignature(name, SIGNATURE_DECODE)
          val shape = tensor.shape()
          when {
            shape.size == 3 -> decodeAudioName = name
            shape.size == 4 -> decodeMaskName = name
            tensor.dataType() == DataType.INT32 -> decodeTokensName = name
          }
        }
        val decodeOutputName = decOutNames.first()
        val decodeOutputShape =
          interpreter.getOutputTensorFromSignature(decodeOutputName, SIGNATURE_DECODE).shape()
        val seqLen = decodeOutputShape[1]
        val vocabSize = decodeOutputShape[2]

        return InterpreterWhisperBackend(
          interpreter = interpreter,
          nMels = nMels,
          nFrames = nFrames,
          seqLen = seqLen,
          vocabSize = vocabSize,
          encodeInputName = encodeInputName,
          encodeOutputName = encodeOutputName,
          decodeAudioName = requireNotNull(decodeAudioName) { "Missing decode 3D encoder tensor" },
          decodeTokensName = requireNotNull(decodeTokensName) { "Missing decode INT32 token tensor" },
          decodeMaskName = requireNotNull(decodeMaskName) { "Missing decode 4D mask tensor" },
          decodeOutputName = decodeOutputName,
          encodeOutputShape = encodeOutputShape,
        )
      } catch (t: Throwable) {
        runCatching { interpreter.close() }
        throw t
      }
    }
  }
}

/**
 * [AudioTranscribing] adapter for standalone two-signature Whisper `.tflite` bundles (such as
 * `whisper_large_v3_turbo_30s_i4.tflite`, 128-mel / vocab 51866).
 */
internal class WhisperTfliteAudioTranscriber(
  private val backend: WhisperTfliteBackend,
  private val tokenizer: WhisperTokenizer,
  private val sampleRateHz: Int = SpeechProcessorAsrService.SAMPLE_RATE_HZ,
  private val maxSegmentSamples: Int = MAX_SEGMENT_SAMPLES,
  initialLanguageCode: String = AsrDefaults.AUTO_DETECT_LANGUAGE_CODE,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AudioTranscribing {

  @Volatile private var forcedLanguageCode: String = initialLanguageCode
  private var bufferedSamples = FloatArray(INITIAL_BUFFER_CAPACITY)
  private var bufferedCount = 0
  private var closed = false

  private val melExtractor = WhisperMelExtractor(nMels = backend.nMels, nFrames = backend.nFrames)
  private val causalMaskBuffer: ByteBuffer = buildCausalMaskBuffer(backend.seqLen)

  override fun setLanguageCode(languageCode: String) {
    forcedLanguageCode = languageCode
  }

  override fun transcribe(audioSamples: FloatArray, endOfStream: Boolean): AudioTranscriberResult {
    if (closed) return emptyResult()
    if (audioSamples.isNotEmpty()) {
      appendSamples(audioSamples)
    }
    if (endOfStream || bufferedCount >= maxSegmentSamples) {
      return finishStream()
    }
    return emptyResult()
  }

  override fun finishStream(): AudioTranscriberResult {
    if (closed || bufferedCount == 0) {
      bufferedCount = 0
      return emptyResult()
    }
    val segmentSamples = bufferedSamples.copyOf(bufferedCount)
    bufferedCount = 0

    if (!LiteRtLmAudioTranscriber.hasVoiceEnergy(segmentSamples)) {
      return emptyResult()
    }

    val melBuffer = melExtractor.extractDirectBuffer(segmentSamples)
    val audioEmbed = backend.encode(melBuffer)
    val outIds = decodeGreedy(audioEmbed)
    val transcript = tokenizer.decode(outIds).trim()
    if (transcript.isEmpty()) {
      return emptyResult()
    }

    val durationMs = (segmentSamples.size.toLong() * 1000L) / sampleRateHz.toLong()
    val segment = AudioTranscriberResult.Segment.create(transcript, true, 0L, durationMs)
    return AudioTranscriberResult.create(listOf(segment), clockMs())
  }

  override fun discardStream(): AudioTranscriberResult? {
    bufferedCount = 0
    return null
  }

  override fun prewarm() {
    bufferedCount = 0
  }

  override fun close() {
    if (closed) return
    closed = true
    bufferedCount = 0
    backend.close()
  }

  private fun decodeGreedy(audioEmbed: ByteBuffer): List<Int> {
    val seqLen = backend.seqLen
    val vocabSize = backend.vocabSize
    val eot = eotTokenId(vocabSize)
    val sot = sotTokenId(vocabSize)
    val (transcribeId, noTimestampsId) =
      if (vocabSize >= LARGE_V3_VOCAB_SIZE) TRANSCRIBE_V3 to NO_TIMESTAMPS_V3
      else TRANSCRIBE_LEGACY to NO_TIMESTAMPS_LEGACY

    val tokens = IntArray(seqLen) { eot }
    val forcedLangId = resolveLanguageTokenId(forcedLanguageCode, vocabSize)
    val langId =
      if (forcedLangId != null) {
        forcedLangId
      } else if (vocabSize > ENGLISH_ONLY_VOCAB_SIZE) {
        tokens[0] = sot
        val langLogits = backend.decodeStep(audioEmbed, tokens, causalMaskBuffer)
        detectBestLanguageToken(langLogits, vocabSize)
      } else {
        null
      }

    val prefix =
      if (langId == null) {
        intArrayOf(sot, noTimestampsId)
      } else {
        intArrayOf(sot, langId, transcribeId, noTimestampsId)
      }
    for (i in prefix.indices) {
      tokens[i] = prefix[i]
    }

    val outIds = ArrayList<Int>(seqLen - prefix.size)
    var pos = prefix.size
    while (pos < seqLen) {
      val logits = backend.decodeStep(audioEmbed, tokens, causalMaskBuffer)
      val rowOffset = (pos - 1) * vocabSize
      val nextId = argmaxSlice(logits, rowOffset, vocabSize)
      if (nextId == eot) break
      tokens[pos] = nextId
      if (nextId < BASE_VOCAB_SIZE) {
        outIds.add(nextId)
      }
      pos++
    }
    return outIds
  }

  private fun appendSamples(chunk: FloatArray) {
    val needed = bufferedCount + chunk.size
    if (needed > bufferedSamples.size) {
      val newCapacity = maxOf(needed, bufferedSamples.size * 2)
      bufferedSamples = bufferedSamples.copyOf(newCapacity)
    }
    chunk.copyInto(bufferedSamples, destinationOffset = bufferedCount)
    bufferedCount = needed
  }

  private fun emptyResult(): AudioTranscriberResult =
    AudioTranscriberResult.create(emptyList(), clockMs())

  companion object {
    internal const val VOCAB_ASSET_PATH = "whisper_vocab_50257.bin.gz"
    internal const val MAX_SEGMENT_SAMPLES = 28 * 16_000
    private const val INITIAL_BUFFER_CAPACITY = 16_000 * 5

    private const val BASE_VOCAB_SIZE = 50_257
    private const val ENGLISH_ONLY_VOCAB_SIZE = 51_864
    private const val LARGE_V3_VOCAB_SIZE = 51_866

    private const val EOT_LEGACY = 50_256
    private const val SOT_LEGACY = 50_257
    private const val EOT_MULTILINGUAL = 50_257
    private const val SOT_MULTILINGUAL = 50_258
    private const val LANG_TOKEN_START = 50_259
    private const val LANG_TOKEN_END_EXCLUSIVE = 50_359 // 100 languages (50259..50358)
    private const val TRANSCRIBE_LEGACY = 50_359
    private const val NO_TIMESTAMPS_LEGACY = 50_363
    private const val TRANSCRIBE_V3 = 50_360
    private const val NO_TIMESTAMPS_V3 = 50_364

    fun open(context: Context, modelFile: File): WhisperTfliteAudioTranscriber {
      val tokenizer = WhisperTokenizer.fromAsset(context, VOCAB_ASSET_PATH)
      val backend = InterpreterWhisperBackend.create(modelFile)
      Log.i(
        TAG,
        "Loaded Whisper TFLite model=${modelFile.name} mels=${backend.nMels} frames=${backend.nFrames} vocab=${backend.vocabSize}",
      )
      return WhisperTfliteAudioTranscriber(backend = backend, tokenizer = tokenizer)
    }

    internal fun eotTokenId(vocabSize: Int): Int =
      if (vocabSize == ENGLISH_ONLY_VOCAB_SIZE) EOT_LEGACY else EOT_MULTILINGUAL

    internal fun sotTokenId(vocabSize: Int): Int =
      if (vocabSize == ENGLISH_ONLY_VOCAB_SIZE) SOT_LEGACY else SOT_MULTILINGUAL

    internal fun detectBestLanguageToken(logits: FloatArray, vocabSize: Int): Int {
      val end = minOf(vocabSize, LANG_TOKEN_END_EXCLUSIVE)
      var bestId = LANG_TOKEN_START
      var bestScore = Float.NEGATIVE_INFINITY
      for (id in LANG_TOKEN_START until end) {
        val score = logits[id]
        if (score > bestScore) {
          bestScore = score
          bestId = id
        }
      }
      return bestId
    }

    internal fun resolveLanguageTokenId(languageCode: String?, vocabSize: Int): Int? {
      if (vocabSize == ENGLISH_ONLY_VOCAB_SIZE) return null
      if (AsrDefaults.isAutoDetectLanguageCode(languageCode)) return null
      val trimmed = languageCode!!.trim()
      val tag = Locale.forLanguageTag(trimmed).language.lowercase(Locale.ROOT)
      val normalized =
        when (tag) {
          "cmn" -> "zh"
          "nb", "nn" -> if (tag == "nn") "nn" else "no"
          "fil" -> "tl"
          "jv" -> "jw"
          "iw" -> "he"
          "in" -> "id"
          else -> tag
        }
      return WHISPER_LANG_TOKENS[normalized]
    }

    internal fun buildCausalMaskBuffer(seqLen: Int): ByteBuffer {
      val buf = ByteBuffer.allocateDirect(seqLen * seqLen * 4).order(ByteOrder.nativeOrder())
      val fb = buf.asFloatBuffer()
      for (row in 0 until seqLen) {
        for (col in 0 until seqLen) {
          fb.put(if (col > row) -1e9f else 0.0f)
        }
      }
      buf.rewind()
      return buf
    }

    private fun argmaxSlice(values: FloatArray, offset: Int, count: Int): Int {
      var bestIdx = 0
      var bestVal = Float.NEGATIVE_INFINITY
      for (i in 0 until count) {
        val v = values[offset + i]
        if (v > bestVal) {
          bestVal = v
          bestIdx = i
        }
      }
      return bestIdx
    }

    internal val WHISPER_LANG_TOKENS: Map<String, Int> =
      mapOf(
        "en" to 50259,
        "zh" to 50260,
        "de" to 50261,
        "es" to 50262,
        "ru" to 50263,
        "ko" to 50264,
        "fr" to 50265,
        "ja" to 50266,
        "pt" to 50267,
        "tr" to 50268,
        "pl" to 50269,
        "ca" to 50270,
        "nl" to 50271,
        "ar" to 50272,
        "sv" to 50273,
        "it" to 50274,
        "id" to 50275,
        "hi" to 50276,
        "fi" to 50277,
        "vi" to 50278,
        "he" to 50279,
        "uk" to 50280,
        "el" to 50281,
        "ms" to 50282,
        "cs" to 50283,
        "ro" to 50284,
        "da" to 50285,
        "hu" to 50286,
        "ta" to 50287,
        "no" to 50288,
        "th" to 50289,
        "ur" to 50290,
        "hr" to 50291,
        "bg" to 50292,
        "lt" to 50293,
        "la" to 50294,
        "mi" to 50295,
        "ml" to 50296,
        "cy" to 50297,
        "sk" to 50298,
        "te" to 50299,
        "fa" to 50300,
        "lv" to 50301,
        "bn" to 50302,
        "sr" to 50303,
        "az" to 50304,
        "sl" to 50305,
        "kn" to 50306,
        "et" to 50307,
        "mk" to 50308,
        "br" to 50309,
        "eu" to 50310,
        "is" to 50311,
        "hy" to 50312,
        "ne" to 50313,
        "mn" to 50314,
        "bs" to 50315,
        "kk" to 50316,
        "sq" to 50317,
        "sw" to 50318,
        "gl" to 50319,
        "mr" to 50320,
        "pa" to 50321,
        "si" to 50322,
        "km" to 50323,
        "sn" to 50324,
        "yo" to 50325,
        "so" to 50326,
        "af" to 50327,
        "oc" to 50328,
        "ka" to 50329,
        "be" to 50330,
        "tg" to 50331,
        "sd" to 50332,
        "gu" to 50333,
        "am" to 50334,
        "yi" to 50335,
        "lo" to 50336,
        "uz" to 50337,
        "fo" to 50338,
        "ht" to 50339,
        "ps" to 50340,
        "tk" to 50341,
        "nn" to 50342,
        "mt" to 50343,
        "sa" to 50344,
        "lb" to 50345,
        "my" to 50346,
        "bo" to 50347,
        "tl" to 50348,
        "mg" to 50349,
        "as" to 50350,
        "tt" to 50351,
        "haw" to 50352,
        "ln" to 50353,
        "ha" to 50354,
        "ba" to 50355,
        "jw" to 50356,
        "su" to 50357,
        "yue" to 50358,
      )
  }
}

/**
 * Decodes Whisper GPT-2 byte-level BPE token IDs (`0..50256`) back into UTF-8 text using the
 * compressed vocabulary asset.
 */
internal class WhisperTokenizer(private val vocabTokens: Array<String>) {
  fun decode(tokenIds: List<Int>): String {
    if (tokenIds.isEmpty()) return ""
    val byteList = ArrayList<Byte>(tokenIds.size * 4)
    for (id in tokenIds) {
      if (id !in vocabTokens.indices) continue
      val piece = vocabTokens[id]
      for (i in piece.indices) {
        val b = UNICODE_TO_BYTE[piece[i]]
        if (b != null) {
          byteList.add(b)
        } else {
          for (ub in piece[i].toString().toByteArray(Charsets.UTF_8)) {
            byteList.add(ub)
          }
        }
      }
    }
    return ByteArray(byteList.size) { byteList[it] }.toString(Charsets.UTF_8)
  }

  companion object {
    private const val EXPECTED_BASE_VOCAB_SIZE = 50_257

    private val UNICODE_TO_BYTE: Map<Char, Byte> = buildMap {
      val directBytes = buildList {
        for (b in '!'.code..'~'.code) add(b)
        for (b in 0xA1..0xAC) add(b)
        for (b in 0xAE..0xFF) add(b)
      }
      val directSet = directBytes.toHashSet()
      for (b in directBytes) {
        put(b.toChar(), b.toByte())
      }
      var extraCode = 256
      for (b in 0..255) {
        if (b !in directSet) {
          put(extraCode.toChar(), b.toByte())
          extraCode++
        }
      }
    }

    fun fromAsset(context: Context, assetPath: String): WhisperTokenizer {
      // Android's AAPT2 unpacks .gz assets and strips the ".gz" suffix inside the APK.
      val candidates =
        listOfNotNull(
          assetPath.removeSuffix(".gz").takeIf { it != assetPath },
          assetPath,
        )
      var lastNotFound: FileNotFoundException? = null
      for (candidate in candidates) {
        try {
          context.assets.open(candidate).use { stream ->
            return fromGzipStream(stream)
          }
        } catch (e: FileNotFoundException) {
          lastNotFound = e
        }
      }
      throw lastNotFound ?: FileNotFoundException(assetPath)
    }

    fun fromGzipStream(inputStream: InputStream): WhisperTokenizer {
      val pb = PushbackInputStream(inputStream, 2)
      val header = ByteArray(2)
      val read = pb.read(header)
      if (read > 0) {
        pb.unread(header, 0, read)
      }
      val isGzip = read == 2 && (header[0].toInt() and 0xFF) == 0x1F && (header[1].toInt() and 0xFF) == 0x8B
      val payloadStream: InputStream = if (isGzip) GZIPInputStream(pb) else pb
      payloadStream.use { stream ->
        val dis = DataInputStream(stream)
        val tokens = ArrayList<String>(EXPECTED_BASE_VOCAB_SIZE)
        for (i in 0 until EXPECTED_BASE_VOCAB_SIZE) {
          val b0 = dis.readUnsignedByte()
          val b1 = dis.readUnsignedByte()
          val len = b0 or (b1 shl 8)
          val bytes = ByteArray(len)
          dis.readFully(bytes)
          tokens.add(bytes.toString(Charsets.UTF_8))
        }
        return WhisperTokenizer(tokens.toTypedArray())
      }
    }
  }
}

/** Computes Whisper Slaney log-mel spectrograms (`[1, nMels, nFrames]`) matching HF / TFLite exports. */
internal class WhisperMelExtractor(val nMels: Int = 128, val nFrames: Int = 3_000) {
  private val nFreqs = N_FFT / 2 + 1 // 201
  private val filterbank = buildSlaneyMelFilterbank(nMels)
  private val hannWindow =
    DoubleArray(N_FFT) { n -> 0.5 * (1.0 - cos(2.0 * PI * n.toDouble() / N_FFT.toDouble())) }
  private val cosTable =
    Array(nFreqs) { k ->
      DoubleArray(N_FFT) { n -> cos(2.0 * PI * k.toDouble() * n.toDouble() / N_FFT.toDouble()) }
    }
  private val sinTable =
    Array(nFreqs) { k ->
      DoubleArray(N_FFT) { n -> -sin(2.0 * PI * k.toDouble() * n.toDouble() / N_FFT.toDouble()) }
    }

  private val directBuffer: ByteBuffer =
    ByteBuffer.allocateDirect(nMels * nFrames * 4).order(ByteOrder.nativeOrder())
  private val melScratch = FloatArray(nMels * nFrames)
  private val powerFrame = FloatArray(nFreqs)
  private val windowedFrame = DoubleArray(N_FFT)

  fun extractDirectBuffer(pcm: FloatArray): ByteBuffer {
    val floats = extractFloatArray(pcm)
    directBuffer.clear()
    directBuffer.asFloatBuffer().put(floats)
    directBuffer.rewind()
    return directBuffer
  }

  fun extractFloatArray(pcm: FloatArray): FloatArray {
    val targetSamples = nFrames * HOP_LENGTH
    val clippedCount = minOf(pcm.size, targetSamples)
    val padRadius = N_FFT / 2 // 200
    val paddedLen = targetSamples + N_FFT

    // Sample helper implementing np.pad(pcm_padded_to_target, (200, 200), mode="reflect").
    fun paddedSample(idx: Int): Double {
      val reflected =
        when {
          idx < padRadius -> padRadius - idx
          idx >= padRadius + targetSamples -> {
            val over = idx - (padRadius + targetSamples - 1)
            targetSamples - 1 - over
          }
          else -> idx - padRadius
        }
      return if (reflected in 0 until clippedCount) pcm[reflected].toDouble() else 0.0
    }

    // Active frames stop once every sample in [frameStart .. frameStart + N_FFT) is beyond active signal.
    val activeFrameLimit =
      if (clippedCount == 0) 0
      else minOf(nFrames, ((padRadius + clippedCount + N_FFT) / HOP_LENGTH) + 1)

    var maxLog = -10.0f
    val silenceLog = -10.0f

    for (frameIdx in 0 until activeFrameLimit) {
      val base = frameIdx * HOP_LENGTH
      if (base + N_FFT > paddedLen) break
      for (n in 0 until N_FFT) {
        windowedFrame[n] = paddedSample(base + n) * hannWindow[n]
      }
      for (k in 0 until nFreqs) {
        val cRow = cosTable[k]
        val sRow = sinTable[k]
        var re = 0.0
        var im = 0.0
        for (n in 0 until N_FFT) {
          val x = windowedFrame[n]
          re += x * cRow[n]
          im += x * sRow[n]
        }
        powerFrame[k] = (re * re + im * im).toFloat()
      }
      for (m in 0 until nMels) {
        val fbRow = filterbank[m]
        var sum = 0.0f
        for (k in 0 until nFreqs) {
          sum += fbRow[k] * powerFrame[k]
        }
        val clamped = if (sum > 1e-10f) sum else 1e-10f
        val logVal = log10(clamped.toDouble()).toFloat()
        melScratch[m * nFrames + frameIdx] = logVal
        if (logVal > maxLog) maxLog = logVal
      }
    }

    for (m in 0 until nMels) {
      val rowOffset = m * nFrames
      for (frameIdx in activeFrameLimit until nFrames) {
        melScratch[rowOffset + frameIdx] = silenceLog
      }
    }

    val minFloor = maxLog - 8.0f
    for (i in melScratch.indices) {
      val v = maxOf(melScratch[i], minFloor)
      melScratch[i] = (v + 4.0f) / 4.0f
    }
    return melScratch
  }

  companion object {
    private const val SAMPLE_RATE_HZ = 16_000
    private const val N_FFT = 400
    private const val HOP_LENGTH = 160

    internal fun hzToMelSlaney(freqHz: Double): Double {
      val fSp = 200.0 / 3.0
      val minLogHz = 1000.0
      val minLogMel = minLogHz / fSp
      val logStep = ln(6.4) / 27.0
      return if (freqHz >= minLogHz) {
        minLogMel + ln(maxOf(freqHz, 1e-10) / minLogHz) / logStep
      } else {
        freqHz / fSp
      }
    }

    internal fun melToHzSlaney(mel: Double): Double {
      val fSp = 200.0 / 3.0
      val minLogHz = 1000.0
      val minLogMel = minLogHz / fSp
      val logStep = ln(6.4) / 27.0
      return if (mel >= minLogMel) {
        minLogHz * exp(logStep * (mel - minLogMel))
      } else {
        mel * fSp
      }
    }

    internal fun buildSlaneyMelFilterbank(nMels: Int): Array<FloatArray> {
      val nFreqs = N_FFT / 2 + 1
      val fftFreqs = DoubleArray(nFreqs) { i -> (SAMPLE_RATE_HZ / 2.0) * i / (nFreqs - 1) }
      val melMin = hzToMelSlaney(0.0)
      val melMax = hzToMelSlaney(SAMPLE_RATE_HZ / 2.0)
      val hzPts =
        DoubleArray(nMels + 2) { i ->
          val m = melMin + (melMax - melMin) * i / (nMels + 1)
          melToHzSlaney(m)
        }
      return Array(nMels) { m ->
        val lower = hzPts[m]
        val center = hzPts[m + 1]
        val upper = hzPts[m + 2]
        val enorm = 2.0 / (upper - lower)
        val cMinusL = maxOf(center - lower, 1e-10)
        val uMinusC = maxOf(upper - center, 1e-10)
        FloatArray(nFreqs) { k ->
          val f = fftFreqs[k]
          val left = (f - lower) / cMinusL
          val right = (upper - f) / uMinusC
          val tri = maxOf(0.0, minOf(left, right))
          (tri * enorm).toFloat()
        }
      }
    }
  }
}
