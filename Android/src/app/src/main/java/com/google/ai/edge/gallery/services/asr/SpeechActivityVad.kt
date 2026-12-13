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

import kotlin.math.abs
import kotlin.math.sqrt

/** Action emitted by [SpeechActivityVad] for each incoming 16 kHz microphone chunk. */
internal sealed interface SpeechVadDecision {
  /** Non-speech / silence / micro-transient: do not feed into the ASR decoder. */
  data object Skip : SpeechVadDecision

  /** Confirmed speech (or speech hangover): feed these chronological chunks into ASR. */
  data class Feed(val chunks: List<FloatArray>) : SpeechVadDecision

  /** Post-speech silence ceiling reached: finalize the current ASR stream and park idle. */
  data object EndSegment : SpeechVadDecision
}

/**
 * Acoustic voice-activity gate for continuous streaming ASR ([SpeechProcessorAsrService] in Live
 * Chat) to prevent non-speech sounds (e.g., swallowing/drinking, lip clicks, ambient noise, or
 * echo-cancelled digital zeros) from being fed into the TDT/RNN-T decoder and generating
 * hallucinated transcripts.
 */
internal class SpeechActivityVad(
  private val minSpeechRms: Float = DEFAULT_MIN_SPEECH_RMS,
  private val snrFactor: Float = DEFAULT_SNR_FACTOR,
  private val requiredOnsetChunks: Int = DEFAULT_REQUIRED_ONSET_CHUNKS,
  private val hangoverChunks: Int = DEFAULT_HANGOVER_CHUNKS,
  private val preRollChunks: Int = DEFAULT_PRE_ROLL_CHUNKS,
) {
  private enum class State {
    IDLE,
    ACTIVE,
  }

  private var state: State = State.IDLE
  private var noiseFloorRms: Float = INITIAL_NOISE_FLOOR_RMS
  private var consecutiveSpeechChunks: Int = 0
  private var silenceChunks: Int = 0
  private val preRoll = ArrayDeque<FloatArray>(preRollChunks + 2)

  val isActive: Boolean
    get() = state == State.ACTIVE

  fun reset() {
    state = State.IDLE
    noiseFloorRms = INITIAL_NOISE_FLOOR_RMS
    consecutiveSpeechChunks = 0
    silenceChunks = 0
    preRoll.clear()
  }

  fun processChunk(samples: FloatArray): SpeechVadDecision {
    if (samples.isEmpty()) {
      return SpeechVadDecision.Skip
    }

    val features = extractAcousticFeatures(samples)
    val energyThreshold = maxOf(minSpeechRms, noiseFloorRms * snrFactor)
    val isSpeechLike =
      features.rms >= energyThreshold &&
        features.zcr in MIN_SPEECH_ZCR..MAX_SPEECH_ZCR &&
        features.diffRatio in MIN_DIFF_RATIO..MAX_DIFF_RATIO &&
        features.crestFactor <= MAX_SPEECH_CREST_FACTOR

    return when (state) {
      State.IDLE -> {
        if (preRoll.size >= preRollChunks + requiredOnsetChunks) {
          preRoll.removeFirst()
        }
        preRoll.addLast(samples)

        if (!isSpeechLike) {
          consecutiveSpeechChunks = 0
          // Adapt ambient floor slowly on non-zero quiet room audio; skip digital zeros from AEC
          // gating so gated periods don't pull the noise floor down artificially.
          if (features.rms >= SILENCE_FLOOR_SAMPLE_MIN_RMS && features.rms <= MAX_NOISE_FLOOR_RMS) {
            noiseFloorRms =
              (noiseFloorRms * NOISE_FLOOR_EMA_KEEP + features.rms * NOISE_FLOOR_EMA_ALPHA)
                .coerceIn(MIN_NOISE_FLOOR_RMS, MAX_NOISE_FLOOR_RMS)
          }
          SpeechVadDecision.Skip
        } else {
          consecutiveSpeechChunks++
          if (consecutiveSpeechChunks >= requiredOnsetChunks) {
            state = State.ACTIVE
            silenceChunks = 0
            val toFeed = preRoll.toList()
            preRoll.clear()
            SpeechVadDecision.Feed(toFeed)
          } else {
            SpeechVadDecision.Skip
          }
        }
      }

      State.ACTIVE -> {
        if (isSpeechLike) {
          silenceChunks = 0
          SpeechVadDecision.Feed(listOf(samples))
        } else {
          silenceChunks++
          if (silenceChunks <= hangoverChunks) {
            SpeechVadDecision.Feed(listOf(samples))
          } else {
            state = State.IDLE
            consecutiveSpeechChunks = 0
            silenceChunks = 0
            preRoll.clear()
            SpeechVadDecision.EndSegment
          }
        }
      }
    }
  }

  internal data class AcousticFeatures(
    val rms: Float,
    val peak: Float,
    val crestFactor: Float,
    val zcr: Float,
    val diffRatio: Float,
  )

  internal fun extractAcousticFeatures(samples: FloatArray): AcousticFeatures {
    val n = samples.size
    var sumSquares = 0.0
    var diffSumSquares = 0.0
    var peak = 0f
    var crossings = 0
    var prevSign = 0

    for (i in 0 until n) {
      val s = samples[i]
      val mag = abs(s)
      if (mag > peak) peak = mag
      sumSquares += (s * s).toDouble()
      if (i > 0) {
        val d = s - samples[i - 1]
        diffSumSquares += (d * d).toDouble()
      }
      if (mag > ZCR_HYSTERESIS_DEADBAND) {
        val sign = if (s > 0f) 1 else -1
        if (prevSign != 0 && sign != prevSign) {
          crossings++
        }
        prevSign = sign
      }
    }

    val rms = sqrt(sumSquares / n).toFloat()
    val diffRms = if (n > 1) sqrt(diffSumSquares / (n - 1)).toFloat() else 0f
    val crestFactor = if (rms > 1e-6f) peak / rms else 0f
    val zcr = if (n > 1) crossings.toFloat() / (n - 1).toFloat() else 0f
    val diffRatio = if (rms > 1e-6f) diffRms / rms else 0f
    return AcousticFeatures(
      rms = rms,
      peak = peak,
      crestFactor = crestFactor,
      zcr = zcr,
      diffRatio = diffRatio,
    )
  }

  companion object {
    // -38.4 dBFS baseline: excludes quiet room/breathing noise while keeping soft speech.
    const val DEFAULT_MIN_SPEECH_RMS = 0.012f
    const val DEFAULT_SNR_FACTOR = 2.4f
    // Require >= 2 consecutive 100 ms chunks (200 ms) so short gulps/clicks never open ASR.
    const val DEFAULT_REQUIRED_ONSET_CHUNKS = 2
    const val DEFAULT_HANGOVER_CHUNKS = 5
    const val DEFAULT_PRE_ROLL_CHUNKS = 2

    private const val INITIAL_NOISE_FLOOR_RMS = 0.004f
    private const val MIN_NOISE_FLOOR_RMS = 0.002f
    private const val MAX_NOISE_FLOOR_RMS = 0.025f
    private const val SILENCE_FLOOR_SAMPLE_MIN_RMS = 0.0005f
    private const val NOISE_FLOOR_EMA_KEEP = 0.94f
    private const val NOISE_FLOOR_EMA_ALPHA = 0.06f
    private const val ZCR_HYSTERESIS_DEADBAND = 0.002f

    // Vocal formants / voiced speech characteristics at 16 kHz.
    private const val MIN_SPEECH_ZCR = 0.015f
    private const val MAX_SPEECH_ZCR = 0.42f
    private const val MIN_DIFF_RATIO = 0.08f
    private const val MAX_DIFF_RATIO = 1.32f
    private const val MAX_SPEECH_CREST_FACTOR = 6.8f
  }
}
