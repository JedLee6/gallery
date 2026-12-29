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

package com.google.ai.edge.gallery.ui.common.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPlaybackPanelTest {

  @Test
  fun computeAmplitudeThumbX_zeroOrNarrowWidth_doesNotThrowEmptyRange() {
    // Regression test for Xiaomi/Android crash:
    // IllegalArgumentException: Cannot coerce value to an empty range: maximum -10.5 is less than minimum 10.5.
    assertEquals(0f, computeAmplitudeThumbX(widthPx = 0f, progress = 0f, marginPx = 10.5f), 1e-4f)
    assertEquals(0f, computeAmplitudeThumbX(widthPx = 0f, progress = 0.5f, marginPx = 10.5f), 1e-4f)
    assertEquals(5f, computeAmplitudeThumbX(widthPx = 10f, progress = 0f, marginPx = 10.5f), 1e-4f)
    assertEquals(10.5f, computeAmplitudeThumbX(widthPx = 21f, progress = 0.8f, marginPx = 10.5f), 1e-4f)
  }

  @Test
  fun computeAmplitudeThumbX_normalWidth_clampsInsideMarginsAndHandlesNonFinite() {
    assertEquals(10.5f, computeAmplitudeThumbX(widthPx = 472f, progress = 0f, marginPx = 10.5f), 1e-4f)
    assertEquals(236f, computeAmplitudeThumbX(widthPx = 472f, progress = 0.5f, marginPx = 10.5f), 1e-4f)
    assertEquals(461.5f, computeAmplitudeThumbX(widthPx = 472f, progress = 1f, marginPx = 10.5f), 1e-4f)
    assertEquals(10.5f, computeAmplitudeThumbX(widthPx = 472f, progress = -0.5f, marginPx = 10.5f), 1e-4f)
    assertEquals(461.5f, computeAmplitudeThumbX(widthPx = 472f, progress = 1.5f, marginPx = 10.5f), 1e-4f)
    assertEquals(10.5f, computeAmplitudeThumbX(widthPx = 472f, progress = Float.NaN, marginPx = 10.5f), 1e-4f)
    assertEquals(10.5f, computeAmplitudeThumbX(widthPx = 472f, progress = Float.POSITIVE_INFINITY, marginPx = 10.5f), 1e-4f)
  }

  @Test
  fun computeAmplitudeBarGeometry_handlesNormalNarrowAndZeroWidths() {
    val normal = computeAmplitudeBarGeometry(widthPx = 472f, barCount = 32, preferredSpacePx = 5.25f)
    assertTrue(normal.barWidthPx >= 1f)
    assertEquals(5.25f, normal.barSpacePx, 1e-4f)

    val narrow = computeAmplitudeBarGeometry(widthPx = 40f, barCount = 48, preferredSpacePx = 5.25f)
    assertTrue(narrow.barWidthPx > 0f)
    assertTrue(narrow.barSpacePx >= 0f)

    val zero = computeAmplitudeBarGeometry(widthPx = 0f, barCount = 16, preferredSpacePx = 5.25f)
    assertEquals(0f, zero.barWidthPx, 1e-4f)
    assertEquals(0f, zero.barSpacePx, 1e-4f)
  }

  @Test
  fun computeAudioPlaybackGraphWidthPx_handlesBoundedAndUnboundedContainers() {
    // Bounded full-width container with plenty of space caps at preferred width.
    assertEquals(
      472,
      computeAudioPlaybackGraphWidthPx(
        maxContainerWidthPx = 995,
        hasBoundedWidth = true,
        playButtonWidthPx = 126,
        timeTextWidthPx = 210,
        preferredGraphWidthPx = 472,
      ),
    )
    // Bounded narrow container shrinks cleanly without going negative.
    assertEquals(
      140,
      computeAudioPlaybackGraphWidthPx(
        maxContainerWidthPx = 476,
        hasBoundedWidth = true,
        playButtonWidthPx = 126,
        timeTextWidthPx = 210,
        preferredGraphWidthPx = 472,
      ),
    )
    assertEquals(
      0,
      computeAudioPlaybackGraphWidthPx(
        maxContainerWidthPx = 200,
        hasBoundedWidth = true,
        playButtonWidthPx = 126,
        timeTextWidthPx = 210,
        preferredGraphWidthPx = 472,
      ),
    )
    // Unbounded container (e.g. LazyRow audio attachment strip) preserves preferred width.
    assertEquals(
      472,
      computeAudioPlaybackGraphWidthPx(
        maxContainerWidthPx = Int.MAX_VALUE,
        hasBoundedWidth = false,
        playButtonWidthPx = 126,
        timeTextWidthPx = 210,
        preferredGraphWidthPx = 472,
      ),
    )
  }
}
