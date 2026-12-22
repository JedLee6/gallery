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

import android.os.ParcelFileDescriptor
import android.util.Log
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.services.asr.AsrEngineType
import com.google.ai.edge.gallery.services.asr.AsrRecordingOptions
import com.google.ai.edge.gallery.services.asr.AsrService
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "AGFileAsrTranscriber"
private const val PIPE_WRITE_CHUNK_BYTES = 3_200 // 100 ms of 16 kHz mono PCM-16
private const val EXTERNAL_DRAIN_WAIT_MS = 1_200L
private const val SEGMENT_TIMEOUT_MS = 120_000L

/**
 * Feeds one bounded pause-split 16 kHz PCM-16 segment to any prepared [AsrService] via
 * `ParcelFileDescriptor` pipe and returns the finalized recognized text.
 */
@Singleton
class FileAsrTranscriber
@Inject
constructor(@IoDispatcher private val ioDispatcher: CoroutineDispatcher) {

  suspend fun transcribeSegment(service: AsrService, pcm16Bytes: ByteArray): String {
    if (pcm16Bytes.isEmpty()) return ""
    return coroutineScope {
      val pipe = ParcelFileDescriptor.createPipe()
      val readEnd = pipe[0]
      val writeEnd = pipe[1]
      var handedReadEndToService = false
      val writerCompleted = CompletableDeferred<Unit>()

      val writerJob =
        launch(ioDispatcher) {
          try {
            ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { output ->
              var offset = 0
              while (offset < pcm16Bytes.size) {
                currentCoroutineContext().ensureActive()
                val count = minOf(PIPE_WRITE_CHUNK_BYTES, pcm16Bytes.size - offset)
                output.write(pcm16Bytes, offset, count)
                offset += count
              }
              output.flush()
            }
          } catch (e: IOException) {
            Log.d(TAG, "PCM pipe write closed early: ${e.message}")
          } finally {
            writerCompleted.complete(Unit)
          }
        }

      // SpeechProcessorAsrService completes and closes its Flow naturally once EOF is read and
      // AudioTranscriber.finishStream() finishes. Cloud/platform engines (ML Kit / System Speech)
      // may wait for stopRecognition()/stopListening() after EOF, so trigger stopRecording() once
      // pipe output drains if they haven't finalized on their own.
      val drainWatcherJob =
        if (service.engineType != AsrEngineType.SPEECH_PROCESSOR) {
          launch {
            writerCompleted.await()
            delay(EXTERNAL_DRAIN_WAIT_MS)
            runCatching { service.stopRecording() }
          }
        } else {
          null
        }

      var latestTranscript = ""
      try {
        val flow =
          service.startRecording(
            AsrRecordingOptions(
              showInterimResults = false,
              enableEchoCancellation = false,
              externalAudioSource = {
                handedReadEndToService = true
                readEnd
              },
            )
          )
        withTimeoutOrNull(SEGMENT_TIMEOUT_MS) {
          flow.collect { text ->
            val trimmed = text.trim()
            if (trimmed.isNotEmpty()) {
              latestTranscript = trimmed
            }
          }
        }
        latestTranscript
      } catch (e: CancellationException) {
        withContext(NonCancellable) { runCatching { service.cancelRecording() } }
        throw e
      } finally {
        drainWatcherJob?.cancel()
        writerJob.cancel()
        runCatching { writeEnd.close() }
        if (!handedReadEndToService) {
          runCatching { readEnd.close() }
        }
      }
    }
  }
}
