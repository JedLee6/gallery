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
import com.google.gson.JsonParser
import java.io.File
import java.nio.FloatBuffer

private const val TAG = "AGCanaryOnnxAsr"

internal interface CanaryOnnxBackend : AutoCloseable {
  fun transcribe(
    features: NemoMelFeatures,
    promptIds: LongArray,
    eosTokenId: Int,
    maxSequenceLength: Int,
  ): List<Int>
}

/**
 * ONNX Runtime backend for `onnx-asr` NeMo Conformer-AED Canary exports (`istupakov/canary-1b-v2-onnx`
 * and `istupakov/canary-180m-flash-onnx`).
 */
private class OrtCanaryBackend(
  private val env: OrtEnvironment,
  private val encoder: OrtSession,
  private val decoder: OrtSession,
) : CanaryOnnxBackend {

  private val encAudioName: String
  private val encLenName: String
  private val encLenType: OnnxJavaType
  private val encEmbOutName: String
  private val encMaskOutName: String

  private val decInputIdsName: String
  private val decEncEmbName: String
  private val decEncMaskName: String
  private val decMemsName: String
  private val decLogitsOutName: String
  private val decHiddenOutName: String

  private val inputIdsType: OnnxJavaType
  private val memsEmptyShape: LongArray
  private val memsType: OnnxJavaType

  init {
    val encInputs = encoder.inputNames.toList()
    encAudioName =
      encInputs.firstOrNull { it.contains("audio") || it.contains("mel") } ?: encInputs[0]
    encLenName = encInputs.firstOrNull { it != encAudioName } ?: encInputs[1]
    encLenType = OnnxAsrRuntime.tensorInfo(encoder, encLenName)?.type ?: OnnxJavaType.INT64

    val encOutputs = encoder.outputNames.toList()
    encEmbOutName = encOutputs.firstOrNull { it.contains("emb") } ?: encOutputs[0]
    encMaskOutName = encOutputs.firstOrNull { it.contains("mask") } ?: encOutputs[1]

    val decInputs = decoder.inputNames.toList()
    decInputIdsName = decInputs.firstOrNull { it.contains("input_ids") } ?: decInputs[0]
    decEncEmbName = decInputs.firstOrNull { it.contains("encoder_emb") } ?: decInputs[1]
    decEncMaskName = decInputs.firstOrNull { it.contains("encoder_mask") } ?: decInputs[2]
    decMemsName = decInputs.firstOrNull { it.contains("mems") } ?: decInputs[3]

    val decOutputs = decoder.outputNames.toList()
    decLogitsOutName = decOutputs.firstOrNull { it.contains("logit") } ?: decOutputs[0]
    decHiddenOutName = decOutputs.firstOrNull { it.contains("hidden") || it.contains("mem") }
      ?: decOutputs[1]

    inputIdsType = OnnxAsrRuntime.tensorInfo(decoder, decInputIdsName)?.type ?: OnnxJavaType.INT64
    val memsInfo =
      requireNotNull(OnnxAsrRuntime.tensorInfo(decoder, decMemsName)) {
        "Missing TensorInfo for $decMemsName"
      }
    val rawMemsShape = memsInfo.shape
    require(rawMemsShape.size == 4) {
      "Expected 4D decoder_mems shape, got ${rawMemsShape.contentToString()}"
    }
    memsEmptyShape = longArrayOf(rawMemsShape[0], 1L, 0L, rawMemsShape[3])
    memsType = memsInfo.type
  }

  override fun transcribe(
    features: NemoMelFeatures,
    promptIds: LongArray,
    eosTokenId: Int,
    maxSequenceLength: Int,
  ): List<Int> {
    val melShape = longArrayOf(1L, features.nMels.toLong(), features.numFrames.toLong())
    OnnxTensor.createTensor(env, FloatBuffer.wrap(features.data), melShape).use { melTensor ->
      OnnxAsrRuntime.createIntTensor(
        env,
        longArrayOf(features.validFrames.toLong()),
        longArrayOf(1L),
        encLenType,
      ).use { lenTensor ->
        encoder.run(mapOf(encAudioName to melTensor, encLenName to lenTensor)).use { encOut ->
          val embeddings = encOut.get(encEmbOutName).get() as OnnxTensor
          val mask = encOut.get(encMaskOutName).get() as OnnxTensor
          return decodeGreedy(
            embeddings = embeddings,
            mask = mask,
            promptIds = promptIds,
            eosTokenId = eosTokenId,
            maxSequenceLength = maxSequenceLength,
          )
        }
      }
    }
  }

  private fun decodeGreedy(
    embeddings: OnnxTensor,
    mask: OnnxTensor,
    promptIds: LongArray,
    eosTokenId: Int,
    maxSequenceLength: Int,
  ): List<Int> {
    val maxSteps = (maxSequenceLength - promptIds.size).coerceAtLeast(1)
    val initialMems = OnnxAsrRuntime.createZeroTensor(env, memsEmptyShape, memsType)
    var currentResult: OrtSession.Result? = null
    try {
      val promptShape = longArrayOf(1L, promptIds.size.toLong())
      currentResult =
        OnnxAsrRuntime.createIntTensor(env, promptIds, promptShape, inputIdsType).use { idsTensor ->
          decoder.run(
            mapOf(
              decInputIdsName to idsTensor,
              decEncEmbName to embeddings,
              decEncMaskName to mask,
              decMemsName to initialMems,
            )
          )
        }
      initialMems.close()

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
        if (nextToken == eosTokenId) {
          break
        }
        outputIds.add(nextToken)

        singleToken[0] = nextToken.toLong()
        val prevResult = currentResult!!
        val mems = prevResult.get(decHiddenOutName).get() as OnnxTensor

        val nextResult =
          OnnxAsrRuntime.createIntTensor(env, singleToken, singleShape, inputIdsType).use { idsTensor ->
            decoder.run(
              mapOf(
                decInputIdsName to idsTensor,
                decEncEmbName to embeddings,
                decEncMaskName to mask,
                decMemsName to mems,
              )
            )
          }
        prevResult.close()
        currentResult = nextResult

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
      runCatching { initialMems.close() }
      runCatching { currentResult?.close() }
    }
  }

  override fun close() {
    runCatching { decoder.close() }
    runCatching { encoder.close() }
  }
}

/**
 * [OnnxBufferedAudioTranscriber] for NVIDIA NeMo Canary ONNX models (`istupakov/canary-1b-v2-onnx`
 * and `istupakov/canary-180m-flash-onnx`), configured strictly for transcription (`target == source`)
 * in a forced single language.
 */
internal class CanaryOnnxAudioTranscriber(
  private val backend: CanaryOnnxBackend,
  private val vocab: OnnxAsrVocab,
  private val maxSequenceLength: Int = DEFAULT_MAX_SEQUENCE_LENGTH,
  private val melExtractor: NemoMelExtractor = NemoMelExtractor(),
  initialLanguageCode: String = AsrDefaults.LANGUAGE_CODE,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : OnnxBufferedAudioTranscriber(initialLanguageCode = initialLanguageCode, clockMs = clockMs) {

  private val eosTokenId = vocab.tokenId("<|endoftext|>") ?: 3

  override fun transcribeSegment(samples: FloatArray, languageCode: String): String {
    val features = melExtractor.extract(samples, includeTrailingFrame = true)
    val promptIds = buildTranscriptionPromptIds(vocab, languageCode)
    val tokenIds = backend.transcribe(features, promptIds, eosTokenId, maxSequenceLength)
    val text = vocab.decode(tokenIds, stripSpaceBeforePunctuation = false)
    OnnxAsrRuntime.logI(
      TAG,
      "Canary transcribe: samples=${samples.size} frames=${features.numFrames} valid=${features.validFrames} maxAbs=${features.maxAbsValue} lang=$languageCode prompt=${promptIds.contentToString()} tokens=${tokenIds.take(20)} (total=${tokenIds.size}) textLen=${text.length}",
    )
    return text
  }

  override fun closeBackend() {
    backend.close()
  }

  companion object {
    internal const val DEFAULT_MAX_SEQUENCE_LENGTH = 1024

    /**
     * Builds the Canary AED prompt prefix for transcription (`source_lang == target_lang`).
     *
     * `canary-1b-v2` has a single standalone SentencePiece space token (`▁`) and prepends it;
     * `canary-180m-flash` merges multiple per-language sub-vocabs with multiple `▁` entries and
     * omits the leading prefix token.
     */
    internal fun buildTranscriptionPromptIds(
      vocab: OnnxAsrVocab,
      languageCode: String?,
    ): LongArray {
      val iso = OnnxAsrRuntime.normalizeIso639_1(languageCode) ?: "en"
      val langId =
        vocab.tokenId("<|$iso|>")
          ?: vocab.tokenId("<|en|>")
          ?: error("Missing language token <|$iso|> in Canary vocab")
      val startContextId =
        vocab.tokenId("<|startofcontext|>") ?: error("Missing <|startofcontext|> token")
      val startTranscriptId =
        vocab.tokenId("<|startoftranscript|>") ?: error("Missing <|startoftranscript|> token")
      val emoId = vocab.tokenId("<|emo:undefined|>") ?: error("Missing <|emo:undefined|> token")
      val pncId = vocab.tokenId("<|pnc|>") ?: error("Missing <|pnc|> token")
      val noItnId = vocab.tokenId("<|noitn|>") ?: error("Missing <|noitn|> token")
      val noTimestampId =
        vocab.tokenId("<|notimestamp|>") ?: error("Missing <|notimestamp|> token")
      val noDiarizeId = vocab.tokenId("<|nodiarize|>") ?: error("Missing <|nodiarize|> token")

      val spacePiece = OnnxAsrVocab.SENTENCEPIECE_SPACE.toString()
      val prefixId =
        if (vocab.tokenCount(spacePiece) == 1) {
          vocab.tokenId(spacePiece)
        } else {
          null
        }

      val prompt = ArrayList<Long>(10)
      if (prefixId != null) {
        prompt.add(prefixId.toLong())
      }
      prompt.add(startContextId.toLong())
      prompt.add(startTranscriptId.toLong())
      prompt.add(emoId.toLong())
      prompt.add(langId.toLong())
      prompt.add(langId.toLong()) // target_lang == source_lang -> transcription only, no translation
      prompt.add(pncId.toLong())
      prompt.add(noItnId.toLong())
      prompt.add(noTimestampId.toLong())
      prompt.add(noDiarizeId.toLong())
      return prompt.toLongArray()
    }

    fun open(modelFile: File): CanaryOnnxAudioTranscriber {
      val modelDir =
        requireNotNull(modelFile.parentFile) {
          "Missing parent directory for ${modelFile.absolutePath}"
        }
      val decoderFile =
        listOf("decoder-model.int8.onnx", "decoder-model.onnx")
          .map { File(modelDir, it) }
          .firstOrNull { it.isFile && it.length() > 0L }
          ?: error("Missing Canary ONNX decoder file in ${modelDir.absolutePath}")
      val vocabFile =
        listOf("vocab.txt", "tokens.txt")
          .map { File(modelDir, it) }
          .firstOrNull { it.isFile && it.length() > 0L }
          ?: error("Missing Canary vocab.txt/tokens.txt in ${modelDir.absolutePath}")

      val configFile = File(modelDir, "config.json")
      val maxSeqLen =
        if (configFile.isFile) {
          runCatching {
            JsonParser.parseString(configFile.readText(Charsets.UTF_8))
              .asJsonObject
              .get("max_sequence_length")
              ?.asInt
          }.getOrNull() ?: DEFAULT_MAX_SEQUENCE_LENGTH
        } else {
          DEFAULT_MAX_SEQUENCE_LENGTH
        }

      val vocab = OnnxAsrVocab.load(vocabFile)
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
        "Loaded Canary ONNX model=${modelFile.name} decoder=${decoderFile.name} maxSeq=$maxSeqLen vocab=${vocab.size}",
      )
      return CanaryOnnxAudioTranscriber(
        backend = OrtCanaryBackend(env = env, encoder = encoder, decoder = decoder),
        vocab = vocab,
        maxSequenceLength = maxSeqLen,
      )
    }
  }
}
