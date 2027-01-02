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

package com.google.ai.edge.gallery.customtasks.livechat.models

import kotlin.math.roundToLong

/** Visual phase of the live ASR utterance endpointing indicator shown at the end of draft text. */
enum class LiveSpeechEndpointUiPhase {
  /** No live recognizing text / indicator hidden. */
  NONE,

  /** Speech or ASR processing is active; show a loading spinner at the end of recognizing text. */
  RECOGNIZING,

  /**
   * Voice is quiet and counting down the 1.25 s silence timeout before sending the utterance to AI.
   */
  QUIET_COUNTDOWN,
}

/** Snapshot of the live ASR silence-endpointing state for Live Chat and Live Translate UI. */
data class SilenceEndpointStatus(
  val phase: LiveSpeechEndpointUiPhase = LiveSpeechEndpointUiPhase.NONE,
  val remainingMs: Long = 0L,
  val totalMs: Long = LiveChatSilenceEndpointDetector.DEFAULT_SILENCE_SUBMIT_DELAY_MS,
)

/**
 * Tracks speech transcript progression and calibrated microphone energy to detect when a Live Chat
 * user has stopped speaking for [silenceThresholdMs] so the utterance can be automatically sent as
 * an end-of-turn signal.
 */
internal class LiveChatSilenceEndpointDetector(
  silenceThresholdMs: Long = DEFAULT_SILENCE_SUBMIT_DELAY_MS,
  private val minVoiceAmplitudeThreshold: Float = DEFAULT_MIN_VOICE_AMPLITUDE_THRESHOLD,
  private val noiseFloorMargin: Float = DEFAULT_NOISE_FLOOR_MARGIN,
  private val sustainedVoiceFramesRequired: Int = DEFAULT_SUSTAINED_VOICE_FRAMES_REQUIRED,
  private val maxAmplitudeExtensionAfterTranscriptMs: Long =
    DEFAULT_MAX_AMPLITUDE_EXTENSION_AFTER_TRANSCRIPT_MS,
  private val recognizingToCountdownGraceMs: Long = DEFAULT_RECOGNIZING_TO_COUNTDOWN_GRACE_MS,
) {
  private val lock = Any()
  private var silenceThresholdMs: Long = clampThresholdMs(silenceThresholdMs)
  private var lastNormalizedTranscript: String = ""
  private var lastTranscriptChangeMs: Long = 0L
  private var lastSpeechActivityMs: Long = 0L
  private var lastVoiceFrameMs: Long = 0L
  private var ambientNoiseFloor: Float = 0f
  private var consecutiveVoiceFrames: Int = 0

  /** Clears turn-specific state while preserving the calibrated ambient noise floor. */
  fun reset() {
    synchronized(lock) {
      lastNormalizedTranscript = ""
      lastTranscriptChangeMs = 0L
      lastSpeechActivityMs = 0L
      lastVoiceFrameMs = 0L
      consecutiveVoiceFrames = 0
    }
  }

  /**
   * Records a user transcript update at [nowMs].
   *
   * Returns `true` only when the normalized text genuinely changed (so duplicate partial/final ASR
   * re-emissions do not repeatedly reset the silence countdown).
   */
  fun onUserTranscriptUpdated(transcript: String, nowMs: Long): Boolean {
    val normalized = normalizeTranscript(transcript)
    synchronized(lock) {
      if (normalized.isEmpty()) {
        return false
      }
      if (normalized == lastNormalizedTranscript) {
        return false
      }
      lastNormalizedTranscript = normalized
      lastTranscriptChangeMs = nowMs
      lastSpeechActivityMs = nowMs
      lastVoiceFrameMs = nowMs
      consecutiveVoiceFrames = 0
      return true
    }
  }

  /**
   * Observes a normalized microphone amplitude sample in `[0f, 1f]` at [nowMs].
   *
   * Returns `true` only when sustained vocal energy above the adaptive noise floor resets the
   * silence timer (bounded by [maxAmplitudeExtensionAfterTranscriptMs] so ambient noise cannot hold
   * a turn open indefinitely).
   */
  fun onAudioAmplitude(level: Float, hasPendingTranscript: Boolean, nowMs: Long): Boolean {
    val clampedLevel = level.coerceIn(0f, 1f)
    synchronized(lock) {
      val effectiveThreshold = maxOf(minVoiceAmplitudeThreshold, ambientNoiseFloor + noiseFloorMargin)
      if (!hasPendingTranscript) {
        ambientNoiseFloor =
          (ambientNoiseFloor * IDLE_NOISE_EMA_KEEP +
            clampedLevel.coerceAtMost(MAX_AMBIENT_FLOOR_SAMPLE) * IDLE_NOISE_EMA_ALPHA)
        consecutiveVoiceFrames = 0
        return false
      }

      if (clampedLevel >= effectiveThreshold) {
        consecutiveVoiceFrames++
        val withinTranscriptExtensionWindow =
          lastTranscriptChangeMs > 0L &&
            (nowMs - lastTranscriptChangeMs) <= maxAmplitudeExtensionAfterTranscriptMs
        if (withinTranscriptExtensionWindow) {
          lastVoiceFrameMs = nowMs
        }
        if (
          consecutiveVoiceFrames >= sustainedVoiceFramesRequired && withinTranscriptExtensionWindow
        ) {
          lastSpeechActivityMs = nowMs
          return true
        }
        return false
      }

      consecutiveVoiceFrames = 0
      ambientNoiseFloor =
        (ambientNoiseFloor * ACTIVE_QUIET_EMA_KEEP +
          clampedLevel.coerceAtMost(minVoiceAmplitudeThreshold * QUIET_FLOOR_CAP_RATIO) *
            ACTIVE_QUIET_EMA_ALPHA)
      return false
    }
  }

  /** Updates the silence cutoff delay (clamped to `[MIN_SILENCE_SUBMIT_DELAY_MS, MAX_SILENCE_SUBMIT_DELAY_MS]`). */
  fun setSilenceThresholdMs(newThresholdMs: Long) {
    synchronized(lock) {
      silenceThresholdMs = clampThresholdMs(newThresholdMs)
    }
  }

  /** Returns the currently configured silence cutoff delay in milliseconds. */
  fun currentSilenceThresholdMs(): Long = synchronized(lock) { silenceThresholdMs }

  /** Milliseconds remaining until [silenceThresholdMs] has elapsed without speech activity. */
  fun remainingDelayMs(nowMs: Long): Long {
    synchronized(lock) {
      if (lastSpeechActivityMs <= 0L) return 0L
      val elapsed = (nowMs - lastSpeechActivityMs).coerceAtLeast(0L)
      return (silenceThresholdMs - elapsed).coerceAtLeast(0L)
    }
  }

  /** Milliseconds elapsed since the last vocal energy or transcript activity, or `0` if idle. */
  fun quietDurationMs(nowMs: Long): Long {
    synchronized(lock) {
      if (lastSpeechActivityMs <= 0L) return 0L
      return (nowMs - lastSpeechActivityMs).coerceAtLeast(0L)
    }
  }

  /**
   * Computes the current [SilenceEndpointStatus] for UI display:
   * - [LiveSpeechEndpointUiPhase.NONE] when no draft transcript exists.
   * - [LiveSpeechEndpointUiPhase.RECOGNIZING] while ASR is finalizing or vocal activity/text
   *   updates occurred within [recognizingToCountdownGraceMs].
   * - [LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN] once quiet voice begins ticking down to 0.
   */
  fun status(
    hasPendingTranscript: Boolean,
    isFinalizingAsr: Boolean,
    nowMs: Long,
  ): SilenceEndpointStatus {
    if (!hasPendingTranscript) {
      return SilenceEndpointStatus(
        phase = LiveSpeechEndpointUiPhase.NONE,
        remainingMs = 0L,
        totalMs = silenceThresholdMs,
      )
    }
    synchronized(lock) {
      if (isFinalizingAsr || lastSpeechActivityMs <= 0L) {
        return SilenceEndpointStatus(
          phase = LiveSpeechEndpointUiPhase.RECOGNIZING,
          remainingMs = silenceThresholdMs,
          totalMs = silenceThresholdMs,
        )
      }
      val elapsedSinceSpeech = (nowMs - lastSpeechActivityMs).coerceAtLeast(0L)
      val remaining = (silenceThresholdMs - elapsedSinceSpeech).coerceAtLeast(0L)
      val effectiveGraceMs = minOf(recognizingToCountdownGraceMs, silenceThresholdMs / 2)
      val recentVoiceOrTranscript =
        consecutiveVoiceFrames > 0 ||
          (lastVoiceFrameMs > 0L && (nowMs - lastVoiceFrameMs) < effectiveGraceMs) ||
          (lastTranscriptChangeMs > 0L &&
            (nowMs - lastTranscriptChangeMs) < effectiveGraceMs)
      return if (recentVoiceOrTranscript || elapsedSinceSpeech < effectiveGraceMs) {
        SilenceEndpointStatus(
          phase = LiveSpeechEndpointUiPhase.RECOGNIZING,
          remainingMs = remaining,
          totalMs = silenceThresholdMs,
        )
      } else {
        SilenceEndpointStatus(
          phase = LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN,
          remainingMs = remaining,
          totalMs = silenceThresholdMs,
        )
      }
    }
  }

  private fun normalizeTranscript(text: String): String =
    text.trim().replace(WHITESPACE_REGEX, " ")

  companion object {
    const val MIN_SILENCE_SUBMIT_DELAY_MS = 100L
    const val MAX_SILENCE_SUBMIT_DELAY_MS = 2_000L
    const val DEFAULT_SILENCE_SUBMIT_DELAY_MS = 1_250L
    const val DEFAULT_RECOGNIZING_TO_COUNTDOWN_GRACE_MS = 180L
    const val MIN_SILENCE_SUBMIT_DELAY_SECONDS = MIN_SILENCE_SUBMIT_DELAY_MS / 1000f
    const val MAX_SILENCE_SUBMIT_DELAY_SECONDS = MAX_SILENCE_SUBMIT_DELAY_MS / 1000f

    fun clampThresholdMs(thresholdMs: Long): Long =
      thresholdMs.coerceIn(MIN_SILENCE_SUBMIT_DELAY_MS, MAX_SILENCE_SUBMIT_DELAY_MS)

    /** Snaps slider seconds in `[0.1s, 2.0s]` cleanly to 50 ms increments. */
    fun snapSecondsToMs(rawSeconds: Float): Long {
      if (!rawSeconds.isFinite()) return DEFAULT_SILENCE_SUBMIT_DELAY_MS
      val stepped = (rawSeconds * 20f).roundToLong() * 50L
      return clampThresholdMs(stepped)
    }
    const val DEFAULT_MIN_VOICE_AMPLITUDE_THRESHOLD = 0.18f
    const val DEFAULT_NOISE_FLOOR_MARGIN = 0.10f
    const val DEFAULT_SUSTAINED_VOICE_FRAMES_REQUIRED = 2
    // Stateful on-device ASR engines (such as 5-second windowed Parakeet) can go many seconds
    // between transcript updates during long continuous speech; allow sustained vocal energy above
    // the adaptive noise floor to hold the turn open across multiple decode windows.
    const val DEFAULT_MAX_AMPLITUDE_EXTENSION_AFTER_TRANSCRIPT_MS = 20_000L

    private const val IDLE_NOISE_EMA_KEEP = 0.90f
    private const val IDLE_NOISE_EMA_ALPHA = 0.10f
    private const val ACTIVE_QUIET_EMA_KEEP = 0.95f
    private const val ACTIVE_QUIET_EMA_ALPHA = 0.05f
    private const val MAX_AMBIENT_FLOOR_SAMPLE = 0.50f
    private const val QUIET_FLOOR_CAP_RATIO = 0.70f

    private val WHITESPACE_REGEX = Regex("""\s+""")
  }
}
