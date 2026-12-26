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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Article
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.livechat.views.buildLiveRecognizingAnnotatedText
import com.google.ai.edge.gallery.customtasks.livechat.views.rememberLiveSpeechInlineContent
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatInitStepStatus
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateMode
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslatePhase
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSpeakerSide
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateTurn
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateUiState
import com.google.ai.edge.gallery.customtasks.livetranslate.models.liveTranslateInitSteps
import com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels.LiveTranslateViewModel
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.ALL_SUPPORTED_LANGUAGES
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.getLanguageName
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.ui.common.OnAppBackgroundedEffect
import com.google.ai.edge.gallery.ui.common.PermissionAccessKind
import com.google.ai.edge.gallery.ui.common.RotationalLoader
import com.google.ai.edge.gallery.ui.common.rememberOpenAppPermissionSettings
import com.google.ai.edge.gallery.ui.common.rememberPermissionAccessState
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
    snackbarHost = { SnackbarHost(snackbarHostState) },
    containerColor = MaterialTheme.colorScheme.background,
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
        micGranted = micPermission.isGranted,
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
        onReplayTurn = { turn -> viewModel.replayTurnTranslation(turn) },
        onToggleExpand = { turnId -> viewModel.toggleTurnExpanded(turnId) },
      )
    }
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

@Composable
private fun LiveTranslateConversationContent(
  uiState: LiveTranslateUiState,
  micGranted: Boolean,
  onBackToSetup: () -> Unit,
  onPickLanguage: (LiveTranslateSpeakerSide) -> Unit,
  onSwapLanguages: () -> Unit,
  onSwitchSingleLocaleSide: (LiveTranslateSpeakerSide) -> Unit,
  onOpenModeSheet: () -> Unit,
  onToggleListening: () -> Unit,
  onReplayTurn: (LiveTranslateTurn) -> Unit,
  onToggleExpand: (String) -> Unit,
) {
  val listState = rememberLazyListState()
  val coroutineScope = rememberCoroutineScope()

  val totalItems = uiState.turns.size + if (uiState.liveTranscript.isNotBlank()) 1 else 0
  val isAtBottom by remember {
    derivedStateOf {
      val info = listState.layoutInfo
      if (info.totalItemsCount == 0) true
      else (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 1
    }
  }

  LaunchedEffect(totalItems, uiState.turns.lastOrNull()?.translatedText) {
    if (totalItems > 0 && isAtBottom) {
      listState.animateScrollToItem(totalItems - 1)
    }
  }

  Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
    // Active Conversation top bar: Back arrow | [ German <-> English ] pill | Settings icon.
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(onClick = onBackToSetup) {
        Icon(
          imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
          contentDescription = stringResource(R.string.cd_navigate_back_icon),
        )
      }

      Spacer(modifier = Modifier.weight(1f))

      Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          TopLanguagePillButton(
            label = getLanguageName(uiState.theirLanguage),
            highlighted =
              uiState.isSingleLocaleAsr &&
                uiState.activeListeningSide == LiveTranslateSpeakerSide.THEIR_LANGUAGE,
            onClick = { onPickLanguage(LiveTranslateSpeakerSide.THEIR_LANGUAGE) },
          )
          IconButton(onClick = onSwapLanguages, modifier = Modifier.size(32.dp)) {
            Icon(
              imageVector = Icons.Rounded.SwapHoriz,
              contentDescription = stringResource(R.string.livetranslate_swap_languages_cd),
              modifier = Modifier.size(18.dp),
            )
          }
          TopLanguagePillButton(
            label = getLanguageName(uiState.yourLanguage),
            highlighted =
              uiState.isSingleLocaleAsr &&
                uiState.activeListeningSide == LiveTranslateSpeakerSide.YOUR_LANGUAGE,
            onClick = { onPickLanguage(LiveTranslateSpeakerSide.YOUR_LANGUAGE) },
          )
        }
      }

      Spacer(modifier = Modifier.weight(1f))

      IconButton(onClick = onOpenModeSheet) {
        Icon(
          imageVector = Icons.Rounded.Tune,
          contentDescription = stringResource(R.string.livetranslate_mode_picker_title),
        )
      }
    }

    // When using single-locale ASR (ML Kit / System Speech) in 2-way mode, let speakers see & tap
    // which side the microphone is currently listening to.
    if (uiState.isSingleLocaleAsr && uiState.mode.isTwoWay) {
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

    // Main scrolling list of translation cards.
    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
      if (uiState.turns.isEmpty() && uiState.liveTranscript.isBlank()) {
        val hintText =
          if (uiState.mode.isTwoWay) {
            stringResource(
              R.string.livetranslate_empty_conversation_hint,
              getLanguageName(uiState.theirLanguage),
              getLanguageName(uiState.yourLanguage),
            )
          } else {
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
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
          )
        }
      } else {
        LazyColumn(
          state = listState,
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(bottom = 24.dp),
        ) {
          items(items = uiState.turns, key = { it.id }) { turn ->
            LiveTranslateTurnCard(
              turn = turn,
              isPlayingTts = uiState.replayingTurnId == turn.id && uiState.isSpeakingTts,
              onReplayClick = { onReplayTurn(turn) },
              onToggleExpand = { onToggleExpand(turn.id) },
            )
            HorizontalDivider(
              color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
            )
          }

          if (uiState.liveTranscript.isNotBlank()) {
            item(key = "live_partial_transcript") {
              LiveTranscriptDraftCard(
                text = uiState.liveTranscript,
                silenceEndpointStatus = uiState.silenceEndpointStatus,
              )
            }
          }
        }
      }

      this@Column.AnimatedVisibility(
        visible = !isAtBottom && totalItems > 0,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
      ) {
        SmallFloatingActionButton(
          onClick = {
            coroutineScope.launch {
              if (totalItems > 0) listState.animateScrollToItem(totalItems - 1)
            }
          },
          shape = CircleShape,
          containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ) {
          Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = stringResource(R.string.livetranslate_scroll_bottom_cd),
          )
        }
      }
    }

    // Bottom glowing Listening / Pause / Mode dock (matching right screenshot).
    LiveTranslateBottomDock(
      uiState = uiState,
      micGranted = micGranted,
      onOpenModeSheet = onOpenModeSheet,
      onToggleListening = onToggleListening,
    )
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
    color =
      if (highlighted) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
      else Color.Transparent,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelLarge,
      fontWeight = FontWeight.Medium,
      color =
        if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer
        else MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
    )
  }
}

@Composable
private fun LiveTranslateTurnCard(
  turn: LiveTranslateTurn,
  isPlayingTts: Boolean,
  onReplayClick: () -> Unit,
  onToggleExpand: () -> Unit,
) {
  val replayCd =
    stringResource(
      if (isPlayingTts) R.string.livetranslate_stop_playback_cd
      else R.string.livetranslate_replay_cd
    )
  val expandCd = stringResource(R.string.livetranslate_expand_cd)

  Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text(
        text = "${getLanguageName(turn.sourceLanguage)} \u2192 ${getLanguageName(turn.targetLanguage)}",
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.weight(1f),
      )
      IconButton(
        onClick = onReplayClick,
        enabled = turn.translatedText.isNotBlank(),
        modifier = Modifier.size(36.dp),
      ) {
        Icon(
          imageVector =
            if (isPlayingTts) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.VolumeUp,
          contentDescription = replayCd,
          tint =
            if (isPlayingTts) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(20.dp),
        )
      }
      IconButton(onClick = onToggleExpand, modifier = Modifier.size(36.dp)) {
        Icon(
          imageVector =
            if (turn.isExpanded) Icons.Rounded.KeyboardArrowUp
            else Icons.Rounded.KeyboardArrowDown,
          contentDescription = expandCd,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(22.dp),
        )
      }
    }

    Spacer(modifier = Modifier.height(6.dp))

    Text(
      text = turn.sourceText,
      fontSize = 19.sp,
      lineHeight = 27.sp,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      maxLines = if (turn.isExpanded) Int.MAX_VALUE else 2,
      overflow = TextOverflow.Ellipsis,
    )

    Spacer(modifier = Modifier.height(10.dp))

    if (turn.isTranslating && turn.translatedText.isBlank()) {
      Text(
        text = stringResource(R.string.livetranslate_status_translating),
        fontSize = 22.sp,
        fontStyle = FontStyle.Italic,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
      )
    } else if (turn.translatedText.isNotBlank()) {
      Text(
        text = turn.translatedText,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = if (turn.isExpanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun LiveTranscriptDraftCard(
  text: String,
  silenceEndpointStatus: SilenceEndpointStatus,
) {
  val inlineContent =
    rememberLiveSpeechInlineContent(
      status = silenceEndpointStatus,
      indicatorColor = MaterialTheme.colorScheme.primary,
      pillBackgroundColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
      pillBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
    )
  val annotatedText =
    buildLiveRecognizingAnnotatedText(
      text = text,
      isStreaming = true,
      status = silenceEndpointStatus,
    )
  Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
    Text(
      text = stringResource(R.string.livetranslate_status_listening),
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.primary,
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
      text = annotatedText,
      inlineContent = inlineContent,
      fontSize = 19.sp,
      lineHeight = 26.sp,
      color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
    )
  }
}

@Composable
private fun LiveTranslateBottomDock(
  uiState: LiveTranslateUiState,
  micGranted: Boolean,
  onOpenModeSheet: () -> Unit,
  onToggleListening: () -> Unit,
) {
  val glowAlpha by
    animateFloatAsState(
      targetValue =
        if (uiState.isSessionListening) {
          (0.35f + uiState.audioLevel * 0.65f).coerceIn(0.35f, 1f)
        } else {
          0f
        },
      animationSpec = tween(durationMillis = 150),
      label = "dockGlowAlpha",
    )

  val statusText =
    when (uiState.phase) {
      LiveTranslatePhase.TRANSLATING -> stringResource(R.string.livetranslate_status_translating)
      LiveTranslatePhase.SPEAKING -> stringResource(R.string.livetranslate_status_speaking)
      LiveTranslatePhase.LISTENING -> stringResource(R.string.livetranslate_status_listening)
      LiveTranslatePhase.PAUSED,
      LiveTranslatePhase.READY,
      LiveTranslatePhase.WARMING,
      LiveTranslatePhase.ERROR -> stringResource(R.string.livetranslate_status_paused)
    }

  val actionCd =
    stringResource(
      if (uiState.isSessionListening) R.string.livetranslate_pause_cd
      else R.string.livetranslate_resume_cd
    )

  Column(
    modifier =
      Modifier.fillMaxWidth()
        .background(
          Brush.verticalGradient(
            colors =
              listOf(
                MaterialTheme.colorScheme.primary.copy(alpha = 0.22f * glowAlpha),
                MaterialTheme.colorScheme.surface,
              )
          )
        )
        .navigationBarsPadding()
        .padding(top = 10.dp, bottom = 14.dp, start = 20.dp, end = 20.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(
      text = statusText,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Spacer(modifier = Modifier.height(12.dp))

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.Center,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      val modeIcon =
        when (uiState.mode) {
          LiveTranslateMode.LISTENING -> Icons.Rounded.Hearing
          LiveTranslateMode.CONVERSATION -> Icons.Rounded.RecordVoiceOver
          LiveTranslateMode.TEXT_ONLY -> Icons.Rounded.Article
        }
      Surface(
        onClick = onOpenModeSheet,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(imageVector = modeIcon, contentDescription = null, modifier = Modifier.size(18.dp))
          Text(
            text = stringResource(uiState.mode.titleResId),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
          )
        }
      }

      Spacer(modifier = Modifier.width(12.dp))

      val buttonColor =
        if (uiState.isSessionListening) {
          Color(0xFFE53935)
        } else {
          MaterialTheme.colorScheme.primary
        }
      val contentColor =
        if (uiState.isSessionListening) Color.White else MaterialTheme.colorScheme.onPrimary

      FilledIconButton(
        onClick = onToggleListening,
        colors =
          IconButtonDefaults.filledIconButtonColors(
            containerColor = buttonColor,
            contentColor = contentColor,
          ),
        modifier = Modifier.size(56.dp).semantics { contentDescription = actionCd },
      ) {
        Icon(
          imageVector =
            if (uiState.isSessionListening) Icons.Rounded.Pause else Icons.Rounded.Mic,
          contentDescription = if (micGranted) actionCd else null,
          modifier = Modifier.size(26.dp),
        )
      }
    }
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
