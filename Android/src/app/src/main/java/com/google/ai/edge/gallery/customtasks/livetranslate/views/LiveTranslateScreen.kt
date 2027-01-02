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

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.common.InlineEditTranslationDialog
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveSpeechEndpointUiPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.livechat.views.SelectableOrStreamingText
import com.google.ai.edge.gallery.customtasks.livechat.views.appendLiveLoadingSpinner
import com.google.ai.edge.gallery.customtasks.livechat.views.appendLiveSpeechEndpointIndicator
import com.google.ai.edge.gallery.customtasks.livechat.views.rememberLiveSpeechInlineContent
import com.google.ai.edge.gallery.customtasks.livechat.views.resolveStreamingEndpointPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatInitStepStatus
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateMode
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslatePhase
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSpeakerSide
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateTurn
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateTypedInputMode
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateUiState
import com.google.ai.edge.gallery.customtasks.livetranslate.models.liveTranslateInitSteps
import com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels.LiveTranslateViewModel
import com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels.editHistoryEntry
import com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels.retranslateHistoryEntry
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.ALL_SUPPORTED_LANGUAGES
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.getLanguageName
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.ui.common.OnAppBackgroundedEffect
import com.google.ai.edge.gallery.ui.common.PermissionAccessKind
import com.google.ai.edge.gallery.ui.common.RotationalLoader
import com.google.ai.edge.gallery.ui.common.rememberOpenAppPermissionSettings
import com.google.ai.edge.gallery.ui.common.rememberPermissionAccessState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Main Live Translate screen hosting Setup (mode + language pair) and Active Conversation views. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveTranslateScreen(
  isModelReady: Boolean,
  bottomPadding: Dp,
  uiState: LiveTranslateUiState,
  viewModel: LiveTranslateViewModel,
  onSetTopBarVisible: (Boolean) -> Unit,
) {
  val micPermission = rememberPermissionAccessState(PermissionAccessKind.MICROPHONE)
  val openMicPermissionSettings = rememberOpenAppPermissionSettings(PermissionAccessKind.MICROPHONE)
  val snackbarHostState = remember { SnackbarHostState() }

  var pickerSide by remember { mutableStateOf<LiveTranslateSpeakerSide?>(null) }
  var showOptionsSheet by remember { mutableStateOf(false) }

  val isSubsystemsReady =
    isModelReady &&
      uiState.asrReadiness == SpeechEngineReadiness.READY &&
      (uiState.ttsReadiness == SpeechEngineReadiness.READY || !uiState.mode.speaksOutLoud)

  LaunchedEffect(uiState.hasStartedSession) {
    onSetTopBarVisible(!uiState.hasStartedSession)
  }

  DisposableEffect(Unit) {
    onDispose { onSetTopBarVisible(true) }
  }

  BackHandler(enabled = uiState.hasStartedSession) {
    viewModel.returnToSetupScreen()
  }

  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    viewModel.onScreenResume()
  }

  OnAppBackgroundedEffect {
    viewModel.onAppBackgrounded()
  }

  LaunchedEffect(uiState.errorMessage) {
    val msg = uiState.errorMessage ?: return@LaunchedEffect
    snackbarHostState.showSnackbar(msg)
    viewModel.clearErrorMessage()
  }

  // Automatically enter active session once the user grants microphone permission after tapping Start.
  var startRequestedPendingMic by remember { mutableStateOf(false) }
  LaunchedEffect(micPermission.isGranted, isSubsystemsReady, startRequestedPendingMic) {
    if (startRequestedPendingMic && micPermission.isGranted && isSubsystemsReady) {
      startRequestedPendingMic = false
      viewModel.startConversationSession()
    }
  }

  Scaffold(
    snackbarHost = {
      SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier.padding(bottom = bottomPadding).imePadding(),
      )
    },
    containerColor = MaterialTheme.colorScheme.background,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
  ) { innerPadding ->
    if (!uiState.hasStartedSession) {
      LiveTranslateSetupContent(
        uiState = uiState,
        isModelReady = isModelReady,
        isSubsystemsReady = isSubsystemsReady,
        micGranted = micPermission.isGranted,
        micDenied = micPermission.isDenied,
        bottomPadding = bottomPadding,
        contentPadding = innerPadding,
        onPickLanguage = { side -> pickerSide = side },
        onSwapLanguages = { viewModel.swapLanguages() },
        onSelectMode = { mode -> viewModel.setMode(mode) },
        onStartClick = {
          if (!micPermission.isGranted) {
            startRequestedPendingMic = true
          }
          micPermission.requestOrRun { viewModel.startConversationSession() }
        },
        onOpenMicSettings = openMicPermissionSettings,
      )
    } else {
      LiveTranslateConversationContent(
        uiState = uiState,
        bottomPadding = bottomPadding,
        micGranted = micPermission.isGranted,
        onOpenHistory = viewModel::openHistorySheet,
        onToggleTranslation = viewModel::toggleTranslationEnabled,
        onBackToSetup = { viewModel.returnToSetupScreen() },
        onPickLanguage = { side -> pickerSide = side },
        onSwapLanguages = { viewModel.swapLanguages() },
        onSwitchSingleLocaleSide = { side -> viewModel.setActiveSingleLocaleSide(side) },
        onOpenModeSheet = { showOptionsSheet = true },
        onToggleListening = {
          if (uiState.isSessionListening) {
            viewModel.pauseListening()
          } else {
            micPermission.requestOrRun { viewModel.resumeListening() }
          }
        },
        onPauseForTyping = viewModel::pauseListening,
        onCycleTypedInputMode = viewModel::cycleTypedInputMode,
        onSubmitTypedText = viewModel::submitTypedTextForTranslation,
        onReplayTurns = { turns -> viewModel.replayUtteranceTurns(turns) },
        onEditCard = viewModel::editUtteranceCard,
        onRetranslateCard = viewModel::retranslateUtteranceCard,
      )
    }
  }

  if (uiState.isHistorySheetOpen) {
    LiveTranslateHistorySheet(
      sessions = uiState.historySessions,
      replayingTurnId = uiState.replayingTurnId,
      retranslatingEntryIds = uiState.retranslatingHistoryEntryIds,
      isSpeakingTts = uiState.isSpeakingTts,
      loadAudio = viewModel::loadHistoryAudio,
      onToggleTtsReplay = viewModel::toggleHistoryEntryReplay,
      onStopTtsReplay = viewModel::stopHistoryAudioReplay,
      onEditEntry = { sessionId, entryId, newSource, newTranslation ->
        viewModel.editHistoryEntry(sessionId, entryId, newSource, newTranslation)
      },
      onRetranslateEntry = { sessionId, entry, editedSource ->
        viewModel.retranslateHistoryEntry(sessionId, entry, editedSource)
      },
      onNewSession = { viewModel.startNewSession() },
      onDeleteSession = viewModel::deleteHistorySession,
      onClearAll = viewModel::clearAllHistorySessions,
      onDismiss = viewModel::dismissHistorySheet,
    )
  }

  pickerSide?.let { side ->
    val currentSelection =
      if (side == LiveTranslateSpeakerSide.THEIR_LANGUAGE) {
        uiState.theirLanguage
      } else {
        uiState.yourLanguage
      }
    ModalBottomSheet(onDismissRequest = { pickerSide = null }) {
      LiveTranslateLanguagePickerSheet(
        selectedLanguage = currentSelection,
        onSelectLanguage = { lang ->
          viewModel.selectLanguage(side, lang)
          pickerSide = null
        },
      )
    }
  }

  if (showOptionsSheet) {
    ModalBottomSheet(onDismissRequest = { showOptionsSheet = false }) {
      LiveTranslateOptionsSheet(
        currentMode = uiState.mode,
        hasTurns = uiState.turns.isNotEmpty(),
        onSelectMode = { mode ->
          viewModel.setMode(mode)
          showOptionsSheet = false
        },
        onClearConversation = {
          viewModel.clearConversation()
          showOptionsSheet = false
        },
      )
    }
  }
}

@Composable
private fun LiveTranslateSetupContent(
  uiState: LiveTranslateUiState,
  isModelReady: Boolean,
  isSubsystemsReady: Boolean,
  micGranted: Boolean,
  micDenied: Boolean,
  bottomPadding: Dp,
  contentPadding: PaddingValues,
  onPickLanguage: (LiveTranslateSpeakerSide) -> Unit,
  onSwapLanguages: () -> Unit,
  onSelectMode: (LiveTranslateMode) -> Unit,
  onStartClick: () -> Unit,
  onOpenMicSettings: () -> Unit,
) {
  Column(
    modifier =
      Modifier.fillMaxSize()
        .padding(top = contentPadding.calculateTopPadding())
        .padding(horizontal = 20.dp)
        .padding(bottom = maxOf(bottomPadding, 16.dp))
  ) {
    Column(
      modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Spacer(modifier = Modifier.height(12.dp))

      // Language pair row ("German" [Their language]  <->  "English" [Your language]).
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        SetupLanguageCard(
          language = uiState.theirLanguage,
          subtitle = stringResource(R.string.livetranslate_their_language_label),
          onClick = { onPickLanguage(LiveTranslateSpeakerSide.THEIR_LANGUAGE) },
          modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onSwapLanguages) {
          Icon(
            imageVector = Icons.Rounded.SwapHoriz,
            contentDescription = stringResource(R.string.livetranslate_swap_languages_cd),
            tint = MaterialTheme.colorScheme.onSurface,
          )
        }
        SetupLanguageCard(
          language = uiState.yourLanguage,
          subtitle = stringResource(R.string.livetranslate_your_language_label),
          onClick = { onPickLanguage(LiveTranslateSpeakerSide.YOUR_LANGUAGE) },
          modifier = Modifier.weight(1f),
        )
      }

      Spacer(modifier = Modifier.height(20.dp))

      ConversationIllustrationBanner(modifier = Modifier.fillMaxWidth().height(168.dp))

      Spacer(modifier = Modifier.height(20.dp))

      // Mode selector container matching Google Translate's 3-option stacked card.
      Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column {
          LiveTranslateMode.entries.forEachIndexed { index, mode ->
            val selected = uiState.mode == mode
            ModeSelectionRow(
              mode = mode,
              selected = selected,
              onClick = { onSelectMode(mode) },
            )
            if (index < LiveTranslateMode.entries.lastIndex) {
              HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
              )
            }
          }
        }
      }

      Spacer(modifier = Modifier.height(16.dp))

      if (!isSubsystemsReady) {
        LiveTranslateInitStatusRow(isModelReady = isModelReady, uiState = uiState)
      } else if (!micGranted && micDenied) {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.livetranslate_mic_permission_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = stringResource(R.string.livetranslate_mic_permission_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            TextButton(onClick = onOpenMicSettings) {
              Text(stringResource(R.string.livechat_open_settings_button))
            }
          }
        }
      }

      Spacer(modifier = Modifier.height(16.dp))
    }

    Button(
      onClick = onStartClick,
      enabled = isSubsystemsReady,
      shape = RoundedCornerShape(28.dp),
      colors =
        ButtonDefaults.buttonColors(
          containerColor = MaterialTheme.colorScheme.primaryContainer,
          contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
      modifier = Modifier.fillMaxWidth().height(56.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.Mic,
        contentDescription = null,
        modifier = Modifier.size(20.dp),
      )
      Spacer(modifier = Modifier.width(8.dp))
      Text(
        text =
          if (isSubsystemsReady) {
            stringResource(R.string.livetranslate_start_button)
          } else {
            stringResource(R.string.livetranslate_preparing_label)
          },
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Medium,
      )
    }
  }
}

@Composable
private fun SetupLanguageCard(
  language: Language,
  subtitle: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    Surface(
      onClick = onClick,
      shape = RoundedCornerShape(16.dp),
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Box(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = getLanguageName(language),
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Medium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
    Spacer(modifier = Modifier.height(6.dp))
    Text(
      text = subtitle,
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

@Composable
private fun ConversationIllustrationBanner(modifier: Modifier = Modifier) {
  val bgColor = MaterialTheme.colorScheme.surfaceContainerHigh
  val phoneColor = MaterialTheme.colorScheme.surface
  val waveColor = Color(0xFF81C784)
  val leftHair = Color(0xFFEF6C4A)
  val leftSkin = Color(0xFFF3C6A5)
  val leftShirt = Color(0xFF4C8BF5)
  val rightHair = Color(0xFF2E384D)
  val rightSkin = Color(0xFF9E6B52)
  val rightShirt = Color(0xFFF4C542)

  Box(
    modifier = modifier.clip(RoundedCornerShape(24.dp)).background(bgColor),
    contentAlignment = Alignment.Center,
  ) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      val w = size.width
      val h = size.height
      val centerX = w * 0.5f

      // Left speaker bust.
      drawCircle(color = leftShirt, radius = w * 0.13f, center = Offset(w * 0.25f, h * 0.98f))
      drawCircle(color = leftSkin, radius = w * 0.055f, center = Offset(w * 0.25f, h * 0.45f))
      drawCircle(color = leftHair, radius = w * 0.05f, center = Offset(w * 0.24f, h * 0.34f))

      // Right speaker bust.
      drawCircle(color = rightShirt, radius = w * 0.13f, center = Offset(w * 0.75f, h * 0.98f))
      drawCircle(color = rightSkin, radius = w * 0.055f, center = Offset(w * 0.75f, h * 0.45f))
      drawCircle(color = rightHair, radius = w * 0.052f, center = Offset(w * 0.76f, h * 0.36f))

      // Shared phone in center.
      val phoneW = w * 0.095f
      val phoneH = h * 0.36f
      drawRoundRect(
        color = phoneColor,
        topLeft = Offset(centerX - phoneW / 2f, h * 0.54f),
        size = Size(phoneW, phoneH),
        cornerRadius = CornerRadius(12f, 12f),
      )

      // Sound waves above left & right of center phone.
      listOf(-1f, 1f).forEach { dir ->
        for (ring in 1..2) {
          val radius = w * (0.045f * ring)
          drawArc(
            color = waveColor,
            startAngle = if (dir < 0) 140f else -40f,
            sweepAngle = 80f,
            useCenter = false,
            topLeft = Offset(centerX + dir * w * 0.04f - radius, h * 0.42f - radius),
            size = Size(radius * 2f, radius * 2f),
            style = Stroke(width = 5f, cap = StrokeCap.Round),
          )
        }
      }
    }
  }
}

@Composable
private fun ModeSelectionRow(
  mode: LiveTranslateMode,
  selected: Boolean,
  onClick: () -> Unit,
) {
  val icon =
    when (mode) {
      LiveTranslateMode.LISTENING -> Icons.Rounded.Hearing
      LiveTranslateMode.CONVERSATION -> Icons.Rounded.RecordVoiceOver
      LiveTranslateMode.FACE_TO_FACE -> Icons.Rounded.People
      LiveTranslateMode.TEXT_ONLY -> Icons.Rounded.Article
    }
  val rowBg by
    animateColorAsState(
      targetValue =
        if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
        else Color.Transparent,
      label = "modeRowBg",
    )

  Row(
    modifier =
      Modifier.fillMaxWidth()
        .background(rowBg)
        .clickable(onClick = onClick)
        .padding(horizontal = 18.dp, vertical = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint =
        if (selected) MaterialTheme.colorScheme.onSecondaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.size(24.dp),
    )
    Spacer(modifier = Modifier.width(16.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = stringResource(mode.titleResId),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Spacer(modifier = Modifier.height(2.dp))
      Text(
        text = stringResource(mode.descriptionResId),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    if (selected) {
      Spacer(modifier = Modifier.width(8.dp))
      Icon(
        imageVector = Icons.Rounded.Check,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.size(20.dp),
      )
    }
  }
}

@Composable
private fun LiveTranslateInitStatusRow(isModelReady: Boolean, uiState: LiveTranslateUiState) {
  val mainStatus =
    if (isModelReady) LiveChatInitStepStatus.READY else LiveChatInitStepStatus.IN_PROGRESS
  val steps =
    liveTranslateInitSteps(
      mainModelStatus = mainStatus,
      asrReadiness = uiState.asrReadiness,
      ttsReadiness = uiState.ttsReadiness,
    )
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    steps.forEach { step ->
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        when (step.status) {
          LiveChatInitStepStatus.READY ->
            Icon(
              imageVector = Icons.Rounded.CheckCircle,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(14.dp),
            )
          LiveChatInitStepStatus.FAILED ->
            Icon(
              imageVector = Icons.Rounded.ErrorOutline,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier.size(14.dp),
            )
          LiveChatInitStepStatus.IN_PROGRESS -> RotationalLoader(size = 14.dp)
        }
        Text(
          text = stringResource(step.kind.labelResId),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

private val LIVE_TRANSLATE_BG = Color(0xFF121316)
private val LIVE_TRANSLATE_CARD_SURFACE = Color(0xFF1A1C21)
private val LIVE_TRANSLATE_CHIP_BG = Color(0xFF25272E)
private val LIVE_TRANSLATE_DIVIDER = Color(0xFF2C2F37)
private val LIVE_TRANSLATE_WHITE = Color(0xFFF3F4F6)
private val LIVE_TRANSLATE_GREY = Color(0xFF9AA0A6)
private val LIVE_TRANSLATE_MUTED = Color(0xFFC4C7C5)
private val LIVE_TRANSLATE_ACCENT = Color(0xFF8AB4F8)
private val LIVE_TRANSLATE_SOURCE_SOFT = Color(0xFFD8DEE9)

@Composable
private fun LiveTranslateConversationContent(
  uiState: LiveTranslateUiState,
  bottomPadding: Dp,
  micGranted: Boolean,
  onOpenHistory: () -> Unit,
  onToggleTranslation: () -> Unit,
  onBackToSetup: () -> Unit,
  onPickLanguage: (LiveTranslateSpeakerSide) -> Unit,
  onSwapLanguages: () -> Unit,
  onSwitchSingleLocaleSide: (LiveTranslateSpeakerSide) -> Unit,
  onOpenModeSheet: () -> Unit,
  onToggleListening: () -> Unit,
  onPauseForTyping: () -> Unit,
  onCycleTypedInputMode: () -> Unit,
  onSubmitTypedText: (String, LiveTranslateTypedInputMode) -> Unit,
  onReplayTurns: (List<LiveTranslateTurn>) -> Unit,
  onEditCard: (List<String>, String, String) -> Unit,
  onRetranslateCard: (List<String>, String?) -> Unit,
) {
  val listState = rememberLazyListState()
  val coroutineScope = rememberCoroutineScope()
  var editingCard by remember { mutableStateOf<LiveTranslateUtteranceCardData?>(null) }

  val hasLiveSpeech =
    uiState.liveConfirmedTranscript.isNotBlank() ||
      uiState.liveInterimTranscript.isNotBlank() ||
      uiState.liveTranscript.isNotBlank()

  val cards =
    remember(
      uiState.turns,
      uiState.activeUtteranceGroupId,
      uiState.isTranslationEnabled,
      uiState.theirLanguage,
      uiState.yourLanguage,
      uiState.mode,
      uiState.isSingleLocaleAsr,
      uiState.activeListeningSide,
      uiState.isSessionListening,
      uiState.isRecordingAsr,
      uiState.liveTranscript,
      uiState.liveConfirmedTranscript,
      uiState.liveInterimTranscript,
      hasLiveSpeech,
    ) {
      buildUtteranceCards(
        uiState = uiState,
        hasLiveSpeech = hasLiveSpeech,
      )
    }

  val totalItems = cards.size
  var autoFollowBottom by remember { mutableStateOf(true) }
  var isPointerDown by remember { mutableStateOf(false) }
  var isProgrammaticScroll by remember { mutableStateOf(false) }
  var activeAutoScrollJob by remember { mutableStateOf<Job?>(null) }

  val scrollTracker =
    remember(listState) {
      LiveTranslateScrollFollowTracker(
        onAutoFollowChanged = { autoFollow -> autoFollowBottom = autoFollow }
      )
    }

  val userScrollConnection =
    remember(listState, scrollTracker) {
      object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
          if (source == NestedScrollSource.UserInput) {
            scrollTracker.onUserPreScroll(
              deltaY = available.y,
              canScrollBackward = listState.canScrollBackward,
              canScrollForward = listState.canScrollForward,
            )
            if (available.y > 0f) {
              activeAutoScrollJob?.cancel()
            }
          }
          return Offset.Zero
        }
      }
    }

  LaunchedEffect(totalItems) {
    if (totalItems == 0) {
      scrollTracker.resetOnEmpty()
    }
  }

  LaunchedEffect(listState, scrollTracker) {
    snapshotFlow {
      val isUserScrolling = listState.isScrollInProgress && !isProgrammaticScroll
      isUserScrolling to listState.canScrollForward
    }
      .distinctUntilChanged()
      .collect { (isUserScrolling, canScrollFwd) ->
        scrollTracker.onScrollSettled(
          isUserScrolling = isUserScrolling,
          canScrollForward = canScrollFwd,
        )
      }
  }

  LaunchedEffect(listState, scrollTracker) {
    snapshotFlow {
      val info = listState.layoutInfo
      val total = info.totalItemsCount
      val lastVisible = info.visibleItemsInfo.lastOrNull()
      val viewportBottom = info.viewportEndOffset - info.afterContentPadding
      val overhang =
        if (lastVisible == null) 0 else (lastVisible.offset + lastVisible.size) - viewportBottom
      val userInteracting = isPointerDown || (listState.isScrollInProgress && !isProgrammaticScroll)
      LiveTranslateListScrollSnapshot(
        totalItems = total,
        lastVisibleIndex = lastVisible?.index ?: -1,
        overhangPx = overhang,
        canScrollForward = listState.canScrollForward,
        autoFollowBottom = autoFollowBottom && !userInteracting,
        isUserInteracting = userInteracting,
      )
    }
      .distinctUntilChanged()
      .collect { snap ->
        val decision =
          computeLiveTranslateBottomScrollDecision(
            totalItems = snap.totalItems,
            lastVisibleIndex = snap.lastVisibleIndex,
            overhangPx = snap.overhangPx,
            canScrollForward = snap.canScrollForward,
            autoFollowBottom = snap.autoFollowBottom,
            isUserInteracting = snap.isUserInteracting,
          )
        if (decision.shouldScrollToLastItem || decision.scrollDeltaPx > 0) {
          val job =
            coroutineScope.launch {
              isProgrammaticScroll = true
              try {
                if (!scrollTracker.autoFollowBottom || scrollTracker.isPointerDown) {
                  return@launch
                }
                if (decision.shouldScrollToLastItem) {
                  listState.scrollToItem(snap.totalItems - 1)
                }
                if (!scrollTracker.autoFollowBottom || scrollTracker.isPointerDown) {
                  return@launch
                }
                val postInfo = listState.layoutInfo
                val postLast = postInfo.visibleItemsInfo.lastOrNull()
                val postViewportBottom = postInfo.viewportEndOffset - postInfo.afterContentPadding
                val postOverhang =
                  if (postLast != null && postLast.index == snap.totalItems - 1) {
                    (postLast.offset + postLast.size) - postViewportBottom
                  } else {
                    0
                  }
                if (postOverhang > 1 && listState.canScrollForward) {
                  listState.scrollBy(postOverhang.toFloat())
                }
              } finally {
                isProgrammaticScroll = false
              }
            }
          activeAutoScrollJob = job
          job.join()
        }
      }
  }

  val showScrollToBottomButton by remember {
    derivedStateOf { totalItems > 0 && (!autoFollowBottom || listState.canScrollForward) }
  }

  Column(
    modifier = Modifier.fillMaxSize().background(LIVE_TRANSLATE_BG).statusBarsPadding()
  ) {
    // Active Conversation top bar: Back arrow | [ German <-> English ] pill | History + Tune icons.
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(onClick = onBackToSetup) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = stringResource(R.string.cd_navigate_back_icon),
          tint = LIVE_TRANSLATE_WHITE,
        )
      }

      Spacer(modifier = Modifier.weight(1f))

      Surface(
        shape = RoundedCornerShape(24.dp),
        color = LIVE_TRANSLATE_CHIP_BG,
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          TopLanguagePillButton(
            label = getLanguageName(uiState.theirLanguage),
            highlighted =
              uiState.isSingleLocaleAsr &&
                (uiState.mode.isTwoWay || !uiState.isTranslationEnabled) &&
                uiState.activeListeningSide == LiveTranslateSpeakerSide.THEIR_LANGUAGE,
            onClick = { onPickLanguage(LiveTranslateSpeakerSide.THEIR_LANGUAGE) },
          )
          IconButton(onClick = onSwapLanguages, modifier = Modifier.size(30.dp)) {
            Icon(
              imageVector = Icons.Rounded.SwapHoriz,
              contentDescription = stringResource(R.string.livetranslate_swap_languages_cd),
              tint = LIVE_TRANSLATE_WHITE,
              modifier = Modifier.size(18.dp),
            )
          }
          TopLanguagePillButton(
            label = getLanguageName(uiState.yourLanguage),
            highlighted =
              uiState.isSingleLocaleAsr &&
                (uiState.mode.isTwoWay || !uiState.isTranslationEnabled) &&
                uiState.activeListeningSide == LiveTranslateSpeakerSide.YOUR_LANGUAGE,
            onClick = { onPickLanguage(LiveTranslateSpeakerSide.YOUR_LANGUAGE) },
          )
        }
      }

      Spacer(modifier = Modifier.weight(1f))

      IconButton(onClick = onOpenHistory) {
        Icon(
          imageVector = Icons.Rounded.History,
          contentDescription = stringResource(R.string.livetranslate_history_cd),
          tint = LIVE_TRANSLATE_WHITE,
        )
      }

      IconButton(onClick = onOpenModeSheet) {
        Icon(
          imageVector = Icons.Rounded.Tune,
          contentDescription = stringResource(R.string.livetranslate_mode_picker_title),
          tint = LIVE_TRANSLATE_WHITE,
        )
      }
    }

    // When using single-locale ASR (ML Kit / System Speech) in 2-way mode or Live Transcribe,
    // allow tapping which side the microphone listens to.
    if (uiState.isSingleLocaleAsr && (uiState.mode.isTwoWay || !uiState.isTranslationEnabled)) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        FilterChip(
          selected = uiState.activeListeningSide == LiveTranslateSpeakerSide.THEIR_LANGUAGE,
          onClick = { onSwitchSingleLocaleSide(LiveTranslateSpeakerSide.THEIR_LANGUAGE) },
          label = { Text(getLanguageName(uiState.theirLanguage)) },
          leadingIcon = {
            Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(15.dp))
          },
        )
        FilterChip(
          selected = uiState.activeListeningSide == LiveTranslateSpeakerSide.YOUR_LANGUAGE,
          onClick = { onSwitchSingleLocaleSide(LiveTranslateSpeakerSide.YOUR_LANGUAGE) },
          label = { Text(getLanguageName(uiState.yourLanguage)) },
          leadingIcon = {
            Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(15.dp))
          },
        )
      }
    }

    // Main viewport showing chronological utterance cards inserted at the bottom like Google Live Translate.
    BoxWithConstraints(
      modifier =
        Modifier.weight(1f)
          .fillMaxWidth()
          .pointerInput(scrollTracker) {
            awaitPointerEventScope {
              while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.any { it.pressed }
                isPointerDown = pressed
                scrollTracker.onPointerPressedChanged(pressed)
                if (pressed) {
                  activeAutoScrollJob?.cancel()
                }
              }
            }
          },
    ) {
      val availableViewportHeight = maxHeight
      if (uiState.mode == LiveTranslateMode.FACE_TO_FACE) {
        LiveTranslateFaceToFaceSplitView(
          activeCard = cards.lastOrNull(),
          uiState = uiState,
          hasLiveSpeech = hasLiveSpeech,
          onReplayTurns = onReplayTurns,
          onEditCard = { card -> editingCard = card },
          onRetranslateCard = { card -> onRetranslateCard(card.turns.map { it.id }, null) },
          modifier = Modifier.fillMaxSize(),
        )
      } else if (cards.isEmpty()) {
        val hintText =
          when {
            !uiState.isTranslationEnabled ->
              stringResource(
                R.string.livetranslate_transcribe_empty_hint,
                getLanguageName(uiState.activeListeningLanguage),
              )
            uiState.mode.isTwoWay ->
              stringResource(
                R.string.livetranslate_empty_conversation_hint,
                getLanguageName(uiState.theirLanguage),
                getLanguageName(uiState.yourLanguage),
              )
            else ->
              stringResource(
                R.string.livetranslate_empty_listening_hint,
                getLanguageName(uiState.theirLanguage),
                getLanguageName(uiState.yourLanguage),
              )
          }
        Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
          Text(
            text = hintText,
            style = MaterialTheme.typography.bodyLarge,
            color = LIVE_TRANSLATE_GREY,
            textAlign = TextAlign.Center,
          )
        }
      } else {
        LazyColumn(
          state = listState,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.fillMaxSize().nestedScroll(userScrollConnection),
        ) {
          items(items = cards, key = { it.cardId }) { card ->
            LiveTranslateUtteranceCard(
              card = card,
              uiState = uiState,
              hasLiveSpeech = hasLiveSpeech,
              availableViewportHeight = availableViewportHeight,
              onReplayTurns = onReplayTurns,
              onEditCard = { editingCard = card },
              onRetranslateCard = { onRetranslateCard(card.turns.map { it.id }, null) },
              modifier =
                Modifier.animateItem(
                  fadeInSpec = null,
                  placementSpec = tween(durationMillis = 90),
                  fadeOutSpec = tween(durationMillis = 90),
                ),
            )
          }
        }
      }

      androidx.compose.animation.AnimatedVisibility(
        visible = uiState.mode != LiveTranslateMode.FACE_TO_FACE && showScrollToBottomButton,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
      ) {
        SmallFloatingActionButton(
          onClick = {
            scrollTracker.onJumpToBottomClicked()
            activeAutoScrollJob?.cancel()
            activeAutoScrollJob =
              coroutineScope.launch {
                if (totalItems > 0) {
                  isProgrammaticScroll = true
                  try {
                    listState.animateScrollToItem(totalItems - 1)
                    val postInfo = listState.layoutInfo
                    val postLast = postInfo.visibleItemsInfo.lastOrNull()
                    val postViewportBottom = postInfo.viewportEndOffset - postInfo.afterContentPadding
                    val postOverhang =
                      if (postLast != null && postLast.index == totalItems - 1) {
                        (postLast.offset + postLast.size) - postViewportBottom
                      } else {
                        0
                      }
                    if (postOverhang > 1 && listState.canScrollForward) {
                      listState.animateScrollBy(postOverhang.toFloat())
                    }
                  } finally {
                    isProgrammaticScroll = false
                  }
                }
              }
          },
          shape = CircleShape,
          containerColor = LIVE_TRANSLATE_CHIP_BG,
          contentColor = LIVE_TRANSLATE_WHITE,
        ) {
          Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = stringResource(R.string.livetranslate_scroll_bottom_cd),
          )
        }
      }
    }

    // Bottom glowing Listening / Transcribing wave + Mode + Translate Toggle + Pause/Resume + Typing dock.
    LiveTranslateBottomDock(
      uiState = uiState,
      bottomPadding = bottomPadding,
      micGranted = micGranted,
      onOpenModeSheet = onOpenModeSheet,
      onToggleTranslation = onToggleTranslation,
      onToggleListening = onToggleListening,
      onPauseForTyping = onPauseForTyping,
      onCycleTypedInputMode = onCycleTypedInputMode,
      onSubmitTypedText = onSubmitTypedText,
    )
  }

  editingCard?.let { card ->
    val joinedSource =
      com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
        .joinClauses(card.turns.mapNotNull { it.sourceText.trim().takeIf(String::isNotEmpty) })
    val joinedTranslation =
      com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
        .joinClauses(card.turns.mapNotNull { it.translatedText.trim().takeIf(String::isNotEmpty) })
    val turnIds = card.turns.map { it.id }
    InlineEditTranslationDialog(
      initialSourceText = joinedSource,
      initialTranslatedText = joinedTranslation,
      canRetranslate = uiState.isTranslationEnabled && turnIds.isNotEmpty(),
      onSaveOnly = { editedSource, editedTranslation ->
        onEditCard(turnIds, editedSource, editedTranslation)
        editingCard = null
      },
      onSaveAndRetranslate = { editedSource ->
        onRetranslateCard(turnIds, editedSource)
        editingCard = null
      },
      onDismiss = { editingCard = null },
    )
  }
}

private data class LiveTranslateUtteranceCardData(
  val cardId: String,
  val utteranceGroupId: Long,
  val turns: List<LiveTranslateTurn>,
  val sourceLanguage: Language,
  val targetLanguage: Language,
  val isLiveActive: Boolean,
)

private fun buildUtteranceCards(
  uiState: LiveTranslateUiState,
  hasLiveSpeech: Boolean,
): List<LiveTranslateUtteranceCardData> {
  val grouped = LinkedHashMap<String, MutableList<LiveTranslateTurn>>()
  for (turn in uiState.turns) {
    val key =
      if (turn.utteranceGroupId > 0L) "utterance_${turn.utteranceGroupId}"
      else "turn_${turn.id}"
    grouped.getOrPut(key) { mutableListOf() }.add(turn)
  }

  val activeKey = "utterance_${uiState.activeUtteranceGroupId}"
  val result =
    grouped.entries.map { (key, groupTurns) ->
      val first = groupTurns.first()
      LiveTranslateUtteranceCardData(
        cardId = key,
        utteranceGroupId = first.utteranceGroupId,
        turns = groupTurns,
        sourceLanguage = first.sourceLanguage,
        targetLanguage = first.targetLanguage,
        isLiveActive =
          key == activeKey &&
            (hasLiveSpeech || (uiState.isSessionListening && uiState.isRecordingAsr)),
      )
    }.toMutableList()

  if (hasLiveSpeech && result.none { it.cardId == activeKey }) {
    val liveDirection =
      if (!uiState.isTranslationEnabled) {
        val src =
          if (uiState.isSingleLocaleAsr || !uiState.mode.isTwoWay) {
            uiState.activeListeningLanguage
          } else {
            uiState.theirLanguage
          }
        val tgt = if (src == uiState.theirLanguage) uiState.yourLanguage else uiState.theirLanguage
        src to tgt
      } else {
        val resolved =
          LiveTranslateLanguageHelper.resolveDirection(
            utterance = uiState.liveTranscript.ifBlank { uiState.liveConfirmedTranscript },
            theirLanguage = uiState.theirLanguage,
            yourLanguage = uiState.yourLanguage,
            mode = uiState.mode,
            singleLocaleActiveSide =
              if (uiState.isSingleLocaleAsr) uiState.activeListeningSide else null,
            lastSpeakerSide = uiState.turns.lastOrNull()?.speakerSide,
            asrDetectedLanguageCode = uiState.liveDetectedAsrLanguageCode,
            asrDetectedConfidence = uiState.liveDetectedAsrLanguageConfidence,
            textLanguageConfidences = uiState.liveDetectedTextLanguageConfidences,
          )
        resolved.sourceLanguage to resolved.targetLanguage
      }
    result.add(
      LiveTranslateUtteranceCardData(
        cardId = activeKey,
        utteranceGroupId = uiState.activeUtteranceGroupId,
        turns = emptyList(),
        sourceLanguage = liveDirection.first,
        targetLanguage = liveDirection.second,
        isLiveActive = true,
      )
    )
  }
  return result
}

internal data class LiveTranslateCardHeightSpec(
  val sourceFourLineMaxHeightDp: Float,
  val translationMaxHeightDp: Float,
  val transcribeMaxHeightDp: Float,
)

internal fun computeLiveTranslateCardHeightSpec(
  availableViewportHeightDp: Float,
  sourceLineHeightPx: Float,
  density: Float,
): LiveTranslateCardHeightSpec {
  val safeDensity = density.coerceAtLeast(0.5f)
  val sourceFourLineDp = (sourceLineHeightPx * 4f) / safeDensity + 2f
  val remainingForTranslationDp =
    (availableViewportHeightDp - 116f - sourceFourLineDp).coerceAtLeast(180f)
  val remainingForTranscribeDp = (availableViewportHeightDp - 88f).coerceAtLeast(220f)
  return LiveTranslateCardHeightSpec(
    sourceFourLineMaxHeightDp = sourceFourLineDp,
    translationMaxHeightDp = remainingForTranslationDp,
    transcribeMaxHeightDp = remainingForTranscribeDp,
  )
}

private data class LiveTranslateListScrollSnapshot(
  val totalItems: Int,
  val lastVisibleIndex: Int,
  val overhangPx: Int,
  val canScrollForward: Boolean,
  val autoFollowBottom: Boolean,
  val isUserInteracting: Boolean = false,
)

internal data class LiveTranslateBottomScrollDecision(
  val shouldScrollToLastItem: Boolean,
  val scrollDeltaPx: Int,
)

internal fun computeLiveTranslateBottomScrollDecision(
  totalItems: Int,
  lastVisibleIndex: Int,
  overhangPx: Int,
  canScrollForward: Boolean,
  autoFollowBottom: Boolean,
  isUserInteracting: Boolean = false,
): LiveTranslateBottomScrollDecision {
  if (totalItems <= 0 || !autoFollowBottom || isUserInteracting) {
    return LiveTranslateBottomScrollDecision(
      shouldScrollToLastItem = false,
      scrollDeltaPx = 0,
    )
  }
  val lastIndex = totalItems - 1
  if (lastVisibleIndex < lastIndex) {
    return LiveTranslateBottomScrollDecision(
      shouldScrollToLastItem = true,
      scrollDeltaPx = 0,
    )
  }
  val positiveOverhang = overhangPx.coerceAtLeast(0)
  val delta = if (canScrollForward && positiveOverhang > 1) positiveOverhang else 0
  return LiveTranslateBottomScrollDecision(
    shouldScrollToLastItem = false,
    scrollDeltaPx = delta,
  )
}

/**
 * Pure state machine governing Google Live Translate auto-follow vs free history scrolling.
 * Unpins synchronously whenever user drags upward (`deltaY > 0f`) and keeps auto-follow disabled
 * until the user scrolls back down to the bottom or taps the Jump-to-Bottom action.
 */
internal class LiveTranslateScrollFollowTracker(
  private val onAutoFollowChanged: ((Boolean) -> Unit)? = null,
) {
  var autoFollowBottom: Boolean = true
    private set(value) {
      if (field != value) {
        field = value
        onAutoFollowChanged?.invoke(value)
      }
    }

  var isPointerDown: Boolean = false
    private set

  private var lastUserScrollDeltaY: Float = 0f

  fun resetOnEmpty() {
    lastUserScrollDeltaY = 0f
    autoFollowBottom = true
  }

  fun onPointerPressedChanged(pressed: Boolean) {
    isPointerDown = pressed
    if (pressed) {
      lastUserScrollDeltaY = 0f
    }
  }

  fun onUserPreScroll(
    deltaY: Float,
    canScrollBackward: Boolean,
    canScrollForward: Boolean,
  ) {
    if (deltaY > 0f && (canScrollBackward || canScrollForward)) {
      lastUserScrollDeltaY = deltaY
      autoFollowBottom = false
    } else if (deltaY < 0f) {
      lastUserScrollDeltaY = deltaY
      if (!canScrollForward) {
        autoFollowBottom = true
      }
    }
  }

  fun onScrollSettled(
    isUserScrolling: Boolean,
    canScrollForward: Boolean,
  ) {
    if (!isUserScrolling && !canScrollForward && lastUserScrollDeltaY <= 0f) {
      autoFollowBottom = true
    }
  }

  fun onJumpToBottomClicked() {
    lastUserScrollDeltaY = -1f
    autoFollowBottom = true
  }
}

private suspend fun ScrollState.scrollToEndSmoothly(snapThresholdPx: Int = 180) {
  val target = maxValue
  if (target <= 0 || value == target) return
  if (target - value > snapThresholdPx) {
    scrollTo(target)
  } else {
    animateScrollTo(
      value = target,
      animationSpec = tween(durationMillis = 70, easing = FastOutSlowInEasing),
    )
  }
}

@Composable
private fun ScrollableFoldedTextBox(
  scrollState: ScrollState,
  isFolded: Boolean,
  maxHeight: Dp,
  fadeColor: Color,
  content: @Composable () -> Unit,
) {
  if (!isFolded) {
    content()
    return
  }
  Box(modifier = Modifier.fillMaxWidth()) {
    Box(
      modifier =
        Modifier.fillMaxWidth()
          .heightIn(max = maxHeight)
          .verticalScroll(scrollState),
    ) {
      content()
    }
    if (scrollState.canScrollBackward) {
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .height(10.dp)
            .align(Alignment.TopCenter)
            .background(Brush.verticalGradient(listOf(fadeColor, Color.Transparent))),
      )
    }
    if (scrollState.canScrollForward) {
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .height(10.dp)
            .align(Alignment.BottomCenter)
            .background(Brush.verticalGradient(listOf(Color.Transparent, fadeColor))),
      )
    }
  }
}

@Composable
private fun LiveTranslateUtteranceCard(
  card: LiveTranslateUtteranceCardData,
  uiState: LiveTranslateUiState,
  hasLiveSpeech: Boolean,
  availableViewportHeight: Dp,
  onReplayTurns: (List<LiveTranslateTurn>) -> Unit,
  onEditCard: () -> Unit,
  onRetranslateCard: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var isExpanded by rememberSaveable(card.cardId) { mutableStateOf(false) }
  var hasSourceTextOverflow by remember(card.cardId) { mutableStateOf(false) }
  val sourceScrollState = rememberScrollState()

  val finishedParts =
    buildList {
      for (turn in card.turns) {
        val text = turn.sourceText.trim()
        if (text.isNotEmpty()) add(text)
      }
      if (card.isLiveActive) {
        val confirmedLive = uiState.liveConfirmedTranscript.trim()
        if (confirmedLive.isNotEmpty()) add(confirmedLive)
      }
    }
  val finishedSourceText =
    com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
      .joinClauses(finishedParts)
  val interimSourceText =
    if (card.isLiveActive) {
      when {
        uiState.liveInterimTranscript.isNotBlank() -> uiState.liveInterimTranscript.trim()
        uiState.liveConfirmedTranscript.isBlank() && uiState.liveTranscript.isNotBlank() ->
          uiState.liveTranscript.trim()
        else -> ""
      }
    } else {
      ""
    }

  val showAsrIndicator =
    card.isLiveActive &&
      hasLiveSpeech &&
      uiState.isSessionListening &&
      (uiState.phase == LiveTranslatePhase.LISTENING ||
        uiState.isRecordingAsr ||
        uiState.silenceEndpointStatus.phase != LiveSpeechEndpointUiPhase.NONE)

  val inlineContent =
    rememberLiveSpeechInlineContent(
      status = uiState.silenceEndpointStatus,
      indicatorColor = LIVE_TRANSLATE_ACCENT,
      pillBackgroundColor = LIVE_TRANSLATE_CHIP_BG,
      pillBorderColor = LIVE_TRANSLATE_ACCENT.copy(alpha = 0.45f),
    )
  val endpointPhase =
    resolveStreamingEndpointPhase(
      isStreaming = showAsrIndicator,
      status = uiState.silenceEndpointStatus,
    )

  val speakableTurns = remember(card.turns) { card.turns.filter { it.translatedText.isNotBlank() } }
  val speakableIds = remember(speakableTurns) { speakableTurns.map { it.id }.toSet() }
  val isPlayingTts =
    uiState.isSpeakingTts && uiState.replayingTurnId != null && uiState.replayingTurnId in speakableIds
  val replayCd =
    stringResource(
      if (isPlayingTts) R.string.livetranslate_stop_playback_cd
      else R.string.livetranslate_replay_cd
    )
  val expandCd = stringResource(R.string.livetranslate_expand_cd)

  val combinedTranslation =
    remember(card.turns) {
      com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
        .joinClauses(
          card.turns.mapNotNull { it.translatedText.trim().takeIf { txt -> txt.isNotEmpty() } }
        )
    }
  val hasAnyTranslationOrTranslating =
    card.turns.any { it.translatedText.isNotBlank() || it.isTranslating }
  val showTranslationSection =
    hasAnyTranslationOrTranslating ||
      (uiState.isTranslationEnabled &&
        (card.isLiveActive || card.turns.any { !it.isTranscriptionOnly }))
  val showTranslationLoading =
    showTranslationSection &&
      (showAsrIndicator || card.turns.any { it.isTranslating })

  val finishedSourceColor =
    if (showTranslationSection) LIVE_TRANSLATE_SOURCE_SOFT else LIVE_TRANSLATE_WHITE
  val waitingLabel = stringResource(R.string.livetranslate_status_listening)
  val annotatedSourceText =
    remember(
      finishedSourceText,
      interimSourceText,
      endpointPhase,
      uiState.silenceEndpointStatus.remainingMs,
      waitingLabel,
      finishedSourceColor,
    ) {
      buildLiveTranslateSourceAnnotatedText(
        finishedSourceText = finishedSourceText,
        interimSourceText = interimSourceText,
        endpointPhase = endpointPhase,
        remainingMs = uiState.silenceEndpointStatus.remainingMs,
        waitingLabel = waitingLabel,
        finishedTextColor = finishedSourceColor,
      )
    }

  val translatingPlaceholder = stringResource(R.string.livetranslate_status_translating)
  val annotatedTranslationText =
    remember(combinedTranslation, showTranslationLoading, translatingPlaceholder) {
      buildLiveTranslateTranslationAnnotatedText(
        combinedTranslation = combinedTranslation,
        showTranslationLoading = showTranslationLoading,
        translatingPlaceholder = translatingPlaceholder,
      )
    }

  val sourceFontSize = if (showTranslationSection) 16.sp else 22.sp
  val sourceLineHeight = if (showTranslationSection) 22.sp else 30.sp
  val density = LocalDensity.current
  val heightSpec =
    remember(availableViewportHeight, sourceLineHeight, density.density, density.fontScale) {
      with(density) {
        computeLiveTranslateCardHeightSpec(
          availableViewportHeightDp = availableViewportHeight.value,
          sourceLineHeightPx = sourceLineHeight.toPx(),
          density = density.density,
        )
      }
    }
  val sourceFoldedMaxHeight =
    if (showTranslationSection) {
      heightSpec.sourceFourLineMaxHeightDp.dp
    } else {
      heightSpec.transcribeMaxHeightDp.dp
    }

  val latestSourceText by rememberUpdatedState(annotatedSourceText.text)
  val latestTranslationText by rememberUpdatedState(annotatedTranslationText.text)

  LaunchedEffect(card.cardId, card.isLiveActive, isExpanded, showTranslationSection) {
    if (!card.isLiveActive || isExpanded) return@LaunchedEffect
    snapshotFlow {
      Triple(latestSourceText, latestTranslationText, sourceScrollState.maxValue)
    }
      .distinctUntilChanged()
      .collect { (_, _, _) ->
        sourceScrollState.scrollToEndSmoothly()
      }
  }

  val canExpandOrCollapse =
    isExpanded || sourceScrollState.maxValue > 0 || hasSourceTextOverflow

  Surface(
    color = LIVE_TRANSLATE_CARD_SURFACE,
    shape = RoundedCornerShape(20.dp),
    border =
      BorderStroke(
        width = 1.dp,
        color =
          if (card.isLiveActive) LIVE_TRANSLATE_ACCENT.copy(alpha = 0.45f)
          else LIVE_TRANSLATE_DIVIDER,
      ),
    modifier = modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text =
            if (!showTranslationSection) {
              stringResource(
                R.string.livetranslate_transcribe_header,
                getLanguageName(card.sourceLanguage),
              )
            } else {
              "${getLanguageName(card.sourceLanguage)} \u2192 ${getLanguageName(card.targetLanguage)}"
            },
          style = MaterialTheme.typography.titleSmall,
          color = if (card.isLiveActive) LIVE_TRANSLATE_ACCENT else LIVE_TRANSLATE_MUTED,
          modifier = Modifier.weight(1f),
        )
        if (showTranslationSection) {
          Surface(
            onClick = { onReplayTurns(card.turns) },
            enabled = speakableTurns.isNotEmpty(),
            shape = CircleShape,
            color = LIVE_TRANSLATE_CHIP_BG,
            modifier = Modifier.size(34.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector =
                  if (isPlayingTts) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = replayCd,
                tint =
                  when {
                    isPlayingTts -> LIVE_TRANSLATE_ACCENT
                    speakableTurns.isNotEmpty() -> LIVE_TRANSLATE_WHITE
                    else -> LIVE_TRANSLATE_GREY.copy(alpha = 0.45f)
                  },
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
        if (!showAsrIndicator && card.turns.isNotEmpty()) {
          Spacer(modifier = Modifier.width(6.dp))
          Surface(
            onClick = onEditCard,
            shape = CircleShape,
            color = LIVE_TRANSLATE_CHIP_BG,
            modifier = Modifier.size(34.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Rounded.Edit,
                contentDescription = stringResource(R.string.livetranslate_edit_cd),
                tint = LIVE_TRANSLATE_WHITE,
                modifier = Modifier.size(17.dp),
              )
            }
          }
          if (uiState.isTranslationEnabled) {
            val isCardTranslating = card.turns.any { it.isTranslating }
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
              onClick = onRetranslateCard,
              enabled = !isCardTranslating,
              shape = CircleShape,
              color = LIVE_TRANSLATE_CHIP_BG,
              modifier = Modifier.size(34.dp),
            ) {
              Box(contentAlignment = Alignment.Center) {
                if (isCardTranslating) {
                  CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = LIVE_TRANSLATE_ACCENT,
                    modifier = Modifier.size(15.dp),
                  )
                } else {
                  Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.livetranslate_retranslate_cd),
                    tint = LIVE_TRANSLATE_WHITE,
                    modifier = Modifier.size(18.dp),
                  )
                }
              }
            }
          }
        }
        if (canExpandOrCollapse) {
          Spacer(modifier = Modifier.width(6.dp))
          Surface(
            onClick = { isExpanded = !isExpanded },
            shape = CircleShape,
            color = LIVE_TRANSLATE_CHIP_BG,
            modifier = Modifier.size(34.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector =
                  if (isExpanded) Icons.Rounded.KeyboardArrowUp
                  else Icons.Rounded.KeyboardArrowDown,
                contentDescription = expandCd,
                tint = LIVE_TRANSLATE_WHITE,
                modifier = Modifier.size(20.dp),
              )
            }
          }
        }
      }

      if (annotatedSourceText.isNotEmpty()) {
        Spacer(modifier = Modifier.height(6.dp))

        ScrollableFoldedTextBox(
          scrollState = sourceScrollState,
          isFolded = card.isLiveActive && !isExpanded,
          maxHeight = sourceFoldedMaxHeight,
          fadeColor = LIVE_TRANSLATE_CARD_SURFACE,
        ) {
          SelectableOrStreamingText(
            text = annotatedSourceText,
            inlineContent = inlineContent,
            disableSelection = showAsrIndicator,
            fontSize = sourceFontSize,
            lineHeight = sourceLineHeight,
            color = finishedSourceColor,
            maxLines = if (!card.isLiveActive && !isExpanded) 4 else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result ->
              if (result.hasVisualOverflow) {
                hasSourceTextOverflow = true
              }
            },
            modifier = Modifier.fillMaxWidth(),
          )
        }
      }

      if (showTranslationSection && annotatedTranslationText.isNotEmpty()) {
        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = LIVE_TRANSLATE_DIVIDER, thickness = 1.dp)
        Spacer(modifier = Modifier.height(8.dp))

        SelectableOrStreamingText(
          text = annotatedTranslationText,
          inlineContent = inlineContent,
          disableSelection = showTranslationLoading,
          fontSize = 23.sp,
          lineHeight = 31.sp,
          color = LIVE_TRANSLATE_WHITE,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }
  }
}

internal fun buildLiveTranslateSourceAnnotatedText(
  finishedSourceText: String,
  interimSourceText: String,
  endpointPhase: LiveSpeechEndpointUiPhase,
  remainingMs: Long,
  waitingLabel: String,
  finishedTextColor: Color = LIVE_TRANSLATE_WHITE,
): AnnotatedString = buildAnnotatedString {
  if (finishedSourceText.isNotEmpty()) {
    withStyle(SpanStyle(color = finishedTextColor)) {
      append(finishedSourceText)
    }
  }
  if (interimSourceText.isNotEmpty()) {
    if (finishedSourceText.isNotEmpty()) {
      append(" ")
    }
    withStyle(SpanStyle(color = LIVE_TRANSLATE_GREY)) {
      append(interimSourceText)
    }
  }
  if (endpointPhase != LiveSpeechEndpointUiPhase.NONE) {
    if (length == 0 && waitingLabel.isNotBlank()) {
      withStyle(SpanStyle(color = LIVE_TRANSLATE_GREY, fontStyle = FontStyle.Italic)) {
        append(waitingLabel)
      }
    }
    appendLiveSpeechEndpointIndicator(phase = endpointPhase, remainingMs = remainingMs)
  }
}

internal fun buildLiveTranslateTranslationAnnotatedText(
  combinedTranslation: String,
  showTranslationLoading: Boolean,
  translatingPlaceholder: String,
): AnnotatedString = buildAnnotatedString {
  when {
    combinedTranslation.isNotBlank() -> {
      withStyle(SpanStyle(color = LIVE_TRANSLATE_WHITE)) {
        append(combinedTranslation)
      }
      if (showTranslationLoading) {
        appendLiveLoadingSpinner()
      }
    }
    showTranslationLoading -> {
      withStyle(SpanStyle(color = LIVE_TRANSLATE_GREY, fontStyle = FontStyle.Italic)) {
        append(translatingPlaceholder)
      }
      appendLiveLoadingSpinner()
    }
  }
}

@Composable
private fun TopLanguagePillButton(
  label: String,
  highlighted: Boolean,
  onClick: () -> Unit,
) {
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(18.dp),
    color = if (highlighted) LIVE_TRANSLATE_ACCENT.copy(alpha = 0.22f) else Color.Transparent,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelLarge,
      fontWeight = FontWeight.Medium,
      color = if (highlighted) LIVE_TRANSLATE_ACCENT else LIVE_TRANSLATE_WHITE,
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
    )
  }
}

@Composable
private fun LiveTranslateFaceToFaceSplitView(
  activeCard: LiveTranslateUtteranceCardData?,
  uiState: LiveTranslateUiState,
  hasLiveSpeech: Boolean,
  onReplayTurns: (List<LiveTranslateTurn>) -> Unit,
  onEditCard: (LiveTranslateUtteranceCardData) -> Unit,
  onRetranslateCard: (LiveTranslateUtteranceCardData) -> Unit,
  modifier: Modifier = Modifier,
) {
  val finishedParts =
    buildList {
      if (activeCard != null) {
        for (turn in activeCard.turns) {
          val text = turn.sourceText.trim()
          if (text.isNotEmpty()) add(text)
        }
        if (activeCard.isLiveActive) {
          val confirmedLive = uiState.liveConfirmedTranscript.trim()
          if (confirmedLive.isNotEmpty()) add(confirmedLive)
        }
      }
    }
  val finishedSourceText =
    com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
      .joinClauses(finishedParts)
  val interimSourceText =
    if (activeCard?.isLiveActive == true) {
      when {
        uiState.liveInterimTranscript.isNotBlank() -> uiState.liveInterimTranscript.trim()
        uiState.liveConfirmedTranscript.isBlank() && uiState.liveTranscript.isNotBlank() ->
          uiState.liveTranscript.trim()
        else -> ""
      }
    } else {
      ""
    }
  val showAsrIndicator =
    activeCard?.isLiveActive == true &&
      hasLiveSpeech &&
      uiState.isSessionListening &&
      (uiState.phase == LiveTranslatePhase.LISTENING ||
        uiState.isRecordingAsr ||
        uiState.silenceEndpointStatus.phase != LiveSpeechEndpointUiPhase.NONE)
  val inlineContent =
    rememberLiveSpeechInlineContent(
      status = uiState.silenceEndpointStatus,
      indicatorColor = LIVE_TRANSLATE_ACCENT,
      pillBackgroundColor = LIVE_TRANSLATE_CHIP_BG,
      pillBorderColor = LIVE_TRANSLATE_ACCENT.copy(alpha = 0.45f),
    )
  val endpointPhase =
    resolveStreamingEndpointPhase(
      isStreaming = showAsrIndicator,
      status = uiState.silenceEndpointStatus,
    )
  val waitingLabel = stringResource(R.string.livetranslate_status_listening)
  val annotatedSourceText =
    remember(
      finishedSourceText,
      interimSourceText,
      endpointPhase,
      uiState.silenceEndpointStatus.remainingMs,
      waitingLabel,
    ) {
      buildLiveTranslateSourceAnnotatedText(
        finishedSourceText = finishedSourceText,
        interimSourceText = interimSourceText,
        endpointPhase = endpointPhase,
        remainingMs = uiState.silenceEndpointStatus.remainingMs,
        waitingLabel = waitingLabel,
        finishedTextColor = LIVE_TRANSLATE_WHITE,
      )
    }

  val combinedTranslation =
    remember(activeCard?.turns) {
      com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
        .joinClauses(
          activeCard?.turns?.mapNotNull { it.translatedText.trim().takeIf(String::isNotEmpty) }.orEmpty()
        )
    }
  val hasAnyTranslationOrTranslating =
    activeCard?.turns?.any { it.translatedText.isNotBlank() || it.isTranslating } == true
  val showTranslationSection =
    activeCard != null &&
      (hasAnyTranslationOrTranslating ||
        (uiState.isTranslationEnabled &&
          (activeCard.isLiveActive || activeCard.turns.any { !it.isTranscriptionOnly })))
  val showTranslationLoading =
    showTranslationSection &&
      (showAsrIndicator || activeCard?.turns?.any { it.isTranslating } == true)
  val translatingPlaceholder = stringResource(R.string.livetranslate_status_translating)
  val annotatedTranslationText =
    remember(combinedTranslation, showTranslationLoading, translatingPlaceholder) {
      buildLiveTranslateTranslationAnnotatedText(
        combinedTranslation = combinedTranslation,
        showTranslationLoading = showTranslationLoading,
        translatingPlaceholder = translatingPlaceholder,
      )
    }

  val activeSpeakerSide =
    when {
      activeCard != null && activeCard.turns.isNotEmpty() -> activeCard.turns.first().speakerSide
      activeCard != null && activeCard.sourceLanguage == uiState.yourLanguage ->
        LiveTranslateSpeakerSide.YOUR_LANGUAGE
      else -> LiveTranslateSpeakerSide.THEIR_LANGUAGE
    }

  val speakableIds =
    remember(activeCard?.turns) {
      activeCard?.turns?.filter { it.translatedText.isNotBlank() }?.map { it.id }?.toSet().orEmpty()
    }
  val isPlayingTts =
    uiState.isSpeakingTts && uiState.replayingTurnId != null && uiState.replayingTurnId in speakableIds
  val canShowTurnActions = activeCard != null && !showAsrIndicator && activeCard.turns.isNotEmpty()
  val isCardTranslating = activeCard?.turns?.any { it.isTranslating } == true

  Column(modifier = modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp)) {
    FaceToFaceHalfPane(
      language = uiState.theirLanguage,
      roleLabel = stringResource(R.string.livetranslate_their_language_label),
      primaryText =
        when {
          activeCard == null -> null
          !showTranslationSection -> annotatedSourceText
          activeSpeakerSide == LiveTranslateSpeakerSide.YOUR_LANGUAGE -> annotatedTranslationText
          else -> annotatedSourceText
        },
      secondaryText =
        when {
          activeCard == null || !showTranslationSection -> null
          activeSpeakerSide == LiveTranslateSpeakerSide.YOUR_LANGUAGE -> annotatedSourceText
          else -> null
        },
      isStreamingPrimary =
        when {
          activeCard == null -> false
          !showTranslationSection -> showAsrIndicator
          activeSpeakerSide == LiveTranslateSpeakerSide.YOUR_LANGUAGE -> showTranslationLoading
          else -> showAsrIndicator
        },
      inlineContent = inlineContent,
      emptyHint =
        stringResource(
          R.string.livetranslate_transcribe_empty_hint,
          getLanguageName(uiState.theirLanguage),
        ),
      canReplay = showTranslationSection && speakableIds.isNotEmpty(),
      isPlayingTts = isPlayingTts,
      canEdit = canShowTurnActions,
      canRetranslate = canShowTurnActions && uiState.isTranslationEnabled,
      isTranslating = isCardTranslating,
      onReplay = { activeCard?.let { onReplayTurns(it.turns) } },
      onEdit = { activeCard?.let(onEditCard) },
      onRetranslate = { activeCard?.let(onRetranslateCard) },
      modifier =
        Modifier.weight(1f).fillMaxWidth().graphicsLayer { rotationZ = 180f },
    )

    HorizontalDivider(
      color = LIVE_TRANSLATE_DIVIDER,
      thickness = 1.dp,
      modifier = Modifier.padding(vertical = 8.dp),
    )

    FaceToFaceHalfPane(
      language = uiState.yourLanguage,
      roleLabel = stringResource(R.string.livetranslate_your_language_label),
      primaryText =
        when {
          activeCard == null -> null
          !showTranslationSection -> annotatedSourceText
          activeSpeakerSide == LiveTranslateSpeakerSide.THEIR_LANGUAGE -> annotatedTranslationText
          else -> annotatedSourceText
        },
      secondaryText =
        when {
          activeCard == null || !showTranslationSection -> null
          activeSpeakerSide == LiveTranslateSpeakerSide.THEIR_LANGUAGE -> annotatedSourceText
          else -> null
        },
      isStreamingPrimary =
        when {
          activeCard == null -> false
          !showTranslationSection -> showAsrIndicator
          activeSpeakerSide == LiveTranslateSpeakerSide.THEIR_LANGUAGE -> showTranslationLoading
          else -> showAsrIndicator
        },
      inlineContent = inlineContent,
      emptyHint =
        stringResource(
          R.string.livetranslate_transcribe_empty_hint,
          getLanguageName(uiState.yourLanguage),
        ),
      canReplay = showTranslationSection && speakableIds.isNotEmpty(),
      isPlayingTts = isPlayingTts,
      canEdit = canShowTurnActions,
      canRetranslate = canShowTurnActions && uiState.isTranslationEnabled,
      isTranslating = isCardTranslating,
      onReplay = { activeCard?.let { onReplayTurns(it.turns) } },
      onEdit = { activeCard?.let(onEditCard) },
      onRetranslate = { activeCard?.let(onRetranslateCard) },
      modifier = Modifier.weight(1f).fillMaxWidth(),
    )
  }
}

@Composable
private fun FaceToFaceHalfPane(
  language: Language,
  roleLabel: String,
  primaryText: AnnotatedString?,
  secondaryText: AnnotatedString?,
  isStreamingPrimary: Boolean,
  inlineContent: Map<String, androidx.compose.foundation.text.InlineTextContent>,
  emptyHint: String,
  canReplay: Boolean,
  isPlayingTts: Boolean,
  canEdit: Boolean,
  canRetranslate: Boolean,
  isTranslating: Boolean,
  onReplay: () -> Unit,
  onEdit: () -> Unit,
  onRetranslate: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    color = LIVE_TRANSLATE_CARD_SURFACE,
    shape = RoundedCornerShape(22.dp),
    border = BorderStroke(1.dp, LIVE_TRANSLATE_DIVIDER),
    modifier = modifier,
  ) {
    Column(
      modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "${getLanguageName(language)} \u2022 $roleLabel",
          style = MaterialTheme.typography.labelLarge,
          fontWeight = FontWeight.Medium,
          color = LIVE_TRANSLATE_ACCENT,
          modifier = Modifier.weight(1f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (canReplay) {
          Surface(
            onClick = onReplay,
            shape = CircleShape,
            color = LIVE_TRANSLATE_CHIP_BG,
            modifier = Modifier.size(32.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector =
                  if (isPlayingTts) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = stringResource(R.string.livetranslate_replay_cd),
                tint = if (isPlayingTts) LIVE_TRANSLATE_ACCENT else LIVE_TRANSLATE_WHITE,
                modifier = Modifier.size(16.dp),
              )
            }
          }
        }
        if (canEdit) {
          Spacer(modifier = Modifier.width(6.dp))
          Surface(
            onClick = onEdit,
            shape = CircleShape,
            color = LIVE_TRANSLATE_CHIP_BG,
            modifier = Modifier.size(32.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Rounded.Edit,
                contentDescription = stringResource(R.string.livetranslate_edit_cd),
                tint = LIVE_TRANSLATE_WHITE,
                modifier = Modifier.size(16.dp),
              )
            }
          }
        }
        if (canRetranslate) {
          Spacer(modifier = Modifier.width(6.dp))
          Surface(
            onClick = onRetranslate,
            enabled = !isTranslating,
            shape = CircleShape,
            color = LIVE_TRANSLATE_CHIP_BG,
            modifier = Modifier.size(32.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              if (isTranslating) {
                CircularProgressIndicator(
                  strokeWidth = 2.dp,
                  color = LIVE_TRANSLATE_ACCENT,
                  modifier = Modifier.size(14.dp),
                )
              } else {
                Icon(
                  imageVector = Icons.Rounded.Refresh,
                  contentDescription = stringResource(R.string.livetranslate_retranslate_cd),
                  tint = LIVE_TRANSLATE_WHITE,
                  modifier = Modifier.size(16.dp),
                )
              }
            }
          }
        }
      }

      Spacer(modifier = Modifier.height(10.dp))

      Box(
        modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        contentAlignment = if (primaryText == null || primaryText.isEmpty()) Alignment.Center else Alignment.TopStart,
      ) {
        if (primaryText == null || primaryText.isEmpty()) {
          Text(
            text = emptyHint,
            style = MaterialTheme.typography.bodyLarge,
            color = LIVE_TRANSLATE_GREY,
            textAlign = TextAlign.Center,
          )
        } else {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectableOrStreamingText(
              text = primaryText,
              inlineContent = inlineContent,
              disableSelection = isStreamingPrimary,
              fontSize = 24.sp,
              lineHeight = 32.sp,
              color = LIVE_TRANSLATE_WHITE,
              modifier = Modifier.fillMaxWidth(),
            )
            if (secondaryText != null && secondaryText.isNotEmpty()) {
              SelectableOrStreamingText(
                text = secondaryText,
                inlineContent = inlineContent,
                disableSelection = true,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                color = LIVE_TRANSLATE_SOURCE_SOFT,
                modifier = Modifier.fillMaxWidth(),
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun LiveTranslateBottomDock(
  uiState: LiveTranslateUiState,
  bottomPadding: Dp,
  micGranted: Boolean,
  onOpenModeSheet: () -> Unit,
  onToggleTranslation: () -> Unit,
  onToggleListening: () -> Unit,
  onPauseForTyping: () -> Unit,
  onCycleTypedInputMode: () -> Unit,
  onSubmitTypedText: (String, LiveTranslateTypedInputMode) -> Unit,
) {
  var isTypingInputOpen by rememberSaveable { mutableStateOf(false) }
  var typedDraft by rememberSaveable { mutableStateOf("") }
  val typedMode = uiState.typedInputMode
  val focusRequester = remember { FocusRequester() }

  LaunchedEffect(uiState.isSessionListening) {
    if (uiState.isSessionListening) {
      isTypingInputOpen = false
    }
  }

  LaunchedEffect(isTypingInputOpen) {
    if (isTypingInputOpen) {
      runCatching { focusRequester.requestFocus() }
    }
  }

  val submitTyped = {
    val clean = typedDraft.trim()
    if (clean.isNotEmpty()) {
      onSubmitTypedText(clean, typedMode)
      typedDraft = ""
    }
  }

  val statusText =
    when {
      !uiState.isTranslationEnabled && uiState.isSessionListening ->
        stringResource(R.string.livetranslate_status_transcribing)
      uiState.phase == LiveTranslatePhase.TRANSLATING ->
        stringResource(R.string.livetranslate_status_translating)
      uiState.phase == LiveTranslatePhase.SPEAKING ->
        stringResource(R.string.livetranslate_status_speaking)
      uiState.phase == LiveTranslatePhase.LISTENING ->
        stringResource(R.string.livetranslate_status_listening)
      else -> stringResource(R.string.livetranslate_status_paused)
    }

  val actionCd =
    stringResource(
      if (uiState.isSessionListening) R.string.livetranslate_pause_cd
      else R.string.livetranslate_resume_cd
    )
  val translationToggleCd =
    stringResource(
      if (uiState.isTranslationEnabled) R.string.livetranslate_translation_toggle_on_cd
      else R.string.livetranslate_translation_toggle_off_cd
    )

  val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

  Box(
    modifier = Modifier.fillMaxWidth().background(LIVE_TRANSLATE_BG),
  ) {
    LiveTranslateAudioAuroraWave(
      audioLevel = uiState.audioLevel,
      isListening = uiState.isSessionListening,
      modifier = Modifier.fillMaxWidth().height(54.dp).align(Alignment.TopCenter),
    )

    Column(
      modifier =
        Modifier.fillMaxWidth()
          .padding(bottom = bottomPadding)
          .imePadding()
          .padding(
            top = if (isTypingInputOpen && isImeVisible) 8.dp else 12.dp,
            bottom = if (isTypingInputOpen && isImeVisible) 8.dp else 14.dp,
            start = 16.dp,
            end = 16.dp,
          ),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      if (isTypingInputOpen) {
        val theirName = getLanguageName(uiState.theirLanguage)
        val yourName = getLanguageName(uiState.yourLanguage)
        val modeChipLabel =
          if (uiState.isTranslationEnabled) {
            when (typedMode) {
              LiveTranslateTypedInputMode.AUTO ->
                stringResource(R.string.livetranslate_type_mode_auto, theirName, yourName)
              LiveTranslateTypedInputMode.THEIR_TO_YOUR -> "$theirName \u2192 $yourName"
              LiveTranslateTypedInputMode.YOUR_TO_THEIR -> "$yourName \u2192 $theirName"
            }
          } else {
            when (typedMode) {
              LiveTranslateTypedInputMode.AUTO ->
                stringResource(R.string.livetranslate_type_mode_auto_short)
              LiveTranslateTypedInputMode.THEIR_TO_YOUR -> theirName
              LiveTranslateTypedInputMode.YOUR_TO_THEIR -> yourName
            }
          }
        val inputPlaceholder =
          when {
            typedMode == LiveTranslateTypedInputMode.AUTO && uiState.isTranslationEnabled ->
              stringResource(R.string.livetranslate_type_input_auto_placeholder)
            typedMode == LiveTranslateTypedInputMode.AUTO ->
              stringResource(R.string.livetranslate_type_input_note_placeholder)
            typedMode == LiveTranslateTypedInputMode.THEIR_TO_YOUR ->
              stringResource(R.string.livetranslate_type_input_placeholder, theirName)
            else ->
              stringResource(R.string.livetranslate_type_input_placeholder, yourName)
          }
        val modeCd = stringResource(R.string.livetranslate_type_mode_cd)
        Surface(
          color = LIVE_TRANSLATE_CARD_SURFACE,
          shape = RoundedCornerShape(18.dp),
          border = BorderStroke(1.dp, LIVE_TRANSLATE_ACCENT.copy(alpha = 0.45f)),
          modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Surface(
                onClick = onCycleTypedInputMode,
                shape = RoundedCornerShape(12.dp),
                color = LIVE_TRANSLATE_CHIP_BG,
                modifier =
                  Modifier.weight(1f, fill = false).semantics { contentDescription = modeCd },
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(5.dp),
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                  Icon(
                    imageVector =
                      if (typedMode == LiveTranslateTypedInputMode.AUTO) {
                        Icons.Rounded.AutoAwesome
                      } else {
                        Icons.Rounded.SwapHoriz
                      },
                    contentDescription = null,
                    tint = LIVE_TRANSLATE_ACCENT,
                    modifier = Modifier.size(14.dp),
                  )
                  Text(
                    text = modeChipLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = LIVE_TRANSLATE_ACCENT,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
              Spacer(modifier = Modifier.width(8.dp))
              IconButton(
                onClick = { isTypingInputOpen = false },
                modifier = Modifier.size(28.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = stringResource(R.string.livetranslate_type_close_cd),
                  tint = LIVE_TRANSLATE_MUTED,
                  modifier = Modifier.size(18.dp),
                )
              }
            }
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OutlinedTextField(
                value = typedDraft,
                onValueChange = { typedDraft = it },
                placeholder = {
                  Text(
                    text = inputPlaceholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LIVE_TRANSLATE_GREY,
                  )
                },
                singleLine = false,
                maxLines = 3,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submitTyped() }),
                colors =
                  OutlinedTextFieldDefaults.colors(
                    focusedTextColor = LIVE_TRANSLATE_WHITE,
                    unfocusedTextColor = LIVE_TRANSLATE_WHITE,
                    focusedBorderColor = LIVE_TRANSLATE_ACCENT,
                    unfocusedBorderColor = LIVE_TRANSLATE_DIVIDER,
                    cursorColor = LIVE_TRANSLATE_ACCENT,
                  ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f).focusRequester(focusRequester),
              )
              FilledIconButton(
                onClick = submitTyped,
                enabled = typedDraft.isNotBlank(),
                colors =
                  IconButtonDefaults.filledIconButtonColors(
                    containerColor = LIVE_TRANSLATE_ACCENT,
                    contentColor = Color(0xFF0B111A),
                  ),
                modifier = Modifier.size(44.dp),
              ) {
                Icon(
                  imageVector = Icons.AutoMirrored.Rounded.Send,
                  contentDescription = stringResource(R.string.livetranslate_type_send_cd),
                  modifier = Modifier.size(20.dp),
                )
              }
            }
          }
        }
      }

      if (!(isTypingInputOpen && isImeVisible)) {
        Text(
          text = statusText,
          style = MaterialTheme.typography.bodyMedium,
          color = LIVE_TRANSLATE_MUTED,
        )

        Spacer(modifier = Modifier.height(14.dp))
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val modeIcon =
          when (uiState.mode) {
            LiveTranslateMode.LISTENING -> Icons.Rounded.Hearing
            LiveTranslateMode.CONVERSATION -> Icons.Rounded.RecordVoiceOver
            LiveTranslateMode.FACE_TO_FACE -> Icons.Rounded.People
            LiveTranslateMode.TEXT_ONLY -> Icons.Rounded.Article
          }
        Surface(
          onClick = onOpenModeSheet,
          shape = RoundedCornerShape(24.dp),
          color = LIVE_TRANSLATE_CHIP_BG,
          border = BorderStroke(1.dp, LIVE_TRANSLATE_DIVIDER),
          modifier = Modifier.weight(1f, fill = false),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(
              imageVector = modeIcon,
              contentDescription = null,
              tint = LIVE_TRANSLATE_WHITE,
              modifier = Modifier.size(18.dp),
            )
            Text(
              text = stringResource(uiState.mode.titleResId),
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Medium,
              color = LIVE_TRANSLATE_WHITE,
              maxLines = 1,
              softWrap = false,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        // Translation On/Off button right next to Pause/Resume: turning off enters Live Transcribe.
        Surface(
          onClick = onToggleTranslation,
          shape = RoundedCornerShape(24.dp),
          color =
            if (uiState.isTranslationEnabled) {
              Color(0xFF1F3554)
            } else {
              LIVE_TRANSLATE_CHIP_BG
            },
          border =
            BorderStroke(
              1.dp,
              if (uiState.isTranslationEnabled) {
                LIVE_TRANSLATE_ACCENT.copy(alpha = 0.55f)
              } else {
                LIVE_TRANSLATE_DIVIDER
              },
            ),
          modifier = Modifier.semantics { contentDescription = translationToggleCd },
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(
              imageVector =
                if (uiState.isTranslationEnabled) Icons.Rounded.Translate
                else Icons.Rounded.Subtitles,
              contentDescription = null,
              tint = if (uiState.isTranslationEnabled) LIVE_TRANSLATE_ACCENT else LIVE_TRANSLATE_WHITE,
              modifier = Modifier.size(18.dp),
            )
            Text(
              text =
                stringResource(
                  if (uiState.isTranslationEnabled) R.string.livetranslate_translation_on_label
                  else R.string.livetranslate_translation_off_label
                ),
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.Medium,
              color = if (uiState.isTranslationEnabled) LIVE_TRANSLATE_ACCENT else LIVE_TRANSLATE_WHITE,
              maxLines = 1,
              softWrap = false,
            )
          }
        }

        val buttonColor =
          if (uiState.isSessionListening) {
            Color(0xFFE53935)
          } else {
            Color(0xFF1A73E8)
          }

        FilledIconButton(
          onClick = onToggleListening,
          colors =
            IconButtonDefaults.filledIconButtonColors(
              containerColor = buttonColor,
              contentColor = Color.White,
            ),
          shape = RoundedCornerShape(24.dp),
          modifier = Modifier.width(68.dp).height(46.dp).semantics { contentDescription = actionCd },
        ) {
          Icon(
            imageVector =
              if (uiState.isSessionListening) Icons.Rounded.Pause else Icons.Rounded.Mic,
            contentDescription = if (micGranted) actionCd else null,
            modifier = Modifier.size(24.dp),
          )
        }

        // Input typing button right next to Pause/Mic: clicking it pauses listening and shows input field.
        val typeInputCd = stringResource(R.string.livetranslate_type_input_cd)
        FilledTonalIconButton(
          onClick = {
            if (!isTypingInputOpen) {
              if (uiState.isSessionListening) {
                onPauseForTyping()
              }
              isTypingInputOpen = true
            } else {
              isTypingInputOpen = false
            }
          },
          colors =
            IconButtonDefaults.filledTonalIconButtonColors(
              containerColor =
                if (isTypingInputOpen) LIVE_TRANSLATE_ACCENT.copy(alpha = 0.25f)
                else LIVE_TRANSLATE_CHIP_BG,
              contentColor =
                if (isTypingInputOpen) LIVE_TRANSLATE_ACCENT else LIVE_TRANSLATE_WHITE,
            ),
          shape = RoundedCornerShape(24.dp),
          modifier = Modifier.size(46.dp).semantics { contentDescription = typeInputCd },
        ) {
          Icon(
            imageVector = Icons.Rounded.Keyboard,
            contentDescription = typeInputCd,
            modifier = Modifier.size(22.dp),
          )
        }
      }
    }
  }
}

@Composable
private fun LiveTranslateAudioAuroraWave(
  audioLevel: Float,
  isListening: Boolean,
  modifier: Modifier = Modifier,
) {
  val smoothedLevel by
    animateFloatAsState(
      targetValue = if (isListening) audioLevel.coerceIn(0f, 1f) else 0f,
      animationSpec = tween(durationMillis = 110),
      label = "auroraAudioLevel",
    )
  val infiniteTransition = rememberInfiniteTransition(label = "auroraDrift")
  val driftPhase by
    infiniteTransition.animateFloat(
      initialValue = 0f,
      targetValue = 1f,
      animationSpec =
        infiniteRepeatable(
          animation = tween(durationMillis = 2800, easing = LinearEasing),
          repeatMode = RepeatMode.Reverse,
        ),
      label = "auroraDriftPhase",
    )

  Canvas(modifier = modifier) {
    val activeBoost = if (isListening) (0.28f + smoothedLevel * 0.72f).coerceIn(0f, 1f) else 0.06f
    val w = size.width
    val h = size.height

    // Soft horizontal Google Translate-style horizon bloom (cyan -> blue -> purple -> pink).
    val horizonBrush =
      Brush.horizontalGradient(
        colors =
          listOf(
            Color(0xFF38BDF8).copy(alpha = 0.22f * activeBoost),
            Color(0xFF4285F4).copy(alpha = 0.42f * activeBoost),
            Color(0xFF8B5CF6).copy(alpha = 0.46f * activeBoost),
            Color(0xFFEC4899).copy(alpha = 0.34f * activeBoost),
            Color(0xFF38BDF8).copy(alpha = 0.16f * activeBoost),
          ),
      )
    drawRect(
      brush = horizonBrush,
      size = Size(w, h),
    )

    // Top-down vignette so glow concentrates smoothly along the horizon behind "Listening...".
    drawRect(
      brush =
        Brush.verticalGradient(
          colors =
            listOf(
              LIVE_TRANSLATE_BG.copy(alpha = 0.96f),
              LIVE_TRANSLATE_BG.copy(alpha = 0.35f - 0.25f * smoothedLevel),
              LIVE_TRANSLATE_BG.copy(alpha = 0.85f),
            ),
        ),
      size = Size(w, h),
    )

    if (isListening) {
      val centerY = h * 0.42f
      val pulseRadius = w * (0.24f + smoothedLevel * 0.22f)
      val shift = (driftPhase - 0.5f) * w * 0.18f

      drawCircle(
        brush =
          Brush.radialGradient(
            colors =
              listOf(
                Color(0xFF4285F4).copy(alpha = 0.45f * activeBoost),
                Color.Transparent,
              ),
            center = Offset(w * 0.32f + shift, centerY),
            radius = pulseRadius,
          ),
        center = Offset(w * 0.32f + shift, centerY),
        radius = pulseRadius,
      )
      drawCircle(
        brush =
          Brush.radialGradient(
            colors =
              listOf(
                Color(0xFFEC4899).copy(alpha = 0.38f * activeBoost),
                Color.Transparent,
              ),
            center = Offset(w * 0.68f - shift, centerY),
            radius = pulseRadius,
          ),
        center = Offset(w * 0.68f - shift, centerY),
        radius = pulseRadius,
      )
    }

    // Crisp luminous horizon core line reacting subtly to speech volume.
    drawRect(
      brush =
        Brush.horizontalGradient(
          colors =
            listOf(
              Color.Transparent,
              Color(0xFF38BDF8).copy(alpha = 0.55f * activeBoost),
              Color(0xFF7C4DFF).copy(alpha = 0.72f * activeBoost),
              Color(0xFFF43F5E).copy(alpha = 0.55f * activeBoost),
              Color.Transparent,
            ),
        ),
      topLeft = Offset(0f, 0f),
      size = Size(w, 2.5f + smoothedLevel * 2.5f),
    )
  }
}

@Composable
private fun LiveTranslateLanguagePickerSheet(
  selectedLanguage: Language,
  onSelectLanguage: (Language) -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
    Text(
      text = stringResource(R.string.livetranslate_language_picker_title),
      style = MaterialTheme.typography.titleMedium,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
    HorizontalDivider()
    LazyColumn {
      items(ALL_SUPPORTED_LANGUAGES) { lang ->
        val selected = lang == selectedLanguage
        Row(
          modifier =
            Modifier.fillMaxWidth()
              .clickable { onSelectLanguage(lang) }
              .padding(horizontal = 20.dp, vertical = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = getLanguageName(lang),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color =
              if (selected) MaterialTheme.colorScheme.primary
              else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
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

@Composable
private fun LiveTranslateOptionsSheet(
  currentMode: LiveTranslateMode,
  hasTurns: Boolean,
  onSelectMode: (LiveTranslateMode) -> Unit,
  onClearConversation: () -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
    Text(
      text = stringResource(R.string.livetranslate_mode_picker_title),
      style = MaterialTheme.typography.titleMedium,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
    )
    Surface(
      shape = RoundedCornerShape(16.dp),
      color = MaterialTheme.colorScheme.surfaceContainerLow,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column {
        LiveTranslateMode.entries.forEachIndexed { index, mode ->
          ModeSelectionRow(
            mode = mode,
            selected = mode == currentMode,
            onClick = { onSelectMode(mode) },
          )
          if (index < LiveTranslateMode.entries.lastIndex) {
            HorizontalDivider(
              color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            )
          }
        }
      }
    }
    if (hasTurns) {
      Spacer(modifier = Modifier.height(12.dp))
      TextButton(onClick = onClearConversation, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
        Spacer(modifier = Modifier.width(8.dp))
        Text(stringResource(R.string.livetranslate_clear_turns_button))
      }
    }
    Spacer(modifier = Modifier.height(20.dp))
  }
}
