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

import android.graphics.Bitmap
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LIVE_CHAT_INTERRUPTED_ACCELERATOR_TAG
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatHistoryFormatter
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatHistorySession
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTurn
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatUiState
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVisionAttachmentSource
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVoiceClipRecorder
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.proto.ChatMessageProto
import com.google.ai.edge.gallery.proto.ChatSessionProto
import com.google.ai.edge.gallery.proto.ChatSideProto
import com.google.ai.edge.gallery.proto.audioMessageProto
import com.google.ai.edge.gallery.proto.chatMessageProto
import com.google.ai.edge.gallery.proto.chatSessionProto
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

private const val MESSAGE_TYPE_TEXT = "text"

internal fun toChatMessageProtos(turns: List<LiveChatTurn>): List<ChatMessageProto> =
  turns.mapNotNull { turn ->
    val cleanText = turn.text.trim()
    val hasImage = !turn.imageFilePath.isNullOrBlank()
    val hasAudio = !turn.audioFilePath.isNullOrBlank() && turn.audioSampleRateHz > 0
    if (cleanText.isEmpty() && !hasImage && !hasAudio) {
      return@mapNotNull null
    }
    chatMessageProto {
      messageType = MESSAGE_TYPE_TEXT
      side = if (turn.isUser) ChatSideProto.CHAT_SIDE_USER else ChatSideProto.CHAT_SIDE_MODEL
      content = cleanText
      if (turn.wasInterrupted) {
        accelerator = LIVE_CHAT_INTERRUPTED_ACCELERATOR_TAG
      }
      if (hasImage) {
        imageFilePaths.add(turn.imageFilePath!!)
        fileName = LiveChatHistoryFormatter.encodeVisionSourceTag(turn.visionSource)
      }
      if (hasAudio) {
        audioClips.add(
          audioMessageProto {
            filePath = turn.audioFilePath!!
            sampleRate = turn.audioSampleRateHz
          }
        )
      }
    }
  }

internal fun fromChatSessionProto(
  proto: ChatSessionProto,
  untitledFallback: String,
): LiveChatHistorySession {
  val turns =
    proto.messagesList.mapIndexedNotNull { idx, msg ->
      val content = msg.content.trim()
      val imagePath = msg.imageFilePathsList.firstOrNull { it.isNotBlank() }
      val audioClip = msg.audioClipsList.firstOrNull { it.filePath.isNotBlank() }
      if (content.isEmpty() && imagePath == null && audioClip == null) {
        return@mapIndexedNotNull null
      }
      LiveChatTurn(
        id = "${proto.sessionId}_$idx",
        isUser = msg.side == ChatSideProto.CHAT_SIDE_USER,
        text = content,
        wasInterrupted = msg.accelerator == LIVE_CHAT_INTERRUPTED_ACCELERATOR_TAG || msg.inProgress,
        visionSource = LiveChatHistoryFormatter.decodeVisionSourceTag(msg.fileName),
        imageFilePath = imagePath,
        audioFilePath = audioClip?.filePath,
        audioSampleRateHz =
          audioClip?.sampleRate?.takeIf { it > 0 }
            ?: if (audioClip != null) LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ else 0,
      )
    }
  val title =
    LiveChatHistoryFormatter.extractSessionTitle(
      turns = turns,
      fallbackTitle = proto.title.ifBlank { untitledFallback },
    )
  return LiveChatHistorySession(
    sessionId = proto.sessionId,
    title = title,
    timestampMs = proto.timestampMs,
    turns = turns,
    isActiveSession = false,
  )
}

internal fun LiveChatViewModel.saveCurrentLiveSession() {
  val state = _uiState.value
  val turnsSnapshot = state.turns.toList()
  if (turnsSnapshot.none { it.isUser }) return

  if (currentSessionStartTimestampMs == 0L) {
    currentSessionStartTimestampMs = System.currentTimeMillis()
  }
  val sessionIdSnapshot = currentSessionIdInternal
  if (sessionIdSnapshot in deletedSessionIds) return

  val timestampSnapshot = currentSessionStartTimestampMs
  val modelNameSnapshot = activeSessionModelName.orEmpty()
  val untitledFallback = preferencesStore.getString(R.string.livechat_history_untitled)
  val title =
    LiveChatHistoryFormatter.extractSessionTitle(
      turns = turnsSnapshot,
      fallbackTitle = untitledFallback,
    )

  applicationScope.launch(ioDispatcher) {
    sessionSaveMutex.withLock {
      if (sessionIdSnapshot in deletedSessionIds) return@withLock
      val persistedTurns =
        turnsSnapshot.map { turn ->
          var updated = turn
          if (updated.imageFilePath.isNullOrBlank()) {
            val bitmap = updated.attachedImage?.takeUnless { it.isRecycled }
            if (bitmap != null) {
              val savedImagePath = historyMediaStore.saveImage(sessionIdSnapshot, updated.id, bitmap)
              if (savedImagePath != null) {
                updated = updated.copy(imageFilePath = savedImagePath)
              }
            }
          }
          if (updated.audioFilePath.isNullOrBlank()) {
            val pendingAudio = pendingTurnAudioById.remove(updated.id)
            if (pendingAudio != null) {
              val (audioPath, sampleRate) = pendingAudio
              updated = updated.copy(audioFilePath = audioPath, audioSampleRateHz = sampleRate)
            }
          } else {
            pendingTurnAudioById.remove(updated.id)
          }
          updated
        }

      // Sync persisted paths back into active UI turns so closing/opening details avoids duplicates.
      if (currentSessionIdInternal == sessionIdSnapshot) {
        val pathUpdates =
          persistedTurns.associateBy(
            keySelector = { it.id },
            valueTransform = { Triple(it.imageFilePath, it.audioFilePath, it.audioSampleRateHz) },
          )
        updateUiState { current ->
          var changed = false
          val mergedTurns =
            current.turns.map { turn ->
              val paths = pathUpdates[turn.id] ?: return@map turn
              val nextImage = turn.imageFilePath ?: paths.first
              val nextAudio = turn.audioFilePath ?: paths.second
              val nextRate = if (turn.audioSampleRateHz > 0) turn.audioSampleRateHz else paths.third
              if (
                nextImage != turn.imageFilePath ||
                  nextAudio != turn.audioFilePath ||
                  nextRate != turn.audioSampleRateHz
              ) {
                changed = true
                turn.copy(
                  imageFilePath = nextImage,
                  audioFilePath = nextAudio,
                  audioSampleRateHz = nextRate,
                )
              } else {
                turn
              }
            }
          if (changed) current.copy(turns = mergedTurns) else current
        }
      }

      val messages = toChatMessageProtos(persistedTurns)
      if (messages.isEmpty()) return@withLock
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

internal fun LiveChatViewModel.persistTurnAudioAndSave(
  sessionId: String,
  turnId: String,
  pcmBytes: ByteArray,
  sampleRateHz: Int,
) {
  if (sessionId in deletedSessionIds || pcmBytes.size < 2 || sampleRateHz <= 0) return
  applicationScope.launch(ioDispatcher) {
    if (sessionId in deletedSessionIds) return@launch
    val audioPath = historyMediaStore.savePcmAudio(sessionId, turnId, pcmBytes, sampleRateHz)
      ?: return@launch
    pendingTurnAudioById[turnId] = audioPath to sampleRateHz
    var attachedToTurn = false
    if (currentSessionIdInternal == sessionId) {
      updateUiState { current ->
        var found = false
        val updatedTurns =
          current.turns.map { turn ->
            if (turn.id == turnId) {
              found = true
              turn.copy(audioFilePath = audioPath, audioSampleRateHz = sampleRateHz)
            } else {
              turn
            }
          }
        attachedToTurn = found
        if (found) current.copy(turns = updatedTurns) else current
      }
    }
    if (attachedToTurn) {
      saveCurrentLiveSession()
    }
  }
}

internal fun LiveChatViewModel.persistTurnImageAndSave(
  sessionId: String,
  turnId: String,
  bitmap: Bitmap,
  visionSource: LiveChatVisionAttachmentSource,
) {
  if (sessionId in deletedSessionIds || bitmap.isRecycled) return
  applicationScope.launch(ioDispatcher) {
    if (sessionId in deletedSessionIds) return@launch
    val imagePath = historyMediaStore.saveImage(sessionId, turnId, bitmap) ?: return@launch
    if (currentSessionIdInternal == sessionId) {
      var updated = false
      updateUiState { current ->
        val nextTurns =
          current.turns.map { turn ->
            if (turn.id == turnId) {
              updated = true
              turn.copy(
                imageFilePath = imagePath,
                visionSource =
                  if (turn.visionSource == LiveChatVisionAttachmentSource.NONE) visionSource
                  else turn.visionSource,
              )
            } else {
              turn
            }
          }
        if (updated) current.copy(turns = nextTurns) else current
      }
      if (updated) {
        saveCurrentLiveSession()
      }
    }
  }
}

fun LiveChatViewModel.buildDisplayHistorySessions(
  uiState: LiveChatUiState = _uiState.value,
  persistedSessions: List<ChatSessionProto> = historySessions.value,
): List<LiveChatHistorySession> {
  val untitledFallback = preferencesStore.getString(R.string.livechat_history_untitled)
  val activeTurns = uiState.turns
  val hasActiveSession = activeTurns.any { it.isUser }
  val activeSession =
    if (hasActiveSession) {
      val title =
        LiveChatHistoryFormatter.extractSessionTitle(
          turns = activeTurns,
          fallbackTitle = untitledFallback,
        )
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
      .map { proto -> fromChatSessionProto(proto = proto, untitledFallback = untitledFallback) }

  return listOfNotNull(activeSession) + persisted
}

fun LiveChatViewModel.deleteHistorySession(sessionId: String) {
  if (sessionId == currentSessionIdInternal) {
    deletedSessionIds.add(sessionId)
    resetLiveSession(model = latestKnownModel)
    applicationScope.launch(ioDispatcher) {
      sessionSaveMutex.withLock {
        chatSessionRepository.deleteChatSession(sessionId)
        historyMediaStore.deleteSessionMedia(sessionId)
      }
    }
    return
  }
  deletedSessionIds.add(sessionId)
  applicationScope.launch(ioDispatcher) {
    sessionSaveMutex.withLock {
      chatSessionRepository.deleteChatSession(sessionId)
      historyMediaStore.deleteSessionMedia(sessionId)
    }
  }
}

fun LiveChatViewModel.deleteAllHistorySessions() {
  val idsToDelete = (historySessions.value.map { it.sessionId } + currentSessionIdInternal).distinct()
  deletedSessionIds.addAll(idsToDelete)
  resetLiveSession(model = latestKnownModel)
  applicationScope.launch(ioDispatcher) {
    sessionSaveMutex.withLock {
      for (id in idsToDelete) {
        chatSessionRepository.deleteChatSession(id)
      }
      historyMediaStore.clearAllMedia()
    }
  }
}
