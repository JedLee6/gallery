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
}
