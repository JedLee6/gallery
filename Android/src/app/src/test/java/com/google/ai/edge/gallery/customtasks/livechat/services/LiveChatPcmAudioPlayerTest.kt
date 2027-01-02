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

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveChatPcmAudioPlayerTest {

  private class FakePcmAudioTrackSink : PcmAudioTrackSink {
    override var isInitialized: Boolean = true
    override var isPlaying: Boolean = false
    override var playbackHeadFrames: Long = 0L

    var playCount = 0
    var pauseCount = 0
    var flushCount = 0
    var stopCount = 0
    var releaseCount = 0
    val writtenChunks = mutableListOf<ByteArray>()
    var totalBytesWritten = 0L
    var rejectWritesWithZero = false
    var autoReachMarker: Boolean = false
    var onMarkerCallback: (() -> Unit)? = null
    var lastVolumeGain: Float = 1.0f
    var lastSpeed: Float = 1.0f

    override fun play() {
      isPlaying = true
      playCount++
    }

    override fun pause() {
      isPlaying = false
      pauseCount++
    }

    override fun flush() {
      flushCount++
      playbackHeadFrames = 0L
    }

    override fun stop() {
      isPlaying = false
      stopCount++
    }

    override fun release() {
      isInitialized = false
      isPlaying = false
      releaseCount++
    }

    override fun writeNonBlocking(bytes: ByteArray, offset: Int, length: Int): Int {
      if (rejectWritesWithZero) return 0
      writtenChunks.add(bytes.copyOfRange(offset, offset + length))
      totalBytesWritten += length.toLong()
      return length
    }

    override fun setVolume(gain: Float) {
      lastVolumeGain = gain
    }

    override fun setSpeed(speed: Float) {
      if (isInitialized && isPlaying) {
        lastSpeed = speed
      }
    }

    override fun setMarkerListener(targetFrames: Long, onReached: () -> Unit): Boolean {
      onMarkerCallback = onReached
      if (autoReachMarker) {
        playbackHeadFrames = targetFrames
        onReached()
      }
      return true
    }

    override fun clearMarkerListener() {
      onMarkerCallback = null
    }
  }

  private fun tonePcmBytes(sampleCount: Int, amplitude: Short = 1500): ByteArray {
    val buf = ByteBuffer.allocate(sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
    repeat(sampleCount) { idx ->
      val sample = if (idx % 2 == 0) amplitude else (-amplitude).toShort()
      buf.putShort(sample)
    }
    return buf.array()
  }

  private fun silentThenTonePcmBytes(silentSamples: Int, activeSamples: Int): ByteArray {
    val buf = ByteBuffer.allocate((silentSamples + activeSamples) * 2).order(ByteOrder.LITTLE_ENDIAN)
    repeat(silentSamples) { buf.putShort(0) }
    repeat(activeSamples) { buf.putShort(2000) }
    return buf.array()
  }

  @Test
  fun gaplessMultiSegment_doesNotDrainOrStopBetweenSentences() = runBlocking {
    val sink = FakePcmAudioTrackSink().apply { autoReachMarker = false }
    val fakeClock = AtomicLong(1_000L)
    val player =
      LiveChatPcmAudioPlayer(
        ioDispatcher = Dispatchers.Unconfined,
        createSink = { sink },
        clockMs = { fakeClock.get() },
        pushEchoReference = { _, _, _ -> },
        notifyPlaybackStopped = {},
        drainPollIntervalMs = 20L,
        maxDrainStallMs = 200L,
      )

    // Write two consecutive full sentences: hardware head remains at 0 (still playing buffered audio),
    // proving playStream() does not block waiting for full drain between sentences.
    val chunk1 = tonePcmBytes(6_000) // 250 ms >= 200 ms startup prebuffer
    val chunk2 = tonePcmBytes(6_000)
    assertTrue(player.playStream(flowOf(chunk1)))
    assertTrue(sink.isPlaying)
    assertEquals(0, sink.stopCount)

    assertTrue(player.playStream(flowOf(chunk2)))
    assertEquals(1, sink.playCount)
    assertEquals(0, sink.flushCount)
    assertEquals(24_000L, sink.totalBytesWritten)

    // Only finishStream drains to completion.
    sink.autoReachMarker = true
    player.finishStream()
    assertEquals(12_000L, sink.playbackHeadFrames)
  }

  @Test
  fun startupJitterPrebuffer_holdsSmallInitialChunkUntilThresholdOrFlowCompletion() = runBlocking {
    val sink = FakePcmAudioTrackSink()
    val player =
      LiveChatPcmAudioPlayer(
        ioDispatcher = Dispatchers.Unconfined,
        createSink = { sink },
        pushEchoReference = { _, _, _ -> },
        notifyPlaybackStopped = {},
        initialPrebufferBytes = 9_600, // 200 ms
      )

    val secondChunkGate = CompletableDeferred<Unit>()
    val sawWriteBeforeGate = AtomicBoolean(false)

    val job =
      launch {
        player.playStream(
          flow {
            emit(tonePcmBytes(2_000)) // 4,000 bytes (< 9,600)
            sawWriteBeforeGate.set(sink.totalBytesWritten > 0L)
            secondChunkGate.await()
            emit(tonePcmBytes(3_000)) // +6,000 = 10,000 bytes (>= 9,600)
          }
        )
      }

    // Small initial chunk is held in jitter prebuffer instead of starting hardware on 1 tiny fragment.
    kotlinx.coroutines.yield()
    assertFalse(sawWriteBeforeGate.get())
    assertFalse(sink.isPlaying)

    secondChunkGate.complete(Unit)
    job.join()

    assertTrue(sink.isPlaying)
    assertEquals(10_000L, sink.totalBytesWritten)
  }

  @Test
  fun shortCompleteUtteranceBelowThreshold_flushesAndPlaysImmediatelyOnFlowEnd() = runBlocking {
    val sink = FakePcmAudioTrackSink()
    val player =
      LiveChatPcmAudioPlayer(
        ioDispatcher = Dispatchers.Unconfined,
        createSink = { sink },
        pushEchoReference = { _, _, _ -> },
        notifyPlaybackStopped = {},
        initialPrebufferBytes = 9_600,
      )

    val shortReply = tonePcmBytes(1_200) // 2,400 bytes (50 ms "Okay!")
    assertTrue(player.playStream(flowOf(shortReply)))
    assertTrue(sink.isPlaying)
    assertEquals(2_400L, sink.totalBytesWritten)
  }

  @Test
  fun continuationSegment_trimsExcessLeadingSilencePreservingMargin() = runBlocking {
    val sink = FakePcmAudioTrackSink()
    val player =
      LiveChatPcmAudioPlayer(
        ioDispatcher = Dispatchers.Unconfined,
        createSink = { sink },
        pushEchoReference = { _, _, _ -> },
        notifyPlaybackStopped = {},
        initialPrebufferBytes = 100,
        recoveryPrebufferBytes = 0,
      )

    val seg1 = tonePcmBytes(4_800)
    assertTrue(player.playStream(flowOf(seg1)))
    val writtenAfterSeg1 = sink.totalBytesWritten

    // Seg 2 starts with 4,800 zeros (200 ms) + 480 active samples (20 ms).
    val seg2 = silentThenTonePcmBytes(silentSamples = 4_800, activeSamples = 480)
    assertTrue(player.playStream(flowOf(seg2)))
    val seg2BytesWritten = sink.totalBytesWritten - writtenAfterSeg1
    val expectedSeg2Bytes = (INTER_SEGMENT_MARGIN_FRAMES + 480) * LIVE_TTS_BYTES_PER_FRAME
    assertEquals(expectedSeg2Bytes.toLong(), seg2BytesWritten)
  }

  @Test
  fun requestStopAndFlushImmediately_unblocksFullTrackWriteWithoutDeadlock() = runBlocking {
    val sink = FakePcmAudioTrackSink()
    val player =
      LiveChatPcmAudioPlayer(
        ioDispatcher = Dispatchers.Unconfined,
        createSink = { sink },
        clockMs = { System.currentTimeMillis() },
        pushEchoReference = { _, _, _ -> },
        notifyPlaybackStopped = {},
        initialPrebufferBytes = 100,
        recoveryPrebufferBytes = 0,
        maxWriteStallMs = 5_000L,
      )

    // Pre-seed playing sink, then simulate a full AudioTrack ring buffer.
    assertTrue(player.playStream(flowOf(tonePcmBytes(400))))
    sink.rejectWritesWithZero = true

    val writerJob =
      launch(Dispatchers.Default) {
        player.playStream(flowOf(tonePcmBytes(2_000)))
      }

    // Wait briefly so writer enters non-blocking backoff loop, then trigger synchronous barge-in stop.
    kotlinx.coroutines.delay(30L)
    player.requestStopAndFlushImmediately()
    writerJob.join()

    assertEquals(1, sink.flushCount)
    assertEquals(1, sink.pauseCount)
    assertFalse(sink.isPlaying)
  }

  @Test
  fun drainWatchdog_exitsCleanlyWhenPlaybackHeadStalls() = runBlocking {
    val sink = FakePcmAudioTrackSink().apply { autoReachMarker = false }
    val fakeClock = AtomicLong(0L)
    val player =
      LiveChatPcmAudioPlayer(
        ioDispatcher = Dispatchers.Unconfined,
        createSink = { sink },
        clockMs = { fakeClock.addAndGet(100L) },
        pushEchoReference = { _, _, _ -> },
        notifyPlaybackStopped = {},
        initialPrebufferBytes = 100,
        recoveryPrebufferBytes = 0,
        drainPollIntervalMs = 10L,
        maxDrainStallMs = 150L,
      )

    assertTrue(player.playStream(flowOf(tonePcmBytes(24_000)))) // 1 second of audio buffered
    // Simulate HAL stall: playbackHeadFrames never reaches 24,000 and stops advancing.
    player.finishStream()

    assertTrue(sink.playbackHeadFrames < 24_000L)
  }

  @Test
  fun adaptiveStartupPrebuffer_fastRateStartsEarlyWhileNearRealtimeHoldsUntilFullTarget() =
    runBlocking {
      // Fast engine (>= 1.8x realtime over >= 3 chunks): 300 ms audio in 80 ms -> starts early
      val fastSink = FakePcmAudioTrackSink()
      val fastClock = AtomicLong(1_000L)
      val fastPlayer =
        LiveChatPcmAudioPlayer(
          ioDispatcher = Dispatchers.Unconfined,
          createSink = { fastSink },
          clockMs = { fastClock.get() },
          pushEchoReference = { _, _, _ -> },
          notifyPlaybackStopped = {},
        )
      val fastGate = CompletableDeferred<Unit>()
      val wroteAfterThirdFastChunk = AtomicBoolean(false)
      val fastJob =
        launch {
          fastPlayer.playStream(
            flow {
              emit(tonePcmBytes(2_400)) // 100 ms
              fastClock.set(1_040L)
              emit(tonePcmBytes(2_400)) // +100 = 200 ms
              fastClock.set(1_080L)
              emit(tonePcmBytes(2_400)) // +100 = 300 ms in 80 ms (>= 1.8x) >= 280 ms floor
              wroteAfterThirdFastChunk.set(fastSink.isPlaying)
              fastGate.await()
            }
          )
        }
      kotlinx.coroutines.yield()
      assertTrue(wroteAfterThirdFastChunk.get())
      fastGate.complete(Unit)
      fastJob.join()

      // Jittery CPU engine (< 1.8x realtime, e.g. PocketTTS): holds past 300 ms until 500 ms target
      val slowSink = FakePcmAudioTrackSink()
      val slowClock = AtomicLong(1_000L)
      val slowPlayer =
        LiveChatPcmAudioPlayer(
          ioDispatcher = Dispatchers.Unconfined,
          createSink = { slowSink },
          clockMs = { slowClock.get() },
          pushEchoReference = { _, _, _ -> },
          notifyPlaybackStopped = {},
        )
      val slowGate = CompletableDeferred<Unit>()
      val playingBeforeTarget = AtomicBoolean(true)
      val slowJob =
        launch {
          slowPlayer.playStream(
            flow {
              emit(tonePcmBytes(3_600)) // 150 ms
              slowClock.set(1_300L)
              emit(tonePcmBytes(3_600)) // 300 ms in 300 ms (1.0x < 1.8x)
              playingBeforeTarget.set(slowSink.isPlaying)
              slowGate.await()
              emit(tonePcmBytes(5_200)) // +216 ms = 516 ms >= 500 ms target
            }
          )
        }
      kotlinx.coroutines.yield()
      assertFalse(playingBeforeTarget.get())
      assertEquals(0L, slowSink.totalBytesWritten)

      slowGate.complete(Unit)
      slowJob.join()
      assertTrue(slowSink.isPlaying)
      assertEquals(24_800L, slowSink.totalBytesWritten)
    }

  @Test
  fun shouldFlushOnEndFalse_keepsShortSegmentBufferedToMergeWithFollowUpSegment() = runBlocking {
    val sink = FakePcmAudioTrackSink()
    val fakeClock = AtomicLong(1_000L)
    val player =
      LiveChatPcmAudioPlayer(
        ioDispatcher = Dispatchers.Unconfined,
        createSink = { sink },
        clockMs = { fakeClock.get() },
        pushEchoReference = { _, _, _ -> },
        notifyPlaybackStopped = {},
        initialPrebufferBytes = 9_600, // 200 ms
      )

    // Segment 1 is short (100 ms) and follow-up segment is already queued -> stays prebuffered.
    assertTrue(player.playStream(flowOf(tonePcmBytes(2_400)), shouldFlushOnEnd = { false }))
    assertFalse(sink.isPlaying)
    assertEquals(0L, sink.totalBytesWritten)

    // Segment 2 adds 150 ms -> hits 250 ms >= 200 ms and starts seamlessly together!
    assertTrue(player.playStream(flowOf(tonePcmBytes(3_600)), shouldFlushOnEnd = { true }))
    assertTrue(sink.isPlaying)
    assertEquals(12_000L, sink.totalBytesWritten)
  }

  @Test
  fun underrunRecoveryBuffer_holdsSingleSmallChunkUntilDeepCushionReached() = runBlocking {
    val sink = FakePcmAudioTrackSink()
    val fakeClock = AtomicLong(1_000L)
    val player =
      LiveChatPcmAudioPlayer(
        ioDispatcher = Dispatchers.Unconfined,
        createSink = { sink },
        clockMs = { fakeClock.get() },
        pushEchoReference = { _, _, _ -> },
        notifyPlaybackStopped = {},
        initialPrebufferBytes = 4_800, // 100 ms startup
        recoveryPrebufferBytes = 19_200, // 400 ms recovery cushion
      )
    val gate = CompletableDeferred<Unit>()
    val wroteDuringRecovery = AtomicBoolean(true)

    val job =
      launch {
        player.playStream(
          flow {
            emit(tonePcmBytes(2_400)) // 4,800 bytes starts playback immediately
            // Simulate hardware underrun: head caught up to written frames (2,400)
            sink.playbackHeadFrames = 2_400L
            emit(tonePcmBytes(4_800)) // 9,600 bytes (< 19,200 recovery) -> must buffer, not play
            wroteDuringRecovery.set(sink.totalBytesWritten > 4_800L)
            gate.await()
            emit(tonePcmBytes(4_800)) // +9,600 = 19,200 bytes -> releases recovery batch cleanly
          }
        )
      }

    kotlinx.coroutines.yield()
    assertFalse(wroteDuringRecovery.get())
    gate.complete(Unit)
    job.join()

    assertEquals(4_800L + 19_200L, sink.totalBytesWritten)
  }

  @Test
  fun setVolumeGainAndPlaybackSpeed_applyToActivePlayingSinkAndNewSessions() = runBlocking {
    val sink = FakePcmAudioTrackSink()
    val fakeClock = AtomicLong(1_000L)
    val player =
      LiveChatPcmAudioPlayer(
        ioDispatcher = Dispatchers.Unconfined,
        createSink = { sink },
        clockMs = { fakeClock.get() },
        pushEchoReference = { _, _, _ -> },
        notifyPlaybackStopped = {},
        initialPrebufferBytes = 4_800,
      )

    player.setVolumeGain(0.2f)
    player.setPlaybackSpeed(1.8f)

    assertTrue(player.playStream(flowOf(tonePcmBytes(2_400)), shouldFlushOnEnd = { true }))
    assertTrue(sink.isPlaying)
    assertEquals(0.2f, sink.lastVolumeGain, 0.001f)
    assertEquals(1.8f, sink.lastSpeed, 0.001f)

    // Live updates mid-playback adjust volume and speed immediately.
    player.setVolumeGain(1.0f)
    player.setPlaybackSpeed(2.4f)
    assertEquals(1.0f, sink.lastVolumeGain, 0.001f)
    assertEquals(2.4f, sink.lastSpeed, 0.001f)
  }
}
