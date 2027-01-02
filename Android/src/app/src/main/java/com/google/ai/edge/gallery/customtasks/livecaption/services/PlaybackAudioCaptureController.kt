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

package com.google.ai.edge.gallery.customtasks.livecaption.services

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.gallery.customtasks.livecaption.models.Pcm16AudioMixer
import com.google.ai.edge.gallery.services.asr.AsrAmplitudeNormalizer
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "AGPlaybackCapture"
private const val SAMPLE_RATE_HZ = 16_000
private const val CHUNK_SAMPLES = 1_600 // 100 ms at 16 kHz
private const val CHUNK_BYTES = CHUNK_SAMPLES * Short.SIZE_BYTES
private const val BUFFER_CHUNKS = 8

/**
 * Captures live internal device playback audio (media, game, unknown audio usages excluding this
 * app's own UID) via Android's [MediaProjection] + [AudioPlaybackCaptureConfiguration] and exposes
 * replaceable 16 kHz mono PCM16 [ParcelFileDescriptor] pipes for any [com.google.ai.edge.gallery.services.asr.AsrService].
 */
class PlaybackAudioCaptureController(
  private val scope: CoroutineScope,
  private val ioDispatcher: CoroutineDispatcher,
  private val onAmplitude: (Float) -> Unit,
  private val onPcmChunk: ((ByteArray, Int, Float) -> Unit)? = null,
  private val onProjectionStoppedBySystem: () -> Unit,
) {
  private val pipeLock = Any()
  private var mediaProjection: MediaProjection? = null
  private var projectionCallback: MediaProjection.Callback? = null
  private var audioRecord: AudioRecord? = null
  private var pumpJob: Job? = null

  private var activeWritePfd: ParcelFileDescriptor? = null
  private var activeOutputStream: OutputStream? = null

  private val isRunning = AtomicBoolean(false)
  @Volatile private var isPaused: Boolean = false
  @Volatile private var includeMicrophone: Boolean = false
  @Volatile private var nextMicRetryElapsedMs: Long = 0L

  @SuppressLint("MissingPermission")
  fun start(projection: MediaProjection, includeMicrophone: Boolean = false): Boolean {
    stop()
    this.includeMicrophone = includeMicrophone
    this.nextMicRetryElapsedMs = 0L
    val captureConfig =
      try {
        AudioPlaybackCaptureConfiguration.Builder(projection)
          .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
          .addMatchingUsage(AudioAttributes.USAGE_GAME)
          .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
          .excludeUid(Process.myUid())
          .build()
      } catch (e: Exception) {
        Log.e(TAG, "Failed creating AudioPlaybackCaptureConfiguration", e)
        runCatching { projection.stop() }
        return false
      }

    val minBufferBytes =
      AudioRecord.getMinBufferSize(
        SAMPLE_RATE_HZ,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      )
    if (minBufferBytes <= 0) {
      Log.e(TAG, "Invalid AudioRecord min buffer size: $minBufferBytes")
      runCatching { projection.stop() }
      return false
    }

    val bufferBytes = maxOf(minBufferBytes, CHUNK_BYTES * BUFFER_CHUNKS)
    val record =
      try {
        AudioRecord.Builder()
          .setAudioPlaybackCaptureConfig(captureConfig)
          .setAudioFormat(
            AudioFormat.Builder()
              .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
              .setSampleRate(SAMPLE_RATE_HZ)
              .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
              .build()
          )
          .setBufferSizeInBytes(bufferBytes)
          .build()
      } catch (e: Exception) {
        Log.e(TAG, "Failed building AudioPlaybackCapture AudioRecord", e)
        runCatching { projection.stop() }
        return false
      }

    if (record.state != AudioRecord.STATE_INITIALIZED) {
      Log.e(TAG, "AudioRecord not initialized (state=${record.state})")
      runCatching { record.release() }
      runCatching { projection.stop() }
      return false
    }

    val callback =
      object : MediaProjection.Callback() {
        override fun onStop() {
          Log.i(TAG, "MediaProjection stopped by system")
          if (isRunning.get()) {
            onProjectionStoppedBySystem()
          }
        }
      }
    runCatching { projection.registerCallback(callback, Handler(Looper.getMainLooper())) }

    try {
      record.startRecording()
    } catch (e: Exception) {
      Log.e(TAG, "Failed starting AudioPlaybackCapture AudioRecord", e)
      runCatching { projection.unregisterCallback(callback) }
      runCatching { record.release() }
      runCatching { projection.stop() }
      return false
    }

    mediaProjection = projection
    projectionCallback = callback
    audioRecord = record
    isPaused = false
    isRunning.set(true)
    pumpJob = scope.launch(ioDispatcher) { pumpPlaybackAudioLoop(record) }
    return true
  }

  fun setIncludeMicrophone(enabled: Boolean) {
    includeMicrophone = enabled
    if (enabled) {
      nextMicRetryElapsedMs = 0L
    }
  }

  fun setPaused(paused: Boolean) {
    isPaused = paused
    if (paused) {
      onAmplitude(0f)
    }
  }

  /**
   * Opens a fresh readable [ParcelFileDescriptor] pipe backed by the live device playback stream.
   * Safe to invoke multiple times across ASR engine restarts while [MediaProjection] remains active.
   */
  fun openPipeReader(): ParcelFileDescriptor? {
    if (!isRunning.get()) return null
    val pipe =
      try {
        ParcelFileDescriptor.createPipe()
      } catch (e: Exception) {
        Log.e(TAG, "Failed creating playback audio pipe", e)
        return null
      }
    val readEnd = pipe[0]
    val writeEnd = pipe[1]
    val output = ParcelFileDescriptor.AutoCloseOutputStream(writeEnd)
    synchronized(pipeLock) {
      if (!isRunning.get()) {
        runCatching { output.close() }
        runCatching { writeEnd.close() }
        runCatching { readEnd.close() }
        return null
      }
      closeActivePipeLocked()
      activeWritePfd = writeEnd
      activeOutputStream = output
    }
    return readEnd
  }

  fun stop() {
    isRunning.set(false)
    isPaused = false
    onAmplitude(0f)
    synchronized(pipeLock) { closeActivePipeLocked() }
    val jobToCancel = pumpJob
    pumpJob = null
    jobToCancel?.cancel()

    val record = audioRecord
    audioRecord = null
    if (record != null) {
      runCatching { record.stop() }
      runCatching { record.release() }
    }

    val projection = mediaProjection
    val callback = projectionCallback
    mediaProjection = null
    projectionCallback = null
    if (projection != null) {
      if (callback != null) {
        runCatching { projection.unregisterCallback(callback) }
      }
      runCatching { projection.stop() }
    }
  }

  private suspend fun pumpPlaybackAudioLoop(record: AudioRecord) {
    val pcmBuffer = ByteArray(CHUNK_BYTES)
    val micBuffer = ByteArray(CHUNK_BYTES)
    val floatScratch = FloatArray(CHUNK_SAMPLES)
    var micRecord: AudioRecord? = null
    try {
      while (isRunning.get() && currentCoroutineContext().isActive) {
        val readBytes = record.read(pcmBuffer, 0, pcmBuffer.size, AudioRecord.READ_BLOCKING)
        if (readBytes < 0) {
          if (isRunning.get()) {
            Log.w(TAG, "AudioRecord.read returned $readBytes")
          }
          break
        }
        if (readBytes == 0) continue

        if (isPaused) {
          val activeMic = micRecord
          if (activeMic != null && activeMic.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            runCatching { activeMic.stop() }
          }
          continue
        }

        if (includeMicrophone) {
          var activeMic = micRecord
          if (activeMic == null) {
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs >= nextMicRetryElapsedMs) {
              activeMic = tryOpenMicAudioRecord()
              if (activeMic != null) {
                micRecord = activeMic
                nextMicRetryElapsedMs = 0L
              } else {
                nextMicRetryElapsedMs = nowMs + 2_000L
              }
            }
          }
          if (activeMic != null) {
            if (activeMic.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
              val started = runCatching { activeMic.startRecording() }.isSuccess
              if (!started) {
                releaseMicRecord(activeMic)
                micRecord = null
                activeMic = null
                nextMicRetryElapsedMs = SystemClock.elapsedRealtime() + 2_000L
              }
            }
            if (activeMic != null) {
              val micRead =
                runCatching {
                  activeMic.read(micBuffer, 0, readBytes, AudioRecord.READ_NON_BLOCKING)
                }.getOrDefault(0)
              if (micRead > 0) {
                Pcm16AudioMixer.mixLittleEndianInPlace(
                  playback = pcmBuffer,
                  playbackBytes = readBytes,
                  mic = micBuffer,
                  micBytes = micRead,
                )
              } else if (micRead < 0) {
                Log.w(TAG, "Mic AudioRecord.read returned $micRead; resetting mic capture")
                releaseMicRecord(activeMic)
                micRecord = null
                nextMicRetryElapsedMs = SystemClock.elapsedRealtime() + 2_000L
              }
            }
          }
        } else if (micRecord != null) {
          releaseMicRecord(micRecord)
          micRecord = null
        }

        val sampleCount = readBytes / Short.SIZE_BYTES
        for (i in 0 until sampleCount) {
          val lo = pcmBuffer[i * 2].toInt() and 0xFF
          val hi = pcmBuffer[i * 2 + 1].toInt()
          floatScratch[i] = ((hi shl 8) or lo).toShort() / 32768.0f
        }
        val slice = if (sampleCount == floatScratch.size) floatScratch else floatScratch.copyOf(sampleCount)
        val amplitude = AsrAmplitudeNormalizer.normalizePcmSamples(slice)
        onAmplitude(amplitude)
        onPcmChunk?.invoke(pcmBuffer, readBytes, amplitude)

        val out = synchronized(pipeLock) { activeOutputStream }
        if (out != null) {
          try {
            out.write(pcmBuffer, 0, readBytes)
          } catch (_: IOException) {
            // Active ASR consumer closed its pipe reader; drop this pipe and keep capture running
            // until stop() or the next openPipeReader() attaches a new reader.
            synchronized(pipeLock) {
              if (activeOutputStream === out) {
                closeActivePipeLocked()
              }
            }
          }
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (isRunning.get()) {
        Log.e(TAG, "Playback capture loop crashed", e)
      }
    } finally {
      releaseMicRecord(micRecord)
      onAmplitude(0f)
    }
  }

  @SuppressLint("MissingPermission")
  private fun tryOpenMicAudioRecord(): AudioRecord? {
    val minBufferBytes =
      AudioRecord.getMinBufferSize(
        SAMPLE_RATE_HZ,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      )
    if (minBufferBytes <= 0) return null
    val bufferSize = maxOf(minBufferBytes * 2, CHUNK_BYTES * BUFFER_CHUNKS)
    val sources =
      intArrayOf(
        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        MediaRecorder.AudioSource.MIC,
      )
    for (source in sources) {
      val candidate =
        try {
          AudioRecord(
            source,
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
          )
        } catch (e: SecurityException) {
          Log.w(TAG, "Missing RECORD_AUDIO permission for mic mix", e)
          return null
        } catch (e: Exception) {
          Log.w(TAG, "Unable to open mic AudioRecord for source=$source", e)
          null
        } ?: continue

      if (candidate.state == AudioRecord.STATE_INITIALIZED) {
        val started = runCatching { candidate.startRecording() }.isSuccess
        if (started) {
          return candidate
        }
      }
      runCatching { candidate.release() }
    }
    return null
  }

  private fun releaseMicRecord(record: AudioRecord?) {
    if (record == null) return
    runCatching {
      if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
        record.stop()
      }
    }
    runCatching { record.release() }
  }

  private fun closeActivePipeLocked() {
    runCatching { activeOutputStream?.close() }
    runCatching { activeWritePfd?.close() }
    activeOutputStream = null
    activeWritePfd = null
  }
}
