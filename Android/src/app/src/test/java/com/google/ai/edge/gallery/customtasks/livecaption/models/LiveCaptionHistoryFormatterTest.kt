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

import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class LiveCaptionHistoryFormatterTest {

  @Test
  fun formatSessionStartTimestamp_includesYearMonthDayHourMinuteSecond() {
    val ts = LocalDateTime.of(2026, 12, 27, 1, 15, 42).toInstant(ZoneOffset.UTC).toEpochMilli()

    val formatted =
      LiveCaptionHistoryFormatter.formatSessionStartTimestamp(
        timestampMs = ts,
        zoneId = ZoneOffset.UTC,
      )

    assertEquals("2026-12-27 01:15:42", formatted)
  }

  @Test
  fun formatSessionStartTimestamp_returnsEmptyForNonPositiveTimestamps() {
    assertTrue(LiveCaptionHistoryFormatter.formatSessionStartTimestamp(0L, ZoneOffset.UTC).isEmpty())
    assertTrue(LiveCaptionHistoryFormatter.formatSessionStartTimestamp(-5L, ZoneOffset.UTC).isEmpty())
  }

  @Test
  fun buildSessionTitle_preservesLongFirstTranscriptionForFourLineCards() {
    val longFirstSentence =
      "Welcome back everyone to this hardware benchmark walk-through where we test real-time streaming translation and offline caption rendering."

    val title = LiveCaptionHistoryFormatter.buildSessionTitle("  $longFirstSentence\n  ", "Untitled")

    assertEquals(longFirstSentence, title)
    assertTrue(title.length > 100)
  }

  @Test
  fun buildSessionTitle_usesFallbackWhenBlank() {
    assertEquals("Untitled", LiveCaptionHistoryFormatter.buildSessionTitle("   ", "Untitled"))
  }

  @Test
  fun summaryPromptHelper_formatsTranscriptWithRelativeTimestampsAndFallsBackToTranslation() {
    val entries =
      listOf(
        LiveCaptionEntry(
          id = "1",
          sourceText = "Quarterly metrics exceeded target by 12 percent.",
          timestampMs = 1_000_000L,
        ),
        LiveCaptionEntry(
          id = "2",
          sourceText = "",
          translatedText = "Next step is launching the German beta.",
          timestampMs = 1_065_000L,
        ),
        LiveCaptionEntry(
          id = "3",
          sourceText = "   ",
          translatedText = "",
          timestampMs = 1_090_000L,
        ),
      )

    val formatted =
      LiveCaptionSummaryPromptHelper.formatEntriesAsTranscript(
        entries = entries,
        sessionStartMs = 1_000_000L,
      )
    assertEquals(
      "[00:00] Quarterly metrics exceeded target by 12 percent.\n" +
        "[01:05] Next step is launching the German beta.",
      formatted,
    )

    val prompt = LiveCaptionSummaryPromptHelper.buildSinglePassPrompt(formatted)
    assertTrue(prompt.contains("Key Takeaways"))
    assertTrue(prompt.contains("Quarterly metrics exceeded target by 12 percent."))
  }

  @Test
  fun summaryPromptHelper_splitsLongTranscriptAndDownsamplesBoundedChunks() {
    val longEntries =
      (1..40).map { idx ->
        LiveCaptionEntry(
          id = "e_$idx",
          sourceText =
            "Segment $idx discusses architecture milestones, deployment timeline, and action items.",
          timestampMs = idx * 10_000L,
        )
      }

    val chunks =
      LiveCaptionSummaryPromptHelper.splitTranscriptIntoChunks(
        entries = longEntries,
        sessionStartMs = 0L,
        maxChunkChars = 350,
        maxChunks = 4,
      )

    assertEquals(4, chunks.size)
    assertTrue(chunks.first().contains("Segment 1 "))
    assertTrue(chunks.last().contains("Segment 40 "))

    val mergePrompt =
      LiveCaptionSummaryPromptHelper.buildMergeSummariesPrompt(
        listOf("- Overview A", "- Overview B")
      )
    assertTrue(mergePrompt.contains("Section 1:"))
    assertTrue(mergePrompt.contains("Section 2:"))
  }

  @Test
  fun summaryPromptHelper_sanitizesTurnTokensAndMarkdownFences() {
    val cleaned =
      LiveCaptionSummaryPromptHelper.sanitizeSummaryOutput(
        "```markdown\nOverview: Strong release.\n- Shipped audio mix\n```<end_of_turn>"
      )
    assertEquals("Overview: Strong release.\n- Shipped audio mix", cleaned)
  }
}
