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

package com.google.ai.edge.gallery.customtasks.offlinelens.views

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensScanMode
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensUiState
import com.google.ai.edge.gallery.customtasks.offlinelens.models.SpottedTextBlock
import com.google.ai.edge.gallery.customtasks.offlinelens.viewmodels.OfflineLensViewModel
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.ALL_SUPPORTED_LANGUAGES
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.getLanguageName
import com.google.ai.edge.gallery.ui.common.CameraAccessDeniedOverlay
import com.google.ai.edge.gallery.ui.common.LiveCameraView
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private val LENS_PILL_BG = Color(0xEC1F2126)
private val LENS_SELECTED_FILL = Color(0x784285F4)
private val LENS_SELECTED_STROKE = Color(0xFF8AB4F8)
private val LENS_UNSELECTED_FILL = Color(0x36FFFFFF)
private val LENS_UNSELECTED_STROKE = Color(0xB8FFFFFF)
private val LENS_SPEAKING_STROKE = Color(0xFF34D399)

/** Interactive Google-Lens-style screen powered by Pure `PaddleOCR-VL-1.6` (`Spotting:`). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineLensScreen(
  bottomPadding: Dp,
  uiState: OfflineLensUiState,
  viewModel: OfflineLensViewModel,
  onChooseTtsModel: () -> Unit,
  onChooseOcrModel: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val snackbarHostState = remember { SnackbarHostState() }
  val currentBitmap by viewModel.currentBitmap.collectAsState()

  var showTargetLanguageSheet by rememberSaveable { mutableStateOf(false) }
  var isTakingPhoto by remember { mutableStateOf(false) }
  var isCameraDenied by remember { mutableStateOf(false) }
  var photoCaptureProvider by remember { mutableStateOf<(suspend () -> Bitmap?)?>(null) }
  var focusPointController by remember { mutableStateOf<((Offset?) -> Unit)?>(null) }

  val pickPhotoLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
      if (uri != null) {
        viewModel.loadGalleryUri(uri)
      }
    }

  fun launchGalleryPicker() {
    pickPhotoLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
  }

  fun copyTextToClipboard(text: String) {
    if (text.isBlank()) return
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("Offline Lens", text))
    scope.launch {
      snackbarHostState.showSnackbar(
        context.getString(R.string.offline_lens_copied_snackbar, text.length)
      )
    }
  }

  Scaffold(
    snackbarHost = { SnackbarHost(snackbarHostState) },
    containerColor = Color(0xFF0E1014),
  ) { innerPadding ->
    Box(
      modifier =
        Modifier.fillMaxSize()
          .padding(top = innerPadding.calculateTopPadding())
          .padding(bottom = bottomPadding)
          .navigationBarsPadding()
    ) {
      if (uiState.isCameraMode || currentBitmap == null) {
        OfflineLensCameraViewfinder(
          uiState = uiState,
          isCameraDenied = isCameraDenied,
          isTakingPhoto = isTakingPhoto,
          onPhotoCaptureProviderChanged = { photoCaptureProvider = it },
          onFocusPointControllerChanged = { focusPointController = it },
          onCameraPermissionDeniedChanged = { isCameraDenied = it },
          onTapFocus = { offset -> focusPointController?.invoke(offset) },
          onShutterClick = {
            if (!isTakingPhoto) {
              scope.launch {
                isTakingPhoto = true
                try {
                  val captured = photoCaptureProvider?.invoke()
                  if (captured != null) {
                    viewModel.onCapturedPhoto(captured)
                  }
                } finally {
                  isTakingPhoto = false
                }
              }
            }
          },
          onPickGallery = ::launchGalleryPicker,
          onFlipCamera = { viewModel.toggleCameraFacing() },
          onToggleScanMode = {
            val next =
              if (uiState.scanMode == OfflineLensScanMode.AUTO_TILED) {
                OfflineLensScanMode.SINGLE_PASS
              } else {
                OfflineLensScanMode.AUTO_TILED
              }
            viewModel.setScanMode(next)
          },
        )
      } else {
        val activeBitmap = currentBitmap!!
        OfflineLensResultWorkspace(
          bitmap = activeBitmap,
          uiState = uiState,
          onBackToCamera = { viewModel.returnToCameraViewfinder() },
          onPickGallery = ::launchGalleryPicker,
          onToggleScanMode = {
            val next =
              if (uiState.scanMode == OfflineLensScanMode.AUTO_TILED) {
                OfflineLensScanMode.SINGLE_PASS
              } else {
                OfflineLensScanMode.AUTO_TILED
              }
            viewModel.setScanMode(next)
          },
          onRescan = { viewModel.scanCurrentBitmap() },
          onStopScan = { viewModel.stopScan() },
          onToggleBlockSelection = { id -> viewModel.toggleBlockSelection(id) },
          onDragSelectBlocks = { ids -> viewModel.applyDragSelection(ids) },
          onClearSelection = { viewModel.clearSelection() },
          onSelectAll = { viewModel.selectAllBlocks() },
          onCopyText = ::copyTextToClipboard,
          onToggleListen = { viewModel.toggleListenSelected() },
          onTranslateAction = { viewModel.translateSelectionAndOverlay() },
          onToggleResultSheetExpanded = { viewModel.toggleResultSheetExpanded() },
          onOpenTargetLanguageSheet = { showTargetLanguageSheet = true },
          onSelectTranslatorModel = { model -> viewModel.selectTranslatorModel(model) },
          onToggleTranslatedOverlay = { enabled -> viewModel.toggleTranslatedOverlay(enabled) },
          onListenText = { txt -> viewModel.toggleListenSelected(overrideText = txt) },
          onChooseTtsModel = onChooseTtsModel,
          onChooseOcrModel = onChooseOcrModel,
          onDismissError = { viewModel.clearErrorMessage() },
        )
      }
    }

    if (showTargetLanguageSheet) {
      val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
      ModalBottomSheet(
        onDismissRequest = { showTargetLanguageSheet = false },
        sheetState = sheetState,
      ) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
          Text(
            text = stringResource(R.string.offline_lens_target_language_sheet_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
          )
          LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
            items(ALL_SUPPORTED_LANGUAGES) { lang ->
              val isSelected = lang == uiState.targetLanguage
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier =
                  Modifier.fillMaxWidth()
                    .clickable {
                      viewModel.setTargetLanguage(lang)
                      showTargetLanguageSheet = false
                    }
                    .padding(horizontal = 20.dp, vertical = 13.dp),
              ) {
                Text(
                  text = getLanguageName(lang),
                  style = MaterialTheme.typography.bodyLarge,
                  fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                  color =
                    if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
                )
                if (isSelected) {
                  Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                  )
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun OfflineLensCameraViewfinder(
  uiState: OfflineLensUiState,
  isCameraDenied: Boolean,
  isTakingPhoto: Boolean,
  onPhotoCaptureProviderChanged: ((suspend () -> Bitmap?)?) -> Unit,
  onFocusPointControllerChanged: (((Offset?) -> Unit)?) -> Unit,
  onCameraPermissionDeniedChanged: (Boolean) -> Unit,
  onTapFocus: (Offset) -> Unit,
  onShutterClick: () -> Unit,
  onPickGallery: () -> Unit,
  onFlipCamera: () -> Unit,
  onToggleScanMode: () -> Unit,
) {
  val cameraSelector =
    if (uiState.useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA
    else CameraSelector.DEFAULT_BACK_CAMERA

  Box(modifier = Modifier.fillMaxSize()) {
    LiveCameraView(
      modifier =
        Modifier.fillMaxSize().pointerInput(Unit) {
          detectTapGestures { offset -> onTapFocus(offset) }
        },
      preferredSize = 1024,
      photoCapturePreferredSize = 1600,
      cameraSelector = cameraSelector,
      fallBackToAvailableCamera = true,
      skipFramesWhilePaused = true,
      onPhotoCaptureProviderChanged = onPhotoCaptureProviderChanged,
      onFocusPointControllerChanged = onFocusPointControllerChanged,
      onPermissionDeniedChanged = onCameraPermissionDeniedChanged,
      permissionDeniedContent = {
        Box(modifier = Modifier.fillMaxSize()) {
          CameraAccessDeniedOverlay(modifier = Modifier.fillMaxSize())
          Column(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 140.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            FilledTonalButton(onClick = onPickGallery) {
              Icon(
                imageVector = Icons.Rounded.PhotoLibrary,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(stringResource(R.string.offline_lens_pick_photo_button))
            }
          }
        }
      },
    )

    // Top viewfinder toolbar
    Row(
      modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(12.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Surface(
        onClick = onToggleScanMode,
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = null,
            tint = Color(0xFF8AB4F8),
            modifier = Modifier.size(15.dp),
          )
          Text(
            text =
              if (uiState.scanMode == OfflineLensScanMode.AUTO_TILED) {
                stringResource(R.string.offline_lens_scan_mode_detailed)
              } else {
                stringResource(R.string.offline_lens_scan_mode_fast)
              },
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
          )
        }
      }

      if (!isCameraDenied) {
        Surface(
          onClick = onFlipCamera,
          shape = CircleShape,
          color = Color.Black.copy(alpha = 0.6f),
        ) {
          Icon(
            imageVector = Icons.Rounded.Cameraswitch,
            contentDescription = stringResource(R.string.livechat_cd_flip_camera),
            tint = Color.White,
            modifier = Modifier.padding(10.dp).size(20.dp),
          )
        }
      }
    }

    // Bottom shutter dock
    if (!isCameraDenied) {
      Column(
        modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(bottom = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Surface(
          color = Color.Black.copy(alpha = 0.58f),
          shape = CircleShape,
        ) {
          Text(
            text = stringResource(R.string.offline_lens_viewfinder_hint),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
          )
        }

        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
          Surface(
            onClick = onPickGallery,
            shape = CircleShape,
            color = LENS_PILL_BG,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
            modifier = Modifier.size(50.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Rounded.PhotoLibrary,
                contentDescription = stringResource(R.string.offline_lens_gallery_cd),
                tint = Color.White,
                modifier = Modifier.size(22.dp),
              )
            }
          }

          Surface(
            onClick = onShutterClick,
            enabled = !isTakingPhoto,
            shape = CircleShape,
            color = Color.Transparent,
            border = BorderStroke(3.dp, Color.White),
            modifier = Modifier.size(74.dp),
          ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(6.dp)) {
              if (isTakingPhoto) {
                CircularProgressIndicator(
                  color = Color.White,
                  strokeWidth = 3.dp,
                  modifier = Modifier.size(34.dp),
                )
              } else {
                Box(
                  modifier =
                    Modifier.fillMaxSize().clip(CircleShape).background(Color.White)
                )
              }
            }
          }

          Spacer(modifier = Modifier.size(50.dp))
        }
      }
    }
  }
}

@Composable
private fun OfflineLensResultWorkspace(
  bitmap: Bitmap,
  uiState: OfflineLensUiState,
  onBackToCamera: () -> Unit,
  onPickGallery: () -> Unit,
  onToggleScanMode: () -> Unit,
  onRescan: () -> Unit,
  onStopScan: () -> Unit,
  onToggleBlockSelection: (String) -> Unit,
  onDragSelectBlocks: (Set<String>) -> Unit,
  onClearSelection: () -> Unit,
  onSelectAll: () -> Unit,
  onCopyText: (String) -> Unit,
  onToggleListen: () -> Unit,
  onTranslateAction: () -> Unit,
  onToggleResultSheetExpanded: () -> Unit,
  onOpenTargetLanguageSheet: () -> Unit,
  onSelectTranslatorModel: (com.google.ai.edge.gallery.data.Model) -> Unit,
  onToggleTranslatedOverlay: (Boolean) -> Unit,
  onListenText: (String) -> Unit,
  onChooseTtsModel: () -> Unit,
  onChooseOcrModel: () -> Unit,
  onDismissError: () -> Unit,
) {
  Column(modifier = Modifier.fillMaxSize()) {
    // Top controls & status pill
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Surface(
        onClick = onBackToCamera,
        shape = CircleShape,
        color = LENS_PILL_BG,
        modifier = Modifier.size(38.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.CameraAlt,
            contentDescription = stringResource(R.string.offline_lens_back_to_camera_cd),
            tint = Color.White,
            modifier = Modifier.size(19.dp),
          )
        }
      }

      Surface(
        onClick = onPickGallery,
        shape = CircleShape,
        color = LENS_PILL_BG,
        modifier = Modifier.size(38.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.PhotoLibrary,
            contentDescription = stringResource(R.string.offline_lens_gallery_cd),
            tint = Color.White,
            modifier = Modifier.size(19.dp),
          )
        }
      }

      Surface(
        shape = CircleShape,
        color = LENS_PILL_BG,
        modifier = Modifier.weight(1f),
      ) {
        val statusLabel =
          when {
            uiState.isScanning && uiState.scanProgressTotal > 1 ->
              stringResource(
                R.string.offline_lens_scanning_progress,
                uiState.scanProgressCurrent,
                uiState.scanProgressTotal,
              )
            uiState.isScanning -> stringResource(R.string.offline_lens_scanning_single)
            uiState.selectedBlockIds.isNotEmpty() ->
              stringResource(
                R.string.offline_lens_selected_summary,
                uiState.selectedBlockIds.size,
                uiState.spottedBlocks.size,
              )
            uiState.spottedBlocks.isNotEmpty() -> {
              val secs = (uiState.scanDurationMs ?: 0L) / 1000f
              stringResource(R.string.offline_lens_blocks_summary, uiState.spottedBlocks.size, secs)
            }
            else -> uiState.ocrModel?.name ?: stringResource(R.string.offline_lens_task_title)
          }
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
          if (uiState.isScanning) {
            CircularProgressIndicator(
              color = LENS_SELECTED_STROKE,
              strokeWidth = 2.dp,
              modifier = Modifier.size(14.dp),
            )
          }
          Text(
            text = statusLabel,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      Surface(
        onClick = onToggleScanMode,
        shape = CircleShape,
        color = LENS_PILL_BG,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
      ) {
        Text(
          text =
            if (uiState.scanMode == OfflineLensScanMode.AUTO_TILED) {
              stringResource(R.string.offline_lens_scan_mode_detailed)
            } else {
              stringResource(R.string.offline_lens_scan_mode_fast)
            },
          style = MaterialTheme.typography.labelSmall,
          color = Color(0xFF8AB4F8),
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        )
      }

      Surface(
        onClick = if (uiState.isScanning) onStopScan else onRescan,
        shape = CircleShape,
        color = if (uiState.isScanning) Color(0xFFB3261E) else LENS_PILL_BG,
        modifier = Modifier.size(38.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = if (uiState.isScanning) Icons.Rounded.Stop else Icons.Rounded.Refresh,
            contentDescription =
              if (uiState.isScanning) {
                stringResource(R.string.offline_lens_stop_scan)
              } else {
                stringResource(R.string.offline_lens_rescan_cd)
              },
            tint = Color.White,
            modifier = Modifier.size(19.dp),
          )
        }
      }
    }

    if (uiState.isScanning || uiState.isLoadingImage) {
      LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
    }

    // Error / info banner if applicable
    uiState.errorMessage?.let { err ->
      Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
          Text(
            text = err,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f),
          )
          IconButton(onClick = onDismissError, modifier = Modifier.size(28.dp)) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.size(16.dp),
            )
          }
        }
      }
    }

    // Interactive zoomable photo + highlight / translated overlay
    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
      OfflineLensInteractiveImageCanvas(
        bitmap = bitmap,
        blocks = uiState.spottedBlocks,
        selectedBlockIds = uiState.selectedBlockIds,
        speakingBlockId = uiState.speakingBlockId,
        showTranslatedOverlay = uiState.showTranslatedOverlay,
        onToggleBlockSelection = onToggleBlockSelection,
        onDragSelectBlocks = onDragSelectBlocks,
        onClearSelection = onClearSelection,
      )

      // Google-Lens-style floating action bar at bottom of photo area
      if (uiState.spottedBlocks.isNotEmpty() || uiState.rawFallbackText.isNotBlank()) {
        val allSelected =
          uiState.spottedBlocks.isNotEmpty() &&
            uiState.selectedBlockIds.size == uiState.spottedBlocks.size
        Surface(
          shape = CircleShape,
          color = LENS_PILL_BG,
          border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
          shadowElevation = 6.dp,
          modifier =
            Modifier.align(Alignment.BottomCenter)
              .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          ) {
            if (uiState.spottedBlocks.isNotEmpty()) {
              LensFloatingBarButton(
                icon =
                  if (allSelected) Icons.Rounded.Deselect else Icons.Rounded.SelectAll,
                label =
                  if (allSelected) {
                    stringResource(R.string.offline_lens_action_clear)
                  } else {
                    stringResource(R.string.offline_lens_action_select_all)
                  },
                onClick = if (allSelected) onClearSelection else onSelectAll,
              )
            }
            LensFloatingBarButton(
              icon = Icons.Rounded.ContentCopy,
              label = stringResource(R.string.offline_lens_action_copy),
              onClick = { onCopyText(uiState.activeTextForActions) },
            )
            LensFloatingBarButton(
              icon =
                if (uiState.isSpeaking) Icons.Rounded.Stop
                else Icons.AutoMirrored.Rounded.VolumeUp,
              label =
                if (uiState.isSpeaking) {
                  stringResource(R.string.offline_lens_action_stop_audio)
                } else {
                  stringResource(R.string.offline_lens_action_listen)
                },
              highlighted = uiState.isSpeaking,
              onClick = onToggleListen,
            )
            LensFloatingBarButton(
              icon = Icons.Rounded.Translate,
              label = stringResource(R.string.offline_lens_action_translate),
              highlighted = uiState.isTranslating || uiState.showTranslatedOverlay,
              onClick = onTranslateAction,
            )
          }
        }
      }
    }

    // Collapsible bottom recognized text & translation panel
    if (uiState.spottedBlocks.isNotEmpty() || uiState.rawFallbackText.isNotBlank()) {
      OfflineLensBottomResultPanel(
        uiState = uiState,
        onToggleExpanded = onToggleResultSheetExpanded,
        onCopyText = onCopyText,
        onListenText = onListenText,
        onOpenTargetLanguageSheet = onOpenTargetLanguageSheet,
        onSelectTranslatorModel = onSelectTranslatorModel,
        onToggleTranslatedOverlay = onToggleTranslatedOverlay,
        onTranslateNow = onTranslateAction,
        onChooseTtsModel = onChooseTtsModel,
        onChooseOcrModel = onChooseOcrModel,
      )
    }
  }
}

@Composable
private fun LensFloatingBarButton(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: String,
  highlighted: Boolean = false,
  onClick: () -> Unit,
) {
  Surface(
    onClick = onClick,
    shape = CircleShape,
    color = if (highlighted) Color(0xFF1E3A5F) else Color.Transparent,
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(5.dp),
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
      Icon(
        imageVector = icon,
        contentDescription = label,
        tint = if (highlighted) LENS_SELECTED_STROKE else Color.White,
        modifier = Modifier.size(17.dp),
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = if (highlighted) LENS_SELECTED_STROKE else Color.White,
        maxLines = 1,
      )
    }
  }
}

@Composable
private fun OfflineLensInteractiveImageCanvas(
  bitmap: Bitmap,
  blocks: List<SpottedTextBlock>,
  selectedBlockIds: Set<String>,
  speakingBlockId: String?,
  showTranslatedOverlay: Boolean,
  onToggleBlockSelection: (String) -> Unit,
  onDragSelectBlocks: (Set<String>) -> Unit,
  onClearSelection: () -> Unit,
) {
  if (bitmap.isRecycled) return
  var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
  var pan by remember(bitmap) { mutableStateOf(Offset.Zero) }

  BoxWithConstraints(
    modifier = Modifier.fillMaxSize().clipToBounds(),
    contentAlignment = Alignment.Center,
  ) {
    val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
    val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
    val imageRect =
      remember(bitmap.width, bitmap.height, containerW, containerH) {
        computeFitRect(
          srcWidth = bitmap.width.toFloat().coerceAtLeast(1f),
          srcHeight = bitmap.height.toFloat().coerceAtLeast(1f),
          dstWidth = containerW,
          dstHeight = containerH,
        )
      }

    fun toNormalizedPoint(viewOffset: Offset): Offset? {
      val center = Offset(containerW * 0.5f, containerH * 0.5f)
      val untransformed = (viewOffset - center - pan) / zoom + center
      val nx = (untransformed.x - imageRect.left) / imageRect.width.coerceAtLeast(1f)
      val ny = (untransformed.y - imageRect.top) / imageRect.height.coerceAtLeast(1f)
      if (nx < -0.05f || nx > 1.05f || ny < -0.05f || ny > 1.05f) return null
      return Offset(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
    }

    fun findHitBlock(nx: Float, ny: Float): SpottedTextBlock? =
      blocks
        .filter { it.boundingBox.containsPoint(nx, ny, padding = 0.012f) }
        .minByOrNull { it.boundingBox.area }

    Box(
      modifier =
        Modifier.fillMaxSize()
          .pointerInput(bitmap, blocks, imageRect) {
            awaitEachGesture {
              val firstDown = awaitFirstDown(requireUnconsumed = false)
              var totalDragDistance = 0f
              var isMultiTouch = false
              val startNorm = toNormalizedPoint(firstDown.position)
              var dragSelectedMode = startNorm?.let { findHitBlock(it.x, it.y) != null } == true
              val touchedInGesture = mutableSetOf<String>()
              if (dragSelectedMode && startNorm != null) {
                findHitBlock(startNorm.x, startNorm.y)?.let { touchedInGesture.add(it.id) }
              }

              while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) break

                if (pressed.size >= 2) {
                  isMultiTouch = true
                  dragSelectedMode = false
                  val zoomChange = event.calculateZoom()
                  val panChange = event.calculatePan()
                  val nextZoom = (zoom * zoomChange).coerceIn(1f, 4f)
                  val maxPanX = (containerW * (nextZoom - 1f) * 0.5f).coerceAtLeast(0f)
                  val maxPanY = (containerH * (nextZoom - 1f) * 0.5f).coerceAtLeast(0f)
                  zoom = nextZoom
                  pan =
                    if (nextZoom <= 1.01f) {
                      Offset.Zero
                    } else {
                      Offset(
                        x = (pan.x + panChange.x).coerceIn(-maxPanX, maxPanX),
                        y = (pan.y + panChange.y).coerceIn(-maxPanY, maxPanY),
                      )
                    }
                  event.changes.forEach { if (it.positionChanged()) it.consume() }
                } else if (!isMultiTouch) {
                  val change = event.changes.first()
                  val delta = change.position - change.previousPosition
                  totalDragDistance += delta.getDistance()
                  if (totalDragDistance > viewConfiguration.touchSlop) {
                    if (dragSelectedMode) {
                      toNormalizedPoint(change.position)?.let { pt ->
                        findHitBlock(pt.x, pt.y)?.let { hit ->
                          if (touchedInGesture.add(hit.id)) {
                            onDragSelectBlocks(touchedInGesture.toSet())
                          }
                        }
                      }
                      change.consume()
                    } else if (zoom > 1.05f) {
                      val maxPanX = (containerW * (zoom - 1f) * 0.5f).coerceAtLeast(0f)
                      val maxPanY = (containerH * (zoom - 1f) * 0.5f).coerceAtLeast(0f)
                      pan =
                        Offset(
                          x = (pan.x + delta.x).coerceIn(-maxPanX, maxPanX),
                          y = (pan.y + delta.y).coerceIn(-maxPanY, maxPanY),
                        )
                      change.consume()
                    }
                  }
                }
              }

              // Treat clean single-finger tap without significant drag as block toggle or clear
              if (!isMultiTouch && totalDragDistance <= viewConfiguration.touchSlop) {
                val tapNorm = startNorm
                val hit = tapNorm?.let { findHitBlock(it.x, it.y) }
                if (hit != null) {
                  onToggleBlockSelection(hit.id)
                } else {
                  onClearSelection()
                }
              } else if (dragSelectedMode && touchedInGesture.isNotEmpty()) {
                onDragSelectBlocks(touchedInGesture)
              }
            }
          }
          .graphicsLayer {
            scaleX = zoom
            scaleY = zoom
            translationX = pan.x
            translationY = pan.y
          }
    ) {
      Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = stringResource(R.string.offline_lens_task_title),
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize(),
      )

      Canvas(modifier = Modifier.fillMaxSize()) {
        for (block in blocks) {
          val isSelected = block.id in selectedBlockIds
          val isSpeakingThis = block.id == speakingBlockId
          val fill =
            when {
              isSpeakingThis -> Color(0x6634D399)
              isSelected -> LENS_SELECTED_FILL
              else -> LENS_UNSELECTED_FILL
            }
          val strokeColor =
            when {
              isSpeakingThis -> LENS_SPEAKING_STROKE
              isSelected -> LENS_SELECTED_STROKE
              else -> LENS_UNSELECTED_STROKE
            }
          val strokeWidthPx = if (isSelected || isSpeakingThis) 2.2.dp.toPx() else 1.dp.toPx()

          val path = Path()
          if (block.quad.isNotEmpty()) {
            block.quad.forEachIndexed { idx, pt ->
              val sx = imageRect.left + pt.x * imageRect.width
              val sy = imageRect.top + pt.y * imageRect.height
              if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
            }
            path.close()
          }
          drawPath(path = path, color = fill)
          drawPath(path = path, color = strokeColor, style = Stroke(width = strokeWidthPx))

          // Subtle Lens drag-handle dots at opposite corners for selected blocks
          if (isSelected && block.quad.size >= 4) {
            val tl = block.quad.first()
            val br = block.quad[2]
            val handleRadius = 4.dp.toPx()
            drawCircle(
              color = Color(0xFF4285F4),
              radius = handleRadius,
              center =
                Offset(
                  imageRect.left + tl.x * imageRect.width,
                  imageRect.top + tl.y * imageRect.height,
                ),
            )
            drawCircle(
              color = Color(0xFF4285F4),
              radius = handleRadius,
              center =
                Offset(
                  imageRect.left + br.x * imageRect.width,
                  imageRect.top + br.y * imageRect.height,
                ),
            )
          }
        }
      }

      if (showTranslatedOverlay) {
        val density = LocalDensity.current
        for (block in blocks) {
          val translated = block.translatedText?.takeIf { it.isNotBlank() } ?: continue
          val pxLeft = (imageRect.left + block.boundingBox.left * imageRect.width).roundToInt()
          val pxTop = (imageRect.top + block.boundingBox.top * imageRect.height).roundToInt()
          val pxW = (block.boundingBox.width * imageRect.width).roundToInt().coerceAtLeast(24)
          val pxH = (block.boundingBox.height * imageRect.height).roundToInt().coerceAtLeast(18)
          val widthDp = with(density) { pxW.toDp() }
          val heightDp = with(density) { pxH.toDp() }
          val fontSizeSp = (heightDp.value * 0.56f).coerceIn(8.5f, 15f).sp

          Box(
            contentAlignment = Alignment.CenterStart,
            modifier =
              Modifier.offset { IntOffset(pxLeft, pxTop) }
                .size(width = widthDp, height = heightDp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xEA141820))
                .border(
                  width = 0.8.dp,
                  color = LENS_SELECTED_STROKE.copy(alpha = 0.7f),
                  shape = RoundedCornerShape(4.dp),
                )
                .padding(horizontal = 3.dp, vertical = 1.dp),
          ) {
            Text(
              text = translated,
              color = Color.White,
              fontSize = fontSizeSp,
              lineHeight = fontSizeSp * 1.15f,
              maxLines = 3,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun OfflineLensBottomResultPanel(
  uiState: OfflineLensUiState,
  onToggleExpanded: () -> Unit,
  onCopyText: (String) -> Unit,
  onListenText: (String) -> Unit,
  onOpenTargetLanguageSheet: () -> Unit,
  onSelectTranslatorModel: (com.google.ai.edge.gallery.data.Model) -> Unit,
  onToggleTranslatedOverlay: (Boolean) -> Unit,
  onTranslateNow: () -> Unit,
  onChooseTtsModel: () -> Unit,
  onChooseOcrModel: () -> Unit,
) {
  var showTranslatorMenu by remember { mutableStateOf(false) }

  Surface(
    shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    tonalElevation = 6.dp,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable { onToggleExpanded() }.padding(vertical = 4.dp),
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.offline_lens_extracted_text_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text = stringResource(R.string.offline_lens_tap_drag_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        IconButton(onClick = onToggleExpanded, modifier = Modifier.size(32.dp)) {
          Icon(
            imageVector =
              if (uiState.isResultSheetExpanded) Icons.Rounded.ExpandMore
              else Icons.Rounded.ExpandLess,
            contentDescription = null,
          )
        }
      }

      AnimatedVisibility(visible = uiState.isResultSheetExpanded) {
        Column(
          modifier =
            Modifier.fillMaxWidth()
              .heightIn(max = 260.dp)
              .verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          // Extracted / selected text card
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              SelectionContainer {
                Text(
                  text = uiState.activeTextForActions,
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurface,
                )
              }
              Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth(),
              ) {
                TextButton(
                  onClick = { onCopyText(uiState.activeTextForActions) },
                  contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                  )
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(stringResource(R.string.offline_lens_action_copy))
                }
                TextButton(
                  onClick = { onListenText(uiState.activeTextForActions) },
                  contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                  Icon(
                    imageVector =
                      if (uiState.isSpeaking) Icons.Rounded.Stop
                      else Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                  )
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(
                    if (uiState.isSpeaking) {
                      stringResource(R.string.offline_lens_action_stop_audio)
                    } else {
                      stringResource(R.string.offline_lens_action_listen)
                    }
                  )
                }
              }
            }
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

          // Offline Translation section
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = stringResource(R.string.offline_lens_translation_title),
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.weight(1f))
            Surface(
              onClick = onOpenTargetLanguageSheet,
              shape = CircleShape,
              color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
              ) {
                Text(
                  text = getLanguageName(uiState.targetLanguage),
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                  imageVector = Icons.Rounded.ExpandMore,
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
              }
            }

            if (uiState.availableTranslatorModels.isNotEmpty()) {
              Box {
                Surface(
                  onClick = { showTranslatorMenu = true },
                  shape = CircleShape,
                  color = MaterialTheme.colorScheme.surfaceContainerLow,
                  border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                  ) {
                    Text(
                      text =
                        uiState.selectedTranslatorModel?.name
                          ?: stringResource(R.string.offline_lens_translator_model_label),
                      style = MaterialTheme.typography.labelSmall,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                      imageVector = Icons.Rounded.ExpandMore,
                      contentDescription = null,
                      modifier = Modifier.size(14.dp),
                    )
                  }
                }
                DropdownMenu(
                  expanded = showTranslatorMenu,
                  onDismissRequest = { showTranslatorMenu = false },
                ) {
                  uiState.availableTranslatorModels.forEach { candidate ->
                    DropdownMenuItem(
                      text = { Text(candidate.name) },
                      onClick = {
                        onSelectTranslatorModel(candidate)
                        showTranslatorMenu = false
                      },
                    )
                  }
                }
              }
            }
          }

          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Layers,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = stringResource(R.string.offline_lens_translate_overlay_toggle),
                style = MaterialTheme.typography.bodySmall,
              )
              Switch(
                checked = uiState.showTranslatedOverlay,
                onCheckedChange = onToggleTranslatedOverlay,
                enabled = uiState.availableTranslatorModels.isNotEmpty() && !uiState.isTranslating,
              )
            }

            Button(
              onClick = onTranslateNow,
              enabled = uiState.availableTranslatorModels.isNotEmpty() && !uiState.isTranslating,
              contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
              if (uiState.isTranslating) {
                CircularProgressIndicator(
                  color = MaterialTheme.colorScheme.onPrimary,
                  strokeWidth = 2.dp,
                  modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.offline_lens_translating_status))
              } else {
                Icon(
                  imageVector = Icons.Rounded.Translate,
                  contentDescription = null,
                  modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.offline_lens_action_translate))
              }
            }
          }

          if (uiState.availableTranslatorModels.isEmpty()) {
            Text(
              text = stringResource(R.string.offline_lens_no_translator_model_hint),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          } else if (uiState.translatedText.isNotBlank()) {
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SelectionContainer {
                  Text(
                    text = uiState.translatedText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                  )
                }
                Row(
                  horizontalArrangement = Arrangement.End,
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  TextButton(
                    onClick = { onCopyText(uiState.translatedText) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                  ) {
                    Icon(
                      imageVector = Icons.Rounded.ContentCopy,
                      contentDescription = null,
                      modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.offline_lens_action_copy))
                  }
                  TextButton(
                    onClick = { onListenText(uiState.translatedText) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                  ) {
                    Icon(
                      imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                      contentDescription = null,
                      modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.offline_lens_action_listen))
                  }
                }
              }
            }
          }

          Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            TextButton(onClick = onChooseOcrModel) {
              Text(uiState.ocrModel?.name ?: "PaddleOCR-VL-1.6")
            }
            TextButton(onClick = onChooseTtsModel) {
              Text(stringResource(R.string.model_selection_tts_models_title))
            }
          }
        }
      }
    }
  }
}

private fun computeFitRect(
  srcWidth: Float,
  srcHeight: Float,
  dstWidth: Float,
  dstHeight: Float,
): Rect {
  val scale = minOf(dstWidth / srcWidth, dstHeight / srcHeight)
  val fittedW = srcWidth * scale
  val fittedH = srcHeight * scale
  val left = (dstWidth - fittedW) * 0.5f
  val top = (dstHeight - fittedH) * 0.5f
  return Rect(left = left, top = top, right = left + fittedW, bottom = top + fittedH)
}
