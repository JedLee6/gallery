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

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.google.ai.edge.gallery.customtasks.texttospeech.models.GeneratedSpeechAudio
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TextToSpeechHistoryEntry
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TimedWordSpan
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.gson.GsonBuilder
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "AGTtsHistoryRepo"
private const val HISTORY_INDEX_FILE = "tts_history.json"
private const val HISTORY_AUDIO_DIR = "tts_history_audio"

/**
 * Persistent JSON + internal WAV file repository for generated Text to Speech history.
 *
 * Generated WAV files are copied from [TextToSpeechGenerator]'s temporary export cache into
 * `filesDir/tts_history_audio/` so saved items remain playable long after cache cleanup, along
 * with aligned [TimedWordSpan] windows for synchronized word highlighting during replay.
 */
@Singleton
class TextToSpeechHistoryRepository
@VisibleForTesting
internal constructor(
  private val indexFile: File,
  private val audioDir: File,
  private val ioDispatcher: CoroutineDispatcher,
) {
  @Inject
  constructor(
    @ApplicationContext context: Context,
    @IoDispatcher ioDispatcher: CoroutineDispatcher,
  ) : this(
    indexFile = File(context.filesDir, HISTORY_INDEX_FILE),
    audioDir = File(context.filesDir, HISTORY_AUDIO_DIR),
    ioDispatcher = ioDispatcher,
  )

  private data class PersistedWordSpan(
    @SerializedName("s") val startChar: Int = 0,
    @SerializedName("e") val endCharInclusive: Int = 0,
    @SerializedName("sm") val startMs: Long = 0L,
    @SerializedName("em") val endMs: Long = 0L,
  ) {
    fun toDomain(textLength: Int): TimedWordSpan? {
      if (textLength <= 0) return null
      val clampedStart = startChar.coerceIn(0, textLength - 1)
      val clampedEnd = endCharInclusive.coerceIn(clampedStart, textLength - 1)
      val safeStartMs = startMs.coerceAtLeast(0L)
      val safeEndMs = endMs.coerceAtLeast(safeStartMs)
      return TimedWordSpan(
        charRange = clampedStart..clampedEnd,
        startMs = safeStartMs,
        endMs = safeEndMs,
      )
    }

    companion object {
      fun fromDomain(span: TimedWordSpan): PersistedWordSpan =
        PersistedWordSpan(
          startChar = span.charRange.first,
          endCharInclusive = span.charRange.last,
          startMs = span.startMs,
          endMs = span.endMs,
        )
    }
  }

  private data class PersistedEntry(
    @SerializedName("id") val id: String = "",
    @SerializedName("createdAtMs") val createdAtMs: Long = 0L,
    @SerializedName("sourceText") val sourceText: String = "",
    @SerializedName("wavFileName") val wavFileName: String = "",
    @SerializedName("suggestedFileName") val suggestedFileName: String = "",
    @SerializedName("durationMs") val durationMs: Long = 0L,
    @SerializedName("sampleRateHz") val sampleRateHz: Int = 24_000,
    @SerializedName("modelDisplayName") val modelDisplayName: String = "",
    @SerializedName("languageTag") val languageTag: String = "",
    @SerializedName("voiceLabel") val voiceLabel: String = "",
    @SerializedName("wordSpans") val wordSpans: List<PersistedWordSpan> = emptyList(),
  ) {
    fun toDomain(audioDir: File): TextToSpeechHistoryEntry {
      val resolvedPath =
        if (wavFileName.isNotBlank()) File(audioDir, wavFileName).absolutePath else ""
      return TextToSpeechHistoryEntry(
        id = id,
        createdAtMs = createdAtMs,
        sourceText = sourceText,
        wavFilePath = resolvedPath,
        suggestedFileName = suggestedFileName.ifBlank { "tts_${id.take(8)}.wav" },
        durationMs = durationMs.coerceAtLeast(0L),
        sampleRateHz = sampleRateHz.coerceAtLeast(1),
        modelDisplayName = modelDisplayName,
        languageTag = languageTag,
        voiceLabel = voiceLabel,
        wordSpans = wordSpans.mapNotNull { it.toDomain(sourceText.length) },
      )
    }

    companion object {
      fun fromDomain(entry: TextToSpeechHistoryEntry): PersistedEntry =
        PersistedEntry(
          id = entry.id,
          createdAtMs = entry.createdAtMs,
          sourceText = entry.sourceText,
          wavFileName = File(entry.wavFilePath).name,
          suggestedFileName = entry.suggestedFileName,
          durationMs = entry.durationMs,
          sampleRateHz = entry.sampleRateHz,
          modelDisplayName = entry.modelDisplayName,
          languageTag = entry.languageTag,
          voiceLabel = entry.voiceLabel,
          wordSpans = entry.wordSpans.map(PersistedWordSpan::fromDomain),
        )
    }
  }

  private val gson = GsonBuilder().disableHtmlEscaping().create()
  private val listType = object : TypeToken<List<PersistedEntry>>() {}.type
  private val writeMutex = Mutex()
  private val _entries = MutableStateFlow<List<TextToSpeechHistoryEntry>>(emptyList())
  val entries: StateFlow<List<TextToSpeechHistoryEntry>> = _entries.asStateFlow()

  private var loaded = false

  suspend fun ensureLoaded() {
    if (loaded) return
    writeMutex.withLock {
      if (loaded) return
      _entries.value = readFromDisk().sortedByDescending { it.createdAtMs }
      loaded = true
    }
  }

  /**
   * Copies [generatedAudio]'s synthesized WAV file into persistent app storage and prepends a
   * new history entry. Returns the saved entry, or null if persistence failed.
   */
  suspend fun saveGeneratedAudio(
    generatedAudio: GeneratedSpeechAudio,
    createdAtMs: Long = System.currentTimeMillis(),
  ): TextToSpeechHistoryEntry? {
    if (generatedAudio.sourceText.isBlank()) return null
    val sourceFile = File(generatedAudio.wavFilePath)
    if (!sourceFile.isFile || sourceFile.length() <= 0L) return null

    return writeMutex.withLock {
      if (!loaded) {
        _entries.value = readFromDisk().sortedByDescending { it.createdAtMs }
        loaded = true
      }

      val entryId = UUID.randomUUID().toString()
      val targetFile =
        withContext(ioDispatcher) {
          runCatching {
            audioDir.mkdirs()
            val dest = File(audioDir, "tts_$entryId.wav")
            sourceFile.copyTo(dest, overwrite = true)
            dest
          }.getOrElse { e ->
            Log.w(TAG, "Failed copying TTS WAV to persistent history directory", e)
            null
          }
        } ?: return@withLock null

      val saved =
        TextToSpeechHistoryEntry(
          id = entryId,
          createdAtMs = createdAtMs,
          sourceText = generatedAudio.sourceText,
          wavFilePath = targetFile.absolutePath,
          suggestedFileName = generatedAudio.suggestedFileName,
          durationMs = generatedAudio.durationMs,
          sampleRateHz = generatedAudio.sampleRateHz,
          modelDisplayName = generatedAudio.modelDisplayName,
          languageTag = generatedAudio.languageTag,
          voiceLabel = generatedAudio.voiceLabel,
          wordSpans = generatedAudio.wordSpans,
        )

      val next = (listOf(saved) + _entries.value).sortedByDescending { it.createdAtMs }
      _entries.value = next
      writeToDisk(next)
      saved
    }
  }

  suspend fun deleteEntry(entryId: String) {
    writeMutex.withLock {
      if (!loaded) {
        _entries.value = readFromDisk().sortedByDescending { it.createdAtMs }
        loaded = true
      }
      val removed = _entries.value.firstOrNull { it.id == entryId }
      val next = _entries.value.filterNot { it.id == entryId }
      _entries.value = next
      writeToDisk(next)
      if (removed != null && removed.wavFilePath.isNotBlank()) {
        withContext(ioDispatcher) {
          runCatching {
            val file = File(removed.wavFilePath)
            if (file.exists()) file.delete()
          }
        }
      }
    }
  }

  suspend fun clearAll() {
    writeMutex.withLock {
      loaded = true
      _entries.value = emptyList()
      withContext(ioDispatcher) {
        runCatching {
          if (indexFile.exists()) indexFile.delete()
        }
        runCatching {
          audioDir.listFiles()?.forEach { child ->
            runCatching { child.delete() }
          }
        }
      }
    }
  }

  private suspend fun readFromDisk(): List<TextToSpeechHistoryEntry> =
    withContext(ioDispatcher) {
      if (!indexFile.isFile) return@withContext emptyList()
      runCatching {
        val raw = indexFile.readText(Charsets.UTF_8)
        if (raw.isBlank()) return@withContext emptyList()
        gson
          .fromJson<List<PersistedEntry>>(raw, listType)
          .orEmpty()
          .filter { it.id.isNotBlank() && it.sourceText.isNotBlank() }
          .map { it.toDomain(audioDir) }
      }.getOrElse { e ->
        Log.w(TAG, "Failed reading Text to Speech history", e)
        emptyList()
      }
    }

  private suspend fun writeToDisk(entries: List<TextToSpeechHistoryEntry>) =
    withContext(ioDispatcher) {
      runCatching {
        indexFile.parentFile?.mkdirs()
        val persisted = entries.map(PersistedEntry::fromDomain)
        val tempFile = File(indexFile.parentFile, "${indexFile.name}.tmp")
        tempFile.writeText(gson.toJson(persisted), Charsets.UTF_8)
        if (indexFile.exists()) {
          indexFile.delete()
        }
        if (!tempFile.renameTo(indexFile)) {
          indexFile.writeText(tempFile.readText(Charsets.UTF_8), Charsets.UTF_8)
          tempFile.delete()
        }
      }.onFailure { e ->
        Log.w(TAG, "Failed persisting Text to Speech history", e)
      }
    }
}
