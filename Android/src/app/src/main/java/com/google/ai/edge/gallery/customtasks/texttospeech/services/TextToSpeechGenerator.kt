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

package com.google.ai.edge.gallery.customtasks.texttospeech.services

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.speech.tts.TextToSpeech as AndroidTextToSpeech
import android.util.Log
import androidx.core.content.FileProvider
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.texttospeech.models.GeneratedSpeechAudio
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TextToSpeechWordAligner
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TimedWordSpan
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.services.tts.MlKitTtsEngine
import com.google.ai.edge.gallery.services.tts.PlatformTtsEngine
import com.google.ai.edge.gallery.services.tts.PlatformWordRange
import com.google.ai.edge.gallery.services.tts.TtsConfig
import com.google.ai.edge.gallery.services.tts.TtsOutput
import com.google.ai.edge.gallery.services.tts.TtsService
import com.google.ai.edge.gallery.services.tts.TtsServiceProvider
import com.google.ai.edge.gallery.services.tts.TtsTextNormalizer
import com.google.ai.edge.gallery.services.tts.TtsWavFileHelper
import com.google.ai.edge.gallery.services.tts.TtsWordTimestamp
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech as MediaPipeTextToSpeech
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val TAG = "AGTtsAudioGenerator"
private const val STANDARD_SAMPLE_RATE_HZ = 24_000
private const val CACHE_SUBDIR = "tts_exports"
private const val STALE_CACHE_MAX_AGE_MS = 60L * 60L * 1000L

/**
 * Generates seekable WAV files from any configured [TtsService], derives synchronized word
 * boundaries, saves exports to the public Android Downloads collection via MediaStore, and builds
 * share intents via FileProvider.
 */
@Singleton
class TextToSpeechGenerator
@Inject
constructor(
  @ApplicationContext private val context: Context,
  private val ttsServiceProvider: TtsServiceProvider,
  @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

  /**
   * Prepares the engine for [config], renders [text] into a WAV file under cache storage, and
   * resolves millisecond-aligned word spans for playback highlighting and scrubber dragging.
   */
  suspend fun generateAudio(
    text: String,
    config: TtsConfig,
    modelDisplayName: String,
    voiceLabel: String,
    onStatusUpdate: (String) -> Unit = {},
  ): GeneratedSpeechAudio =
    withContext(ioDispatcher) {
      cleanupStaleExports()
      val service = ttsServiceProvider.service(forConfig = config)
      ttsServiceProvider.stopAllExcept(exceptEngine = null)
      onStatusUpdate(context.getString(R.string.tts_feature_preparing_status, modelDisplayName))
      service.prepare(config)

      currentCoroutineContext().ensureActive()
      onStatusUpdate(context.getString(R.string.tts_feature_generating_status))

      val exportDir = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
      val fileName = buildExportFileName()
      val wavFile = File(exportDir, fileName)

      val rawOutput =
        when (service) {
          is PlatformTtsEngine -> generateWithPlatformEngine(service, text, config, wavFile)
          is MlKitTtsEngine -> generateWithMlKitEngine(service, text, config, wavFile)
          else -> generateWithStreamEngine(service, text, config, wavFile)
        }

      GeneratedSpeechAudio(
        wavFilePath = wavFile.absolutePath,
        suggestedFileName = fileName,
        sourceText = text,
        durationMs = rawOutput.durationMs,
        sampleRateHz = rawOutput.sampleRateHz,
        modelDisplayName = modelDisplayName,
        languageTag = config.languageCode.orEmpty(),
        voiceLabel = voiceLabel,
        wordSpans = rawOutput.wordSpans,
      )
    }

  private data class SynthesizedWavMetadata(
    val durationMs: Long,
    val sampleRateHz: Int,
    val wordSpans: List<TimedWordSpan>,
  )

  private suspend fun generateWithPlatformEngine(
    engine: PlatformTtsEngine,
    text: String,
    config: TtsConfig,
    outputFile: File,
  ): SynthesizedWavMetadata {
    val maxLen = runCatching { AndroidTextToSpeech.getMaxSpeechInputLength() }
      .getOrDefault(3500)
      .coerceIn(1000, 3500)
    val chunks = splitTextWithCharOffsets(text, maxChunkChars = maxLen)
    val chunkFiles = ArrayList<File>(chunks.size)
    val combinedWordRanges = mutableListOf<PlatformWordRange>()
    var cumulativeFrames = 0
    var resolvedSampleRate = 22_050

    try {
      for ((idx, chunk) in chunks.withIndex()) {
        currentCoroutineContext().ensureActive()
        val chunkFile =
          if (chunks.size == 1) outputFile
          else File(outputFile.parentFile, "${outputFile.nameWithoutExtension}_part$idx.wav")
        chunkFiles.add(chunkFile)

        val result = engine.synthesizeToFile(chunk.text, chunkFile, config)
        val chunkInfo = TtsWavFileHelper.readWavInfo(chunkFile)
        if (idx == 0) {
          resolvedSampleRate = chunkInfo?.sampleRateHz ?: result.sampleRateHz
        }
        val chunkFrames = chunkInfo?.samples?.size ?: 0
        for (wr in result.wordRanges) {
          val offsetStart = (wr.charRange.first + chunk.startCharOffset).coerceIn(0, text.lastIndex)
          val offsetEnd = (wr.charRange.last + chunk.startCharOffset).coerceIn(offsetStart, text.lastIndex)
          combinedWordRanges.add(
            PlatformWordRange(
              charRange = offsetStart..offsetEnd,
              frame = cumulativeFrames + wr.frame.coerceAtLeast(0),
            )
          )
        }
        cumulativeFrames += chunkFrames
      }

      if (chunks.size > 1) {
        resolvedSampleRate = TtsWavFileHelper.concatenateWavFiles(chunkFiles, outputFile)
      }
    } finally {
      if (chunks.size > 1) {
        chunkFiles.forEach { it.delete() }
      }
    }

    val wavInfo = TtsWavFileHelper.readWavInfo(outputFile)
      ?: error(context.getString(R.string.tts_feature_empty_audio_error))
    if (wavInfo.samples.isEmpty() || wavInfo.durationMs <= 0L) {
      error(context.getString(R.string.tts_feature_empty_audio_error))
    }

    val hasValidPlatformFrames =
      combinedWordRanges.size >= 2 &&
        combinedWordRanges.zipWithNext().any { (a, b) -> b.frame > a.frame }

    val spans =
      if (hasValidPlatformFrames) {
        TextToSpeechWordAligner.alignFromPlatformRanges(
          text = text,
          ranges = combinedWordRanges,
          sampleRateHz = wavInfo.sampleRateHz,
          totalDurationMs = wavInfo.durationMs,
        )
      } else {
        alignFromAudioSamplesOrFallback(text, wavInfo.samples, wavInfo.sampleRateHz, wavInfo.durationMs)
      }

    return SynthesizedWavMetadata(
      durationMs = wavInfo.durationMs,
      sampleRateHz = wavInfo.sampleRateHz,
      wordSpans = spans,
    )
  }

  private suspend fun generateWithMlKitEngine(
    engine: MlKitTtsEngine,
    text: String,
    config: TtsConfig,
    outputFile: File,
  ): SynthesizedWavMetadata {
    val pcmBytes = engine.synthesizeToPcm(text, config)
    if (pcmBytes.isEmpty()) {
      error(context.getString(R.string.tts_feature_empty_audio_error))
    }
    TtsWavFileHelper.writePcm16MonoWav(
      outputFile = outputFile,
      pcmBytes = pcmBytes,
      sampleRateHz = STANDARD_SAMPLE_RATE_HZ,
    )
    val wavInfo = TtsWavFileHelper.readWavInfo(outputFile)
      ?: error(context.getString(R.string.tts_feature_empty_audio_error))
    val spans =
      alignFromAudioSamplesOrFallback(
        text = text,
        samples = wavInfo.samples,
        sampleRateHz = wavInfo.sampleRateHz,
        durationMs = wavInfo.durationMs,
      )
    return SynthesizedWavMetadata(
      durationMs = wavInfo.durationMs,
      sampleRateHz = wavInfo.sampleRateHz,
      wordSpans = spans,
    )
  }

  private suspend fun generateWithStreamEngine(
    service: TtsService,
    text: String,
    config: TtsConfig,
    outputFile: File,
  ): SynthesizedWavMetadata {
    val output = service.synthesize(text, config)
    if (output !is TtsOutput.AudioStream) {
      error(context.getString(R.string.tts_feature_empty_audio_error))
    }
    val pcmOut = ByteArrayOutputStream()
    try {
      output.flow.collect { chunk ->
        currentCoroutineContext().ensureActive()
        if (chunk.isNotEmpty()) {
          pcmOut.write(chunk)
        }
      }
    } catch (e: CancellationException) {
      outputFile.delete()
      throw e
    }
    val pcmBytes = pcmOut.toByteArray()
    if (pcmBytes.isEmpty()) {
      error(context.getString(R.string.tts_feature_empty_audio_error))
    }
    TtsWavFileHelper.writePcm16MonoWav(
      outputFile = outputFile,
      pcmBytes = pcmBytes,
      sampleRateHz = STANDARD_SAMPLE_RATE_HZ,
    )
    val totalFrames = pcmBytes.size.toLong() / 2L
    val durationMs = ((totalFrames * 1000L) / STANDARD_SAMPLE_RATE_HZ).coerceAtLeast(1L)
    val engineWordTimestamps: List<TtsWordTimestamp> = output.wordTimestamps.toList()
    val spans =
      if (engineWordTimestamps.isNotEmpty()) {
        TextToSpeechWordAligner.alignFromEngineTimestamps(
          text = text,
          wordTimestamps = engineWordTimestamps,
          sampleRateHz = STANDARD_SAMPLE_RATE_HZ,
          totalDurationMs = durationMs,
        )
      } else {
        TextToSpeechWordAligner.estimateWordTimingsFromDuration(text, durationMs)
      }
    return SynthesizedWavMetadata(
      durationMs = durationMs,
      sampleRateHz = STANDARD_SAMPLE_RATE_HZ,
      wordSpans = spans,
    )
  }

  private fun alignFromAudioSamplesOrFallback(
    text: String,
    samples: FloatArray,
    sampleRateHz: Int,
    durationMs: Long,
  ): List<TimedWordSpan> {
    val mpTimestamps =
      runCatching {
          if (samples.isNotEmpty()) {
            MediaPipeTextToSpeech.computeWordTimestamps(text, samples, sampleRateHz).map { wt ->
              val startFrame = (wt.startSec * sampleRateHz).toLong().coerceAtLeast(0L)
              val endFrame = (wt.endSec * sampleRateHz).toLong().coerceAtLeast(startFrame + 1L)
              TtsWordTimestamp(word = wt.word, startFrame = startFrame, endFrame = endFrame)
            }
          } else {
            emptyList()
          }
        }
        .onFailure { Log.w(TAG, "computeWordTimestamps unavailable; using duration fallback", it) }
        .getOrDefault(emptyList())

    return if (mpTimestamps.isNotEmpty()) {
      TextToSpeechWordAligner.alignFromEngineTimestamps(
        text = text,
        wordTimestamps = mpTimestamps,
        sampleRateHz = sampleRateHz,
        totalDurationMs = durationMs,
      )
    } else {
      TextToSpeechWordAligner.estimateWordTimingsFromDuration(text, durationMs)
    }
  }

  /** Saves [wavFile] into the public `Download` collection via MediaStore without extra perms. */
  suspend fun saveWavToDownloads(wavFile: File, displayName: String): Result<Uri> =
    withContext(ioDispatcher) {
      runCatching {
        require(wavFile.isFile && wavFile.length() > 0L) { "Generated audio file missing" }
        val resolver = context.contentResolver
        val values =
          ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.DATE_ADDED, System.currentTimeMillis() / 1000L)
            put(MediaStore.Downloads.IS_PENDING, 1)
          }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri =
          resolver.insert(collection, values)
            ?: error("MediaStore Downloads insert returned null")
        try {
          resolver.openOutputStream(itemUri)?.use { out ->
            wavFile.inputStream().use { input -> input.copyTo(out) }
            out.flush()
          } ?: error("Failed to open MediaStore Downloads output stream")
          val publishValues = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
          resolver.update(itemUri, publishValues, null, null)
          itemUri
        } catch (t: Throwable) {
          runCatching { resolver.delete(itemUri, null, null) }
          throw t
        }
      }
    }

  /** Builds a chooser `Intent` sharing [wavFile] via FileProvider with read URI grant. */
  fun createShareIntent(wavFile: File, displayName: String, chooserTitle: String): Intent? {
    if (!wavFile.isFile || wavFile.length() <= 0L) return null
    return runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", wavFile)
        val sendIntent =
          Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, displayName)
            clipData = ClipData.newRawUri(displayName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
        Intent.createChooser(sendIntent, chooserTitle).apply {
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
      }
      .onFailure { Log.e(TAG, "Failed creating share intent", it) }
      .getOrNull()
  }

  private fun buildExportFileName(): String {
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    return "tts_$stamp.wav"
  }

  private fun cleanupStaleExports() {
    val dir = File(context.cacheDir, CACHE_SUBDIR)
    if (!dir.isDirectory) return
    val cutoff = System.currentTimeMillis() - STALE_CACHE_MAX_AGE_MS
    dir.listFiles()?.forEach { file ->
      if (file.lastModified() < cutoff) {
        file.delete()
      }
    }
  }

  private data class TextChunk(val text: String, val startCharOffset: Int)

  private fun splitTextWithCharOffsets(text: String, maxChunkChars: Int): List<TextChunk> {
    if (text.length <= maxChunkChars) return listOf(TextChunk(text, 0))
    val clauses = TtsTextNormalizer.splitIntoClauses(text).ifEmpty { listOf(text) }
    val chunks = mutableListOf<TextChunk>()
    var searchCursor = 0
    val currentBuilder = StringBuilder()
    var currentStartOffset = 0

    for (clause in clauses) {
      val idx = text.indexOf(clause, startIndex = searchCursor).takeIf { it >= 0 } ?: searchCursor
      if (currentBuilder.isEmpty()) {
        currentStartOffset = idx
      }
      if (currentBuilder.isNotEmpty() && currentBuilder.length + 1 + clause.length > maxChunkChars) {
        chunks.add(TextChunk(currentBuilder.toString(), currentStartOffset))
        currentBuilder.clear()
        currentStartOffset = idx
      }
      if (clause.length > maxChunkChars) {
        var pos = 0
        while (pos < clause.length) {
          val end = minOf(clause.length, pos + maxChunkChars)
          chunks.add(TextChunk(clause.substring(pos, end), idx + pos))
          pos = end
        }
      } else {
        if (currentBuilder.isNotEmpty()) currentBuilder.append(' ')
        currentBuilder.append(clause)
      }
      searchCursor = (idx + clause.length).coerceAtMost(text.length)
    }
    if (currentBuilder.isNotEmpty()) {
      chunks.add(TextChunk(currentBuilder.toString(), currentStartOffset))
    }
    return chunks.ifEmpty { listOf(TextChunk(text.take(maxChunkChars), 0)) }
  }
}
