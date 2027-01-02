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

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.google.ai.edge.gallery.services.tts.TtsWordTimestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveChatSpokenHighlightMatcherTest {

  @Test
  fun findActiveWordIndexForFrame_appliesLeadFramesAndMonotonicHighWater() {
    val timestamps =
      listOf(
        TtsWordTimestamp("Bonjour", startFrame = 0L, endFrame = 4800L),
        TtsWordTimestamp("les", startFrame = 4800L, endFrame = 8400L),
        TtsWordTimestamp("amis", startFrame = 8400L, endFrame = 15000L),
      )

    val (idx0, hw0) = LiveChatSpokenHighlightMatcher.findActiveWordIndexForFrame(timestamps, 0L)
    assertEquals(0, idx0)
    assertEquals(0, hw0)

    // 4800 - 1680 (lead frames) = 3120 -> already advances to word 1 ("les").
    val (idx1, hw1) =
      LiveChatSpokenHighlightMatcher.findActiveWordIndexForFrame(timestamps, 3200L, hw0)
    assertEquals(1, idx1)
    assertEquals(1, hw1)

    // Frame regression never moves backward below high-water index.
    val (regressedIdx, hwAfterRegress) =
      LiveChatSpokenHighlightMatcher.findActiveWordIndexForFrame(timestamps, 100L, hw1)
    assertEquals(1, regressedIdx)
    assertEquals(1, hwAfterRegress)

    val (idx2, _) =
      LiveChatSpokenHighlightMatcher.findActiveWordIndexForFrame(timestamps, 9000L, hwAfterRegress)
    assertEquals(2, idx2)
  }

  @Test
  fun resolveSpokenHighlightRanges_matchesWordIndexAndRespectsOffsetHintForRepeats() {
    val displayText = "Yes! In French you could say: Bonjour, Peter. Yes!"
    val firstSpan =
      LiveChatSpokenHighlightMatcher.resolveSpokenHighlightRanges(
        displayText = displayText,
        activeSpokenText = "Yes!",
        activeWordIndex = 0,
        searchStartHint = 0,
      )
    assertNotNull(firstSpan)
    assertEquals("Yes!", displayText.substring(firstSpan!!.sentenceRange))
    assertEquals("Yes!", displayText.substring(firstSpan.wordRange!!))
    assertEquals(0, firstSpan.sentenceRange.first)

    val secondSpan =
      LiveChatSpokenHighlightMatcher.resolveSpokenHighlightRanges(
        displayText = displayText,
        activeSpokenText = "Yes!",
        activeWordIndex = 0,
        searchStartHint = 20,
      )
    assertNotNull(secondSpan)
    assertEquals("Yes!", displayText.substring(secondSpan!!.sentenceRange))
    assertTrue(secondSpan.sentenceRange.first > 20)
  }

  @Test
  fun resolveSpokenHighlightRanges_handlesMarkdownAndEmojisWhenMappingBackToDisplay() {
    val displayText = "You would say:\n**Bonjour**, je m'appelle *Peter*! \uD83D\uDE0A"
    val spokenText = "Bonjour, je m'appelle Peter!"

    val span =
      LiveChatSpokenHighlightMatcher.resolveSpokenHighlightRanges(
        displayText = displayText,
        activeSpokenText = spokenText,
        activeWordIndex = 0,
      )
    assertNotNull(span)
    assertEquals("Bonjour", displayText.substring(span!!.wordRange!!))

    val secondWordSpan =
      LiveChatSpokenHighlightMatcher.resolveSpokenHighlightRanges(
        displayText = displayText,
        activeSpokenText = spokenText,
        activeWordIndex = 2,
      )
    assertNotNull(secondWordSpan)
    assertEquals("m'appelle", displayText.substring(secondWordSpan!!.wordRange!!))
  }

  @Test
  fun resolveSpokenHighlightRanges_projectsDirectPlaybackOnRangeStartSpan() {
    val displayText = "And in German: **Guten Morgen**, mein Freund!"
    val spokenText = "Guten Morgen, mein Freund!"
    val onRangeMorgen = spokenText.indexOf("Morgen") until (spokenText.indexOf("Morgen") + 6)

    val span =
      LiveChatSpokenHighlightMatcher.resolveSpokenHighlightRanges(
        displayText = displayText,
        activeSpokenText = spokenText,
        activeWordCharRange = onRangeMorgen,
      )
    assertNotNull(span)
    assertEquals("Morgen", displayText.substring(span!!.wordRange!!))
  }

  @Test
  fun resolveSpokenHighlightRanges_fallsBackToSentenceOnlyWhenWordUnavailable() {
    val displayText = "First sentence here. Second sentence follows."
    val span =
      LiveChatSpokenHighlightMatcher.resolveSpokenHighlightRanges(
        displayText = displayText,
        activeSpokenText = "Second sentence follows.",
        activeWordIndex = null,
        activeWordCharRange = null,
      )
    assertNotNull(span)
    assertEquals("Second sentence follows.", displayText.substring(span!!.sentenceRange))
    assertNull(span.wordRange)

    val annotated =
      LiveChatSpokenHighlightMatcher.buildHighlightedText(
        displayText = displayText,
        activeSpokenText = "Second sentence follows.",
        activeWordIndex = null,
        activeWordCharRange = null,
        searchStartHint = 0,
        sentenceHighlightBg = Color.Cyan,
        sentenceFallbackBg = Color.Blue,
        wordHighlightBg = Color.Magenta,
        wordHighlightColor = Color.White,
      )
    assertEquals(displayText, annotated.text)
    assertEquals(1, annotated.spanStyles.size)
    assertEquals(FontWeight.Bold, annotated.spanStyles[0].item.fontWeight)
    assertEquals(Color.Blue, annotated.spanStyles[0].item.background)
  }

  @Test
  fun resolveSpokenHighlightRanges_handlesCjkTokenization() {
    val displayText = "日本語では「こんにちは、世界」と言います。"
    val spokenText = "こんにちは、世界"
    val span =
      LiveChatSpokenHighlightMatcher.resolveSpokenHighlightRanges(
        displayText = displayText,
        activeSpokenText = spokenText,
        activeWordIndex = 2,
      )
    assertNotNull(span)
    assertNotNull(span!!.wordRange)
    assertEquals("に", displayText.substring(span.wordRange!!))
  }

  @Test
  fun computeHighlightScrollDeltaPx_scrollsDownWhenLineBelowViewportAndLeavesRoomBelow() {
    // Viewport [100f .. 900f] (height = 800f), target top at 100 + 800*0.30 = 340f.
    // Highlighted line at [910f .. 960f] is below visible bottom -> scrolls down by 910 - 340 = 570f.
    val scrollDownDelta =
      LiveChatSpokenHighlightMatcher.computeHighlightScrollDeltaPx(
        lineTopY = 910f,
        lineBottomY = 960f,
        viewportTopY = 100f,
        viewportBottomY = 900f,
        bottomMarginPx = 16f,
        topMarginPx = 8f,
        targetTopFraction = 0.30f,
      )
    assertEquals(570f, scrollDownDelta, 0.01f)

    // Line clipped within bottomMarginPx also triggers smooth scroll down.
    val clippedBottomDelta =
      LiveChatSpokenHighlightMatcher.computeHighlightScrollDeltaPx(
        lineTopY = 850f,
        lineBottomY = 895f,
        viewportTopY = 100f,
        viewportBottomY = 900f,
        bottomMarginPx = 16f,
        topMarginPx = 8f,
        targetTopFraction = 0.30f,
      )
    assertEquals(510f, clippedBottomDelta, 0.01f)

    // Already comfortably visible line requires no scroll.
    val visibleDelta =
      LiveChatSpokenHighlightMatcher.computeHighlightScrollDeltaPx(
        lineTopY = 340f,
        lineBottomY = 390f,
        viewportTopY = 100f,
        viewportBottomY = 900f,
        bottomMarginPx = 16f,
        topMarginPx = 8f,
        targetTopFraction = 0.30f,
      )
    assertEquals(0f, visibleDelta, 0.01f)

    // Highlighted line scrolled above top edge scrolls cleanly back into view.
    val scrollUpDelta =
      LiveChatSpokenHighlightMatcher.computeHighlightScrollDeltaPx(
        lineTopY = 60f,
        lineBottomY = 110f,
        viewportTopY = 100f,
        viewportBottomY = 900f,
        bottomMarginPx = 16f,
        topMarginPx = 8f,
        targetTopFraction = 0.30f,
      )
    assertEquals(-48f, scrollUpDelta, 0.01f)
  }

  @Test
  fun resolveSafeLineIndex_clampsOutOfBoundsLineAndHandlesEmptyLayout() {
    assertNull(
      LiveChatSpokenHighlightMatcher.resolveSafeLineIndex(
        textLength = 0,
        lineCount = 2,
        targetOffset = 0,
      ) { 0 }
    )
    assertNull(
      LiveChatSpokenHighlightMatcher.resolveSafeLineIndex(
        textLength = 10,
        lineCount = 0,
        targetOffset = 5,
      ) { 0 }
    )
    // Out-of-bounds line index (e.g. stale lineIndex=2 when layout only has [0, 2)) clamps cleanly.
    val clamped =
      LiveChatSpokenHighlightMatcher.resolveSafeLineIndex(
        textLength = 20,
        lineCount = 2,
        targetOffset = 25,
      ) { 2 }
    assertEquals(1, clamped)
  }

  @Test
  fun computeHighlightScrollDeltaPx_capsDeltaSoMultilineSpanStartStaysVisible() {
    // Viewport [100f .. 900f], topMargin = 8 -> visibleTopLimit = 108f.
    // A tall multi-line sentence starts at lineTopY = 180f (just below top) and wraps down to
    // lineBottomY = 960f (> 884f). Must reveal without pushing start above 108f (max 72f).
    val delta =
      LiveChatSpokenHighlightMatcher.computeHighlightScrollDeltaPx(
        lineTopY = 180f,
        lineBottomY = 960f,
        viewportTopY = 100f,
        viewportBottomY = 900f,
        bottomMarginPx = 16f,
        topMarginPx = 8f,
        targetTopFraction = 0.30f,
      )
    assertEquals(72f, delta, 0.01f)
  }
}
