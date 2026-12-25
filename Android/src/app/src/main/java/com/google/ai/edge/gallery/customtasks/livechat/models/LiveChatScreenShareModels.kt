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

import kotlin.math.roundToInt

/** Active visual attachment source for multimodal Live Chat turns. */
enum class LiveChatVisionAttachmentSource {
  NONE,
  CAMERA,
  SCREEN_SHARE,
}

/** Width and height in pixels computed for VirtualDisplay screen capture or model input. */
data class LiveChatScreenCaptureDimensions(val width: Int, val height: Int)

/** Snapshot mirrored to the Live Chat floating overlay pill & ongoing notification. */
data class LiveChatScreenShareOverlayUiModel(
  val isActive: Boolean = false,
  val isAppInForeground: Boolean = true,
  val hasOverlayPermission: Boolean = false,
  val phase: LiveChatPhase = LiveChatPhase.READY,
  val isLiveSessionActive: Boolean = false,
  val isSpeakingTts: Boolean = false,
  val isRunningInference: Boolean = false,
  val audioLevel: Float = 0f,
  val lastCapturedAtMs: Long = 0L,
)

/**
 * Pure screen-capture geometry and visual-source selection helpers for Live Chat Screen Share.
 */
object LiveChatScreenShareHelper {
  const val DEFAULT_VIRTUAL_DISPLAY_MAX_DIMENSION = 1024
  const val DEFAULT_MODEL_SCREEN_MAX_DIMENSION = 896
  const val DEFAULT_TURN_THUMBNAIL_MAX_DIMENSION = 360

  /**
   * Resolves which visual source is currently active for Live Chat turns. Screen Share takes
   * precedence when enabled, and vision is disabled altogether for non-vision models.
   */
  fun resolveVisionAttachmentSource(
    isCameraEnabled: Boolean,
    isScreenShareEnabled: Boolean,
    modelSupportsImage: Boolean,
  ): LiveChatVisionAttachmentSource {
    if (!modelSupportsImage) return LiveChatVisionAttachmentSource.NONE
    return when {
      isScreenShareEnabled -> LiveChatVisionAttachmentSource.SCREEN_SHARE
      isCameraEnabled -> LiveChatVisionAttachmentSource.CAMERA
      else -> LiveChatVisionAttachmentSource.NONE
    }
  }

  /**
   * Computes aspect-ratio-preserving even-aligned [LiveChatScreenCaptureDimensions] for Android's
   * VirtualDisplay + ImageReader so full portrait or landscape screenshots fit cleanly in RAM.
   */
  fun computeCaptureDimensions(
    displayWidth: Int,
    displayHeight: Int,
    maxLongestSide: Int = DEFAULT_VIRTUAL_DISPLAY_MAX_DIMENSION,
  ): LiveChatScreenCaptureDimensions {
    val safeW = displayWidth.coerceAtLeast(2)
    val safeH = displayHeight.coerceAtLeast(2)
    val clampedMax = maxLongestSide.coerceAtLeast(2)
    val longest = maxOf(safeW, safeH)
    if (longest <= clampedMax) {
      return LiveChatScreenCaptureDimensions(width = makeEven(safeW), height = makeEven(safeH))
    }
    val scale = clampedMax.toFloat() / longest.toFloat()
    val scaledW = makeEven((safeW * scale).roundToInt().coerceAtLeast(2))
    val scaledH = makeEven((safeH * scale).roundToInt().coerceAtLeast(2))
    return LiveChatScreenCaptureDimensions(width = scaledW, height = scaledH)
  }

  /**
   * Computes aspect-ratio-preserving target dimensions for model inference or UI thumbnails
   * without cropping away top/bottom UI chrome of phone screenshots.
   */
  fun computeScaledDimensionsPreservingAspect(
    width: Int,
    height: Int,
    maxLongestSide: Int = DEFAULT_MODEL_SCREEN_MAX_DIMENSION,
  ): LiveChatScreenCaptureDimensions {
    val safeW = width.coerceAtLeast(1)
    val safeH = height.coerceAtLeast(1)
    val clampedMax = maxLongestSide.coerceAtLeast(1)
    val longest = maxOf(safeW, safeH)
    if (longest <= clampedMax) {
      return LiveChatScreenCaptureDimensions(width = safeW, height = safeH)
    }
    val scale = clampedMax.toFloat() / longest.toFloat()
    return LiveChatScreenCaptureDimensions(
      width = (safeW * scale).roundToInt().coerceAtLeast(1),
      height = (safeH * scale).roundToInt().coerceAtLeast(1),
    )
  }

  private fun makeEven(value: Int): Int {
    val positive = value.coerceAtLeast(2)
    return if (positive % 2 == 0) positive else (positive - 1).coerceAtLeast(2)
  }
}
