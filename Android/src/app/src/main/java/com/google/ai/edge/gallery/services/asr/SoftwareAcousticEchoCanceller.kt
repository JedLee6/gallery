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

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Snapshot of active TTS playback and speaker routing used by [SoftwareAcousticEchoCanceller] to
 * decide between transparent pass-through, NLMS adaptive cancellation + residual suppression, and
 * speakerphone DirectPlayback gating.
 */
internal data class EchoSuppressionState(
  val isBuiltInSpeakerActive: Boolean = true,
  val speakerVolumeRatio: Float = 0.75f,
  val isPcmPlaybackActive: Boolean = false,
  val isDirectPlaybackActive: Boolean = false,
  val msSinceTtsStopped: Long = Long.MAX_VALUE,
  val isHardwareAecEnabled: Boolean = false,
) {
  val isInEchoDrainTail: Boolean
    get() = msSinceTtsStopped in 0L until DIRECT_PLAYBACK_ECHO_DRAIN_MS

  val isTtsAudioActiveOrDraining: Boolean
    get() = isPcmPlaybackActive || isDirectPlaybackActive || isInEchoDrainTail

  companion object {
    const val DIRECT_PLAYBACK_ECHO_DRAIN_MS = 400L
  }
}

/**
 * Delay-compensating Normalized Least Mean Squares (NLMS) acoustic echo canceller and residual echo
 * suppressor operating at 16 kHz mono float PCM, paired with a speaker-bleed echo gate for
 * `DirectPlayback` TTS engines where digital far-end PCM is not exposed.
 *
 * Thread-safe across concurrent TTS playback writer threads and ASR capture reader threads.
 */
internal class SoftwareAcousticEchoCanceller(
  private val filterLength: Int = DEFAULT_FILTER_TAPS,
  private val stepSize: Float = DEFAULT_NLMS_STEP_SIZE,
) {
  private val lock = Any()
  private val refRing = FloatArray(REF_RING_CAPACITY)
  private var refWritePos = 0
  private var totalRefSamples = 0L
  private var estimatedTrackDelaySamples = DEFAULT_TRACK_DELAY_SAMPLES
  private var trackedEchoLag = DEFAULT_TRACK_DELAY_SAMPLES
  private var hasLockedLag = false

  private val weights = FloatArray(filterLength)
  private var estimatedEchoCoupling = 0.5f
  private var pureEchoHangoverFrames = 0

  /** Clears all far-end reference history and adaptive filter weights. */
  fun reset() {
    synchronized(lock) {
      refRing.fill(0f)
      refWritePos = 0
      totalRefSamples = 0L
      estimatedTrackDelaySamples = DEFAULT_TRACK_DELAY_SAMPLES
      trackedEchoLag = DEFAULT_TRACK_DELAY_SAMPLES
      hasLockedLag = false
      weights.fill(0f)
      estimatedEchoCoupling = 0.5f
      pureEchoHangoverFrames = 0
    }
  }

  /**
   * Resamples 24 kHz mono signed 16-bit LE PCM TTS playback into the 16 kHz far-end reference ring
   * buffer.
   */
  fun pushReferencePcm16At24k(
    pcmBytes: ByteArray,
    lengthBytes: Int,
    playbackDelaySamples16k: Int = DEFAULT_TRACK_DELAY_SAMPLES,
  ) {
    val sampleCount24k = lengthBytes / Short.SIZE_BYTES
    if (sampleCount24k <= 0) return
    synchronized(lock) {
      estimatedTrackDelaySamples = playbackDelaySamples16k.coerceIn(0, MAX_SEARCH_LAG_SAMPLES)
      var i = 0
      while (i < sampleCount24k) {
        val s0 = readPcm16Sample(pcmBytes, i)
        writeRefSampleLocked(s0)
        if (i + 2 < sampleCount24k) {
          val s1 = readPcm16Sample(pcmBytes, i + 1)
          val s2 = readPcm16Sample(pcmBytes, i + 2)
          writeRefSampleLocked(0.5f * (s1 + s2))
        } else if (i + 1 < sampleCount24k) {
          writeRefSampleLocked(readPcm16Sample(pcmBytes, i + 1))
        }
        i += 3
      }
    }
  }

  /** Pushes 16 kHz float far-end reference samples directly (for JVM unit testing & direct callers). */
  fun pushReferenceSamplesAt16k(
    samples: FloatArray,
    count: Int = samples.size,
    playbackDelaySamples16k: Int = DEFAULT_TRACK_DELAY_SAMPLES,
  ) {
    if (count <= 0) return
    synchronized(lock) {
      estimatedTrackDelaySamples = playbackDelaySamples16k.coerceIn(0, MAX_SEARCH_LAG_SAMPLES)
      for (i in 0 until count) {
        writeRefSampleLocked(samples[i])
      }
    }
  }

  /**
   * Processes a 16 kHz microphone frame in-place, removing TTS speaker echo before ASR inference.
   *
   * Returns `true` if echo suppression muted/attenuated the frame (so callers can zero amplitude).
   */
  fun processMicFrame(samples: FloatArray, count: Int = samples.size, state: EchoSuppressionState): Boolean {
    if (count <= 0) return false
    if (!state.isBuiltInSpeakerActive || !state.isTtsAudioActiveOrDraining) {
      synchronized(lock) { pureEchoHangoverFrames = 0 }
      return false
    }

    synchronized(lock) {
      // Case 1: No digital far-end PCM reference is available (DirectPlayback TTS or initial ~100ms
      // warm-up buffer). Keep mic audio flowing through hardware AEC and LiveChatBargeInEvaluator
      // rather than zeroing it out, so voice barge-in works continuously while TTS speaks.
      val hasUsableRef = state.isPcmPlaybackActive && totalRefSamples >= count + filterLength
      if (!hasUsableRef) {
        return false
      }

      // Case 2: Streaming PCM TTS (Kokoro, PocketTTS, Phonon) — run delay-aligned NLMS +
      // nonlinear residual echo suppression.
      val rawMicRms = computeRms(samples, count)
      if (rawMicRms < SILENCE_RMS_THRESHOLD) {
        return false
      }

      val (bestLag, bestCorr, alignedRefRms) = findBestEchoLagLocked(samples, count)
      if (alignedRefRms < SILENCE_RMS_THRESHOLD) {
        // Far-end TTS is currently silent (pause between words); allow post-echo hangover to clear.
        if (pureEchoHangoverFrames > 0) {
          pureEchoHangoverFrames--
          samples.fill(0f, 0, count)
          return true
        }
        return false
      }

      if (bestCorr >= LAG_LOCK_CORRELATION_THRESHOLD || !hasLockedLag) {
        trackedEchoLag = bestLag
        hasLockedLag = true
      }

      // When hardware AEC is active on the device and already kept mic-to-TTS correlation low,
      // skip NLMS adaptation/subtraction completely so the user's voice passes untouched without
      // adaptive-filter distortion or attenuation.
      if (state.isHardwareAecEnabled && bestCorr < HW_AEC_RESIDUAL_CORR_THRESHOLD) {
        pureEchoHangoverFrames = 0
        return false
      }

      val residual = FloatArray(count)
      // Extract the contiguous delayed far-end window in chronological order once per frame so the
      // inner NLMS tap loop operates purely on sequential array indices without ring modulo calls.
      val refHistoryLen = count + filterLength - 1
      val refChronological = FloatArray(refHistoryLen)
      val oldestLag = (count - 1) + trackedEchoLag + (filterLength - 1)
      for (idx in 0 until refHistoryLen) {
        refChronological[idx] = readDelayedRefLocked(oldestLag - idx)
      }

      var refPower = 0f
      for (k in 0 until filterLength) {
        val s = refChronological[k]
        refPower += s * s
      }

      var resEnergySum = 0.0
      val expectedBleed = alignedRefRms * estimatedEchoCoupling.coerceAtLeast(0.25f)
      val likelyDoubleTalk =
        rawMicRms > maxOf(DOUBLE_TALK_MIN_RMS, expectedBleed * DOUBLE_TALK_ADAPT_RATIO) &&
          bestCorr < DOUBLE_TALK_MAX_CORR

      for (n in 0 until count) {
        val micSample = samples[n]
        if (n > 0) {
          val dropped = refChronological[n - 1]
          val added = refChronological[n + filterLength - 1]
          refPower = (refPower - dropped * dropped + added * added).coerceAtLeast(0f)
        }

        // Vector x(n): refChronological[n + filterLength - 1] .. refChronological[n]
        val endIdx = n + filterLength - 1
        var echoEstimate = 0f
        for (k in 0 until filterLength) {
          echoEstimate += weights[k] * refChronological[endIdx - k]
        }
        val err = micSample - echoEstimate
        residual[n] = err
        resEnergySum += (err * err).toDouble()

        if (!likelyDoubleTalk && refPower > NLMS_REGULARIZATION) {
          val muOverNorm = stepSize / (refPower + NLMS_REGULARIZATION)
          for (k in 0 until filterLength) {
            val updated = weights[k] + muOverNorm * err * refChronological[endIdx - k]
            weights[k] = updated.coerceIn(-MAX_WEIGHT, MAX_WEIGHT)
          }
        }
      }

      val resRms = sqrt(resEnergySum / count).toFloat()
      val erle = if (rawMicRms > 0f) (1f - (resRms / rawMicRms)).coerceIn(0f, 1f) else 0f
      val resEnergyFull = resEnergySum.coerceAtLeast(0.0)
      val (resCorr, _) =
        evaluateLagCorrelationLocked(residual, count, resEnergyFull, trackedEchoLag, decimate = 2)

      // Suppress ONLY when post-NLMS residual is genuinely pure echo:
      // 1) NLMS drove residual down to quiet floor while pre-NLMS mic correlated with TTS / ERLE, OR
      // 2) Post-NLMS residual itself still strongly correlates with far-end TTS (uncancelled speaker
      //    bleed) and does not contain louder uncorrelated user double-talk.
      // Crucially, uncorrelated double-talk (user speaking over TTS, even at normal volume)
      // keeps low `resCorr` and passes the NLMS-cleaned residual straight to ASR for barge-in.
      val cancelledToQuietFloor =
        resRms <
          (if (state.isHardwareAecEnabled) HW_AEC_QUIET_FLOOR_RMS else PURE_ECHO_RESIDUAL_FLOOR_RMS) &&
          (bestCorr >= ECHO_CORR_SUPPRESS_THRESHOLD || erle >= ECHO_ERLE_SUPPRESS_THRESHOLD)
      val highErleClippedEcho =
        erle >= HIGH_ERLE_CLIPPED_ECHO_THRESHOLD &&
          bestCorr >= HIGH_CORR_CLIPPED_ECHO_THRESHOLD &&
          resRms < MAX_CLIPPED_HARMONIC_RESIDUAL_RMS
      val residualStillPureEcho =
        resCorr >=
          (if (state.isHardwareAecEnabled) HW_AEC_POST_RESIDUAL_CORR_THRESHOLD else RESIDUAL_CORR_SUPPRESS_THRESHOLD)
      val isPureEchoFrame = cancelledToQuietFloor || highErleClippedEcho || residualStillPureEcho

      if (isPureEchoFrame) {
        val observedCoupling = (rawMicRms / alignedRefRms).coerceIn(0.15f, 3.0f)
        estimatedEchoCoupling = estimatedEchoCoupling * 0.85f + observedCoupling * 0.15f
        pureEchoHangoverFrames = ECHO_HANGOVER_FRAMES
        samples.fill(0f, 0, count)
        return true
      }

      // Double-talk detected (user speaking over TTS): pass NLMS-cleaned residual immediately so
      // ASR captures user words for barge-in without waiting.
      pureEchoHangoverFrames = 0
      for (n in 0 until count) {
        samples[n] = residual[n].coerceIn(-1f, 1f)
      }
      return false
    }
  }

  private fun writeRefSampleLocked(sample: Float) {
    refRing[refWritePos] = sample.coerceIn(-1f, 1f)
    refWritePos = (refWritePos + 1) % REF_RING_CAPACITY
    totalRefSamples++
  }

  private fun readDelayedRefLocked(lagFromLatest: Int): Float {
    if (lagFromLatest < 0 || lagFromLatest >= REF_RING_CAPACITY || lagFromLatest >= totalRefSamples) {
      return 0f
    }
    var idx = refWritePos - 1 - lagFromLatest
    if (idx < 0) idx += REF_RING_CAPACITY
    return refRing[idx]
  }

  private fun findBestEchoLagLocked(mic: FloatArray, count: Int): LagEstimate {
    val maxValidLag =
      min(MAX_SEARCH_LAG_SAMPLES, (totalRefSamples - count - filterLength).toInt())
        .coerceAtLeast(0)
    val center = estimatedTrackDelaySamples.coerceIn(0, maxValidLag)
    val minSearch = max(0, center - LAG_SEARCH_RADIUS_SAMPLES)
    val maxSearch = min(maxValidLag, center + LAG_SEARCH_RADIUS_SAMPLES)

    val micNorm = computeEnergy(mic, count)
    if (micNorm <= 1e-8) {
      return LagEstimate(center, 0f, 0f)
    }

    var bestLag = center
    var bestCorr = -1f
    var bestRefRms = 0f

    // Coarse search across search window, then fine search around peak.
    var lag = minSearch
    while (lag <= maxSearch) {
      val (corr, refRms) = evaluateLagCorrelationLocked(mic, count, micNorm, lag, decimate = 4)
      if (corr > bestCorr) {
        bestCorr = corr
        bestLag = lag
        bestRefRms = refRms
      }
      lag += COARSE_LAG_STEP
    }

    val fineStart = max(minSearch, bestLag - COARSE_LAG_STEP)
    val fineEnd = min(maxSearch, bestLag + COARSE_LAG_STEP)
    for (fineLag in fineStart..fineEnd) {
      val (corr, refRms) = evaluateLagCorrelationLocked(mic, count, micNorm, fineLag, decimate = 2)
      if (corr > bestCorr) {
        bestCorr = corr
        bestLag = fineLag
        bestRefRms = refRms
      }
    }
    return LagEstimate(bestLag, bestCorr.coerceAtLeast(0f), bestRefRms)
  }

  private fun evaluateLagCorrelationLocked(
    mic: FloatArray,
    count: Int,
    micEnergyFull: Double,
    lag: Int,
    decimate: Int,
  ): Pair<Float, Float> {
    var dot = 0.0
    var refEnergy = 0.0
    var micSubEnergy = 0.0
    var n = 0
    while (n < count) {
      val refSample = readDelayedRefLocked((count - 1 - n) + lag)
      val micSample = mic[n]
      dot += (micSample * refSample).toDouble()
      refEnergy += (refSample * refSample).toDouble()
      micSubEnergy += (micSample * micSample).toDouble()
      n += decimate
    }
    val sampleCount = ((count + decimate - 1) / decimate).coerceAtLeast(1)
    val refRms = sqrt(refEnergy / sampleCount).toFloat()
    val denom = sqrt(micSubEnergy * refEnergy)
    val corr = if (denom > 1e-7 && micEnergyFull > 1e-7) abs(dot / denom).toFloat() else 0f
    return corr to refRms
  }

  private data class LagEstimate(val lag: Int, val correlation: Float, val refRms: Float)

  private fun readPcm16Sample(bytes: ByteArray, sampleIndex: Int): Float {
    val lo = bytes[sampleIndex * 2].toInt() and 0xFF
    val hi = bytes[sampleIndex * 2 + 1].toInt()
    return ((hi shl 8) or lo).toShort() / SHORT_NORMALIZATION_DIVISOR
  }

  private fun computeRms(samples: FloatArray, count: Int): Float =
    sqrt(computeEnergy(samples, count) / count.coerceAtLeast(1)).toFloat()

  private fun computeEnergy(samples: FloatArray, count: Int): Double {
    var sum = 0.0
    for (i in 0 until count) {
      val s = samples[i]
      sum += (s * s).toDouble()
    }
    return sum
  }

  companion object {
    const val SAMPLE_RATE_16K = 16_000
    const val DEFAULT_FILTER_TAPS = 128
    const val DEFAULT_NLMS_STEP_SIZE = 0.45f
    const val DEFAULT_TRACK_DELAY_SAMPLES = 1_280 // 80 ms initial AudioTrack-to-mic lag

    private const val REF_RING_CAPACITY = SAMPLE_RATE_16K * 3 // 3.0 s circular buffer
    private const val MAX_SEARCH_LAG_SAMPLES = 19_200 // 1200 ms
    private const val LAG_SEARCH_RADIUS_SAMPLES = 2_000 // +/- 125 ms
    private const val COARSE_LAG_STEP = 16
    private const val SHORT_NORMALIZATION_DIVISOR = 32768.0f

    private const val SILENCE_RMS_THRESHOLD = 0.002f
    private const val LAG_LOCK_CORRELATION_THRESHOLD = 0.25f
    private const val NLMS_REGULARIZATION = 1e-3f
    private const val MAX_WEIGHT = 4.0f

    private const val DOUBLE_TALK_MIN_RMS = 0.055f
    private const val DOUBLE_TALK_ADAPT_RATIO = 1.3f
    private const val DOUBLE_TALK_MAX_CORR = 0.42f

    private const val PURE_ECHO_RESIDUAL_FLOOR_RMS = 0.025f
    private const val HW_AEC_QUIET_FLOOR_RMS = 0.014f
    private const val HW_AEC_RESIDUAL_CORR_THRESHOLD = 0.35f
    private const val HW_AEC_POST_RESIDUAL_CORR_THRESHOLD = 0.55f
    private const val ECHO_CORR_SUPPRESS_THRESHOLD = 0.25f
    private const val ECHO_ERLE_SUPPRESS_THRESHOLD = 0.25f
    private const val HIGH_ERLE_CLIPPED_ECHO_THRESHOLD = 0.60f
    private const val HIGH_CORR_CLIPPED_ECHO_THRESHOLD = 0.45f
    private const val MAX_CLIPPED_HARMONIC_RESIDUAL_RMS = 0.08f
    private const val RESIDUAL_CORR_SUPPRESS_THRESHOLD = 0.38f
    private const val ECHO_HANGOVER_FRAMES = 1
  }
}

/**
 * Process-scoped audio bridge connecting Live Chat TTS playback, speaker routing, and all
 * echo-cancelled ASR audio capture pipelines.
 */
internal object LiveChatEchoCancellationBridge {
  private const val SHORT_SCALE = 32767.0f
  private const val SHORT_NEG_DIVISOR = 32768.0f
  private const val ROUTE_PROBE_INTERVAL_MS = 1_000L

  private val canceller = SoftwareAcousticEchoCanceller()
  private val routeProbeRef = AtomicReference<(() -> Pair<Boolean, Float>)?>(null)
  private val processedPcm16ListenerRef = AtomicReference<((ByteArray, Int, Float) -> Unit)?>(null)

  @Volatile private var isBuiltInSpeakerActive: Boolean = true
  @Volatile private var speakerVolumeRatio: Float = 0.75f
  @Volatile private var isPcmPlaybackActive: Boolean = false
  @Volatile private var isDirectPlaybackActive: Boolean = false
  @Volatile private var lastTtsStoppedElapsedMs: Long = 0L
  @Volatile private var lastRouteProbeMs: Long = 0L

  fun registerRouteProbe(probe: (() -> Pair<Boolean, Float>)?) {
    routeProbeRef.set(probe)
    if (probe != null) {
      refreshRouteFromProbe(force = true)
    }
  }

  /**
   * Registers an optional observer receiving post-AEC 16 kHz mono PCM16 LE mic frames along with
   * their calibrated normalized amplitude whenever echo suppression did not gate the frame.
   */
  fun setProcessedPcm16Listener(listener: ((ByteArray, Int, Float) -> Unit)?) {
    processedPcm16ListenerRef.set(listener)
  }

  fun updateAudioRouteState(isBuiltInSpeaker: Boolean, volumeRatio: Float) {
    isBuiltInSpeakerActive = isBuiltInSpeaker
    speakerVolumeRatio = volumeRatio.coerceIn(0f, 1f)
    lastRouteProbeMs = SystemClock.elapsedRealtime()
  }

  fun pushTtsPcm16At24k(
    pcmBytes: ByteArray,
    lengthBytes: Int = pcmBytes.size,
    playbackDelaySamples16k: Int = SoftwareAcousticEchoCanceller.DEFAULT_TRACK_DELAY_SAMPLES,
  ) {
    isPcmPlaybackActive = true
    canceller.pushReferencePcm16At24k(pcmBytes, lengthBytes, playbackDelaySamples16k)
  }

  fun setDirectPlaybackActive(active: Boolean) {
    if (active) {
      isDirectPlaybackActive = true
    } else if (isDirectPlaybackActive) {
      isDirectPlaybackActive = false
      lastTtsStoppedElapsedMs = SystemClock.elapsedRealtime()
    }
  }

  fun onPcmPlaybackStopped() {
    if (isPcmPlaybackActive) {
      isPcmPlaybackActive = false
      lastTtsStoppedElapsedMs = SystemClock.elapsedRealtime()
    }
  }

  fun onTtsPlaybackStopped() {
    val wasPlaying = isPcmPlaybackActive || isDirectPlaybackActive
    isPcmPlaybackActive = false
    isDirectPlaybackActive = false
    if (wasPlaying) {
      lastTtsStoppedElapsedMs = SystemClock.elapsedRealtime()
    }
  }

  fun resetAll() {
    isPcmPlaybackActive = false
    isDirectPlaybackActive = false
    lastTtsStoppedElapsedMs = 0L
    canceller.reset()
  }

  /**
   * Filters a 16 kHz mono float mic frame in-place for `enableEchoCancellation = true` streams,
   * returning the calibrated normalized amplitude `[0f, 1f]` after echo cancellation.
   */
  fun processMicSamplesInPlace(
    samples: FloatArray,
    count: Int = samples.size,
    isHardwareAecEnabled: Boolean = false,
  ): Float {
    if (count <= 0) return 0f
    val state = snapshotState(isHardwareAecEnabled)
    val suppressed = canceller.processMicFrame(samples, count, state)
    if (suppressed) return 0f
    val slice = if (count == samples.size) samples else samples.copyOf(count)
    val amplitude = AsrAmplitudeNormalizer.normalizePcmSamples(slice)
    val listener = processedPcm16ListenerRef.get()
    if (listener != null) {
      val pcm16 = ByteArray(count * Short.SIZE_BYTES)
      for (i in 0 until count) {
        writeFloatSampleToPcm16(samples[i], pcm16, i * Short.SIZE_BYTES)
      }
      listener.invoke(pcm16, pcm16.size, amplitude)
    }
    return amplitude
  }

  /**
   * Filters a 16 kHz mono 16-bit LE PCM mic buffer in-place for `enableEchoCancellation = true`
   * streams, returning the calibrated normalized amplitude `[0f, 1f]` after echo cancellation.
   */
  fun processPcm16BytesInPlace(
    buffer: ByteArray,
    lengthBytes: Int,
    isHardwareAecEnabled: Boolean = false,
  ): Float {
    val sampleCount = lengthBytes / Short.SIZE_BYTES
    if (sampleCount <= 0) return 0f
    val floats = FloatArray(sampleCount) { i ->
      val lo = buffer[i * 2].toInt() and 0xFF
      val hi = buffer[i * 2 + 1].toInt()
      ((hi shl 8) or lo).toShort() / SHORT_NEG_DIVISOR
    }
    val state = snapshotState(isHardwareAecEnabled)
    val suppressed = canceller.processMicFrame(floats, sampleCount, state)
    if (suppressed) {
      buffer.fill(0, 0, lengthBytes)
      return 0f
    }
    for (i in 0 until sampleCount) {
      writeFloatSampleToPcm16(floats[i], buffer, i * Short.SIZE_BYTES)
    }
    val amplitude = AsrAmplitudeNormalizer.normalizePcmSamples(floats)
    processedPcm16ListenerRef.get()?.invoke(buffer, sampleCount * Short.SIZE_BYTES, amplitude)
    return amplitude
  }

  private fun writeFloatSampleToPcm16(sample: Float, out: ByteArray, byteOffset: Int) {
    val s =
      (sample.coerceIn(-1f, 1f) * SHORT_SCALE)
        .toInt()
        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
    out[byteOffset] = (s and 0xFF).toByte()
    out[byteOffset + 1] = ((s shr 8) and 0xFF).toByte()
  }

  internal fun snapshotState(isHardwareAecEnabled: Boolean = false): EchoSuppressionState {
    refreshRouteFromProbe(force = false)
    val now = SystemClock.elapsedRealtime()
    val stoppedAt = lastTtsStoppedElapsedMs
    val sinceStopped = if (stoppedAt > 0L) (now - stoppedAt).coerceAtLeast(0L) else Long.MAX_VALUE
    return EchoSuppressionState(
      isBuiltInSpeakerActive = isBuiltInSpeakerActive,
      speakerVolumeRatio = speakerVolumeRatio,
      isPcmPlaybackActive = isPcmPlaybackActive,
      isDirectPlaybackActive = isDirectPlaybackActive,
      msSinceTtsStopped = sinceStopped,
      isHardwareAecEnabled = isHardwareAecEnabled,
    )
  }

  private fun refreshRouteFromProbe(force: Boolean) {
    val probe = routeProbeRef.get() ?: return
    val now = SystemClock.elapsedRealtime()
    if (!force && (now - lastRouteProbeMs) < ROUTE_PROBE_INTERVAL_MS) return
    lastRouteProbeMs = now
    runCatching { probe.invoke() }.getOrNull()?.let { (speaker, volRatio) ->
      isBuiltInSpeakerActive = speaker
      speakerVolumeRatio = volRatio.coerceIn(0f, 1f)
    }
  }
}
