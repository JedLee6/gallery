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

package com.google.ai.edge.gallery.services.tts.chatterbox

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.google.ai.edge.gallery.services.tts.TtsWavReader
import com.google.ai.edge.gallery.services.tts.ming.MingHostMath
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.ShortBuffer
import java.util.concurrent.CancellationException
import kotlin.math.abs

/**
 * ONNX Runtime engine for `onnx-community/chatterbox-multilingual-ONNX` (`speech_encoder.onnx` +
 * `embed_tokens.onnx` + `language_model_q4.onnx` + `conditional_decoder.onnx`), synthesizing
 * 24 kHz mono float samples across 23 languages.
 */
internal class ChatterboxCoreEngine(private val dir: File) : Closeable {
  private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
  private val speechEncoder: OrtSession
  private val embedTokens: OrtSession
  private val languageModel: OrtSession
  private val conditionalDecoder: OrtSession

  val tokenizer: ChatterboxTextTokenizer = ChatterboxTextTokenizer.load(dir)

  private val embedWantsPositionIds: Boolean
  private val embedWantsExaggeration: Boolean
  private val lmWantsPositionIds: Boolean
  private val pastNames: List<String>
  private val presentNames: List<String>
  private val kvHeads: Int
  private val kvHeadDim: Int
  private val kvIsFp16: Boolean

  private class RefConditioning(
    val condEmb: FloatArray,
    val condEmbShape: LongArray,
    val promptToken: LongArray,
    val refXVector: FloatArray,
    val refXVectorShape: LongArray,
    val promptFeat: FloatArray,
    val promptFeatShape: LongArray,
  )

  private class KvBuffer(val data: Any, val shape: LongArray, val isFp16: Boolean)

  private var cachedRef: RefConditioning? = null

  init {
    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    val opts =
      OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(threads)
      }
    var se: OrtSession? = null
    var et: OrtSession? = null
    var lm: OrtSession? = null
    var cd: OrtSession? = null
    try {
      se = env.createSession(File(dir, SPEECH_ENCODER).absolutePath, opts)
      et = env.createSession(File(dir, EMBED_TOKENS).absolutePath, opts)
      lm = env.createSession(File(dir, LANGUAGE_MODEL).absolutePath, opts)
      cd = env.createSession(File(dir, CONDITIONAL_DECODER).absolutePath, opts)
      speechEncoder = se
      embedTokens = et
      languageModel = lm
      conditionalDecoder = cd

      embedWantsPositionIds = "position_ids" in embedTokens.inputNames
      embedWantsExaggeration = "exaggeration" in embedTokens.inputNames
      lmWantsPositionIds = "position_ids" in languageModel.inputNames

      pastNames = languageModel.inputNames.filter { it.startsWith("past_key_values.") }
      presentNames = languageModel.outputNames.filter { it.startsWith("present.") }
      require(pastNames.isNotEmpty() && pastNames.size == presentNames.size) {
        "Invalid Chatterbox KV cache metadata: past=${pastNames.size} present=${presentNames.size}"
      }
      val firstKvInfo = languageModel.inputInfo[pastNames.first()]?.info as? TensorInfo
        ?: error("Chatterbox KV input is not a tensor")
      val shape = firstKvInfo.shape
      kvHeads = shape.getOrElse(1) { 16L }.toInt().coerceAtLeast(1)
      kvHeadDim = shape.getOrElse(3) { 64L }.toInt().coerceAtLeast(1)
      kvIsFp16 = firstKvInfo.type == OnnxJavaType.FLOAT16
    } catch (t: Throwable) {
      runCatching { se?.close() }
      runCatching { et?.close() }
      runCatching { lm?.close() }
      runCatching { cd?.close() }
      throw t
    } finally {
      runCatching { opts.close() }
    }
  }

  private fun ensureRefConditioning(): RefConditioning {
    cachedRef?.let { return it }
    val audio = TtsWavReader.readMonoFloat(File(dir, "default_voice.wav"), SAMPLE_RATE_HZ)
    val capped = if (audio.size > MAX_REF_SAMPLES) audio.copyOf(MAX_REF_SAMPLES) else audio
    attenuateHotReference(capped)
    createFloatTensorForInput(speechEncoder, "audio_values", capped, longArrayOf(1L, capped.size.toLong()))
      .use { avT ->
        speechEncoder.run(mapOf("audio_values" to avT)).use { seOut ->
          val condTensor = getNamedOrIndex(seOut, "audio_features", 0)
          val promptTokTensor = getNamedOrIndex(seOut, "audio_tokens", 1)
          val xVecTensor = getNamedOrIndex(seOut, "speaker_embeddings", 2)
          val featTensor = getNamedOrIndex(seOut, "speaker_features", 3)
          return RefConditioning(
            condEmb = condTensor.toFloatArray(),
            condEmbShape = condTensor.info.shape,
            promptToken = promptTokTensor.toLongArray(),
            refXVector = xVecTensor.toFloatArray(),
            refXVectorShape = xVecTensor.info.shape,
            promptFeat = featTensor.toFloatArray(),
            promptFeatShape = featTensor.info.shape,
          ).also { cachedRef = it }
        }
      }
  }

  fun synthesize(
    text: String,
    languageCode: String?,
    cancelled: () -> Boolean,
    exaggeration: Float = DEFAULT_EXAGGERATION,
  ): FloatArray {
    val prompt = tokenizer.encodePrompt(text, languageCode) ?: return FloatArray(0)
    val ref = ensureRefConditioning()
    if (cancelled()) throw CancellationException("Chatterbox TTS cancelled")

    val (textEmb, textEmbShape) = runEmbed(prompt.inputIds, prompt.positionIds, exaggeration)
    val hidden = textEmbShape.last().toInt()
    val condLen = ref.condEmbShape[1].toInt()
    val textLen = textEmbShape[1].toInt()
    var seqLen = condLen + textLen

    var inputsEmb = FloatArray(seqLen * hidden)
    ref.condEmb.copyInto(inputsEmb, 0)
    textEmb.copyInto(inputsEmb, condLen * hidden)
    var inputsEmbShape = longArrayOf(1L, seqLen.toLong(), hidden.toLong())

    val kvMap = LinkedHashMap<String, KvBuffer>(pastNames.size)
    val emptyKvShape = longArrayOf(1L, kvHeads.toLong(), 0L, kvHeadDim.toLong())
    for (name in pastNames) {
      kvMap[name] =
        KvBuffer(if (kvIsFp16) ShortArray(0) else FloatArray(0), emptyKvShape, kvIsFp16)
    }

    val attnMask = ArrayList<Long>(seqLen + MAX_NEW_TOKENS).apply { repeat(seqLen) { add(1L) } }
    var lmPos = LongArray(seqLen) { it.toLong() }
    val generated = ArrayList<Long>(64).apply { add(ChatterboxTextTokenizer.START_SPEECH_TOKEN) }

    for (step in 0 until MAX_NEW_TOKENS) {
      if (cancelled()) throw CancellationException("Chatterbox TTS cancelled")
      val toClose = ArrayList<OnnxTensor>(4 + pastNames.size)
      try {
        val inputsMap = LinkedHashMap<String, OnnxTensor>(4 + pastNames.size)
        val embT = createFloatTensorForInput(languageModel, "inputs_embeds", inputsEmb, inputsEmbShape)
        toClose.add(embT)
        inputsMap["inputs_embeds"] = embT

        val maskArr = LongArray(attnMask.size) { attnMask[it] }
        val maskT = OnnxTensor.createTensor(env, LongBuffer.wrap(maskArr), longArrayOf(1L, maskArr.size.toLong()))
        toClose.add(maskT)
        inputsMap["attention_mask"] = maskT

        if (lmWantsPositionIds) {
          val posT = OnnxTensor.createTensor(env, LongBuffer.wrap(lmPos), longArrayOf(1L, lmPos.size.toLong()))
          toClose.add(posT)
          inputsMap["position_ids"] = posT
        }

        for (name in pastNames) {
          val buf = kvMap.getValue(name)
          val kvT =
            if (buf.isFp16) {
              val shorts = buf.data as ShortArray
              val bb = ByteBuffer.allocateDirect(shorts.size * 2).order(ByteOrder.nativeOrder())
              bb.asShortBuffer().put(shorts)
              bb.rewind()
              OnnxTensor.createTensor(env, bb.asShortBuffer(), buf.shape, OnnxJavaType.FLOAT16)
            } else {
              OnnxTensor.createTensor(env, FloatBuffer.wrap(buf.data as FloatArray), buf.shape)
            }
          toClose.add(kvT)
          inputsMap[name] = kvT
        }

        var nextToken: Long
        languageModel.run(inputsMap).use { out ->
          val logitsT = getNamedOrIndex(out, "logits", 0)
          val lShape = logitsT.info.shape
          val seq = lShape[1].toInt()
          val vocab = lShape[2].toInt()
          val logitsAll = logitsT.toFloatArray()
          val lastOff = (seq - 1) * vocab
          val scores = logitsAll.copyOfRange(lastOff, lastOff + vocab)

          // Repetition penalty over running generated speech tokens
          val seen = HashSet<Long>(generated.size)
          for (tok in generated) {
            if (tok in 0 until vocab && seen.add(tok)) {
              val idx = tok.toInt()
              val v = scores[idx]
              scores[idx] = if (v < 0f) v * REPETITION_PENALTY else v / REPETITION_PENALTY
            }
          }

          var bestIdx = 0
          var bestVal = Float.NEGATIVE_INFINITY
          for (vIdx in scores.indices) {
            if (scores[vIdx] > bestVal) {
              bestVal = scores[vIdx]
              bestIdx = vIdx
            }
          }
          nextToken = bestIdx.toLong()
          generated.add(nextToken)

          if (nextToken != ChatterboxTextTokenizer.STOP_SPEECH_TOKEN) {
            val dropped = detectLoopCycleDrop(generated)
            if (dropped > 0) {
              repeat(dropped) { generated.removeAt(generated.lastIndex) }
              generated.add(ChatterboxTextTokenizer.STOP_SPEECH_TOKEN)
              nextToken = ChatterboxTextTokenizer.STOP_SPEECH_TOKEN
            } else {
              for (pIdx in presentNames.indices) {
                val presTensor = out[presentNames[pIdx]].get() as OnnxTensor
                val presShape = presTensor.info.shape
                val data: Any =
                  if (kvIsFp16) presTensor.toShortArray() else presTensor.toFloatArray()
                kvMap[pastNames[pIdx]] = KvBuffer(data, presShape, kvIsFp16)
              }
            }
          }
        }

        if (nextToken == ChatterboxTextTokenizer.STOP_SPEECH_TOKEN) break

        val (nextEmb, nextShape) =
          runEmbed(longArrayOf(nextToken), longArrayOf((step + 1).toLong()), exaggeration)
        inputsEmb = nextEmb
        inputsEmbShape = nextShape
        seqLen += 1
        attnMask.add(1L)
        lmPos = longArrayOf((lmPos.lastOrNull() ?: 0L) + 1L)
      } finally {
        for (t in toClose) runCatching { t.close() }
      }
    }

    val genCount = (generated.size - 2).coerceAtLeast(0)
    val speechTokens = LongArray(ref.promptToken.size + genCount)
    ref.promptToken.copyInto(speechTokens, 0)
    for (i in 0 until genCount) {
      speechTokens[ref.promptToken.size + i] = generated[i + 1]
    }
    if (speechTokens.isEmpty()) return FloatArray(0)

    if (cancelled()) throw CancellationException("Chatterbox TTS cancelled")
    OnnxTensor.createTensor(
      env,
      LongBuffer.wrap(speechTokens),
      longArrayOf(1L, speechTokens.size.toLong()),
    ).use { stT ->
      createFloatTensorForInput(conditionalDecoder, "speaker_embeddings", ref.refXVector, ref.refXVectorShape)
        .use { spkT ->
          createFloatTensorForInput(conditionalDecoder, "speaker_features", ref.promptFeat, ref.promptFeatShape)
            .use { featT ->
              conditionalDecoder.run(
                mapOf(
                  "speech_tokens" to stT,
                  "speaker_embeddings" to spkT,
                  "speaker_features" to featT,
                )
              ).use { decOut ->
                val wav = getNamedOrIndex(decOut, "waveform", 0).toFloatArray()
                val peak = wav.fold(0f) { acc, v -> maxOf(acc, abs(v)) }
                if (peak > 1f) {
                  val gain = 0.99f / peak
                  for (i in wav.indices) wav[i] *= gain
                }
                return wav
              }
            }
        }
    }
  }

  private fun runEmbed(
    ids: LongArray,
    pos: LongArray,
    exaggeration: Float,
  ): Pair<FloatArray, LongArray> {
    val toClose = ArrayList<OnnxTensor>(3)
    try {
      val map = LinkedHashMap<String, OnnxTensor>(3)
      val idT = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1L, ids.size.toLong()))
      toClose.add(idT)
      map["input_ids"] = idT
      if (embedWantsPositionIds) {
        val posT = OnnxTensor.createTensor(env, LongBuffer.wrap(pos), longArrayOf(1L, pos.size.toLong()))
        toClose.add(posT)
        map["position_ids"] = posT
      }
      if (embedWantsExaggeration) {
        val exT =
          createFloatTensorForInput(embedTokens, "exaggeration", floatArrayOf(exaggeration), longArrayOf(1L))
        toClose.add(exT)
        map["exaggeration"] = exT
      }
      embedTokens.run(map).use { out ->
        val t = getNamedOrIndex(out, "inputs_embeds", 0)
        return t.toFloatArray() to t.info.shape
      }
    } finally {
      for (t in toClose) runCatching { t.close() }
    }
  }

  private fun createFloatTensorForInput(
    session: OrtSession,
    name: String,
    data: FloatArray,
    shape: LongArray,
  ): OnnxTensor {
    val info = session.inputInfo[name]?.info as? TensorInfo
    if (info?.type == OnnxJavaType.FLOAT16) {
      val shorts = ShortArray(data.size) { floatToHalf(data[it]) }
      val bb = ByteBuffer.allocateDirect(shorts.size * 2).order(ByteOrder.nativeOrder())
      val sb = bb.asShortBuffer().put(shorts)
      sb.rewind()
      return OnnxTensor.createTensor(env, sb, shape, OnnxJavaType.FLOAT16)
    }
    return OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)
  }

  private fun getNamedOrIndex(res: OrtSession.Result, name: String, index: Int): OnnxTensor {
    val opt = res[name]
    return if (opt.isPresent) opt.get() as OnnxTensor else res.get(index) as OnnxTensor
  }

  private fun OnnxTensor.toFloatArray(): FloatArray {
    if (info.type == OnnxJavaType.FLOAT16) {
      val dup = shortBuffer.duplicate()
      dup.rewind()
      return FloatArray(dup.remaining()) { MingHostMath.halfToFloat(dup.get().toInt() and 0xFFFF) }
    }
    val dup = floatBuffer.duplicate()
    dup.rewind()
    return FloatArray(dup.remaining()).also { dup.get(it) }
  }

  private fun OnnxTensor.toLongArray(): LongArray {
    val dup = longBuffer.duplicate()
    dup.rewind()
    return LongArray(dup.remaining()).also { dup.get(it) }
  }

  private fun OnnxTensor.toShortArray(): ShortArray {
    val dup = shortBuffer.duplicate()
    dup.rewind()
    return ShortArray(dup.remaining()).also { dup.get(it) }
  }

  override fun close() {
    runCatching { speechEncoder.close() }
    runCatching { embedTokens.close() }
    runCatching { languageModel.close() }
    runCatching { conditionalDecoder.close() }
  }

  companion object {
    const val SAMPLE_RATE_HZ = 24_000
    private const val MAX_REF_SAMPLES = 15 * SAMPLE_RATE_HZ
    private const val MAX_NEW_TOKENS = 256
    private const val REPETITION_PENALTY = 1.2f
    private const val DEFAULT_EXAGGERATION = 0.5f

    const val SPEECH_ENCODER = "speech_encoder.onnx"
    const val EMBED_TOKENS = "embed_tokens.onnx"
    const val LANGUAGE_MODEL = "language_model_q4.onnx"
    const val CONDITIONAL_DECODER = "conditional_decoder.onnx"

    val REQUIRED_FILES: List<String> =
      listOf(
        "language_model_q4.onnx_data",
        SPEECH_ENCODER,
        "speech_encoder.onnx_data",
        EMBED_TOKENS,
        "embed_tokens.onnx_data",
        CONDITIONAL_DECODER,
        "conditional_decoder.onnx_data",
        "tokenizer.json",
        "Cangjie5_TC.json",
        "default_voice.wav",
      )

    internal fun attenuateHotReference(audio: FloatArray) {
      var peak = 0f
      for (v in audio) peak = maxOf(peak, abs(v))
      if (peak > 0.5f) {
        val gain = 0.30f / peak
        for (i in audio.indices) audio[i] *= gain
      }
    }

    internal fun detectLoopCycleDrop(generatedWithStart: List<Long>): Int {
      val len = generatedWithStart.size - 1
      if (len < 32) return 0
      for (period in 1..64) {
        val minCycles = maxOf(2, (32 + period - 1) / period)
        val span = period * minCycles
        if (len < span) continue
        val start = generatedWithStart.size - span
        val budget = period / 8
        var allMatch = true
        for (c in 1 until minCycles) {
          var diffs = 0
          val copyStart = start + c * period
          for (j in 0 until period) {
            if (generatedWithStart[copyStart + j] != generatedWithStart[start + j]) {
              diffs++
              if (diffs > budget) {
                allMatch = false
                break
              }
            }
          }
          if (!allMatch) break
        }
        if (allMatch) return span - period
      }
      return 0
    }

    internal fun floatToHalf(value: Float): Short {
      val fbits = java.lang.Float.floatToIntBits(value)
      val sign = (fbits ushr 16) and 0x8000
      var `val` = (fbits and 0x7FFFFFFF) + 0x1000
      if (`val` >= 0x47800000) {
        if ((fbits and 0x7FFFFFFF) >= 0x47800000) {
          return if (`val` < 0x7F800000) (sign or 0x7C00).toShort()
          else (sign or 0x7C00 or ((fbits and 0x007FFFFF) ushr 13)).toShort()
        }
        return (sign or 0x7BFF).toShort()
      }
      if (`val` >= 0x38800000) return (sign or (`val` - 0x38000000 ushr 13)).toShort()
      if (`val` < 0x33000000) return sign.toShort()
      `val` = (fbits and 0x7FFFFFFF) ushr 23
      return (sign or
          ((((fbits and 0x007FFFFF) or 0x00800000) + (0x00800000 ushr (`val` - 102))) ushr
            (126 - `val`)))
        .toShort()
    }
  }
}
