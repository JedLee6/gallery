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

package com.google.ai.edge.gallery.customtasks.livetranslate.views

import androidx.compose.ui.graphics.Color
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveSpeechEndpointUiPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTranslateScreenLayoutHelperTest {

  @Test
  fun computeHeightSpec_foldsSourceToFourLinesAndGivesMoreSpaceToTranslation() {
    // 22.sp at density 3f -> 66f lineHeightPx -> 4 lines + 2dp = 90.dp
    val spec =
      computeLiveTranslateCardHeightSpec(
        availableViewportHeightDp = 640f,
        sourceLineHeightPx = 66f,
        density = 3f,
      )

    assertEquals(90f, spec.sourceFourLineMaxHeightDp, 0.01f)
    assertEquals(434f, spec.translationMaxHeightDp, 0.01f)
    assertTrue(
      "Translation area should be at least 3x taller than the folded 4-line source area",
      spec.translationMaxHeightDp >= spec.sourceFourLineMaxHeightDp * 3f,
    )
    assertEquals(552f, spec.transcribeMaxHeightDp, 0.01f)
  }

  @Test
  fun computeHeightSpec_respectsMinimumTranslationSpaceOnCompactScreens() {
    val spec =
      computeLiveTranslateCardHeightSpec(
        availableViewportHeightDp = 280f,
        sourceLineHeightPx = 66f,
        density = 3f,
      )

    assertEquals(90f, spec.sourceFourLineMaxHeightDp, 0.01f)
    assertEquals(180f, spec.translationMaxHeightDp, 0.01f)
    assertEquals(220f, spec.transcribeMaxHeightDp, 0.01f)
  }

  @Test
  fun bottomScrollDecision_scrollsImmediatelyWhenNewCardAddedOffscreen() {
    val decision =
      computeLiveTranslateBottomScrollDecision(
        totalItems = 4,
        lastVisibleIndex = 2,
        overhangPx = 0,
        canScrollForward = true,
        autoFollowBottom = true,
      )

    assertTrue(decision.shouldScrollToLastItem)
    assertEquals(0, decision.scrollDeltaPx)
  }

  @Test
  fun bottomScrollDecision_scrollsByExactOverhangWhenLastCardGrowsWithTranslation() {
    val decision =
      computeLiveTranslateBottomScrollDecision(
        totalItems = 3,
        lastVisibleIndex = 2,
        overhangPx = 148,
        canScrollForward = true,
        autoFollowBottom = true,
      )

    assertFalse(decision.shouldScrollToLastItem)
    assertEquals(148, decision.scrollDeltaPx)
  }

  @Test
  fun bottomScrollDecision_doesNothingWhenUserScrolledUpOrListFitsViewport() {
    val userScrolledUp =
      computeLiveTranslateBottomScrollDecision(
        totalItems = 5,
        lastVisibleIndex = 2,
        overhangPx = 120,
        canScrollForward = true,
        autoFollowBottom = false,
      )
    assertFalse(userScrolledUp.shouldScrollToLastItem)
    assertEquals(0, userScrolledUp.scrollDeltaPx)

    val fitsViewport =
      computeLiveTranslateBottomScrollDecision(
        totalItems = 2,
        lastVisibleIndex = 1,
        overhangPx = 0,
        canScrollForward = false,
        autoFollowBottom = true,
      )
    assertFalse(fitsViewport.shouldScrollToLastItem)
    assertEquals(0, fitsViewport.scrollDeltaPx)
  }

  @Test
  fun buildAnnotatedTexts_preserveSourceInterimAndTranslationPlaceholder() {
    val source =
      buildLiveTranslateSourceAnnotatedText(
        finishedSourceText = "Ich möchte heute",
        interimSourceText = "eine Fahrkarte kaufen",
        endpointPhase = LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN,
        remainingMs = 900L,
        waitingLabel = "Listening…",
        finishedTextColor = Color(0xFFD8DEE9),
      )
    assertTrue(source.text.startsWith("Ich möchte heute eine Fahrkarte kaufen"))
    assertTrue(source.text.contains("(0.9s)"))

    val translation =
      buildLiveTranslateTranslationAnnotatedText(
        combinedTranslation = "I would like to buy",
        showTranslationLoading = true,
        translatingPlaceholder = "Translating…",
      )
    assertTrue(translation.text.startsWith("I would like to buy"))
  }

  @Test
  fun bottomScrollDecision_neverInterruptsActiveUserScrollOrTouch() {
    val activeDrag =
      computeLiveTranslateBottomScrollDecision(
        totalItems = 4,
        lastVisibleIndex = 3,
        overhangPx = 42,
        canScrollForward = true,
        autoFollowBottom = true,
        isUserInteracting = true,
      )
    assertFalse(activeDrag.shouldScrollToLastItem)
    assertEquals(0, activeDrag.scrollDeltaPx)
  }

  @Test
  fun scrollFollowTracker_allowsScrollingUpToHistoryAndStaysUnpinnedUntilReturningToBottom() {
    val notifications = mutableListOf<Boolean>()
    val tracker = LiveTranslateScrollFollowTracker(onAutoFollowChanged = { notifications += it })
    assertTrue(tracker.autoFollowBottom)

    // User touches the screen at the bottom (canScrollBackward=true, canScrollForward=false)
    // and starts dragging down to scroll UP into historical cards.
    tracker.onPointerPressedChanged(true)
    assertTrue(tracker.isPointerDown)

    // First upward pixel: must synchronously unpin BEFORE LazyColumn moves forward or races.
    tracker.onUserPreScroll(deltaY = 2.5f, canScrollBackward = true, canScrollForward = false)
    assertFalse(tracker.autoFollowBottom)
    assertEquals(listOf(false), notifications)

    // Finger lifts while fling settles up in history cards (canScrollForward=true).
    tracker.onPointerPressedChanged(false)
    tracker.onScrollSettled(isUserScrolling = false, canScrollForward = true)
    assertFalse(tracker.autoFollowBottom)

    // Partial downward drag still leaving cards below: stays unpinned.
    tracker.onUserPreScroll(deltaY = -20f, canScrollBackward = true, canScrollForward = true)
    assertFalse(tracker.autoFollowBottom)

    // Downward scroll reaches very bottom (canScrollForward=false): repins cleanly.
    tracker.onUserPreScroll(deltaY = -10f, canScrollBackward = true, canScrollForward = false)
    assertTrue(tracker.autoFollowBottom)

    // Scrolling up again and tapping Jump-to-Bottom FAB repins immediately.
    tracker.onPointerPressedChanged(true)
    tracker.onUserPreScroll(deltaY = 8f, canScrollBackward = true, canScrollForward = false)
    assertFalse(tracker.autoFollowBottom)
    tracker.onJumpToBottomClicked()
    assertTrue(tracker.autoFollowBottom)
  }
}
