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

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.util.Log
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrWordTimestamp
import com.google.ai.edge.gallery.services.asr.SpeechProcessorAsrService
import com.google.ai.edge.gallery.services.asr.TimedSubwordToken
import com.google.ai.edge.gallery.services.asr.TokenWordTimestampBuilder
import com.google.gson.JsonParser
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.min

private const val TAG = "AGNemoTdtOnnxAsr"

internal class TdtEmittedToken(
  val tokenId: Int,
  val startFrame: Int,
  val endFrame: Int,
)

internal class TdtEncodedFrames(
  /** Encoded frames flattened in `[time, encDim]` row-major order. */
  val frames: FloatArray,
  val numFrames: Int,
  val encDim: Int,
)

internal class TdtJoinerStepResult(
  val logits: FloatArray,
  val nextStates: Pair<FloatArray, FloatArray>?,
)

internal interface NemoTdtOnnxBackend : AutoCloseable {
  val stateDim: Int
  val stateLayers: Int
  val usesSeparateJoiner: Boolean

  fun encode(features: NemoMelFeatures): TdtEncodedFrames

  /** Runs prediction network (`targets = [tokenId]`, `states`) -> `(decEmbedding, nextStates)`. */
  fun runDecoder(
    tokenId: Int,
    states: Pair<FloatArray, FloatArray>,
  ): Pair<FloatArray, Pair<FloatArray, FloatArray>>

  /** Runs 3-graph `joiner(encFrame, decEmbedding)` -> `logits`. */
  fun runJoiner(encFrame: FloatArray, decEmbedding: FloatArray): FloatArray

  /** Runs 2-graph `decoder_joint(encFrame, tokenId, states)` -> `(logits, nextStates)`. */
  fun runDecoderJoint(
    encFrame: FloatArray,
    tokenId: Int,
    states: Pair<FloatArray, FloatArray>,
  ): TdtJoinerStepResult
}

/**
 * ORT backend supporting both 3-graph `sherpa-onnx` NeMo TDT exports (`encoder` + `decoder` +
 * `joiner`, e.g. `parakeet-tdt-0.6b-ultra-int8`) and 2-graph `onnx-asr` NeMo TDT exports (`encoder`
 * + fused `decoder_joint`, e.g. `parakeet-primeline-onnx`).
 */
private class OrtNemoTdtBackend(
  private val env: OrtEnvironment,
  private val encoder: OrtSession,
  private val decoder: OrtSession,
  private val joiner: OrtSession?,
) : NemoTdtOnnxBackend {

  override val usesSeparateJoiner: Boolean = joiner != null

  private val encAudioName: String
  private val encLenName: String?
  private val encLenType: OnnxJavaType
  private val encOutName: String
  private val encOutLenName: String

  private val decTargetsName: String
  private val decTargetLenName: String
  private val decState1InName: String
  private val decState2InName: String
  private val decEncOutInName: String?
  private val decTargetsType: OnnxJavaType
  private val decTargetLenType: OnnxJavaType

  private val decOutName: String
  private val decState1OutName: String
  private val decState2OutName: String

  private val joinEncName: String?
  private val joinDecName: String?
  private val joinOutName: String?

  override val stateLayers: Int
  override val stateDim: Int

  init {
    val encInputs = encoder.inputNames.toList()
    encAudioName =
      encInputs.firstOrNull { (OnnxAsrRuntime.tensorInfo(encoder, it)?.shape?.size ?: 0) == 3 }
        ?: encInputs.first()
    encLenName = encInputs.firstOrNull { it != encAudioName }
    encLenType =
      encLenName?.let { OnnxAsrRuntime.tensorInfo(encoder, it)?.type } ?: OnnxJavaType.INT64

    val encOutputs = encoder.outputNames.toList()
    encOutName = encOutputs.firstOrNull { it.contains("out") } ?: encOutputs[0]
    encOutLenName = encOutputs.firstOrNull { it != encOutName } ?: encOutputs[1]

    val decInputs = decoder.inputNames.toList()
    decEncOutInName =
      if (joiner == null) {
        decInputs.firstOrNull { it.contains("enc") }
          ?: decInputs.firstOrNull {
            (OnnxAsrRuntime.tensorInfo(decoder, it)?.shape?.size ?: 0) == 3 &&
              !it.contains("state")
          }
      } else {
        null
      }
    decTargetsName = decInputs.firstOrNull { it.contains("target") && !it.contains("len") }
      ?: decInputs.first { it != decEncOutInName }
    decTargetLenName = decInputs.firstOrNull { it.contains("len") }
      ?: decInputs.first { it != decEncOutInName && it != decTargetsName }

    val stateInputs =
      decInputs.filter {
        it != decEncOutInName && it != decTargetsName && it != decTargetLenName
      }
    require(stateInputs.size >= 2) {
      "Expected 2 decoder LSTM state inputs, found: $decInputs"
    }
    decState1InName = stateInputs[0]
    decState2InName = stateInputs[1]

    decTargetsType = OnnxAsrRuntime.tensorInfo(decoder, decTargetsName)?.type ?: OnnxJavaType.INT32
    decTargetLenType =
      OnnxAsrRuntime.tensorInfo(decoder, decTargetLenName)?.type ?: OnnxJavaType.INT32

    val stateShape =
      requireNotNull(OnnxAsrRuntime.tensorInfo(decoder, decState1InName)) {
        "Missing TensorInfo for $decState1InName"
      }.shape
    require(stateShape.size == 3) {
      "Expected 3D LSTM state tensor, got ${stateShape.contentToString()}"
    }
    stateLayers = stateShape[0].toInt()
    stateDim = stateShape[2].toInt()

    val decOutputs = decoder.outputNames.toList()
    decOutName = decOutputs.firstOrNull { it.contains("out") && !it.contains("state") && !it.contains("len") }
      ?: decOutputs.first()
    val stateOutputs =
      decOutputs.filter { it != decOutName && !it.contains("len") }
    require(stateOutputs.size >= 2) {
      "Expected 2 decoder LSTM state outputs, found: $decOutputs"
    }
    decState1OutName = stateOutputs[0]
    decState2OutName = stateOutputs[1]

    if (joiner != null) {
      val joinInputs = joiner.inputNames.toList()
      joinEncName = joinInputs.firstOrNull { it.contains("enc") } ?: joinInputs[0]
      joinDecName = joinInputs.firstOrNull { it != joinEncName } ?: joinInputs[1]
      joinOutName = joiner.outputNames.first()
    } else {
      joinEncName = null
      joinDecName = null
      joinOutName = null
    }
  }

  override fun encode(features: NemoMelFeatures): TdtEncodedFrames {
    val melShape = longArrayOf(1L, features.nMels.toLong(), features.numFrames.toLong())
    OnnxTensor.createTensor(env, FloatBuffer.wrap(features.data), melShape).use { melTensor ->
      val lenTensor =
        encLenName?.let {
          OnnxAsrRuntime.createIntTensor(
            env,
            longArrayOf(features.validFrames.toLong()),
            longArrayOf(1L),
            encLenType,
          )
        }
      try {
        val inputs =
          if (encLenName != null && lenTensor != null) {
            mapOf(encAudioName to melTensor, encLenName to lenTensor)
          } else {
            mapOf(encAudioName to melTensor)
          }
        encoder.run(inputs).use { out ->
          val encTensor = out.get(encOutName).get() as OnnxTensor
          val encShape = (encTensor.info as TensorInfo).shape
          val lenTensorOut = out.get(encOutLenName).get() as OnnxTensor
          val encLengths = OnnxAsrRuntime.readInt64Array(lenTensorOut)
          val rawOut = OnnxAsrRuntime.readFloatArray(encTensor)

          // NeMo Conformer encoders output [1, encDim, totalTime]. Transpose to [time, encDim].
          val encDim = encShape[1].toInt()
          val totalTime = encShape[2].toInt()
          val validTime = encLengths[0].toInt().coerceIn(0, totalTime)
          val transposed = FloatArray(validTime * encDim)
          for (t in 0 until validTime) {
            val dstOffset = t * encDim
            for (c in 0 until encDim) {
              transposed[dstOffset + c] = rawOut[c * totalTime + t]
            }
          }
          return TdtEncodedFrames(frames = transposed, numFrames = validTime, encDim = encDim)
        }
      } finally {
        runCatching { lenTensor?.close() }
      }
    }
  }

  override fun runDecoder(
    tokenId: Int,
    states: Pair<FloatArray, FloatArray>,
  ): Pair<FloatArray, Pair<FloatArray, FloatArray>> {
    val stateShape = longArrayOf(stateLayers.toLong(), 1L, stateDim.toLong())
    OnnxAsrRuntime.createIntTensor(
      env,
      longArrayOf(tokenId.toLong()),
      longArrayOf(1L, 1L),
      decTargetsType,
    ).use { targetsTensor ->
      OnnxAsrRuntime.createIntTensor(
        env,
        longArrayOf(1L),
        longArrayOf(1L),
        decTargetLenType,
      ).use { lenTensor ->
        OnnxTensor.createTensor(env, FloatBuffer.wrap(states.first), stateShape).use { s1 ->
          OnnxTensor.createTensor(env, FloatBuffer.wrap(states.second), stateShape).use { s2 ->
            decoder
              .run(
                mapOf(
                  decTargetsName to targetsTensor,
                  decTargetLenName to lenTensor,
                  decState1InName to s1,
                  decState2InName to s2,
                )
              )
              .use { out ->
                val decOut = OnnxAsrRuntime.readFloatArray(out.get(decOutName).get() as OnnxTensor)
                val next1 =
                  OnnxAsrRuntime.readFloatArray(out.get(decState1OutName).get() as OnnxTensor)
                val next2 =
                  OnnxAsrRuntime.readFloatArray(out.get(decState2OutName).get() as OnnxTensor)
                return decOut to (next1 to next2)
              }
          }
        }
      }
    }
  }

  override fun runJoiner(encFrame: FloatArray, decEmbedding: FloatArray): FloatArray {
    val activeJoiner = requireNotNull(joiner) { "Joiner session missing" }
    val encShape = longArrayOf(1L, encFrame.size.toLong(), 1L)
    val decShape = longArrayOf(1L, decEmbedding.size.toLong(), 1L)
    OnnxTensor.createTensor(env, FloatBuffer.wrap(encFrame), encShape).use { encTensor ->
      OnnxTensor.createTensor(env, FloatBuffer.wrap(decEmbedding), decShape).use { decTensor ->
        activeJoiner
          .run(mapOf(joinEncName!! to encTensor, joinDecName!! to decTensor))
          .use { out ->
            return OnnxAsrRuntime.readFloatArray(out.get(joinOutName!!).get() as OnnxTensor)
          }
      }
    }
  }

  override fun runDecoderJoint(
    encFrame: FloatArray,
    tokenId: Int,
    states: Pair<FloatArray, FloatArray>,
  ): TdtJoinerStepResult {
    val encName = requireNotNull(decEncOutInName) { "Missing encoder input in decoder_joint" }
    val encShape = longArrayOf(1L, encFrame.size.toLong(), 1L)
    val stateShape = longArrayOf(stateLayers.toLong(), 1L, stateDim.toLong())
    OnnxTensor.createTensor(env, FloatBuffer.wrap(encFrame), encShape).use { encTensor ->
      OnnxAsrRuntime.createIntTensor(
        env,
        longArrayOf(tokenId.toLong()),
        longArrayOf(1L, 1L),
        decTargetsType,
      ).use { targetsTensor ->
        OnnxAsrRuntime.createIntTensor(
          env,
          longArrayOf(1L),
          longArrayOf(1L),
          decTargetLenType,
        ).use { lenTensor ->
          OnnxTensor.createTensor(env, FloatBuffer.wrap(states.first), stateShape).use { s1 ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(states.second), stateShape).use { s2 ->
              decoder
                .run(
                  mapOf(
                    encName to encTensor,
                    decTargetsName to targetsTensor,
                    decTargetLenName to lenTensor,
                    decState1InName to s1,
                    decState2InName to s2,
                  )
                )
                .use { out ->
                  val logits = OnnxAsrRuntime.readFloatArray(out.get(decOutName).get() as OnnxTensor)
                  val next1 =
                    OnnxAsrRuntime.readFloatArray(out.get(decState1OutName).get() as OnnxTensor)
                  val next2 =
                    OnnxAsrRuntime.readFloatArray(out.get(decState2OutName).get() as OnnxTensor)
                  return TdtJoinerStepResult(logits = logits, nextStates = next1 to next2)
                }
            }
          }
        }
      }
    }
  }

  override fun close() {
    runCatching { joiner?.close() }
    runCatching { decoder.close() }
    runCatching { encoder.close() }
  }
}

/**
 * [OnnxBufferedAudioTranscriber] for NeMo FastConformer-TDT ONNX models (both 3-graph `sherpa-onnx`
 * `parakeet-tdt-0.6b-ultra-int8` and 2-graph `onnx-asr` `parakeet-primeline-onnx`).
 */
internal class NemoTdtOnnxAudioTranscriber(
  private val backend: NemoTdtOnnxBackend,
  private val vocab: OnnxAsrVocab,
  private val melExtractor: NemoMelExtractor = NemoMelExtractor(),
  private val maxTokensPerFrame: Int = DEFAULT_MAX_TOKENS_PER_FRAME,
  initialLanguageCode: String = AsrDefaults.AUTO_DETECT_LANGUAGE_CODE,
  interimConfig: OnnxInterimStreamingConfig = OnnxInterimStreamingConfig.ADAPTIVE_DEFAULT,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) :
  OnnxBufferedAudioTranscriber(
    initialLanguageCode = initialLanguageCode,
    interimConfig = interimConfig,
    clockMs = clockMs,
    monotonicClockMs = monotonicClockMs,
  ) {

  override fun transcribeSegmentWithTimings(
    samples: FloatArray,
    languageCode: String,
    isFinal: Boolean,
  ): Pair<String, List<AsrWordTimestamp>> {
    val features = melExtractor.extract(samples, includeTrailingFrame = false)
    val encoded = backend.encode(features)
    if (encoded.numFrames <= 0) return "" to emptyList()
    val emitted = decodeGreedyTdtWithFrames(encoded)
    val text = vocab.decode(emitted.map { it.tokenId }, stripSpaceBeforePunctuation = true)
    if (text.isEmpty()) return "" to emptyList()
    val durationMs =
      ((samples.size.toLong() * 1000L) / SpeechProcessorAsrService.SAMPLE_RATE_HZ.toLong())
        .coerceAtLeast(1L)
    val totalFrames = encoded.numFrames.coerceAtLeast(1)
    val timedTokens =
      emitted.map { tok ->
        val startMs = ((tok.startFrame.toLong() * durationMs) / totalFrames).coerceIn(0L, durationMs)
        val rawEndMs = ((tok.endFrame.toLong() * durationMs) / totalFrames).coerceIn(0L, durationMs)
        val endMs = maxOf(startMs + 1L, rawEndMs).coerceAtMost(durationMs)
        TimedSubwordToken(tokenId = tok.tokenId, startMs = startMs, endMs = endMs)
      }
    val wordTimings =
      TokenWordTimestampBuilder.buildWordTimestamps(
        tokens = timedTokens,
        isSpecialToken = vocab::isSpecialToken,
        pieceForToken = { id -> if (id in vocab.idToToken.indices) vocab.idToToken[id] else null },
      )
    return text to wordTimings
  }

  override fun transcribeSegment(samples: FloatArray, languageCode: String): String =
    transcribeSegmentWithTimings(samples, languageCode, isFinal = true).first

  internal fun decodeGreedyTdt(encoded: TdtEncodedFrames): List<Int> =
    decodeGreedyTdtWithFrames(encoded).map { it.tokenId }

  internal fun decodeGreedyTdtWithFrames(encoded: TdtEncodedFrames): List<TdtEmittedToken> {
    val vocabSize = vocab.size
    val blankId = vocab.blankId
    val stateCount = backend.stateLayers * backend.stateDim
    var states = FloatArray(stateCount) to FloatArray(stateCount)

    val initialDec =
      if (backend.usesSeparateJoiner) {
        val (decEmb, nextStates) = backend.runDecoder(blankId, states)
        states = nextStates
        decEmb
      } else {
        null
      }
    var currentDecEmbedding = initialDec
    var lastTokenId = blankId

    val outTokens = ArrayList<TdtEmittedToken>(encoded.numFrames)
    val encFrame = FloatArray(encoded.encDim)
    var t = 0
    var tokensThisFrame = 0

    while (t < encoded.numFrames) {
      val srcOffset = t * encoded.encDim
      encoded.frames.copyInto(encFrame, destinationOffset = 0, startIndex = srcOffset, endIndex = srcOffset + encoded.encDim)

      val stepResult =
        if (backend.usesSeparateJoiner) {
          TdtJoinerStepResult(
            logits = backend.runJoiner(encFrame, currentDecEmbedding!!),
            nextStates = null,
          )
        } else {
          backend.runDecoderJoint(encFrame, lastTokenId, states)
        }

      val logits = stepResult.logits
      val numDurations = (logits.size - vocabSize).coerceAtLeast(0)
      val y = OnnxAsrRuntime.argmax(logits, 0, min(vocabSize, logits.size))
      var skip =
        if (numDurations > 0) {
          OnnxAsrRuntime.argmax(logits, vocabSize, numDurations)
        } else {
          if (y == blankId) 1 else 0
        }

      if (y != blankId) {
        val frameEnd = (t + maxOf(1, skip)).coerceAtMost(encoded.numFrames)
        outTokens.add(TdtEmittedToken(tokenId = y, startFrame = t, endFrame = frameEnd))
        if (backend.usesSeparateJoiner) {
          val (decEmb, nextStates) = backend.runDecoder(y, states)
          currentDecEmbedding = decEmb
          states = nextStates
        } else {
          lastTokenId = y
          stepResult.nextStates?.let { states = it }
        }
        tokensThisFrame += 1
      }

      if (skip > 0) {
        tokensThisFrame = 0
      }
      if (tokensThisFrame >= maxTokensPerFrame) {
        tokensThisFrame = 0
        skip = 1
      }
      if (y == blankId && skip == 0) {
        tokensThisFrame = 0
        skip = 1
      }
      t += skip
    }
    return outTokens
  }

  override fun closeBackend() {
    backend.close()
  }

  companion object {
    internal const val DEFAULT_MAX_TOKENS_PER_FRAME = 5

    fun open(modelFile: File): NemoTdtOnnxAudioTranscriber {
      val modelDir =
        requireNotNull(modelFile.parentFile) {
          "Missing parent directory for ${modelFile.absolutePath}"
        }
      val decoderJointFile =
        listOf("decoder_joint-model-int8.onnx", "decoder_joint-model.onnx")
          .map { File(modelDir, it) }
          .firstOrNull { it.isFile && it.length() > 0L }

      val decoderFile: File
      val joinerFile: File?
      if (decoderJointFile != null) {
        decoderFile = decoderJointFile
        joinerFile = null
      } else {
        decoderFile =
          listOf("decoder.int8.onnx", "decoder.onnx")
            .map { File(modelDir, it) }
            .firstOrNull { it.isFile && it.length() > 0L }
            ?: error("Missing NeMo TDT decoder file in ${modelDir.absolutePath}")
        joinerFile =
          listOf("joiner.int8.onnx", "joiner.onnx")
            .map { File(modelDir, it) }
            .firstOrNull { it.isFile && it.length() > 0L }
            ?: error("Missing NeMo TDT joiner file in ${modelDir.absolutePath}")
      }

      val tokensFile =
        listOf("tokens.txt", "vocab.txt")
          .map { File(modelDir, it) }
          .firstOrNull { it.isFile && it.length() > 0L }
          ?: error("Missing tokens.txt/vocab.txt in ${modelDir.absolutePath}")

      val configFile = File(modelDir, "config.json")
      val maxTokensPerStep =
        if (configFile.isFile) {
          runCatching {
            JsonParser.parseString(configFile.readText(Charsets.UTF_8))
              .asJsonObject
              .get("max_tokens_per_step")
              ?.asInt
          }.getOrNull()?.takeIf { it > 0 } ?: DEFAULT_MAX_TOKENS_PER_FRAME
        } else {
          DEFAULT_MAX_TOKENS_PER_FRAME
        }

      val vocab = OnnxAsrVocab.load(tokensFile)
      val env = OrtEnvironment.getEnvironment()
      val encoder = OnnxAsrRuntime.createSession(env, modelFile)
      val decoder =
        try {
          OnnxAsrRuntime.createSession(env, decoderFile)
        } catch (t: Throwable) {
          runCatching { encoder.close() }
          throw t
        }
      val joiner =
        try {
          joinerFile?.let { OnnxAsrRuntime.createSession(env, it) }
        } catch (t: Throwable) {
          runCatching { decoder.close() }
          runCatching { encoder.close() }
          throw t
        }
      Log.i(
        TAG,
        "Loaded NeMo TDT ONNX model=${modelFile.name} decoder=${decoderFile.name} joiner=${joinerFile?.name ?: "fused"} maxTokensPerStep=$maxTokensPerStep vocab=${vocab.size}",
      )
      return NemoTdtOnnxAudioTranscriber(
        backend =
          OrtNemoTdtBackend(
            env = env,
            encoder = encoder,
            decoder = decoder,
            joiner = joiner,
          ),
        vocab = vocab,
        maxTokensPerFrame = maxTokensPerStep,
      )
    }
  }
}
