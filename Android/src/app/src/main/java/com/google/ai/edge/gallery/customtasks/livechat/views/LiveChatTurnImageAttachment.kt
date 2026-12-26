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

package com.google.ai.edge.gallery.customtasks.livechat.views

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatScreenShareHelper
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVisionAttachmentSource
import com.google.ai.edge.gallery.ui.common.chat.MessageBubbleShape

/**
 * Displays a turn's attached camera/screen image above its message bubble with AI Chat styling and
 * click-to-review affordance.
 */
@Composable
internal fun LiveChatTurnImageAttachment(
  bitmap: Bitmap,
  isUser: Boolean,
  visionSource: LiveChatVisionAttachmentSource,
  onClick: (Bitmap) -> Unit,
) {
  if (bitmap.isRecycled) return
  val attachmentContentDescription =
    when (visionSource) {
      LiveChatVisionAttachmentSource.SCREEN_SHARE ->
        stringResource(R.string.livechat_screen_share_attachment_label)
      LiveChatVisionAttachmentSource.CAMERA ->
        stringResource(R.string.livechat_camera_attachment_label)
      LiveChatVisionAttachmentSource.NONE -> stringResource(R.string.cd_user_image)
    }
  val imageShape =
    MessageBubbleShape(
      radius = dimensionResource(R.dimen.chat_bubble_corner_radius),
      hardCornerAtLeftOrRight = !isUser,
    )
  val displayDims =
    remember(bitmap) {
      LiveChatScreenShareHelper.computeScaledDimensionsPreservingAspect(
        width = bitmap.width,
        height = bitmap.height,
        maxLongestSide = 200,
      )
    }
  val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
  Image(
    bitmap = imageBitmap,
    contentDescription = attachmentContentDescription,
    contentScale = ContentScale.Fit,
    modifier =
      Modifier.width(displayDims.width.dp)
        .height(displayDims.height.dp)
        .clip(imageShape)
        .border(
          width = 1.dp,
          color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
          shape = imageShape,
        )
        .clickable { onClick(bitmap) },
  )
  Spacer(modifier = Modifier.height(6.dp))
}
