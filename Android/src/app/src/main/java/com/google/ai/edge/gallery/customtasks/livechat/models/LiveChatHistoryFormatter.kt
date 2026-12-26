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

package com.google.ai.edge.gallery.customtasks.livechat.models

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val LIVE_CHAT_INTERRUPTED_ACCELERATOR_TAG = "interrupted"

/** Formatting and metadata helpers for Live Chat session history persistence and display. */
internal object LiveChatHistoryFormatter {
  private val startTimestampFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

  /**
   * Formats a conversation start timestamp including year, month, day, hour, minutes, and second
   * (e.g., `2026-12-26 20:15:42`).
   */
  fun formatStartTimestamp(
    timestampMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
  ): String {
    if (timestampMs <= 0L) return ""
    return Instant.ofEpochMilli(timestampMs).atZone(zoneId).format(startTimestampFormatter)
  }

  /**
   * Returns the full trimmed first user message text without arbitrary character truncation so UI
   * cards can render up to 4 lines cleanly, falling back to [fallbackTitle].
   */
  fun extractSessionTitle(turns: List<LiveChatTurn>, fallbackTitle: String): String {
    val firstUserText =
      turns.firstOrNull { it.isUser && it.text.isNotBlank() }?.text?.trim()
    if (!firstUserText.isNullOrEmpty()) return firstUserText
    val firstAnyText = turns.firstOrNull { it.text.isNotBlank() }?.text?.trim()
    return firstAnyText?.takeIf { it.isNotEmpty() } ?: fallbackTitle
  }

  fun encodeVisionSourceTag(source: LiveChatVisionAttachmentSource): String =
    when (source) {
      LiveChatVisionAttachmentSource.NONE -> ""
      LiveChatVisionAttachmentSource.CAMERA -> source.name
      LiveChatVisionAttachmentSource.SCREEN_SHARE -> source.name
    }

  fun decodeVisionSourceTag(tag: String): LiveChatVisionAttachmentSource =
    when (tag) {
      LiveChatVisionAttachmentSource.CAMERA.name -> LiveChatVisionAttachmentSource.CAMERA
      LiveChatVisionAttachmentSource.SCREEN_SHARE.name -> LiveChatVisionAttachmentSource.SCREEN_SHARE
      else -> LiveChatVisionAttachmentSource.NONE
    }
}
