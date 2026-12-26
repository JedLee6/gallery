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

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveChatScreenShareModelsTest {

  @Test
  fun resolveVisionAttachmentSource_prefersScreenShareAndRespectsModelSupport() {
    assertEquals(
      LiveChatVisionAttachmentSource.NONE,
      LiveChatScreenShareHelper.resolveVisionAttachmentSource(
        isCameraEnabled = true,
        isScreenShareEnabled = true,
        modelSupportsImage = false,
      ),
    )
    assertEquals(
      LiveChatVisionAttachmentSource.SCREEN_SHARE,
      LiveChatScreenShareHelper.resolveVisionAttachmentSource(
        isCameraEnabled = true,
        isScreenShareEnabled = true,
        modelSupportsImage = true,
      ),
    )
    assertEquals(
      LiveChatVisionAttachmentSource.CAMERA,
      LiveChatScreenShareHelper.resolveVisionAttachmentSource(
        isCameraEnabled = true,
        isScreenShareEnabled = false,
        modelSupportsImage = true,
      ),
    )
    assertEquals(
      LiveChatVisionAttachmentSource.NONE,
      LiveChatScreenShareHelper.resolveVisionAttachmentSource(
        isCameraEnabled = false,
        isScreenShareEnabled = false,
        modelSupportsImage = true,
      ),
    )
  }

  @Test
  fun computeCaptureDimensions_preservesAspectRatioAndEvenBounds() {
    val portrait =
      LiveChatScreenShareHelper.computeCaptureDimensions(
        displayWidth = 1440,
        displayHeight = 3200,
        maxLongestSide = 1024,
      )
    assertEquals(1024, portrait.height)
    assertEquals(460, portrait.width)
    assertEquals(0, portrait.width % 2)
    assertEquals(0, portrait.height % 2)

    val landscape =
      LiveChatScreenShareHelper.computeCaptureDimensions(
        displayWidth = 2401,
        displayHeight = 1081,
        maxLongestSide = 1024,
      )
    assertEquals(1024, landscape.width)
    assertEquals(460, landscape.height)
    assertEquals(0, landscape.width % 2)
    assertEquals(0, landscape.height % 2)

    val smallOdd =
      LiveChatScreenShareHelper.computeCaptureDimensions(
        displayWidth = 721,
        displayHeight = 901,
        maxLongestSide = 1024,
      )
    assertEquals(720, smallOdd.width)
    assertEquals(900, smallOdd.height)
  }

  @Test
  fun computeScaledDimensionsPreservingAspect_retainsFullScreenGeometry() {
    val scaledPortrait =
      LiveChatScreenShareHelper.computeScaledDimensionsPreservingAspect(
        width = 1080,
        height = 2400,
        maxLongestSide = 896,
      )
    assertEquals(403, scaledPortrait.width)
    assertEquals(896, scaledPortrait.height)

    val alreadySmall =
      LiveChatScreenShareHelper.computeScaledDimensionsPreservingAspect(
        width = 400,
        height = 600,
        maxLongestSide = 896,
      )
    assertEquals(400, alreadySmall.width)
    assertEquals(600, alreadySmall.height)
  }

  @Test
  fun computeScaledDimensionsPreservingAspect_capsTranscriptAttachmentAt200DpLikeAiChat() {
    val landscapeCamera =
      LiveChatScreenShareHelper.computeScaledDimensionsPreservingAspect(
        width = 640,
        height = 480,
        maxLongestSide = 200,
      )
    assertEquals(200, landscapeCamera.width)
    assertEquals(150, landscapeCamera.height)

    val portraitCamera =
      LiveChatScreenShareHelper.computeScaledDimensionsPreservingAspect(
        width = 480,
        height = 640,
        maxLongestSide = 200,
      )
    assertEquals(150, portraitCamera.width)
    assertEquals(200, portraitCamera.height)
  }
}
