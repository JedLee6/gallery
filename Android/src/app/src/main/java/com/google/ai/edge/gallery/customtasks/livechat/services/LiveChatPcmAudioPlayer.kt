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

package com.google.ai.edge.gallery.customtasks.livechat.services

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.services.asr.LiveChatEchoCancellationBridge
import com.google.ai.edge.gallery.services.tts.startOnFirstFrame
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "AGLiveChatPcmPlayer"
private const val SAMPLE_RATE_HZ = 24000
private const val MIN_AUDIO_BUFFER_BYTES = 4096 * 4
private const val BYTES_PER_FRAME = 2L
private const val DRAIN_SAFETY_MARGIN_MS = 250L

/**
 * Streaming 24 kHz mono PCM16 [AudioTrack] player configured with
 * [AudioAttributes.USAGE_VOICE_COMMUNICATION] so Android's audio HAL feeds TTS playback into the
 * hardware acoustic echo canceller reference during full-duplex Live Chat.
 */
class LiveChatPcmAudioPlayer
internal constructor(
  private val ioDispatcher: CoroutineDispatcher,
  private val createTrack: () -> AudioTrack,
) {
  @Inject
  constructor(
    @IoDispatcher ioDispatcher: CoroutineDispatcher
  ) : this(ioDispatcher, ::createVoiceCommunicationStreamingTrack)

  private val mutex = Mutex()
  private var activeTrack: AudioTrack? = null
  private var cumulativeFramesWritten: Long = 0L

  suspend fun playStream(pcmFlow: Flow<ByteArray>): Boolean {
    val (track, initialFrames) = getOrCreateTrackWithFrameOffset()
    var totalBytesWritten = 0L
    pcmFlow.collect { pcmChunk ->
      if (pcmChunk.isNotEmpty()) {
        val written = writeChunk(track, pcmChunk)
        check(written >= 0) { "AudioTrack.write failed with error code $written" }
        totalBytesWritten += written.toLong()
      }
    }
    if (totalBytesWritten <= 0L) {
      return false
    }
    awaitDrain(track = track, initialFrames = initialFrames, totalBytesWritten = totalBytesWritten)
    return true
  }

  suspend fun finishStream() {
    val (track, totalFrames) =
      mutex.withLock {
        val existing = activeTrack ?: return@withLock null to 0L
        existing to cumulativeFramesWritten
      }
    if (track == null || totalFrames <= 0L) {
      LiveChatEchoCancellationBridge.onPcmPlaybackStopped()
      return
    }
    awaitDrain(track = track, initialFrames = 0L, totalBytesWritten = totalFrames * BYTES_PER_FRAME)
    LiveChatEchoCancellationBridge.onPcmPlaybackStopped()
  }

  suspend fun stopAndFlush(): Unit =
    withContext(ioDispatcher) {
      LiveChatEchoCancellationBridge.onPcmPlaybackStopped()
      mutex.withLock {
        val track = activeTrack ?: return@withLock
        cumulativeFramesWritten = 0L
        try {
          if (track.state == AudioTrack.STATE_INITIALIZED) {
            track.setPlaybackPositionUpdateListener(null)
            track.pause()
            track.flush()
            track.stop()
          } else {
            activeTrack = null
            track.release()
          }
        } catch (e: Exception) {
          Log.w(TAG, "Failed stopping AudioTrack; releasing it", e)
          activeTrack = null
          runCatching { track.release() }
        }
      }
    }

  suspend fun release(): Unit =
    withContext(ioDispatcher) {
      LiveChatEchoCancellationBridge.onPcmPlaybackStopped()
      val trackToRelease =
        mutex.withLock {
          val existing = activeTrack
          activeTrack = null
          cumulativeFramesWritten = 0L
          existing
        } ?: return@withContext
      try {
        if (trackToRelease.state == AudioTrack.STATE_INITIALIZED) {
          trackToRelease.setPlaybackPositionUpdateListener(null)
          trackToRelease.pause()
          trackToRelease.flush()
          trackToRelease.stop()
        }
        trackToRelease.release()
      } catch (e: Exception) {
        Log.w(TAG, "Failed releasing AudioTrack", e)
      }
    }

  private suspend fun getOrCreateTrackWithFrameOffset(): Pair<AudioTrack, Long> = mutex.withLock {
    activeTrack?.let { existing ->
      if (existing.state == AudioTrack.STATE_INITIALIZED) {
        if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) {
          existing.play()
        }
        return@withLock existing to cumulativeFramesWritten
      }
      runCatching { existing.release() }
    }
    val track = createTrack()
    track.play()
    activeTrack = track
    cumulativeFramesWritten = 0L
    track to 0L
  }

  private suspend fun writeChunk(track: AudioTrack, pcmChunk: ByteArray): Int = mutex.withLock {
    if (activeTrack === track && track.state == AudioTrack.STATE_INITIALIZED) {
      val written = track.write(pcmChunk, 0, pcmChunk.size)
      when {
        written > 0 -> {
          val head = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
          val framesAdded = written.toLong() / BYTES_PER_FRAME
          cumulativeFramesWritten += framesAdded
          val queuedFrames24k = (cumulativeFramesWritten - head).coerceIn(0L, 24_000L)
          val delaySamples16k = ((queuedFrames24k * 2L) / 3L).toInt()
          LiveChatEchoCancellationBridge.pushTtsPcm16At24k(
            pcmBytes = pcmChunk,
            lengthBytes = written,
            playbackDelaySamples16k = delaySamples16k,
          )
        }
        written < 0 -> {
          activeTrack = null
          cumulativeFramesWritten = 0L
          LiveChatEchoCancellationBridge.onPcmPlaybackStopped()
          runCatching { track.release() }
        }
      }
      written
    } else {
      0
    }
  }

  private suspend fun awaitDrain(track: AudioTrack, initialFrames: Long, totalBytesWritten: Long) {
    val totalFramesWritten = totalBytesWritten / BYTES_PER_FRAME
    if (totalFramesWritten <= 0L || track.state != AudioTrack.STATE_INITIALIZED) return

    val targetHead = initialFrames + totalFramesWritten
    val currentHead = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
    if (currentHead >= targetHead) return

    val remainingFrames = (targetHead - currentHead).coerceAtLeast(0L)
    val timeoutMs = ((remainingFrames * 1000L) / SAMPLE_RATE_HZ) + DRAIN_SAFETY_MARGIN_MS

    try {
      withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<Unit> { cont ->
          val listener =
            object : AudioTrack.OnPlaybackPositionUpdateListener {
              override fun onMarkerReached(t: AudioTrack?) {
                t?.setPlaybackPositionUpdateListener(null)
                if (cont.isActive) cont.resume(Unit)
              }

              override fun onPeriodicNotification(t: AudioTrack?) {}
            }
          cont.invokeOnCancellation {
            runCatching { track.setPlaybackPositionUpdateListener(null) }
          }
          track.setPlaybackPositionUpdateListener(listener, Handler(Looper.getMainLooper()))
          val status =
            track.setNotificationMarkerPosition(
              targetHead.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            )
          val headAfterSet = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
          if (status != AudioTrack.SUCCESS || headAfterSet >= targetHead) {
            track.setPlaybackPositionUpdateListener(null)
            if (cont.isActive) cont.resume(Unit)
          }
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Error awaiting AudioTrack marker drain", e)
    }
  }
}

private fun createVoiceCommunicationStreamingTrack(): AudioTrack {
  val minBufSize =
    AudioTrack.getMinBufferSize(
      SAMPLE_RATE_HZ,
      AudioFormat.CHANNEL_OUT_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
    )
  val bufferSize = max(minBufSize, MIN_AUDIO_BUFFER_BYTES)
  return AudioTrack.Builder()
    .setAudioAttributes(
      AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    )
    .setAudioFormat(
      AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(SAMPLE_RATE_HZ)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build()
    )
    .setBufferSizeInBytes(bufferSize)
    .setTransferMode(AudioTrack.MODE_STREAM)
    .build()
    .startOnFirstFrame()
}
