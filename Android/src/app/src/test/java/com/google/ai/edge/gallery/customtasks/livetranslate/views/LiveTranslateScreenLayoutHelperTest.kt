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
}
