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
import androidx.camera.core.CameraSelector
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatInitStepStatus
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatSpokenHighlightMatcher
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTurn
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatUiState
import com.google.ai.edge.gallery.customtasks.livechat.models.liveChatInitSteps
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.LiveChatViewModel
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.ui.common.CameraAccessDeniedOverlay
import com.google.ai.edge.gallery.ui.common.LiveCameraView
import com.google.ai.edge.gallery.ui.common.OnAppBackgroundedEffect
import com.google.ai.edge.gallery.ui.common.PermissionAccessKind
import com.google.ai.edge.gallery.ui.common.RotationalLoader
import com.google.ai.edge.gallery.ui.common.asr.AsrWaveformBars
import com.google.ai.edge.gallery.ui.common.rememberOpenAppPermissionSettings
import com.google.ai.edge.gallery.ui.common.rememberPermissionAccessState
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.receiveAsFlow

private const val CAMERA_FEED_PREFERRED_SIZE = 640
private const val HIGHLIGHT_SCROLL_ANIMATION_MS = 320
private const val HIGHLIGHT_TARGET_TOP_FRACTION = 0.30f

/** Main full-duplex voice & optional camera screen for Live Chat. */
@Composable
fun LiveChatScreen(
  selectedModel: Model,
  isModelReady: Boolean,
  bottomPadding: Dp,
  uiState: LiveChatUiState,
  viewModel: LiveChatViewModel,
) {
  val context = LocalContext.current
  val micPermission = rememberPermissionAccessState(PermissionAccessKind.MICROPHONE)
  val cameraPermission = rememberPermissionAccessState(PermissionAccessKind.CAMERA)
  val openMicPermissionSettings = rememberOpenAppPermissionSettings(PermissionAccessKind.MICROPHONE)

  var showTextInput by rememberSaveable { mutableStateOf(false) }
  var textDraft by rememberSaveable { mutableStateOf("") }
  var isCameraDeniedInView by remember { mutableStateOf(false) }
  var autoStartedForModel by remember { mutableStateOf(false) }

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
  val highlightScrollRequests = remember { Channel<Pair<Float, Float>>(Channel.CONFLATED) }
  val density = LocalDensity.current
  val highlightBottomMarginPx = remember(density) { with(density) { 16.dp.toPx() } }
  val highlightTopMarginPx = remember(density) { with(density) { 8.dp.toPx() } }

  val hasStreamingAssistant = uiState.assistantDialogue.isNotBlank() && uiState.isRunningInference
  val activeSpokenTurnId =
    if (uiState.isSpeakingTts && uiState.activeSpokenText.isNotBlank()) {
      if (hasStreamingAssistant) {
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
    highlightScrollRequests.receiveAsFlow().collectLatest { (lineTopInRootY, lineBottomInRootY) ->
      if (!autoFollowSpokenLine) return@collectLatest
      val listCoords = transcriptListCoordinates ?: return@collectLatest
      if (!listCoords.isAttached) return@collectLatest
      val viewportTopY = listCoords.positionInRoot().y
      val viewportBottomY = viewportTopY + listCoords.size.height.toFloat()
      val deltaPx =
        LiveChatSpokenHighlightMatcher.computeHighlightScrollDeltaPx(
          lineTopY = lineTopInRootY,
          lineBottomY = lineBottomInRootY,
          viewportTopY = viewportTopY,
          viewportBottomY = viewportBottomY,
          bottomMarginPx = highlightBottomMarginPx,
          topMarginPx = highlightTopMarginPx,
          targetTopFraction = HIGHLIGHT_TARGET_TOP_FRACTION,
        )
      if (abs(deltaPx) > 1f) {
        transcriptListState.animateScrollBy(
          value = deltaPx,
          animationSpec = tween(durationMillis = HIGHLIGHT_SCROLL_ANIMATION_MS, easing = FastOutSlowInEasing),
        )
      }
    }
  }

  val displayTranscriptItemsCount =
    uiState.turns.size +
      (if (hasStreamingAssistant) 1 else 0) +
      (if (uiState.liveTranscript.isNotBlank()) 1 else 0)

  LaunchedEffect(displayTranscriptItemsCount) {
    if (displayTranscriptItemsCount > 0) {
      transcriptListState.animateScrollToItem(displayTranscriptItemsCount - 1)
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
      if (selectedModel.supportImage && uiState.isCameraEnabled) {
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
        // Top status pill + echo-cancellation badge + New conversation action.
        LiveChatTopStatusBar(
          phase = uiState.phase,
          isEchoCancellationActive = uiState.isEchoCancellationActive,
          isHardwareAecSupported = uiState.isHardwareAecSupported,
          cameraBackdropActive = selectedModel.supportImage && uiState.isCameraEnabled,
          onNewSession = { viewModel.resetLiveSession(selectedModel) },
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Main center orb & reactive waveform (ChatGPT-like live voice interface).
        LiveChatVoiceOrb(
          phase = uiState.phase,
          audioLevel = uiState.audioLevel,
          isSpeakingTts = uiState.isSpeakingTts,
          isRunningInference = uiState.isRunningInference,
          isEchoCancellationActive = uiState.isEchoCancellationActive,
          modifier = Modifier.padding(vertical = 8.dp),
          onClick = {
            if (!micPermission.isGranted) {
              micPermission.requestOrRun { viewModel.startOrResumeLiveSession() }
            } else {
              viewModel.toggleMicActive()
            }
          },
        )

        // Contextual instruction / live caption line below the orb.
        LiveChatStatusCaption(
          uiState = uiState,
          cameraBackdropActive = selectedModel.supportImage && uiState.isCameraEnabled,
        )

        Spacer(modifier = Modifier.height(10.dp))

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
          LazyColumn(
            state = transcriptListState,
            modifier =
              Modifier.weight(1f)
                .fillMaxWidth()
                .nestedScroll(transcriptUserScrollConnection)
                .onGloballyPositioned { transcriptListCoordinates = it },
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            items(items = uiState.turns, key = { it.id }) { turn ->
              val isActiveSpokenTurn = turn.id == activeSpokenTurnId
              LiveChatTranscriptBubble(
                turn = turn,
                overCamera = selectedModel.supportImage && uiState.isCameraEnabled,
                activeSpokenText = if (isActiveSpokenTurn) uiState.activeSpokenText else "",
                activeSpokenWordIndex =
                  if (isActiveSpokenTurn) uiState.activeSpokenWordIndex else null,
                activeSpokenWordCharRange =
                  if (isActiveSpokenTurn) uiState.activeSpokenWordCharRange else null,
                activeSpokenOffsetHint =
                  if (isActiveSpokenTurn) uiState.activeSpokenOffsetHint else 0,
                onActiveHighlightLineBounds = { topY, bottomY ->
                  highlightScrollRequests.trySend(topY to bottomY)
                },
              )
            }
            if (hasStreamingAssistant) {
              val isActiveSpokenTurn = activeSpokenTurnId == "streaming_assistant"
              item(key = "streaming_assistant") {
                LiveChatTranscriptBubble(
                  turn =
                    LiveChatTurn(
                      id = "streaming_assistant",
                      isUser = false,
                      text = uiState.assistantDialogue,
                    ),
                  overCamera = selectedModel.supportImage && uiState.isCameraEnabled,
                  isStreaming = true,
                  activeSpokenText = if (isActiveSpokenTurn) uiState.activeSpokenText else "",
                  activeSpokenWordIndex =
                    if (isActiveSpokenTurn) uiState.activeSpokenWordIndex else null,
                  activeSpokenWordCharRange =
                    if (isActiveSpokenTurn) uiState.activeSpokenWordCharRange else null,
                  activeSpokenOffsetHint =
                    if (isActiveSpokenTurn) uiState.activeSpokenOffsetHint else 0,
                  onActiveHighlightLineBounds = { topY, bottomY ->
                    highlightScrollRequests.trySend(topY to bottomY)
                  },
                )
              }
            }
            if (uiState.liveTranscript.isNotBlank()) {
              item(key = "live_user_partial") {
                LiveChatTranscriptBubble(
                  turn =
                    LiveChatTurn(
                      id = "live_user_partial",
                      isUser = true,
                      text = uiState.liveTranscript,
                    ),
                  overCamera = selectedModel.supportImage && uiState.isCameraEnabled,
                  isStreaming = true,
                )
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

        // Bottom Voice & Camera Control Dock.
        LiveChatControlDock(
          uiState = uiState,
          supportsVision = selectedModel.supportImage,
          cameraPermissionDenied = isCameraDeniedInView && cameraPermission.isDenied,
          onToggleMic = {
            if (!micPermission.isGranted) {
              micPermission.requestOrRun { viewModel.startOrResumeLiveSession() }
            } else {
              viewModel.toggleMicActive()
            }
          },
          onInterruptOrSendNow = { viewModel.interruptOrSendNow() },
          onToggleCamera = {
            if (uiState.isCameraEnabled) {
              viewModel.setCameraEnabled(false)
            } else {
              cameraPermission.requestOrRun { viewModel.setCameraEnabled(true) }
            }
          },
          onFlipCamera = { viewModel.toggleCameraFacing() },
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
  }
}

@Composable
private fun LiveChatTopStatusBar(
  phase: LiveChatPhase,
  isEchoCancellationActive: Boolean,
  isHardwareAecSupported: Boolean,
  cameraBackdropActive: Boolean,
  onNewSession: () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.weight(1f),
    ) {
      val phaseLabel =
        when (phase) {
          LiveChatPhase.WARMING -> stringResource(R.string.livechat_initializing_title)
          LiveChatPhase.READY -> stringResource(R.string.livechat_status_ready)
          LiveChatPhase.LISTENING -> stringResource(R.string.livechat_status_listening)
          LiveChatPhase.THINKING -> stringResource(R.string.livechat_status_thinking)
          LiveChatPhase.SPEAKING -> stringResource(R.string.livechat_status_speaking)
          LiveChatPhase.PAUSED -> stringResource(R.string.livechat_status_paused)
          LiveChatPhase.ERROR -> stringResource(R.string.livechat_status_error)
        }
      Surface(
        shape = RoundedCornerShape(999.dp),
        color =
          if (cameraBackdropActive) {
            Color.Black.copy(alpha = 0.55f)
          } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
          },
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
      ) {
        Text(
          text = phaseLabel,
          style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
          color = if (cameraBackdropActive) Color.White else MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
      }

      if (isEchoCancellationActive) {
        val aecCd =
          if (isHardwareAecSupported) {
            stringResource(R.string.livechat_hardware_aec_active)
          } else {
            stringResource(R.string.livechat_aec_badge)
          }
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.9f),
          modifier = Modifier.semantics { contentDescription = aecCd },
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.Hearing,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.size(14.dp),
            )
            Text(
              text = stringResource(R.string.livechat_aec_badge),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              maxLines = 1,
            )
          }
        }
      }
    }

    IconButton(onClick = onNewSession) {
      Icon(
        imageVector = Icons.Rounded.Add,
        contentDescription = stringResource(R.string.livechat_cd_new_session),
        tint = if (cameraBackdropActive) Color.White else MaterialTheme.colorScheme.onSurface,
      )
    }
  }
}

@Composable
private fun LiveChatVoiceOrb(
  phase: LiveChatPhase,
  audioLevel: Float,
  isSpeakingTts: Boolean,
  isRunningInference: Boolean,
  isEchoCancellationActive: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val infiniteTransition = rememberInfiniteTransition(label = "liveChatOrbPulse")
  val idleBreathing by
    infiniteTransition.animateFloat(
      initialValue = 0.96f,
      targetValue = 1.04f,
      animationSpec =
        infiniteRepeatable(animation = tween(durationMillis = 1500), repeatMode = RepeatMode.Reverse),
      label = "idleBreathing",
    )

  val levelScale by
    animateFloatAsState(
      targetValue = 1f + (audioLevel.coerceIn(0f, 1f) * 0.22f),
      animationSpec = tween(durationMillis = 90),
      label = "audioLevelScale",
    )

  val orbColor by
    animateColorAsState(
      targetValue =
        when (phase) {
          LiveChatPhase.SPEAKING -> MaterialTheme.colorScheme.tertiary
          LiveChatPhase.THINKING -> MaterialTheme.colorScheme.secondary
          LiveChatPhase.LISTENING -> MaterialTheme.colorScheme.primary
          LiveChatPhase.ERROR -> MaterialTheme.colorScheme.error
          LiveChatPhase.PAUSED,
          LiveChatPhase.READY,
          LiveChatPhase.WARMING -> MaterialTheme.colorScheme.surfaceContainerHighest
        },
      animationSpec = tween(300),
      label = "orbColor",
    )

  val iconTint =
    when (phase) {
      LiveChatPhase.PAUSED,
      LiveChatPhase.READY,
      LiveChatPhase.WARMING -> MaterialTheme.colorScheme.onSurfaceVariant
      else -> Color.White
    }

  val scale =
    when (phase) {
      LiveChatPhase.LISTENING -> levelScale
      LiveChatPhase.SPEAKING,
      LiveChatPhase.THINKING -> idleBreathing
      else -> 1f
    }

  Box(modifier = modifier.size(164.dp), contentAlignment = Alignment.Center) {
    // Outer halo ring.
    Box(
      modifier =
        Modifier.size(152.dp)
          .scale(scale)
          .clip(CircleShape)
          .background(orbColor.copy(alpha = if (isEchoCancellationActive) 0.22f else 0.12f))
    )
    // Inner interactive orb.
    Surface(
      shape = CircleShape,
      color = orbColor,
      tonalElevation = 6.dp,
      shadowElevation = 8.dp,
      modifier =
        Modifier.size(116.dp)
          .scale(if (phase == LiveChatPhase.LISTENING) levelScale else 1f)
          .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onClick,
          ),
    ) {
      Column(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        when {
          phase == LiveChatPhase.THINKING && !isSpeakingTts -> {
            RotationalLoader(size = 34.dp)
          }
          phase == LiveChatPhase.LISTENING || phase == LiveChatPhase.SPEAKING -> {
            AsrWaveformBars(
              audioLevel = if (isSpeakingTts) maxOf(audioLevel, 0.35f) else audioLevel,
              modifier = Modifier.height(34.dp).fillMaxWidth(),
              barCount = 9,
              barColor = iconTint,
            )
          }
          isRunningInference -> {
            RotationalLoader(size = 34.dp)
          }
          else -> {
            Icon(
              imageVector =
                if (phase == LiveChatPhase.PAUSED) Icons.Rounded.MicOff else Icons.Rounded.GraphicEq,
              contentDescription = null,
              tint = iconTint,
              modifier = Modifier.size(36.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun LiveChatStatusCaption(
  uiState: LiveChatUiState,
  cameraBackdropActive: Boolean,
) {
  val captionText =
    when {
      uiState.isSpeakingTts && uiState.isLiveSessionActive ->
        stringResource(R.string.livechat_speaking_interrupt_hint)
      uiState.liveTranscript.isNotBlank() -> uiState.liveTranscript
      uiState.phase == LiveChatPhase.LISTENING -> stringResource(R.string.livechat_listening_hint)
      uiState.phase == LiveChatPhase.PAUSED ||
        (!uiState.isLiveSessionActive && (uiState.isSpeakingTts || uiState.isRunningInference)) ->
        stringResource(R.string.livechat_paused_hint)
      else -> null
    }
  if (captionText != null) {
    Text(
      text = captionText,
      style = MaterialTheme.typography.bodyMedium,
      color =
        if (cameraBackdropActive) {
          Color.White.copy(alpha = 0.92f)
        } else {
          MaterialTheme.colorScheme.onSurfaceVariant
        },
      textAlign = TextAlign.Center,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
    )
  }
}

@Composable
private fun LiveChatTranscriptBubble(
  turn: LiveChatTurn,
  overCamera: Boolean,
  isStreaming: Boolean = false,
  activeSpokenText: String = "",
  activeSpokenWordIndex: Int? = null,
  activeSpokenWordCharRange: IntRange? = null,
  activeSpokenOffsetHint: Int = 0,
  onActiveHighlightLineBounds: (Float, Float) -> Unit = { _, _ -> },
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

    Surface(
      shape = RoundedCornerShape(18.dp),
      color = containerColor,
      border =
        if (isStreaming) {
          BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
        } else {
          null
        },
      modifier = Modifier.fillMaxWidth(0.86f),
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
        val activeTargetOffset =
          highlightResult?.activeSpan?.let { span ->
            span.wordRange?.last ?: span.sentenceRange.first
          }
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
        val currentTargetOffset by rememberUpdatedState(activeTargetOffset)
        val currentOnHighlightLineBounds by rememberUpdatedState(onActiveHighlightLineBounds)

        LaunchedEffect(turn.id, activeLine, activeLine != null) {
          if (activeLine == null) return@LaunchedEffect
          val targetOffset = currentTargetOffset ?: return@LaunchedEffect
          val (layout, coords) =
            snapshotFlow { textLayoutResult to textCoordinates }
              .mapNotNull { (layout, nodeCoords) ->
                if (layout != null && nodeCoords != null && nodeCoords.isAttached) {
                  layout to nodeCoords
                } else {
                  null
                }
              }
              .first()
          val resolvedLine =
            LiveChatSpokenHighlightMatcher.resolveSafeLineIndex(
              textLength = layout.layoutInput.text.length,
              lineCount = layout.lineCount,
              targetOffset = targetOffset,
              lineForOffset = layout::getLineForOffset,
            ) ?: return@LaunchedEffect
          val lineTopInRootY = coords.positionInRoot().y + layout.getLineTop(resolvedLine)
          val lineBottomInRootY = coords.positionInRoot().y + layout.getLineBottom(resolvedLine)
          currentOnHighlightLineBounds(lineTopInRootY, lineBottomInRootY)
        }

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
private fun LiveChatControlDock(
  uiState: LiveChatUiState,
  supportsVision: Boolean,
  cameraPermissionDenied: Boolean,
  onToggleMic: () -> Unit,
  onInterruptOrSendNow: () -> Unit,
  onToggleCamera: () -> Unit,
  onFlipCamera: () -> Unit,
  onToggleKeyboard: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(999.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
    tonalElevation = 4.dp,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (supportsVision) {
        IconButton(onClick = onToggleCamera) {
          Icon(
            imageVector =
              if (uiState.isCameraEnabled) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
            contentDescription = stringResource(R.string.livechat_cd_toggle_camera),
            tint =
              when {
                cameraPermissionDenied -> MaterialTheme.colorScheme.error
                uiState.isCameraEnabled -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
              },
          )
        }
        if (uiState.isCameraEnabled) {
          IconButton(onClick = onFlipCamera) {
            Icon(
              imageVector = Icons.Rounded.Cameraswitch,
              contentDescription = stringResource(R.string.livechat_cd_flip_camera),
            )
          }
        }
      }

      // Primary Microphone / Pause button.
      FilledIconButton(
        onClick = onToggleMic,
        modifier = Modifier.size(56.dp),
        colors =
          IconButtonDefaults.filledIconButtonColors(
            containerColor =
              if (uiState.isLiveSessionActive) {
                MaterialTheme.colorScheme.primary
              } else {
                MaterialTheme.colorScheme.surfaceContainerHighest
              },
            contentColor =
              if (uiState.isLiveSessionActive) {
                MaterialTheme.colorScheme.onPrimary
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
          ),
      ) {
        Icon(
          imageVector = if (uiState.isLiveSessionActive) Icons.Rounded.Mic else Icons.Rounded.MicOff,
          contentDescription =
            if (uiState.isLiveSessionActive) {
              stringResource(R.string.livechat_cd_mute_mic)
            } else {
              stringResource(R.string.livechat_cd_resume_mic)
            },
        )
      }

      // Interrupt AI / Send current spoken transcript immediately.
      if (uiState.isSpeakingTts || uiState.isRunningInference) {
        FilledIconButton(
          onClick = onInterruptOrSendNow,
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
        FilledIconButton(onClick = onInterruptOrSendNow) {
          Icon(
            imageVector = Icons.AutoMirrored.Rounded.Send,
            contentDescription = stringResource(R.string.livechat_cd_send_now),
          )
        }
      }

      IconButton(onClick = onToggleKeyboard) {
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
