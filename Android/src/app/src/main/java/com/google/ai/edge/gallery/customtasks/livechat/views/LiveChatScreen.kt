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

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.ShortText
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.StopScreenShare
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SubtitlesOff
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatAudioRoute
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatAudioRoutePreference
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatBargeInSensitivity
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatInitStepStatus
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatScreenShareHelper
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatSilenceEndpointDetector
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatSpokenHighlightMatcher
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTurn
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatUiState
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVisionAttachmentSource
import com.google.ai.edge.gallery.customtasks.livechat.models.MAX_LIVE_CHAT_TTS_SPEED
import com.google.ai.edge.gallery.customtasks.livechat.models.MIN_LIVE_CHAT_TTS_SPEED
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.livechat.models.liveChatInitSteps
import com.google.ai.edge.gallery.customtasks.livechat.models.normalizeLiveChatTtsSpeed
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.LiveChatViewModel
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.getLanguageName
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toLocale
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.TtsVoice
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import com.google.ai.edge.gallery.ui.common.CameraAccessDeniedOverlay
import com.google.ai.edge.gallery.ui.common.LiveCameraView
import com.google.ai.edge.gallery.ui.common.OnAppBackgroundedEffect
import com.google.ai.edge.gallery.ui.common.PermissionAccessKind
import com.google.ai.edge.gallery.ui.common.RotationalLoader
import com.google.ai.edge.gallery.ui.common.asr.AsrWaveformBars
import com.google.ai.edge.gallery.ui.common.chat.FullScreenImageViewerDialog
import com.google.ai.edge.gallery.ui.common.chat.MessageBubbleShape
import com.google.ai.edge.gallery.ui.common.rememberOpenAppPermissionSettings
import com.google.ai.edge.gallery.ui.common.rememberPermissionAccessState
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull

private const val CAMERA_FEED_PREFERRED_SIZE = 640
private const val HIGHLIGHT_SCROLL_ANIMATION_MS = 240
private const val HIGHLIGHT_TARGET_TOP_FRACTION = 0.30f
private const val TRANSCRIBING_TARGET_TOP_FRACTION = 0.55f
private const val MIC_SOUND_DETECTION_THRESHOLD = 0.06f

private data class LiveChatRevealScrollRequest(
  val resolveBoundsInRoot: () -> Pair<Float, Float>?,
  val targetTopFraction: Float,
  val scrollToIndexIfOffscreen: Int? = null,
)

/** Main full-duplex voice & optional camera screen for Live Chat. */
@Composable
fun LiveChatScreen(
  selectedModel: Model,
  isModelReady: Boolean,
  bottomPadding: Dp,
  uiState: LiveChatUiState,
  viewModel: LiveChatViewModel,
  onChooseAsrModel: () -> Unit = {},
) {
  val context = LocalContext.current
  val micPermission = rememberPermissionAccessState(PermissionAccessKind.MICROPHONE)
  val cameraPermission = rememberPermissionAccessState(PermissionAccessKind.CAMERA)
  val openMicPermissionSettings = rememberOpenAppPermissionSettings(PermissionAccessKind.MICROPHONE)

  var showTextInput by rememberSaveable { mutableStateOf(false) }
  var showSubtitles by rememberSaveable { mutableStateOf(true) }
  var showAsrLanguageSheet by rememberSaveable { mutableStateOf(false) }
  var viewerImages by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
  var viewerInitialIndex by remember { mutableIntStateOf(0) }
  var textDraft by rememberSaveable { mutableStateOf("") }
  var isCameraDeniedInView by remember { mutableStateOf(false) }
  var autoStartedForModel by remember { mutableStateOf(false) }
  val isCameraActive =
    selectedModel.supportImage && uiState.isCameraEnabled && !uiState.isScreenShareEnabled
  val isScreenShareActive = selectedModel.supportImage && uiState.isScreenShareEnabled
  val showChatBubbles = !isCameraActive || showSubtitles

  val projectionManager = remember {
    context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
  }

  val screenCaptureLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val data = result.data
      if (result.resultCode == Activity.RESULT_OK && data != null) {
        viewModel.onScreenShareConsentGranted(result.resultCode, data)
      } else {
        viewModel.setAwaitingScreenShareConsent(false)
      }
    }

  val overlayPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
      viewModel.refreshScreenSharePermissions()
    }

  fun launchScreenShareFlow() {
    val startCapture = {
      viewModel.setAwaitingScreenShareConsent(true)
      screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
    }
    if (!micPermission.isGranted) {
      micPermission.requestOrRun { startCapture() }
    } else {
      startCapture()
    }
  }

  LaunchedEffect(uiState.isCameraEnabled) {
    if (!uiState.isCameraEnabled) {
      showSubtitles = true
    }
  }

  val snackbarHostState = remember { SnackbarHostState() }

  val isSubsystemsReady =
    isModelReady &&
      uiState.asrReadiness == SpeechEngineReadiness.READY &&
      uiState.ttsReadiness == SpeechEngineReadiness.READY

  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    viewModel.onScreenResume()
  }

  OnAppBackgroundedEffect {
    viewModel.onAppBackgrounded()
  }

  // Request mic permission / auto-start hands-free session once subsystems finish warming.
  LaunchedEffect(isSubsystemsReady, micPermission.isGranted) {
    if (isSubsystemsReady && micPermission.isGranted && !autoStartedForModel) {
      autoStartedForModel = true
      if (!uiState.isLiveSessionActive && !uiState.hasSpeechEngineError) {
        viewModel.startOrResumeLiveSession()
      }
    }
  }

  // Greet the user aloud once the page is ready. Deferred until the TTS engine is warmed up so the
  // greeting never competes with the initialization overlay; guarded in the ViewModel so returning
  // from the background or re-warming an engine does not repeat it.
  LaunchedEffect(isSubsystemsReady) {
    if (isSubsystemsReady && !uiState.hasSpeechEngineError) {
      viewModel.playEntryGreeting()
    }
  }

  LaunchedEffect(uiState.errorMessage) {
    val msg = uiState.errorMessage
    if (!msg.isNullOrBlank()) {
      snackbarHostState.showSnackbar(msg)
      viewModel.clearErrorMessage()
    }
  }

  val transcriptListState = rememberLazyListState()
  var transcriptListCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
  var autoFollowSpokenLine by remember { mutableStateOf(true) }
  val revealScrollRequests = remember { Channel<LiveChatRevealScrollRequest>(Channel.CONFLATED) }
  val density = LocalDensity.current
  val highlightBottomMarginPx = remember(density) { with(density) { 24.dp.toPx() } }
  val highlightTopMarginPx = remember(density) { with(density) { 8.dp.toPx() } }
  var editingUserTurn by remember { mutableStateOf<LiveChatTurn?>(null) }
  var editTurnDraft by remember { mutableStateOf("") }

  val hasStreamingAssistant =
    uiState.isRunningInference &&
      (uiState.isWaitingForFirstToken || uiState.assistantDialogue.isNotBlank())
  val activeSpokenTurnId =
    if (uiState.isSpeakingTts && uiState.activeSpokenText.isNotBlank()) {
      uiState.replayingTurnId
        ?: if (hasStreamingAssistant) {
          "streaming_assistant"
        } else {
          uiState.turns.lastOrNull()?.takeIf { !it.isUser }?.id
        }
    } else {
      null
    }

  LaunchedEffect(activeSpokenTurnId) {
    autoFollowSpokenLine = true
  }

  LaunchedEffect(uiState.liveTranscript.isNotBlank()) {
    if (uiState.liveTranscript.isNotBlank()) {
      autoFollowSpokenLine = true
    }
  }

  val transcriptUserScrollConnection =
    remember(transcriptListState) {
      object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
          if (source == NestedScrollSource.UserInput && available.y != 0f) {
            autoFollowSpokenLine = false
          }
          return Offset.Zero
        }
      }
    }

  LaunchedEffect(transcriptListState) {
    for (request in revealScrollRequests) {
      if (!autoFollowSpokenLine) continue
      val targetIndex = request.scrollToIndexIfOffscreen
      if (targetIndex != null && targetIndex >= 0) {
        val lastVisibleIndex =
          transcriptListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        if (targetIndex > lastVisibleIndex) {
          transcriptListState.animateScrollToItem(targetIndex)
        }
      }
      // Wait a composition/layout frame so live coordinates reflect any newly inserted item or scroll.
      withFrameNanos {}
      val listCoords = transcriptListCoordinates ?: continue
      if (!listCoords.isAttached) continue
      val bounds = request.resolveBoundsInRoot() ?: continue
      val viewportTopY = listCoords.positionInRoot().y
      val viewportBottomY = viewportTopY + listCoords.size.height.toFloat()
      val deltaPx =
        LiveChatSpokenHighlightMatcher.computeHighlightScrollDeltaPx(
          lineTopY = bounds.first,
          lineBottomY = bounds.second,
          viewportTopY = viewportTopY,
          viewportBottomY = viewportBottomY,
          bottomMarginPx = highlightBottomMarginPx,
          topMarginPx = highlightTopMarginPx,
          targetTopFraction = request.targetTopFraction,
        )
      if (abs(deltaPx) > 1f) {
        transcriptListState.animateScrollBy(
          value = deltaPx,
          animationSpec =
            tween(
              durationMillis = HIGHLIGHT_SCROLL_ANIMATION_MS,
              easing = FastOutSlowInEasing,
            ),
        )
      }
    }
  }

  val displayTranscriptItemsCount =
    uiState.turns.size +
      (if (hasStreamingAssistant) 1 else 0) +
      (if (uiState.liveTranscript.isNotBlank()) 1 else 0)

  var previousDisplayCount by remember { mutableIntStateOf(0) }
  LaunchedEffect(showChatBubbles, displayTranscriptItemsCount) {
    if (displayTranscriptItemsCount > previousDisplayCount) {
      autoFollowSpokenLine = true
    }
    previousDisplayCount = displayTranscriptItemsCount
    if (showChatBubbles && displayTranscriptItemsCount > 0 && autoFollowSpokenLine) {
      val targetIndex = displayTranscriptItemsCount - 1
      revealScrollRequests.trySend(
        LiveChatRevealScrollRequest(
          scrollToIndexIfOffscreen = targetIndex,
          targetTopFraction = TRANSCRIBING_TARGET_TOP_FRACTION,
          resolveBoundsInRoot = {
            val itemInfo =
              transcriptListState.layoutInfo.visibleItemsInfo.firstOrNull {
                it.index == targetIndex
              }
            val listCoords = transcriptListCoordinates
            if (itemInfo != null && listCoords != null && listCoords.isAttached) {
              val listTop = listCoords.positionInRoot().y
              val itemTop = listTop + itemInfo.offset.toFloat()
              val itemBottom = itemTop + itemInfo.size.toFloat()
              val approxLineTop = maxOf(itemTop, itemBottom - 48f)
              approxLineTop to itemBottom
            } else {
              null
            }
          },
        )
      )
    }
  }

  Scaffold(
    snackbarHost = { SnackbarHost(snackbarHostState) },
    containerColor = Color.Transparent,
  ) { innerPadding ->
    Box(
      modifier =
        Modifier.fillMaxSize()
          .background(
            Brush.verticalGradient(
              colors =
                listOf(
                  MaterialTheme.colorScheme.surface,
                  MaterialTheme.colorScheme.surfaceContainerLow,
                )
            )
          )
    ) {
      // Optional live camera backdrop when vision-capable model is selected and enabled.
      if (isCameraActive) {
        val cameraSelector =
          if (uiState.useFrontCamera) {
            CameraSelector.DEFAULT_FRONT_CAMERA
          } else {
            CameraSelector.DEFAULT_BACK_CAMERA
          }
        val latestLiveBitmapRef = remember { AtomicReference<Bitmap?>(null) }
        DisposableEffect(cameraSelector) {
          onDispose {
            latestLiveBitmapRef.set(null)
            viewModel.updateLatestCameraBitmap(null)
          }
        }
        LiveCameraView(
          modifier = Modifier.fillMaxSize(),
          preferredSize = CAMERA_FEED_PREFERRED_SIZE,
          cameraSelector = cameraSelector,
          isPaused = false,
          fallBackToAvailableCamera = true,
          skipFramesWhilePaused = true,
          onBitmap = { bitmap, imageProxy ->
            try {
              latestLiveBitmapRef.set(bitmap)
              viewModel.updateLatestCameraBitmap(bitmap)
            } finally {
              imageProxy.close()
            }
          },
          onPermissionDeniedChanged = { denied -> isCameraDeniedInView = denied },
          permissionDeniedContent = { CameraAccessDeniedOverlay(modifier = Modifier.fillMaxSize()) },
        )
        Box(
          modifier =
            Modifier.fillMaxSize()
              .background(
                Brush.verticalGradient(
                  colors =
                    listOf(
                      Color.Black.copy(alpha = 0.55f),
                      Color.Black.copy(alpha = 0.25f),
                      Color.Black.copy(alpha = 0.72f),
                    )
                )
              )
        )
      }

      Column(
        modifier =
          Modifier.fillMaxSize()
            .padding(top = innerPadding.calculateTopPadding())
            .padding(bottom = bottomPadding)
            .imePadding()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        // Microphone permission gate or live scrollable conversation transcript.
        if (!micPermission.isGranted && isSubsystemsReady) {
          Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center,
          ) {
            LiveChatMicPermissionCard(
              isDenied = micPermission.isDenied,
              onRequestMic = {
                if (micPermission.isDenied) {
                  openMicPermissionSettings()
                } else {
                  micPermission.requestOrRun { viewModel.startOrResumeLiveSession() }
                }
              },
            )
          }
        } else {
          AnimatedVisibility(visible = isScreenShareActive) {
            LiveChatScreenShareBanner(
              previewBitmap = uiState.latestScreenCapturePreview,
              lastCapturedAtMs = uiState.lastScreenCapturedAtMs,
              hasOverlayPermission = uiState.hasOverlayPermission,
              onEnableFloatingPill = {
                val overlayIntent =
                  Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                  )
                overlayPermissionLauncher.launch(overlayIntent)
              },
              onStopScreenShare = { viewModel.stopScreenShare() },
            )
          }

          Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            androidx.compose.animation.AnimatedVisibility(
              visible = showChatBubbles,
              enter = fadeIn(),
              exit = fadeOut(),
              modifier = Modifier.fillMaxSize(),
            ) {
              LazyColumn(
                state = transcriptListState,
                modifier =
                  Modifier.fillMaxSize()
                    .nestedScroll(transcriptUserScrollConnection)
                    .onGloballyPositioned { transcriptListCoordinates = it },
                contentPadding = PaddingValues(top = 8.dp, bottom = 56.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                itemsIndexed(items = uiState.turns, key = { _, turn -> turn.id }) { turnIdx, turn ->
                  val isActiveSpokenTurn = turn.id == activeSpokenTurnId
                  LiveChatTranscriptBubble(
                    turn = turn,
                    overCamera = isCameraActive,
                    isReplaying = uiState.replayingTurnId == turn.id,
                    actionsEnabled = !uiState.isRunningInference,
                    activeSpokenText = if (isActiveSpokenTurn) uiState.activeSpokenText else "",
                    activeSpokenWordIndex =
                      if (isActiveSpokenTurn) uiState.activeSpokenWordIndex else null,
                    activeSpokenWordCharRange =
                      if (isActiveSpokenTurn) uiState.activeSpokenWordCharRange else null,
                    activeSpokenOffsetHint =
                      if (isActiveSpokenTurn) uiState.activeSpokenOffsetHint else 0,
                    onRevealLineBoundsProvider = { provider, preferHighlightHeadroom ->
                      revealScrollRequests.trySend(
                        LiveChatRevealScrollRequest(
                          scrollToIndexIfOffscreen = turnIdx.takeIf { it >= 0 },
                          targetTopFraction =
                            if (preferHighlightHeadroom) HIGHLIGHT_TARGET_TOP_FRACTION
                            else TRANSCRIBING_TARGET_TOP_FRACTION,
                          resolveBoundsInRoot = provider,
                        )
                      )
                    },
                    onReplayClick = { viewModel.toggleTurnReplay(turn.id) },
                    onShorterClick = { viewModel.makeAssistantTurnShorter(turn.id) },
                    onEditResendClick = {
                      editingUserTurn = turn
                      editTurnDraft = turn.text
                    },
                    onAttachmentClick = { bitmap ->
                      val allTurnImages =
                        uiState.turns.mapNotNull { it.attachedImage?.takeUnless { bmp -> bmp.isRecycled } }
                      val clickedIndex = allTurnImages.indexOfFirst { it === bitmap }
                      if (clickedIndex >= 0) {
                        viewerImages = allTurnImages
                        viewerInitialIndex = clickedIndex
                      } else {
                        viewerImages = listOf(bitmap)
                        viewerInitialIndex = 0
                      }
                    },
                  )
                }
                if (hasStreamingAssistant) {
                  val isActiveSpokenTurn = activeSpokenTurnId == "streaming_assistant"
                  val isThinkingPlaceholder =
                    uiState.isWaitingForFirstToken && uiState.assistantDialogue.isBlank()
                  val streamingAssistantIdx = uiState.turns.size
                  item(key = "streaming_assistant") {
                    LiveChatTranscriptBubble(
                      turn =
                        LiveChatTurn(
                          id = "streaming_assistant",
                          isUser = false,
                          text = uiState.assistantDialogue,
                        ),
                      overCamera = isCameraActive,
                      isStreaming = true,
                      isThinking = isThinkingPlaceholder,
                      activeSpokenText = if (isActiveSpokenTurn) uiState.activeSpokenText else "",
                      activeSpokenWordIndex =
                        if (isActiveSpokenTurn) uiState.activeSpokenWordIndex else null,
                      activeSpokenWordCharRange =
                        if (isActiveSpokenTurn) uiState.activeSpokenWordCharRange else null,
                      activeSpokenOffsetHint =
                        if (isActiveSpokenTurn) uiState.activeSpokenOffsetHint else 0,
                      onRevealLineBoundsProvider = { provider, preferHighlightHeadroom ->
                        revealScrollRequests.trySend(
                          LiveChatRevealScrollRequest(
                            scrollToIndexIfOffscreen = streamingAssistantIdx,
                            targetTopFraction =
                              if (preferHighlightHeadroom) HIGHLIGHT_TARGET_TOP_FRACTION
                              else TRANSCRIBING_TARGET_TOP_FRACTION,
                            resolveBoundsInRoot = provider,
                          )
                        )
                      },
                    )
                  }
                }
                if (uiState.liveTranscript.isNotBlank()) {
                  val liveUserIdx = uiState.turns.size + (if (hasStreamingAssistant) 1 else 0)
                  item(key = "live_user_partial") {
                    LiveChatTranscriptBubble(
                      turn =
                        LiveChatTurn(
                          id = "live_user_partial",
                          isUser = true,
                          text = uiState.liveTranscript,
                        ),
                      overCamera = isCameraActive,
                      isStreaming = true,
                      silenceEndpointStatus = uiState.silenceEndpointStatus,
                      onRevealLineBoundsProvider = { provider, _ ->
                        revealScrollRequests.trySend(
                          LiveChatRevealScrollRequest(
                            scrollToIndexIfOffscreen = liveUserIdx,
                            targetTopFraction = TRANSCRIBING_TARGET_TOP_FRACTION,
                            resolveBoundsInRoot = provider,
                          )
                        )
                      },
                    )
                  }
                }
              }
            }
          }
        }

        AnimatedVisibility(visible = showTextInput) {
          LiveChatTextComposer(
            draft = textDraft,
            onDraftChange = { textDraft = it },
            onSend = {
              val trimmed = textDraft.trim()
              if (trimmed.isNotEmpty()) {
                viewModel.sendTextMessage(trimmed)
                textDraft = ""
              }
            },
          )
        }

        // Quick inline control strip: ASR language, turn pause pace, barge-in sensitivity,
        // TTS voice & speed, and communication audio output route.
        LiveChatQuickControlsRow(
          uiState = uiState,
          overCamera = isCameraActive,
          onOpenAsrLanguageSheet = { showAsrLanguageSheet = true },
          onSilenceThresholdChange = { viewModel.setSilenceThresholdMs(it) },
          onBargeInSensitivitySelect = { viewModel.setBargeInSensitivity(it) },
          onTtsSpeedChange = { viewModel.setTtsSpeed(it) },
          onTtsVoiceSelect = { viewModel.setTtsVoice(it) },
          onAudioRouteSelect = { viewModel.setAudioRoutePreference(it) },
        )

        Spacer(modifier = Modifier.height(6.dp))

        // Bottom Voice & Camera Control Dock.
        LiveChatControlDock(
          uiState = uiState,
          supportsVision = selectedModel.supportImage,
          showSubtitles = showSubtitles,
          cameraPermissionDenied = isCameraDeniedInView && cameraPermission.isDenied,
          onToggleMic = {
            if (!micPermission.isGranted) {
              micPermission.requestOrRun { viewModel.startOrResumeLiveSession() }
            } else {
              viewModel.toggleMicActive()
            }
          },
          onInterruptOrSendNow = { viewModel.interruptOrSendNow() },
          onToggleSubtitles = { showSubtitles = !showSubtitles },
          onToggleCamera = {
            if (uiState.isCameraEnabled) {
              viewModel.setCameraEnabled(false)
            } else {
              cameraPermission.requestOrRun { viewModel.setCameraEnabled(true) }
            }
          },
          onFlipCamera = { viewModel.toggleCameraFacing() },
          onToggleScreenShare = {
            if (uiState.isScreenShareEnabled) {
              viewModel.stopScreenShare()
            } else {
              launchScreenShareFlow()
            }
          },
          onToggleKeyboard = { showTextInput = !showTextInput },
        )

        Spacer(modifier = Modifier.height(10.dp))
      }

      // Warm-up / initialization overlay while LLM, ASR, or TTS prepares.
      AnimatedVisibility(
        visible = !isSubsystemsReady && !uiState.hasSpeechEngineError,
        enter = fadeIn(),
        exit = fadeOut(),
      ) {
        LiveChatInitializingOverlay(
          mainModelStatus =
            if (isModelReady) LiveChatInitStepStatus.READY else LiveChatInitStepStatus.IN_PROGRESS,
          asrReadiness = uiState.asrReadiness,
          ttsReadiness = uiState.ttsReadiness,
        )
      }
    }

    if (showAsrLanguageSheet) {
      LiveChatAsrLanguageSheet(
        uiState = uiState,
        onSelectAutoDetect = {
          viewModel.setAsrLanguageCode(AsrDefaults.AUTO_DETECT_LANGUAGE_CODE)
          showAsrLanguageSheet = false
        },
        onSelectForcedLanguage = { code ->
          viewModel.setAsrLanguageCode(code)
          showAsrLanguageSheet = false
        },
        onSwitchAsrModel = {
          showAsrLanguageSheet = false
          onChooseAsrModel()
        },
        onDismiss = { showAsrLanguageSheet = false },
      )
    }

    if (viewerImages.isNotEmpty()) {
      FullScreenImageViewerDialog(
        images = viewerImages,
        initialIndex = viewerInitialIndex,
        fileNamePrefix = "live_chat_image",
        onDismissRequest = { viewerImages = emptyList() },
      )
    }

    editingUserTurn?.let { turnToEdit ->
      AlertDialog(
        onDismissRequest = { editingUserTurn = null },
        title = { Text(stringResource(R.string.livechat_edit_turn_dialog_title)) },
        text = {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
              text = stringResource(R.string.livechat_edit_turn_dialog_hint),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
              value = editTurnDraft,
              onValueChange = { editTurnDraft = it },
              singleLine = false,
              maxLines = 5,
              modifier = Modifier.fillMaxWidth(),
            )
          }
        },
        confirmButton = {
          Button(
            onClick = {
              val clean = editTurnDraft.trim()
              if (clean.isNotEmpty()) {
                viewModel.editAndResendTurn(turnToEdit.id, clean)
              }
              editingUserTurn = null
            },
            enabled = editTurnDraft.isNotBlank(),
          ) {
            Text(stringResource(R.string.livechat_edit_turn_resend))
          }
        },
        dismissButton = {
          TextButton(onClick = { editingUserTurn = null }) {
            Text(stringResource(R.string.cancel))
          }
        },
      )
    }
  }
}

@Composable
private fun LiveChatQuickControlsRow(
  uiState: LiveChatUiState,
  overCamera: Boolean,
  onOpenAsrLanguageSheet: () -> Unit,
  onSilenceThresholdChange: (Long) -> Unit,
  onBargeInSensitivitySelect: (LiveChatBargeInSensitivity) -> Unit,
  onTtsSpeedChange: (Float) -> Unit,
  onTtsVoiceSelect: (String) -> Unit,
  onAudioRouteSelect: (LiveChatAudioRoutePreference) -> Unit,
) {
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    LiveChatAsrLanguagePill(
      uiState = uiState,
      overCamera = overCamera,
      onClick = onOpenAsrLanguageSheet,
    )
    LiveChatSilencePacePill(
      silenceThresholdMs = uiState.silenceThresholdMs,
      overCamera = overCamera,
      onSilenceThresholdChange = onSilenceThresholdChange,
    )
    LiveChatBargeInSensitivityPill(
      sensitivity = uiState.bargeInSensitivity,
      isDucked = uiState.isTtsDucked,
      overCamera = overCamera,
      onSelectSensitivity = onBargeInSensitivitySelect,
    )
    LiveChatTtsSpeedPill(
      ttsSpeed = uiState.ttsSpeed,
      supportsSpeedControl = uiState.ttsSupportsSpeedControl,
      overCamera = overCamera,
      onSpeedChange = onTtsSpeedChange,
    )
    if (uiState.availableTtsVoices.isNotEmpty()) {
      LiveChatTtsVoicePill(
        voices = uiState.availableTtsVoices,
        selectedVoiceId = uiState.selectedTtsVoiceId,
        overCamera = overCamera,
        onVoiceSelect = onTtsVoiceSelect,
      )
    }
    LiveChatAudioRoutePill(
      routeState = uiState.audioRouteState,
      overCamera = overCamera,
      onRouteSelect = onAudioRouteSelect,
    )
  }
}

@Composable
private fun LiveChatControlChipSurface(
  overCamera: Boolean,
  highlighted: Boolean,
  onClick: () -> Unit,
  content: @Composable () -> Unit,
) {
  Surface(
    onClick = onClick,
    shape = CircleShape,
    color =
      when {
        highlighted -> MaterialTheme.colorScheme.secondaryContainer
        overCamera -> Color.Black.copy(alpha = 0.60f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
      },
    border =
      BorderStroke(
        width = 1.dp,
        color =
          if (highlighted) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
          else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
      ),
    content = content,
  )
}

@Composable
private fun LiveChatSilencePacePill(
  silenceThresholdMs: Long,
  overCamera: Boolean,
  onSilenceThresholdChange: (Long) -> Unit,
) {
  var expanded by remember { mutableStateOf(false) }
  val secondsValue = silenceThresholdMs / 1000f
  val formattedSeconds = formatSecondsLabel(secondsValue)
  val isCustom = silenceThresholdMs != LiveChatSilenceEndpointDetector.DEFAULT_SILENCE_SUBMIT_DELAY_MS
  val iconTint =
    when {
      isCustom -> MaterialTheme.colorScheme.primary
      overCamera -> Color.White
      else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
  val textColor =
    when {
      isCustom -> MaterialTheme.colorScheme.onSecondaryContainer
      overCamera -> Color.White
      else -> MaterialTheme.colorScheme.onSurface
    }

  Box {
    LiveChatControlChipSurface(
      overCamera = overCamera,
      highlighted = isCustom,
      onClick = { expanded = true },
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.Timer,
          contentDescription = null,
          tint = iconTint,
          modifier = Modifier.size(15.dp),
        )
        Text(
          text = stringResource(R.string.livechat_silence_pace_chip, formattedSeconds),
          style = MaterialTheme.typography.labelMedium,
          color = textColor,
          maxLines = 1,
        )
        Icon(
          imageVector = Icons.Rounded.ExpandMore,
          contentDescription = null,
          tint = iconTint,
          modifier = Modifier.size(15.dp),
        )
      }
    }

    DropdownMenu(
      expanded = expanded,
      onDismissRequest = { expanded = false },
      modifier = Modifier.width(280.dp),
    ) {
      Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.livechat_silence_pace_title),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
          )
          Text(
            text = formattedSeconds,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
          )
        }
        Text(
          text = stringResource(R.string.livechat_silence_pace_subtitle),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
          value = secondsValue.coerceIn(0.2f, 2.0f),
          onValueChange = { rawSeconds ->
            val steppedMs = ((rawSeconds * 20f).roundToInt() * 50L)
            onSilenceThresholdChange(steppedMs)
          },
          valueRange = 0.2f..2.0f,
          steps = 35,
          modifier = Modifier.fillMaxWidth(),
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = stringResource(R.string.livechat_silence_pace_fast),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Text(
            text = stringResource(R.string.livechat_silence_pace_patient),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          listOf(400L, 800L, 1_250L, 1_800L).forEach { presetMs ->
            val selected = silenceThresholdMs == presetMs
            Surface(
              onClick = { onSilenceThresholdChange(presetMs) },
              shape = RoundedCornerShape(10.dp),
              color =
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHighest,
              modifier = Modifier.weight(1f),
            ) {
              Text(
                text = formatSecondsLabel(presetMs / 1000f),
                style = MaterialTheme.typography.labelSmall,
                color =
                  if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                  else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(vertical = 6.dp),
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun LiveChatBargeInSensitivityPill(
  sensitivity: LiveChatBargeInSensitivity,
  isDucked: Boolean,
  overCamera: Boolean,
  onSelectSensitivity: (LiveChatBargeInSensitivity) -> Unit,
) {
  var expanded by remember { mutableStateOf(false) }
  val shortLabel =
    when {
      isDucked -> stringResource(R.string.livechat_barge_in_ducked_chip)
      sensitivity == LiveChatBargeInSensitivity.LOW ->
        stringResource(R.string.livechat_barge_in_low_short)
      sensitivity == LiveChatBargeInSensitivity.MEDIUM ->
        stringResource(R.string.livechat_barge_in_medium_short)
      else -> stringResource(R.string.livechat_barge_in_high_short)
    }
  val highlighted = isDucked || sensitivity != LiveChatBargeInSensitivity.MEDIUM
  val iconTint =
    when {
      isDucked -> MaterialTheme.colorScheme.tertiary
      highlighted -> MaterialTheme.colorScheme.primary
      overCamera -> Color.White
      else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
  val textColor =
    when {
      highlighted -> MaterialTheme.colorScheme.onSecondaryContainer
      overCamera -> Color.White
      else -> MaterialTheme.colorScheme.onSurface
    }

  Box {
    LiveChatControlChipSurface(
      overCamera = overCamera,
      highlighted = highlighted,
      onClick = { expanded = true },
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.GraphicEq,
          contentDescription = null,
          tint = iconTint,
          modifier = Modifier.size(15.dp),
        )
        Text(
          text =
            if (isDucked) shortLabel
            else stringResource(R.string.livechat_barge_in_chip, shortLabel),
          style = MaterialTheme.typography.labelMedium,
          color = textColor,
          maxLines = 1,
        )
        Icon(
          imageVector = Icons.Rounded.ExpandMore,
          contentDescription = null,
          tint = iconTint,
          modifier = Modifier.size(15.dp),
        )
      }
    }

    DropdownMenu(
      expanded = expanded,
      onDismissRequest = { expanded = false },
      modifier = Modifier.width(276.dp),
    ) {
      Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
          text = stringResource(R.string.livechat_barge_in_title),
          style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = stringResource(R.string.livechat_barge_in_subtitle),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      HorizontalDivider()
      val options =
        listOf(
          Triple(
            LiveChatBargeInSensitivity.LOW,
            R.string.livechat_barge_in_low_title,
            R.string.livechat_barge_in_low_desc,
          ),
          Triple(
            LiveChatBargeInSensitivity.MEDIUM,
            R.string.livechat_barge_in_medium_title,
            R.string.livechat_barge_in_medium_desc,
          ),
          Triple(
            LiveChatBargeInSensitivity.HIGH,
            R.string.livechat_barge_in_high_title,
            R.string.livechat_barge_in_high_desc,
          ),
        )
      options.forEach { (preset, titleRes, descRes) ->
        val isSelected = sensitivity == preset
        DropdownMenuItem(
          text = {
            Column {
              Text(
                text = stringResource(titleRes),
                style = MaterialTheme.typography.bodyMedium.copy(
                  fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                ),
              )
              Text(
                text = stringResource(descRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          },
          trailingIcon = {
            if (isSelected) {
              Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
              )
            }
          },
          onClick = {
            onSelectSensitivity(preset)
            expanded = false
          },
        )
      }
    }
  }
}

@Composable
private fun LiveChatTtsSpeedPill(
  ttsSpeed: Float,
  supportsSpeedControl: Boolean,
  overCamera: Boolean,
  onSpeedChange: (Float) -> Unit,
) {
  var expanded by remember { mutableStateOf(false) }
  val formattedSpeed = formatSpeedLabel(ttsSpeed)
  val isCustom = abs(ttsSpeed - 1.0f) >= 0.04f
  val iconTint =
    when {
      isCustom -> MaterialTheme.colorScheme.primary
      overCamera -> Color.White
      else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
  val textColor =
    when {
      isCustom -> MaterialTheme.colorScheme.onSecondaryContainer
      overCamera -> Color.White
      else -> MaterialTheme.colorScheme.onSurface
    }

  Box {
    LiveChatControlChipSurface(
      overCamera = overCamera,
      highlighted = isCustom,
      onClick = { expanded = true },
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.Speed,
          contentDescription = null,
          tint = iconTint,
          modifier = Modifier.size(15.dp),
        )
        Text(
          text = stringResource(R.string.livechat_tts_speed_chip, formattedSpeed),
          style = MaterialTheme.typography.labelMedium,
          color = textColor,
          maxLines = 1,
        )
        Icon(
          imageVector = Icons.Rounded.ExpandMore,
          contentDescription = null,
          tint = iconTint,
          modifier = Modifier.size(15.dp),
        )
      }
    }

    DropdownMenu(
      expanded = expanded,
      onDismissRequest = { expanded = false },
      modifier = Modifier.width(280.dp),
    ) {
      Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.livechat_tts_speed_title),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
          )
          Text(
            text = formattedSpeed,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
          )
        }
        if (!supportsSpeedControl) {
          Text(
            text = stringResource(R.string.livechat_tts_speed_unsupported_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Slider(
          value = ttsSpeed.coerceIn(MIN_LIVE_CHAT_TTS_SPEED, MAX_LIVE_CHAT_TTS_SPEED),
          onValueChange = { onSpeedChange(normalizeLiveChatTtsSpeed(it)) },
          valueRange = MIN_LIVE_CHAT_TTS_SPEED..MAX_LIVE_CHAT_TTS_SPEED,
          enabled = supportsSpeedControl,
          modifier = Modifier.fillMaxWidth(),
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = "0.2x",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Text(
            text = "1.0x",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Text(
            text = "3.0x",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          listOf(0.5f, 1.0f, 1.5f, 2.0f, 3.0f).forEach { preset ->
            val selected = abs(ttsSpeed - preset) < 0.04f
            Surface(
              onClick = { if (supportsSpeedControl) onSpeedChange(preset) },
              shape = RoundedCornerShape(10.dp),
              color =
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHighest,
              modifier = Modifier.weight(1f),
            ) {
              Text(
                text = formatSpeedLabel(preset),
                style = MaterialTheme.typography.labelSmall,
                color =
                  if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                  else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(vertical = 6.dp),
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun LiveChatTtsVoicePill(
  voices: List<TtsVoice>,
  selectedVoiceId: String,
  overCamera: Boolean,
  onVoiceSelect: (String) -> Unit,
) {
  var expanded by remember { mutableStateOf(false) }
  val activeVoice = voices.firstOrNull { it.id == selectedVoiceId } ?: voices.firstOrNull()
  val activeVoiceLabel =
    activeVoice?.displayName?.ifBlank { stringResource(R.string.tts_feature_voice_auto) }
      ?: stringResource(R.string.tts_feature_voice_auto)
  val isCustom = selectedVoiceId.isNotBlank()
  val iconTint =
    when {
      isCustom -> MaterialTheme.colorScheme.primary
      overCamera -> Color.White
      else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
  val textColor =
    when {
      isCustom -> MaterialTheme.colorScheme.onSecondaryContainer
      overCamera -> Color.White
      else -> MaterialTheme.colorScheme.onSurface
    }

  Box {
    LiveChatControlChipSurface(
      overCamera = overCamera,
      highlighted = isCustom,
      onClick = { expanded = true },
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.RecordVoiceOver,
          contentDescription = null,
          tint = iconTint,
          modifier = Modifier.size(15.dp),
        )
        Text(
          text = stringResource(R.string.livechat_tts_voice_chip, activeVoiceLabel),
          style = MaterialTheme.typography.labelMedium,
          color = textColor,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.widthIn(max = 148.dp),
        )
        Icon(
          imageVector = Icons.Rounded.ExpandMore,
          contentDescription = null,
          tint = iconTint,
          modifier = Modifier.size(15.dp),
        )
      }
    }

    DropdownMenu(
      expanded = expanded,
      onDismissRequest = { expanded = false },
      modifier = Modifier.widthIn(min = 220.dp, max = 280.dp).heightIn(max = 320.dp),
    ) {
      Text(
        text = stringResource(R.string.livechat_tts_voice_title),
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
      )
      HorizontalDivider()
      voices.forEach { voice ->
        val isSelected = voice.id == selectedVoiceId
        DropdownMenuItem(
          text = {
            Column {
              Text(
                text = voice.displayName.ifBlank { voice.id },
                style = MaterialTheme.typography.bodyMedium.copy(
                  fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              if (voice.locale.isNotBlank() && voice.id.isNotBlank()) {
                Text(
                  text = voice.locale,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          },
          trailingIcon = {
            if (isSelected) {
              Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
              )
            }
          },
          onClick = {
            onVoiceSelect(voice.id)
            expanded = false
          },
        )
      }
    }
  }
}

@Composable
private fun LiveChatAudioRoutePill(
  routeState: com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatAudioRouteState,
  overCamera: Boolean,
  onRouteSelect: (LiveChatAudioRoutePreference) -> Unit,
) {
  var expanded by remember { mutableStateOf(false) }
  val (routeIcon, defaultLabel) =
    when (routeState.activeRoute) {
      LiveChatAudioRoute.BLUETOOTH ->
        Icons.Rounded.BluetoothAudio to stringResource(R.string.livechat_audio_route_bluetooth)
      LiveChatAudioRoute.WIRED_HEADSET ->
        Icons.Rounded.Headset to stringResource(R.string.livechat_audio_route_wired)
      LiveChatAudioRoute.EARPIECE ->
        Icons.Rounded.PhoneInTalk to stringResource(R.string.livechat_audio_route_earpiece)
      LiveChatAudioRoute.SPEAKER ->
        Icons.AutoMirrored.Rounded.VolumeUp to stringResource(R.string.livechat_audio_route_speaker)
    }
  val chipLabel =
    routeState.activeDeviceName?.takeIf {
      routeState.activeRoute == LiveChatAudioRoute.BLUETOOTH ||
        routeState.activeRoute == LiveChatAudioRoute.WIRED_HEADSET
    } ?: defaultLabel
  val highlighted = routeState.preference != LiveChatAudioRoutePreference.AUTO
  val iconTint =
    when {
      highlighted -> MaterialTheme.colorScheme.primary
      overCamera -> Color.White
      else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
  val textColor =
    when {
      highlighted -> MaterialTheme.colorScheme.onSecondaryContainer
      overCamera -> Color.White
      else -> MaterialTheme.colorScheme.onSurface
    }

  Box {
    LiveChatControlChipSurface(
      overCamera = overCamera,
      highlighted = highlighted,
      onClick = { expanded = true },
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
      ) {
        Icon(
          imageVector = routeIcon,
          contentDescription = null,
          tint = iconTint,
          modifier = Modifier.size(15.dp),
        )
        Text(
          text = chipLabel,
          style = MaterialTheme.typography.labelMedium,
          color = textColor,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.widthIn(max = 132.dp),
        )
        Icon(
          imageVector = Icons.Rounded.ExpandMore,
          contentDescription = null,
          tint = iconTint,
          modifier = Modifier.size(15.dp),
        )
      }
    }

    DropdownMenu(
      expanded = expanded,
      onDismissRequest = { expanded = false },
      modifier = Modifier.width(264.dp),
    ) {
      Text(
        text = stringResource(R.string.livechat_audio_route_title),
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
      )
      HorizontalDivider()

      DropdownMenuItem(
        text = {
          Column {
            Text(stringResource(R.string.livechat_audio_route_auto))
            Text(
              text = stringResource(R.string.livechat_audio_route_auto_desc),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        },
        trailingIcon = {
          if (routeState.preference == LiveChatAudioRoutePreference.AUTO) {
            Icon(
              imageVector = Icons.Rounded.Check,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
            )
          }
        },
        onClick = {
          onRouteSelect(LiveChatAudioRoutePreference.AUTO)
          expanded = false
        },
      )

      DropdownMenuItem(
        text = { Text(stringResource(R.string.livechat_audio_route_speaker)) },
        leadingIcon = {
          Icon(imageVector = Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null)
        },
        trailingIcon = {
          if (routeState.preference == LiveChatAudioRoutePreference.SPEAKER) {
            Icon(
              imageVector = Icons.Rounded.Check,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
            )
          }
        },
        onClick = {
          onRouteSelect(LiveChatAudioRoutePreference.SPEAKER)
          expanded = false
        },
      )

      DropdownMenuItem(
        text = {
          Column {
            Text(stringResource(R.string.livechat_audio_route_bluetooth))
            if (!routeState.isBluetoothAvailable) {
              Text(
                text = stringResource(R.string.livechat_audio_route_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        },
        leadingIcon = {
          Icon(imageVector = Icons.Rounded.BluetoothAudio, contentDescription = null)
        },
        trailingIcon = {
          if (routeState.preference == LiveChatAudioRoutePreference.BLUETOOTH) {
            Icon(
              imageVector = Icons.Rounded.Check,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
            )
          }
        },
        enabled = routeState.isBluetoothAvailable,
        onClick = {
          onRouteSelect(LiveChatAudioRoutePreference.BLUETOOTH)
          expanded = false
        },
      )

      DropdownMenuItem(
        text = {
          Column {
            Text(stringResource(R.string.livechat_audio_route_earpiece))
            if (!routeState.isEarpieceAvailable) {
              Text(
                text = stringResource(R.string.livechat_audio_route_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        },
        leadingIcon = {
          Icon(imageVector = Icons.Rounded.PhoneInTalk, contentDescription = null)
        },
        trailingIcon = {
          if (routeState.preference == LiveChatAudioRoutePreference.EARPIECE) {
            Icon(
              imageVector = Icons.Rounded.Check,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
            )
          }
        },
        enabled = routeState.isEarpieceAvailable,
        onClick = {
          onRouteSelect(LiveChatAudioRoutePreference.EARPIECE)
          expanded = false
        },
      )
    }
  }
}

private fun formatSecondsLabel(seconds: Float): String {
  val roundedHundredths = (seconds * 100f).roundToInt()
  return if (roundedHundredths % 10 == 0) {
    String.format(Locale.US, "%.1fs", roundedHundredths / 100f)
  } else {
    String.format(Locale.US, "%.2fs", roundedHundredths / 100f)
  }
}

private fun formatSpeedLabel(speed: Float): String {
  val roundedHundredths = (speed * 100f).roundToInt()
  return if (roundedHundredths % 10 == 0) {
    String.format(Locale.US, "%.1fx", roundedHundredths / 100f)
  } else {
    String.format(Locale.US, "%.2fx", roundedHundredths / 100f)
  }
}

@Composable
private fun LiveChatAsrLanguagePill(
  uiState: LiveChatUiState,
  overCamera: Boolean,
  onClick: () -> Unit,
) {
  val chipLabel =
    when (uiState.asrLanguageControlMode) {
      AsrLanguageControlMode.AUTO_DETECT_ONLY -> stringResource(R.string.audiotranscribe_auto_only_badge)
      AsrLanguageControlMode.AUTO_OR_FORCED ->
        if (AsrDefaults.isAutoDetectLanguageCode(uiState.asrLanguageCode)) {
          stringResource(R.string.livechat_asr_language_auto_chip)
        } else {
          val langName =
            uiState.availableAsrLanguages
              .firstOrNull { it.toLocale().toLanguageTag().equals(uiState.asrLanguageCode, true) }
              ?.let { getLanguageName(it) } ?: uiState.asrLanguageCode
          stringResource(R.string.livechat_asr_language_forced_chip, langName)
        }
      AsrLanguageControlMode.FORCED_SINGLE -> {
        val langName =
          uiState.availableAsrLanguages
            .firstOrNull { it.toLocale().toLanguageTag().equals(uiState.asrLanguageCode, true) }
            ?.let { getLanguageName(it) } ?: uiState.asrLanguageCode
        stringResource(R.string.livechat_asr_language_single_chip, langName)
      }
    }
  val isForcedActive =
    uiState.asrLanguageControlMode == AsrLanguageControlMode.AUTO_OR_FORCED &&
      !AsrDefaults.isAutoDetectLanguageCode(uiState.asrLanguageCode)

  Surface(
    onClick = onClick,
    shape = CircleShape,
    color =
      when {
        isForcedActive -> MaterialTheme.colorScheme.secondaryContainer
        overCamera -> Color.Black.copy(alpha = 0.60f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
      },
    border =
      BorderStroke(
        width = 1.dp,
        color =
          if (isForcedActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
          else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
      ),
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.Language,
        contentDescription = null,
        tint =
          when {
            isForcedActive -> MaterialTheme.colorScheme.primary
            overCamera -> Color.White
            else -> MaterialTheme.colorScheme.onSurfaceVariant
          },
        modifier = Modifier.size(15.dp),
      )
      Text(
        text = chipLabel,
        style = MaterialTheme.typography.labelMedium,
        color =
          when {
            isForcedActive -> MaterialTheme.colorScheme.onSecondaryContainer
            overCamera -> Color.White
            else -> MaterialTheme.colorScheme.onSurface
          },
      )
      Icon(
        imageVector = Icons.Rounded.ExpandMore,
        contentDescription = null,
        tint =
          when {
            overCamera && !isForcedActive -> Color.White.copy(alpha = 0.8f)
            else -> MaterialTheme.colorScheme.onSurfaceVariant
          },
        modifier = Modifier.size(15.dp),
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LiveChatAsrLanguageSheet(
  uiState: LiveChatUiState,
  onSelectAutoDetect: () -> Unit,
  onSelectForcedLanguage: (String) -> Unit,
  onSwitchAsrModel: () -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(
        text = stringResource(R.string.livechat_asr_language_sheet_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
      )
      if (uiState.asrModelDisplayName.isNotBlank()) {
        Text(
          text = uiState.asrModelDisplayName,
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.primary,
        )
      }

      if (uiState.asrLanguageControlMode == AsrLanguageControlMode.AUTO_DETECT_ONLY) {
        Surface(
          color = MaterialTheme.colorScheme.surfaceContainerHigh,
          shape = RoundedCornerShape(14.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text =
              stringResource(
                R.string.livechat_asr_language_auto_only_notice,
                uiState.asrModelDisplayName.ifBlank { "This model" },
              ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(14.dp),
          )
        }
        FilledTonalButton(onClick = onSwitchAsrModel, modifier = Modifier.fillMaxWidth()) {
          Text(stringResource(R.string.livechat_switch_asr_model_button))
        }
      } else {
        if (uiState.asrLanguageControlMode == AsrLanguageControlMode.AUTO_OR_FORCED) {
          val isAuto = AsrDefaults.isAutoDetectLanguageCode(uiState.asrLanguageCode)
          Surface(
            onClick = onSelectAutoDetect,
            shape = RoundedCornerShape(14.dp),
            color =
              if (isAuto) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
              else MaterialTheme.colorScheme.surfaceContainerLow,
            border =
              BorderStroke(
                1.dp,
                if (isAuto) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
              ),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = stringResource(R.string.asr_language_auto_detect),
                  style = MaterialTheme.typography.bodyLarge,
                  fontWeight = if (isAuto) FontWeight.SemiBold else FontWeight.Medium,
                )
                Text(
                  text =
                    stringResource(
                      R.string.livechat_asr_language_auto_desc,
                      uiState.asrModelDisplayName.ifBlank { "ASR" },
                    ),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              if (isAuto) {
                Icon(
                  imageVector = Icons.Rounded.Check,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                )
              }
            }
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

          Text(
            text = stringResource(R.string.livechat_asr_language_forced_header),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
          items(uiState.availableAsrLanguages) { lang ->
            val tag = lang.toLocale().toLanguageTag()
            val selected =
              !AsrDefaults.isAutoDetectLanguageCode(uiState.asrLanguageCode) &&
                tag.equals(uiState.asrLanguageCode, ignoreCase = true)
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
              modifier =
                Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(12.dp))
                  .clickable { onSelectForcedLanguage(tag) }
                  .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
              Text(
                text = getLanguageName(lang),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color =
                  if (selected) MaterialTheme.colorScheme.primary
                  else MaterialTheme.colorScheme.onSurface,
              )
              if (selected) {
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

@Composable
private fun LiveChatTranscriptBubble(
  turn: LiveChatTurn,
  overCamera: Boolean,
  isStreaming: Boolean = false,
  isThinking: Boolean = false,
  isReplaying: Boolean = false,
  actionsEnabled: Boolean = true,
  silenceEndpointStatus: SilenceEndpointStatus = SilenceEndpointStatus(),
  activeSpokenText: String = "",
  activeSpokenWordIndex: Int? = null,
  activeSpokenWordCharRange: IntRange? = null,
  activeSpokenOffsetHint: Int = 0,
  onRevealLineBoundsProvider: (() -> Pair<Float, Float>?, Boolean) -> Unit = { _, _ -> },
  onReplayClick: () -> Unit = {},
  onShorterClick: () -> Unit = {},
  onEditResendClick: () -> Unit = {},
  onAttachmentClick: (Bitmap) -> Unit = {},
) {
  val isUser = turn.isUser
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
  ) {
    val containerColor =
      when {
        isUser && overCamera -> MaterialTheme.colorScheme.primary.copy(alpha = 0.88f)
        isUser -> MaterialTheme.colorScheme.primaryContainer
        overCamera -> Color.Black.copy(alpha = 0.68f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
      }
    val contentColor =
      when {
        isUser && overCamera -> Color.White
        isUser -> MaterialTheme.colorScheme.onPrimaryContainer
        overCamera -> Color.White
        else -> MaterialTheme.colorScheme.onSurface
      }

    Column(
      modifier = Modifier.fillMaxWidth(0.86f),
      horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
      turn.attachedImage?.takeUnless { it.isRecycled }?.let { bitmap ->
        LiveChatTurnImageAttachment(
          bitmap = bitmap,
          isUser = isUser,
          visionSource = turn.visionSource,
          onClick = onAttachmentClick,
        )
      }

      Surface(
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        border =
          if (isStreaming) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
          } else {
            null
          },
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
              text =
                if (isUser) {
                  stringResource(R.string.livechat_user_label)
                } else {
                  stringResource(R.string.livechat_assistant_label)
                },
              style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
              color = contentColor.copy(alpha = 0.78f),
            )
            if (turn.wasInterrupted) {
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = stringResource(R.string.livechat_interrupted_tag),
                style = MaterialTheme.typography.labelSmall,
                color =
                  if (overCamera) {
                    MaterialTheme.colorScheme.tertiaryContainer
                  } else {
                    MaterialTheme.colorScheme.tertiary
                  },
              )
            }
          }
          Spacer(modifier = Modifier.height(2.dp))
          if (isThinking) {
            LiveChatThinkingIndicatorRow(color = contentColor)
          } else {
            val sentenceHighlightBg =
              MaterialTheme.colorScheme.primary.copy(alpha = if (overCamera) 0.24f else 0.14f)
            val sentenceFallbackBg =
              MaterialTheme.colorScheme.primary.copy(alpha = if (overCamera) 0.34f else 0.24f)
            val wordHighlightBg = MaterialTheme.colorScheme.primaryContainer
            val wordHighlightColor = MaterialTheme.colorScheme.onPrimaryContainer
            val highlightResult =
              remember(
                turn.text,
                activeSpokenText,
                activeSpokenWordIndex,
                activeSpokenWordCharRange,
                activeSpokenOffsetHint,
                sentenceHighlightBg,
                sentenceFallbackBg,
                wordHighlightBg,
                wordHighlightColor,
              ) {
                if (!isUser && activeSpokenText.isNotBlank()) {
                  LiveChatSpokenHighlightMatcher.buildHighlightedTextWithSpan(
                    displayText = turn.text,
                    activeSpokenText = activeSpokenText,
                    activeWordIndex = activeSpokenWordIndex,
                    activeWordCharRange = activeSpokenWordCharRange,
                    searchStartHint = activeSpokenOffsetHint,
                    sentenceHighlightBg = sentenceHighlightBg,
                    sentenceFallbackBg = sentenceFallbackBg,
                    wordHighlightBg = wordHighlightBg,
                    wordHighlightColor = wordHighlightColor,
                  )
                } else {
                  null
                }
              }
            val displayAnnotated = highlightResult?.annotatedText ?: AnnotatedString(turn.text)
            var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
            var textCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
            val activeStartOffset =
              highlightResult?.activeSpan?.let { span ->
                span.wordRange?.last ?: span.sentenceRange.first
              }
            val activeEndOffset =
              highlightResult?.activeSpan?.let { span ->
                span.wordRange?.last ?: span.sentenceRange.last
              }
            val activeTargetOffset = activeStartOffset
            val activeLine =
              activeTargetOffset?.let { offset ->
                textLayoutResult?.let { layout ->
                  LiveChatSpokenHighlightMatcher.resolveSafeLineIndex(
                    textLength = layout.layoutInput.text.length,
                    lineCount = layout.lineCount,
                    targetOffset = offset,
                    lineForOffset = layout::getLineForOffset,
                  )
                }
              }
            val streamingTailLine =
              if (activeLine == null && isStreaming) {
                textLayoutResult?.let { layout -> (layout.lineCount - 1).coerceAtLeast(0) }
              } else {
                null
              }
            val revealedLine = activeLine ?: streamingTailLine
            val revealedLineBottomLocalPx =
              if (revealedLine != null && textLayoutResult != null && revealedLine < textLayoutResult!!.lineCount) {
                textLayoutResult!!.getLineBottom(revealedLine)
              } else {
                0f
              }
            val currentStartOffset by rememberUpdatedState(activeStartOffset)
            val currentEndOffset by rememberUpdatedState(activeEndOffset)
            val currentUseTailLine by rememberUpdatedState(activeLine == null && isStreaming)
            val currentOnRevealLineBoundsProvider by rememberUpdatedState(onRevealLineBoundsProvider)

            LaunchedEffect(turn.id, revealedLine, revealedLineBottomLocalPx, revealedLine != null) {
              if (revealedLine == null) return@LaunchedEffect
              snapshotFlow { textLayoutResult to textCoordinates }
                .first { (layout, nodeCoords) ->
                  layout != null && nodeCoords != null && nodeCoords.isAttached
                }
              val preferHighlightHeadroom = !currentUseTailLine
              val boundsProvider: () -> Pair<Float, Float>? = {
                val layout = textLayoutResult
                val coords = textCoordinates
                if (layout == null || coords == null || !coords.isAttached || layout.lineCount <= 0) {
                  null
                } else {
                  val startOffset = currentStartOffset
                  val endOffset = currentEndOffset ?: startOffset
                  val resolvedStartLine =
                    if (startOffset != null && !currentUseTailLine) {
                      LiveChatSpokenHighlightMatcher.resolveSafeLineIndex(
                        textLength = layout.layoutInput.text.length,
                        lineCount = layout.lineCount,
                        targetOffset = startOffset,
                        lineForOffset = layout::getLineForOffset,
                      )
                    } else {
                      (layout.lineCount - 1).coerceAtLeast(0)
                    }
                  val resolvedEndLine =
                    if (endOffset != null && !currentUseTailLine) {
                      LiveChatSpokenHighlightMatcher.resolveSafeLineIndex(
                        textLength = layout.layoutInput.text.length,
                        lineCount = layout.lineCount,
                        targetOffset = endOffset,
                        lineForOffset = layout::getLineForOffset,
                      )
                    } else {
                      resolvedStartLine
                    }
                  resolvedStartLine?.let { startIdx ->
                    val endIdx = (resolvedEndLine ?: startIdx).coerceAtLeast(startIdx)
                    val topY = coords.positionInRoot().y + layout.getLineTop(startIdx)
                    val bottomY = coords.positionInRoot().y + layout.getLineBottom(endIdx)
                    topY to bottomY
                  }
                }
              }
              currentOnRevealLineBoundsProvider(boundsProvider, preferHighlightHeadroom)
            }

            val selectionColors =
              if (isUser && overCamera) {
                TextSelectionColors(
                  handleColor = Color.White,
                  backgroundColor = Color.White.copy(alpha = 0.35f),
                )
              } else {
                LocalTextSelectionColors.current
              }
            val inlineContent =
              if (isUser && isStreaming) {
                rememberLiveSpeechInlineContent(
                  status = silenceEndpointStatus,
                  indicatorColor = contentColor,
                  pillBackgroundColor = contentColor.copy(alpha = 0.14f),
                  pillBorderColor = contentColor.copy(alpha = 0.35f),
                )
              } else {
                emptyMap()
              }
            val renderedAnnotatedText =
              if (isUser && isStreaming) {
                buildLiveRecognizingAnnotatedText(
                  text = turn.text,
                  isStreaming = true,
                  status = silenceEndpointStatus,
                )
              } else {
                displayAnnotated
              }
            if (isUser && isStreaming) {
              Text(
                text = renderedAnnotatedText,
                inlineContent = inlineContent,
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor,
                onTextLayout = { textLayoutResult = it },
                modifier = Modifier.onGloballyPositioned { textCoordinates = it },
              )
            } else {
              CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
                SelectionContainer {
                  Text(
                    text = displayAnnotated,
                    style = MaterialTheme.typography.bodyMedium,
                    color = contentColor,
                    onTextLayout = { textLayoutResult = it },
                    modifier = Modifier.onGloballyPositioned { textCoordinates = it },
                  )
                }
              }
            }

            if (!isStreaming && turn.text.isNotBlank()) {
              Spacer(modifier = Modifier.height(6.dp))
              LiveChatBubbleActionsRow(
                isUser = isUser,
                isReplaying = isReplaying,
                actionsEnabled = actionsEnabled,
                overCamera = overCamera,
                contentColor = contentColor,
                onReplayClick = onReplayClick,
                onShorterClick = onShorterClick,
                onEditResendClick = onEditResendClick,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun LiveChatThinkingIndicatorRow(color: Color) {
  val infiniteTransition = rememberInfiniteTransition(label = "livechat_thinking_dots")
  val dotAlpha0 by
    infiniteTransition.animateFloat(
      initialValue = 0.25f,
      targetValue = 1f,
      animationSpec =
        infiniteRepeatable(
          animation = tween(durationMillis = 600, delayMillis = 0),
          repeatMode = RepeatMode.Reverse,
        ),
      label = "thinking_dot_0",
    )
  val dotAlpha1 by
    infiniteTransition.animateFloat(
      initialValue = 0.25f,
      targetValue = 1f,
      animationSpec =
        infiniteRepeatable(
          animation = tween(durationMillis = 600, delayMillis = 150),
          repeatMode = RepeatMode.Reverse,
        ),
      label = "thinking_dot_1",
    )
  val dotAlpha2 by
    infiniteTransition.animateFloat(
      initialValue = 0.25f,
      targetValue = 1f,
      animationSpec =
        infiniteRepeatable(
          animation = tween(durationMillis = 600, delayMillis = 300),
          repeatMode = RepeatMode.Reverse,
        ),
      label = "thinking_dot_2",
    )
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier.padding(vertical = 2.dp),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      listOf(dotAlpha0, dotAlpha1, dotAlpha2).forEach { alpha ->
        Box(
          modifier =
            Modifier.size(7.dp)
              .clip(CircleShape)
              .background(color.copy(alpha = alpha))
        )
      }
    }
    Text(
      text = stringResource(R.string.livechat_status_thinking),
      style = MaterialTheme.typography.bodyMedium,
      color = color.copy(alpha = 0.82f),
    )
  }
}

@Composable
private fun LiveChatBubbleActionsRow(
  isUser: Boolean,
  isReplaying: Boolean,
  actionsEnabled: Boolean,
  overCamera: Boolean,
  contentColor: Color,
  onReplayClick: () -> Unit,
  onShorterClick: () -> Unit,
  onEditResendClick: () -> Unit,
) {
  Row(
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (isUser) {
      LiveChatInlineBubbleActionButton(
        icon = Icons.Rounded.Edit,
        label = stringResource(R.string.livechat_action_edit_resend),
        enabled = actionsEnabled,
        active = false,
        overCamera = overCamera,
        contentColor = contentColor,
        onClick = onEditResendClick,
      )
    } else {
      LiveChatInlineBubbleActionButton(
        icon =
          if (isReplaying) Icons.Rounded.Stop
          else Icons.AutoMirrored.Rounded.VolumeUp,
        label =
          stringResource(
            if (isReplaying) R.string.livechat_action_stop_replay
            else R.string.livechat_action_replay
          ),
        enabled = true,
        active = isReplaying,
        overCamera = overCamera,
        contentColor = contentColor,
        onClick = onReplayClick,
      )
      LiveChatInlineBubbleActionButton(
        icon = Icons.AutoMirrored.Rounded.ShortText,
        label = stringResource(R.string.livechat_action_shorter),
        enabled = actionsEnabled,
        active = false,
        overCamera = overCamera,
        contentColor = contentColor,
        onClick = onShorterClick,
      )
    }
  }
}

@Composable
private fun LiveChatInlineBubbleActionButton(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: String,
  enabled: Boolean,
  active: Boolean,
  overCamera: Boolean,
  contentColor: Color,
  onClick: () -> Unit,
) {
  val bgColor =
    when {
      active -> MaterialTheme.colorScheme.primaryContainer
      overCamera -> Color.White.copy(alpha = 0.14f)
      else -> contentColor.copy(alpha = 0.08f)
    }
  val fgColor =
    when {
      active -> MaterialTheme.colorScheme.onPrimaryContainer
      !enabled -> contentColor.copy(alpha = 0.38f)
      else -> contentColor.copy(alpha = 0.85f)
    }
  Surface(
    onClick = { if (enabled) onClick() },
    enabled = enabled,
    shape = RoundedCornerShape(999.dp),
    color = bgColor,
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
      modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = fgColor,
        modifier = Modifier.size(13.dp),
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = fgColor,
      )
    }
  }
}

@Composable
private fun LiveChatMicPermissionCard(
  isDenied: Boolean,
  onRequestMic: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(20.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
  ) {
    Column(
      modifier = Modifier.padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.Mic,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(36.dp),
      )
      Text(
        text = stringResource(R.string.livechat_mic_permission_title),
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        textAlign = TextAlign.Center,
      )
      Text(
        text = stringResource(R.string.livechat_mic_permission_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )
      Button(onClick = onRequestMic) {
        Text(
          text =
            if (isDenied) {
              stringResource(R.string.livechat_open_settings_button)
            } else {
              stringResource(R.string.livechat_grant_mic_button)
            }
        )
      }
    }
  }
}

@Composable
private fun LiveChatTextComposer(
  draft: String,
  onDraftChange: (String) -> Unit,
  onSend: () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    OutlinedTextField(
      value = draft,
      onValueChange = onDraftChange,
      placeholder = { Text(stringResource(R.string.livechat_text_input_hint)) },
      singleLine = true,
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
      keyboardActions = KeyboardActions(onSend = { onSend() }),
      shape = RoundedCornerShape(24.dp),
      modifier = Modifier.weight(1f),
    )
    FilledIconButton(onClick = onSend, enabled = draft.isNotBlank()) {
      Icon(
        imageVector = Icons.AutoMirrored.Rounded.Send,
        contentDescription = stringResource(R.string.livechat_send_text_desc),
      )
    }
  }
}

@Composable
private fun LiveChatScreenShareBanner(
  previewBitmap: Bitmap?,
  lastCapturedAtMs: Long,
  hasOverlayPermission: Boolean,
  onEnableFloatingPill: () -> Unit,
  onStopScreenShare: () -> Unit,
) {
  var showCapturedBadge by remember { mutableStateOf(false) }
  LaunchedEffect(lastCapturedAtMs) {
    if (lastCapturedAtMs > 0L && (System.currentTimeMillis() - lastCapturedAtMs) <= 3_500L) {
      showCapturedBadge = true
      kotlinx.coroutines.delay(3_000L)
      showCapturedBadge = false
    } else {
      showCapturedBadge = false
    }
  }
  val recentlyCaptured = showCapturedBadge
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.92f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
      if (previewBitmap != null && !previewBitmap.isRecycled) {
        val ratio =
          (previewBitmap.width.toFloat() / previewBitmap.height.coerceAtLeast(1).toFloat())
            .coerceIn(0.45f, 1.8f)
        Image(
          bitmap = previewBitmap.asImageBitmap(),
          contentDescription = stringResource(R.string.livechat_screen_share_attachment_label),
          contentScale = ContentScale.Crop,
          modifier =
            Modifier.height(44.dp)
              .aspectRatio(ratio)
              .clip(RoundedCornerShape(8.dp))
              .background(Color.Black.copy(alpha = 0.25f)),
        )
      } else {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
          modifier = Modifier.size(40.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Rounded.ScreenShare,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(20.dp),
            )
          }
        }
      }

      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text =
            if (recentlyCaptured) {
              stringResource(R.string.livechat_screen_share_captured_badge)
            } else {
              stringResource(R.string.livechat_screen_share_banner_title)
            },
          style = MaterialTheme.typography.labelLarge,
          fontWeight = FontWeight.SemiBold,
          color = MaterialTheme.colorScheme.onSecondaryContainer,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = stringResource(R.string.livechat_screen_share_banner_subtitle),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        if (!hasOverlayPermission) {
          TextButton(
            onClick = onEnableFloatingPill,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            modifier = Modifier.height(28.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.Layers,
              contentDescription = null,
              modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
              text = stringResource(R.string.livechat_screen_share_floating_pill_enable),
              style = MaterialTheme.typography.labelSmall,
            )
          }
        }
      }

      OutlinedButton(
        onClick = onStopScreenShare,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier = Modifier.height(34.dp),
      ) {
        Text(
          text = stringResource(R.string.livechat_screen_share_stop_button),
          style = MaterialTheme.typography.labelSmall,
        )
      }
    }
  }
}

@Composable
private fun LiveChatControlDock(
  uiState: LiveChatUiState,
  supportsVision: Boolean,
  showSubtitles: Boolean,
  cameraPermissionDenied: Boolean,
  onToggleMic: () -> Unit,
  onInterruptOrSendNow: () -> Unit,
  onToggleSubtitles: () -> Unit,
  onToggleCamera: () -> Unit,
  onFlipCamera: () -> Unit,
  onToggleScreenShare: () -> Unit,
  onToggleKeyboard: () -> Unit,
) {
  val isCameraActive = supportsVision && uiState.isCameraEnabled && !uiState.isScreenShareEnabled
  val isScreenShareActive = supportsVision && uiState.isScreenShareEnabled
  val dockHorizontalPadding =
    when {
      isCameraActive -> 10.dp
      isScreenShareActive -> 12.dp
      else -> 14.dp
    }
  val dockButtonSpacing =
    when {
      isCameraActive -> 3.dp
      isScreenShareActive -> 6.dp
      else -> 10.dp
    }
  val secondaryButtonModifier =
    when {
      isCameraActive -> Modifier.size(36.dp)
      isScreenShareActive -> Modifier.size(40.dp)
      else -> Modifier
    }

  Surface(
    shape = RoundedCornerShape(999.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
    tonalElevation = 4.dp,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = dockHorizontalPadding, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(dockButtonSpacing),
    ) {
      if (supportsVision) {
        if (isCameraActive) {
          IconButton(onClick = onToggleSubtitles, modifier = secondaryButtonModifier) {
            Icon(
              imageVector =
                if (showSubtitles) Icons.Rounded.Subtitles else Icons.Rounded.SubtitlesOff,
              contentDescription =
                if (showSubtitles) {
                  stringResource(R.string.livechat_cd_hide_subtitles)
                } else {
                  stringResource(R.string.livechat_cd_show_subtitles)
                },
              tint =
                if (showSubtitles) {
                  MaterialTheme.colorScheme.primary
                } else {
                  MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
          }
        }
        IconButton(onClick = onToggleCamera, modifier = secondaryButtonModifier) {
          Icon(
            imageVector =
              if (isCameraActive) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
            contentDescription = stringResource(R.string.livechat_cd_toggle_camera),
            tint =
              when {
                cameraPermissionDenied -> MaterialTheme.colorScheme.error
                isCameraActive -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
              },
          )
        }
        if (isCameraActive) {
          IconButton(onClick = onFlipCamera, modifier = secondaryButtonModifier) {
            Icon(
              imageVector = Icons.Rounded.Cameraswitch,
              contentDescription = stringResource(R.string.livechat_cd_flip_camera),
            )
          }
        }
        IconButton(onClick = onToggleScreenShare, modifier = secondaryButtonModifier) {
          Icon(
            imageVector =
              if (isScreenShareActive) Icons.Rounded.StopScreenShare else Icons.Rounded.ScreenShare,
            contentDescription = stringResource(R.string.livechat_cd_toggle_screen_share),
            tint =
              if (isScreenShareActive) {
                MaterialTheme.colorScheme.primary
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
          )
        }
      }

      // Primary Microphone / Pause button with reactive waving bars & halo when sound is detected.
      val isSoundDetected =
        uiState.isLiveSessionActive && uiState.audioLevel > MIC_SOUND_DETECTION_THRESHOLD
      val micContainerColor =
        if (uiState.isLiveSessionActive) {
          MaterialTheme.colorScheme.primary
        } else {
          MaterialTheme.colorScheme.surfaceContainerHighest
        }
      val micContentColor =
        if (uiState.isLiveSessionActive) {
          MaterialTheme.colorScheme.onPrimary
        } else {
          MaterialTheme.colorScheme.onSurfaceVariant
        }
      val micContentDescription =
        if (uiState.isLiveSessionActive) {
          stringResource(R.string.livechat_cd_mute_mic)
        } else {
          stringResource(R.string.livechat_cd_resume_mic)
        }
      val micHaloScale by
        animateFloatAsState(
          targetValue =
            if (isSoundDetected) 1f + (uiState.audioLevel.coerceIn(0f, 1f) * 0.24f) else 1f,
          animationSpec = tween(durationMillis = 90),
          label = "liveChatMicHaloScale",
        )

      Box(modifier = Modifier.size(62.dp), contentAlignment = Alignment.Center) {
        if (isSoundDetected) {
          Box(
            modifier =
              Modifier.size(56.dp)
                .scale(micHaloScale)
                .clip(CircleShape)
                .background(micContainerColor.copy(alpha = 0.28f))
          )
        }
        FilledIconButton(
          onClick = onToggleMic,
          modifier =
            Modifier.size(56.dp).semantics { contentDescription = micContentDescription },
          colors =
            IconButtonDefaults.filledIconButtonColors(
              containerColor = micContainerColor,
              contentColor = micContentColor,
            ),
        ) {
          if (isSoundDetected) {
            AsrWaveformBars(
              audioLevel = uiState.audioLevel,
              modifier = Modifier.width(30.dp).height(24.dp),
              barCount = 5,
              barColor = micContentColor,
            )
          } else {
            Icon(
              imageVector =
                if (uiState.isLiveSessionActive) Icons.Rounded.Mic else Icons.Rounded.MicOff,
              contentDescription = micContentDescription,
            )
          }
        }
      }

      // Interrupt AI / Send current spoken transcript immediately.
      if (uiState.isSpeakingTts || uiState.isRunningInference) {
        FilledIconButton(
          onClick = onInterruptOrSendNow,
          modifier = secondaryButtonModifier,
          colors =
            IconButtonDefaults.filledIconButtonColors(
              containerColor = MaterialTheme.colorScheme.errorContainer,
              contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
        ) {
          Icon(
            imageVector = Icons.Rounded.Stop,
            contentDescription = stringResource(R.string.livechat_cd_interrupt),
          )
        }
      } else if (uiState.isRecordingAsr && uiState.liveTranscript.isNotBlank()) {
        FilledIconButton(onClick = onInterruptOrSendNow, modifier = secondaryButtonModifier) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.Send,
            contentDescription = stringResource(R.string.livechat_cd_send_now),
          )
        }
      }

      IconButton(onClick = onToggleKeyboard, modifier = secondaryButtonModifier) {
        Icon(
          imageVector = Icons.Rounded.Keyboard,
          contentDescription = stringResource(R.string.livechat_cd_toggle_keyboard),
        )
      }
    }
  }
}

@Composable
private fun LiveChatInitializingOverlay(
  mainModelStatus: LiveChatInitStepStatus,
  asrReadiness: SpeechEngineReadiness,
  ttsReadiness: SpeechEngineReadiness,
) {
  val steps = remember(mainModelStatus, asrReadiness, ttsReadiness) {
    liveChatInitSteps(
      mainModelStatus = mainModelStatus,
      asrReadiness = asrReadiness,
      ttsReadiness = ttsReadiness,
    )
  }

  Box(
    modifier =
      Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)),
    contentAlignment = Alignment.Center,
  ) {
    Surface(
      shape = RoundedCornerShape(24.dp),
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      modifier = Modifier.fillMaxWidth(0.86f),
    ) {
      Column(
        modifier = Modifier.padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        Text(
          text = stringResource(R.string.livechat_initializing_title),
          style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
          color = MaterialTheme.colorScheme.onSurface,
        )
        steps.forEach { step ->
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            when (step.status) {
              LiveChatInitStepStatus.IN_PROGRESS -> RotationalLoader(size = 20.dp)
              LiveChatInitStepStatus.READY ->
                Icon(
                  imageVector = Icons.Rounded.CheckCircle,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(20.dp),
                )
              LiveChatInitStepStatus.FAILED ->
                Icon(
                  imageVector = Icons.Rounded.ErrorOutline,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.error,
                  modifier = Modifier.size(20.dp),
                )
            }
            Text(
              text = stringResource(step.kind.labelResId),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
        }
      }
    }
  }
}
