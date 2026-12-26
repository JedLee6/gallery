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

import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AudioTranscribing
import com.google.ai.edge.gallery.services.asr.SpeechProcessorAsrService
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriberResult
import kotlin.math.sqrt

/**
 * Base [AudioTranscribing] adapter that buffers 16 kHz mono float PCM frames streamed by
 * [SpeechProcessorAsrService], gates out low-energy silence segments, and emits finalized segments
 * from subclass ONNX inference.
 */
internal abstract class OnnxBufferedAudioTranscriber(
  private val sampleRateHz: Int = SpeechProcessorAsrService.SAMPLE_RATE_HZ,
  private val maxSegmentSamples: Int = DEFAULT_MAX_SEGMENT_SAMPLES,
  initialLanguageCode: String = AsrDefaults.AUTO_DETECT_LANGUAGE_CODE,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AudioTranscribing {

  @Volatile
  protected var forcedLanguageCode: String = initialLanguageCode
    private set

  private var bufferedSamples = FloatArray(INITIAL_BUFFER_CAPACITY)
  private var bufferedCount = 0
  private var closed = false

  override fun setLanguageCode(languageCode: String) {
    forcedLanguageCode = languageCode
  }

  override fun transcribe(audioSamples: FloatArray, endOfStream: Boolean): AudioTranscriberResult {
    if (closed) return emptyResult()
    if (audioSamples.isNotEmpty()) {
      appendSamples(audioSamples)
    }
    if (endOfStream || bufferedCount >= maxSegmentSamples) {
      return finishStream()
    }
    return emptyResult()
  }

  override fun finishStream(): AudioTranscriberResult {
    if (closed || bufferedCount == 0) {
      bufferedCount = 0
      return emptyResult()
    }
    val segmentSamples = bufferedSamples.copyOf(bufferedCount)
    bufferedCount = 0

    var sumSq = 0.0
    var maxAbs = 0f
    for (s in segmentSamples) {
      val clamped = s.coerceIn(-1f, 1f)
      val a = if (clamped < 0f) -clamped else clamped
      if (a > maxAbs) maxAbs = a
      sumSq += clamped * clamped
    }
    val rms = sqrt(sumSq / segmentSamples.size).toFloat()
    if (segmentSamples.size < MIN_SPEECH_SAMPLES || rms < MIN_SIGNAL_RMS) {
      OnnxAsrRuntime.logD(
        "AGOnnxBufferedAsr",
        "Skipped segment (${javaClass.simpleName}): samples=${segmentSamples.size} rms=$rms maxAbs=$maxAbs",
      )
      return emptyResult()
    }

    val transcript =
      try {
        transcribeSegment(segmentSamples, forcedLanguageCode).trim()
      } catch (t: Throwable) {
        OnnxAsrRuntime.logE(
          "AGOnnxBufferedAsr",
          "transcribeSegment failed (${javaClass.simpleName}, lang=$forcedLanguageCode, samples=${segmentSamples.size})",
          t,
        )
        throw t
      }
    if (transcript.isEmpty()) {
      return emptyResult()
    }

    val durationMs = (segmentSamples.size.toLong() * 1000L) / sampleRateHz.toLong()
    val segment = AudioTranscriberResult.Segment.create(transcript, true, 0L, durationMs)
    return AudioTranscriberResult.create(listOf(segment), clockMs())
  }

  override fun discardStream(): AudioTranscriberResult? {
    bufferedCount = 0
    return null
  }

  override fun prewarm() {
    bufferedCount = 0
  }

  override fun close() {
    if (closed) return
    closed = true
    bufferedCount = 0
    closeBackend()
  }

  protected abstract fun transcribeSegment(samples: FloatArray, languageCode: String): String

  protected abstract fun closeBackend()

  private fun appendSamples(chunk: FloatArray) {
    val needed = bufferedCount + chunk.size
    if (needed > bufferedSamples.size) {
      val newCapacity = maxOf(needed, bufferedSamples.size * 2)
      bufferedSamples = bufferedSamples.copyOf(newCapacity)
    }
    chunk.copyInto(bufferedSamples, destinationOffset = bufferedCount)
    bufferedCount = needed
  }

  private fun emptyResult(): AudioTranscriberResult =
    AudioTranscriberResult.create(emptyList(), clockMs())

  companion object {
    internal const val DEFAULT_MAX_SEGMENT_SAMPLES = 25 * 16_000
    internal const val MIN_SPEECH_SAMPLES = 2_400 // 150 ms at 16 kHz
    // NeMo log-mel normalization is scale-invariant; only skip digital silence / quantization floor
    // so quiet speech (e.g. -60 dBFS) and silence-wrapped segments still transcribe.
    internal const val MIN_SIGNAL_RMS = 0.0002f
    private const val INITIAL_BUFFER_CAPACITY = 16_000 * 5
  }
}
