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
import com.google.ai.edge.gallery.services.asr.AsrModelMetadata
import com.google.ai.edge.gallery.services.asr.AsrModelRegistry
import com.google.ai.edge.gallery.services.asr.AsrRecordingOptions
import com.google.ai.edge.gallery.services.asr.AsrService
import com.google.ai.edge.gallery.services.asr.AsrWordTimestamp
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
private const val SEGMENT_TIMEOUT_MULTIPLIER = 15L
private const val BYTES_PER_MS = 32L // 16 kHz * 1 channel * 2 bytes/sample = 32 bytes/ms
private const val SPEECH_PROCESSOR_LEADING_SILENCE_BYTES = 9_600 // 300 ms
private const val SPEECH_PROCESSOR_TRAILING_SILENCE_BYTES = 19_200 // 600 ms

/** Result of transcribing one bounded audio segment, with optional word-level timings. */
data class FileAsrTranscription(
  val text: String,
  val wordTimings: List<AsrWordTimestamp> = emptyList(),
)

/**
 * Feeds one bounded pause-split 16 kHz PCM-16 segment to any prepared [AsrService] via
 * `ParcelFileDescriptor` pipe and returns the finalized recognized text and any native acoustic
 * word timestamps.
 */
@Singleton
class FileAsrTranscriber
@Inject
constructor(@IoDispatcher private val ioDispatcher: CoroutineDispatcher) {

  suspend fun transcribeSegment(service: AsrService, pcm16Bytes: ByteArray): String =
    transcribeSegmentWithTimings(service, pcm16Bytes).text

  suspend fun transcribeSegmentWithTimings(
    service: AsrService,
    pcm16Bytes: ByteArray,
  ): FileAsrTranscription {
    if (pcm16Bytes.isEmpty()) return FileAsrTranscription(text = "")
    val useSpeechProcessorOptions = service.engineType == AsrEngineType.SPEECH_PROCESSOR
    val activeModel = service.activeModel
    val activeModelId = activeModel?.modelId?.ifBlank { activeModel.name } ?: "unknown"
    val applySilenceEnvelope = shouldApplySilenceEnvelope(service.engineType, activeModel)
    val leadingSilenceOffsetMs =
      if (applySilenceEnvelope) SPEECH_PROCESSOR_LEADING_SILENCE_BYTES / BYTES_PER_MS else 0L
    val pipedPcmBytes =
      if (applySilenceEnvelope) wrapWithSilenceEnvelope(pcm16Bytes) else pcm16Bytes
    val segmentDurationMs = pcm16Bytes.size / BYTES_PER_MS
    val segmentTimeoutMs = maxOf(SEGMENT_TIMEOUT_MS, segmentDurationMs * SEGMENT_TIMEOUT_MULTIPLIER)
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
              while (offset < pipedPcmBytes.size) {
                currentCoroutineContext().ensureActive()
                val count = minOf(PIPE_WRITE_CHUNK_BYTES, pipedPcmBytes.size - offset)
                output.write(pipedPcmBytes, offset, count)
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
        if (!useSpeechProcessorOptions) {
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
        // Retain interim/unconfirmed segments for SpeechProcessor models (e.g. Qwen3-ASR's
        // 5s sliding merger) so short segments or trailing words emitted with isFinal=false
        // are not discarded when finishStream() closes the segment.
        val flow =
          service.startRecording(
            AsrRecordingOptions(
              showInterimResults = useSpeechProcessorOptions,
              enableEchoCancellation = false,
              singleSegmentMode = useSpeechProcessorOptions,
              externalAudioSource = {
                handedReadEndToService = true
                readEnd
              },
            )
          )
        withTimeoutOrNull(segmentTimeoutMs) {
          flow.collect { text ->
            val trimmed = text.trim()
            if (trimmed.isNotEmpty()) {
              latestTranscript = trimmed
            }
          }
        }
        val safeSegDurMs = segmentDurationMs.coerceAtLeast(1L)
        val rawTimings =
          if (latestTranscript.isNotEmpty()) {
            service.currentTranscriptSnapshot.value.wordTimestamps
          } else {
            emptyList()
          }
        val adjustedTimings =
          if (rawTimings.isEmpty()) {
            emptyList()
          } else {
            rawTimings.map { wt ->
              val shiftedStart = (wt.startMs - leadingSilenceOffsetMs).coerceIn(0L, safeSegDurMs)
              val shiftedEnd =
                (wt.endMs - leadingSilenceOffsetMs).coerceIn(shiftedStart + 1L, maxOf(shiftedStart + 1L, safeSegDurMs))
              AsrWordTimestamp(word = wt.word, startMs = shiftedStart, endMs = shiftedEnd)
            }
          }
        Log.i(
          TAG,
          "[FileAsr] segmentMs=$segmentDurationMs engine=${service.engineType} model=$activeModelId envelope=$applySilenceEnvelope textLen=${latestTranscript.length} words=${adjustedTimings.size}",
        )
        FileAsrTranscription(text = latestTranscript, wordTimings = adjustedTimings)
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

  internal companion object {
    /**
     * Returns whether [FileAsrTranscriber] should pad leading/trailing digital zero silence around
     * pre-cut segments for the given ASR engine and model.
     */
    fun shouldApplySilenceEnvelope(
      engineType: AsrEngineType,
      model: AsrModelMetadata?,
    ): Boolean {
      if (engineType != AsrEngineType.SPEECH_PROCESSOR) return false
      val isOnnxBufferedEngine =
        listOfNotNull(model?.modelId, model?.name)
          .filter { it.isNotBlank() }
          .any { candidate ->
            AsrModelRegistry.isCohereOnnxModel(candidate) ||
              AsrModelRegistry.isParakeetOnnxModel(candidate) ||
              AsrModelRegistry.isCanaryOnnxModel(candidate)
          }
      // Buffered ONNX engines normalize per-bin mel features across the whole segment; padding 0.9s
      // of digital zeros skews mel mean/variance while AudioPauseSegmenter already provides pre-roll.
      return !isOnnxBufferedEngine
    }

    /**
     * Pads a pre-cut segment with leading and trailing digital silence so MediaPipe's internal
     * WebRTC VAD and 5s mel-spectrogram windowing observe clean speech onset/offset transitions.
     */
    fun wrapWithSilenceEnvelope(
      pcm16Bytes: ByteArray,
      leadingSilenceBytes: Int = SPEECH_PROCESSOR_LEADING_SILENCE_BYTES,
      trailingSilenceBytes: Int = SPEECH_PROCESSOR_TRAILING_SILENCE_BYTES,
    ): ByteArray {
      if (pcm16Bytes.isEmpty()) return pcm16Bytes
      val out = ByteArray(leadingSilenceBytes + pcm16Bytes.size + trailingSilenceBytes)
      System.arraycopy(pcm16Bytes, 0, out, leadingSilenceBytes, pcm16Bytes.size)
      return out
    }
  }
}
