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

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Pure-Kotlin RIFF/WAVE reader for reference voice clips (`16-bit PCM` and `32-bit IEEE float`),
 * downmixing to mono and resampling to a target sample rate when needed.
 */
internal object TtsWavReader {

  fun readMonoFloat(file: File, targetSampleRateHz: Int = 24_000): FloatArray {
    val bytes = file.readBytes()
    return decodeRiffWav(bytes, targetSampleRateHz, file.name)
  }

  internal fun decodeRiffWav(
    bytes: ByteArray,
    targetSampleRateHz: Int = 24_000,
    label: String = "wav",
  ): FloatArray {
    require(bytes.size >= 44) { "WAV file too small ($label): ${bytes.size} bytes" }
    val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val riff = String(bytes, 0, 4, Charsets.US_ASCII)
    val wave = String(bytes, 8, 4, Charsets.US_ASCII)
    require(riff == "RIFF" && wave == "WAVE") { "Not a RIFF/WAVE file ($label)" }

    var audioFormat = -1
    var channels = 1
    var sampleRate = targetSampleRateHz
    var bitsPerSample = 16
    var dataOffset = -1
    var dataSize = 0

    var pos = 12
    while (pos + 8 <= bytes.size) {
      val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
      val chunkSize = bb.getInt(pos + 4)
      val payloadPos = pos + 8
      if (chunkSize < 0 || payloadPos + chunkSize > bytes.size) break
      when (chunkId) {
        "fmt " -> {
          if (chunkSize >= 16) {
            audioFormat = bb.getShort(payloadPos).toInt() and 0xFFFF
            channels = (bb.getShort(payloadPos + 2).toInt() and 0xFFFF).coerceAtLeast(1)
            sampleRate = bb.getInt(payloadPos + 4).coerceAtLeast(1)
            bitsPerSample = bb.getShort(payloadPos + 14).toInt() and 0xFFFF
          }
        }
        "data" -> {
          dataOffset = payloadPos
          dataSize = chunkSize
          break
        }
      }
      pos = payloadPos + chunkSize + (chunkSize and 1)
    }

    require(dataOffset >= 0 && dataSize > 0) { "WAV file has no data chunk ($label)" }
    val bytesPerSample =
      when {
        audioFormat == 3 && bitsPerSample == 32 -> 4
        audioFormat == 1 && bitsPerSample == 16 -> 2
        audioFormat == 1 && bitsPerSample == 32 -> 4
        else -> error("Unsupported WAV format=$audioFormat bits=$bitsPerSample ($label)")
      }
    val frameBytes = channels * bytesPerSample
    val totalFrames = dataSize / frameBytes
    val mono = FloatArray(totalFrames)
    for (f in 0 until totalFrames) {
      var sum = 0f
      val framePos = dataOffset + f * frameBytes
      for (c in 0 until channels) {
        val samplePos = framePos + c * bytesPerSample
        val v =
          when {
            audioFormat == 3 && bitsPerSample == 32 -> bb.getFloat(samplePos)
            audioFormat == 1 && bitsPerSample == 32 -> bb.getInt(samplePos) / 2147483648f
            else -> bb.getShort(samplePos) / 32768f
          }
        sum += v
      }
      mono[f] = sum / channels.toFloat()
    }
    if (sampleRate == targetSampleRateHz || mono.isEmpty()) {
      return mono
    }
    val ratio = targetSampleRateHz.toDouble() / sampleRate.toDouble()
    val outLen = (mono.size.toDouble() * ratio).roundToInt().coerceAtLeast(1)
    return FloatArray(outLen) { i ->
      val src = i.toDouble() / ratio
      val i0 = floor(src).toInt().coerceIn(0, mono.lastIndex)
      val frac = (src - i0).toFloat()
      val a = mono[i0]
      val b = if (i0 + 1 < mono.size) mono[i0 + 1] else a
      a + (b - a) * frac
    }
  }
}

internal fun splitTextIntoBoundedClauses(text: String, maxChars: Int): List<String> {
  val clauses = TtsTextNormalizer.splitIntoClauses(text)
  if (clauses.isEmpty()) return listOf(text.trim()).filter { it.isNotEmpty() }
  val result = mutableListOf<String>()
  val current = StringBuilder()
  for (clause in clauses) {
    val clean = clause.trim()
    if (clean.isEmpty()) continue
    if (clean.length > maxChars) {
      if (current.isNotEmpty()) {
        result.add(current.toString())
        current.clear()
      }
      var remaining = clean
      while (remaining.length > maxChars) {
        val splitIdx = remaining.lastIndexOf(' ', maxChars).let { if (it > maxChars / 2) it else maxChars }
        result.add(remaining.substring(0, splitIdx).trim())
        remaining = remaining.substring(splitIdx).trim()
      }
      if (remaining.isNotEmpty()) result.add(remaining)
    } else if (current.isEmpty()) {
      current.append(clean)
    } else if (current.length + 1 + clean.length <= maxChars) {
      current.append(' ').append(clean)
    } else {
      result.add(current.toString())
      current.clear()
      current.append(clean)
    }
  }
  if (current.isNotEmpty()) result.add(current.toString())
  return result
}
