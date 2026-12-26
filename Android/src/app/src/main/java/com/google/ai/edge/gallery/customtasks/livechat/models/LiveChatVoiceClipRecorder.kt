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

import java.io.ByteArrayOutputStream
import kotlin.math.min

/**
 * Captures active spoken user voice clips from post-AEC 16 kHz mono PCM16 frames while trimming
 * long silent stretches before speaking, between mid-utterance pauses, and after speech ends.
 *
 * Each active voice burst keeps a short [preRollMaxBytes] attack lead-in and a [tailSilenceBytes]
 * hangover tail so syllable boundaries stay natural without storing dead-air gaps.
 */
internal class LiveChatVoiceClipRecorder(
  private val speechAmplitudeThreshold: Float = DEFAULT_SPEECH_AMPLITUDE_THRESHOLD,
  private val preRollMaxBytes: Int = DEFAULT_PRE_ROLL_MAX_BYTES,
  private val tailSilenceBytes: Int = DEFAULT_TAIL_SILENCE_BYTES,
  private val minClipBytes: Int = DEFAULT_MIN_CLIP_BYTES,
  private val maxClipBytes: Int = DEFAULT_MAX_CLIP_BYTES,
) {
  private val preRollChunks = ArrayDeque<ByteArray>()
  private var preRollTotalBytes: Int = 0
  private val utteranceStream = ByteArrayOutputStream()
  private var inUtterance: Boolean = false
  private var hangoverBytesRemaining: Int = 0

  @Synchronized
  fun reset() {
    preRollChunks.clear()
    preRollTotalBytes = 0
    utteranceStream.reset()
    inUtterance = false
    hangoverBytesRemaining = 0
  }

  /** Records one post-AEC 16 kHz PCM16 LE frame with its calibrated amplitude. */
  @Synchronized
  fun onAudioChunk(pcmBytes: ByteArray, lengthBytes: Int = pcmBytes.size, amplitude: Float) {
    val evenLen = min(pcmBytes.size, lengthBytes) and EVEN_PCM_BYTE_MASK
    if (evenLen <= 0) return

    val copy = pcmBytes.copyOf(evenLen)
    if (amplitude >= speechAmplitudeThreshold) {
      flushPreRollIfNeeded()
      appendUtteranceLocked(copy)
      inUtterance = true
      hangoverBytesRemaining = tailSilenceBytes
      return
    }

    if (inUtterance && hangoverBytesRemaining > 0) {
      val tailWriteBytes = min(copy.size, hangoverBytesRemaining) and EVEN_PCM_BYTE_MASK
      if (tailWriteBytes > 0) {
        appendUtteranceLocked(copy, offset = 0, length = tailWriteBytes)
        hangoverBytesRemaining -= tailWriteBytes
      }
      val leftover = copy.size - tailWriteBytes
      if (leftover >= 2) {
        appendPreRollLocked(copy.copyOfRange(tailWriteBytes, copy.size))
      }
    } else {
      appendPreRollLocked(copy)
    }
  }

  /**
   * Ensures a quiet spoken phrase whose mic gain fell below [speechAmplitudeThreshold] is captured
   * when ASR reports genuinely new words, without retaining earlier long silent gaps.
   */
  @Synchronized
  fun markSpeechActivity() {
    if (preRollTotalBytes <= 0) return
    flushPreRollIfNeeded()
    inUtterance = true
  }

  /** Returns the silence-trimmed PCM16 active voice bytes if >= [minClipBytes], then resets. */
  @Synchronized
  fun consumeUtterance(): ByteArray? {
    if (!inUtterance || utteranceStream.size() < minClipBytes) {
      reset()
      return null
    }
    val raw = utteranceStream.toByteArray()
    val evenLen = raw.size and EVEN_PCM_BYTE_MASK
    val result =
      when {
        evenLen >= minClipBytes -> if (evenLen == raw.size) raw else raw.copyOf(evenLen)
        else -> null
      }
    reset()
    return result
  }

  private fun flushPreRollIfNeeded() {
    if (preRollChunks.isEmpty()) return
    for (chunk in preRollChunks) {
      appendUtteranceLocked(chunk)
    }
    preRollChunks.clear()
    preRollTotalBytes = 0
  }

  private fun appendPreRollLocked(chunk: ByteArray) {
    if (preRollMaxBytes <= 0) return
    if (chunk.size >= preRollMaxBytes) {
      preRollChunks.clear()
      val tailOffset = (chunk.size - preRollMaxBytes) and EVEN_PCM_BYTE_MASK
      val trimmed = chunk.copyOfRange(tailOffset, chunk.size)
      preRollChunks.addLast(trimmed)
      preRollTotalBytes = trimmed.size
      return
    }
    preRollChunks.addLast(chunk)
    preRollTotalBytes += chunk.size
    while (preRollTotalBytes > preRollMaxBytes && preRollChunks.isNotEmpty()) {
      val removed = preRollChunks.removeFirst()
      preRollTotalBytes -= removed.size
    }
  }

  private fun appendUtteranceLocked(chunk: ByteArray, offset: Int = 0, length: Int = chunk.size) {
    val remaining = maxClipBytes - utteranceStream.size()
    if (remaining <= 1) return
    val toWrite = minOf(chunk.size - offset, length, remaining) and EVEN_PCM_BYTE_MASK
    if (toWrite > 0) {
      utteranceStream.write(chunk, offset, toWrite)
    }
  }

  companion object {
    const val LIVE_USER_ASR_SAMPLE_RATE_HZ = 16_000
    private const val BYTES_PER_SECOND = LIVE_USER_ASR_SAMPLE_RATE_HZ * 2
    const val DEFAULT_SPEECH_AMPLITUDE_THRESHOLD = 0.045f
    const val DEFAULT_PRE_ROLL_MAX_BYTES = (BYTES_PER_SECOND * 200) / 1000 // 200 ms onset lead-in
    const val DEFAULT_TAIL_SILENCE_BYTES = (BYTES_PER_SECOND * 250) / 1000 // 250 ms release tail
    const val DEFAULT_MIN_CLIP_BYTES = BYTES_PER_SECOND / 10 // 100 ms minimum speech
    const val DEFAULT_MAX_CLIP_BYTES = BYTES_PER_SECOND * 60 // 60 s max clip
    private const val EVEN_PCM_BYTE_MASK = 1.inv()
  }
}

/** Thread-safe bounded accumulator for outbound 24 kHz mono PCM16 TTS audio frames. */
internal class LiveChatPcmClipBuffer(
  private val minClipBytes: Int = DEFAULT_MIN_TTS_CLIP_BYTES,
  private val maxClipBytes: Int = DEFAULT_MAX_TTS_CLIP_BYTES,
) {
  private val stream = ByteArrayOutputStream()

  @Synchronized
  fun clear() {
    stream.reset()
  }

  @Synchronized
  fun append(pcmBytes: ByteArray, lengthBytes: Int = pcmBytes.size) {
    val remaining = maxClipBytes - stream.size()
    if (remaining <= 1) return
    val toWrite = minOf(pcmBytes.size, lengthBytes, remaining) and 1.inv()
    if (toWrite > 0) {
      stream.write(pcmBytes, 0, toWrite)
    }
  }

  @Synchronized
  fun consume(): ByteArray? {
    if (stream.size() < minClipBytes) {
      stream.reset()
      return null
    }
    val bytes = stream.toByteArray()
    stream.reset()
    val evenLen = bytes.size and 1.inv()
    return if (evenLen >= minClipBytes) bytes.copyOf(evenLen) else null
  }

  companion object {
    const val DEFAULT_MIN_TTS_CLIP_BYTES = 2_400 // 50ms at 24 kHz PCM16
    const val DEFAULT_MAX_TTS_CLIP_BYTES = 24_000 * 2 * 60 // 60s at 24 kHz PCM16 (~2.88 MB)
  }
}
