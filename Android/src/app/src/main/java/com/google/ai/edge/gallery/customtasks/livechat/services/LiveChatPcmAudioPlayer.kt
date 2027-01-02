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
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.services.asr.LiveChatEchoCancellationBridge
import com.google.ai.edge.gallery.services.tts.startOnFirstFrame
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "AGLiveChatPcmPlayer"
internal const val LIVE_TTS_SAMPLE_RATE_HZ = 24000
internal const val LIVE_TTS_BYTES_PER_FRAME = 2
private const val BYTES_PER_SECOND = LIVE_TTS_SAMPLE_RATE_HZ * LIVE_TTS_BYTES_PER_FRAME
private const val AUDIO_BUFFER_BYTES = (BYTES_PER_SECOND * 960) / 1000 // 960 ms ring buffer
private const val MIN_INITIAL_PREBUFFER_BYTES = (BYTES_PER_SECOND * 280) / 1000 // 280 ms fast floor
private const val MIN_FAST_START_CHUNKS = 3
internal const val INITIAL_JITTER_PREBUFFER_BYTES = (BYTES_PER_SECOND * 500) / 1000 // 500 ms target
internal const val RECOVERY_JITTER_PREBUFFER_BYTES = (BYTES_PER_SECOND * 560) / 1000 // 560 ms 1st
private const val MAX_RECOVERY_JITTER_PREBUFFER_BYTES = (BYTES_PER_SECOND * 800) / 1000 // 800 ms 2nd+
private const val MAX_PREBUFFER_HOLD_MS = 1_200L
private const val WRITE_SLICE_BYTES = (BYTES_PER_SECOND * 80) / 1000 // 80 ms per non-blocking slice
private const val WRITE_BACKOFF_MS = 12L
private const val MAX_WRITE_STALL_MS = 2_500L
private const val DRAIN_SAFETY_MARGIN_MS = 300L
private const val DRAIN_POLL_INTERVAL_MS = 80L
private const val MAX_DRAIN_STALL_MS = 600L
internal const val INTER_SEGMENT_MARGIN_FRAMES = 120 // 5 ms natural breath lead-in
private const val MAX_TRIMMED_LEADING_SILENCE_FRAMES = LIVE_TTS_SAMPLE_RATE_HZ / 2 // 500 ms max skip
private const val INTER_SEGMENT_SILENCE_ABS_THRESHOLD = 64 // ~ -54 dB digital silence
private const val MAX_ECHO_REF_QUEUE_FRAMES_24K = 30_000L

/** Abstraction over a streaming PCM hardware track to enable fast deterministic unit testing. */
internal interface PcmAudioTrackSink {
  val isInitialized: Boolean
  val isPlaying: Boolean
  val playbackHeadFrames: Long

  fun play()

  fun pause()

  fun flush()

  fun stop()

  fun release()

  fun writeNonBlocking(bytes: ByteArray, offset: Int, length: Int): Int

  fun setVolume(gain: Float)

  fun setSpeed(speed: Float)

  fun setMarkerListener(targetFrames: Long, onReached: () -> Unit): Boolean

  fun clearMarkerListener()
}

private class AndroidPcmAudioTrackSink(private val track: AudioTrack) : PcmAudioTrackSink {
  override val isInitialized: Boolean
    get() = track.state == AudioTrack.STATE_INITIALIZED

  override val isPlaying: Boolean
    get() = track.playState == AudioTrack.PLAYSTATE_PLAYING

  override val playbackHeadFrames: Long
    get() = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)

  override fun play() = track.play()

  override fun pause() = track.pause()

  override fun flush() = track.flush()

  override fun stop() = track.stop()

  override fun release() = track.release()

  override fun writeNonBlocking(bytes: ByteArray, offset: Int, length: Int): Int =
    track.write(bytes, offset, length, AudioTrack.WRITE_NON_BLOCKING)

  override fun setVolume(gain: Float) {
    if (!isInitialized) return
    runCatching { track.setVolume(gain.coerceIn(0f, 1f)) }
  }

  override fun setSpeed(speed: Float) {
    if (!isInitialized || !isPlaying) return
    val clamped = speed.coerceIn(0.2f, 3.0f)
    runCatching {
        track.playbackParams = track.playbackParams.setSpeed(clamped)
      }
      .recoverCatching {
        track.playbackParams = track.playbackParams.setSpeed(clamped.coerceIn(0.5f, 2.0f))
      }
  }

  override fun setMarkerListener(targetFrames: Long, onReached: () -> Unit): Boolean {
    val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull() ?: return false
    val listener =
      object : AudioTrack.OnPlaybackPositionUpdateListener {
        override fun onMarkerReached(t: AudioTrack?) {
          t?.setPlaybackPositionUpdateListener(null)
          onReached()
        }

        override fun onPeriodicNotification(t: AudioTrack?) {}
      }
    track.setPlaybackPositionUpdateListener(listener, Handler(mainLooper))
    val status =
      track.setNotificationMarkerPosition(targetFrames.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    if (status != AudioTrack.SUCCESS) {
      track.setPlaybackPositionUpdateListener(null)
      return false
    }
    return true
  }

  override fun clearMarkerListener() {
    runCatching { track.setPlaybackPositionUpdateListener(null) }
  }
}

/**
 * Streaming 24 kHz mono PCM16 [AudioTrack] player configured with
 * [AudioAttributes.USAGE_VOICE_COMMUNICATION] so Android's audio HAL feeds TTS playback into the
 * hardware acoustic echo canceller reference during full-duplex Live Chat.
 *
 * Uses continuous cross-sentence streaming (draining hardware only on [finishStream]), initial and
 * underrun jitter pre-buffering, non-blocking sliced writes, and lock-free barge-in interruption so
 * live on-device synthesis stays smooth and never deadlocks.
 */
class LiveChatPcmAudioPlayer
internal constructor(
  private val ioDispatcher: CoroutineDispatcher,
  private val createSink: () -> PcmAudioTrackSink,
  private val clockMs: () -> Long = ::defaultClockMs,
  private val pushEchoReference: (ByteArray, Int, Int) -> Unit = { bytes, len, delaySamples ->
    LiveChatEchoCancellationBridge.pushTtsPcm16At24k(
      pcmBytes = bytes,
      lengthBytes = len,
      playbackDelaySamples16k = delaySamples,
    )
  },
  private val notifyPlaybackStopped: () -> Unit = {
    LiveChatEchoCancellationBridge.onPcmPlaybackStopped()
  },
  private val initialPrebufferBytes: Int = INITIAL_JITTER_PREBUFFER_BYTES,
  private val recoveryPrebufferBytes: Int = RECOVERY_JITTER_PREBUFFER_BYTES,
  private val maxRecoveryPrebufferBytes: Int = MAX_RECOVERY_JITTER_PREBUFFER_BYTES,
  private val maxPrebufferHoldMs: Long = MAX_PREBUFFER_HOLD_MS,
  private val drainPollIntervalMs: Long = DRAIN_POLL_INTERVAL_MS,
  private val maxDrainStallMs: Long = MAX_DRAIN_STALL_MS,
  private val maxWriteStallMs: Long = MAX_WRITE_STALL_MS,
) {
  @Inject
  constructor(
    @IoDispatcher ioDispatcher: CoroutineDispatcher
  ) : this(
    ioDispatcher = ioDispatcher,
    createSink = { AndroidPcmAudioTrackSink(createVoiceCommunicationStreamingTrack()) },
  )

  private val stateLock = Any()
  private var activeSink: PcmAudioTrackSink? = null
  private var trackPlayStarted: Boolean = false
  private var cumulativeFramesWritten: Long = 0L
  private var playbackGeneration: Long = 0L
  private var hasStreamedSegmentAudio: Boolean = false
  private val pendingPrebuffer = ArrayList<ByteArray>()
  private var pendingPrebufferBytes: Int = 0
  private var prebufferChunkCount: Int = 0
  private var prebufferStartMs: Long = 0L
  private var isRecoveryBuffering: Boolean = false
  private var underrunRecoveryCount: Int = 0
  private var recoveryTargetBytes: Int = recoveryPrebufferBytes
  @Volatile private var audioWrittenListener: ((ByteArray, Int) -> Unit)? = null
  @Volatile private var currentVolumeGain: Float = 1.0f
  @Volatile private var currentPlaybackSpeed: Float = 1.0f

  /** Registers an optional observer invoked as 24 kHz mono PCM16 slices are written to hardware. */
  fun setAudioWrittenListener(listener: ((ByteArray, Int) -> Unit)?) {
    audioWrittenListener = listener
  }

  /** Sets the PCM track output gain in `[0f, 1f]` immediately (used for barge-in ducking). */
  fun setVolumeGain(gain: Float) {
    val clamped = gain.coerceIn(0f, 1f)
    currentVolumeGain = clamped
    val sink = synchronized(stateLock) { activeSink }
    sink?.setVolume(clamped)
  }

  /** Returns the current PCM volume gain in `[0f, 1f]`. */
  fun currentVolumeGain(): Float = currentVolumeGain

  /** Sets playback speed multiplier in `[0.2f, 3.0f]`, retiming active streaming playback live. */
  fun setPlaybackSpeed(speed: Float) {
    val clamped = speed.coerceIn(0.2f, 3.0f)
    currentPlaybackSpeed = clamped
    val sink = synchronized(stateLock) { activeSink }
    sink?.setSpeed(clamped)
  }

  /** Returns the current PCM playback speed multiplier. */
  fun currentPlaybackSpeed(): Float = currentPlaybackSpeed

  private fun resetPrebufferStateLocked() {
    cumulativeFramesWritten = 0L
    trackPlayStarted = false
    hasStreamedSegmentAudio = false
    pendingPrebuffer.clear()
    pendingPrebufferBytes = 0
    prebufferChunkCount = 0
    prebufferStartMs = 0L
    isRecoveryBuffering = false
    underrunRecoveryCount = 0
    recoveryTargetBytes = recoveryPrebufferBytes
  }

  /** Returns the current hardware playback head frame count if initialized for [expectedGeneration]. */
  fun currentPlaybackHeadFrames(expectedGeneration: Long? = null): Long {
    val sink =
      synchronized(stateLock) {
        if (expectedGeneration != null && playbackGeneration != expectedGeneration) return 0L
        activeSink
      } ?: return 0L
    return if (sink.isInitialized) sink.playbackHeadFrames else 0L
  }

  /**
   * Streams 16-bit mono PCM chunks from [pcmFlow] into the active sink without draining to zero
   * between consecutive segments, keeping audio continuous across sentences.
   *
   * Call [finishStream] at the end of a turn (or before switching to DirectPlayback) to drain all
   * trailing buffered frames.
   *
   * @return `true` if at least one PCM byte was written to the audio track.
   */
  suspend fun playStream(
    pcmFlow: Flow<ByteArray>,
    shouldFlushOnEnd: () -> Boolean = { true },
    onSegmentAnchor: (generation: Long, startTrackFrame: Long) -> Unit = { _, _ -> },
    onSegmentUpdated: (generation: Long, endTrackFrame: Long, trimmedLeadingFrames: Long) -> Unit =
      { _, _, _ -> },
  ): Boolean {
    val session = acquireOrCreateTrackSession()
    val sink = session.sink
    val expectedGeneration = session.generation
    val segmentStartFrame =
      synchronized(stateLock) {
        if (playbackGeneration == expectedGeneration && activeSink === sink) {
          cumulativeFramesWritten + (pendingPrebufferBytes.toLong() / LIVE_TTS_BYTES_PER_FRAME)
        } else {
          0L
        }
      }
    onSegmentAnchor(expectedGeneration, segmentStartFrame)
    var trimmedSegmentHead = !session.isContinuationSegment
    var skippedLeadingSilentFrames = 0
    var totalBytesAccepted = 0L

    fun notifySegmentUpdated() {
      val queuedEndFrame =
        synchronized(stateLock) {
          if (playbackGeneration == expectedGeneration && activeSink === sink) {
            cumulativeFramesWritten + (pendingPrebufferBytes.toLong() / LIVE_TTS_BYTES_PER_FRAME)
          } else {
            segmentStartFrame
          }
        }
      onSegmentUpdated(expectedGeneration, queuedEndFrame, skippedLeadingSilentFrames.toLong())
    }

    pcmFlow.collect { rawChunk ->
      currentCoroutineContext().ensureActive()
      val preparedChunk =
        if (trimmedSegmentHead) {
          alignEvenPcm16(rawChunk)
        } else {
          val aligned = alignEvenPcm16(rawChunk)
          if (aligned.isEmpty()) {
            aligned
          } else {
            val trimmed = trimLeadingDigitalSilence(aligned)
            if (trimmed.second) {
              trimmedSegmentHead = true
              trimmed.first
            } else {
              skippedLeadingSilentFrames += aligned.size / LIVE_TTS_BYTES_PER_FRAME
              if (skippedLeadingSilentFrames >= MAX_TRIMMED_LEADING_SILENCE_FRAMES) {
                trimmedSegmentHead = true
                aligned
              } else {
                trimmed.first
              }
            }
          }
        }
      if (preparedChunk.isEmpty()) {
        notifySegmentUpdated()
        return@collect
      }

      val batch = queueOrFlushChunk(sink, expectedGeneration, preparedChunk) ?: return@collect
      if (batch.chunks.isNotEmpty()) {
        val written =
          writeChunkBatch(
            sink = sink,
            expectedGeneration = expectedGeneration,
            chunks = batch.chunks,
            startPlayAfterFirstWrite = batch.startPlayAfterFirstWrite,
          )
        totalBytesAccepted += written
      }
      notifySegmentUpdated()
    }

    // Flush remaining short/recovery audio at segment end unless a follow-up segment is already
    // queued to top up the jitter buffer seamlessly without playing a tiny fragment first.
    if (shouldFlushOnEnd()) {
      val flushedTail = flushPendingPrebuffer(sink, expectedGeneration, startTrackIfNeeded = true)
      totalBytesAccepted += flushedTail
      notifySegmentUpdated()
    }

    if (totalBytesAccepted > 0L) {
      synchronized(stateLock) {
        if (playbackGeneration == expectedGeneration && activeSink === sink) {
          hasStreamedSegmentAudio = true
        }
      }
      return true
    }
    return synchronized(stateLock) {
      playbackGeneration == expectedGeneration && activeSink === sink && pendingPrebufferBytes > 0
    }
  }

  /**
   * Flushes any trailing pre-buffered audio and suspends until all frames written in the current
   * stream burst have finished playing out or playback stalls / is interrupted.
   */
  suspend fun finishStream() {
    val (sink, expectedGeneration) =
      synchronized(stateLock) {
        activeSink to playbackGeneration
      }
    if (sink != null) {
      flushPendingPrebuffer(sink, expectedGeneration, startTrackIfNeeded = true)
    }

    val (drainSink, totalFrames, drainGen) =
      synchronized(stateLock) {
        val existing = activeSink ?: return@synchronized Triple(null, 0L, playbackGeneration)
        if (playbackGeneration != expectedGeneration) {
          return@synchronized Triple(null, 0L, playbackGeneration)
        }
        Triple(existing, cumulativeFramesWritten, playbackGeneration)
      }
    if (drainSink == null || totalFrames <= 0L) {
      notifyPlaybackStopped()
      return
    }
    awaitDrain(
      sink = drainSink,
      expectedGeneration = drainGen,
      targetFrames = totalFrames,
    )
    notifyPlaybackStopped()
  }

  /**
   * Immediately increments playback generation and pauses/flushes the underlying track without
   * suspending on any coroutine mutex, unblocking active writes on barge-in.
   */
  fun requestStopAndFlushImmediately() {
    notifyPlaybackStopped()
    val sink =
      synchronized(stateLock) {
        playbackGeneration++
        resetPrebufferStateLocked()
        activeSink
      } ?: return
    try {
      if (sink.isInitialized) {
        sink.clearMarkerListener()
        sink.pause()
        sink.flush()
        sink.stop()
      }
    } catch (e: Exception) {
      logWarn("Failed immediate AudioTrack stop/flush", e)
    }
  }

  /** Stops playback immediately and discards buffered audio, preserving an initialized track for reuse. */
  suspend fun stopAndFlush(): Unit =
    withContext(ioDispatcher) {
      notifyPlaybackStopped()
      val sinkToReset =
        synchronized(stateLock) {
          playbackGeneration++
          resetPrebufferStateLocked()
          activeSink
        } ?: return@withContext
      try {
        if (sinkToReset.isInitialized) {
          sinkToReset.clearMarkerListener()
          sinkToReset.pause()
          sinkToReset.flush()
          sinkToReset.stop()
        } else {
          synchronized(stateLock) {
            if (activeSink === sinkToReset) {
              activeSink = null
            }
          }
          sinkToReset.release()
        }
      } catch (e: Exception) {
        logWarn("Failed stopping AudioTrack; releasing it", e)
        synchronized(stateLock) {
          if (activeSink === sinkToReset) {
            activeSink = null
          }
        }
        runCatching { sinkToReset.release() }
      }
    }

  /** Stops playback immediately and releases any underlying native track. */
  suspend fun release(): Unit =
    withContext(ioDispatcher) {
      notifyPlaybackStopped()
      val sinkToRelease =
        synchronized(stateLock) {
          playbackGeneration++
          val existing = activeSink
          activeSink = null
          resetPrebufferStateLocked()
          existing
        } ?: return@withContext
      try {
        if (sinkToRelease.isInitialized) {
          sinkToRelease.clearMarkerListener()
          sinkToRelease.pause()
          sinkToRelease.flush()
          sinkToRelease.stop()
        }
        sinkToRelease.release()
      } catch (e: Exception) {
        logWarn("Failed releasing AudioTrack", e)
      }
    }

  private data class TrackSession(
    val sink: PcmAudioTrackSink,
    val generation: Long,
    val isContinuationSegment: Boolean,
  )

  private data class WriteBatch(
    val chunks: List<ByteArray>,
    val startPlayAfterFirstWrite: Boolean,
  )

  private fun acquireOrCreateTrackSession(): TrackSession =
    synchronized(stateLock) {
      val existing = activeSink
      if (existing != null && existing.isInitialized) {
        existing.setVolume(currentVolumeGain)
        existing.setSpeed(currentPlaybackSpeed)
        return@synchronized TrackSession(
          sink = existing,
          generation = playbackGeneration,
          isContinuationSegment = hasStreamedSegmentAudio,
        )
      }
      if (existing != null) {
        runCatching { existing.release() }
      }
      val newSink = createSink()
      newSink.setVolume(currentVolumeGain)
      activeSink = newSink
      playbackGeneration++
      resetPrebufferStateLocked()
      TrackSession(
        sink = newSink,
        generation = playbackGeneration,
        isContinuationSegment = false,
      )
    }

  private fun queueOrFlushChunk(
    sink: PcmAudioTrackSink,
    expectedGeneration: Long,
    chunk: ByteArray,
  ): WriteBatch? =
    synchronized(stateLock) {
      if (playbackGeneration != expectedGeneration || activeSink !== sink) {
        return null
      }
      if (!trackPlayStarted) {
        if (prebufferStartMs == 0L) {
          prebufferStartMs = clockMs()
        }
        pendingPrebuffer.add(chunk)
        pendingPrebufferBytes += chunk.size
        prebufferChunkCount++
        val elapsedMs = (clockMs() - prebufferStartMs).coerceAtLeast(0L)
        val bufferedAudioMs = (pendingPrebufferBytes.toLong() * 1000L) / BYTES_PER_SECOND
        val fastStartFloor = min(initialPrebufferBytes, MIN_INITIAL_PREBUFFER_BYTES)
        val fastSynthesisRateReady =
          pendingPrebufferBytes >= fastStartFloor &&
            prebufferChunkCount >= MIN_FAST_START_CHUNKS &&
            elapsedMs > 0L &&
            (bufferedAudioMs * 10L) >= (elapsedMs * 18L)
        val timedOutHolding = elapsedMs >= maxPrebufferHoldMs
        if (
          pendingPrebufferBytes >= initialPrebufferBytes ||
            fastSynthesisRateReady ||
            timedOutHolding
        ) {
          val drained = pendingPrebuffer.toList()
          pendingPrebuffer.clear()
          pendingPrebufferBytes = 0
          prebufferChunkCount = 0
          prebufferStartMs = 0L
          trackPlayStarted = true
          return WriteBatch(chunks = drained, startPlayAfterFirstWrite = true)
        }
        return WriteBatch(chunks = emptyList(), startPlayAfterFirstWrite = false)
      }

      if (recoveryPrebufferBytes > 0) {
        if (!isRecoveryBuffering) {
          val head = sink.playbackHeadFrames
          if (cumulativeFramesWritten > 0L && head >= cumulativeFramesWritten) {
            isRecoveryBuffering = true
            prebufferStartMs = clockMs()
            underrunRecoveryCount++
            recoveryTargetBytes =
              if (underrunRecoveryCount <= 1) {
                recoveryPrebufferBytes
              } else {
                max(recoveryPrebufferBytes, maxRecoveryPrebufferBytes)
              }
          }
        }
        if (isRecoveryBuffering) {
          pendingPrebuffer.add(chunk)
          pendingPrebufferBytes += chunk.size
          val elapsedRecoveryMs = (clockMs() - prebufferStartMs).coerceAtLeast(0L)
          if (
            pendingPrebufferBytes >= recoveryTargetBytes ||
              elapsedRecoveryMs >= maxPrebufferHoldMs
          ) {
            val drained = pendingPrebuffer.toList()
            pendingPrebuffer.clear()
            pendingPrebufferBytes = 0
            prebufferChunkCount = 0
            prebufferStartMs = 0L
            isRecoveryBuffering = false
            return WriteBatch(chunks = drained, startPlayAfterFirstWrite = false)
          }
          return WriteBatch(chunks = emptyList(), startPlayAfterFirstWrite = false)
        }
      }

      WriteBatch(chunks = listOf(chunk), startPlayAfterFirstWrite = false)
    }

  private suspend fun flushPendingPrebuffer(
    sink: PcmAudioTrackSink,
    expectedGeneration: Long,
    startTrackIfNeeded: Boolean,
  ): Long {
    val (chunks, shouldStart) =
      synchronized(stateLock) {
        if (playbackGeneration != expectedGeneration || activeSink !== sink) {
          return 0L
        }
        val drained = pendingPrebuffer.toList()
        pendingPrebuffer.clear()
        pendingPrebufferBytes = 0
        prebufferChunkCount = 0
        prebufferStartMs = 0L
        isRecoveryBuffering = false
        val needStart = startTrackIfNeeded && !trackPlayStarted && drained.isNotEmpty()
        if (needStart) {
          trackPlayStarted = true
        }
        drained to needStart
      }
    if (chunks.isEmpty()) {
      if (startTrackIfNeeded) {
        ensureTrackPlayingIfHasFrames(sink, expectedGeneration)
      }
      return 0L
    }
    return writeChunkBatch(
      sink = sink,
      expectedGeneration = expectedGeneration,
      chunks = chunks,
      startPlayAfterFirstWrite = shouldStart,
    )
  }

  private fun ensureTrackPlayingIfHasFrames(sink: PcmAudioTrackSink, expectedGeneration: Long) {
    synchronized(stateLock) {
      if (
        playbackGeneration == expectedGeneration &&
          activeSink === sink &&
          cumulativeFramesWritten > 0L &&
          sink.isInitialized
      ) {
        trackPlayStarted = true
        sink.setVolume(currentVolumeGain)
        if (!sink.isPlaying) {
          runCatching { sink.play() }
        }
        sink.setSpeed(currentPlaybackSpeed)
      }
    }
  }

  private suspend fun writeChunkBatch(
    sink: PcmAudioTrackSink,
    expectedGeneration: Long,
    chunks: List<ByteArray>,
    startPlayAfterFirstWrite: Boolean,
  ): Long {
    var totalWritten = 0L
    var startedPlay = !startPlayAfterFirstWrite
    for (chunk in chunks) {
      var offset = 0
      var zeroWriteStartMs = 0L
      var lastObservedHead = -1L
      while (offset < chunk.size) {
        currentCoroutineContext().ensureActive()
        val isValid =
          synchronized(stateLock) {
            playbackGeneration == expectedGeneration &&
              activeSink === sink &&
              sink.isInitialized
          }
        if (!isValid) return totalWritten

        val sliceLen = min(WRITE_SLICE_BYTES, chunk.size - offset)
        val written = sink.writeNonBlocking(chunk, offset, sliceLen)
        when {
          written > 0 -> {
            val head = sink.playbackHeadFrames
            var queuedFrames24k = 0L
            val committed =
              synchronized(stateLock) {
                if (playbackGeneration != expectedGeneration || activeSink !== sink) {
                  false
                } else {
                  cumulativeFramesWritten += written.toLong() / LIVE_TTS_BYTES_PER_FRAME
                  queuedFrames24k =
                    (cumulativeFramesWritten - head).coerceIn(0L, MAX_ECHO_REF_QUEUE_FRAMES_24K)
                  true
                }
              }
            if (!committed) return totalWritten

            val aecSlice =
              if (offset == 0 && written == chunk.size) {
                chunk
              } else {
                chunk.copyOfRange(offset, offset + written)
              }
            val delaySamples16k = ((queuedFrames24k * 2L) / 3L).toInt()
            pushEchoReference(aecSlice, written, delaySamples16k)
            audioWrittenListener?.invoke(aecSlice, written)

            offset += written
            totalWritten += written.toLong()
            zeroWriteStartMs = 0L
            lastObservedHead = head

            if (!startedPlay) {
              startedPlay = true
              ensureTrackPlayingIfHasFrames(sink, expectedGeneration)
            }
          }
          written == 0 -> {
            if (!startedPlay) {
              startedPlay = true
              ensureTrackPlayingIfHasFrames(sink, expectedGeneration)
            } else if (sink.isInitialized && !sink.isPlaying) {
              runCatching { sink.play() }
              sink.setSpeed(currentPlaybackSpeed)
            }
            val head = sink.playbackHeadFrames
            val now = clockMs()
            if (zeroWriteStartMs == 0L || head != lastObservedHead) {
              zeroWriteStartMs = now
              lastObservedHead = head
            } else if (now - zeroWriteStartMs >= maxWriteStallMs) {
              logWarn("AudioTrack write stalled for ${now - zeroWriteStartMs}ms; resetting track")
              dropBrokenSink(sink, expectedGeneration)
              return totalWritten
            }
            delay(WRITE_BACKOFF_MS)
          }
          else -> {
            dropBrokenSink(sink, expectedGeneration)
            throw IllegalStateException("AudioTrack.write failed with error code $written")
          }
        }
      }
    }
    if (!startedPlay && totalWritten > 0L) {
      ensureTrackPlayingIfHasFrames(sink, expectedGeneration)
    }
    return totalWritten
  }

  private fun dropBrokenSink(sink: PcmAudioTrackSink, expectedGeneration: Long) {
    val shouldRelease =
      synchronized(stateLock) {
        if (playbackGeneration == expectedGeneration && activeSink === sink) {
          activeSink = null
          resetPrebufferStateLocked()
          true
        } else {
          false
        }
      }
    if (shouldRelease) {
      notifyPlaybackStopped()
      runCatching { sink.release() }
    }
  }

  /**
   * Awaits playback completion for [targetFrames] on [sink] using marker notification paired with a
   * progress watchdog so a missed marker or stalled audio HAL can never wedge Live Chat.
   */
  private suspend fun awaitDrain(
    sink: PcmAudioTrackSink,
    expectedGeneration: Long,
    targetFrames: Long,
  ) {
    if (targetFrames <= 0L || !sink.isInitialized) return
    val currentHead = sink.playbackHeadFrames
    if (currentHead >= targetFrames) return

    val remainingFrames = (targetFrames - currentHead).coerceAtLeast(0L)
    val timeoutMs = ((remainingFrames * 1000L) / LIVE_TTS_SAMPLE_RATE_HZ) + DRAIN_SAFETY_MARGIN_MS
    val drainDone = CompletableDeferred<Unit>()

    try {
      sink.setMarkerListener(targetFrames) { drainDone.complete(Unit) }

      val headAfterSet = sink.playbackHeadFrames
      val stillValid =
        synchronized(stateLock) {
          playbackGeneration == expectedGeneration && activeSink === sink
        }
      if (!stillValid || headAfterSet >= targetFrames) {
        return
      }

      withTimeoutOrNull(timeoutMs) {
        coroutineScope {
          val watchdogJob =
            launch {
              var lastHead = headAfterSet
              var lastProgressAtMs = clockMs()
              while (!drainDone.isCompleted) {
                delay(drainPollIntervalMs)
                val active =
                  synchronized(stateLock) {
                    playbackGeneration == expectedGeneration && activeSink === sink
                  }
                if (!active || !sink.isInitialized) {
                  drainDone.complete(Unit)
                  return@launch
                }
                val headNow = sink.playbackHeadFrames
                if (headNow >= targetFrames) {
                  drainDone.complete(Unit)
                  return@launch
                }
                val now = clockMs()
                if (headNow > lastHead) {
                  lastHead = headNow
                  lastProgressAtMs = now
                } else {
                  val stalledMs = now - lastProgressAtMs
                  val notPlaying = !sink.isPlaying
                  if (
                    stalledMs >= maxDrainStallMs ||
                      (notPlaying && stalledMs >= drainPollIntervalMs * 2)
                  ) {
                    logWarn(
                      "AudioTrack drain watchdog exited after ${stalledMs}ms stall ($headNow/$targetFrames)"
                    )
                    drainDone.complete(Unit)
                    return@launch
                  }
                }
              }
            }
          drainDone.await()
          watchdogJob.cancel()
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logWarn("Error awaiting AudioTrack marker drain", e)
    } finally {
      sink.clearMarkerListener()
    }
  }

  private fun logWarn(message: String, error: Throwable? = null) {
    runCatching {
      if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
    }
  }
}

private fun defaultClockMs(): Long =
  runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.nanoTime() / 1_000_000L }

private fun alignEvenPcm16(chunk: ByteArray): ByteArray {
  val evenLen = chunk.size and 1.inv()
  if (evenLen <= 0) return ByteArray(0)
  return if (evenLen == chunk.size) chunk else chunk.copyOf(evenLen)
}

/**
 * Strips leading near-zero digital silence at the start of continuation segments (`N > 0`),
 * preserving [INTER_SEGMENT_MARGIN_FRAMES] lead-in frames before speech begins so back-to-back
 * utterances connect smoothly without awkward half-second gaps.
 *
 * Returns `(trimmedBytes, foundSpeechSignal)`.
 */
internal fun trimLeadingDigitalSilence(chunk: ByteArray): Pair<ByteArray, Boolean> {
  val sampleCount = chunk.size / LIVE_TTS_BYTES_PER_FRAME
  if (sampleCount <= 0) return ByteArray(0) to false
  var firstNonSilent = -1
  for (i in 0 until sampleCount) {
    val lo = chunk[i * 2].toInt() and 0xFF
    val hi = chunk[i * 2 + 1].toInt()
    val sample = ((hi shl 8) or lo).toShort().toInt()
    if (abs(sample) > INTER_SEGMENT_SILENCE_ABS_THRESHOLD) {
      firstNonSilent = i
      break
    }
  }
  if (firstNonSilent < 0) {
    return ByteArray(0) to false
  }
  val keepStartSample = (firstNonSilent - INTER_SEGMENT_MARGIN_FRAMES).coerceAtLeast(0)
  if (keepStartSample == 0) {
    return chunk to true
  }
  return chunk.copyOfRange(keepStartSample * LIVE_TTS_BYTES_PER_FRAME, chunk.size) to true
}

private fun createVoiceCommunicationStreamingTrack(): AudioTrack {
  val minBufSize =
    AudioTrack.getMinBufferSize(
      LIVE_TTS_SAMPLE_RATE_HZ,
      AudioFormat.CHANNEL_OUT_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
    )
  val bufferSize = max(minBufSize, AUDIO_BUFFER_BYTES)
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
        .setSampleRate(LIVE_TTS_SAMPLE_RATE_HZ)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build()
    )
    .setBufferSizeInBytes(bufferSize)
    .setTransferMode(AudioTrack.MODE_STREAM)
    .build()
    .startOnFirstFrame()
}
