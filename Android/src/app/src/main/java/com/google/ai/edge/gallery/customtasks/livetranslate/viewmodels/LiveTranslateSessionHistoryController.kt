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

package com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels

import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistoryEntry
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistorySession
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSpeakerSide
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateTurn
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.proto.ChatMessageProto
import com.google.ai.edge.gallery.proto.ChatSessionProto
import com.google.ai.edge.gallery.proto.ChatSideProto
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.proto.chatMessageProto
import com.google.ai.edge.gallery.proto.chatSessionProto
import java.util.UUID
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

private const val TRANSCRIBE_META_PREFIX = "transcribe|"
private const val TRANSLATE_META_PREFIX = "translate|"

internal fun LiveTranslateViewModel.observeLiveTranslateHistorySessions() {
  historyObserverJob?.cancel()
  historyObserverJob =
    viewModelScope.launch(ioDispatcher) {
      chatSessionRepository.chatSessions.collect { allSessions ->
        val activeSessionId = currentSessionIdInternal
        val mapped =
          allSessions
            .asSequence()
            .filter {
              it.taskId == BuiltInTaskId.LLM_LIVE_TRANSLATE && it.messagesList.isNotEmpty()
            }
            .sortedByDescending { it.timestampMs }
            .map { sessionProto ->
              sessionProto.toHistorySession(isActive = sessionProto.sessionId == activeSessionId)
            }
            .toList()
        _uiState.update { it.copy(historySessions = mapped) }
      }
    }
}

internal fun LiveTranslateViewModel.refreshActiveSessionFlagInHistory() {
  val activeId = currentSessionIdInternal
  _uiState.update { state ->
    state.copy(
      historySessions =
        state.historySessions.map { session ->
          session.copy(isActiveSession = session.sessionId == activeId)
        }
    )
  }
}

internal suspend fun LiveTranslateViewModel.autoSaveCurrentSession() {
  val turnsSnapshot = _uiState.value.turns.filter { it.sourceText.isNotBlank() }
  if (turnsSnapshot.isEmpty()) return

  val sessionId = currentSessionIdInternal
  if (sessionId in deletedSessionIds) return

  val startTimestampMs =
    currentSessionStartTimestampMs.takeIf { it > 0L }
      ?: System.currentTimeMillis().also { currentSessionStartTimestampMs = it }
  val firstSourceText = turnsSnapshot.first().sourceText
  val title = LiveTranslateLanguageHelper.buildSessionTitle(firstSourceText)
  val messages = turnsSnapshot.toChatMessageProtos()
  if (messages.isEmpty()) return

  val sessionProto = chatSessionProto {
    this.sessionId = sessionId
    this.title = title
    this.timestampMs = startTimestampMs
    this.originalModel = currentModelName
    this.taskId = BuiltInTaskId.LLM_LIVE_TRANSLATE
    this.messages.addAll(messages)
  }

  sessionSaveMutex.withLock {
    if (sessionId in deletedSessionIds) return
    chatSessionRepository.saveChatSession(sessionProto)
  }
}

internal fun LiveTranslateViewModel.deleteHistorySessionById(sessionId: String) {
  deletedSessionIds.add(sessionId)
  if (sessionId == currentSessionIdInternal) {
    val newId = UUID.randomUUID().toString()
    currentSessionIdInternal = newId
    currentSessionStartTimestampMs = 0L
    _uiState.update {
      it.copy(
        turns = emptyList(),
        liveTranscript = "",
        liveConfirmedTranscript = "",
        liveInterimTranscript = "",
        hasStartedSession = it.hasStartedSession,
      )
    }
  }
  applicationScope.launch(ioDispatcher) {
    sessionSaveMutex.withLock { chatSessionRepository.deleteChatSession(sessionId) }
  }
}

internal fun LiveTranslateViewModel.deleteAllLiveTranslateHistory() {
  val idsToDelete = _uiState.value.historySessions.map { it.sessionId }.toSet()
  deletedSessionIds.addAll(idsToDelete)
  currentSessionIdInternal = UUID.randomUUID().toString()
  currentSessionStartTimestampMs = 0L
  _uiState.update {
    it.copy(
      turns = emptyList(),
      liveTranscript = "",
      liveConfirmedTranscript = "",
      liveInterimTranscript = "",
    )
  }
  applicationScope.launch(ioDispatcher) {
    sessionSaveMutex.withLock {
      for (id in idsToDelete) {
        chatSessionRepository.deleteChatSession(id)
      }
    }
  }
}

internal fun List<LiveTranslateTurn>.toChatMessageProtos(): List<ChatMessageProto> =
  buildList {
    for (turn in this@toChatMessageProtos) {
      val trimmedSource = turn.sourceText.trim()
      if (trimmedSource.isEmpty()) continue
      val metaPayload =
        "${turn.sourceLanguage.name}|${turn.targetLanguage.name}|${turn.speakerSide.name}|${turn.id}"
      add(
        chatMessageProto {
          messageType = "TEXT"
          side = ChatSideProto.CHAT_SIDE_USER
          content = trimmedSource
          accelerator = "$TRANSCRIBE_META_PREFIX$metaPayload"
        }
      )
      val trimmedTranslated = turn.translatedText.trim()
      if (!turn.isTranscriptionOnly && trimmedTranslated.isNotEmpty()) {
        add(
          chatMessageProto {
            messageType = "TEXT"
            side = ChatSideProto.CHAT_SIDE_MODEL
            content = trimmedTranslated
            accelerator = "$TRANSLATE_META_PREFIX$metaPayload"
          }
        )
      }
    }
  }

internal fun ChatSessionProto.toHistorySession(isActive: Boolean): LiveTranslateHistorySession {
  val entries = mutableListOf<LiveTranslateHistoryEntry>()
  for ((index, msg) in messagesList.withIndex()) {
    val metaRaw = msg.accelerator
    when {
      msg.side == ChatSideProto.CHAT_SIDE_USER -> {
        val parsed =
          parseTurnMeta(
            raw = metaRaw.removePrefix(TRANSCRIBE_META_PREFIX),
            fallbackIndex = index,
          )
        entries.add(
          LiveTranslateHistoryEntry(
            id = parsed.turnId,
            sourceLanguage = parsed.sourceLanguage,
            targetLanguage = parsed.targetLanguage,
            speakerSide = parsed.speakerSide,
            sourceText = msg.content,
            translatedText = "",
            isTranscriptionOnly = true,
          )
        )
      }
      msg.side == ChatSideProto.CHAT_SIDE_MODEL -> {
        val parsed =
          parseTurnMeta(
            raw = metaRaw.removePrefix(TRANSLATE_META_PREFIX),
            fallbackIndex = index,
          )
        val matchIdx =
          entries.indexOfLast { it.id == parsed.turnId }.takeIf { it >= 0 }
            ?: entries.indexOfLast { it.translatedText.isEmpty() }
        if (matchIdx >= 0) {
          val existing = entries[matchIdx]
          entries[matchIdx] =
            existing.copy(translatedText = msg.content, isTranscriptionOnly = false)
        } else {
          entries.add(
            LiveTranslateHistoryEntry(
              id = parsed.turnId,
              sourceLanguage = parsed.sourceLanguage,
              targetLanguage = parsed.targetLanguage,
              speakerSide = parsed.speakerSide,
              sourceText = "",
              translatedText = msg.content,
              isTranscriptionOnly = false,
            )
          )
        }
      }
      else -> Unit
    }
  }

  val resolvedTitle =
    title.trim().takeIf { it.isNotEmpty() }
      ?: entries.firstOrNull { it.sourceText.isNotBlank() }?.sourceText?.let {
        LiveTranslateLanguageHelper.buildSessionTitle(it)
      }
      ?: ""

  return LiveTranslateHistorySession(
    sessionId = sessionId,
    title = resolvedTitle,
    startTimestampMs = timestampMs,
    entries = entries,
    isActiveSession = isActive,
  )
}

private data class ParsedTurnMeta(
  val sourceLanguage: Language,
  val targetLanguage: Language,
  val speakerSide: LiveTranslateSpeakerSide,
  val turnId: String,
)

private fun parseTurnMeta(raw: String, fallbackIndex: Int): ParsedTurnMeta {
  val parts = raw.split('|')
  val src = Language.entries.firstOrNull { it.name == parts.getOrNull(0) } ?: Language.LANGUAGE_ENGLISH
  val tgt = Language.entries.firstOrNull { it.name == parts.getOrNull(1) } ?: Language.LANGUAGE_GERMAN
  val side =
    LiveTranslateSpeakerSide.entries.firstOrNull { it.name == parts.getOrNull(2) }
      ?: LiveTranslateSpeakerSide.THEIR_LANGUAGE
  val turnId = parts.getOrNull(3)?.takeIf { it.isNotBlank() } ?: "entry-$fallbackIndex"
  return ParsedTurnMeta(src, tgt, side, turnId)
}
