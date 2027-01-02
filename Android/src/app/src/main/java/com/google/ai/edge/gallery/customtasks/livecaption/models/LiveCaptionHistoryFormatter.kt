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

/**
 * Pure-Kotlin prompt formatting, multi-chunk splitting, and output cleanup for One-Tap AI Session
 * Summaries inside Live Caption History.
 */
internal object LiveCaptionSummaryPromptHelper {
  const val SYSTEM_INSTRUCTION =
    "You are an accurate meeting and lecture note-taking assistant. Summarize transcripts faithfully using only information explicitly present in the transcript."

  const val DEFAULT_MAX_CHUNK_CHARS = 5500
  const val MAX_CHUNKS = 4

  private val END_OF_TURN_REGEX = Regex("""<end_of_turn>|</s>|<\|eot_id\|>""")

  /** Formats session entries into timestamped lines suitable for summarization. */
  fun formatEntriesAsTranscript(
    entries: List<LiveCaptionEntry>,
    sessionStartMs: Long = 0L,
  ): String {
    if (entries.isEmpty()) return ""
    val lines = mutableListOf<String>()
    for (entry in entries) {
      val text =
        entry.sourceText.trim().ifEmpty { entry.translatedText.trim() }.replace(WHITESPACE_RUN_REGEX, " ")
      if (text.isEmpty()) continue
      val relMs =
        if (sessionStartMs > 0L && entry.timestampMs >= sessionStartMs) {
          entry.timestampMs - sessionStartMs
        } else {
          0L
        }
      val totalSec = relMs / 1000L
      val mm = totalSec / 60L
      val ss = totalSec % 60L
      lines.add(String.format(Locale.US, "[%02d:%02d] %s", mm, ss, text))
    }
    return lines.joinToString("\n")
  }

  /**
   * Splits a formatted transcript into bounded character chunks (`<= maxChunkChars`) so long
   * lectures or meetings stay within on-device LLM context limits.
   */
  fun splitTranscriptIntoChunks(
    entries: List<LiveCaptionEntry>,
    sessionStartMs: Long = 0L,
    maxChunkChars: Int = DEFAULT_MAX_CHUNK_CHARS,
    maxChunks: Int = MAX_CHUNKS,
  ): List<String> {
    val full = formatEntriesAsTranscript(entries, sessionStartMs)
    if (full.isEmpty()) return emptyList()
    if (full.length <= maxChunkChars) return listOf(full)

    val safeMaxChars = maxChunkChars.coerceAtLeast(300)
    val lines = full.lines()
    val chunks = mutableListOf<String>()
    val current = StringBuilder()

    for (line in lines) {
      if (line.length > safeMaxChars) {
        if (current.isNotEmpty()) {
          chunks.add(current.toString())
          current.clear()
        }
        var offset = 0
        while (offset < line.length) {
          val end = (offset + safeMaxChars).coerceAtMost(line.length)
          chunks.add(line.substring(offset, end))
          offset = end
        }
        continue
      }
      val separatorLen = if (current.isEmpty()) 0 else 1
      if (current.length + separatorLen + line.length > safeMaxChars && current.isNotEmpty()) {
        chunks.add(current.toString())
        current.clear()
      }
      if (current.isNotEmpty()) current.append('\n')
      current.append(line)
    }
    if (current.isNotEmpty()) {
      chunks.add(current.toString())
    }

    if (chunks.size <= maxChunks) return chunks
    // Downsample evenly across beginning, middle, and ending if session is extraordinarily long.
    val selected = LinkedHashSet<Int>()
    selected.add(0)
    for (slot in 1 until maxChunks - 1) {
      val idx = (slot * (chunks.size - 1)) / (maxChunks - 1)
      selected.add(idx)
    }
    selected.add(chunks.size - 1)
    return selected.sorted().map { chunks[it] }
  }

  /** Builds the summarization prompt for either a full transcript or one chunk. */
  fun buildSinglePassPrompt(transcriptChunk: String): String =
    buildString {
      append("Summarize the following captured audio transcript concisely in the primary language of the transcript.\n")
      append("Include:\n")
      append("- Overview (1-2 sentences)\n")
      append("- Key Takeaways (3-6 bullet points using '- ')\n")
      append("- Action Items or Decisions (only if mentioned)\n\n")
      append("Transcript:\n")
      append(transcriptChunk.trim())
    }

  /** Builds the merge prompt combining section summaries into a single cohesive session summary. */
  fun buildMergeSummariesPrompt(chunkSummaries: List<String>): String =
    buildString {
      append("Combine these partial section summaries from a single session into one clean, non-redundant summary in the same language.\n")
      append("Include a brief 1-2 sentence overview followed by concise bullet points ('- ') for key takeaways and any action items.\n\n")
      chunkSummaries.forEachIndexed { index, summary ->
        append("Section ${index + 1}:\n")
        append(summary.trim())
        append("\n\n")
      }
    }.trim()

  /** Cleans special tokens and stray wrapper fences from generated summary text. */
  fun sanitizeSummaryOutput(rawOutput: String): String {
    var text = rawOutput.replace(END_OF_TURN_REGEX, "").trim()
    if (text.startsWith("```") && text.endsWith("```") && text.length > 6) {
      text = text.removePrefix("```").substringAfter('\n', text).removeSuffix("```").trim()
    }
    return text.trim()
  }
}
