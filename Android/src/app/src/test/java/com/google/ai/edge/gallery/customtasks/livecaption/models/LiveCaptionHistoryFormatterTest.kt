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
}
