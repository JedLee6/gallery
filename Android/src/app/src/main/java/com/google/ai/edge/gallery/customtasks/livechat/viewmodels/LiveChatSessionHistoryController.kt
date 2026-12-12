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

package com.google.ai.edge.gallery.customtasks.livechat.viewmodels

import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatHistorySession
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTurn
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatUiState
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.proto.ChatSessionProto
import com.google.ai.edge.gallery.proto.ChatSideProto
import com.google.ai.edge.gallery.proto.chatMessageProto
import com.google.ai.edge.gallery.proto.chatSessionProto
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

private const val MESSAGE_TYPE_TEXT = "text"

internal fun LiveChatViewModel.saveCurrentLiveSession() {
  val state = _uiState.value
  val turnsSnapshot = state.turns.toList()
  if (turnsSnapshot.none { !it.isUser }) return

  if (currentSessionStartTimestampMs == 0L) {
    currentSessionStartTimestampMs = System.currentTimeMillis()
  }
  val sessionIdSnapshot = currentSessionIdInternal
  if (sessionIdSnapshot in deletedSessionIds) return

  val timestampSnapshot = currentSessionStartTimestampMs
  val modelNameSnapshot = activeSessionModelName.orEmpty()
  val untitledFallback = preferencesStore.getString(R.string.livechat_history_untitled)
  val title =
    turnsSnapshot.firstOrNull { it.isUser && it.text.isNotBlank() }?.text?.trim()?.take(60)
      ?: untitledFallback

  viewModelScope.launch(ioDispatcher) {
    sessionSaveMutex.withLock {
      if (sessionIdSnapshot in deletedSessionIds) return@withLock
      val messages = turnsSnapshot.map { turn ->
        chatMessageProto {
          messageType = MESSAGE_TYPE_TEXT
          side = if (turn.isUser) ChatSideProto.CHAT_SIDE_USER else ChatSideProto.CHAT_SIDE_MODEL
          content = turn.text
        }
      }
      val sessionProto = chatSessionProto {
        sessionId = sessionIdSnapshot
        this.title = title
        timestampMs = timestampSnapshot
        originalModel = modelNameSnapshot
        taskId = BuiltInTaskId.LLM_LIVE_CHAT
        this.messages.addAll(messages)
      }
      chatSessionRepository.saveChatSession(sessionProto)
    }
  }
}

fun LiveChatViewModel.buildDisplayHistorySessions(
  uiState: LiveChatUiState = _uiState.value,
  persistedSessions: List<ChatSessionProto> = historySessions.value,
): List<LiveChatHistorySession> {
  val untitledFallback = preferencesStore.getString(R.string.livechat_history_untitled)
  val activeTurns = uiState.turns
  val hasActiveSession = activeTurns.any { !it.isUser }
  val activeSession =
    if (hasActiveSession) {
      val title =
        activeTurns.firstOrNull { it.isUser && it.text.isNotBlank() }?.text?.trim()?.take(60)
          ?: untitledFallback
      LiveChatHistorySession(
        sessionId = currentSessionIdInternal,
        title = title,
        timestampMs =
          currentSessionStartTimestampMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
        turns = activeTurns,
        isActiveSession = true,
      )
    } else {
      null
    }

  val persisted =
    persistedSessions
      .filter { it.sessionId != currentSessionIdInternal }
      .map { proto ->
        val turns =
          proto.messagesList.mapIndexedNotNull { idx, msg ->
            val content = msg.content.trim()
            if (content.isEmpty()) return@mapIndexedNotNull null
            LiveChatTurn(
              id = "${proto.sessionId}_$idx",
              isUser = msg.side == ChatSideProto.CHAT_SIDE_USER,
              text = content,
            )
          }
        LiveChatHistorySession(
          sessionId = proto.sessionId,
          title = proto.title.ifBlank { untitledFallback },
          timestampMs = proto.timestampMs,
          turns = turns,
          isActiveSession = false,
        )
      }

  return listOfNotNull(activeSession) + persisted
}

fun LiveChatViewModel.deleteHistorySession(sessionId: String) {
  if (sessionId == currentSessionIdInternal) {
    deletedSessionIds.add(sessionId)
    resetLiveSession(model = latestKnownModel)
    viewModelScope.launch(ioDispatcher) { chatSessionRepository.deleteChatSession(sessionId) }
    return
  }
  deletedSessionIds.add(sessionId)
  viewModelScope.launch(ioDispatcher) { chatSessionRepository.deleteChatSession(sessionId) }
}

fun LiveChatViewModel.deleteAllHistorySessions() {
  val idsToDelete = (historySessions.value.map { it.sessionId } + currentSessionIdInternal).distinct()
  deletedSessionIds.addAll(idsToDelete)
  resetLiveSession(model = latestKnownModel)
  viewModelScope.launch(ioDispatcher) {
    for (id in idsToDelete) {
      chatSessionRepository.deleteChatSession(id)
    }
  }
}
