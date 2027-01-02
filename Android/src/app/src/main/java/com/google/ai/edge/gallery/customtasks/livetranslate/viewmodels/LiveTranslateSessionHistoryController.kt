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
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVoiceClipRecorder
import com.google.ai.edge.gallery.customtasks.livechat.services.LIVE_TTS_SAMPLE_RATE_HZ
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
import com.google.ai.edge.gallery.proto.audioMessageProto
import com.google.ai.edge.gallery.proto.chatMessageProto
import com.google.ai.edge.gallery.proto.chatSessionProto
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

private const val TRANSCRIBE_META_PREFIX = "transcribe|"
private const val TRANSLATE_META_PREFIX = "translate|"
private const val ROLE_USER_AUDIO = "user"
private const val ROLE_AI_AUDIO = "ai"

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

  sessionSaveMutex.withLock {
    if (sessionId in deletedSessionIds) return@withLock

    val mergedTurns =
      turnsSnapshot.map { turn ->
        var updated = turn
        val pendingUser = pendingUserAudioByTurnId.remove(turn.id)
        if (updated.userAudioFilePath.isNullOrBlank() && pendingUser != null) {
          updated =
            updated.copy(
              userAudioFilePath = pendingUser.first,
              userAudioSampleRateHz = pendingUser.second,
            )
        }
        val pendingAi = pendingTranslatedAudioByTurnId.remove(turn.id)
        if (updated.translatedAudioFilePath.isNullOrBlank() && pendingAi != null) {
          updated =
            updated.copy(
              translatedAudioFilePath = pendingAi.first,
              translatedAudioSampleRateHz = pendingAi.second,
            )
        }
        updated
      }

    if (currentSessionIdInternal == sessionId) {
      val pathUpdates = mergedTurns.associateBy { it.id }
      _uiState.update { state ->
        var changed = false
        val synced =
          state.turns.map { cur ->
            val src = pathUpdates[cur.id] ?: return@map cur
            val nextUserPath = cur.userAudioFilePath ?: src.userAudioFilePath
            val nextUserRate =
              if (cur.userAudioSampleRateHz > 0) cur.userAudioSampleRateHz
              else src.userAudioSampleRateHz
            val nextAiPath = cur.translatedAudioFilePath ?: src.translatedAudioFilePath
            val nextAiRate =
              if (cur.translatedAudioSampleRateHz > 0) cur.translatedAudioSampleRateHz
              else src.translatedAudioSampleRateHz
            if (
              nextUserPath != cur.userAudioFilePath ||
                nextUserRate != cur.userAudioSampleRateHz ||
                nextAiPath != cur.translatedAudioFilePath ||
                nextAiRate != cur.translatedAudioSampleRateHz
            ) {
              changed = true
              cur.copy(
                userAudioFilePath = nextUserPath,
                userAudioSampleRateHz = nextUserRate,
                translatedAudioFilePath = nextAiPath,
                translatedAudioSampleRateHz = nextAiRate,
              )
            } else {
              cur
            }
          }
        if (changed) state.copy(turns = synced) else state
      }
    }

    val messages = mergedTurns.toChatMessageProtos()
    if (messages.isEmpty()) return@withLock

    val sessionProto = chatSessionProto {
      this.sessionId = sessionId
      this.title = title
      this.timestampMs = startTimestampMs
      this.originalModel = currentModelName
      this.taskId = BuiltInTaskId.LLM_LIVE_TRANSLATE
      this.messages.addAll(messages)
    }
    chatSessionRepository.saveChatSession(sessionProto)
  }
}

internal fun LiveTranslateViewModel.persistTurnUserAudioAndSave(
  sessionId: String,
  turnId: String,
  pcmBytes: ByteArray,
  sampleRateHz: Int = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
) {
  if (sessionId in deletedSessionIds || pcmBytes.size < 2 || sampleRateHz <= 0) return
  applicationScope.launch(ioDispatcher) {
    if (sessionId in deletedSessionIds) return@launch
    val audioPath =
      historyMediaStore.savePcmAudio(
        sessionId = sessionId,
        turnId = turnId,
        roleTag = ROLE_USER_AUDIO,
        pcmBytes = pcmBytes,
        sampleRateHz = sampleRateHz,
      ) ?: return@launch
    pendingUserAudioByTurnId[turnId] = audioPath to sampleRateHz
    var attached = false
    if (currentSessionIdInternal == sessionId) {
      _uiState.update { state ->
        var found = false
        val updated =
          state.turns.map { turn ->
            if (turn.id == turnId) {
              found = true
              turn.copy(userAudioFilePath = audioPath, userAudioSampleRateHz = sampleRateHz)
            } else {
              turn
            }
          }
        attached = found
        if (found) state.copy(turns = updated) else state
      }
    }
    if (attached) {
      autoSaveCurrentSession()
    }
  }
}

internal fun LiveTranslateViewModel.persistTurnTranslatedAudioAndSave(
  sessionId: String,
  turnId: String,
  pcmBytes: ByteArray,
  sampleRateHz: Int = LIVE_TTS_SAMPLE_RATE_HZ,
) {
  if (sessionId in deletedSessionIds || pcmBytes.size < 2 || sampleRateHz <= 0) return
  applicationScope.launch(ioDispatcher) {
    if (sessionId in deletedSessionIds) return@launch
    val audioPath =
      historyMediaStore.savePcmAudio(
        sessionId = sessionId,
        turnId = turnId,
        roleTag = ROLE_AI_AUDIO,
        pcmBytes = pcmBytes,
        sampleRateHz = sampleRateHz,
      ) ?: return@launch
    pendingTranslatedAudioByTurnId[turnId] = audioPath to sampleRateHz
    var attached = false
    if (currentSessionIdInternal == sessionId) {
      _uiState.update { state ->
        var found = false
        val updated =
          state.turns.map { turn ->
            if (turn.id == turnId) {
              found = true
              turn.copy(
                translatedAudioFilePath = audioPath,
                translatedAudioSampleRateHz = sampleRateHz,
              )
            } else {
              turn
            }
          }
        attached = found
        if (found) state.copy(turns = updated) else state
      }
    }
    if (attached) {
      autoSaveCurrentSession()
    }
  }
}

internal fun LiveTranslateViewModel.deleteHistorySessionById(sessionId: String) {
  deletedSessionIds.add(sessionId)
  if (sessionId == currentSessionIdInternal) {
    val newId = UUID.randomUUID().toString()
    currentSessionIdInternal = newId
    currentSessionStartTimestampMs = 0L
    dispatchedUtteranceWordCount = 0
    pendingUserAudioByTurnId.clear()
    pendingTranslatedAudioByTurnId.clear()
    val nextGroup = allocateNextUtteranceGroup()
    _uiState.update {
      it.copy(
        turns = emptyList(),
        activeUtteranceGroupId = nextGroup,
        liveTranscript = "",
        liveConfirmedTranscript = "",
        liveInterimTranscript = "",
      )
    }
  }
  applicationScope.launch(ioDispatcher) {
    sessionSaveMutex.withLock {
      chatSessionRepository.deleteChatSession(sessionId)
      historyMediaStore.deleteSessionMedia(sessionId)
    }
  }
}

internal fun LiveTranslateViewModel.deleteAllLiveTranslateHistory() {
  val idsToDelete =
    (_uiState.value.historySessions.map { it.sessionId } + currentSessionIdInternal).distinct()
  deletedSessionIds.addAll(idsToDelete)
  currentSessionIdInternal = UUID.randomUUID().toString()
  currentSessionStartTimestampMs = 0L
  dispatchedUtteranceWordCount = 0
  pendingUserAudioByTurnId.clear()
  pendingTranslatedAudioByTurnId.clear()
  val nextGroup = allocateNextUtteranceGroup()
  _uiState.update {
    it.copy(
      turns = emptyList(),
      activeUtteranceGroupId = nextGroup,
      liveTranscript = "",
      liveConfirmedTranscript = "",
      liveInterimTranscript = "",
    )
  }
  applicationScope.launch(ioDispatcher) {
    sessionSaveMutex.withLock {
      for (id in idsToDelete) {
        chatSessionRepository.deleteChatSession(id)
        historyMediaStore.deleteSessionMedia(id)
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
      val hasUserAudio = !turn.userAudioFilePath.isNullOrBlank() && turn.userAudioSampleRateHz > 0
      add(
        chatMessageProto {
          messageType = "TEXT"
          side = ChatSideProto.CHAT_SIDE_USER
          content = trimmedSource
          accelerator = "$TRANSCRIBE_META_PREFIX$metaPayload"
          if (hasUserAudio) {
            audioClips.add(
              audioMessageProto {
                filePath = turn.userAudioFilePath!!
                sampleRate = turn.userAudioSampleRateHz
              }
            )
          }
        }
      )
      val trimmedTranslated = turn.translatedText.trim()
      val hasAiAudio =
        !turn.translatedAudioFilePath.isNullOrBlank() && turn.translatedAudioSampleRateHz > 0
      if (!turn.isTranscriptionOnly && (trimmedTranslated.isNotEmpty() || hasAiAudio)) {
        add(
          chatMessageProto {
            messageType = "TEXT"
            side = ChatSideProto.CHAT_SIDE_MODEL
            content = trimmedTranslated
            accelerator = "$TRANSLATE_META_PREFIX$metaPayload"
            if (hasAiAudio) {
              audioClips.add(
                audioMessageProto {
                  filePath = turn.translatedAudioFilePath!!
                  sampleRate = turn.translatedAudioSampleRateHz
                }
              )
            }
          }
        )
      }
    }
  }

internal fun ChatSessionProto.toHistorySession(isActive: Boolean): LiveTranslateHistorySession {
  val entries = mutableListOf<LiveTranslateHistoryEntry>()
  for ((index, msg) in messagesList.withIndex()) {
    val metaRaw = msg.accelerator
    val audioClip = msg.audioClipsList.firstOrNull { it.filePath.isNotBlank() }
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
            userAudioFilePath = audioClip?.filePath,
            userAudioSampleRateHz =
              audioClip?.sampleRate?.takeIf { it > 0 }
                ?: if (audioClip != null) LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ
                else 0,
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
        val aiPath = audioClip?.filePath
        val aiRate =
          audioClip?.sampleRate?.takeIf { it > 0 }
            ?: if (audioClip != null) LIVE_TTS_SAMPLE_RATE_HZ else 0
        if (matchIdx >= 0) {
          val existing = entries[matchIdx]
          entries[matchIdx] =
            existing.copy(
              translatedText = msg.content,
              isTranscriptionOnly = false,
              translatedAudioFilePath = aiPath,
              translatedAudioSampleRateHz = aiRate,
            )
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
              translatedAudioFilePath = aiPath,
              translatedAudioSampleRateHz = aiRate,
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

internal fun LiveTranslateViewModel.editHistoryEntry(
  sessionId: String,
  entryId: String,
  newSourceText: String,
  newTranslatedText: String,
) {
  if (sessionId == currentSessionIdInternal) {
    editUtteranceCard(
      turnIds = listOf(entryId),
      newSourceText = newSourceText,
      newTranslatedText = newTranslatedText,
    )
    return
  }
  applicationScope.launch(ioDispatcher) {
    updateArchivedHistoryEntry(
      sessionId = sessionId,
      entryId = entryId,
      newSourceText = newSourceText,
      newTranslatedText = newTranslatedText,
    )
  }
}

internal fun LiveTranslateViewModel.retranslateHistoryEntry(
  sessionId: String,
  entry: com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistoryEntry,
  editedSourceText: String? = null,
): Boolean {
  val cleanSource = (editedSourceText ?: entry.sourceText).trim()
  if (cleanSource.isEmpty()) return false
  val model = latestKnownModel ?: return false
  if (sessionId == currentSessionIdInternal) {
    retranslateUtteranceCard(turnIds = listOf(entry.id), editedSourceText = cleanSource)
    return true
  }

  val epoch = sessionEpoch.get()
  val direction =
    com.google.ai.edge.gallery.customtasks.livetranslate.models.ResolvedTranslationDirection(
      sourceLanguage = entry.sourceLanguage,
      targetLanguage = entry.targetLanguage,
      speakerSide = entry.speakerSide,
    )
  _uiState.update { it.copy(retranslatingHistoryEntryIds = it.retranslatingHistoryEntryIds + entry.id) }
  applicationScope.launch(ioDispatcher) {
    updateArchivedHistoryEntry(
      sessionId = sessionId,
      entryId = entry.id,
      newSourceText = cleanSource,
      newTranslatedText = null,
    )
  }
  warmupHelper.preemptActiveWarmupIfRunning()
  val queue = ensureTranslationQueue(epoch)
  pendingTranslationWorkCount.incrementAndGet()
  queue.trySend(
    LiveTranslateViewModel.LiveTranslateWorkItem(
      turnEpoch = epoch,
      sessionId = sessionId,
      utteranceGroupId = 0L,
      turnId = entry.id,
      model = model,
      spokenText = cleanSource,
      direction = direction,
      isEndOfUtterance = false,
      turnRevision = 1L,
      isWarmupOnly = false,
      archivedSessionId = sessionId,
    )
  )
  return true
}

internal suspend fun LiveTranslateViewModel.updateArchivedHistoryEntry(
  sessionId: String,
  entryId: String,
  newSourceText: String,
  newTranslatedText: String?,
) {
  if (sessionId in deletedSessionIds) return
  sessionSaveMutex.withLock {
    if (sessionId in deletedSessionIds) return@withLock
    val all = chatSessionRepository.chatSessions.first()
    val existingProto = all.firstOrNull { it.sessionId == sessionId } ?: return@withLock
    val mapped = existingProto.toHistorySession(isActive = false)
    val cleanSource = newSourceText.trim()
    val updatedTurns =
      mapped.entries.map { item ->
        val nextSrc = if (item.id == entryId) cleanSource else item.sourceText
        val nextTx =
          if (item.id == entryId && newTranslatedText != null) newTranslatedText.trim()
          else item.translatedText
        LiveTranslateTurn(
          id = item.id,
          sourceLanguage = item.sourceLanguage,
          targetLanguage = item.targetLanguage,
          speakerSide = item.speakerSide,
          sourceText = nextSrc,
          translatedText = nextTx,
          isTranslating = false,
          isExpanded = true,
          isTranscriptionOnly = item.isTranscriptionOnly && nextTx.isBlank(),
          userAudioFilePath = item.userAudioFilePath,
          userAudioSampleRateHz = item.userAudioSampleRateHz,
          translatedAudioFilePath =
            if (item.id == entryId && newTranslatedText != null) null
            else item.translatedAudioFilePath,
          translatedAudioSampleRateHz =
            if (item.id == entryId && newTranslatedText != null) 0
            else item.translatedAudioSampleRateHz,
        )
      }
    val nextTitle =
      updatedTurns.firstOrNull { it.sourceText.isNotBlank() }?.sourceText?.let {
        LiveTranslateLanguageHelper.buildSessionTitle(it)
      } ?: existingProto.title
    val messages = updatedTurns.toChatMessageProtos()
    if (messages.isEmpty()) return@withLock
    val savedProto = chatSessionProto {
      this.sessionId = existingProto.sessionId
      this.title = nextTitle
      this.timestampMs = existingProto.timestampMs
      this.originalModel = existingProto.originalModel
      this.taskId = existingProto.taskId
      this.messages.addAll(messages)
    }
    chatSessionRepository.saveChatSession(savedProto)
  }
}
