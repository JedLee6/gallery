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

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decoded PCM metadata and mono float samples extracted from a RIFF/WAVE file. */
data class DecodedWavAudio(
  val sampleRateHz: Int,
  val channelCount: Int,
  val bitsPerSample: Int,
  val samples: FloatArray,
  val durationMs: Long,
)

/**
 * Utilities for writing standard RIFF/WAVE PCM files and inspecting generated WAV files for
 * duration and word-level acoustic alignment.
 */
object TtsWavFileHelper {
  private const val WAV_HEADER_SIZE_BYTES = 44
  private const val STANDARD_SAMPLE_RATE_HZ = 24_000
  private const val PCM_AUDIO_FORMAT = 1

  /** Builds a standard 44-byte RIFF/WAVE header for uncompressed integer PCM audio. */
  fun createWavHeader(
    dataSizeBytes: Long,
    sampleRateHz: Int = STANDARD_SAMPLE_RATE_HZ,
    channelCount: Int = 1,
    bitsPerSample: Int = 16,
  ): ByteArray {
    val safeDataSize = dataSizeBytes.coerceIn(0L, UInt.MAX_VALUE.toLong() - 36L)
    val safeRate = sampleRateHz.coerceAtLeast(8_000)
    val safeChannels = channelCount.coerceAtLeast(1)
    val safeBits = bitsPerSample.coerceAtLeast(8)
    val byteRate = safeRate.toLong() * safeChannels * safeBits / 8L
    val blockAlign = (safeChannels * safeBits / 8).toShort()
    val chunkSize = (safeDataSize + 36L).toInt()

    return ByteBuffer.allocate(WAV_HEADER_SIZE_BYTES)
      .order(ByteOrder.LITTLE_ENDIAN)
      .apply {
        put('R'.code.toByte())
        put('I'.code.toByte())
        put('F'.code.toByte())
        put('F'.code.toByte())
        putInt(chunkSize)
        put('W'.code.toByte())
        put('A'.code.toByte())
        put('V'.code.toByte())
        put('E'.code.toByte())
        put('f'.code.toByte())
        put('m'.code.toByte())
        put('t'.code.toByte())
        put(' '.code.toByte())
        putInt(16) // Subchunk1Size for PCM
        putShort(PCM_AUDIO_FORMAT.toShort())
        putShort(safeChannels.toShort())
        putInt(safeRate)
        putInt(byteRate.toInt())
        putShort(blockAlign)
        putShort(safeBits.toShort())
        put('d'.code.toByte())
        put('a'.code.toByte())
        put('t'.code.toByte())
        put('a'.code.toByte())
        putInt(safeDataSize.toInt())
      }
      .array()
  }

  /** Writes raw 16-bit little-endian mono PCM bytes into [outputFile] with a valid WAV header. */
  fun writePcm16MonoWav(
    outputFile: File,
    pcmBytes: ByteArray,
    sampleRateHz: Int = STANDARD_SAMPLE_RATE_HZ,
  ) {
    outputFile.parentFile?.mkdirs()
    val header =
      createWavHeader(
        dataSizeBytes = pcmBytes.size.toLong(),
        sampleRateHz = sampleRateHz,
        channelCount = 1,
        bitsPerSample = 16,
      )
    FileOutputStream(outputFile).use { fos ->
      fos.write(header)
      if (pcmBytes.isNotEmpty()) {
        fos.write(pcmBytes)
      }
      fos.flush()
    }
  }

  /**
   * Concatenates multiple compatible WAV files (e.g. chunked platform `synthesizeToFile` outputs)
   * into [outputFile]. Returns the resolved sample rate in Hz.
   */
  fun concatenateWavFiles(inputs: List<File>, outputFile: File): Int {
    require(inputs.isNotEmpty()) { "At least one WAV file is required" }
    if (inputs.size == 1) {
      val info = readWavInfo(inputs.first())
      outputFile.parentFile?.mkdirs()
      inputs.first().copyTo(outputFile, overwrite = true)
      return info?.sampleRateHz ?: STANDARD_SAMPLE_RATE_HZ
    }
    var targetRate = STANDARD_SAMPLE_RATE_HZ
    var targetChannels = 1
    var targetBits = 16
    val pcmOut = ByteArrayOutputStream()
    for ((idx, file) in inputs.withIndex()) {
      val raw = extractRawDataChunk(file) ?: continue
      if (idx == 0) {
        targetRate = raw.sampleRateHz
        targetChannels = raw.channelCount
        targetBits = raw.bitsPerSample
      }
      pcmOut.write(raw.dataBytes)
    }
    val allPcm = pcmOut.toByteArray()
    val header =
      createWavHeader(
        dataSizeBytes = allPcm.size.toLong(),
        sampleRateHz = targetRate,
        channelCount = targetChannels,
        bitsPerSample = targetBits,
      )
    outputFile.parentFile?.mkdirs()
    FileOutputStream(outputFile).use { fos ->
      fos.write(header)
      if (allPcm.isNotEmpty()) {
        fos.write(allPcm)
      }
      fos.flush()
    }
    return targetRate
  }

  /** Reads [file] and extracts normalized mono float PCM samples and duration. */
  fun readWavInfo(file: File): DecodedWavAudio? {
    val raw = extractRawDataChunk(file) ?: return null
    val bytesPerSample = (raw.bitsPerSample / 8).coerceAtLeast(1)
    val bytesPerFrame = (bytesPerSample * raw.channelCount).coerceAtLeast(1)
    val totalFrames = raw.dataBytes.size / bytesPerFrame
    val durationMs =
      if (raw.sampleRateHz > 0) (totalFrames * 1000L) / raw.sampleRateHz else 0L
    val samples = FloatArray(totalFrames)
    val buf = ByteBuffer.wrap(raw.dataBytes).order(ByteOrder.LITTLE_ENDIAN)
    for (frame in 0 until totalFrames) {
      var sum = 0f
      for (ch in 0 until raw.channelCount) {
        val baseIdx = frame * bytesPerFrame + ch * bytesPerSample
        val normalized =
          when (raw.bitsPerSample) {
            8 -> ((raw.dataBytes[baseIdx].toInt() and 0xFF) - 128) / 128f
            16 -> buf.getShort(baseIdx) / 32768f
            24 -> {
              val b0 = raw.dataBytes[baseIdx].toInt() and 0xFF
              val b1 = raw.dataBytes[baseIdx + 1].toInt() and 0xFF
              val b2 = raw.dataBytes[baseIdx + 2].toInt() // sign-extended MSB
              ((b2 shl 16) or (b1 shl 8) or b0) / 8_388_608f
            }
            32 -> buf.getInt(baseIdx) / 2_147_483_648f
            else -> 0f
          }
        sum += normalized
      }
      samples[frame] = (sum / raw.channelCount).coerceIn(-1f, 1f)
    }
    return DecodedWavAudio(
      sampleRateHz = raw.sampleRateHz,
      channelCount = raw.channelCount,
      bitsPerSample = raw.bitsPerSample,
      samples = samples,
      durationMs = durationMs,
    )
  }

  private data class RawWavData(
    val sampleRateHz: Int,
    val channelCount: Int,
    val bitsPerSample: Int,
    val dataBytes: ByteArray,
  )

  private fun extractRawDataChunk(file: File): RawWavData? {
    if (!file.isFile || file.length() < WAV_HEADER_SIZE_BYTES) return null
    val bytes = file.readBytes()
    if (bytes.size < 12) return null
    val riff = String(bytes, 0, 4, Charsets.US_ASCII)
    val wave = String(bytes, 8, 4, Charsets.US_ASCII)
    if (riff != "RIFF" || wave != "WAVE") return null

    var sampleRate = STANDARD_SAMPLE_RATE_HZ
    var channels = 1
    var bitsPerSample = 16
    var dataStart = -1
    var dataLength = 0

    var offset = 12
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    while (offset + 8 <= bytes.size) {
      val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
      val rawSize = buf.getInt(offset + 4).toLong() and 0xFFFFFFFFL
      val chunkStart = offset + 8
      val available = (bytes.size - chunkStart).coerceAtLeast(0).toLong()
      val safeSize = minOf(rawSize, available).toInt()
      if (chunkId == "fmt " && safeSize >= 16) {
        channels = buf.getShort(chunkStart + 2).toInt() and 0xFFFF
        sampleRate = buf.getInt(chunkStart + 4)
        bitsPerSample = buf.getShort(chunkStart + 14).toInt() and 0xFFFF
      } else if (chunkId == "data") {
        dataStart = chunkStart
        dataLength = safeSize
        break
      }
      val paddedSize = safeSize + (safeSize and 1)
      offset = chunkStart + paddedSize
    }

    if (dataStart < 0 || dataLength <= 0) return null
    return RawWavData(
      sampleRateHz = sampleRate.coerceAtLeast(8_000),
      channelCount = channels.coerceAtLeast(1),
      bitsPerSample = bitsPerSample.coerceAtLeast(8),
      dataBytes = bytes.copyOfRange(dataStart, dataStart + dataLength),
    )
  }
}
