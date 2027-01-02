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

package com.google.ai.edge.gallery.customtasks.livecaption.views

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PresentToAll
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.common.InlineEditTranslationDialog
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionDisplayMode
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionEntry
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionFontSize
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionUiState
import com.google.ai.edge.gallery.customtasks.livecaption.services.LiveCaptionForegroundService
import com.google.ai.edge.gallery.customtasks.livecaption.viewmodels.LiveCaptionViewModel
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveSpeechEndpointUiPhase
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
import com.google.ai.edge.gallery.customtasks.livechat.views.SelectableOrStreamingText
import com.google.ai.edge.gallery.customtasks.livechat.views.appendLiveLoadingSpinner
import com.google.ai.edge.gallery.customtasks.livechat.views.appendLiveSpeechEndpointIndicator
import com.google.ai.edge.gallery.customtasks.livechat.views.rememberLiveSpeechInlineContent
import com.google.ai.edge.gallery.customtasks.livechat.views.resolveStreamingEndpointPhase
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.ALL_SUPPORTED_LANGUAGES
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.getLanguageName
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.speechEngineStatusDotColor
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toLocale
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveCaptionScreen(
  bottomPadding: Dp,
  uiState: LiveCaptionUiState,
  viewModel: LiveCaptionViewModel,
  onChooseAsrModel: () -> Unit,
  onChooseAiModel: () -> Unit,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val listState = rememberLazyListState()

  var isSetupExpanded by remember { mutableStateOf(true) }
  var showTargetLanguageSheet by remember { mutableStateOf(false) }
  var showAutoDetectInfoDialog by remember { mutableStateOf(false) }
  var pendingStartAfterPermission by remember { mutableStateOf(false) }
  var pendingIncludeMicAfterPermission by remember { mutableStateOf(false) }
  var editingCard by remember { mutableStateOf<LiveCaptionUtteranceCardData?>(null) }

  val projectionManager = remember {
    context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
  }

  val screenCaptureLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val data = result.data
      if (result.resultCode == Activity.RESULT_OK && data != null) {
        LiveCaptionForegroundService.startWithProjection(context, result.resultCode, data)
        isSetupExpanded = false
      }
    }

  fun launchScreenCaptureFlow() {
    screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
  }

  val overlayPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
      viewModel.refreshPermissions()
      val hasOverlay = Settings.canDrawOverlays(context)
      if (pendingStartAfterPermission && hasOverlay) {
        pendingStartAfterPermission = false
        launchScreenCaptureFlow()
      } else {
        pendingStartAfterPermission = false
      }
    }

  val recordAudioPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      viewModel.refreshPermissions()
      if (granted && pendingIncludeMicAfterPermission) {
        pendingIncludeMicAfterPermission = false
        viewModel.onIncludeMicrophoneChanged(true)
      } else if (!granted && pendingIncludeMicAfterPermission) {
        pendingIncludeMicAfterPermission = false
      }
      if (granted && pendingStartAfterPermission) {
        if (!Settings.canDrawOverlays(context)) {
          val overlayIntent =
            Intent(
              Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
              Uri.parse("package:${context.packageName}"),
            )
          overlayPermissionLauncher.launch(overlayIntent)
        } else {
          pendingStartAfterPermission = false
          launchScreenCaptureFlow()
        }
      } else {
        pendingStartAfterPermission = false
      }
    }

  fun startCaptureWithPermissionChecks() {
    viewModel.refreshPermissions()
    val hasAudio =
      ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    if (!hasAudio) {
      pendingStartAfterPermission = true
      recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
      return
    }
    if (!Settings.canDrawOverlays(context)) {
      pendingStartAfterPermission = true
      val overlayIntent =
        Intent(
          Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
          Uri.parse("package:${context.packageName}"),
        )
      overlayPermissionLauncher.launch(overlayIntent)
      return
    }
    launchScreenCaptureFlow()
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        viewModel.refreshPermissions()
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  val hasActiveLiveAudio =
    uiState.liveOriginalText.isNotBlank() ||
      uiState.liveConfirmedText.isNotBlank() ||
      uiState.liveInterimText.isNotBlank() ||
      (uiState.isCapturing && !uiState.isPaused && uiState.audioLevel >= 0.05f)

  val cards =
    remember(
      uiState.entries,
      uiState.activeUtteranceGroupId,
      uiState.liveOriginalText,
      hasActiveLiveAudio,
    ) {
      buildLiveCaptionCards(
        entries = uiState.entries,
        activeUtteranceGroupId = uiState.activeUtteranceGroupId,
        hasActiveLiveAudio = hasActiveLiveAudio,
      )
    }

  val isAtBottom by remember {
    derivedStateOf {
      val info = listState.layoutInfo
      if (info.totalItemsCount == 0) true
      else (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 2
    }
  }

  val lastCardTxKey =
    cards.lastOrNull()?.entries?.joinToString("|") { "${it.sourceText}:${it.translatedText}:${it.isTranslating}" }.orEmpty()
  LaunchedEffect(
    cards.size,
    lastCardTxKey,
    uiState.liveOriginalText,
    uiState.liveConfirmedText,
    uiState.liveInterimText,
    hasActiveLiveAudio,
  ) {
    if (cards.isNotEmpty() && isAtBottom) {
      listState.animateScrollToItem(cards.size - 1)
    }
  }

  Column(
    modifier =
      Modifier.fillMaxSize()
        .background(MaterialTheme.colorScheme.surface)
        .navigationBarsPadding()
        .padding(bottom = bottomPadding),
  ) {
    SetupAndControlsCard(
      uiState = uiState,
      isExpanded = isSetupExpanded,
      onToggleExpand = { isSetupExpanded = !isSetupExpanded },
      onChooseAsrModel = onChooseAsrModel,
      onAsrLanguageCodeSelected = { viewModel.onAsrLanguageCodeSelected(it) },
      onShowAutoDetectOnlyInfo = { showAutoDetectInfoDialog = true },
      onTranslationToggle = { viewModel.onTranslationEnabledChanged(it) },
      onSelectAiModel = { viewModel.onSelectAiModel(it) },
      onChooseAiModelFromManager = onChooseAiModel,
      onOpenTargetLanguageSheet = { showTargetLanguageSheet = true },
      onOpacityChanged = { viewModel.setOverlayOpacity(it) },
      onFontSizeSelected = { viewModel.setFontSize(it) },
      onDisplayModeSelected = { viewModel.setDisplayMode(it) },
      onOverlayStyleSelected = { viewModel.setOverlayStyle(it) },
      onIncludeMicrophoneChanged = { enabled ->
        if (enabled && !uiState.hasRecordAudioPermission) {
          pendingIncludeMicAfterPermission = true
          recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
          viewModel.onIncludeMicrophoneChanged(enabled)
        }
      },
      onToggleTouchLock = { viewModel.toggleOverlayTouchLock() },
      onToggleCompactMode = { viewModel.toggleOverlayCompactMode() },
      onAutoFadeChanged = { viewModel.setOverlayAutoFadeEnabled(it) },
      onRequestOverlayPermission = {
        val intent =
          Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
          )
        overlayPermissionLauncher.launch(intent)
      },
      onRequestAudioPermission = {
        recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
      },
      onStartCapture = ::startCaptureWithPermissionChecks,
      onTogglePause = { viewModel.togglePause() },
      onStopCapture = {
        viewModel.stopSession()
        LiveCaptionForegroundService.stopService(context)
      },
      onShowOverlay = { LiveCaptionForegroundService.showOrRecenterOverlay(context) },
    )

    AnimatedVisibility(visible = uiState.isBusy) {
      ActiveCaptureBanner(
        isPaused = uiState.isPaused,
        audioLevel = uiState.audioLevel,
        isTranslating = uiState.translationEnabled && uiState.selectedAiModel != null,
        includeMicrophone = uiState.includeMicrophone && uiState.hasRecordAudioPermission,
        targetLanguage = uiState.targetLanguage,
      )
    }

    uiState.errorMessage?.let { errorMsg ->
      Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
      ) {
        Text(
          text = errorMsg,
          color = MaterialTheme.colorScheme.onErrorContainer,
          style = MaterialTheme.typography.bodySmall,
          modifier = Modifier.padding(12.dp),
        )
      }
    }

    if (uiState.entries.isNotEmpty() || uiState.liveOriginalText.isNotBlank()) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
      ) {
        TextButton(
          onClick = {
            val allText =
              buildString {
                for (entry in uiState.entries) {
                  if (isNotEmpty()) append("\n\n")
                  append(entry.sourceText)
                  if (entry.translatedText.isNotBlank()) {
                    append('\n').append(entry.translatedText)
                  }
                }
              }
            val clipboard =
              context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Live Captions", allText))
            Toast.makeText(
                context,
                context.getString(R.string.livecaption_copied_toast),
                Toast.LENGTH_SHORT,
              )
              .show()
          },
          enabled = uiState.entries.isNotEmpty(),
        ) {
          Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text(stringResource(R.string.livecaption_copy_button))
        }
        TextButton(onClick = { viewModel.clearCaptions() }) {
          Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text(stringResource(R.string.livecaption_clear_button))
        }
      }
    }

    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
      if (cards.isEmpty()) {
        EmptyCaptionPlaceholder(modifier = Modifier.align(Alignment.Center).padding(28.dp))
      } else {
        LazyColumn(
          state = listState,
          contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.fillMaxSize(),
        ) {
          itemsIndexed(items = cards, key = { _, card -> card.cardId }) { _, card ->
            var isVisible by remember(card.cardId) { mutableStateOf(false) }
            LaunchedEffect(card.cardId) { isVisible = true }
            androidx.compose.animation.AnimatedVisibility(
              visible = isVisible,
              enter =
                fadeIn(animationSpec = tween(220)) +
                  slideInVertically(animationSpec = tween(240)) { it / 4 } +
                  expandVertically(animationSpec = tween(220)),
              modifier = Modifier.animateItem(),
            ) {
              LiveCaptionUtteranceCard(
                card = card,
                uiState = uiState,
                hasActiveLiveAudio = hasActiveLiveAudio,
                onEditCard = { editingCard = card },
                onRetranslateCard = { viewModel.retranslateCaptionEntries(card.entries.map { it.id }) },
              )
            }
          }
        }
      }
    }
  }

  if (showTargetLanguageSheet) {
    TargetLanguagePickerSheet(
      selectedLanguage = uiState.targetLanguage,
      onSelected = { lang ->
        viewModel.onTargetLanguageSelected(lang)
        showTargetLanguageSheet = false
      },
      onDismiss = { showTargetLanguageSheet = false },
    )
  }

  if (showAutoDetectInfoDialog) {
    AlertDialog(
      onDismissRequest = { showAutoDetectInfoDialog = false },
      title = { Text(stringResource(R.string.livechat_asr_language_sheet_title)) },
      text = {
        Text(
          text =
            stringResource(
              R.string.livechat_asr_language_auto_only_notice,
              uiState.asrModelName.ifBlank { "This model" },
            ),
          style = MaterialTheme.typography.bodyMedium,
        )
      },
      confirmButton = {
        Button(
          onClick = {
            showAutoDetectInfoDialog = false
            onChooseAsrModel()
          }
        ) {
          Text(stringResource(R.string.livechat_switch_asr_model_button))
        }
      },
      dismissButton = {
        TextButton(onClick = { showAutoDetectInfoDialog = false }) {
          Text(stringResource(android.R.string.cancel))
        }
      },
    )
  }

  editingCard?.let { card ->
    val joinedSource =
      LiveTranslateSentenceStreamer.joinClauses(
        card.entries.mapNotNull { it.sourceText.trim().takeIf(String::isNotEmpty) }
      )
    val joinedTranslation =
      LiveTranslateSentenceStreamer.joinClauses(
        card.entries.mapNotNull { it.translatedText.trim().takeIf(String::isNotEmpty) }
      )
    val entryIds = card.entries.map { it.id }
    val hasAvailableAiModel =
      uiState.selectedAiModel != null || uiState.availableAiModels.isNotEmpty()
    InlineEditTranslationDialog(
      initialSourceText = joinedSource,
      initialTranslatedText = joinedTranslation,
      canRetranslate = hasAvailableAiModel && entryIds.isNotEmpty(),
      onSaveOnly = { editedSource, editedTranslation ->
        viewModel.editCaptionEntries(entryIds, editedSource, editedTranslation)
        editingCard = null
      },
      onSaveAndRetranslate = { editedSource ->
        viewModel.retranslateCaptionEntries(entryIds, editedSource)
        editingCard = null
      },
      onDismiss = { editingCard = null },
    )
  }
}

@Composable
private fun SetupAndControlsCard(
  uiState: LiveCaptionUiState,
  isExpanded: Boolean,
  onToggleExpand: () -> Unit,
  onChooseAsrModel: () -> Unit,
  onAsrLanguageCodeSelected: (String) -> Unit,
  onShowAutoDetectOnlyInfo: () -> Unit,
  onTranslationToggle: (Boolean) -> Unit,
  onSelectAiModel: (Model?) -> Unit,
  onChooseAiModelFromManager: () -> Unit,
  onOpenTargetLanguageSheet: () -> Unit,
  onOpacityChanged: (Float) -> Unit,
  onFontSizeSelected: (LiveCaptionFontSize) -> Unit,
  onDisplayModeSelected: (LiveCaptionDisplayMode) -> Unit,
  onOverlayStyleSelected: (LiveCaptionOverlayStyle) -> Unit,
  onIncludeMicrophoneChanged: (Boolean) -> Unit,
  onToggleTouchLock: () -> Unit,
  onToggleCompactMode: () -> Unit,
  onAutoFadeChanged: (Boolean) -> Unit,
  onRequestOverlayPermission: () -> Unit,
  onRequestAudioPermission: () -> Unit,
  onStartCapture: () -> Unit,
  onTogglePause: () -> Unit,
  onStopCapture: () -> Unit,
  onShowOverlay: () -> Unit,
) {
  var showAsrLangMenu by remember { mutableStateOf(false) }
  var showAiModelMenu by remember { mutableStateOf(false) }
  var showDisplayModeMenu by remember { mutableStateOf(false) }
  val statusDotColor =
    speechEngineStatusDotColor(uiState.asrReadiness, MaterialTheme.colorScheme)

  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    shape = RoundedCornerShape(20.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth().clickable { onToggleExpand() },
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.weight(1f),
        ) {
          Box(
            contentAlignment = Alignment.Center,
            modifier =
              Modifier.size(38.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
          ) {
            Icon(
              imageVector = Icons.Rounded.ClosedCaption,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.size(20.dp),
            )
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.livecaption_task_title),
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
            )
            Text(
              text =
                "${uiState.asrModelName.ifBlank { "ASR" }}${
                  if (uiState.translationEnabled && uiState.selectedAiModel != null) {
                    " -> ${getLanguageName(uiState.targetLanguage)}"
                  } else {
                    ""
                  }
                }",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        Icon(
          imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
          contentDescription = null,
        )
      }

      AnimatedVisibility(visible = isExpanded) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

          // Permission readiness pills
          Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Surface(
              shape = RoundedCornerShape(10.dp),
              color =
                if (uiState.hasRecordAudioPermission) {
                  MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                } else {
                  MaterialTheme.colorScheme.errorContainer
                },
              modifier =
                Modifier.weight(1f).clickable(enabled = !uiState.hasRecordAudioPermission) {
                  onRequestAudioPermission()
                },
            ) {
              Text(
                text =
                  if (uiState.hasRecordAudioPermission) {
                    stringResource(R.string.livecaption_permission_audio_ok)
                  } else {
                    stringResource(R.string.livecaption_permission_audio_needed)
                  },
                style = MaterialTheme.typography.labelSmall,
                color =
                  if (uiState.hasRecordAudioPermission) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                  } else {
                    MaterialTheme.colorScheme.onErrorContainer
                  },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
              )
            }
            Surface(
              shape = RoundedCornerShape(10.dp),
              color =
                if (uiState.hasOverlayPermission) {
                  MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                } else {
                  MaterialTheme.colorScheme.errorContainer
                },
              modifier =
                Modifier.weight(1f).clickable { onRequestOverlayPermission() },
            ) {
              Text(
                text =
                  if (uiState.hasOverlayPermission) {
                    stringResource(R.string.livecaption_permission_overlay_ok)
                  } else {
                    stringResource(R.string.livecaption_permission_overlay_needed)
                  },
                style = MaterialTheme.typography.labelSmall,
                color =
                  if (uiState.hasOverlayPermission) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                  } else {
                    MaterialTheme.colorScheme.onErrorContainer
                  },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
              )
            }
          }

          // ASR Engine + Spoken Language row
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = MaterialTheme.colorScheme.surfaceContainer,
              modifier = Modifier.weight(1.2f).clickable(enabled = !uiState.isBusy) {
                onChooseAsrModel()
              },
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
              ) {
                Box(
                  modifier = Modifier.size(8.dp).clip(CircleShape).background(statusDotColor)
                )
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = stringResource(R.string.livecaption_asr_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  Text(
                    text = uiState.asrModelName.ifBlank { "System ASR" },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
            }

            val isAutoOnly = uiState.asrLanguageControlMode == AsrLanguageControlMode.AUTO_DETECT_ONLY
            Box(modifier = Modifier.weight(1f)) {
              val isAuto = AsrDefaults.isAutoDetectLanguageCode(uiState.asrLanguageCode)
              val asrLangLabel =
                when {
                  isAutoOnly -> stringResource(R.string.audiotranscribe_auto_only_badge)
                  isAuto -> stringResource(R.string.asr_language_auto_detect)
                  else -> {
                    val matched =
                      uiState.availableAsrLanguages.firstOrNull {
                        it.toLocale().toLanguageTag().equals(uiState.asrLanguageCode, ignoreCase = true)
                      }
                    matched?.let { getLanguageName(it) } ?: uiState.asrLanguageCode
                  }
                }
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier =
                  Modifier.fillMaxWidth().clickable(enabled = !uiState.isBusy) {
                    if (isAutoOnly) onShowAutoDetectOnlyInfo() else showAsrLangMenu = true
                  },
              ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                  Text(
                    text = stringResource(R.string.livecaption_asr_language_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  Text(
                    text = asrLangLabel,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
              if (!isAutoOnly) {
                DropdownMenu(
                  expanded = showAsrLangMenu,
                  onDismissRequest = { showAsrLangMenu = false },
                ) {
                  if (uiState.asrLanguageControlMode == AsrLanguageControlMode.AUTO_OR_FORCED) {
                    DropdownMenuItem(
                      text = { Text(stringResource(R.string.asr_language_auto_detect)) },
                      trailingIcon = {
                        if (isAuto) {
                          Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                      },
                      onClick = {
                        showAsrLangMenu = false
                        onAsrLanguageCodeSelected(AsrDefaults.AUTO_DETECT_LANGUAGE_CODE)
                      },
                    )
                    HorizontalDivider()
                  }
                  uiState.availableAsrLanguages.forEach { lang ->
                    val tag = lang.toLocale().toLanguageTag()
                    val selected = !isAuto && tag.equals(uiState.asrLanguageCode, ignoreCase = true)
                    DropdownMenuItem(
                      text = { Text(getLanguageName(lang)) },
                      trailingIcon = {
                        if (selected) {
                          Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                      },
                      onClick = {
                        showAsrLangMenu = false
                        onAsrLanguageCodeSelected(tag)
                      },
                    )
                  }
                }
              }
            }
          }

          // Calls & Meetings mode (optional microphone audio mix alongside playback capture)
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.weight(1f),
            ) {
              Icon(
                imageVector = Icons.Rounded.Mic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
              )
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = stringResource(R.string.livecaption_include_mic_toggle),
                  style = MaterialTheme.typography.bodyMedium,
                  fontWeight = FontWeight.Medium,
                )
                Text(
                  text = stringResource(R.string.livecaption_include_mic_hint),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            Switch(
              checked = uiState.includeMicrophone,
              onCheckedChange = onIncludeMicrophoneChanged,
            )
          }

          // Optional AI Translation toggle & controls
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
                imageVector = Icons.Rounded.Translate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = stringResource(R.string.livecaption_translate_toggle),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
              )
            }
            Switch(
              checked = uiState.translationEnabled,
              onCheckedChange = onTranslationToggle,
            )
          }

          AnimatedVisibility(visible = uiState.translationEnabled) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Box(modifier = Modifier.weight(1.2f)) {
                Surface(
                  shape = RoundedCornerShape(12.dp),
                  color = MaterialTheme.colorScheme.surfaceContainer,
                  modifier =
                    Modifier.fillMaxWidth().clickable {
                      if (uiState.availableAiModels.isEmpty()) {
                        onChooseAiModelFromManager()
                      } else {
                        showAiModelMenu = true
                      }
                    },
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                  ) {
                    Column(modifier = Modifier.weight(1f)) {
                      Text(
                        text = stringResource(R.string.livecaption_ai_model_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                      Text(
                        text =
                          uiState.selectedAiModel?.let { it.displayName.ifEmpty { it.name } }
                            ?: stringResource(R.string.livecaption_ai_model_none),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    }
                    if (uiState.isInitializingAiModel) {
                      CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(14.dp),
                      )
                    }
                  }
                }
                DropdownMenu(
                  expanded = showAiModelMenu,
                  onDismissRequest = { showAiModelMenu = false },
                ) {
                  uiState.availableAiModels.forEach { candidate ->
                    DropdownMenuItem(
                      text = { Text(candidate.displayName.ifEmpty { candidate.name }) },
                      trailingIcon = {
                        if (candidate.name == uiState.selectedAiModel?.name) {
                          Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                      },
                      onClick = {
                        showAiModelMenu = false
                        onSelectAiModel(candidate)
                      },
                    )
                  }
                  HorizontalDivider()
                  DropdownMenuItem(
                    text = { Text(stringResource(R.string.model_manager)) },
                    leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                    onClick = {
                      showAiModelMenu = false
                      onChooseAiModelFromManager()
                    },
                  )
                }
              }

              Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.weight(1f).clickable { onOpenTargetLanguageSheet() },
              ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                  Text(
                    text = stringResource(R.string.livecaption_target_language_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  Text(
                    text = getLanguageName(uiState.targetLanguage),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
            }
          }

          // Floating window customization (overlay style preset, opacity, text size, view mode)
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              FilterChip(
                selected = uiState.overlayStyle == LiveCaptionOverlayStyle.BOXED,
                onClick = { onOverlayStyleSelected(LiveCaptionOverlayStyle.BOXED) },
                leadingIcon = {
                  Icon(
                    imageVector = Icons.Rounded.Layers,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                  )
                },
                label = {
                  Text(
                    text = stringResource(R.string.livecaption_overlay_style_boxed),
                    style = MaterialTheme.typography.labelSmall,
                  )
                },
              )
              FilterChip(
                selected = uiState.overlayStyle == LiveCaptionOverlayStyle.CINEMA,
                onClick = { onOverlayStyleSelected(LiveCaptionOverlayStyle.CINEMA) },
                leadingIcon = {
                  Icon(
                    imageVector = Icons.Rounded.Subtitles,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                  )
                },
                label = {
                  Text(
                    text = stringResource(R.string.livecaption_overlay_style_cinema),
                    style = MaterialTheme.typography.labelSmall,
                  )
                },
              )
            }
            Text(
              text =
                stringResource(
                  R.string.livecaption_opacity_label,
                  (uiState.overlayOpacity * 100f).roundToInt(),
                ),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
              value = uiState.overlayOpacity,
              onValueChange = onOpacityChanged,
              valueRange =
                LiveCaptionUiState.MIN_OVERLAY_OPACITY..LiveCaptionUiState.MAX_OVERLAY_OPACITY,
              modifier = Modifier.fillMaxWidth().height(28.dp),
            )
            Row(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              LiveCaptionFontSize.entries.forEach { sizeOption ->
                val labelRes =
                  when (sizeOption) {
                    LiveCaptionFontSize.SMALL -> R.string.livecaption_size_small
                    LiveCaptionFontSize.MEDIUM -> R.string.livecaption_size_medium
                    LiveCaptionFontSize.LARGE -> R.string.livecaption_size_large
                  }
                FilterChip(
                  selected = uiState.fontSize == sizeOption,
                  onClick = { onFontSizeSelected(sizeOption) },
                  label = { Text(stringResource(labelRes), style = MaterialTheme.typography.labelSmall) },
                )
              }
            }
            Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              FilterChip(
                selected = uiState.isOverlayTouchLocked,
                enabled = uiState.isBusy,
                onClick = onToggleTouchLock,
                leadingIcon = {
                  Icon(
                    imageVector =
                      if (uiState.isOverlayTouchLocked) Icons.Rounded.Lock
                      else Icons.Rounded.LockOpen,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                  )
                },
                label = {
                  Text(
                    text = stringResource(R.string.livecaption_overlay_lock_label),
                    style = MaterialTheme.typography.labelSmall,
                  )
                },
              )
              FilterChip(
                selected = uiState.isOverlayCompactMode,
                onClick = onToggleCompactMode,
                leadingIcon = {
                  Icon(
                    imageVector = Icons.Rounded.ViewAgenda,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                  )
                },
                label = {
                  Text(
                    text = stringResource(R.string.livecaption_overlay_compact_label),
                    style = MaterialTheme.typography.labelSmall,
                  )
                },
              )
            }
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = stringResource(R.string.livecaption_overlay_auto_fade_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
              )
              Switch(
                checked = uiState.isOverlayAutoFadeEnabled,
                onCheckedChange = onAutoFadeChanged,
              )
            }
          }
        }
      }

      // Prominent Text display style button always available on start page (synced with floating window).
      val displayModeLabelRes =
        when (uiState.displayMode) {
          LiveCaptionDisplayMode.BILINGUAL -> R.string.livecaption_mode_bilingual
          LiveCaptionDisplayMode.ORIGINAL_ONLY -> R.string.livecaption_mode_original
          LiveCaptionDisplayMode.TRANSLATED_ONLY -> R.string.livecaption_mode_translated
        }
      Box(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
          onClick = { showDisplayModeMenu = true },
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text =
              "${stringResource(R.string.livecaption_display_mode_label)}: ${stringResource(displayModeLabelRes)}",
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.weight(1f),
          )
          Icon(
            imageVector = Icons.Rounded.ExpandMore,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
        }
        DropdownMenu(
          expanded = showDisplayModeMenu,
          onDismissRequest = { showDisplayModeMenu = false },
        ) {
          LiveCaptionDisplayMode.entries.forEach { mode ->
            val labelRes =
              when (mode) {
                LiveCaptionDisplayMode.BILINGUAL -> R.string.livecaption_mode_bilingual
                LiveCaptionDisplayMode.ORIGINAL_ONLY -> R.string.livecaption_mode_original
                LiveCaptionDisplayMode.TRANSLATED_ONLY -> R.string.livecaption_mode_translated
              }
            DropdownMenuItem(
              text = { Text(stringResource(labelRes)) },
              trailingIcon = {
                if (uiState.displayMode == mode) {
                  Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                }
              },
              onClick = {
                showDisplayModeMenu = false
                onDisplayModeSelected(mode)
              },
            )
          }
        }
      }

      // Primary action rows
      if (!uiState.isBusy) {
        Button(
          onClick = onStartCapture,
          enabled = uiState.asrReadiness != SpeechEngineReadiness.WARMING,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Icon(Icons.Rounded.PresentToAll, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text(
            text = stringResource(R.string.livecaption_start_button),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
          )
        }
      } else {
        Column(
          verticalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            FilledTonalButton(onClick = onTogglePause, modifier = Modifier.weight(1f)) {
              Icon(
                imageVector = if (uiState.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(Modifier.width(6.dp))
              Text(
                text =
                  stringResource(
                    if (uiState.isPaused) R.string.livecaption_resume_button
                    else R.string.livecaption_pause_button
                  ),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
              )
            }
            OutlinedButton(
              onClick = onShowOverlay,
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
              modifier = Modifier.weight(1f),
            ) {
              Icon(Icons.Rounded.Layers, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(6.dp))
              Text(
                text =
                  stringResource(
                    if (uiState.isOverlayMinimizedToBubble) {
                      R.string.livecaption_restore_overlay_button
                    } else {
                      R.string.livecaption_overlay_settings_title
                    }
                  ),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
          Button(
            onClick = onStopCapture,
            colors =
              ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
              ),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(
              text = stringResource(R.string.livecaption_stop_button),
              maxLines = 1,
              softWrap = false,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ActiveCaptureBanner(
  isPaused: Boolean,
  audioLevel: Float,
  isTranslating: Boolean,
  includeMicrophone: Boolean,
  targetLanguage: Language,
) {
  Surface(
    color =
      if (isPaused) MaterialTheme.colorScheme.surfaceContainerHigh
      else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
    shape = RoundedCornerShape(14.dp),
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
  ) {
    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.GraphicEq,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp),
        )
        Text(
          text =
            when {
              isPaused -> stringResource(R.string.livecaption_status_paused)
              else -> {
                val sourceLabel =
                  if (includeMicrophone) {
                    stringResource(R.string.livecaption_status_capturing_with_mic)
                  } else {
                    stringResource(R.string.livecaption_status_capturing)
                  }
                if (isTranslating) "$sourceLabel • ${getLanguageName(targetLanguage)}" else sourceLabel
              }
            },
          style = MaterialTheme.typography.labelLarge,
          fontWeight = FontWeight.Medium,
        )
      }
      Spacer(Modifier.height(6.dp))
      LinearProgressIndicator(
        progress = { if (isPaused) 0f else audioLevel.coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
      )
    }
  }
}

private data class LiveCaptionUtteranceCardData(
  val cardId: String,
  val entries: List<LiveCaptionEntry>,
  val isLiveActive: Boolean,
)

private fun buildLiveCaptionCards(
  entries: List<LiveCaptionEntry>,
  activeUtteranceGroupId: Long,
  hasActiveLiveAudio: Boolean,
): List<LiveCaptionUtteranceCardData> {
  val grouped = LinkedHashMap<String, MutableList<LiveCaptionEntry>>()
  for (entry in entries) {
    val key =
      if (entry.utteranceGroupId > 0L) "utterance_${entry.utteranceGroupId}"
      else "entry_${entry.id}"
    grouped.getOrPut(key) { mutableListOf() }.add(entry)
  }

  val activeKey = "utterance_$activeUtteranceGroupId"
  val cards =
    grouped.entries.map { (key, list) ->
      LiveCaptionUtteranceCardData(
        cardId = key,
        entries = list,
        isLiveActive = hasActiveLiveAudio && key == activeKey,
      )
    }.toMutableList()

  if (hasActiveLiveAudio && cards.none { it.cardId == activeKey }) {
    cards.add(
      LiveCaptionUtteranceCardData(
        cardId = activeKey,
        entries = emptyList(),
        isLiveActive = true,
      )
    )
  }
  return cards
}

@Composable
private fun LiveCaptionUtteranceCard(
  card: LiveCaptionUtteranceCardData,
  uiState: LiveCaptionUiState,
  hasActiveLiveAudio: Boolean,
  onEditCard: () -> Unit,
  onRetranslateCard: () -> Unit,
) {
  val renderOriginal = uiState.displayMode != LiveCaptionDisplayMode.TRANSLATED_ONLY
  val showTranslation =
    uiState.translationEnabled ||
      card.entries.any { it.translatedText.isNotBlank() || it.isTranslating }
  val renderTranslated =
    uiState.displayMode != LiveCaptionDisplayMode.ORIGINAL_ONLY &&
      (showTranslation || uiState.displayMode == LiveCaptionDisplayMode.TRANSLATED_ONLY)

  val confirmedParts =
    buildList {
      for (entry in card.entries) {
        val src = entry.sourceText.trim()
        if (src.isNotEmpty()) add(src)
      }
      if (card.isLiveActive) {
        val confirmedLive = uiState.liveConfirmedText.trim()
        if (confirmedLive.isNotEmpty()) add(confirmedLive)
      }
    }
  val confirmedText = LiveTranslateSentenceStreamer.joinClauses(confirmedParts)
  val interimText =
    if (card.isLiveActive) {
      when {
        uiState.liveInterimText.isNotBlank() -> uiState.liveInterimText.trim()
        uiState.liveConfirmedText.isBlank() && uiState.liveOriginalText.isNotBlank() ->
          uiState.liveOriginalText.trim()
        else -> ""
      }
    } else {
      ""
    }

  val isAsrRecognizingForCard =
    card.isLiveActive &&
      hasActiveLiveAudio &&
      uiState.isCapturing &&
      !uiState.isPaused

  val indicatorColor = MaterialTheme.colorScheme.primary
  val sourceTextColor = MaterialTheme.colorScheme.onSurface
  val interimColor = sourceTextColor.copy(alpha = 0.65f)
  val waitingLabel = stringResource(R.string.livetranslate_status_listening)

  val inlineContent =
    rememberLiveSpeechInlineContent(
      status = uiState.silenceEndpointStatus,
      indicatorColor = indicatorColor,
      pillBackgroundColor = MaterialTheme.colorScheme.surfaceContainerHighest,
      pillBorderColor = indicatorColor.copy(alpha = 0.45f),
    )
  val endpointPhase =
    resolveStreamingEndpointPhase(
      isStreaming = isAsrRecognizingForCard,
      status = uiState.silenceEndpointStatus,
    )

  val annotatedOriginal =
    remember(
      confirmedText,
      interimText,
      endpointPhase,
      uiState.silenceEndpointStatus.remainingMs,
      sourceTextColor,
      interimColor,
      waitingLabel,
    ) {
      buildLiveCaptionSourceAnnotatedText(
        confirmedText = confirmedText,
        interimText = interimText,
        endpointPhase = endpointPhase,
        remainingMs = uiState.silenceEndpointStatus.remainingMs,
        sourceTextColor = sourceTextColor,
        interimColor = interimColor,
        waitingLabel = waitingLabel,
      )
    }

  val combinedTranslation =
    remember(card.entries) {
      LiveTranslateSentenceStreamer.joinClauses(
        card.entries.mapNotNull { it.translatedText.trim().takeIf { tx -> tx.isNotEmpty() } }
      )
    }
  val isCardTranslating =
    card.entries.any { it.isTranslating || it.id in uiState.retranslatingHistoryEntryIds }
  val showTranslationLoading =
    renderTranslated &&
      showTranslation &&
      (isAsrRecognizingForCard || isCardTranslating)
  val translatingLabel = stringResource(R.string.livecaption_translating_label)

  val annotatedTranslation =
    remember(
      combinedTranslation,
      showTranslationLoading,
      translatingLabel,
      indicatorColor,
    ) {
      buildLiveCaptionTranslationAnnotatedText(
        combinedTranslation = combinedTranslation,
        showTranslationLoading = showTranslationLoading,
        translatingLabel = translatingLabel,
        indicatorColor = indicatorColor,
      )
    }

  Surface(
    shape = RoundedCornerShape(16.dp),
    color =
      if (card.isLiveActive) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.32f)
      else MaterialTheme.colorScheme.surfaceContainerLow,
    border =
      BorderStroke(
        width = 1.dp,
        color =
          if (card.isLiveActive) indicatorColor.copy(alpha = 0.45f)
          else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
      ),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      if (!isAsrRecognizingForCard && card.entries.isNotEmpty()) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.End,
          modifier = Modifier.fillMaxWidth(),
        ) {
          IconButton(onClick = onEditCard, modifier = Modifier.size(28.dp)) {
            Icon(
              imageVector = Icons.Rounded.Edit,
              contentDescription = stringResource(R.string.livetranslate_edit_cd),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(16.dp),
            )
          }
          if (uiState.selectedAiModel != null || uiState.availableAiModels.isNotEmpty()) {
            Spacer(modifier = Modifier.width(4.dp))
            IconButton(
              onClick = onRetranslateCard,
              enabled = !isCardTranslating,
              modifier = Modifier.size(28.dp),
            ) {
              if (isCardTranslating) {
                CircularProgressIndicator(
                  strokeWidth = 2.dp,
                  color = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(15.dp),
                )
              } else {
                Icon(
                  imageVector = Icons.Rounded.Refresh,
                  contentDescription = stringResource(R.string.livetranslate_retranslate_cd),
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(16.dp),
                )
              }
            }
          }
        }
      }
      if (renderOriginal && annotatedOriginal.isNotEmpty()) {
        SelectableOrStreamingText(
          text = annotatedOriginal,
          inlineContent = inlineContent,
          disableSelection = endpointPhase != LiveSpeechEndpointUiPhase.NONE,
          style = MaterialTheme.typography.bodyMedium,
          color = sourceTextColor,
        )
      }
      if (
        uiState.displayMode == LiveCaptionDisplayMode.BILINGUAL &&
          renderOriginal &&
          annotatedOriginal.isNotEmpty() &&
          renderTranslated &&
          annotatedTranslation.isNotEmpty()
      ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
      }
      if (renderTranslated) {
        when {
          annotatedTranslation.isNotEmpty() -> {
            SelectableOrStreamingText(
              text = annotatedTranslation,
              inlineContent = inlineContent,
              disableSelection = showTranslationLoading,
              style = MaterialTheme.typography.bodyMedium,
              color = indicatorColor,
            )
          }
          uiState.displayMode == LiveCaptionDisplayMode.TRANSLATED_ONLY && !showTranslation -> {
            Text(
              text = stringResource(R.string.livecaption_overlay_enable_translation_hint),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    }
  }
}

internal fun buildLiveCaptionSourceAnnotatedText(
  confirmedText: String,
  interimText: String,
  endpointPhase: LiveSpeechEndpointUiPhase,
  remainingMs: Long,
  sourceTextColor: androidx.compose.ui.graphics.Color,
  interimColor: androidx.compose.ui.graphics.Color,
  waitingLabel: String,
): AnnotatedString = buildAnnotatedString {
  if (confirmedText.isNotEmpty()) {
    withStyle(SpanStyle(color = sourceTextColor)) {
      append(confirmedText)
    }
  }
  if (interimText.isNotEmpty()) {
    if (confirmedText.isNotEmpty()) append(" ")
    withStyle(SpanStyle(color = interimColor, fontStyle = FontStyle.Italic)) {
      append(interimText)
    }
  }
  if (endpointPhase != LiveSpeechEndpointUiPhase.NONE) {
    if (length == 0 && waitingLabel.isNotBlank()) {
      withStyle(SpanStyle(color = interimColor, fontStyle = FontStyle.Italic)) {
        append(waitingLabel)
      }
    }
    appendLiveSpeechEndpointIndicator(phase = endpointPhase, remainingMs = remainingMs)
  }
}

internal fun buildLiveCaptionTranslationAnnotatedText(
  combinedTranslation: String,
  showTranslationLoading: Boolean,
  translatingLabel: String,
  indicatorColor: androidx.compose.ui.graphics.Color,
): AnnotatedString = buildAnnotatedString {
  when {
    combinedTranslation.isNotBlank() -> {
      withStyle(SpanStyle(color = indicatorColor, fontWeight = FontWeight.Medium)) {
        append(combinedTranslation)
      }
      if (showTranslationLoading) {
        appendLiveLoadingSpinner()
      }
    }
    showTranslationLoading -> {
      withStyle(SpanStyle(color = indicatorColor.copy(alpha = 0.72f), fontStyle = FontStyle.Italic)) {
        append(translatingLabel)
      }
      appendLiveLoadingSpinner()
    }
  }
}

@Composable
private fun EmptyCaptionPlaceholder(modifier: Modifier = Modifier) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(10.dp),
    modifier = modifier,
  ) {
    Icon(
      imageVector = Icons.Rounded.ClosedCaption,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
      modifier = Modifier.size(48.dp),
    )
    Text(
      text = stringResource(R.string.livecaption_empty_title),
      style = MaterialTheme.typography.titleMedium,
      fontWeight = FontWeight.SemiBold,
    )
    Text(
      text = stringResource(R.string.livecaption_empty_subtitle),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TargetLanguagePickerSheet(
  selectedLanguage: Language,
  onSelected: (Language) -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
    Text(
      text = stringResource(R.string.livetranslate_language_picker_title),
      style = MaterialTheme.typography.titleMedium,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
    LazyColumn(
      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
      modifier = Modifier.heightIn(max = 460.dp),
    ) {
      itemsIndexed(ALL_SUPPORTED_LANGUAGES) { _, lang ->
        val selected = lang == selectedLanguage
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
          modifier =
            Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(12.dp))
              .clickable { onSelected(lang) }
              .padding(horizontal = 16.dp, vertical = 14.dp),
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
              Icons.Rounded.Check,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
            )
          }
        }
      }
    }
  }
}
