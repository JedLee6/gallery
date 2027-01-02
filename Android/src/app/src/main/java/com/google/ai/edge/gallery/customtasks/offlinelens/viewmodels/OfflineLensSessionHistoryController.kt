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

package com.google.ai.edge.gallery.customtasks.offlinelens.viewmodels

import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensHistoryRecord
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensHistorySerializer
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensHistorySerializer.toSpottedTextBlock
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensInpaintHelper
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.proto.ChatSessionProto
import com.google.ai.edge.gallery.proto.ChatSideProto
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.proto.chatMessageProto
import com.google.ai.edge.gallery.proto.chatSessionProto
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val OFFLINE_LENS_META_PREFIX = "offlinelens_v1|"

internal fun OfflineLensViewModel.observeHistoryRecords() {
  historyObserverJob?.cancel()
  historyObserverJob =
    viewModelScope.launch(ioDispatcher) {
      val fallbackTitle = context.getString(R.string.offline_lens_history_untitled)
      chatSessionRepository.chatSessions.collect { allSessions ->
        val mapped =
          allSessions
            .asSequence()
            .filter {
              it.taskId == BuiltInTaskId.LLM_OFFLINE_LENS && it.messagesList.isNotEmpty()
            }
            .sortedByDescending { it.timestampMs }
            .mapNotNull { it.toOfflineLensHistoryRecord(fallbackTitle) }
            .toList()
        _uiState.update { it.copy(historyRecords = mapped) }
      }
    }
}

internal suspend fun OfflineLensViewModel.autoSaveCurrentScan() {
  val state = _uiState.value
  val bitmap = _currentBitmap.value ?: return
  if (state.spottedBlocks.isEmpty() && state.aiAnswerText.isBlank() && state.translatedText.isBlank()) {
    return
  }

  val scanId = currentScanId
  if (scanId in deletedScanIds) return

  val fallbackTitle = context.getString(R.string.offline_lens_history_untitled)
  val title =
    OfflineLensHistorySerializer.buildScanTitle(
      blocks = state.spottedBlocks,
      aiAnswer = state.aiAnswerText,
      fallback = fallbackTitle,
    )
  val timestampMs =
    currentScanTimestampMs.takeIf { it > 0L }
      ?: System.currentTimeMillis().also { currentScanTimestampMs = it }

  scanSaveMutex.withLock {
    if (scanId in deletedScanIds) return@withLock

    val imagePath =
      withContext(ioDispatcher) {
        currentImageFilePath ?: historyMediaStore.saveScanBitmap(scanId, bitmap)?.also {
          currentImageFilePath = it
        }
      }

    val payloadJson =
      OfflineLensHistorySerializer.encodePayload(
        blocks = state.spottedBlocks,
        translatedParagraphs = translatedParagraphsById.toMap(),
        translatedText = state.translatedText,
        aiPrompt = state.aiPromptText,
        aiAnswer = state.aiAnswerText,
        translatorModelName = state.selectedTranslatorModel?.name,
        aiModelName = state.selectedAiModel?.name,
        showTranslatedOverlay = state.showTranslatedOverlay,
        targetLanguage = state.targetLanguage,
        imageFilePath = imagePath,
      )

    val sessionProto = chatSessionProto {
      this.sessionId = scanId
      this.title = title
      this.timestampMs = timestampMs
      this.originalModel = state.ocrModel?.name.orEmpty()
      this.taskId = BuiltInTaskId.LLM_OFFLINE_LENS
      this.messages.add(
        chatMessageProto {
          messageType = "TEXT"
          side = ChatSideProto.CHAT_SIDE_USER
          content = payloadJson
          accelerator = OFFLINE_LENS_META_PREFIX
        }
      )
    }
    chatSessionRepository.saveChatSession(sessionProto)
  }
}

internal fun OfflineLensViewModel.openHistoryRecordInternal(record: OfflineLensHistoryRecord) {
  stopAllWork()
  viewModelScope.launch {
    val loadedBitmap =
      withContext(ioDispatcher) { historyMediaStore.loadScanBitmap(record.imageFilePath) }
    if (loadedBitmap == null) {
      _uiState.update {
        it.copy(errorMessage = context.getString(R.string.offline_lens_no_text_found))
      }
      return@launch
    }

    currentScanId = record.scanId
    currentScanTimestampMs = record.timestampMs
    currentImageFilePath = record.imageFilePath
    translatedParagraphsById.clear()
    translatedParagraphsById.putAll(record.translatedParagraphs)

    val aspectRatio = loadedBitmap.width.toFloat() / loadedBitmap.height.coerceAtLeast(1).toFloat()
    val overlays =
      withContext(ioDispatcher) {
        OfflineLensInpaintHelper.buildInpaintedParagraphOverlays(
          bitmap = loadedBitmap,
          blocks = record.blocks,
          translatedParagraphsById = translatedParagraphsById.toMap(),
          aspectRatio = aspectRatio,
        )
      }
    val totalParagraphs = record.blocks.map { it.paragraphId }.toSet().size

    _currentBitmap.value = loadedBitmap
    _uiState.update { current ->
      current.copy(
        isCameraMode = false,
        isLoadingImage = false,
        spottedBlocks = record.blocks,
        overlayParagraphs = overlays,
        translatedParagraphsCount = overlays.size,
        totalParagraphsCount = totalParagraphs,
        rawFallbackText = "",
        selection = null,
        translatedText = record.translatedText,
        showTranslatedOverlay = record.showTranslatedOverlay && overlays.isNotEmpty(),
        targetLanguage = record.targetLanguage,
        selectedTranslatorModel =
          record.translatorModelName?.let { name ->
            current.availableTranslatorModels.firstOrNull { it.name == name }
          } ?: current.selectedTranslatorModel,
        selectedAiModel =
          record.aiModelName?.let { name ->
            current.availableAiModels.firstOrNull { it.name == name }
          } ?: current.selectedAiModel,
        aiPromptText = record.aiPrompt,
        aiAnswerText = record.aiAnswer,
        isRegionToolActive = false,
        activeRegionNorm = null,
        regionCropPreviewBitmap = null,
        scanDurationMs = null,
        errorMessage = null,
      )
    }
  }
}

internal fun OfflineLensViewModel.deleteHistoryRecordInternal(scanId: String) {
  deletedScanIds.add(scanId)
  viewModelScope.launch(ioDispatcher) {
    historyMediaStore.deleteScanMedia(scanId)
    chatSessionRepository.deleteChatSession(scanId)
  }
}

internal fun OfflineLensViewModel.clearAllHistoryInternal() {
  viewModelScope.launch(ioDispatcher) {
    val sessions = chatSessionRepository.chatSessions.first()
    val lensIds =
      sessions.filter { it.taskId == BuiltInTaskId.LLM_OFFLINE_LENS }.map { it.sessionId }
    deletedScanIds.addAll(lensIds)
    historyMediaStore.clearAllMedia()
    lensIds.forEach { id -> chatSessionRepository.deleteChatSession(id) }
  }
}

private fun ChatSessionProto.toOfflineLensHistoryRecord(
  fallbackTitle: String,
): OfflineLensHistoryRecord? {
  val payloadMsg =
    messagesList.firstOrNull {
      it.accelerator.startsWith(OFFLINE_LENS_META_PREFIX) || it.side == ChatSideProto.CHAT_SIDE_USER
    } ?: return null
  val decoded = OfflineLensHistorySerializer.decodePayload(payloadMsg.content) ?: return null
  val blocks = decoded.blocks.map { it.toSpottedTextBlock() }
  val lang =
    runCatching { Language.valueOf(decoded.targetLanguageName) }
      .getOrDefault(Language.LANGUAGE_ENGLISH)
  val computedTitle =
    title.trim().ifBlank {
      OfflineLensHistorySerializer.buildScanTitle(blocks, decoded.aiAnswer, fallbackTitle)
    }
  return OfflineLensHistoryRecord(
    scanId = sessionId,
    timestampMs = timestampMs,
    title = computedTitle,
    imageFilePath = decoded.imageFilePath,
    ocrModelName = originalModel,
    translatorModelName = decoded.translatorModelName,
    aiModelName = decoded.aiModelName,
    targetLanguage = lang,
    blocks = blocks,
    translatedParagraphs = decoded.translatedParagraphs,
    translatedText = decoded.translatedText,
    showTranslatedOverlay = decoded.showTranslatedOverlay,
    aiPrompt = decoded.aiPrompt,
    aiAnswer = decoded.aiAnswer,
  )
}
