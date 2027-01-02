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
 * Sensitivity presets for acoustic (energy-based) barge-in while AI TTS is speaking.
 *
 * Acoustic barge-in complements transcript-based [LiveChatBargeInEvaluator]: when loud speaker TTS
 * degrades mic SNR enough that ASR emits no recognized words, sustained post-AEC vocal energy
 * above the adaptive echo floor still interrupts TTS so ASR can capture the user's speech cleanly.
 */
enum class LiveChatBargeInSensitivity(
  val minAmplitudeThreshold: Float,
  val echoFloorMargin: Float,
  val minSustainedFrames: Int,
  val minSustainedMs: Long,
) {
  /** Least sensitive — reduces false interrupts in noisy environments. */
  LOW(
    minAmplitudeThreshold = 0.52f,
    echoFloorMargin = 0.24f,
    minSustainedFrames = 6,
    minSustainedMs = 260L,
  ),

  /** Balanced default — reliably interrupts loud TTS on conversational user speech. */
  MEDIUM(
    minAmplitudeThreshold = 0.38f,
    echoFloorMargin = 0.18f,
    minSustainedFrames = 4,
    minSustainedMs = 180L,
  ),

  /** Most sensitive — interrupts quickly even for softer user speech over loud TTS. */
  HIGH(
    minAmplitudeThreshold = 0.28f,
    echoFloorMargin = 0.14f,
    minSustainedFrames = 3,
    minSustainedMs = 140L,
  ),
}

/**
 * Tracks post-AEC microphone amplitude during active TTS playback to trigger acoustic barge-in
 * when loud speaker playback prevents ASR from decoding words.
 *
 * While TTS is speaking, the detector tracks an exponential moving average of residual echo floor
 * and requires microphone energy to stay above `max(minAmplitudeThreshold, echoFloor + margin)` for
 * both [LiveChatBargeInSensitivity.minSustainedFrames] consecutive frames and
 * [LiveChatBargeInSensitivity.minSustainedMs] milliseconds (after an initial startup grace window).
 */
internal class LiveChatAcousticBargeInDetector(
  initialSensitivity: LiveChatBargeInSensitivity = LiveChatBargeInSensitivity.MEDIUM,
  private val ttsStartGraceMs: Long = DEFAULT_TTS_START_GRACE_MS,
) {
  private val lock = Any()
  private var sensitivity: LiveChatBargeInSensitivity = initialSensitivity
  private var ttsStartedAtMs: Long = 0L
  private var echoFloorEma: Float = 0f
  private var sustainedStartMs: Long = 0L
  private var consecutiveVoiceFrames: Int = 0
  private var triggeredForCurrentTtsTurn: Boolean = false
  private var rearmReadyAtMs: Long = 0L

  /** Updates the active [LiveChatBargeInSensitivity] preset. */
  fun setSensitivity(newSensitivity: LiveChatBargeInSensitivity) {
    synchronized(lock) { sensitivity = newSensitivity }
  }

  /** Returns the currently configured [LiveChatBargeInSensitivity]. */
  fun getSensitivity(): LiveChatBargeInSensitivity = synchronized(lock) { sensitivity }

  /**
   * Rearms the detector after a transient acoustic spike (such as a cough or background clink) was
   * ducked and not confirmed by ASR speech, applying a brief cooldown before re-triggering.
   */
  fun rearmAfterFalseTrigger(nowMs: Long, cooldownMs: Long = DEFAULT_REARM_COOLDOWN_MS) {
    synchronized(lock) {
      triggeredForCurrentTtsTurn = false
      consecutiveVoiceFrames = 0
      sustainedStartMs = 0L
      rearmReadyAtMs = nowMs + cooldownMs.coerceAtLeast(0L)
    }
  }

  /** Resets turn-level tracking when a new TTS turn starts or stops. */
  fun reset() {
    synchronized(lock) {
      ttsStartedAtMs = 0L
      echoFloorEma = 0f
      sustainedStartMs = 0L
      consecutiveVoiceFrames = 0
      triggeredForCurrentTtsTurn = false
      rearmReadyAtMs = 0L
    }
  }

  /**
   * Observes a post-AEC normalized mic amplitude sample in `[0f, 1f]` at [nowMs].
   *
   * Returns `true` exactly once per TTS turn when sustained user vocal energy above the adaptive
   * echo floor indicates the user is trying to interrupt active AI speech.
   */
  fun onAudioAmplitude(level: Float, isTtsSpeaking: Boolean, nowMs: Long): Boolean {
    val clamped = level.coerceIn(0f, 1f)
    synchronized(lock) {
      if (!isTtsSpeaking) {
        ttsStartedAtMs = 0L
        sustainedStartMs = 0L
        consecutiveVoiceFrames = 0
        triggeredForCurrentTtsTurn = false
        rearmReadyAtMs = 0L
        // Gently decay echo floor when TTS is idle.
        echoFloorEma *= IDLE_FLOOR_DECAY
        return false
      }
      if (triggeredForCurrentTtsTurn) {
        return false
      }
      if (rearmReadyAtMs > 0L && nowMs < rearmReadyAtMs) {
        consecutiveVoiceFrames = 0
        sustainedStartMs = 0L
        echoFloorEma =
          echoFloorEma * ACTIVE_EMA_KEEP +
            clamped.coerceAtMost(MAX_ECHO_FLOOR_SAMPLE) * ACTIVE_EMA_ALPHA
        return false
      }
      if (ttsStartedAtMs == 0L) {
        ttsStartedAtMs = nowMs
      }

      // During the initial onset grace period, calibrate the residual echo floor without triggering
      // on speaker-start pops or initial AEC convergence transients.
      if ((nowMs - ttsStartedAtMs) < ttsStartGraceMs) {
        echoFloorEma =
          if (echoFloorEma == 0f) {
            clamped.coerceAtMost(MAX_ECHO_FLOOR_SAMPLE)
          } else {
            echoFloorEma * GRACE_EMA_KEEP +
              clamped.coerceAtMost(MAX_ECHO_FLOOR_SAMPLE) * GRACE_EMA_ALPHA
          }
        consecutiveVoiceFrames = 0
        sustainedStartMs = 0L
        return false
      }

      val activeSensitivity = sensitivity
      val effectiveThreshold =
        maxOf(
          activeSensitivity.minAmplitudeThreshold,
          (echoFloorEma + activeSensitivity.echoFloorMargin).coerceAtMost(MAX_EFFECTIVE_THRESHOLD),
        )

      if (clamped >= effectiveThreshold) {
        if (consecutiveVoiceFrames == 0) {
          sustainedStartMs = nowMs
        }
        consecutiveVoiceFrames++
        val sustainedMs = (nowMs - sustainedStartMs).coerceAtLeast(0L)
        if (
          consecutiveVoiceFrames >= activeSensitivity.minSustainedFrames &&
            sustainedMs >= activeSensitivity.minSustainedMs
        ) {
          triggeredForCurrentTtsTurn = true
          consecutiveVoiceFrames = 0
          sustainedStartMs = 0L
          return true
        }
        return false
      }

      // Below barge-in threshold: reset sustained counter and slowly adapt residual echo floor.
      consecutiveVoiceFrames = 0
      sustainedStartMs = 0L
      echoFloorEma =
        echoFloorEma * ACTIVE_EMA_KEEP +
          clamped.coerceAtMost(MAX_ECHO_FLOOR_SAMPLE) * ACTIVE_EMA_ALPHA
      return false
    }
  }

  companion object {
    const val DEFAULT_TTS_START_GRACE_MS = 350L
    const val DEFAULT_REARM_COOLDOWN_MS = 500L

    private const val GRACE_EMA_KEEP = 0.70f
    private const val GRACE_EMA_ALPHA = 0.30f
    private const val ACTIVE_EMA_KEEP = 0.92f
    private const val ACTIVE_EMA_ALPHA = 0.08f
    private const val IDLE_FLOOR_DECAY = 0.85f
    private const val MAX_ECHO_FLOOR_SAMPLE = 0.55f
    private const val MAX_EFFECTIVE_THRESHOLD = 0.85f
  }
}
