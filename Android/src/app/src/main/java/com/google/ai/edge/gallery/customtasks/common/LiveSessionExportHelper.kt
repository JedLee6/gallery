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

package com.google.ai.edge.gallery.customtasks.common

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtExportMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtFormatter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptExportFormat
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptSegment
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionEntry
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistorySession
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistoryEntry
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistorySession
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "AGLiveSessionExport"
private const val DEFAULT_ESTIMATED_MS_PER_CHAR = 65L
private const val MIN_ESTIMATED_CUE_MS = 1_800L
private const val MAX_ESTIMATED_CUE_MS = 12_000L

/**
 * Shared formatting, search filtering, and file/share export helpers reused across Live Translate
 * and Audio Live Caption history sheets.
 */
internal object LiveSessionExportHelper {

  fun filterLiveTranslateSessions(
    sessions: List<LiveTranslateHistorySession>,
    query: String,
  ): List<LiveTranslateHistorySession> {
    val cleanQuery = query.trim()
    if (cleanQuery.isEmpty()) return sessions
    return sessions.filter { session ->
      session.title.contains(cleanQuery, ignoreCase = true) ||
        session.entries.any { entryMatchesQuery(it, cleanQuery) }
    }
  }

  fun filterLiveTranslateEntries(
    entries: List<LiveTranslateHistoryEntry>,
    query: String,
  ): List<LiveTranslateHistoryEntry> {
    val cleanQuery = query.trim()
    if (cleanQuery.isEmpty()) return entries
    return entries.filter { entryMatchesQuery(it, cleanQuery) }
  }

  private fun entryMatchesQuery(entry: LiveTranslateHistoryEntry, query: String): Boolean =
    entry.sourceText.contains(query, ignoreCase = true) ||
      entry.translatedText.contains(query, ignoreCase = true)

  fun filterLiveCaptionSessions(
    sessions: List<LiveCaptionHistorySession>,
    query: String,
  ): List<LiveCaptionHistorySession> {
    val cleanQuery = query.trim()
    if (cleanQuery.isEmpty()) return sessions
    return sessions.filter { session ->
      session.title.contains(cleanQuery, ignoreCase = true) ||
        session.entries.any { captionEntryMatchesQuery(it, cleanQuery) }
    }
  }

  fun filterLiveCaptionEntries(
    entries: List<LiveCaptionEntry>,
    query: String,
  ): List<LiveCaptionEntry> {
    val cleanQuery = query.trim()
    if (cleanQuery.isEmpty()) return entries
    return entries.filter { captionEntryMatchesQuery(it, cleanQuery) }
  }

  private fun captionEntryMatchesQuery(entry: LiveCaptionEntry, query: String): Boolean =
    entry.sourceText.contains(query, ignoreCase = true) ||
      entry.translatedText.contains(query, ignoreCase = true)

  fun toTranscriptSegments(session: LiveTranslateHistorySession): List<TranscriptSegment> {
    if (session.entries.isEmpty()) return emptyList()
    var cursorMs = 0L
    return session.entries.mapIndexedNotNull { idx, entry ->
      val src = entry.sourceText.trim()
      val tx = entry.translatedText.trim()
      if (src.isEmpty() && tx.isEmpty()) return@mapIndexedNotNull null
      val durMs = estimateCueDurationMs(src.ifEmpty { tx })
      val seg =
        TranscriptSegment(
          id = entry.id,
          index = idx,
          startMs = cursorMs,
          endMs = cursorMs + durMs,
          originalText = src,
          translatedText = tx,
        )
      cursorMs += durMs + 250L
      seg
    }
  }

  fun toTranscriptSegments(session: LiveCaptionHistorySession): List<TranscriptSegment> {
    if (session.entries.isEmpty()) return emptyList()
    val anchorMs =
      session.startTimestampMs.takeIf { it > 0L }
        ?: session.entries.firstOrNull { it.timestampMs > 0L }?.timestampMs
        ?: 0L
    var cursorMs = 0L
    return session.entries.mapIndexedNotNull { idx, entry ->
      val src = entry.sourceText.trim()
      val tx = entry.translatedText.trim()
      if (src.isEmpty() && tx.isEmpty()) return@mapIndexedNotNull null
      val estDuration = estimateCueDurationMs(src.ifEmpty { tx })
      val rawStart =
        if (entry.timestampMs > 0L && anchorMs > 0L && entry.timestampMs >= anchorMs) {
          maxOf(cursorMs, entry.timestampMs - anchorMs)
        } else {
          cursorMs
        }
      val nextEntryStart =
        session.entries.getOrNull(idx + 1)?.timestampMs?.let { nextTs ->
          if (anchorMs > 0L && nextTs > entry.timestampMs) nextTs - anchorMs else null
        }
      val endMs =
        if (nextEntryStart != null && nextEntryStart > rawStart) {
          minOf(rawStart + estDuration, maxOf(rawStart + 800L, nextEntryStart - 100L))
        } else {
          rawStart + estDuration
        }
      cursorMs = endMs + 200L
      TranscriptSegment(
        id = entry.id,
        index = idx,
        startMs = rawStart,
        endMs = endMs,
        originalText = src,
        translatedText = tx,
      )
    }
  }

  fun formatSessionExport(
    segments: List<TranscriptSegment>,
    mode: SrtExportMode,
    format: TranscriptExportFormat,
    baseName: String,
  ): String =
    SrtFormatter.formatTranscript(
      segments = segments,
      mode = mode,
      format = format,
      audioFileName = baseName,
    )

  fun suggestedFileName(baseTitle: String, format: TranscriptExportFormat): String {
    val sanitized =
      baseTitle
        .trim()
        .replace(Regex("[^\\p{L}\\p{N}_-]+"), "_")
        .trim('_')
        .take(48)
        .ifBlank { "transcript" }
    return "$sanitized.${format.extension}"
  }

  suspend fun writeExportToUri(
    context: Context,
    uri: Uri,
    content: String,
  ): Boolean =
    withContext(Dispatchers.IO) {
      runCatching {
        context.contentResolver.openOutputStream(uri)?.use { stream ->
          stream.write(content.toByteArray(Charsets.UTF_8))
          stream.flush()
        } ?: error("Failed to open output stream")
        true
      }.onFailure { err -> Log.w(TAG, "Failed writing live history export to URI", err) }
        .getOrDefault(false)
    }

  suspend fun createShareExportIntent(
    context: Context,
    content: String,
    fileName: String,
    format: TranscriptExportFormat,
  ): Intent? =
    withContext(Dispatchers.IO) {
      if (content.isBlank()) return@withContext null
      runCatching {
        val dir = File(context.cacheDir, "srt_exports").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        Intent(Intent.ACTION_SEND).apply {
          type = format.shareMimeType
          putExtra(Intent.EXTRA_STREAM, uri)
          putExtra(Intent.EXTRA_SUBJECT, fileName)
          clipData = ClipData.newUri(context.contentResolver, fileName, uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
      }.onFailure { err -> Log.w(TAG, "Failed creating live history share intent", err) }
        .getOrNull()
    }

  private fun estimateCueDurationMs(text: String): Long =
    (text.length * DEFAULT_ESTIMATED_MS_PER_CHAR).coerceIn(MIN_ESTIMATED_CUE_MS, MAX_ESTIMATED_CUE_MS)
}
