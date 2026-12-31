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
import com.google.ai.edge.gallery.services.asr.AsrDetectedLanguage
import java.io.File
import java.nio.FloatBuffer
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

private const val TAG = "AGCohereOnnxAsr"

internal data class CohereDecodeResult(
  val tokenIds: List<Int>,
  val tokenLogProbs: DoubleArray,
)

internal interface CohereOnnxBackend : AutoCloseable {
  fun transcribe(
    features: NemoMelFeatures,
    promptIds: LongArray,
    eosTokenId: Int,
    noSpeechTokenId: Int?,
  ): List<Int>

  /** Returns `true` when [transcribeMultiplePrompts] runs the encoder once and scores each prompt. */
  fun supportsDualPromptScoring(): Boolean = false

  /**
   * Encodes [features] once and runs greedy decoding for each prompt in [promptIdsList], returning
   * per-token log-probabilities alongside emitted token IDs.
   */
  fun transcribeMultiplePrompts(
    features: NemoMelFeatures,
    promptIdsList: List<LongArray>,
    eosTokenId: Int,
    noSpeechTokenId: Int?,
  ): List<CohereDecodeResult> =
    promptIdsList.map { promptIds ->
      val ids = transcribe(features, promptIds, eosTokenId, noSpeechTokenId)
      CohereDecodeResult(ids, DoubleArray(ids.size) { 0.0 })
    }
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

  override fun supportsDualPromptScoring(): Boolean = true

  override fun transcribe(
    features: NemoMelFeatures,
    promptIds: LongArray,
    eosTokenId: Int,
    noSpeechTokenId: Int?,
  ): List<Int> =
    transcribeMultiplePrompts(
        features = features,
        promptIdsList = listOf(promptIds),
        eosTokenId = eosTokenId,
        noSpeechTokenId = noSpeechTokenId,
      )
      .first()
      .tokenIds

  override fun transcribeMultiplePrompts(
    features: NemoMelFeatures,
    promptIdsList: List<LongArray>,
    eosTokenId: Int,
    noSpeechTokenId: Int?,
  ): List<CohereDecodeResult> {
    if (promptIdsList.isEmpty()) return emptyList()
    val melShape = longArrayOf(1L, features.nMels.toLong(), features.numFrames.toLong())
    OnnxTensor.createTensor(env, FloatBuffer.wrap(features.data), melShape).use { melTensor ->
      // Run the language-agnostic encoder once and reuse cross-attention KV for all prompts.
      encoder.run(mapOf(encoderInputName to melTensor)).use { encOut ->
        val crossK = encOut.get(encoderCrossKName).get() as OnnxTensor
        val crossV = encOut.get(encoderCrossVName).get() as OnnxTensor
        return promptIdsList.map { promptIds ->
          decodeGreedyWithScores(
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
  }

  private fun decodeGreedyWithScores(
    crossK: OnnxTensor,
    crossV: OnnxTensor,
    promptIds: LongArray,
    eosTokenId: Int,
    noSpeechTokenId: Int?,
    numFeatureFrames: Int,
  ): CohereDecodeResult {
    val maxSteps =
      min(
        max(48, (numFeatureFrames * 25) / 100),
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
      var nextTokenLogProb =
        CohereOnnxAudioTranscriber.computeTokenLogProb(firstLogits, firstOffset, vocabSize, nextToken)

      val outputIds = ArrayList<Int>(maxSteps)
      val outputLogProbs = ArrayList<Double>(maxSteps)
      val singleShape = longArrayOf(1L, 1L)
      val singleToken = LongArray(1)

      for (step in 0 until maxSteps) {
        if (nextToken == eosTokenId || (noSpeechTokenId != null && nextToken == noSpeechTokenId)) {
          break
        }
        outputIds.add(nextToken)
        outputLogProbs.add(nextTokenLogProb)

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
        val stepOffset = OnnxAsrRuntime.lastTokenLogitOffset(stepLogits.size, vocabSize)
        nextToken = OnnxAsrRuntime.argmax(stepLogits, stepOffset, vocabSize)
        nextTokenLogProb =
          CohereOnnxAudioTranscriber.computeTokenLogProb(stepLogits, stepOffset, vocabSize, nextToken)
      }
      return CohereDecodeResult(
        tokenIds = outputIds,
        tokenLogProbs = DoubleArray(outputLogProbs.size) { outputLogProbs[it] },
      )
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

  private data class DualProbeCandidate(
    val languageTag: String,
    val baseLanguageCode: String,
    val promptIds: LongArray,
  )

  private data class DualProbeEval(
    val candidate: DualProbeCandidate,
    val text: String,
    val contentTokenCount: Int,
    val avgLogProb: Double,
    val combinedScore: Double,
  )

  private val eosTokenId = vocab.tokenId("<|endoftext|>") ?: 3
  private val noSpeechTokenId = vocab.tokenId("<|nospeech|>")

  @Volatile private var candidateLanguageCodes: List<String> = emptyList()
  @Volatile private var activeDetectedLanguage: AsrDetectedLanguage? = null
  @Volatile private var lastCompletedDetectedLanguage: AsrDetectedLanguage? = null
  private var lockedProbeCandidate: DualProbeCandidate? = null

  override fun setCandidateLanguageCodes(languageCodes: List<String>) {
    val next = languageCodes.toList()
    if (candidateLanguageCodes != next) {
      candidateLanguageCodes = next
      OnnxAsrRuntime.logI(TAG, "[LT-LID][Cohere] setCandidateLanguageCodes=$next")
    }
  }

  override fun latestDetectedLanguage(): AsrDetectedLanguage? =
    activeDetectedLanguage ?: lastCompletedDetectedLanguage

  override fun onUtteranceStart() {
    lockedProbeCandidate = null
    activeDetectedLanguage = null
    lastCompletedDetectedLanguage = null
  }

  override fun onUtteranceReset(clearCompletedDetection: Boolean) {
    lockedProbeCandidate = null
    activeDetectedLanguage = null
    if (clearCompletedDetection) {
      lastCompletedDetectedLanguage = null
    }
  }

  override fun transcribeSegment(samples: FloatArray, languageCode: String): String =
    transcribeSegment(samples = samples, languageCode = languageCode, isFinal = true)

  override fun transcribeSegment(
    samples: FloatArray,
    languageCode: String,
    isFinal: Boolean,
  ): String {
    val features = melExtractor.extract(samples, includeTrailingFrame = false)
    if (features.maxAbsValue <= SILENCE_FEATURE_ABS_MAX) {
      OnnxAsrRuntime.logD(
        TAG,
        "Cohere skipped low-feature segment: samples=${samples.size} maxAbs=${features.maxAbsValue}",
      )
      return ""
    }

    // Shared-encoder + dual-decoder pure log-prob probing when in auto mode with 2 candidates.
    val dualCandidates = resolveDualProbeCandidates(languageCode)
    if (dualCandidates != null) {
      val locked = lockedProbeCandidate
      if (locked != null) {
        val tokenIds = backend.transcribe(features, locked.promptIds, eosTokenId, noSpeechTokenId)
        val text = vocab.decode(tokenIds, stripSpaceBeforePunctuation = false)
        OnnxAsrRuntime.logI(
          TAG,
          "[LT-LID][Cohere] LOCKED_SINGLE isFinal=$isFinal lang=${locked.languageTag} samples=${samples.size} text=\"${text.take(80)}\"",
        )
        return text
      }
      return runSharedEncoderDualDecoderProbe(
        features = features,
        samplesCount = samples.size,
        candidates = dualCandidates,
        isFinal = isFinal,
      )
    }

    val promptIds = buildPromptIds(vocab, languageCode)
    val tokenIds = backend.transcribe(features, promptIds, eosTokenId, noSpeechTokenId)
    val text = vocab.decode(tokenIds, stripSpaceBeforePunctuation = false)
    OnnxAsrRuntime.logI(
      TAG,
      "Cohere transcribe: isFinal=$isFinal samples=${samples.size} frames=${features.numFrames} maxAbs=${features.maxAbsValue} lang=$languageCode prompt=${promptIds.contentToString()} tokens=${tokenIds.take(20)} (total=${tokenIds.size}) textLen=${text.length} text=\"${text.take(100)}\"",
    )
    return text
  }

  private fun runSharedEncoderDualDecoderProbe(
    features: NemoMelFeatures,
    samplesCount: Int,
    candidates: Pair<DualProbeCandidate, DualProbeCandidate>,
    isFinal: Boolean,
  ): String {
    val (c0, c1) = candidates
    val results =
      backend.transcribeMultiplePrompts(
        features = features,
        promptIdsList = listOf(c0.promptIds, c1.promptIds),
        eosTokenId = eosTokenId,
        noSpeechTokenId = noSpeechTokenId,
      )
    if (results.size < 2) return ""

    val (text0, tokCount0, avgLp0) = scoreDecodeResult(results[0])
    val (text1, tokCount1, avgLp1) = scoreDecodeResult(results[1])

    if (tokCount0 == 0 && tokCount1 == 0) {
      OnnxAsrRuntime.logI(
        TAG,
        "[LT-LID][Cohere] DUAL_PROBE_RUN isFinal=$isFinal samples=$samplesCount (leading silence/empty, waiting)",
      )
      return ""
    }

    val allowEmptyPenalty = isFinal || samplesCount >= DUAL_PROBE_LOCK_SAMPLES
    val penalty0 = if (allowEmptyPenalty && tokCount0 == 0 && tokCount1 >= 3) -1.0 else 0.0
    val penalty1 = if (allowEmptyPenalty && tokCount1 == 0 && tokCount0 >= 3) -1.0 else 0.0

    val eval0 =
      DualProbeEval(
        candidate = c0,
        text = text0,
        contentTokenCount = tokCount0,
        avgLogProb = avgLp0,
        combinedScore = avgLp0 + penalty0,
      )
    val eval1 =
      DualProbeEval(
        candidate = c1,
        text = text1,
        contentTokenCount = tokCount1,
        avgLogProb = avgLp1,
        combinedScore = avgLp1 + penalty1,
      )

    val best = if (eval0.combinedScore >= eval1.combinedScore) eval0 else eval1
    val other = if (best === eval0) eval1 else eval0
    val rawMargin = (best.combinedScore - other.combinedScore).coerceAtLeast(0.0)
    val bothHaveTokens = eval0.contentTokenCount > 0 && eval1.contentTokenCount > 0
    val bothActive =
      eval0.contentTokenCount >= DUAL_PROBE_MIN_TOKENS_OTHER_BRANCH &&
        eval1.contentTokenCount >= DUAL_PROBE_MIN_TOKENS_OTHER_BRANCH
    val norm0 = normalizeProbeText(eval0.text)
    val norm1 = normalizeProbeText(eval1.text)
    val textsIdentical = norm0.isNotEmpty() && norm0 == norm1
    val winnerNonWsChars = nonWhitespaceLength(best.text)

    val canEarlyLock =
      bothActive &&
        !textsIdentical &&
        best.contentTokenCount >= DUAL_PROBE_MIN_TOKENS_FOR_EARLY_LOCK &&
        winnerNonWsChars >= DUAL_PROBE_MIN_CHARS_FOR_EARLY_LOCK &&
        rawMargin >= DUAL_PROBE_EARLY_LOCK_MARGIN
    val reachedTargetDuration = samplesCount >= DUAL_PROBE_LOCK_SAMPLES
    val reachedHardDuration = samplesCount >= DUAL_PROBE_HARD_LOCK_SAMPLES
    val isAmbiguous = rawMargin < DUAL_PROBE_AMBIGUOUS_MARGIN || textsIdentical || !bothActive
    val shouldLock =
      isFinal || canEarlyLock || (reachedTargetDuration && !isAmbiguous) || reachedHardDuration

    val effectiveMargin = if (bothHaveTokens) rawMargin else rawMargin.coerceAtMost(0.55)
    val calibratedConfidence =
      (1.0 / (1.0 + exp(-effectiveMargin * 3.5))).toFloat().coerceIn(0.55f, 0.99f)

    if (shouldLock) {
      lockedProbeCandidate = best.candidate
      val detected =
        AsrDetectedLanguage(
          languageCode = best.candidate.baseLanguageCode,
          confidence = calibratedConfidence,
        )
      activeDetectedLanguage = detected
      lastCompletedDetectedLanguage = detected
      val reason =
        when {
          isFinal -> "END_OF_STREAM"
          canEarlyLock && !reachedTargetDuration -> "EARLY_STOP"
          reachedHardDuration && isAmbiguous -> "DEADLINE_EXTENDED"
          else -> "DEADLINE_2S"
        }
      OnnxAsrRuntime.logI(
        TAG,
        "[LT-LID][Cohere] DUAL_PROBE_LOCKED reason=$reason samples=$samplesCount " +
          "winner=${best.candidate.languageTag}(conf=${formatConf(calibratedConfidence)}, margin=${formatScore(rawMargin)}) " +
          "terminatedLoser=${other.candidate.languageTag} | " +
          "${formatEval(eval0)} vs ${formatEval(eval1)}",
      )
    } else {
      OnnxAsrRuntime.logI(
        TAG,
        "[LT-LID][Cohere] DUAL_PROBE_RUN isFinal=false samples=$samplesCount margin=${formatScore(rawMargin)} " +
          "bothActive=$bothActive identical=$textsIdentical (continuing) | " +
          "${formatEval(eval0)} vs ${formatEval(eval1)}",
      )
    }
    return best.text
  }

  private fun scoreDecodeResult(result: CohereDecodeResult): Triple<String, Int, Double> {
    val text = vocab.decode(result.tokenIds, stripSpaceBeforePunctuation = false)
    if (text.isBlank()) {
      return Triple("", 0, EMPTY_BRANCH_AVG_LOG_PROB)
    }
    var logProbSum = 0.0
    var contentCount = 0
    val n = min(result.tokenIds.size, result.tokenLogProbs.size)
    for (i in 0 until n) {
      val tok = result.tokenIds[i]
      if (!vocab.isSpecialToken(tok)) {
        val lp = result.tokenLogProbs[i]
        if (lp.isFinite()) {
          logProbSum += lp
          contentCount++
        }
      }
    }
    val avgLp = if (contentCount > 0) logProbSum / contentCount else EMPTY_BRANCH_AVG_LOG_PROB
    return Triple(text, contentCount, avgLp)
  }

  private fun resolveDualProbeCandidates(
    languageCode: String,
  ): Pair<DualProbeCandidate, DualProbeCandidate>? {
    if (!AsrDefaults.isAutoDetectLanguageCode(languageCode)) return null
    if (!backend.supportsDualPromptScoring()) return null
    val rawCandidates = candidateLanguageCodes
    if (rawCandidates.size < 2) return null

    val resolved = ArrayList<DualProbeCandidate>(2)
    val seenBases = HashSet<String>(4)
    for (raw in rawCandidates) {
      val iso = OnnxAsrRuntime.normalizeIso639_1(raw) ?: continue
      if (iso in seenBases) continue
      if (vocab.tokenId("<|$iso|>") == null) continue
      seenBases.add(iso)
      resolved.add(
        DualProbeCandidate(
          languageTag = raw,
          baseLanguageCode = iso,
          promptIds = buildPromptIds(vocab, raw),
        )
      )
      if (resolved.size == 2) break
    }
    return if (resolved.size == 2) resolved[0] to resolved[1] else null
  }

  private fun normalizeProbeText(text: String): String =
    text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

  private fun nonWhitespaceLength(text: String): Int {
    var count = 0
    for (ch in text) {
      if (!ch.isWhitespace()) count++
    }
    return count
  }

  private fun formatConf(confidence: Float): String = String.format(Locale.US, "%.3f", confidence)

  private fun formatScore(value: Double): String = String.format(Locale.US, "%.3f", value)

  private fun formatEval(eval: DualProbeEval): String =
    "${eval.candidate.languageTag}(tok=${eval.contentTokenCount}, avgLp=${formatScore(eval.avgLogProb)}, score=${formatScore(eval.combinedScore)}, text=\"${eval.text.take(40)}\")"

  override fun closeBackend() {
    backend.close()
  }

  companion object {
    // Cohere v2 can hallucinate non-English text on digital silence; skip decoding below threshold.
    internal const val SILENCE_FEATURE_ABS_MAX = 1.0f
    internal const val DEFAULT_MAX_SEQ_LEN = 1024
    private const val EMPTY_BRANCH_AVG_LOG_PROB = -10.0
    private const val DUAL_PROBE_MIN_TOKENS_FOR_EARLY_LOCK = 4
    private const val DUAL_PROBE_MIN_TOKENS_OTHER_BRANCH = 2
    private const val DUAL_PROBE_MIN_CHARS_FOR_EARLY_LOCK = 8
    private const val DUAL_PROBE_EARLY_LOCK_MARGIN = 0.25
    private const val DUAL_PROBE_AMBIGUOUS_MARGIN = 0.15
    private const val DUAL_PROBE_LOCK_SAMPLES = 32_000 // 2.0 s @ 16 kHz
    private const val DUAL_PROBE_HARD_LOCK_SAMPLES = 48_000 // 3.0 s @ 16 kHz

    internal fun computeTokenLogProb(
      logits: FloatArray,
      offset: Int,
      vocabSize: Int,
      tokenId: Int,
    ): Double {
      if (vocabSize <= 0 || tokenId < 0 || tokenId >= vocabSize) return EMPTY_BRANCH_AVG_LOG_PROB
      val end = min(logits.size, offset + vocabSize)
      val targetIdx = offset + tokenId
      if (offset < 0 || targetIdx >= end) return EMPTY_BRANCH_AVG_LOG_PROB
      val target = logits[targetIdx]
      if (!target.isFinite()) return EMPTY_BRANCH_AVG_LOG_PROB
      var maxLogit = Float.NEGATIVE_INFINITY
      for (i in offset until end) {
        val v = logits[i]
        if (v.isFinite() && v > maxLogit) maxLogit = v
      }
      if (!maxLogit.isFinite()) return EMPTY_BRANCH_AVG_LOG_PROB
      var sumExp = 0.0
      for (i in offset until end) {
        val v = logits[i]
        if (v.isFinite()) {
          sumExp += exp((v - maxLogit).toDouble())
        }
      }
      if (sumExp <= 0.0) return EMPTY_BRANCH_AVG_LOG_PROB
      return (target - maxLogit).toDouble() - ln(sumExp)
    }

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
