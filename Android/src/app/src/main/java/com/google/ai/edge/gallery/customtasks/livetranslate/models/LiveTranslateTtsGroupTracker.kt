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

package com.google.ai.edge.gallery.customtasks.livetranslate.models

import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.services.tts.TtsTextNormalizer

internal data class QueuedTtsChunk(
  val turnId: String,
  val text: String,
  val targetLanguage: Language,
)

internal data class TtsArmResult(
  val readyChunks: List<QueuedTtsChunk>,
  val firstTurnId: String?,
  val lastTurnId: String?,
  val shouldCloseStreamImmediately: Boolean,
)

internal data class TtsStepResult(
  val chunksToSpeak: List<QueuedTtsChunk>,
  val shouldCloseStream: Boolean,
)

/**
 * Coordinates ordered multi-sentence TTS playback across a single spoken utterance group:
 *
 * While a user speaks sentences before the 1.25 s silence timeout triggers, translations execute
 * without opening TTS yet. Once 1.25 s triggers, [armGroup] authorizes playback for that utterance:
 * all already-translated sentences enqueue immediately in order, and any sentences still translating
 * or queued in the translation worker stream their translated output into the same open TTS queue
 * until the final (`isEndOfUtterance = true`) item of that utterance completes.
 */
internal class LiveTranslateTtsGroupTracker {

  private val lock = Any()
  private var armedGroupId: Long? = null
  private val turnIdsByGroup = LinkedHashMap<Long, MutableList<String>>()
  private val turnLanguages = HashMap<String, Language>()
  private val completedTranslations = HashMap<String, String>()
  private val completedTurnIds = HashSet<String>()
  private val streamedCharOffsets = HashMap<String, Int>()
  private val pendingEndGroups = HashSet<Long>()
  private val endedGroups = HashSet<Long>()

  fun registerTurn(
    groupId: Long,
    turnId: String,
    targetLanguage: Language,
  ) {
    synchronized(lock) {
      val list = turnIdsByGroup.getOrPut(groupId) { mutableListOf() }
      if (turnId !in list) {
        list.add(turnId)
      }
      turnLanguages[turnId] = targetLanguage
    }
  }

  fun markPendingEndOfUtterance(groupId: Long) {
    synchronized(lock) {
      pendingEndGroups.add(groupId)
    }
  }

  fun hasTurns(groupId: Long): Boolean =
    synchronized(lock) { !turnIdsByGroup[groupId].isNullOrEmpty() }

  fun turnIdsForGroup(groupId: Long): List<String> =
    synchronized(lock) { turnIdsByGroup[groupId]?.toList().orEmpty() }

  fun isGroupArmed(groupId: Long): Boolean =
    synchronized(lock) { armedGroupId == groupId }

  /**
   * Authorizes TTS playback for [groupId] when 1.25 s silence triggers, returning all completed
   * sentences not yet spoken in strict chronological order plus whether the entire utterance is
   * already complete and ready to close the TTS stream immediately.
   */
  fun armGroup(groupId: Long): TtsArmResult =
    synchronized(lock) {
      armedGroupId = groupId
      val turnIds = turnIdsByGroup[groupId].orEmpty()
      val readyChunks = mutableListOf<QueuedTtsChunk>()
      for (id in turnIds) {
        if (id in completedTurnIds) {
          readyChunks.addAll(drainRemainingCompletedLocked(id))
        }
      }
      val allTurnsCompleted =
        turnIds.all { it in completedTurnIds } && groupId !in pendingEndGroups
      if (allTurnsCompleted) {
        endedGroups.add(groupId)
      }
      TtsArmResult(
        readyChunks = readyChunks,
        firstTurnId = turnIds.firstOrNull(),
        lastTurnId = turnIds.lastOrNull(),
        shouldCloseStreamImmediately = allTurnsCompleted && readyChunks.isNotEmpty(),
      )
    }

  /**
   * Segments newly received partial translation text for an in-progress [turnId] if its [groupId]
   * has already been armed by 1.25 s silence triggering. If not armed yet, streamed offset stays 0
   * so nothing is skipped once 1.25 s triggers.
   */
  fun onPartialTranslation(
    groupId: Long,
    turnId: String,
    sanitizedText: String,
    targetLanguage: Language,
  ): List<QueuedTtsChunk> =
    synchronized(lock) {
      turnLanguages[turnId] = targetLanguage
      if (armedGroupId != groupId) {
        return emptyList()
      }
      val spoken = streamedCharOffsets[turnId] ?: 0
      if (sanitizedText.length <= spoken) {
        return emptyList()
      }
      val tail = sanitizedText.substring(spoken)
      val chunks =
        TtsTextNormalizer.segmentTextForLiveStreaming(
          text = tail,
          maxUnpunctuatedChars = MAX_UNPUNCTUATED_TTS_CHARS,
        )
      if (chunks.isEmpty()) {
        return emptyList()
      }
      streamedCharOffsets[turnId] = spoken + chunks.last().endIndex
      chunks.map { chunk ->
        QueuedTtsChunk(
          turnId = turnId,
          text = chunk.text,
          targetLanguage = targetLanguage,
        )
      }
    }

  /**
   * Marks [turnId] finished translating and, if [groupId] is armed, drains any remaining un-spoken
   * text across all completed turns of [groupId] (plus signals stream closure when the final
   * `isEndOfUtterance` item finishes).
   */
  fun onTurnCompleted(
    groupId: Long,
    turnId: String,
    finalTranslatedText: String,
    targetLanguage: Language,
    isEndOfUtterance: Boolean,
  ): TtsStepResult =
    synchronized(lock) {
      turnLanguages[turnId] = targetLanguage
      completedTranslations[turnId] = finalTranslatedText
      completedTurnIds.add(turnId)
      if (isEndOfUtterance) {
        pendingEndGroups.remove(groupId)
        endedGroups.add(groupId)
      }
      if (armedGroupId != groupId) {
        return TtsStepResult(chunksToSpeak = emptyList(), shouldCloseStream = false)
      }
      val chunks = drainGroupCompletedTurnsUpToDateLocked(groupId)
      val shouldClose = isEndOfUtterance || (groupId in endedGroups && allTurnsCompletedLocked(groupId))
      TtsStepResult(chunksToSpeak = chunks, shouldCloseStream = shouldClose)
    }

  /**
   * Completes an empty tail flush item (`spokenText == ""`) queued when all sentences in [groupId]
   * had already been dispatched prior to the 1.25 s pause timeout.
   */
  fun onFlushCompleted(groupId: Long): TtsStepResult =
    synchronized(lock) {
      pendingEndGroups.remove(groupId)
      endedGroups.add(groupId)
      if (armedGroupId != groupId) {
        return TtsStepResult(chunksToSpeak = emptyList(), shouldCloseStream = false)
      }
      val chunks = drainGroupCompletedTurnsUpToDateLocked(groupId)
      TtsStepResult(chunksToSpeak = chunks, shouldCloseStream = true)
    }

  fun reset() {
    synchronized(lock) {
      armedGroupId = null
      turnIdsByGroup.clear()
      turnLanguages.clear()
      completedTranslations.clear()
      completedTurnIds.clear()
      streamedCharOffsets.clear()
      pendingEndGroups.clear()
      endedGroups.clear()
    }
  }

  private fun allTurnsCompletedLocked(groupId: Long): Boolean {
    val turnIds = turnIdsByGroup[groupId].orEmpty()
    return groupId !in pendingEndGroups && turnIds.all { it in completedTurnIds }
  }

  private fun drainGroupCompletedTurnsUpToDateLocked(groupId: Long): List<QueuedTtsChunk> {
    val result = mutableListOf<QueuedTtsChunk>()
    val turnIds = turnIdsByGroup[groupId].orEmpty()
    for (id in turnIds) {
      if (id in completedTurnIds) {
        result.addAll(drainRemainingCompletedLocked(id))
      }
    }
    return result
  }

  private fun drainRemainingCompletedLocked(turnId: String): List<QueuedTtsChunk> {
    val finalText = completedTranslations[turnId].orEmpty()
    val spoken = streamedCharOffsets[turnId] ?: 0
    if (finalText.length <= spoken) {
      return emptyList()
    }
    val remainder = finalText.substring(spoken).trim()
    streamedCharOffsets[turnId] = finalText.length
    if (remainder.isEmpty()) {
      return emptyList()
    }
    val language = turnLanguages[turnId] ?: return emptyList()
    val chunks =
      TtsTextNormalizer.segmentTextForLiveStreaming(
        text = remainder,
        maxUnpunctuatedChars = MAX_UNPUNCTUATED_TTS_CHARS,
      )
    return if (chunks.isNotEmpty()) {
      chunks.map { QueuedTtsChunk(turnId = turnId, text = it.text, targetLanguage = language) }
    } else {
      listOf(QueuedTtsChunk(turnId = turnId, text = remainder, targetLanguage = language))
    }
  }

  private companion object {
    const val MAX_UNPUNCTUATED_TTS_CHARS = 160
  }
}
