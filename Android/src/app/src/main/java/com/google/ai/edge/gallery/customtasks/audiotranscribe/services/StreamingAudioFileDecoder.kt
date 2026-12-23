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

package com.google.ai.edge.gallery.customtasks.audiotranscribe.services

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioPauseSegmenter
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val TAG = "AGStreamingAudioDec"
private const val DECODE_TIMEOUT_US = 10_000L
private const val MAX_POST_EOS_OUTPUT_TIMEOUTS = 10

/** Metadata probed quickly from an audio/video `content://` URI without decoding PCM samples. */
data class AudioFileMetadata(
  val displayName: String,
  val durationMs: Long,
  val isVideo: Boolean = false,
  val videoAspectRatio: Float = 16f / 9f,
)

internal fun computeNormalizedVideoAspectRatio(
  width: Int,
  height: Int,
  rotationDegrees: Int = 0,
): Float {
  if (width <= 0 || height <= 0) return 16f / 9f
  val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
  val orientedWidth = if (normalizedRotation == 90 || normalizedRotation == 270) height else width
  val orientedHeight = if (normalizedRotation == 90 || normalizedRotation == 270) width else height
  return (orientedWidth.toFloat() / orientedHeight.toFloat()).coerceIn(0.5f, 2.4f)
}

/**
 * Streams decoded mono 16 kHz float PCM chunks from arbitrarily long audio/video files (`content://`
 * URIs, including 60+ minute recordings) using constant bounded memory.
 */
@Singleton
class StreamingAudioFileDecoder
@Inject
constructor(@ApplicationContext private val context: Context) {

  fun inspectFileMetadata(uri: Uri): AudioFileMetadata {
    var displayName = "audio_recording"
    runCatching {
      context.contentResolver
        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
          if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) {
              val queried = cursor.getString(idx)
              if (!queried.isNullOrBlank()) {
                displayName = queried
              }
            }
          }
        }
    }
    if (displayName == "audio_recording") {
      uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let {
        displayName = it
      }
    }

    val mimeIsVideo =
      runCatching { context.contentResolver.getType(uri)?.startsWith("video/", ignoreCase = true) == true }
        .getOrDefault(false)
    var durationMs = 0L
    var isVideo = mimeIsVideo
    var videoAspectRatio = 16f / 9f
    val retriever = MediaMetadataRetriever()
    try {
      retriever.setDataSource(context, uri)
      val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
      durationMs = durStr?.toLongOrNull() ?: 0L
      val hasVideoMeta =
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
          ?.equals("yes", ignoreCase = true) == true
      val videoWidth =
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
          ?.toIntOrNull() ?: 0
      val videoHeight =
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
          ?.toIntOrNull() ?: 0
      val rotationDegrees =
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
          ?.toIntOrNull() ?: 0
      isVideo = mimeIsVideo || hasVideoMeta || (videoWidth > 0 && videoHeight > 0)
      if (isVideo && videoWidth > 0 && videoHeight > 0) {
        videoAspectRatio =
          computeNormalizedVideoAspectRatio(
            width = videoWidth,
            height = videoHeight,
            rotationDegrees = rotationDegrees,
          )
      }
    } catch (e: Exception) {
      Log.w(TAG, "MediaMetadataRetriever failed for $uri", e)
    } finally {
      runCatching { retriever.release() }
    }
    return AudioFileMetadata(
      displayName = displayName,
      durationMs = durationMs,
      isVideo = isVideo,
      videoAspectRatio = videoAspectRatio,
    )
  }

  /**
   * Decodes [uri] sequentially, delivering 16 kHz mono 100 ms `FloatArray` chunks (and a final
   * remainder chunk at EOS) to [onChunk]. Never loads the full file into memory.
   */
  suspend fun streamMono16kChunks(
    uri: Uri,
    knownDurationMs: Long = 0L,
    onChunk: suspend (samples: FloatArray, decodedMs: Long, totalDurationMs: Long) -> Unit,
  ): Long {
    val pfd =
      context.contentResolver.openFileDescriptor(uri, "r")
        ?: throw IllegalStateException("Cannot open audio file: $uri")
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
      extractor.setDataSource(pfd.fileDescriptor)
      val trackIndex = findAudioTrackIndex(extractor)
      if (trackIndex < 0) {
        throw IllegalStateException("Selected file does not contain an audio track.")
      }
      extractor.selectTrack(trackIndex)
      val inputFormat = extractor.getTrackFormat(trackIndex)
      val mime =
        inputFormat.getString(MediaFormat.KEY_MIME)
          ?: throw IllegalStateException("Missing audio MIME type.")
      val formatDurationMs =
        if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
          inputFormat.getLong(MediaFormat.KEY_DURATION) / 1000L
        } else {
          0L
        }
      val totalDurationMs = maxOf(knownDurationMs, formatDurationMs)

      var sampleRate = inputFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, TARGET_RATE_HZ)
      var channelCount = inputFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1)
      var pcmEncoding =
        if (
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            inputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
        ) {
          inputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
          AudioFormat.ENCODING_PCM_16BIT
        }

      codec =
        MediaCodec.createDecoderByType(mime).apply {
          configure(inputFormat, null, null, 0)
          start()
        }

      val bufferInfo = MediaCodec.BufferInfo()
      val resampler = StreamingResampler(TARGET_RATE_HZ)
      val chunkBuffer = FloatArray(AudioPauseSegmenter.CHUNK_SAMPLES)
      var chunkFill = 0
      var totalEmittedSamples = 0L

      var sawInputEos = false
      var sawOutputEos = false
      var postEosTimeouts = 0
      var monoWorkBuf = FloatArray(4096)

      suspend fun pushResampled(monoCount: Int) {
        if (monoCount <= 0) return
        resampler.resampleAndEmit(monoWorkBuf, monoCount, sampleRate) { sample ->
          chunkBuffer[chunkFill++] = sample
          if (chunkFill == chunkBuffer.size) {
            totalEmittedSamples += chunkFill
            val decodedMs = totalEmittedSamples * 1000L / TARGET_RATE_HZ
            onChunk(chunkBuffer.copyOf(), decodedMs, maxOf(totalDurationMs, decodedMs))
            chunkFill = 0
          }
        }
      }

      while (!sawOutputEos) {
        currentCoroutineContext().ensureActive()
        if (!sawInputEos) {
          val inputIdx = codec.dequeueInputBuffer(DECODE_TIMEOUT_US)
          if (inputIdx >= 0) {
            val inputBuffer = codec.getInputBuffer(inputIdx)
            val sampleSize =
              if (inputBuffer != null) extractor.readSampleData(inputBuffer, 0) else -1
            if (sampleSize < 0) {
              codec.queueInputBuffer(inputIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              sawInputEos = true
            } else {
              val pts = maxOf(0L, extractor.sampleTime)
              codec.queueInputBuffer(inputIdx, 0, sampleSize, pts, 0)
              extractor.advance()
            }
          }
        }

        val outputIdx = codec.dequeueOutputBuffer(bufferInfo, DECODE_TIMEOUT_US)
        when {
          outputIdx >= 0 -> {
            postEosTimeouts = 0
            val outBuf = codec.getOutputBuffer(outputIdx)
            if (
              outBuf != null &&
                bufferInfo.size > 0 &&
                (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
            ) {
              outBuf.position(bufferInfo.offset)
              outBuf.limit(bufferInfo.offset + bufferInfo.size)
              val slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
              val channels = maxOf(1, channelCount)
              val monoCount =
                if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                  val floatBuf = slice.asFloatBuffer()
                  val totalFloats = floatBuf.remaining()
                  val frames = totalFloats / channels
                  if (monoWorkBuf.size < frames) {
                    monoWorkBuf = FloatArray(frames)
                  }
                  for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) {
                      sum += floatBuf.get()
                    }
                    monoWorkBuf[f] = (sum / channels).coerceIn(-1f, 1f)
                  }
                  frames
                } else {
                  val shortBuf = slice.asShortBuffer()
                  val totalShorts = shortBuf.remaining()
                  val frames = totalShorts / channels
                  if (monoWorkBuf.size < frames) {
                    monoWorkBuf = FloatArray(frames)
                  }
                  for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) {
                      sum += shortBuf.get() / 32768f
                    }
                    monoWorkBuf[f] = (sum / channels).coerceIn(-1f, 1f)
                  }
                  frames
                }
              pushResampled(monoCount)
            }
            codec.releaseOutputBuffer(outputIdx, false)
            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
              sawOutputEos = true
            }
          }
          outputIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
            val newFmt = codec.outputFormat
            sampleRate = newFmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
            channelCount = newFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
            if (
              Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
            ) {
              pcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
            }
          }
          outputIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
            if (sawInputEos && ++postEosTimeouts >= MAX_POST_EOS_OUTPUT_TIMEOUTS) {
              sawOutputEos = true
            }
          }
        }
      }

      if (chunkFill > 0) {
        totalEmittedSamples += chunkFill
        val decodedMs = totalEmittedSamples * 1000L / TARGET_RATE_HZ
        onChunk(chunkBuffer.copyOf(chunkFill), decodedMs, maxOf(totalDurationMs, decodedMs))
      }
      return totalEmittedSamples * 1000L / TARGET_RATE_HZ
    } catch (e: CancellationException) {
      throw e
    } finally {
      runCatching { codec?.stop() }
      runCatching { codec?.release() }
      runCatching { extractor.release() }
      runCatching { pfd.close() }
    }
  }

  private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
    for (i in 0 until extractor.trackCount) {
      val format = extractor.getTrackFormat(i)
      val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
      if (mime.startsWith("audio/")) return i
    }
    return -1
  }

  private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int =
    if (containsKey(key)) getInteger(key) else default

  private class StreamingResampler(private val targetRateHz: Int) {
    private var hasPrevSample = false
    private var prevSample = 0f
    private var srcPos = 0.0

    suspend inline fun resampleAndEmit(
      monoInput: FloatArray,
      monoCount: Int,
      inputRateHz: Int,
      emit: suspend (Float) -> Unit,
    ) {
      if (monoCount <= 0) return
      if (inputRateHz == targetRateHz) {
        for (i in 0 until monoCount) {
          emit(monoInput[i])
        }
        prevSample = monoInput[monoCount - 1]
        hasPrevSample = true
        return
      }
      val step = inputRateHz.toDouble() / targetRateHz.toDouble()
      if (!hasPrevSample) {
        prevSample = monoInput[0]
        hasPrevSample = true
      }
      while (srcPos < monoCount - 1.0) {
        val i0 = kotlin.math.floor(srcPos).toInt()
        val frac = (srcPos - i0).toFloat()
        val s0 = if (i0 < 0) prevSample else monoInput[i0]
        val s1 = if (i0 + 1 < 0) prevSample else monoInput[minOf(monoCount - 1, i0 + 1)]
        emit(s0 + (s1 - s0) * frac)
        srcPos += step
      }
      prevSample = monoInput[monoCount - 1]
      srcPos -= monoCount.toDouble()
    }
  }

  companion object {
    const val TARGET_RATE_HZ = 16_000
  }
}
