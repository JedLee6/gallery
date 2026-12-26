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
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

private const val TAG = "AGCohereOnnxAsr"

internal interface CohereOnnxBackend : AutoCloseable {
  fun transcribe(
    features: NemoMelFeatures,
    promptIds: LongArray,
    eosTokenId: Int,
    noSpeechTokenId: Int?,
  ): List<Int>
}

/**
 * ONNX Runtime backend for Cohere Transcribe 2.0 / 2.0 Nano exports following the two-graph
 * encoder (`mel -> n_layer_cross_k, n_layer_cross_v`) and GQA KV-cache decoder layout.
 */
private class OrtCohereBackend(
  private val env: OrtEnvironment,
  private val encoder: OrtSession,
  private val decoder: OrtSession,
) : CohereOnnxBackend {

  private val encoderInputName: String = encoder.inputNames.first()
  private val encoderCrossKName: String
  private val encoderCrossVName: String

  private val decTokensName: String
  private val decSelfKInName: String
  private val decSelfVInName: String
  private val decCrossKName: String
  private val decCrossVName: String
  private val decOffsetName: String

  private val decLogitsOutName: String
  private val decSelfKOutName: String
  private val decSelfVOutName: String

  private val cacheShape: LongArray
  private val maxSeqLen: Int
  private val cacheType: OnnxJavaType
  private val tokensType: OnnxJavaType
  private val offsetInfo: TensorInfo?

  init {
    val encOutputs = encoder.outputNames.toList()
    encoderCrossKName = encOutputs.firstOrNull { it.contains("cross_k") } ?: encOutputs[0]
    encoderCrossVName = encOutputs.firstOrNull { it.contains("cross_v") } ?: encOutputs[1]

    val decInputs = decoder.inputNames.toList()
    decTokensName = decInputs.firstOrNull { it.contains("token") } ?: decInputs[0]
    decSelfKInName = decInputs.firstOrNull { it.contains("self_k") } ?: decInputs[1]
    decSelfVInName = decInputs.firstOrNull { it.contains("self_v") } ?: decInputs[2]
    decCrossKName = decInputs.firstOrNull { it.contains("cross_k") } ?: decInputs[3]
    decCrossVName = decInputs.firstOrNull { it.contains("cross_v") } ?: decInputs[4]
    decOffsetName = decInputs.firstOrNull { it.contains("offset") } ?: decInputs[5]

    val decOutputs = decoder.outputNames.toList()
    decLogitsOutName = decOutputs.firstOrNull { it.contains("logit") } ?: decOutputs[0]
    decSelfKOutName = decOutputs.firstOrNull { it.contains("self_k") } ?: decOutputs[1]
    decSelfVOutName = decOutputs.firstOrNull { it.contains("self_v") } ?: decOutputs[2]

    val cacheInfo =
      requireNotNull(OnnxAsrRuntime.tensorInfo(decoder, decSelfKInName)) {
        "Missing TensorInfo for $decSelfKInName"
      }
    val rawShape = cacheInfo.shape
    cacheShape = CohereOnnxAudioTranscriber.resolveSelfCacheShape(rawShape)
    maxSeqLen = cacheShape[3].toInt()
    cacheType = cacheInfo.type
    tokensType = OnnxAsrRuntime.tensorInfo(decoder, decTokensName)?.type ?: OnnxJavaType.INT64
    offsetInfo = OnnxAsrRuntime.tensorInfo(decoder, decOffsetName)
  }

  override fun transcribe(
    features: NemoMelFeatures,
    promptIds: LongArray,
    eosTokenId: Int,
    noSpeechTokenId: Int?,
  ): List<Int> {
    val melShape = longArrayOf(1L, features.nMels.toLong(), features.numFrames.toLong())
    OnnxTensor.createTensor(env, FloatBuffer.wrap(features.data), melShape).use { melTensor ->
      encoder.run(mapOf(encoderInputName to melTensor)).use { encOut ->
        val crossK = encOut.get(encoderCrossKName).get() as OnnxTensor
        val crossV = encOut.get(encoderCrossVName).get() as OnnxTensor
        return decodeGreedy(
          crossK = crossK,
          crossV = crossV,
          promptIds = promptIds,
          eosTokenId = eosTokenId,
          noSpeechTokenId = noSpeechTokenId,
          numFeatureFrames = features.validFrames,
        )
      }
    }
  }

  private fun decodeGreedy(
    crossK: OnnxTensor,
    crossV: OnnxTensor,
    promptIds: LongArray,
    eosTokenId: Int,
    noSpeechTokenId: Int?,
    numFeatureFrames: Int,
  ): List<Int> {
    val maxSteps =
      min(
        max(32, (numFeatureFrames * 12) / 100),
        (maxSeqLen - promptIds.size).coerceAtLeast(1),
      )
    val initialSelfK = OnnxAsrRuntime.createZeroTensor(env, cacheShape, cacheType)
    val initialSelfV = OnnxAsrRuntime.createZeroTensor(env, cacheShape, cacheType)
    var currentResult: OrtSession.Result? = null
    try {
      var offset = 0L
      val promptShape = longArrayOf(1L, promptIds.size.toLong())
      currentResult =
        OnnxAsrRuntime.createIntTensor(env, promptIds, promptShape, tokensType).use { tokTensor ->
          OnnxAsrRuntime.createScalarOr1DIntTensor(env, offset, offsetInfo).use { offTensor ->
            decoder.run(
              mapOf(
                decTokensName to tokTensor,
                decSelfKInName to initialSelfK,
                decSelfVInName to initialSelfV,
                decCrossKName to crossK,
                decCrossVName to crossV,
                decOffsetName to offTensor,
              )
            )
          }
        }
      initialSelfK.close()
      initialSelfV.close()

      offset += promptIds.size.toLong()
      val firstLogitsTensor = currentResult.get(decLogitsOutName).get() as OnnxTensor
      val firstShape = (firstLogitsTensor.info as TensorInfo).shape
      val vocabSize = firstShape.last().toInt()
      val firstLogits = OnnxAsrRuntime.readFloatArray(firstLogitsTensor)
      val firstOffset = OnnxAsrRuntime.lastTokenLogitOffset(firstLogits.size, vocabSize, firstShape)
      var nextToken = OnnxAsrRuntime.argmax(firstLogits, firstOffset, vocabSize)

      val outputIds = ArrayList<Int>(maxSteps)
      val singleShape = longArrayOf(1L, 1L)
      val singleToken = LongArray(1)

      for (step in 0 until maxSteps) {
        if (nextToken == eosTokenId || (noSpeechTokenId != null && nextToken == noSpeechTokenId)) {
          break
        }
        outputIds.add(nextToken)

        singleToken[0] = nextToken.toLong()
        val prevResult = currentResult!!
        val selfK = prevResult.get(decSelfKOutName).get() as OnnxTensor
        val selfV = prevResult.get(decSelfVOutName).get() as OnnxTensor

        val nextResult =
          OnnxAsrRuntime.createIntTensor(env, singleToken, singleShape, tokensType).use { tokTensor ->
            OnnxAsrRuntime.createScalarOr1DIntTensor(env, offset, offsetInfo).use { offTensor ->
              decoder.run(
                mapOf(
                  decTokensName to tokTensor,
                  decSelfKInName to selfK,
                  decSelfVInName to selfV,
                  decCrossKName to crossK,
                  decCrossVName to crossV,
                  decOffsetName to offTensor,
                )
              )
            }
          }
        prevResult.close()
        currentResult = nextResult
        offset += 1L

        val stepLogits =
          OnnxAsrRuntime.readFloatArray(nextResult.get(decLogitsOutName).get() as OnnxTensor)
        nextToken =
          OnnxAsrRuntime.argmax(
            stepLogits,
            OnnxAsrRuntime.lastTokenLogitOffset(stepLogits.size, vocabSize),
            vocabSize,
          )
      }
      return outputIds
    } finally {
      runCatching { initialSelfK.close() }
      runCatching { initialSelfV.close() }
      runCatching { currentResult?.close() }
    }
  }

  override fun close() {
    runCatching { decoder.close() }
    runCatching { encoder.close() }
  }
}

/**
 * [OnnxBufferedAudioTranscriber] for Cohere Transcribe 2.0 & 2.0 Nano ONNX models
 * (`csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8` and
 * `hpal007/cohere-transcribe-2.0-onnx-int8`).
 */
internal class CohereOnnxAudioTranscriber(
  private val backend: CohereOnnxBackend,
  private val vocab: OnnxAsrVocab,
  private val melExtractor: NemoMelExtractor = NemoMelExtractor(),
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

  private val eosTokenId = vocab.tokenId("<|endoftext|>") ?: 3
  private val noSpeechTokenId = vocab.tokenId("<|nospeech|>")

  override fun transcribeSegment(samples: FloatArray, languageCode: String): String {
    val features = melExtractor.extract(samples, includeTrailingFrame = false)
    if (features.maxAbsValue <= SILENCE_FEATURE_ABS_MAX) {
      OnnxAsrRuntime.logD(
        TAG,
        "Cohere skipped low-feature segment: samples=${samples.size} maxAbs=${features.maxAbsValue}",
      )
      return ""
    }
    val promptIds = buildPromptIds(vocab, languageCode)
    val tokenIds = backend.transcribe(features, promptIds, eosTokenId, noSpeechTokenId)
    val text = vocab.decode(tokenIds, stripSpaceBeforePunctuation = false)
    OnnxAsrRuntime.logI(
      TAG,
      "Cohere transcribe: samples=${samples.size} frames=${features.numFrames} maxAbs=${features.maxAbsValue} lang=$languageCode prompt=${promptIds.contentToString()} tokens=${tokenIds.take(20)} (total=${tokenIds.size}) textLen=${text.length}",
    )
    return text
  }

  override fun closeBackend() {
    backend.close()
  }

  companion object {
    // Cohere v2 can hallucinate non-English text on digital silence; skip decoding below threshold.
    internal const val SILENCE_FEATURE_ABS_MAX = 1.0f
    internal const val DEFAULT_MAX_SEQ_LEN = 1024

    /**
     * Resolves a 5D self KV cache tensor shape (`[layers, batch, kvHeads, maxSeqLen, headDim]`)
     * to concrete `batch=1` allocation dimensions, replacing dynamic `-1` axes exported by
     * `sherpa-onnx` Cohere graphs.
     */
    internal fun resolveSelfCacheShape(rawShape: LongArray): LongArray {
      require(rawShape.size == 5) {
        "Expected 5D self KV cache shape, got ${rawShape.contentToString()}"
      }
      val layers = rawShape[0]
      val kvHeads = rawShape[2]
      val headDim = rawShape[4]
      require(layers > 0L && kvHeads > 0L && headDim > 0L) {
        "Expected positive layer/head dimensions in cache shape ${rawShape.contentToString()}"
      }
      val seqLen = rawShape[3].let { if (it > 0L) it else DEFAULT_MAX_SEQ_LEN.toLong() }
      return longArrayOf(layers, 1L, kvHeads, seqLen, headDim)
    }

    internal fun buildPromptIds(vocab: OnnxAsrVocab, languageCode: String?): LongArray {
      val iso = OnnxAsrRuntime.normalizeIso639_1(languageCode)
      val langToken =
        if (iso != null) {
          vocab.tokenId("<|$iso|>") ?: vocab.tokenId("<|unklang|>")
        } else {
          vocab.tokenId("<|unklang|>")
        }
      val spaceId =
        vocab.tokenId(OnnxAsrVocab.SENTENCEPIECE_SPACE.toString())
          ?: vocab.tokenId(" ")
          ?: error("Missing SentencePiece space token in Cohere vocab")
      val startContextId =
        vocab.tokenId("<|startofcontext|>") ?: error("Missing <|startofcontext|> token")
      val startTranscriptId =
        vocab.tokenId("<|startoftranscript|>") ?: error("Missing <|startoftranscript|> token")
      val pncId = vocab.tokenId("<|pnc|>") ?: error("Missing <|pnc|> token")
      val modeId =
        vocab.tokenId("<|verbatim|>")
          ?: vocab.tokenId("<|clean|>")
          ?: error("Missing <|verbatim|> / <|clean|> token")
      val resolvedLangId =
        langToken ?: vocab.tokenId("<|en|>") ?: error("Missing language token in Cohere vocab")

      return longArrayOf(
        spaceId.toLong(),
        startContextId.toLong(),
        startTranscriptId.toLong(),
        pncId.toLong(),
        modeId.toLong(),
        resolvedLangId.toLong(),
      )
    }

    fun open(modelFile: File): CohereOnnxAudioTranscriber {
      val modelDir =
        requireNotNull(modelFile.parentFile) {
          "Missing parent directory for ${modelFile.absolutePath}"
        }
      val decoderFile =
        listOf("cohere-decoder.int8.onnx", "decoder.int8.onnx", "decoder.onnx")
          .map { File(modelDir, it) }
          .firstOrNull { it.isFile && it.length() > 0L }
          ?: error("Missing Cohere ONNX decoder file in ${modelDir.absolutePath}")
      val tokensFile =
        listOf("tokens.txt", "vocab.txt")
          .map { File(modelDir, it) }
          .firstOrNull { it.isFile && it.length() > 0L }
          ?: error("Missing Cohere tokens.txt/vocab.txt in ${modelDir.absolutePath}")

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
      Log.i(
        TAG,
        "Loaded Cohere ONNX model=${modelFile.name} decoder=${decoderFile.name} vocab=${vocab.size}",
      )
      return CohereOnnxAudioTranscriber(
        backend = OrtCohereBackend(env = env, encoder = encoder, decoder = decoder),
        vocab = vocab,
      )
    }
  }
}
