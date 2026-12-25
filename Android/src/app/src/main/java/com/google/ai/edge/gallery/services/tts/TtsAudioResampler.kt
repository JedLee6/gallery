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

package com.google.ai.edge.gallery.services.tts

import android.content.Context
import com.google.ai.edge.gallery.data.TMP_FILE_EXT
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Resolves the on-device directory of a multi-file downloadable TTS model registered in
 * [TtsModelRegistry], returning `null` if the main model file or any of [requiredFiles] is
 * missing, empty, or still has an active `.tmp` download file.
 */
internal fun resolveVerifiedTtsModelDir(
  context: Context,
  modelId: String,
  requiredFiles: List<String>,
): File? {
  val model = TtsModelRegistry.model(modelId) ?: return null
  val mainFile = File(model.getPath(context))
  val dir = mainFile.parentFile ?: return null
  if (!mainFile.isFile || mainFile.length() <= 0L) return null
  if (File(dir, "${mainFile.name}.$TMP_FILE_EXT").exists()) return null
  for (fileName in requiredFiles) {
    val file = File(dir, fileName)
    if (!file.isFile || file.length() <= 0L) return null
    if (File(dir, "$fileName.$TMP_FILE_EXT").exists()) return null
  }
  return dir
}

/**
 * Streaming windowed-sinc (Lanczos-3) mono audio resampler converting 44.1 kHz neural TTS float
 * samples into 24 kHz 16-bit signed little-endian PCM bytes ([TtsAudioStreamFormat.STANDARD_24KHZ_MONO]).
 *
 * Retaining the fractional read position and tail history across consecutive [processChunk] calls
 * keeps chunked synthesis free of boundary clicks or pitch drift.
 */
internal class StreamingAudioResampler(
  private val sourceSampleRateHz: Int = 44_100,
  private val targetSampleRateHz: Int = 24_000,
) {
  init {
    require(sourceSampleRateHz > 0) { "sourceSampleRateHz must be positive" }
    require(targetSampleRateHz > 0) { "targetSampleRateHz must be positive" }
  }

  private val step: Double = sourceSampleRateHz.toDouble() / targetSampleRateHz.toDouble()
  private val lanczosRadius = 3
  private val lowpassScale: Double = minOf(1.0, targetSampleRateHz.toDouble() / sourceSampleRateHz)
  private val supportRadius: Double = lanczosRadius / lowpassScale

  private var tail = FloatArray(0)
  private var nextSrcPos = 0.0

  /**
   * Resamples [input] float samples (expected in `[-1, 1]`) and returns 16-bit signed mono
   * little-endian PCM bytes. Call [flush] after the final chunk of an utterance.
   */
  fun processChunk(input: FloatArray): ByteArray {
    if (input.isEmpty()) return ByteArray(0)
    if (sourceSampleRateHz == targetSampleRateHz) {
      return floatsToPcm16Le(input)
    }

    val combined = FloatArray(tail.size + input.size)
    tail.copyInto(combined, destinationOffset = 0)
    input.copyInto(combined, destinationOffset = tail.size)

    val safeUpperBound = combined.size - ceil(supportRadius).toInt() - 1
    if (safeUpperBound <= nextSrcPos) {
      val keepCount = minOf(combined.size, ceil(supportRadius * 2.0).toInt() + 2)
      val drop = combined.size - keepCount
      tail = combined.copyOfRange(drop, combined.size)
      nextSrcPos = (nextSrcPos - drop).coerceAtLeast(0.0)
      return ByteArray(0)
    }

    val outList = ArrayList<Float>(((safeUpperBound - nextSrcPos) / step).toInt() + 4)
    var pos = nextSrcPos
    while (pos < safeUpperBound) {
      outList.add(sampleLanczos(combined, pos))
      pos += step
    }

    val keepStart = maxOf(0, floor(pos - supportRadius).toInt())
    tail = combined.copyOfRange(keepStart, combined.size)
    nextSrcPos = pos - keepStart

    return floatsToPcm16Le(outList)
  }

  /** Emits remaining buffered samples at the end of an utterance and resets internal state. */
  fun flush(): ByteArray {
    if (tail.isEmpty() || sourceSampleRateHz == targetSampleRateHz) {
      tail = FloatArray(0)
      nextSrcPos = 0.0
      return ByteArray(0)
    }
    val outList = ArrayList<Float>((tail.size / step).toInt() + 2)
    var pos = nextSrcPos
    while (pos < tail.size.toDouble()) {
      outList.add(sampleLanczos(tail, pos))
      pos += step
    }
    tail = FloatArray(0)
    nextSrcPos = 0.0
    return floatsToPcm16Le(outList)
  }

  /** Resets buffered tail without emitting audio. */
  fun reset() {
    tail = FloatArray(0)
    nextSrcPos = 0.0
  }

  private fun sampleLanczos(buffer: FloatArray, pos: Double): Float {
    val startIdx = maxOf(0, ceil(pos - supportRadius).toInt())
    val endIdx = minOf(buffer.lastIndex, floor(pos + supportRadius).toInt())
    var sum = 0.0
    var weightSum = 0.0
    for (idx in startIdx..endIdx) {
      val dist = (pos - idx) * lowpassScale
      val weight = lanczosKernel(dist)
      sum += buffer[idx] * weight
      weightSum += weight
    }
    return if (weightSum > 1e-9) (sum / weightSum).toFloat() else 0f
  }

  private fun lanczosKernel(x: Double): Double {
    val ax = abs(x)
    if (ax < 1e-8) return 1.0
    if (ax >= lanczosRadius) return 0.0
    val piX = PI * x
    val piXOverA = piX / lanczosRadius
    return (sin(piX) / piX) * (sin(piXOverA) / piXOverA)
  }

  companion object {
    fun floatsToPcm16Le(samples: FloatArray): ByteArray {
      val out = ByteArray(samples.size * 2)
      for (i in samples.indices) {
        val clamped = samples[i].coerceIn(-1f, 1f)
        val s16 = (clamped * 32767f).roundToInt().coerceIn(-32768, 32767)
        out[i * 2] = (s16 and 0xff).toByte()
        out[i * 2 + 1] = ((s16 ushr 8) and 0xff).toByte()
      }
      return out
    }

    private fun floatsToPcm16Le(samples: List<Float>): ByteArray {
      val out = ByteArray(samples.size * 2)
      for (i in samples.indices) {
        val clamped = samples[i].coerceIn(-1f, 1f)
        val s16 = (clamped * 32767f).roundToInt().coerceIn(-32768, 32767)
        out[i * 2] = (s16 and 0xff).toByte()
        out[i * 2 + 1] = ((s16 ushr 8) and 0xff).toByte()
      }
      return out
    }
  }
}
