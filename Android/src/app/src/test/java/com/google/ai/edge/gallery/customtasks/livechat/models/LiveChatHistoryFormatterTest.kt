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

import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class LiveChatHistoryFormatterTest {

  @Test
  fun formatStartTimestamp_includesYearMonthDayHourMinuteSecond() {
    val instant = LocalDateTime.of(2026, 12, 26, 20, 15, 42).toInstant(ZoneOffset.UTC)

    val formatted =
      LiveChatHistoryFormatter.formatStartTimestamp(
        timestampMs = instant.toEpochMilli(),
        zoneId = ZoneOffset.UTC,
      )

    assertEquals("2026-12-26 20:15:42", formatted)
  }

  @Test
  fun formatStartTimestamp_returnsEmptyWhenUnset() {
    assertTrue(LiveChatHistoryFormatter.formatStartTimestamp(0L, ZoneOffset.UTC).isEmpty())
    assertTrue(LiveChatHistoryFormatter.formatStartTimestamp(-100L, ZoneOffset.UTC).isEmpty())
  }

  @Test
  fun extractSessionTitle_preservesFullLongFirstUserMessagePastSixtyChars() {
    val longPrompt =
      "Hello assistant, please analyze the photo I just took and explain the German street sign and parking rules in detail for me."
    val turns =
      listOf(
        LiveChatTurn(id = "greet", isUser = false, text = "Hi there, ready when you are."),
        LiveChatTurn(id = "u1", isUser = true, text = "  $longPrompt  "),
        LiveChatTurn(id = "a1", isUser = false, text = "Sure, here is the breakdown."),
      )

    val title = LiveChatHistoryFormatter.extractSessionTitle(turns, fallbackTitle = "Live conversation")

    assertEquals(longPrompt, title)
    assertTrue(title.length > 100)
  }

  @Test
  fun extractSessionTitle_fallsBackWhenTurnsEmpty() {
    val title = LiveChatHistoryFormatter.extractSessionTitle(emptyList(), fallbackTitle = "Untitled")

    assertEquals("Untitled", title)
  }

  @Test
  fun visionSourceTag_roundTripsAllValuesSafely() {
    assertEquals(
      LiveChatVisionAttachmentSource.CAMERA,
      LiveChatHistoryFormatter.decodeVisionSourceTag(
        LiveChatHistoryFormatter.encodeVisionSourceTag(LiveChatVisionAttachmentSource.CAMERA)
      ),
    )
    assertEquals(
      LiveChatVisionAttachmentSource.SCREEN_SHARE,
      LiveChatHistoryFormatter.decodeVisionSourceTag(
        LiveChatHistoryFormatter.encodeVisionSourceTag(LiveChatVisionAttachmentSource.SCREEN_SHARE)
      ),
    )
    assertEquals(
      LiveChatVisionAttachmentSource.NONE,
      LiveChatHistoryFormatter.decodeVisionSourceTag(
        LiveChatHistoryFormatter.encodeVisionSourceTag(LiveChatVisionAttachmentSource.NONE)
      ),
    )
    assertEquals(
      LiveChatVisionAttachmentSource.NONE,
      LiveChatHistoryFormatter.decodeVisionSourceTag("UNKNOWN_VALUE"),
    )
  }
}
