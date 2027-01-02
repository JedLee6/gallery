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

package com.google.ai.edge.gallery.customtasks.livecaption.services

import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionEntry
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistoryFormatter
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistorySession
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVoiceClipRecorder
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.proto.ChatMessageProto
import com.google.ai.edge.gallery.proto.ChatSessionProto
import com.google.ai.edge.gallery.proto.ChatSideProto
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.proto.audioMessageProto
import com.google.ai.edge.gallery.proto.chatMessageProto
import com.google.ai.edge.gallery.proto.chatSessionProto
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

private const val CAPTION_SOURCE_PREFIX = "caption_src|"
private const val CAPTION_TRANSLATION_PREFIX = "caption_tx|"

internal fun toChatMessageProtos(
  entries: List<LiveCaptionEntry>,
  targetLanguage: Language,
  translationEnabled: Boolean,
): List<ChatMessageProto> =
  buildList {
    for (entry in entries) {
      val trimmedSource = entry.sourceText.trim()
      val hasAudio =
        !entry.audioFilePath.isNullOrBlank() && entry.audioSampleRateHz > 0
      if (trimmedSource.isEmpty() && !hasAudio) continue
      val meta =
        "${entry.id}|${entry.timestampMs}|${targetLanguage.name}|${if (translationEnabled) "1" else "0"}|${entry.utteranceGroupId}"
      add(
        chatMessageProto {
          messageType = "TEXT"
          side = ChatSideProto.CHAT_SIDE_USER
          content = trimmedSource
          accelerator = "$CAPTION_SOURCE_PREFIX$meta"
          if (hasAudio) {
            audioClips.add(
              audioMessageProto {
                filePath = entry.audioFilePath!!
                sampleRate = entry.audioSampleRateHz
              }
            )
          }
        }
      )
      val trimmedTranslation = entry.translatedText.trim()
      if (trimmedTranslation.isNotEmpty()) {
        add(
          chatMessageProto {
            messageType = "TEXT"
            side = ChatSideProto.CHAT_SIDE_MODEL
            content = trimmedTranslation
            accelerator = "$CAPTION_TRANSLATION_PREFIX$meta"
          }
        )
      }
    }
  }

internal fun ChatSessionProto.toLiveCaptionHistorySession(
  isActive: Boolean,
  untitledFallback: String = "",
): LiveCaptionHistorySession {
  val entries = mutableListOf<LiveCaptionEntry>()
  var resolvedTargetLang = Language.LANGUAGE_ENGLISH
  var resolvedTranslationEnabled = false

  for ((index, msg) in messagesList.withIndex()) {
    val audioClip = msg.audioClipsList.firstOrNull { it.filePath.isNotBlank() }
    when (msg.side) {
      ChatSideProto.CHAT_SIDE_USER -> {
        val parsed =
          parseCaptionMeta(
            raw = msg.accelerator.removePrefix(CAPTION_SOURCE_PREFIX),
            fallbackIndex = index,
          )
        resolvedTargetLang = parsed.targetLanguage
        if (parsed.translationEnabled) resolvedTranslationEnabled = true
        entries.add(
          LiveCaptionEntry(
            id = parsed.entryId,
            sourceText = msg.content.trim(),
            timestampMs = parsed.entryTimestampMs,
            audioFilePath = audioClip?.filePath,
            audioSampleRateHz =
              audioClip?.sampleRate?.takeIf { it > 0 }
                ?: if (audioClip != null) LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ
                else 0,
            utteranceGroupId = parsed.utteranceGroupId,
          )
        )
      }
      ChatSideProto.CHAT_SIDE_MODEL -> {
        val parsed =
          parseCaptionMeta(
            raw = msg.accelerator.removePrefix(CAPTION_TRANSLATION_PREFIX),
            fallbackIndex = index,
          )
        resolvedTargetLang = parsed.targetLanguage
        resolvedTranslationEnabled = true
        val matchIdx =
          entries.indexOfLast { it.id == parsed.entryId }.takeIf { it >= 0 }
            ?: entries.indexOfLast { it.translatedText.isBlank() }
        if (matchIdx >= 0) {
          entries[matchIdx] =
            entries[matchIdx].copy(translatedText = msg.content.trim(), isTranslating = false)
        } else {
          entries.add(
            LiveCaptionEntry(
              id = parsed.entryId,
              sourceText = "",
              translatedText = msg.content.trim(),
              timestampMs = parsed.entryTimestampMs,
            )
          )
        }
      }
      else -> Unit
    }
  }

  val firstSource = entries.firstOrNull { it.sourceText.isNotBlank() }?.sourceText.orEmpty()
  val resolvedTitle =
    LiveCaptionHistoryFormatter.buildSessionTitle(
      firstTranscribedText = firstSource,
      fallback = title.trim().ifBlank { untitledFallback },
    )

  return LiveCaptionHistorySession(
    sessionId = sessionId,
    title = resolvedTitle,
    startTimestampMs = timestampMs,
    targetLanguage = resolvedTargetLang,
    translationEnabled = resolvedTranslationEnabled,
    entries = entries,
    isActiveSession = isActive,
  )
}

internal fun LiveCaptionSessionManager.observeLiveCaptionHistorySessions() {
  historyObserverJob?.cancel()
  historyObserverJob =
    sessionScope.launch(ioDispatcher) {
      chatSessionRepository.chatSessions.collect { allSessions ->
        val activeId = currentSessionIdInternal
        val mapped =
          allSessions
            .asSequence()
            .filter {
              it.taskId == BuiltInTaskId.LLM_LIVE_CAPTION && it.messagesList.isNotEmpty()
            }
            .sortedByDescending { it.timestampMs }
            .map { proto ->
              proto.toLiveCaptionHistorySession(
                isActive = isRunning && proto.sessionId == activeId
              )
            }
            .toList()
        _uiState.update { it.copy(historySessions = mapped) }
      }
    }
}

internal suspend fun LiveCaptionSessionManager.autoSaveCurrentSession() {
  val stateSnapshot = _uiState.value
  val entriesSnapshot =
    stateSnapshot.entries.filter {
      it.sourceText.isNotBlank() || (!it.audioFilePath.isNullOrBlank() && it.audioSampleRateHz > 0)
    }
  if (entriesSnapshot.isEmpty()) return

  val sessionId = currentSessionIdInternal.ifBlank { return }
  if (sessionId in deletedSessionIds) return

  val startTimestampMs =
    currentSessionStartTimestampMs.takeIf { it > 0L }
      ?: System.currentTimeMillis().also { currentSessionStartTimestampMs = it }
  val firstSourceText =
    entriesSnapshot.firstOrNull { it.sourceText.isNotBlank() }?.sourceText.orEmpty()
  val title = LiveCaptionHistoryFormatter.buildSessionTitle(firstSourceText)

  sessionSaveMutex.withLock {
    if (sessionId in deletedSessionIds) return@withLock

    val mergedEntries =
      entriesSnapshot.map { entry ->
        val pendingAudio = pendingAudioByEntryId.remove(entry.id)
        if (entry.audioFilePath.isNullOrBlank() && pendingAudio != null) {
          entry.copy(audioFilePath = pendingAudio.first, audioSampleRateHz = pendingAudio.second)
        } else {
          entry
        }
      }

    if (currentSessionIdInternal == sessionId) {
      val pathUpdates = mergedEntries.associateBy { it.id }
      _uiState.update { cur ->
        var changed = false
        val synced =
          cur.entries.map { existing ->
            val updated = pathUpdates[existing.id] ?: return@map existing
            if (
              existing.audioFilePath == null &&
                updated.audioFilePath != null &&
                updated.audioSampleRateHz > 0
            ) {
              changed = true
              existing.copy(
                audioFilePath = updated.audioFilePath,
                audioSampleRateHz = updated.audioSampleRateHz,
              )
            } else {
              existing
            }
          }
        if (changed) cur.copy(entries = synced) else cur
      }
    }

    val messages =
      toChatMessageProtos(
        entries = mergedEntries,
        targetLanguage = stateSnapshot.targetLanguage,
        translationEnabled = stateSnapshot.translationEnabled,
      )
    if (messages.isEmpty()) return@withLock

    val sessionProto = chatSessionProto {
      this.sessionId = sessionId
      this.title = title
      this.timestampMs = startTimestampMs
      this.originalModel = stateSnapshot.selectedAiModel?.name ?: stateSnapshot.asrModelName
      this.taskId = BuiltInTaskId.LLM_LIVE_CAPTION
      this.messages.addAll(messages)
    }
    chatSessionRepository.saveChatSession(sessionProto)
  }
}

internal fun LiveCaptionSessionManager.persistEntryAudioAndSave(
  sessionId: String,
  entryId: String,
  pcmBytes: ByteArray,
  sampleRateHz: Int,
) {
  if (sessionId in deletedSessionIds || pcmBytes.size < 2 || sampleRateHz <= 0) return
  sessionScope.launch(ioDispatcher) {
    if (sessionId in deletedSessionIds) return@launch
    val audioPath =
      historyMediaStore.savePcmAudio(
        sessionId = sessionId,
        entryId = entryId,
        pcmBytes = pcmBytes,
        sampleRateHz = sampleRateHz,
      ) ?: return@launch
    pendingAudioByEntryId[entryId] = audioPath to sampleRateHz
    var attached = false
    if (currentSessionIdInternal == sessionId) {
      _uiState.update { cur ->
        var found = false
        val next =
          cur.entries.map { entry ->
            if (entry.id == entryId) {
              found = true
              entry.copy(audioFilePath = audioPath, audioSampleRateHz = sampleRateHz)
            } else {
              entry
            }
          }
        attached = found
        if (found) cur.copy(entries = next) else cur
      }
    }
    if (attached) {
      autoSaveCurrentSession()
    }
  }
}

internal fun LiveCaptionSessionManager.deleteCaptionHistorySession(sessionId: String) {
  deletedSessionIds.add(sessionId)
  val isCurrent = sessionId == currentSessionIdInternal
  sessionScope.launch(ioDispatcher) {
    if (isCurrent) {
      if (isRunning) {
        stopSession()
      } else {
        clearCaptions()
      }
    }
    sessionSaveMutex.withLock {
      chatSessionRepository.deleteChatSession(sessionId)
      historyMediaStore.deleteSessionMedia(sessionId)
    }
  }
}

internal fun LiveCaptionSessionManager.clearAllCaptionHistorySessions() {
  val ids =
    (_uiState.value.historySessions.map { it.sessionId } + currentSessionIdInternal)
      .filter { it.isNotBlank() }
      .distinct()
  deletedSessionIds.addAll(ids)
  sessionScope.launch(ioDispatcher) {
    if (isRunning) {
      stopSession()
    } else {
      clearCaptions()
    }
    sessionSaveMutex.withLock {
      for (id in ids) {
        chatSessionRepository.deleteChatSession(id)
      }
      historyMediaStore.clearAllMedia()
    }
  }
}

internal suspend fun LiveCaptionSessionManager.updateArchivedHistoryEntry(
  sessionId: String,
  entryId: String,
  newSourceText: String? = null,
  newTranslatedText: String? = null,
) {
  sessionSaveMutex.withLock {
    val existingProto =
      chatSessionRepository.chatSessions.first().firstOrNull { it.sessionId == sessionId }
        ?: return@withLock
    val parsedSession = existingProto.toLiveCaptionHistorySession(isActive = false)
    var changed = false
    val updatedEntries =
      parsedSession.entries.map { entry ->
        if (entry.id != entryId) {
          entry
        } else {
          changed = true
          entry.copy(
            sourceText = newSourceText?.trim() ?: entry.sourceText,
            translatedText = newTranslatedText?.trim() ?: entry.translatedText,
            isTranslating = false,
          )
        }
      }
    if (!changed) return@withLock
    val messages =
      toChatMessageProtos(
        entries = updatedEntries,
        targetLanguage = parsedSession.targetLanguage,
        translationEnabled =
          parsedSession.translationEnabled || updatedEntries.any { it.translatedText.isNotBlank() },
      )
    val firstSourceText =
      updatedEntries.firstOrNull { it.sourceText.isNotBlank() }?.sourceText.orEmpty()
    val updatedTitle =
      LiveCaptionHistoryFormatter.buildSessionTitle(
        firstTranscribedText = firstSourceText,
        fallback = existingProto.title,
      )
    val updatedProto = chatSessionProto {
      this.sessionId = existingProto.sessionId
      this.title = updatedTitle
      this.timestampMs = existingProto.timestampMs
      this.originalModel = existingProto.originalModel
      this.taskId = existingProto.taskId
      this.messages.addAll(messages)
    }
    chatSessionRepository.saveChatSession(updatedProto)
  }
}

private data class ParsedCaptionMeta(
  val entryId: String,
  val entryTimestampMs: Long,
  val targetLanguage: Language,
  val translationEnabled: Boolean,
  val utteranceGroupId: Long,
)

private fun parseCaptionMeta(raw: String, fallbackIndex: Int): ParsedCaptionMeta {
  val parts = raw.split('|')
  val entryId = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "caption_$fallbackIndex"
  val ts = parts.getOrNull(1)?.toLongOrNull() ?: 0L
  val lang =
    Language.entries.firstOrNull { it.name == parts.getOrNull(2) } ?: Language.LANGUAGE_ENGLISH
  val txEnabled = parts.getOrNull(3) == "1"
  val utteranceGroupId = parts.getOrNull(4)?.toLongOrNull() ?: 0L
  return ParsedCaptionMeta(
    entryId = entryId,
    entryTimestampMs = ts,
    targetLanguage = lang,
    translationEnabled = txEnabled,
    utteranceGroupId = utteranceGroupId,
  )
}
