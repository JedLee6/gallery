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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCaptionModelsTest {

  @Test
  fun transcriptTracker_commitsCompletedSentencesAndKeepsLiveTail() {
    val tracker = LiveCaptionTranscriptTracker()

    val u1 = tracker.onCumulativeTranscript("Hello everyone welcome to the stream")
    assertTrue(u1.newlyCommittedSegments.isEmpty())
    assertEquals("Hello everyone welcome to the stream", u1.liveTailText)

    val u2 = tracker.onCumulativeTranscript("Hello everyone welcome to the stream. Today we will")
    assertEquals(listOf("Hello everyone welcome to the stream."), u2.newlyCommittedSegments)
    assertEquals("Today we will", u2.liveTailText)

    val u3 = tracker.onCumulativeTranscript("Hello everyone welcome to the stream. Today we will test Live Caption!")
    assertEquals(listOf("Today we will test Live Caption!"), u3.newlyCommittedSegments)
    assertEquals("", u3.liveTailText)
  }

  @Test
  fun transcriptTracker_breaksLongUnpunctuatedSpeechAtWordBoundaryAndFlushesTail() {
    val tracker = LiveCaptionTranscriptTracker(maxUnpunctuatedChars = 50, minForcedChunkChars = 20)

    val text = "This is a continuous unpunctuated video stream talking about mobile AI models"
    val update = tracker.onCumulativeTranscript(text)

    assertEquals(1, update.newlyCommittedSegments.size)
    assertTrue(update.newlyCommittedSegments[0].length <= text.length)
    assertTrue(update.liveTailText.isNotEmpty())

    val flushed = tracker.flushPendingTail()
    assertEquals(update.liveTailText, flushed)
    assertNull(tracker.flushPendingTail())
  }

  @Test
  fun floatingWindowBoundsCalculator_clampsDragInsideScreen() {
    val start = FloatingWindowBounds(x = 100, y = 200, width = 600, height = 300)

    val movedPastTopLeft =
      FloatingWindowBoundsCalculator.clampMove(
        current = start,
        deltaX = -500,
        deltaY = -500,
        screenWidth = 1080,
        screenHeight = 2400,
        edgeMarginPx = 10,
      )
    assertEquals(10, movedPastTopLeft.x)
    assertEquals(10, movedPastTopLeft.y)

    val movedPastBottomRight =
      FloatingWindowBoundsCalculator.clampMove(
        current = start,
        deltaX = 900,
        deltaY = 2500,
        screenWidth = 1080,
        screenHeight = 2400,
        edgeMarginPx = 10,
      )
    assertEquals(470, movedPastBottomRight.x)
    assertEquals(2090, movedPastBottomRight.y)
  }

  @Test
  fun floatingWindowBoundsCalculator_clampsResizeWithinMinAndMaxLimits() {
    val start = FloatingWindowBounds(x = 100, y = 200, width = 600, height = 300)

    val shrunk =
      FloatingWindowBoundsCalculator.clampResize(
        current = start,
        deltaWidth = -500,
        deltaHeight = -500,
        screenWidth = 1080,
        screenHeight = 2400,
        minWidthPx = 400,
        minHeightPx = 180,
        edgeMarginPx = 8,
      )
    assertEquals(400, shrunk.width)
    assertEquals(180, shrunk.height)

    val expanded =
      FloatingWindowBoundsCalculator.clampResize(
        current = start,
        deltaWidth = 1000,
        deltaHeight = 2000,
        screenWidth = 1080,
        screenHeight = 2000,
        minWidthPx = 400,
        minHeightPx = 180,
        edgeMarginPx = 8,
      )
    assertEquals(972, expanded.width) // 1080 - 100 - 8
    assertEquals(1440, expanded.height) // (2000 * 0.72f).toInt()
  }

  @Test
  fun uiStateAndEntries_trackUtteranceGroupsCleanly() {
    val initialState = LiveCaptionUiState()
    assertEquals(1L, initialState.activeUtteranceGroupId)

    val entry1 = LiveCaptionEntry(id = "e1", sourceText = "Hello.", utteranceGroupId = 1L)
    val entry2 = LiveCaptionEntry(id = "e2", sourceText = "How are you?", utteranceGroupId = 1L)
    val entry3 = LiveCaptionEntry(id = "e3", sourceText = "Next phrase after pause.", utteranceGroupId = 2L)
    assertEquals(1L, entry1.utteranceGroupId)
    assertEquals(1L, entry2.utteranceGroupId)
    assertEquals(2L, entry3.utteranceGroupId)
  }
}
