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

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.ui.common.copyBitmapToClipboard
import com.google.ai.edge.gallery.ui.common.saveBitmapToMediaStore
import com.google.ai.edge.gallery.ui.common.shareBitmap
import kotlinx.coroutines.launch

/**
 * Full-screen zoomable image viewer dialog with Share, Copy, and Save actions shared across AI Chat
 * and Live Chat.
 */
@Composable
fun FullScreenImageViewerDialog(
  images: List<Bitmap>,
  initialIndex: Int = 0,
  fileNamePrefix: String = "chat_image",
  onDismissRequest: () -> Unit,
) {
  val validImages = remember(images) { images.filterNot { it.isRecycled } }
  if (validImages.isEmpty()) {
    LaunchedEffect(Unit) { onDismissRequest() }
    return
  }

  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  Dialog(
    onDismissRequest = onDismissRequest,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    val dialogSnackbarHostState = remember { SnackbarHostState() }
    val clampedInitialPage = initialIndex.coerceIn(0, validImages.lastIndex)
    val pagerState =
      rememberPagerState(pageCount = { validImages.size }, initialPage = clampedInitialPage)

    Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.95f))) {
      HorizontalPager(
        state = pagerState,
        userScrollEnabled = validImages.size > 1,
        modifier = Modifier.fillMaxSize(),
      ) { page ->
        val image = validImages[page]
        if (!image.isRecycled) {
          ZoomableImage(
            bitmap = image.asImageBitmap(),
            pagerState = pagerState,
            modifier = Modifier.fillMaxSize(),
          )
        }
      }

      val curBitmap = validImages.getOrNull(pagerState.currentPage)?.takeUnless { it.isRecycled }

      // Top bar: Back arrow (top left).
      Row(
        modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter).statusBarsPadding().padding(16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        IconButton(onClick = onDismissRequest) {
          Icon(
            Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.close),
            tint = Color.White,
          )
        }
      }

      // Bottom bar: Share, Copy, Save.
      val copySuccessMsg = stringResource(R.string.snackbar_copy_to_clipboard_success)
      val saveSuccessMsg = stringResource(R.string.snackbar_save_to_album_success)
      val saveFailedMsg = stringResource(R.string.snackbar_save_to_album_failed)
      Row(
        modifier =
          Modifier.fillMaxWidth()
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(bottom = 24.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
      ) {
        IconButton(
          onClick = { curBitmap?.let { bitmap -> scope.launch { context.shareBitmap(bitmap) } } },
          modifier = Modifier.size(64.dp),
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
              Icons.Rounded.Share,
              contentDescription = stringResource(R.string.share),
              tint = Color.White,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = stringResource(R.string.share),
              color = Color.White,
              fontSize = 12.sp,
              textAlign = TextAlign.Center,
            )
          }
        }

        IconButton(
          onClick = {
            curBitmap?.let { bitmap ->
              scope.launch {
                context.copyBitmapToClipboard(bitmap)
                dialogSnackbarHostState.showSnackbar(copySuccessMsg)
              }
            }
          },
          modifier = Modifier.size(64.dp),
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
              Icons.Rounded.ContentCopy,
              contentDescription = stringResource(R.string.copy),
              tint = Color.White,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = stringResource(R.string.copy),
              color = Color.White,
              fontSize = 12.sp,
              textAlign = TextAlign.Center,
            )
          }
        }

        IconButton(
          onClick = {
            curBitmap?.let { bitmap ->
              scope.launch {
                val success =
                  context.saveBitmapToMediaStore(
                    bitmap,
                    "${fileNamePrefix}_${System.currentTimeMillis()}.png",
                  )
                if (success) {
                  dialogSnackbarHostState.showSnackbar(saveSuccessMsg)
                } else {
                  dialogSnackbarHostState.showSnackbar(saveFailedMsg)
                }
              }
            }
          },
          modifier = Modifier.size(64.dp),
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
              Icons.Rounded.Download,
              contentDescription = stringResource(R.string.save),
              tint = Color.White,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
              text = stringResource(R.string.save),
              color = Color.White,
              fontSize = 12.sp,
              textAlign = TextAlign.Center,
            )
          }
        }
      }

      SnackbarHost(
        hostState = dialogSnackbarHostState,
        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
      )
    }
  }
}
