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

package com.google.ai.edge.gallery.customtasks.livecaption.models

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val MAX_SESSION_TITLE_CHARS = 500
private val WHITESPACE_RUN_REGEX = Regex("""\s+""")

/** Metadata formatting helpers for Audio Live Caption history list and detail views. */
internal object LiveCaptionHistoryFormatter {
  private val startTimestampFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

  /**
   * Formats conversation start time including year, month, day, hour, minutes, and second
   * (`yyyy-MM-dd HH:mm:ss`).
   */
  fun formatSessionStartTimestamp(
    timestampMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
  ): String {
    if (timestampMs <= 0L) return ""
    return Instant.ofEpochMilli(timestampMs).atZone(zoneId).format(startTimestampFormatter)
  }

  /**
   * Derives the conversation title from the first transcribed entry without short character
   * truncation so UI cards can display up to 4 full lines cleanly.
   */
  fun buildSessionTitle(firstTranscribedText: String, fallback: String = ""): String {
    val cleaned = firstTranscribedText.trim().replace(WHITESPACE_RUN_REGEX, " ")
    if (cleaned.isEmpty()) return fallback
    return if (cleaned.length <= MAX_SESSION_TITLE_CHARS) {
      cleaned
    } else {
      cleaned.take(MAX_SESSION_TITLE_CHARS).trimEnd()
    }
  }
}
