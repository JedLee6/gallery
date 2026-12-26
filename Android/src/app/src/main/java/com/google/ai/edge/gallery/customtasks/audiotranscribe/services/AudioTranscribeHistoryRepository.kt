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

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeHistorySession
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "AGAudioTranscribeHistRepo"
private const val HISTORY_FILE_NAME = "audiotranscribe_history.json"

/**
 * Persistent JSON store for auto-saved Audio/Video Translate & Transcribe sessions.
 */
@Singleton
class AudioTranscribeHistoryRepository
@VisibleForTesting
internal constructor(
  private val storageFile: File,
  private val ioDispatcher: CoroutineDispatcher,
) {
  @Inject
  constructor(
    @ApplicationContext context: Context,
    @IoDispatcher ioDispatcher: CoroutineDispatcher,
  ) : this(
    storageFile = File(context.filesDir, HISTORY_FILE_NAME),
    ioDispatcher = ioDispatcher,
  )

  private val gson = GsonBuilder().disableHtmlEscaping().create()
  private val listType = object : TypeToken<List<AudioTranscribeHistorySession>>() {}.type
  private val writeMutex = Mutex()
  private val _sessions = MutableStateFlow<List<AudioTranscribeHistorySession>>(emptyList())
  val sessions: StateFlow<List<AudioTranscribeHistorySession>> = _sessions.asStateFlow()

  private var loaded = false

  suspend fun ensureLoaded() {
    if (loaded) return
    writeMutex.withLock {
      if (loaded) return
      val initial = readFromDisk()
      _sessions.value = initial.sortedByDescending { it.startTimestampMs }
      loaded = true
    }
  }

  suspend fun upsertSession(session: AudioTranscribeHistorySession) {
    if (session.segments.none { it.originalText.isNotBlank() }) return
    writeMutex.withLock {
      if (!loaded) {
        _sessions.value = readFromDisk()
        loaded = true
      }
      val sanitizedSegments =
        session.segments.map { it.copy(isTranslating = false) }
      val cleanSession = session.copy(segments = sanitizedSegments)
      val next =
        (_sessions.value.filterNot { it.sessionId == cleanSession.sessionId } + cleanSession)
          .sortedByDescending { it.startTimestampMs }
      _sessions.value = next
      writeToDisk(next)
    }
  }

  suspend fun deleteSession(sessionId: String) {
    writeMutex.withLock {
      if (!loaded) {
        _sessions.value = readFromDisk()
        loaded = true
      }
      val next = _sessions.value.filterNot { it.sessionId == sessionId }
      _sessions.value = next
      writeToDisk(next)
    }
  }

  suspend fun clearAll() {
    writeMutex.withLock {
      loaded = true
      _sessions.value = emptyList()
      withContext(ioDispatcher) {
        runCatching {
          if (storageFile.exists()) storageFile.delete()
        }
      }
    }
  }

  private suspend fun readFromDisk(): List<AudioTranscribeHistorySession> =
    withContext(ioDispatcher) {
      if (!storageFile.isFile) return@withContext emptyList()
      runCatching {
        val raw = storageFile.readText(Charsets.UTF_8)
        if (raw.isBlank()) return@withContext emptyList()
        gson.fromJson<List<AudioTranscribeHistorySession>>(raw, listType).orEmpty()
      }.getOrElse { e ->
        Log.w(TAG, "Failed reading AudioTranscribe history", e)
        emptyList()
      }
    }

  private suspend fun writeToDisk(sessions: List<AudioTranscribeHistorySession>) =
    withContext(ioDispatcher) {
      runCatching {
        storageFile.parentFile?.mkdirs()
        val tempFile = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tempFile.writeText(gson.toJson(sessions), Charsets.UTF_8)
        if (storageFile.exists()) {
          storageFile.delete()
        }
        if (!tempFile.renameTo(storageFile)) {
          storageFile.writeText(tempFile.readText(Charsets.UTF_8), Charsets.UTF_8)
          tempFile.delete()
        }
      }.onFailure { e ->
        Log.w(TAG, "Failed persisting AudioTranscribe history", e)
      }
    }
}
