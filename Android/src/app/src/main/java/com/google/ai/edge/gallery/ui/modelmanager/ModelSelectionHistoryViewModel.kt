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

package com.google.ai.edge.gallery.ui.modelmanager

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeHistorySession
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtExportMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtFormatter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptExportFormat
import com.google.ai.edge.gallery.customtasks.audiotranscribe.services.AudioTranscribeHistoryRepository
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistorySession
import com.google.ai.edge.gallery.customtasks.livecaption.services.LiveCaptionHistoryMediaStore
import com.google.ai.edge.gallery.customtasks.livecaption.services.toLiveCaptionHistorySession
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatHistorySession
import com.google.ai.edge.gallery.customtasks.livechat.services.LiveChatHistoryMediaStore
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.fromChatSessionProto
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistorySession
import com.google.ai.edge.gallery.customtasks.livetranslate.services.LiveTranslateHistoryMediaStore
import com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels.toHistorySession
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.ChatSessionRepository
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.proto.ChatSessionProto
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tasks whose Model Select Page (and downloading/loading screen) exposes an always-clickable
 * top-right Historical Conversations button.
 */
internal val HISTORY_ENABLED_SECTIONED_TASK_IDS: Set<String> =
  setOf(
    BuiltInTaskId.LLM_LIVE_CHAT,
    BuiltInTaskId.LLM_AUDIO_TRANSCRIBE_TRANSLATION,
    BuiltInTaskId.LLM_LIVE_TRANSLATE,
    BuiltInTaskId.LLM_LIVE_CAPTION,
  )

internal fun supportsModelSelectionHistory(taskId: String): Boolean =
  taskId in HISTORY_ENABLED_SECTIONED_TASK_IDS

internal fun mapLiveChatHistorySessions(
  allSessions: List<ChatSessionProto>,
  untitledFallback: String,
): List<LiveChatHistorySession> =
  allSessions
    .asSequence()
    .filter { it.taskId == BuiltInTaskId.LLM_LIVE_CHAT && it.messagesList.isNotEmpty() }
    .sortedByDescending { it.timestampMs }
    .map { proto -> fromChatSessionProto(proto = proto, untitledFallback = untitledFallback) }
    .toList()

internal fun mapLiveTranslateHistorySessions(
  allSessions: List<ChatSessionProto>,
): List<LiveTranslateHistorySession> =
  allSessions
    .asSequence()
    .filter { it.taskId == BuiltInTaskId.LLM_LIVE_TRANSLATE && it.messagesList.isNotEmpty() }
    .sortedByDescending { it.timestampMs }
    .map { proto -> proto.toHistorySession(isActive = false) }
    .toList()

internal fun mapLiveCaptionHistorySessions(
  allSessions: List<ChatSessionProto>,
  untitledFallback: String,
): List<LiveCaptionHistorySession> =
  allSessions
    .asSequence()
    .filter { it.taskId == BuiltInTaskId.LLM_LIVE_CAPTION && it.messagesList.isNotEmpty() }
    .sortedByDescending { it.timestampMs }
    .map { proto ->
      proto.toLiveCaptionHistorySession(isActive = false, untitledFallback = untitledFallback)
    }
    .toList()

/**
 * Lightweight ViewModel reading persisted conversation history across Live Chat, Audio/Video
 * Translate & Transcribe, Live Translate & Transcribe, and Audio Live Caption without triggering
 * ASR, TTS, or LLM model initialization.
 */
@HiltViewModel
class ModelSelectionHistoryViewModel
@Inject
constructor(
  @ApplicationContext private val context: Context,
  private val chatSessionRepository: ChatSessionRepository,
  private val audioTranscribeHistoryRepository: AudioTranscribeHistoryRepository,
  private val liveChatMediaStore: LiveChatHistoryMediaStore,
  private val liveTranslateMediaStore: LiveTranslateHistoryMediaStore,
  private val liveCaptionMediaStore: LiveCaptionHistoryMediaStore,
  @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

  private val liveChatUntitledFallback: String by lazy {
    context.getString(R.string.livechat_history_untitled)
  }
  private val liveCaptionUntitledFallback: String by lazy {
    context.getString(R.string.audiotranscribe_history_untitled)
  }

  val liveChatSessions: StateFlow<List<LiveChatHistorySession>> =
    chatSessionRepository.chatSessions
      .map { all ->
        mapLiveChatHistorySessions(
          allSessions = all,
          untitledFallback = liveChatUntitledFallback,
        )
      }
      .flowOn(ioDispatcher)
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  val liveTranslateSessions: StateFlow<List<LiveTranslateHistorySession>> =
    chatSessionRepository.chatSessions
      .map { all -> mapLiveTranslateHistorySessions(allSessions = all) }
      .flowOn(ioDispatcher)
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  val liveCaptionSessions: StateFlow<List<LiveCaptionHistorySession>> =
    chatSessionRepository.chatSessions
      .map { all ->
        mapLiveCaptionHistorySessions(
          allSessions = all,
          untitledFallback = liveCaptionUntitledFallback,
        )
      }
      .flowOn(ioDispatcher)
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  val audioTranscribeSessions: StateFlow<List<AudioTranscribeHistorySession>> =
    audioTranscribeHistoryRepository.sessions

  init {
    viewModelScope.launch(ioDispatcher) { audioTranscribeHistoryRepository.ensureLoaded() }
  }

  suspend fun loadLiveChatImage(path: String?): Bitmap? =
    withContext(ioDispatcher) { liveChatMediaStore.loadImage(path) }

  suspend fun loadLiveChatAudio(path: String?): ByteArray? =
    withContext(ioDispatcher) { liveChatMediaStore.loadPcmAudio(path) }

  suspend fun loadLiveTranslateAudio(path: String?): ByteArray? =
    withContext(ioDispatcher) { liveTranslateMediaStore.loadPcmAudio(path) }

  suspend fun loadLiveCaptionAudio(path: String?): ByteArray? =
    withContext(ioDispatcher) { liveCaptionMediaStore.loadPcmAudio(path) }

  fun deleteLiveChatSession(sessionId: String) {
    viewModelScope.launch(ioDispatcher) {
      chatSessionRepository.deleteChatSession(sessionId)
      liveChatMediaStore.deleteSessionMedia(sessionId)
    }
  }

  fun clearLiveChatSessions() {
    val ids = liveChatSessions.value.map { it.sessionId }.distinct()
    viewModelScope.launch(ioDispatcher) {
      for (id in ids) {
        chatSessionRepository.deleteChatSession(id)
      }
      liveChatMediaStore.clearAllMedia()
    }
  }

  fun deleteLiveTranslateSession(sessionId: String) {
    viewModelScope.launch(ioDispatcher) {
      chatSessionRepository.deleteChatSession(sessionId)
      liveTranslateMediaStore.deleteSessionMedia(sessionId)
    }
  }

  fun clearLiveTranslateSessions() {
    val ids = liveTranslateSessions.value.map { it.sessionId }.distinct()
    viewModelScope.launch(ioDispatcher) {
      for (id in ids) {
        chatSessionRepository.deleteChatSession(id)
      }
      liveTranslateMediaStore.clearAllMedia()
    }
  }

  fun deleteLiveCaptionSession(sessionId: String) {
    viewModelScope.launch(ioDispatcher) {
      chatSessionRepository.deleteChatSession(sessionId)
      liveCaptionMediaStore.deleteSessionMedia(sessionId)
    }
  }

  fun clearLiveCaptionSessions() {
    val ids = liveCaptionSessions.value.map { it.sessionId }.distinct()
    viewModelScope.launch(ioDispatcher) {
      for (id in ids) {
        chatSessionRepository.deleteChatSession(id)
      }
      liveCaptionMediaStore.clearAllMedia()
    }
  }

  fun deleteAudioTranscribeSession(sessionId: String) {
    viewModelScope.launch(ioDispatcher) {
      audioTranscribeHistoryRepository.deleteSession(sessionId)
    }
  }

  fun clearAudioTranscribeSessions() {
    viewModelScope.launch(ioDispatcher) { audioTranscribeHistoryRepository.clearAll() }
  }

  fun buildAudioTranscribeTextExport(session: AudioTranscribeHistorySession): String {
    val mode =
      if (session.translationEnabled && session.segments.any { it.translatedText.isNotBlank() }) {
        SrtExportMode.BILINGUAL
      } else {
        SrtExportMode.ORIGINAL_ONLY
      }
    return SrtFormatter.formatTranscript(
      segments = session.segments,
      mode = mode,
      format = TranscriptExportFormat.TXT,
      audioFileName = session.audioName,
    )
  }

  suspend fun createAudioTranscribeShareIntent(session: AudioTranscribeHistorySession): Intent? =
    withContext(ioDispatcher) {
      runCatching {
        val mode =
          if (session.translationEnabled && session.segments.any { it.translatedText.isNotBlank() }) {
            SrtExportMode.BILINGUAL
          } else {
            SrtExportMode.ORIGINAL_ONLY
          }
        val content =
          SrtFormatter.formatTranscript(
            segments = session.segments,
            mode = mode,
            format = TranscriptExportFormat.SRT,
            audioFileName = session.audioName,
          )
        if (content.isBlank()) return@runCatching null
        val fileName = SrtFormatter.buildExportFileName(session.audioName, TranscriptExportFormat.SRT)
        val dir = File(context.cacheDir, "srt_exports").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        Intent(Intent.ACTION_SEND).apply {
          type = TranscriptExportFormat.SRT.shareMimeType
          putExtra(Intent.EXTRA_STREAM, uri)
          putExtra(Intent.EXTRA_SUBJECT, fileName)
          clipData = ClipData.newUri(context.contentResolver, fileName, uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
      }.getOrNull()
    }
}
