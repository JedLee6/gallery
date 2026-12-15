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

package com.google.ai.edge.gallery.services.asr

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "AGEchoCancelledMic"
private const val SHORT_NORMALIZATION_DIVISOR = 32768.0f

/**
 * Holds hardware [AcousticEchoCanceler] and [NoiseSuppressor] instances attached to an [AudioRecord]
 * session so they can be cleanly released together when capture ends.
 */
internal class VoiceCommunicationAudioEffects(
  val acousticEchoCanceler: AcousticEchoCanceler?,
  val noiseSuppressor: NoiseSuppressor?,
  private val readAecEnabled: () -> Boolean = { acousticEchoCanceler?.enabled == true },
) {
  @Volatile private var released: Boolean = false

  val isHardwareAecEnabled: Boolean
    get() =
      if (released) {
        false
      } else {
        runCatching { readAecEnabled() }.getOrDefault(false)
      }

  fun release() {
    released = true
    runCatching { acousticEchoCanceler?.release() }
    runCatching { noiseSuppressor?.release() }
  }
}

/**
 * Creates and enables hardware [AcousticEchoCanceler] and [NoiseSuppressor] on [audioSessionId]
 * when supported by the device.
 */
internal fun attachVoiceCommunicationEffects(audioSessionId: Int): VoiceCommunicationAudioEffects {
  val aec =
    if (AcousticEchoCanceler.isAvailable()) {
      runCatching {
          AcousticEchoCanceler.create(audioSessionId)?.apply {
            enabled = true
          }
        }
        .onFailure { Log.w(TAG, "Failed to attach AcousticEchoCanceler", it) }
        .getOrNull()
    } else {
      null
    }
  val ns =
    if (NoiseSuppressor.isAvailable()) {
      runCatching {
          NoiseSuppressor.create(audioSessionId)?.apply {
            enabled = true
          }
        }
        .onFailure { Log.w(TAG, "Failed to attach NoiseSuppressor", it) }
        .getOrNull()
    } else {
      null
    }
  val aecEnabled = runCatching { aec?.enabled }.getOrNull()
  val nsEnabled = runCatching { ns?.enabled }.getOrNull()
  Log.d(
    TAG,
    "Attached voice-communication effects: aecAvailable=${AcousticEchoCanceler.isAvailable()}," +
      " aecEnabled=$aecEnabled, nsEnabled=$nsEnabled",
  )
  return VoiceCommunicationAudioEffects(acousticEchoCanceler = aec, noiseSuppressor = ns)
}

/**
 * Computes normalized `[0f, 1f]` amplitude from a 16-bit little-endian PCM byte buffer.
 */
internal fun normalizePcm16Bytes(buffer: ByteArray, lengthBytes: Int): Float {
  val sampleCount = lengthBytes / Short.SIZE_BYTES
  if (sampleCount <= 0) return 0f
  val floats = FloatArray(sampleCount) { i ->
    val lo = buffer[i * 2].toInt() and 0xFF
    val hi = buffer[i * 2 + 1].toInt()
    ((hi shl 8) or lo).toShort() / SHORT_NORMALIZATION_DIVISOR
  }
  return AsrAmplitudeNormalizer.normalizePcmSamples(floats)
}

/**
 * Captures device microphone audio using [MediaRecorder.AudioSource.VOICE_COMMUNICATION] with
 * hardware [AcousticEchoCanceler] and [NoiseSuppressor] enabled, and streams raw 16 kHz mono
 * 16-bit PCM into a [ParcelFileDescriptor] pipe for ASR services that consume a PFD audio source
 * (such as [MlKitAsrService]).
 */
internal class EchoCancelledAudioPipe(
  private val context: Context,
  private val scope: CoroutineScope,
  private val ioDispatcher: CoroutineDispatcher,
  private val onAmplitude: (Float) -> Unit = {},
) {
  private class Capture(
    val record: AudioRecord,
    val effects: VoiceCommunicationAudioEffects,
    val writeEnd: ParcelFileDescriptor,
  ) {
    @Volatile var aborted = false
    var job: Job? = null
  }

  private val lock = Any()
  private var activeCapture: Capture? = null

  /**
   * Starts a new echo-cancelled microphone capture and returns the readable [ParcelFileDescriptor]
   * pipe end, or `null` if recording permission is missing or `AudioRecord` fails to initialize.
   */
  @SuppressLint("MissingPermission")
  fun open(): ParcelFileDescriptor? {
    stop()
    if (
      ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
        PackageManager.PERMISSION_GRANTED
    ) {
      return null
    }
    val minBuf =
      AudioRecord.getMinBufferSize(
        SAMPLE_RATE_HZ,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      )
    if (minBuf <= 0) {
      Log.w(TAG, "Invalid AudioRecord min buffer size: $minBuf")
      return null
    }
    var record: AudioRecord? = null
    var effects: VoiceCommunicationAudioEffects? = null
    var pipe: Array<ParcelFileDescriptor>? = null
    try {
      val newRecord =
        AudioRecord.Builder()
          .setContext(context)
          .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
          .setAudioFormat(
            AudioFormat.Builder()
              .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
              .setSampleRate(SAMPLE_RATE_HZ)
              .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
              .build()
          )
          .setBufferSizeInBytes(maxOf(minBuf, CHUNK_BYTES * 8))
          .build()
      record = newRecord
      check(newRecord.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord not initialized" }
      effects = attachVoiceCommunicationEffects(newRecord.audioSessionId)
      pipe = ParcelFileDescriptor.createPipe()
      newRecord.startRecording()
      check(newRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
        "AudioRecord failed to start recording (state=${newRecord.recordingState})"
      }
    } catch (e: Exception) {
      Log.w(TAG, "Failed to open echo-cancelled audio pipe", e)
      effects?.release()
      runCatching { record?.release() }
      pipe?.forEach { fd -> runCatching { fd.close() } }
      return null
    }

    val startedRecord = record ?: return null
    val startedEffects = effects ?: return null
    val (readEnd, writeEnd) = pipe ?: return null
    val capture = Capture(startedRecord, startedEffects, writeEnd)
    synchronized(lock) { activeCapture = capture }
    capture.job = scope.launch(ioDispatcher) { pump(capture) }
    return readEnd
  }

  /** Stops capture, flushes buffered PCM frames into the pipe, and closes the pipe with EOF. */
  suspend fun finishAndFlush() {
    val capture = synchronized(lock) { activeCapture.also { activeCapture = null } } ?: return
    runCatching { capture.record.stop() }
    withTimeoutOrNull(FLUSH_TIMEOUT_MS) { capture.job?.join() }
    capture.aborted = true
    capture.job?.cancel()
    runCatching { capture.writeEnd.close() }
    onAmplitude(0f)
  }

  /** Immediately aborts the active capture and releases its audio resources. */
  fun stop() {
    val capture = synchronized(lock) { activeCapture.also { activeCapture = null } } ?: return
    capture.aborted = true
    capture.job?.cancel()
    runCatching { capture.record.stop() }
    onAmplitude(0f)
  }

  private suspend fun pump(capture: Capture) {
    val buffer = ByteArray(CHUNK_BYTES)
    try {
      ParcelFileDescriptor.AutoCloseOutputStream(capture.writeEnd).use { out ->
        while (!capture.aborted && currentCoroutineContext().isActive) {
          val read = capture.record.read(buffer, 0, buffer.size)
          if (read <= 0) {
            if (read < 0) {
              Log.w(TAG, "Echo-cancelled mic read error: $read")
            }
            break
          }
          val amplitude =
            LiveChatEchoCancellationBridge.processPcm16BytesInPlace(
              buffer = buffer,
              lengthBytes = read,
              isHardwareAecEnabled = capture.effects.isHardwareAecEnabled,
            )
          onAmplitude(amplitude)
          out.write(buffer, 0, read)
        }
      }
    } catch (_: IOException) {
      // Downstream recognizer closed its read descriptor.
    } catch (e: Exception) {
      Log.w(TAG, "Echo-cancelled mic pump failed", e)
    } finally {
      capture.effects.release()
      runCatching { capture.record.stop() }
      runCatching { capture.record.release() }
      runCatching { capture.writeEnd.close() }
      synchronized(lock) { if (activeCapture === capture) activeCapture = null }
    }
  }

  private companion object {
    const val SAMPLE_RATE_HZ = 16_000
    const val CHUNK_BYTES = 640
    const val FLUSH_TIMEOUT_MS = 1_000L
  }
}
