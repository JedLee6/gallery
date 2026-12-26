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

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Extracted NeMo-style log-mel spectrogram features in `[1, nMels, numFrames]` row-major layout.
 *
 * @property data Normalized feature buffer of length `nMels * numFrames`.
 * @property nMels Number of mel filterbank bins (128 for Cohere, Parakeet v3, and Canary).
 * @property numFrames Number of time frames in [data].
 * @property validFrames Number of non-padded speech frames (`samples.size / hopLength`).
 * @property maxAbsValue Maximum absolute feature value across valid frames (used for silence gating).
 */
internal class NemoMelFeatures(
  val data: FloatArray,
  val nMels: Int,
  val numFrames: Int,
  val validFrames: Int,
  val maxAbsValue: Float,
)

/**
 * Computes 16 kHz NeMo 128-bin Slaney log-mel spectrograms (`preemph=0.97`, `n_fft=512`,
 * `win_length=400`, `hop_length=160`, `ln(mel + 2^-24)`, per-feature sample-variance normalization)
 * matching `onnx-asr`'s `NemoPreprocessor` and `kaldi-native-fbank`'s `OnlineNemoFbank`.
 */
internal class NemoMelExtractor(val nMels: Int = DEFAULT_N_MELS) {

  private val nFreqs = N_FFT / 2 + 1 // 257
  private val filterbank = buildSlaneyMelFilterbank(nMels)
  private val paddedWindow = buildPaddedHannWindow()
  private val fftCos = DoubleArray(N_FFT / 2) { k -> cos(-2.0 * PI * k / N_FFT) }
  private val fftSin = DoubleArray(N_FFT / 2) { k -> sin(-2.0 * PI * k / N_FFT) }
  private val bitReversed = buildBitReversalTable(N_FFT)

  private val fftReal = DoubleArray(N_FFT)
  private val fftImag = DoubleArray(N_FFT)
  private val powerFrame = FloatArray(nFreqs)

  /**
   * Extracts normalized log-mel features for 16 kHz mono [samples] in `[-1f, 1f]`.
   *
   * When [includeTrailingFrame] is `true`, emits the full centered-STFT frame count
   * `samples.size / hopLength + 1` (with any frame `>= validFrames` zeroed, matching `onnx-asr`).
   * When `false`, emits only the `validFrames` active frames (matching `sherpa-onnx` encoders that
   * take no explicit `length` mask).
   */
  fun extract(samples: FloatArray, includeTrailingFrame: Boolean = true): NemoMelFeatures {
    if (samples.isEmpty()) {
      return NemoMelFeatures(
        data = FloatArray(nMels),
        nMels = nMels,
        numFrames = 1,
        validFrames = 0,
        maxAbsValue = 0f,
      )
    }

    val preemph = FloatArray(samples.size)
    preemph[0] = samples[0]
    for (i in 1 until samples.size) {
      preemph[i] = samples[i] - PREEMPH_COEFF * samples[i - 1]
    }

    val padRadius = N_FFT / 2 // 256
    val rawFrames = samples.size / HOP_LENGTH + 1
    val validFrames = (samples.size / HOP_LENGTH).coerceIn(1, rawFrames)
    val totalFrames = if (includeTrailingFrame) rawFrames else validFrames

    val logMel = FloatArray(nMels * totalFrames)

    for (frameIdx in 0 until validFrames) {
      val base = frameIdx * HOP_LENGTH
      for (n in 0 until N_FFT) {
        val sampleIdx = base + n - padRadius
        val s = if (sampleIdx in preemph.indices) preemph[sampleIdx].toDouble() else 0.0
        fftReal[n] = s * paddedWindow[n]
        fftImag[n] = 0.0
      }

      fftRadix2(fftReal, fftImag)

      for (k in 0 until nFreqs) {
        val re = fftReal[k]
        val im = fftImag[k]
        powerFrame[k] = (re * re + im * im).toFloat()
      }

      for (m in 0 until nMels) {
        val fbRow = filterbank[m]
        var sum = 0.0f
        for (k in 0 until nFreqs) {
          sum += fbRow[k] * powerFrame[k]
        }
        val guarded = (sum + LOG_ZERO_GUARD).coerceAtLeast(LOG_ZERO_GUARD)
        logMel[m * totalFrames + frameIdx] = ln(guarded.toDouble()).toFloat()
      }
    }

    // Per-feature normalization across validFrames using sample variance (N - 1).
    var maxAbs = 0f
    for (m in 0 until nMels) {
      val rowOffset = m * totalFrames
      var sum = 0.0
      for (t in 0 until validFrames) {
        sum += logMel[rowOffset + t]
      }
      val mean = (sum / validFrames).toFloat()

      var sumSq = 0.0
      for (t in 0 until validFrames) {
        val diff = logMel[rowOffset + t] - mean
        sumSq += diff * diff
      }
      val variance = if (validFrames > 1) (sumSq / (validFrames - 1)).toFloat() else 0f
      val denom = sqrt(variance) + NORM_EPS

      for (t in 0 until validFrames) {
        val normVal = (logMel[rowOffset + t] - mean) / denom
        logMel[rowOffset + t] = normVal
        val absVal = if (normVal < 0f) -normVal else normVal
        if (absVal > maxAbs) maxAbs = absVal
      }
      for (t in validFrames until totalFrames) {
        logMel[rowOffset + t] = 0f
      }
    }

    return NemoMelFeatures(
      data = logMel,
      nMels = nMels,
      numFrames = totalFrames,
      validFrames = validFrames,
      maxAbsValue = maxAbs,
    )
  }

  private fun fftRadix2(real: DoubleArray, imag: DoubleArray) {
    for (i in 0 until N_FFT) {
      val j = bitReversed[i]
      if (i < j) {
        val tr = real[i]
        real[i] = real[j]
        real[j] = tr
        val ti = imag[i]
        imag[i] = imag[j]
        imag[j] = ti
      }
    }

    var halfSize = 1
    while (halfSize < N_FFT) {
      val step = halfSize * 2
      val tableStep = N_FFT / step
      for (start in 0 until N_FFT step step) {
        var twiddleIdx = 0
        for (k in start until start + halfSize) {
          val wr = fftCos[twiddleIdx]
          val wi = fftSin[twiddleIdx]
          val oddIdx = k + halfSize
          val oddR = real[oddIdx] * wr - imag[oddIdx] * wi
          val oddI = real[oddIdx] * wi + imag[oddIdx] * wr
          val evenR = real[k]
          val evenI = imag[k]
          real[k] = evenR + oddR
          imag[k] = evenI + oddI
          real[oddIdx] = evenR - oddR
          imag[oddIdx] = evenI - oddI
          twiddleIdx += tableStep
        }
      }
      halfSize = step
    }
  }

  companion object {
    const val SAMPLE_RATE_HZ = 16_000
    const val DEFAULT_N_MELS = 128
    private const val N_FFT = 512
    private const val WIN_LENGTH = 400
    private const val HOP_LENGTH = 160
    private const val PREEMPH_COEFF = 0.97f
    private const val LOG_ZERO_GUARD = 1.0f / (1 shl 24) // 2^-24
    private const val NORM_EPS = 1e-5f
    private const val FLOAT32_EPS = 1.1920929e-7

    internal fun buildPaddedHannWindow(): DoubleArray {
      val win = DoubleArray(N_FFT)
      val pad = (N_FFT - WIN_LENGTH) / 2 // 56
      for (i in 0 until WIN_LENGTH) {
        win[pad + i] = 0.5 * (1.0 - cos(2.0 * PI * i.toDouble() / (WIN_LENGTH - 1).toDouble()))
      }
      return win
    }

    internal fun hzToMelSlaney(freqHz: Double): Double {
      return if (freqHz < 1000.0) {
        3.0 * freqHz / 200.0
      } else {
        15.0 + 27.0 * ln(freqHz / 1000.0 + FLOAT32_EPS) / ln(6.4)
      }
    }

    internal fun melToHzSlaney(mel: Double): Double {
      return if (mel < 15.0) {
        200.0 * mel / 3.0
      } else {
        1000.0 * 6.4.pow((mel - 15.0) / 27.0)
      }
    }

    internal fun buildSlaneyMelFilterbank(nMels: Int): Array<FloatArray> {
      val nFreqs = N_FFT / 2 + 1
      val fMax = SAMPLE_RATE_HZ / 2.0
      val fftFreqs = DoubleArray(nFreqs) { i -> fMax * i / (nFreqs - 1) }
      val melMin = hzToMelSlaney(0.0)
      val melMax = hzToMelSlaney(fMax)
      val hzPts =
        DoubleArray(nMels + 2) { i ->
          val m = melMin + (melMax - melMin) * i / (nMels + 1)
          melToHzSlaney(m)
        }
      return Array(nMels) { m ->
        val lower = hzPts[m]
        val center = hzPts[m + 1]
        val upper = hzPts[m + 2]
        val cMinusL = maxOf(center - lower, 1e-12)
        val uMinusC = maxOf(upper - center, 1e-12)
        val enorm = 2.0 / maxOf(upper - lower, 1e-12)
        FloatArray(nFreqs) { k ->
          val f = fftFreqs[k]
          val upSlope = (f - lower) / cMinusL
          val downSlope = (upper - f) / uMinusC
          val tri = maxOf(0.0, minOf(upSlope, downSlope))
          (tri * enorm).toFloat()
        }
      }
    }

    private fun buildBitReversalTable(n: Int): IntArray {
      val bits = Integer.numberOfTrailingZeros(n)
      return IntArray(n) { i ->
        var x = i
        var rev = 0
        for (b in 0 until bits) {
          rev = (rev shl 1) or (x and 1)
          x = x ushr 1
        }
        rev
      }
    }
  }
}
