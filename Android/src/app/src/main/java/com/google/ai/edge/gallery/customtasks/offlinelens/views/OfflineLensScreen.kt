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
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AssistChip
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.offlinelens.models.ActiveSelectionHandle
import com.google.ai.edge.gallery.customtasks.offlinelens.models.InpaintedParagraphOverlay
import com.google.ai.edge.gallery.customtasks.offlinelens.models.LensTextCursor
import com.google.ai.edge.gallery.customtasks.offlinelens.models.LensTextSelection
import com.google.ai.edge.gallery.customtasks.offlinelens.models.NormalizedPoint
import com.google.ai.edge.gallery.customtasks.offlinelens.models.NormalizedRect
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensOrientationMode
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensScanMode
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensSelectionHelper
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensUiState
import com.google.ai.edge.gallery.customtasks.offlinelens.models.SpottedTextBlock
import com.google.ai.edge.gallery.customtasks.offlinelens.models.isOfflineLensVisionAiModel
import com.google.ai.edge.gallery.customtasks.offlinelens.viewmodels.OfflineLensViewModel
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.ALL_SUPPORTED_LANGUAGES
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.getLanguageName
import com.google.ai.edge.gallery.ui.common.CameraAccessDeniedOverlay
import com.google.ai.edge.gallery.ui.common.LiveCameraView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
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
  onOpenHistory: () -> Unit = {},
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

  fun shareTranslatedPhoto() {
    scope.launch {
      val file = viewModel.exportTranslatedBitmapForShare()
      if (file == null) {
        snackbarHostState.showSnackbar(
          context.getString(R.string.offline_lens_save_failed_snackbar)
        )
        return@launch
      }
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
      val shareIntent =
        Intent(Intent.ACTION_SEND).apply {
          type = "image/jpeg"
          putExtra(Intent.EXTRA_STREAM, uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
      val chooser =
        Intent.createChooser(
          shareIntent,
          context.getString(R.string.offline_lens_share_chooser_title),
        )
      runCatching { context.startActivity(chooser) }
    }
  }

  fun saveTranslatedPhoto() {
    scope.launch {
      val ok = viewModel.saveTranslatedBitmapToGallery()
      snackbarHostState.showSnackbar(
        context.getString(
          if (ok) R.string.offline_lens_saved_gallery_snackbar
          else R.string.offline_lens_save_failed_snackbar
        )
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
          onOpenHistory = onOpenHistory,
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
          onOpenHistory = onOpenHistory,
          onToggleScanMode = {
            val next =
              if (uiState.scanMode == OfflineLensScanMode.AUTO_TILED) {
                OfflineLensScanMode.SINGLE_PASS
              } else {
                OfflineLensScanMode.AUTO_TILED
              }
            viewModel.setScanMode(next)
          },
          onToggleOrientationMode = {
            val next =
              if (uiState.orientationMode == OfflineLensOrientationMode.AUTO) {
                OfflineLensOrientationMode.ALL_ANGLES
              } else {
                OfflineLensOrientationMode.AUTO
              }
            viewModel.setOrientationMode(next)
          },
          onRotatePhoto = { viewModel.rotateCurrentPhoto90() },
          onRescan = { viewModel.scanCurrentBitmap() },
          onStopScan = { viewModel.stopScan() },
          onTapPoint = { nx, ny, aspect -> viewModel.onTapPoint(nx, ny, aspect) },
          onDoubleTapPoint = { nx, ny, aspect -> viewModel.onDoubleTapPoint(nx, ny, aspect) },
          onUpdateSelection = { sel -> viewModel.updateSelection(sel) },
          onClearSelection = { viewModel.clearSelection() },
          onSelectAll = { viewModel.selectAllText() },
          onToggleRegionTool = { viewModel.setRegionToolActive(!uiState.isRegionToolActive) },
          onUpdateRegion = { rect -> viewModel.setActiveRegion(rect) },
          onScanRegionOcr = { viewModel.scanActiveRegionWithDetailedTiles() },
          onClearRegion = { viewModel.clearActiveRegion() },
          onViewportChanged = { vp -> viewModel.onViewportChanged(vp) },
          onCopyText = ::copyTextToClipboard,
          onToggleListen = { viewModel.toggleListenSelected() },
          onTranslateAction = { viewModel.translateSelectionAndOverlay() },
          onShareTranslatedPhoto = ::shareTranslatedPhoto,
          onSaveTranslatedPhoto = ::saveTranslatedPhoto,
          onToggleResultSheetExpanded = { viewModel.toggleResultSheetExpanded() },
          onOpenTargetLanguageSheet = { showTargetLanguageSheet = true },
          onSelectTranslatorModel = { model -> viewModel.selectTranslatorModel(model) },
          onToggleTranslatedOverlay = { enabled -> viewModel.toggleTranslatedOverlay(enabled) },
          onSelectAiModel = { model -> viewModel.selectAiModel(model) },
          onAskAi = { question -> viewModel.askAiAboutImageOrSelection(question) },
          onStopAskAi = { viewModel.stopAskAi() },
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
  onOpenHistory: () -> Unit,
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

          Surface(
            onClick = onOpenHistory,
            shape = CircleShape,
            color = LENS_PILL_BG,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
            modifier = Modifier.size(50.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = stringResource(R.string.offline_lens_history_cd),
                tint = Color.White,
                modifier = Modifier.size(22.dp),
              )
            }
          }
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
  onOpenHistory: () -> Unit,
  onToggleScanMode: () -> Unit,
  onToggleOrientationMode: () -> Unit,
  onRotatePhoto: () -> Unit,
  onRescan: () -> Unit,
  onStopScan: () -> Unit,
  onTapPoint: (Float, Float, Float) -> Unit,
  onDoubleTapPoint: (Float, Float, Float) -> Unit,
  onUpdateSelection: (LensTextSelection?) -> Unit,
  onClearSelection: () -> Unit,
  onSelectAll: () -> Unit,
  onToggleRegionTool: () -> Unit,
  onUpdateRegion: (NormalizedRect?) -> Unit,
  onScanRegionOcr: () -> Unit,
  onClearRegion: () -> Unit,
  onViewportChanged: (NormalizedRect) -> Unit,
  onCopyText: (String) -> Unit,
  onToggleListen: () -> Unit,
  onTranslateAction: () -> Unit,
  onShareTranslatedPhoto: () -> Unit,
  onSaveTranslatedPhoto: () -> Unit,
  onToggleResultSheetExpanded: () -> Unit,
  onOpenTargetLanguageSheet: () -> Unit,
  onSelectTranslatorModel: (com.google.ai.edge.gallery.data.Model) -> Unit,
  onToggleTranslatedOverlay: (Boolean) -> Unit,
  onSelectAiModel: (com.google.ai.edge.gallery.data.Model) -> Unit,
  onAskAi: (String) -> Unit,
  onStopAskAi: () -> Unit,
  onListenText: (String) -> Unit,
  onChooseTtsModel: () -> Unit,
  onChooseOcrModel: () -> Unit,
  onDismissError: () -> Unit,
) {
  var isPeekingOriginal by remember(bitmap) { mutableStateOf(false) }
  var isSplitCompareActive by remember(bitmap) { mutableStateOf(false) }
  var splitFraction by remember(bitmap) { mutableFloatStateOf(0.52f) }
  var askAiFocusTrigger by remember { mutableLongStateOf(0L) }

  Column(modifier = Modifier.fillMaxSize()) {
    // Top controls & status pill
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Surface(
        onClick = onBackToCamera,
        shape = CircleShape,
        color = LENS_PILL_BG,
        modifier = Modifier.size(36.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.CameraAlt,
            contentDescription = stringResource(R.string.offline_lens_back_to_camera_cd),
            tint = Color.White,
            modifier = Modifier.size(18.dp),
          )
        }
      }

      Surface(
        onClick = onPickGallery,
        shape = CircleShape,
        color = LENS_PILL_BG,
        modifier = Modifier.size(36.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.PhotoLibrary,
            contentDescription = stringResource(R.string.offline_lens_gallery_cd),
            tint = Color.White,
            modifier = Modifier.size(18.dp),
          )
        }
      }

      Surface(
        onClick = onOpenHistory,
        shape = CircleShape,
        color = LENS_PILL_BG,
        modifier = Modifier.size(36.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.History,
            contentDescription = stringResource(R.string.offline_lens_history_cd),
            tint = Color.White,
            modifier = Modifier.size(18.dp),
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
            uiState.selectedCharCount > 0 ->
              stringResource(R.string.offline_lens_selected_chars_summary, uiState.selectedCharCount)
            uiState.spottedBlocks.isNotEmpty() -> {
              val secs = (uiState.scanDurationMs ?: 0L) / 1000f
              stringResource(R.string.offline_lens_blocks_summary, uiState.spottedBlocks.size, secs)
            }
            else -> uiState.ocrModel?.name ?: stringResource(R.string.offline_lens_task_title)
          }
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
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
        onClick = onRotatePhoto,
        shape = CircleShape,
        color = LENS_PILL_BG,
        modifier = Modifier.size(36.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.RotateRight,
            contentDescription = stringResource(R.string.offline_lens_rotate_cd),
            tint = Color.White,
            modifier = Modifier.size(18.dp),
          )
        }
      }

      Surface(
        onClick = if (uiState.isScanning) onStopScan else onRescan,
        shape = CircleShape,
        color = if (uiState.isScanning) Color(0xFFB3261E) else LENS_PILL_BG,
        modifier = Modifier.size(36.dp),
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
            modifier = Modifier.size(18.dp),
          )
        }
      }
    }

    // Secondary compact chips row: Detailed/Fast tiles, Auto/All angles, and 109-language Auto badge
    Row(
      modifier =
        Modifier.fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 12.dp, vertical = 2.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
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
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
      }

      Surface(
        onClick = onToggleOrientationMode,
        shape = CircleShape,
        color = LENS_PILL_BG,
        border =
          BorderStroke(
            width = 1.dp,
            color =
              if (uiState.orientationMode == OfflineLensOrientationMode.ALL_ANGLES) {
                LENS_SELECTED_STROKE
              } else {
                Color.White.copy(alpha = 0.22f)
              },
          ),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.ScreenRotation,
            contentDescription = null,
            tint = Color(0xFF8AB4F8),
            modifier = Modifier.size(13.dp),
          )
          Text(
            text =
              if (uiState.orientationMode == OfflineLensOrientationMode.ALL_ANGLES) {
                stringResource(R.string.offline_lens_orientation_all_angles)
              } else {
                stringResource(R.string.offline_lens_orientation_auto)
              },
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
          )
        }
      }

      Surface(
        onClick = onToggleRegionTool,
        shape = CircleShape,
        color =
          if (uiState.isRegionToolActive || uiState.activeRegionNorm != null) Color(0xFF1E3A5F)
          else LENS_PILL_BG,
        border =
          BorderStroke(
            width = 1.dp,
            color =
              if (uiState.isRegionToolActive || uiState.activeRegionNorm != null) LENS_SELECTED_STROKE
              else Color.White.copy(alpha = 0.22f),
          ),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.CropFree,
            contentDescription = null,
            tint = LENS_SELECTED_STROKE,
            modifier = Modifier.size(13.dp),
          )
          Text(
            text = stringResource(R.string.offline_lens_region_lasso),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
          )
        }
      }

      Surface(
        shape = CircleShape,
        color = LENS_PILL_BG.copy(alpha = 0.78f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
      ) {
        val modelName = uiState.ocrModel?.name.orEmpty()
        val langBadgeText =
          when {
            modelName.contains("PP-OCRv6_tiny", ignoreCase = true) ->
              stringResource(R.string.offline_lens_49_langs_badge)
            modelName.contains("PP-OCRv6", ignoreCase = true) ->
              stringResource(R.string.offline_lens_50_langs_badge)
            else -> stringResource(R.string.offline_lens_109_langs_badge)
          }
        Text(
          text = langBadgeText,
          style = MaterialTheme.typography.labelSmall,
          color = Color.White.copy(alpha = 0.8f),
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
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

    // Interactive zoomable photo + highlight / style-matched inpainted overlay / lasso crop
    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
      OfflineLensInteractiveImageCanvas(
        bitmap = bitmap,
        blocks = uiState.spottedBlocks,
        overlayParagraphs = uiState.overlayParagraphs,
        selection = uiState.selection,
        speakingBlockId = uiState.speakingBlockId,
        showTranslatedOverlay = uiState.showTranslatedOverlay,
        isPeekingOriginal = isPeekingOriginal,
        isSplitCompareActive = isSplitCompareActive,
        splitFraction = splitFraction,
        onSplitFractionChanged = { splitFraction = it },
        isRegionToolActive = uiState.isRegionToolActive,
        activeRegionNorm = uiState.activeRegionNorm,
        onUpdateRegion = onUpdateRegion,
        onViewportChanged = onViewportChanged,
        onPeekOriginalChanged = { isPeekingOriginal = it },
        onTapPoint = onTapPoint,
        onDoubleTapPoint = onDoubleTapPoint,
        onUpdateSelection = onUpdateSelection,
        onClearSelection = onClearSelection,
      )

      // Top overlay compare + export pills when translated overlay is displayed
      if (uiState.showTranslatedOverlay && uiState.overlayParagraphs.isNotEmpty()) {
        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
        ) {
          Surface(
            shape = CircleShape,
            color = if (isPeekingOriginal) Color(0xFF1A73E8) else LENS_PILL_BG,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
            modifier =
              Modifier.pointerInput(Unit) {
                awaitEachGesture {
                  awaitFirstDown(requireUnconsumed = false)
                  isPeekingOriginal = true
                  waitForUpOrCancellation()
                  isPeekingOriginal = false
                }
              },
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(4.dp),
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Visibility,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(14.dp),
              )
              Text(
                text =
                  if (isPeekingOriginal) stringResource(R.string.offline_lens_peek_active)
                  else stringResource(R.string.offline_lens_peek_hold),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
              )
            }
          }

          Surface(
            onClick = { isSplitCompareActive = !isSplitCompareActive },
            shape = CircleShape,
            color = if (isSplitCompareActive) Color(0xFF1E3A5F) else LENS_PILL_BG,
            border =
              BorderStroke(
                1.dp,
                if (isSplitCompareActive) LENS_SELECTED_STROKE else Color.White.copy(alpha = 0.22f),
              ),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(4.dp),
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.Compare,
                contentDescription = null,
                tint = if (isSplitCompareActive) LENS_SELECTED_STROKE else Color.White,
                modifier = Modifier.size(14.dp),
              )
              Text(
                text = stringResource(R.string.offline_lens_split_compare),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
              )
            }
          }

          Surface(
            onClick = { if (!uiState.isExportingImage) onShareTranslatedPhoto() },
            shape = CircleShape,
            color = LENS_PILL_BG,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
            modifier = Modifier.size(30.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              if (uiState.isExportingImage) {
                CircularProgressIndicator(
                  color = Color.White,
                  strokeWidth = 2.dp,
                  modifier = Modifier.size(14.dp),
                )
              } else {
                Icon(
                  imageVector = Icons.Rounded.Share,
                  contentDescription = stringResource(R.string.offline_lens_share_translated),
                  tint = Color.White,
                  modifier = Modifier.size(15.dp),
                )
              }
            }
          }
        }
      } else if (uiState.isRegionToolActive && uiState.activeRegionNorm == null) {
        Surface(
          shape = CircleShape,
          color = LENS_PILL_BG,
          border = BorderStroke(1.dp, LENS_SELECTED_STROKE.copy(alpha = 0.7f)),
          modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
        ) {
          Text(
            text = stringResource(R.string.offline_lens_region_hint),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
          )
        }
      }

      if (isPeekingOriginal) {
        Surface(
          shape = CircleShape,
          color = Color(0xCC1A73E8),
          modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
        ) {
          Text(
            text = stringResource(R.string.offline_lens_peek_active),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
          )
        }
      }

      // Region quick-action pills (OCR region / Ask AI / Clear) when user selected an area
      if (uiState.activeRegionNorm != null) {
        Surface(
          shape = CircleShape,
          color = Color(0xF0182232),
          border = BorderStroke(1.dp, LENS_SELECTED_STROKE.copy(alpha = 0.8f)),
          shadowElevation = 6.dp,
          modifier =
            Modifier.align(Alignment.BottomCenter)
              .padding(
                bottom =
                  if (uiState.spottedBlocks.isNotEmpty() || uiState.rawFallbackText.isNotBlank()) 64.dp
                  else 12.dp
              ),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          ) {
            LensFloatingBarButton(
              icon = Icons.Rounded.AutoAwesome,
              label = stringResource(R.string.offline_lens_region_scan_ocr),
              onClick = onScanRegionOcr,
            )
            LensFloatingBarButton(
              icon = Icons.Rounded.Translate,
              label = stringResource(R.string.offline_lens_region_ask_ai),
              highlighted = true,
              onClick = {
                if (!uiState.isResultSheetExpanded) onToggleResultSheetExpanded()
                askAiFocusTrigger = System.currentTimeMillis()
              },
            )
            LensFloatingBarButton(
              icon = Icons.Rounded.Close,
              label = stringResource(R.string.offline_lens_region_clear),
              onClick = onClearRegion,
            )
          }
        }
      }

      // Google-Lens-style floating action bar at bottom of photo area
      if (uiState.spottedBlocks.isNotEmpty() || uiState.rawFallbackText.isNotBlank()) {
        val totalCharLen = uiState.spottedBlocks.sumOf { it.text.length }
        val allSelected =
          uiState.spottedBlocks.isNotEmpty() &&
            totalCharLen > 0 &&
            uiState.selectedCharCount >= totalCharLen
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

    // Collapsible bottom recognized text, translation, export & Ask AI panel
    if (
      uiState.spottedBlocks.isNotEmpty() ||
        uiState.rawFallbackText.isNotBlank() ||
        uiState.activeRegionNorm != null ||
        uiState.aiAnswerText.isNotBlank() ||
        uiState.isAskingAi
    ) {
      OfflineLensBottomResultPanel(
        uiState = uiState,
        askAiFocusTrigger = askAiFocusTrigger,
        onToggleExpanded = onToggleResultSheetExpanded,
        onCopyText = onCopyText,
        onListenText = onListenText,
        onOpenTargetLanguageSheet = onOpenTargetLanguageSheet,
        onSelectTranslatorModel = onSelectTranslatorModel,
        onToggleTranslatedOverlay = onToggleTranslatedOverlay,
        onTranslateNow = onTranslateAction,
        onShareTranslatedPhoto = onShareTranslatedPhoto,
        onSaveTranslatedPhoto = onSaveTranslatedPhoto,
        onSelectAiModel = onSelectAiModel,
        onAskAi = onAskAi,
        onStopAskAi = onStopAskAi,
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
  overlayParagraphs: List<InpaintedParagraphOverlay>,
  selection: LensTextSelection?,
  speakingBlockId: String?,
  showTranslatedOverlay: Boolean,
  isPeekingOriginal: Boolean,
  isSplitCompareActive: Boolean,
  splitFraction: Float,
  onSplitFractionChanged: (Float) -> Unit,
  isRegionToolActive: Boolean,
  activeRegionNorm: NormalizedRect?,
  onUpdateRegion: (NormalizedRect?) -> Unit,
  onViewportChanged: (NormalizedRect) -> Unit,
  onPeekOriginalChanged: (Boolean) -> Unit,
  onTapPoint: (Float, Float, Float) -> Unit,
  onDoubleTapPoint: (Float, Float, Float) -> Unit,
  onUpdateSelection: (LensTextSelection?) -> Unit,
  onClearSelection: () -> Unit,
) {
  if (bitmap.isRecycled) return
  var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
  var pan by remember(bitmap) { mutableStateOf(Offset.Zero) }
  var activeLoupeScreenPos by remember(bitmap) { mutableStateOf<Offset?>(null) }
  var activeLoupeNormPos by remember(bitmap) { mutableStateOf<Offset?>(null) }
  var lassoPointsNorm by remember(bitmap) { mutableStateOf<List<NormalizedPoint>>(emptyList()) }
  var lastTapTimeMs by remember(bitmap) { mutableLongStateOf(0L) }
  var lastTapScreenPos by remember(bitmap) { mutableStateOf(Offset.Zero) }
  val peekScope = rememberCoroutineScope()
  val textMeasurer = rememberTextMeasurer()

  BoxWithConstraints(
    modifier = Modifier.fillMaxSize().clipToBounds(),
    contentAlignment = Alignment.Center,
  ) {
    val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
    val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
    val density = LocalDensity.current
    val aspectRatio = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat()
    val imageRect =
      remember(bitmap.width, bitmap.height, containerW, containerH) {
        computeFitRect(
          srcWidth = bitmap.width.toFloat().coerceAtLeast(1f),
          srcHeight = bitmap.height.toFloat().coerceAtLeast(1f),
          dstWidth = containerW,
          dstHeight = containerH,
        )
      }

    val (highlights, handles) =
      remember(blocks, selection, aspectRatio) {
        OfflineLensSelectionHelper.computeHighlightsAndHandles(blocks, selection, aspectRatio)
      }

    val center = Offset(containerW * 0.5f, containerH * 0.5f)

    fun normToScreen(nx: Float, ny: Float): Offset {
      val canvasPt = Offset(imageRect.left + nx * imageRect.width, imageRect.top + ny * imageRect.height)
      return (canvasPt - center) * zoom + center + pan
    }

    fun screenToNorm(viewOffset: Offset, clampToImage: Boolean = false): Offset? {
      val untransformed = (viewOffset - center - pan) / zoom + center
      val nx = (untransformed.x - imageRect.left) / imageRect.width.coerceAtLeast(1f)
      val ny = (untransformed.y - imageRect.top) / imageRect.height.coerceAtLeast(1f)
      if (!clampToImage && (nx < -0.06f || nx > 1.06f || ny < -0.06f || ny > 1.06f)) return null
      return Offset(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
    }

    LaunchedEffect(zoom, pan, imageRect, containerW, containerH) {
      val tl = screenToNorm(Offset.Zero, clampToImage = true) ?: Offset.Zero
      val br = screenToNorm(Offset(containerW, containerH), clampToImage = true) ?: Offset(1f, 1f)
      onViewportChanged(
        NormalizedRect(
          left = minOf(tl.x, br.x).coerceIn(0f, 1f),
          top = minOf(tl.y, br.y).coerceIn(0f, 1f),
          right = maxOf(tl.x, br.x).coerceIn(0f, 1f),
          bottom = maxOf(tl.y, br.y).coerceIn(0f, 1f),
        )
      )
    }

    // Keep latest state in rememberUpdatedState so pointerInput never restarts mid-handle-drag.
    val currentBlocks by rememberUpdatedState(blocks)
    val currentSelection by rememberUpdatedState(selection)
    val currentHandles by rememberUpdatedState(handles)
    val currentZoom by rememberUpdatedState(zoom)
    val currentPan by rememberUpdatedState(pan)
    val currentIsRegionTool by rememberUpdatedState(isRegionToolActive)
    val currentShowOverlay by rememberUpdatedState(showTranslatedOverlay)
    val currentIsSplitActive by rememberUpdatedState(isSplitCompareActive)
    val onTapLatest by rememberUpdatedState(onTapPoint)
    val onDoubleTapLatest by rememberUpdatedState(onDoubleTapPoint)
    val onUpdateSelLatest by rememberUpdatedState(onUpdateSelection)
    val onClearSelLatest by rememberUpdatedState(onClearSelection)
    val onUpdateRegionLatest by rememberUpdatedState(onUpdateRegion)
    val onPeekLatest by rememberUpdatedState(onPeekOriginalChanged)

    val handleBulbDistPx = with(density) { 12.dp.toPx() }
    val handleHitRadiusPx = with(density) { 36.dp.toPx() }
    val doubleTapSlopPx = with(density) { 44.dp.toPx() }

    Box(
      modifier =
        Modifier.fillMaxSize().pointerInput(bitmap, imageRect) {
          awaitEachGesture {
            val firstDown = awaitFirstDown(requireUnconsumed = false)
            var totalDragDistance = 0f
            var isMultiTouch = false
            val downPos = firstDown.position
            val downTimeMs = System.currentTimeMillis()
            var didHoldPeek = false
            var peekTimerJob: kotlinx.coroutines.Job? = null

            fun liveNormToScreen(nx: Float, ny: Float): Offset {
              val canvasPt =
                Offset(imageRect.left + nx * imageRect.width, imageRect.top + ny * imageRect.height)
              return (canvasPt - center) * currentZoom + center + currentPan
            }

            fun liveScreenToNorm(viewOffset: Offset, clampToImage: Boolean): Offset? {
              val untransformed = (viewOffset - center - currentPan) / currentZoom + center
              val nx = (untransformed.x - imageRect.left) / imageRect.width.coerceAtLeast(1f)
              val ny = (untransformed.y - imageRect.top) / imageRect.height.coerceAtLeast(1f)
              if (!clampToImage && (nx < -0.06f || nx > 1.06f || ny < -0.06f || ny > 1.06f)) {
                return null
              }
              return Offset(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
            }

            fun rotatedBulbCenter(tipScreen: Offset, angleDeg: Float, sideSign: Float): Offset {
              val rad = angleDeg * (PI / 180.0)
              val dx = sideSign * handleBulbDistPx
              val dy = handleBulbDistPx
              val rx = (dx * cos(rad) - dy * sin(rad)).toFloat()
              val ry = (dx * sin(rad) + dy * cos(rad)).toFloat()
              return Offset(tipScreen.x + rx, tipScreen.y + ry)
            }

            val startNorm = liveScreenToNorm(downPos, clampToImage = currentIsRegionTool)

            if (currentIsRegionTool) {
              firstDown.consume()
              lassoPointsNorm =
                startNorm?.let { listOf(NormalizedPoint(it.x, it.y)) } ?: emptyList()
            }

            val activeHandles = currentHandles
            val activeSel = currentSelection
            var grabbedHandle: ActiveSelectionHandle? = null
            var fixedOtherCursor: LensTextCursor? = null
            var fingerToTipOffset = Offset.Zero

            if (!currentIsRegionTool && activeHandles != null && activeSel != null) {
              val startTip =
                liveNormToScreen(
                  activeHandles.startAnchorBottom.x,
                  activeHandles.startAnchorBottom.y,
                )
              val endTip =
                liveNormToScreen(
                  activeHandles.endAnchorBottom.x,
                  activeHandles.endAnchorBottom.y,
                )
              val startBulb = rotatedBulbCenter(startTip, activeHandles.startBaselineAngleDeg, -1f)
              val endBulb = rotatedBulbCenter(endTip, activeHandles.endBaselineAngleDeg, +1f)
              val distStart =
                minOf((downPos - startBulb).getDistance(), (downPos - startTip).getDistance())
              val distEnd =
                minOf((downPos - endBulb).getDistance(), (downPos - endTip).getDistance())

              if (distStart <= handleHitRadiusPx || distEnd <= handleHitRadiusPx) {
                if (distStart <= distEnd) {
                  grabbedHandle = ActiveSelectionHandle.START
                  fixedOtherCursor = activeSel.end
                  fingerToTipOffset = startTip - downPos
                } else {
                  grabbedHandle = ActiveSelectionHandle.END
                  fixedOtherCursor = activeSel.start
                  fingerToTipOffset = endTip - downPos
                }
                firstDown.consume()
                val loupeTip = downPos + fingerToTipOffset
                activeLoupeScreenPos = loupeTip
                activeLoupeNormPos = liveScreenToNorm(loupeTip, clampToImage = true)
              }
            }

            if (
              !currentIsRegionTool &&
                grabbedHandle == null &&
                currentShowOverlay &&
                !currentIsSplitActive
            ) {
              peekTimerJob =
                peekScope.launch {
                  kotlinx.coroutines.delay(230L)
                  didHoldPeek = true
                  onPeekLatest(true)
                }
            }

            val hitsTextDirectly =
              !currentIsRegionTool &&
                startNorm != null &&
                currentBlocks.any { block ->
                  block.orientedQuad().containsOrientedPoint(
                    startNorm.x,
                    startNorm.y,
                    padU = 0.04f,
                    padV = 0.24f,
                  )
                }
            var isSweepSelecting = false
            var sweepAnchorCursor: LensTextCursor? = null

            try {
              while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) break

                if (pressed.size >= 2) {
                  isMultiTouch = true
                  peekTimerJob?.cancel()
                  if (didHoldPeek) {
                    onPeekLatest(false)
                    didHoldPeek = false
                  }
                  lassoPointsNorm = emptyList()
                  grabbedHandle = null
                  isSweepSelecting = false
                  activeLoupeScreenPos = null
                  activeLoupeNormPos = null
                  val zoomChange = event.calculateZoom()
                  val panChange = event.calculatePan()
                  val nextZoom = (zoom * zoomChange).coerceIn(1f, 4.5f)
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
                    peekTimerJob?.cancel()
                    if (didHoldPeek) {
                      onPeekLatest(false)
                    }
                  }

                  if (currentIsRegionTool) {
                    val normPt = liveScreenToNorm(change.position, clampToImage = true)
                    if (normPt != null) {
                      val lastPt = lassoPointsNorm.lastOrNull()
                      if (
                        lastPt == null ||
                          hypot(normPt.x - lastPt.x, normPt.y - lastPt.y) > 0.008f
                      ) {
                        lassoPointsNorm = lassoPointsNorm + NormalizedPoint(normPt.x, normPt.y)
                      }
                    }
                    change.consume()
                  } else if (grabbedHandle != null && fixedOtherCursor != null) {
                    val targetTip = change.position + fingerToTipOffset
                    val targetNorm = liveScreenToNorm(targetTip, clampToImage = true)
                    if (targetNorm != null) {
                      val movedCursor =
                        OfflineLensSelectionHelper.findCursorAtPoint(
                          lines = currentBlocks,
                          px = targetNorm.x,
                          py = targetNorm.y,
                          aspectRatio = aspectRatio,
                        )
                      if (movedCursor != null) {
                        onUpdateSelLatest(LensTextSelection.normalized(fixedOtherCursor, movedCursor))
                      }
                      activeLoupeScreenPos = targetTip
                      activeLoupeNormPos = targetNorm
                    }
                    change.consume()
                  } else if (totalDragDistance > viewConfiguration.touchSlop && !didHoldPeek) {
                    val canSweep =
                      !isSweepSelecting &&
                        hitsTextDirectly &&
                        startNorm != null &&
                        (currentZoom <= 1.08f || (System.currentTimeMillis() - downTimeMs) >= 160L)
                    if (canSweep && startNorm != null) {
                      isSweepSelecting = true
                      sweepAnchorCursor =
                        OfflineLensSelectionHelper.findCursorAtPoint(
                          lines = currentBlocks,
                          px = startNorm.x,
                          py = startNorm.y,
                          aspectRatio = aspectRatio,
                        )
                    }

                    if (isSweepSelecting && sweepAnchorCursor != null) {
                      val targetNorm = liveScreenToNorm(change.position, clampToImage = true)
                      if (targetNorm != null) {
                        val focusCursor =
                          OfflineLensSelectionHelper.findCursorAtPoint(
                            lines = currentBlocks,
                            px = targetNorm.x,
                            py = targetNorm.y,
                            aspectRatio = aspectRatio,
                          )
                        if (focusCursor != null) {
                          onUpdateSelLatest(
                            LensTextSelection.normalized(sweepAnchorCursor!!, focusCursor)
                          )
                        }
                        activeLoupeScreenPos = change.position
                        activeLoupeNormPos = targetNorm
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
            } finally {
              peekTimerJob?.cancel()
              if (didHoldPeek) {
                onPeekLatest(false)
              }
            }

            if (currentIsRegionTool && !isMultiTouch) {
              val pts = lassoPointsNorm
              lassoPointsNorm = emptyList()
              if (pts.isNotEmpty()) {
                var minX = 1f
                var minY = 1f
                var maxX = 0f
                var maxY = 0f
                for (p in pts) {
                  minX = minOf(minX, p.x)
                  minY = minOf(minY, p.y)
                  maxX = maxOf(maxX, p.x)
                  maxY = maxOf(maxY, p.y)
                }
                if ((maxX - minX) < 0.04f && (maxY - minY) < 0.04f) {
                  val cx = (minX + maxX) * 0.5f
                  val cy = (minY + maxY) * 0.5f
                  minX = (cx - 0.18f).coerceIn(0f, 0.88f)
                  minY = (cy - 0.08f).coerceIn(0f, 0.90f)
                  maxX = (minX + 0.36f).coerceAtMost(1f)
                  maxY = (minY + 0.16f).coerceAtMost(1f)
                }
                onUpdateRegionLatest(NormalizedRect(minX, minY, maxX, maxY))
              }
              return@awaitEachGesture
            }

            activeLoupeScreenPos = null
            activeLoupeNormPos = null

            // Clean tap / double-tap when no drag occurred, no handle dragged, and not held to peek
            if (
              !isMultiTouch &&
                !didHoldPeek &&
                grabbedHandle == null &&
                !isSweepSelecting &&
                totalDragDistance <= viewConfiguration.touchSlop
            ) {
              val nowMs = System.currentTimeMillis()
              val isDoubleTap =
                nowMs - lastTapTimeMs <= 320L &&
                  (downPos - lastTapScreenPos).getDistance() <= doubleTapSlopPx
              if (startNorm != null && hitsTextDirectly) {
                if (isDoubleTap) {
                  onDoubleTapLatest(startNorm.x, startNorm.y, aspectRatio)
                  lastTapTimeMs = 0L
                } else {
                  onTapLatest(startNorm.x, startNorm.y, aspectRatio)
                  lastTapTimeMs = nowMs
                  lastTapScreenPos = downPos
                }
              } else if (!isDoubleTap) {
                onClearSelLatest()
                lastTapTimeMs = 0L
              }
            }
          }
        }
    ) {
      // Layer 1: Zoomable/pannable photo + oriented OCR highlights
      Box(
        modifier =
          Modifier.fillMaxSize().graphicsLayer {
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
          val selectedLinesMap = highlights.associateBy { it.lineIndex }

          val paragraphGroups = blocks.groupBy { it.paragraphId }
          for ((_, group) in paragraphGroups) {
            if (group.size >= 2) {
              var minX = 1f
              var minY = 1f
              var maxX = 0f
              var maxY = 0f
              for (line in group) {
                val r = line.boundingBox
                minX = minOf(minX, r.left)
                minY = minOf(minY, r.top)
                maxX = maxOf(maxX, r.right)
                maxY = maxOf(maxY, r.bottom)
              }
              val leftPx = imageRect.left + minX * imageRect.width - 3.dp.toPx()
              val topPx = imageRect.top + minY * imageRect.height - 2.dp.toPx()
              val rightPx = imageRect.left + maxX * imageRect.width + 3.dp.toPx()
              val bottomPx = imageRect.top + maxY * imageRect.height + 2.dp.toPx()
              drawRect(
                color = Color(0x388AB4F8),
                topLeft = Offset(leftPx, topPx),
                size = androidx.compose.ui.geometry.Size(rightPx - leftPx, bottomPx - topPx),
                style = Stroke(width = 0.8.dp.toPx()),
              )
            }
          }

          blocks.forEachIndexed { idx, block ->
            val isSpeakingThis = block.id == speakingBlockId
            val isHighlightedLine = idx in selectedLinesMap
            val oq = block.orientedQuad()
            val fullPath =
              Path().apply {
                oq.points().forEachIndexed { ptIdx, pt ->
                  val sx = imageRect.left + pt.x * imageRect.width
                  val sy = imageRect.top + pt.y * imageRect.height
                  if (ptIdx == 0) moveTo(sx, sy) else lineTo(sx, sy)
                }
                close()
              }

            if (isSpeakingThis) {
              drawPath(path = fullPath, color = Color(0x6634D399))
              drawPath(path = fullPath, color = LENS_SPEAKING_STROKE, style = Stroke(2.2.dp.toPx()))
            } else if (!isHighlightedLine) {
              drawPath(path = fullPath, color = LENS_UNSELECTED_FILL)
              drawPath(path = fullPath, color = LENS_UNSELECTED_STROKE, style = Stroke(0.9.dp.toPx()))
            } else {
              drawPath(path = fullPath, color = LENS_UNSELECTED_FILL)
            }
          }

          for (hl in highlights) {
            val subPath =
              Path().apply {
                hl.quad.points().forEachIndexed { ptIdx, pt ->
                  val sx = imageRect.left + pt.x * imageRect.width
                  val sy = imageRect.top + pt.y * imageRect.height
                  if (ptIdx == 0) moveTo(sx, sy) else lineTo(sx, sy)
                }
                close()
              }
            drawPath(path = subPath, color = LENS_SELECTED_FILL)
            drawPath(
              path = subPath,
              color = LENS_SELECTED_STROKE,
              style = Stroke(width = 1.8.dp.toPx()),
            )
          }

          // Active Region / Crop Scrim & Corner Brackets
          activeRegionNorm?.let { reg ->
            val rl = imageRect.left + reg.left * imageRect.width
            val rt = imageRect.top + reg.top * imageRect.height
            val rr = imageRect.left + reg.right * imageRect.width
            val rb = imageRect.top + reg.bottom * imageRect.height
            val scrim = Color(0x70000000)
            drawRect(scrim, topLeft = Offset.Zero, size = androidx.compose.ui.geometry.Size(size.width, rt))
            drawRect(scrim, topLeft = Offset(0f, rt), size = androidx.compose.ui.geometry.Size(rl, rb - rt))
            drawRect(scrim, topLeft = Offset(rr, rt), size = androidx.compose.ui.geometry.Size((size.width - rr).coerceAtLeast(0f), rb - rt))
            drawRect(scrim, topLeft = Offset(0f, rb), size = androidx.compose.ui.geometry.Size(size.width, (size.height - rb).coerceAtLeast(0f)))

            drawRoundRect(
              color = LENS_SELECTED_STROKE,
              topLeft = Offset(rl, rt),
              size = androidx.compose.ui.geometry.Size(rr - rl, rb - rt),
              cornerRadius = androidx.compose.ui.geometry.CornerRadius(10.dp.toPx()),
              style = Stroke(width = 2.dp.toPx()),
            )
          }

          // Freehand Circle-to-Search Lasso stroke while dragging
          if (lassoPointsNorm.size >= 2) {
            val lassoPath =
              Path().apply {
                lassoPointsNorm.forEachIndexed { ptIdx, pt ->
                  val sx = imageRect.left + pt.x * imageRect.width
                  val sy = imageRect.top + pt.y * imageRect.height
                  if (ptIdx == 0) moveTo(sx, sy) else lineTo(sx, sy)
                }
              }
            drawPath(
              path = lassoPath,
              color = Color(0x558AB4F8),
              style = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawPath(
              path = lassoPath,
              color = Color.White,
              style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
          }
        }
      }

      // Layer 1B: Style-matched Inpainted Paragraph Overlay (supports Hold-to-Peek + Split Compare)
      val overlayAlpha by
        animateFloatAsState(
          targetValue = if (showTranslatedOverlay && !isPeekingOriginal) 1f else 0f,
          label = "offlineLensOverlayAlpha",
        )
      if (overlayAlpha > 0.01f && overlayParagraphs.isNotEmpty()) {
        val splitClipShape =
          remember(isSplitCompareActive, splitFraction) {
            if (!isSplitCompareActive) null
            else
              GenericShape { size, _ ->
                val splitX = size.width * splitFraction.coerceIn(0.03f, 0.97f)
                moveTo(0f, 0f)
                lineTo(splitX, 0f)
                lineTo(splitX, size.height)
                lineTo(0f, size.height)
                close()
              }
          }
        Box(
          modifier =
            Modifier.fillMaxSize().let { base ->
              if (splitClipShape != null) base.clip(splitClipShape) else base
            }
        ) {
          Box(
            modifier =
              Modifier.fillMaxSize()
                .graphicsLayer {
                  scaleX = zoom
                  scaleY = zoom
                  translationX = pan.x
                  translationY = pan.y
                }
                .alpha(overlayAlpha)
          ) {
            for (overlay in overlayParagraphs) {
              val quad = overlay.quad
              val pTL =
                Offset(
                  imageRect.left + quad.tl.x * imageRect.width,
                  imageRect.top + quad.tl.y * imageRect.height,
                )
              val pTR =
                Offset(
                  imageRect.left + quad.tr.x * imageRect.width,
                  imageRect.top + quad.tr.y * imageRect.height,
                )
              val pBR =
                Offset(
                  imageRect.left + quad.br.x * imageRect.width,
                  imageRect.top + quad.br.y * imageRect.height,
                )
              val pBL =
                Offset(
                  imageRect.left + quad.bl.x * imageRect.width,
                  imageRect.top + quad.bl.y * imageRect.height,
                )

              val edgeW = hypot(pTR.x - pTL.x, pTR.y - pTL.y).coerceAtLeast(28f)
              val edgeH = hypot(pBL.x - pTL.x, pBL.y - pTL.y).coerceAtLeast(18f)
              val rawAngleDeg =
                (atan2((pTR.y - pTL.y).toDouble(), (pTR.x - pTL.x).toDouble()) * 180.0 / PI).toFloat()
              val isUpsideDown = abs(rawAngleDeg) > 105f
              val widthDp = with(density) { edgeW.toDp() }
              val heightDp = with(density) { edgeH.toDp() }
              val hPadPx = with(density) { 4.dp.toPx() }
              val vPadPx = with(density) { 2.dp.toPx() }
              val availWPx = (edgeW - hPadPx * 2f).roundToInt().coerceAtLeast(12)
              val availHPx = (edgeH - vPadPx * 2f).roundToInt().coerceAtLeast(10)

              val fittedSp =
                rememberAutoFittedFontSizeSp(
                  textMeasurer = textMeasurer,
                  text = overlay.translatedText,
                  maxWidthPx = availWPx,
                  maxHeightPx = availHPx,
                  maxSp = (heightDp.value * 0.60f).coerceIn(10f, 22f),
                )

              val boxOffset =
                if (!isUpsideDown) {
                  IntOffset(pTL.x.roundToInt(), pTL.y.roundToInt())
                } else {
                  val cx = (pTL.x + pTR.x + pBR.x + pBL.x) * 0.25f
                  val cy = (pTL.y + pTR.y + pBR.y + pBL.y) * 0.25f
                  IntOffset((cx - edgeW * 0.5f).roundToInt(), (cy - edgeH * 0.5f).roundToInt())
                }
              val displayAngle =
                when {
                  !isUpsideDown -> rawAngleDeg
                  rawAngleDeg > 0f -> rawAngleDeg - 180f
                  else -> rawAngleDeg + 180f
                }
              val fillColor = Color(overlay.backdropColorArgb)
              val inkColor = Color(overlay.textColorArgb)

              Box(
                contentAlignment = Alignment.CenterStart,
                modifier =
                  Modifier.offset { boxOffset }
                    .graphicsLayer {
                      transformOrigin =
                        if (isUpsideDown) TransformOrigin.Center else TransformOrigin(0f, 0f)
                      rotationZ = displayAngle
                    }
                    .size(width = widthDp, height = heightDp)
                    .background(fillColor.copy(alpha = 0.42f), RoundedCornerShape(7.dp))
                    .padding(1.5.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(fillColor.copy(alpha = 0.95f))
                    .padding(horizontal = 3.dp, vertical = 1.dp),
              ) {
                Text(
                  text = overlay.translatedText,
                  color = inkColor,
                  fontSize = fittedSp.sp,
                  lineHeight = (fittedSp * 1.12f).sp,
                )
              }
            }
          }
        }
      }

      // Layer 1C: Interactive draggable vertical Before/After wipe bar when Split Compare is on
      if (
        showTranslatedOverlay &&
          isSplitCompareActive &&
          !isPeekingOriginal &&
          overlayParagraphs.isNotEmpty()
      ) {
        val barX = (containerW * splitFraction.coerceIn(0.04f, 0.96f)).roundToInt()
        Box(
          modifier =
            Modifier.offset { IntOffset((barX - with(density) { 18.dp.roundToPx() }), 0) }
              .width(36.dp)
              .fillMaxHeight()
              .pointerInput(containerW) {
                detectHorizontalDragGestures { change, dragAmount ->
                  change.consume()
                  val next = (splitFraction + dragAmount / containerW).coerceIn(0.04f, 0.96f)
                  onSplitFractionChanged(next)
                }
              },
          contentAlignment = Alignment.Center,
        ) {
          Box(modifier = Modifier.width(2.dp).fillMaxHeight().background(Color.White.copy(alpha = 0.9f)))
          Surface(
            shape = CircleShape,
            color = Color(0xEC1F2126),
            border = BorderStroke(1.5.dp, Color.White),
            shadowElevation = 6.dp,
            modifier = Modifier.size(30.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Rounded.Compare,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
              )
            }
          }
        }
      }

      // Layer 2: Fixed-dp screen-space Google Lens Start/End teardrop selection handles
      if (handles != null && !isRegionToolActive) {
        Canvas(modifier = Modifier.fillMaxSize()) {
          val startTip = normToScreen(handles.startAnchorBottom.x, handles.startAnchorBottom.y)
          val endTip = normToScreen(handles.endAnchorBottom.x, handles.endAnchorBottom.y)
          val r = 11.dp.toPx()

          // Start teardrop handle (tip at startTip, bulb down-left in baseline frame)
          rotate(degrees = handles.startBaselineAngleDeg, pivot = startTip) {
            val startTeardrop =
              Path().apply {
                moveTo(startTip.x, startTip.y)
                lineTo(startTip.x - r, startTip.y)
                arcTo(
                  rect = Rect(startTip.x - 2f * r, startTip.y, startTip.x, startTip.y + 2f * r),
                  startAngleDegrees = -90f,
                  sweepAngleDegrees = -270f,
                  forceMoveTo = false,
                )
                close()
              }
            drawPath(path = startTeardrop, color = Color(0xFF1A73E8))
            drawPath(
              path = startTeardrop,
              color = Color.White.copy(alpha = 0.92f),
              style = Stroke(width = 1.6.dp.toPx()),
            )
          }

          // End teardrop handle (tip at endTip, bulb down-right in baseline frame)
          rotate(degrees = handles.endBaselineAngleDeg, pivot = endTip) {
            val endTeardrop =
              Path().apply {
                moveTo(endTip.x, endTip.y)
                lineTo(endTip.x, endTip.y + r)
                arcTo(
                  rect = Rect(endTip.x, endTip.y, endTip.x + 2f * r, endTip.y + 2f * r),
                  startAngleDegrees = 180f,
                  sweepAngleDegrees = -270f,
                  forceMoveTo = false,
                )
                close()
              }
            drawPath(path = endTeardrop, color = Color(0xFF1A73E8))
            drawPath(
              path = endTeardrop,
              color = Color.White.copy(alpha = 0.92f),
              style = Stroke(width = 1.6.dp.toPx()),
            )
          }
        }
      }

      // Layer 3: Precision circular Magnifier Loupe while dragging handles or sweeping text
      val loupeScreen = activeLoupeScreenPos
      val loupeNorm = activeLoupeNormPos
      if (loupeScreen != null && loupeNorm != null) {
        val loupeSize = 84.dp
        val loupeHalfPx = with(density) { (loupeSize * 0.5f).toPx() }
        val offsetUpPx = with(density) { 98.dp.toPx() }
        val leftPx = (loupeScreen.x - loupeHalfPx).roundToInt().coerceIn(8, (containerW - loupeHalfPx * 2f - 8f).roundToInt().coerceAtLeast(8))
        val topPx = (loupeScreen.y - offsetUpPx).roundToInt().coerceAtLeast(8)
        val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }

        Surface(
          shape = CircleShape,
          shadowElevation = 10.dp,
          border = BorderStroke(2.5.dp, Color(0xFF8AB4F8)),
          color = Color.Black,
          modifier = Modifier.offset { IntOffset(leftPx, topPx) }.size(loupeSize),
        ) {
          Canvas(modifier = Modifier.fillMaxSize()) {
            val cropSpanPx = (minOf(bitmap.width, bitmap.height) * 0.14f).roundToInt().coerceAtLeast(32)
            val halfSpan = cropSpanPx / 2
            val cx = (loupeNorm.x * bitmap.width).roundToInt().coerceIn(0, bitmap.width - 1)
            val cy = (loupeNorm.y * bitmap.height).roundToInt().coerceIn(0, bitmap.height - 1)
            val srcLeft = (cx - halfSpan).coerceIn(0, (bitmap.width - cropSpanPx).coerceAtLeast(0))
            val srcTop = (cy - halfSpan).coerceIn(0, (bitmap.height - cropSpanPx).coerceAtLeast(0))
            val srcW = minOf(cropSpanPx, bitmap.width - srcLeft).coerceAtLeast(1)
            val srcH = minOf(cropSpanPx, bitmap.height - srcTop).coerceAtLeast(1)

            drawImage(
              image = imageBitmap,
              srcOffset = IntOffset(srcLeft, srcTop),
              srcSize = IntSize(srcW, srcH),
              dstOffset = IntOffset.Zero,
              dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            )
            val midX = size.width * 0.5f
            val midY = size.height * 0.5f
            drawLine(
              color = Color(0xCC8AB4F8),
              start = Offset(midX, midY - 12.dp.toPx()),
              end = Offset(midX, midY + 12.dp.toPx()),
              strokeWidth = 1.5.dp.toPx(),
            )
            drawLine(
              color = Color(0xCC8AB4F8),
              start = Offset(midX - 12.dp.toPx(), midY),
              end = Offset(midX + 12.dp.toPx(), midY),
              strokeWidth = 1.5.dp.toPx(),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun rememberAutoFittedFontSizeSp(
  textMeasurer: androidx.compose.ui.text.TextMeasurer,
  text: String,
  maxWidthPx: Int,
  maxHeightPx: Int,
  maxSp: Float,
): Float =
  remember(text, maxWidthPx, maxHeightPx, maxSp) {
    val minSp = 5.5f
    var lo = minSp
    var hi = maxSp.coerceAtLeast(minSp + 0.5f)
    var best = minSp
    val safeW = maxWidthPx.coerceAtLeast(12)
    val safeH = maxHeightPx.coerceAtLeast(10)
    for (i in 0 until 9) {
      val mid = (lo + hi) * 0.5f
      val res =
        textMeasurer.measure(
          text = text,
          style = TextStyle(fontSize = mid.sp, lineHeight = (mid * 1.12f).sp),
          constraints = Constraints(maxWidth = safeW),
        )
      if (res.size.height <= safeH && !res.didOverflowWidth) {
        best = mid
        lo = mid
      } else {
        hi = mid
      }
    }
    best
  }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfflineLensBottomResultPanel(
  uiState: OfflineLensUiState,
  askAiFocusTrigger: Long,
  onToggleExpanded: () -> Unit,
  onCopyText: (String) -> Unit,
  onListenText: (String) -> Unit,
  onOpenTargetLanguageSheet: () -> Unit,
  onSelectTranslatorModel: (com.google.ai.edge.gallery.data.Model) -> Unit,
  onToggleTranslatedOverlay: (Boolean) -> Unit,
  onTranslateNow: () -> Unit,
  onShareTranslatedPhoto: () -> Unit,
  onSaveTranslatedPhoto: () -> Unit,
  onSelectAiModel: (com.google.ai.edge.gallery.data.Model) -> Unit,
  onAskAi: (String) -> Unit,
  onStopAskAi: () -> Unit,
  onChooseTtsModel: () -> Unit,
  onChooseOcrModel: () -> Unit,
) {
  var showTranslatorMenu by remember { mutableStateOf(false) }
  var showAiModelMenu by remember { mutableStateOf(false) }
  var askPromptDraft by remember(uiState.aiPromptText) { mutableStateOf(uiState.aiPromptText) }
  val panelScrollState = rememberScrollState()

  LaunchedEffect(askAiFocusTrigger) {
    if (askAiFocusTrigger > 0L) {
      panelScrollState.animateScrollTo(panelScrollState.maxValue)
    }
  }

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
              .heightIn(max = 330.dp)
              .verticalScroll(panelScrollState),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          if (uiState.activeTextForActions.isNotBlank()) {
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

            if (
              uiState.totalParagraphsCount > uiState.translatedParagraphsCount &&
                uiState.translatedParagraphsCount > 0
            ) {
              Text(
                text =
                  stringResource(
                    R.string.offline_lens_paragraphs_progress,
                    uiState.translatedParagraphsCount,
                    uiState.totalParagraphsCount,
                  ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
              )
            }

            if (uiState.overlayParagraphs.isNotEmpty()) {
              Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
              ) {
                OutlinedButton(
                  onClick = onShareTranslatedPhoto,
                  enabled = !uiState.isExportingImage,
                  contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                  modifier = Modifier.weight(1f),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(stringResource(R.string.offline_lens_share_translated))
                }
                FilledTonalButton(
                  onClick = onSaveTranslatedPhoto,
                  enabled = !uiState.isExportingImage,
                  contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                  modifier = Modifier.weight(1f),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(stringResource(R.string.offline_lens_save_translated))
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

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
          }

          // Ask About This Image / Selection ("Circle to Search" Q&A bar)
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = stringResource(R.string.offline_lens_ask_ai_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
              )
              Spacer(modifier = Modifier.weight(1f))

              if (uiState.availableAiModels.isNotEmpty()) {
                Box {
                  Surface(
                    onClick = { showAiModelMenu = true },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                  ) {
                    Row(
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(4.dp),
                      modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                      val chosenAi = uiState.selectedAiModel
                      Text(
                        text = chosenAi?.name ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                      chosenAi?.let { model ->
                        Text(
                          text =
                            if (isOfflineLensVisionAiModel(model)) {
                              stringResource(R.string.offline_lens_ask_ai_vision_badge)
                            } else {
                              stringResource(R.string.offline_lens_ask_ai_text_badge)
                            },
                          style = MaterialTheme.typography.labelSmall,
                          color = MaterialTheme.colorScheme.primary,
                          fontWeight = FontWeight.SemiBold,
                        )
                      }
                      Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                      )
                    }
                  }
                  DropdownMenu(
                    expanded = showAiModelMenu,
                    onDismissRequest = { showAiModelMenu = false },
                  ) {
                    uiState.availableAiModels.forEach { candidate ->
                      DropdownMenuItem(
                        text = {
                          val kind =
                            if (isOfflineLensVisionAiModel(candidate)) {
                              stringResource(R.string.offline_lens_ask_ai_vision_badge)
                            } else {
                              stringResource(R.string.offline_lens_ask_ai_text_badge)
                            }
                          Text("${candidate.name} ($kind)")
                        },
                        onClick = {
                          onSelectAiModel(candidate)
                          showAiModelMenu = false
                        },
                      )
                    }
                  }
                }
              }
            }

            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              val previewBmp = uiState.regionCropPreviewBitmap
              if (previewBmp != null && !previewBmp.isRecycled) {
                Image(
                  bitmap = previewBmp.asImageBitmap(),
                  contentDescription = null,
                  contentScale = ContentScale.Crop,
                  modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)),
                )
              }
              Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
              ) {
                Text(
                  text =
                    if (uiState.activeRegionNorm != null) {
                      stringResource(R.string.offline_lens_ask_ai_region_scope)
                    } else {
                      stringResource(R.string.offline_lens_ask_ai_full_scope)
                    },
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
              }
            }

            if (uiState.availableAiModels.isEmpty()) {
              Text(
                text = stringResource(R.string.offline_lens_ask_ai_no_model_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            } else {
              val quickChips =
                listOf(
                  stringResource(R.string.offline_lens_chip_explain),
                  stringResource(R.string.offline_lens_chip_summarize),
                  stringResource(R.string.offline_lens_chip_solve_math),
                  stringResource(R.string.offline_lens_chip_extract_table),
                )
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                quickChips.forEach { chipLabel ->
                  AssistChip(
                    onClick = {
                      askPromptDraft = chipLabel
                      onAskAi(chipLabel)
                    },
                    enabled = !uiState.isAskingAi,
                    label = { Text(chipLabel, style = MaterialTheme.typography.labelSmall) },
                  )
                }
              }

              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
              ) {
                OutlinedTextField(
                  value = askPromptDraft,
                  onValueChange = { askPromptDraft = it },
                  placeholder = { Text(stringResource(R.string.offline_lens_ask_ai_hint)) },
                  singleLine = true,
                  shape = RoundedCornerShape(14.dp),
                  modifier = Modifier.weight(1f),
                )
                Surface(
                  onClick = {
                    if (uiState.isAskingAi) {
                      onStopAskAi()
                    } else if (askPromptDraft.isNotBlank()) {
                      onAskAi(askPromptDraft)
                    }
                  },
                  enabled = uiState.isAskingAi || askPromptDraft.isNotBlank(),
                  shape = CircleShape,
                  color =
                    if (uiState.isAskingAi) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(44.dp),
                ) {
                  Box(contentAlignment = Alignment.Center) {
                    Icon(
                      imageVector =
                        if (uiState.isAskingAi) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward,
                      contentDescription =
                        if (uiState.isAskingAi) stringResource(R.string.offline_lens_ask_ai_stop)
                        else stringResource(R.string.offline_lens_ask_ai_send),
                      tint =
                        if (uiState.isAskingAi) MaterialTheme.colorScheme.onError
                        else MaterialTheme.colorScheme.onPrimary,
                      modifier = Modifier.size(20.dp),
                    )
                  }
                }
              }

              if (uiState.isAskingAi || uiState.aiAnswerText.isNotBlank()) {
                Surface(
                  shape = RoundedCornerShape(14.dp),
                  color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.35f),
                  border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    Row(
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                      Text(
                        text = stringResource(R.string.offline_lens_ai_answer_title),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.tertiary,
                      )
                      if (uiState.isAskingAi) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(12.dp))
                      }
                    }
                    if (uiState.aiAnswerText.isNotBlank()) {
                      SelectionContainer {
                        Text(
                          text = uiState.aiAnswerText,
                          style = MaterialTheme.typography.bodyMedium,
                          color = MaterialTheme.colorScheme.onSurface,
                        )
                      }
                      Row(
                        horizontalArrangement = Arrangement.End,
                        modifier = Modifier.fillMaxWidth(),
                      ) {
                        TextButton(
                          onClick = { onCopyText(uiState.aiAnswerText) },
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
                          onClick = { onListenText(uiState.aiAnswerText) },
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
