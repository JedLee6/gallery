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

/**
 * Tracks speech transcript progression and calibrated microphone energy to detect when a Live Chat
 * user has stopped speaking for [silenceThresholdMs] so the utterance can be automatically sent as
 * an end-of-turn signal.
 */
internal class LiveChatSilenceEndpointDetector(
  private val silenceThresholdMs: Long = DEFAULT_SILENCE_SUBMIT_DELAY_MS,
  private val minVoiceAmplitudeThreshold: Float = DEFAULT_MIN_VOICE_AMPLITUDE_THRESHOLD,
  private val noiseFloorMargin: Float = DEFAULT_NOISE_FLOOR_MARGIN,
  private val sustainedVoiceFramesRequired: Int = DEFAULT_SUSTAINED_VOICE_FRAMES_REQUIRED,
  private val maxAmplitudeExtensionAfterTranscriptMs: Long =
    DEFAULT_MAX_AMPLITUDE_EXTENSION_AFTER_TRANSCRIPT_MS,
) {
  private val lock = Any()
  private var lastNormalizedTranscript: String = ""
  private var lastTranscriptChangeMs: Long = 0L
  private var lastSpeechActivityMs: Long = 0L
  private var ambientNoiseFloor: Float = 0f
  private var consecutiveVoiceFrames: Int = 0

  /** Clears turn-specific state while preserving the calibrated ambient noise floor. */
  fun reset() {
    synchronized(lock) {
      lastNormalizedTranscript = ""
      lastTranscriptChangeMs = 0L
      lastSpeechActivityMs = 0L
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

  /** Milliseconds remaining until [silenceThresholdMs] has elapsed without speech activity. */
  fun remainingDelayMs(nowMs: Long): Long {
    synchronized(lock) {
      if (lastSpeechActivityMs <= 0L) return 0L
      val elapsed = (nowMs - lastSpeechActivityMs).coerceAtLeast(0L)
      return (silenceThresholdMs - elapsed).coerceAtLeast(0L)
    }
  }

  private fun normalizeTranscript(text: String): String =
    text.trim().replace(WHITESPACE_REGEX, " ")

  companion object {
    const val DEFAULT_SILENCE_SUBMIT_DELAY_MS = 1_250L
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
