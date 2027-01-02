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

package com.google.ai.edge.gallery.customtasks.audiotranscribe.views

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AUDIO_PLAYBACK_SPEED_PRESETS
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribePhase
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeTranslationUiState
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleBackdropStyle
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleColor
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleSettings
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleTextSize
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleVisibility
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.MAX_AUDIO_PLAYBACK_SPEED
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.MIN_AUDIO_PLAYBACK_SPEED
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtExportMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtFormatter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SubtitleRenderMetrics
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SubtitledVideoExportResolution
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptExportFormat
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptViewMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptWordEditorHelper
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptWordTiming
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.VideoFrameRect
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.applySubtitleCornerDrag
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.applySubtitleDragPan
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.applySubtitlePinchZoom
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.computeFitVideoFrameRect
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.computeSubtitleBoxPosition
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.computeSubtitleRenderMetrics
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.formatPlaybackSpeed
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.normalizePlaybackSpeed
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.resolveActiveSubtitleSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.resolveActiveWordTiming
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.resolveFullscreenSubtitleLines
import com.google.ai.edge.gallery.customtasks.audiotranscribe.viewmodels.AudioTranscribeTranslationViewModel
import com.google.ai.edge.gallery.customtasks.audiotranscribe.viewmodels.TranscriptPlaybackController
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.ALL_SUPPORTED_LANGUAGES
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.getLanguageName
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.speechEngineStatusDotColor
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toLocale
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import com.google.ai.edge.gallery.ui.theme.SystemBars
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioTranscribeTranslationScreen(
  bottomPadding: Dp,
  uiState: AudioTranscribeTranslationUiState,
  viewModel: AudioTranscribeTranslationViewModel,
  onChooseAsrModel: () -> Unit,
  onChooseAiModel: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val listState = rememberLazyListState()

  var isSetupExpanded by remember(uiState.segments.isEmpty()) {
    mutableStateOf(uiState.segments.isEmpty())
  }
  var showTargetLanguageSheet by remember { mutableStateOf(false) }
  var showAutoDetectInfoDialog by remember { mutableStateOf(false) }
  var hasRequestedNotificationPermission by remember { mutableStateOf(false) }
  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
  fun requestNotificationsForBackgroundJobIfNeeded() {
    if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !hasRequestedNotificationPermission &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
          PackageManager.PERMISSION_GRANTED
    ) {
      hasRequestedNotificationPermission = true
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }
  var editingSegmentEntry by remember(uiState.selectedAudioUri, uiState.activeSessionId) {
    mutableStateOf<Pair<Int, TranscriptSegment>?>(null)
  }
  var showVideoPreview by remember(uiState.selectedAudioUri, uiState.isVideoFile) {
    mutableStateOf(uiState.isVideoFile)
  }
  var isVideoFullscreen by remember(uiState.selectedAudioUri) { mutableStateOf(false) }
  var isExoPlaying by remember(uiState.selectedAudioUri) { mutableStateOf(false) }
  val exoPlayer =
    remember(context, uiState.selectedAudioUri, uiState.isVideoFile) {
      if (uiState.selectedAudioUri != null && uiState.isVideoFile) {
        ExoPlayer.Builder(context).build()
      } else {
        null
      }
    }

  LaunchedEffect(exoPlayer, uiState.selectedAudioUri) {
    val uri = uiState.selectedAudioUri
    if (exoPlayer != null && uri != null) {
      isExoPlaying = false
      exoPlayer.setMediaItem(MediaItem.fromUri(uri))
      exoPlayer.setPlaybackSpeed(uiState.playbackSpeed)
      exoPlayer.prepare()
    }
  }

  DisposableEffect(exoPlayer, viewModel) {
    if (exoPlayer == null) {
      onDispose {}
    } else {
      val listener =
        object : Player.Listener {
          override fun onIsPlayingChanged(isPlaying: Boolean) {
            isExoPlaying = isPlaying
            viewModel.onExternalPlaybackStateChanged(
              isPlaying = isPlaying,
              positionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
              durationMs = exoPlayer.duration.coerceAtLeast(0L),
            )
          }

          override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
              isExoPlaying = false
            }
            viewModel.onExternalPlaybackStateChanged(
              isPlaying = exoPlayer.isPlaying && playbackState != Player.STATE_ENDED,
              positionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
              durationMs = exoPlayer.duration.coerceAtLeast(0L),
            )
          }

          override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
          ) {
            viewModel.onExternalPlaybackStateChanged(
              isPlaying = exoPlayer.isPlaying,
              positionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
              durationMs = exoPlayer.duration.coerceAtLeast(0L),
            )
          }

          override fun onPlayerError(error: PlaybackException) {
            isExoPlaying = false
            viewModel.onMediaPlaybackError()
          }
        }

      val controller =
        object : TranscriptPlaybackController {
          override val isPlaying: Boolean
            get() = exoPlayer.isPlaying

          override val currentPositionMs: Long
            get() = exoPlayer.currentPosition.coerceAtLeast(0L)

          override fun play() {
            if (exoPlayer.playbackState == Player.STATE_ENDED) {
              exoPlayer.seekTo(0L)
            }
            exoPlayer.play()
          }

          override fun pause() {
            exoPlayer.pause()
          }

          override fun seekTo(positionMs: Long) {
            exoPlayer.seekTo(positionMs.coerceAtLeast(0L))
          }

          override fun setPlaybackSpeed(speed: Float) {
            exoPlayer.setPlaybackSpeed(speed)
          }
        }

      exoPlayer.addListener(listener)
      viewModel.attachExternalPlaybackController(controller)
      onDispose {
        viewModel.detachExternalPlaybackController(controller)
        exoPlayer.removeListener(listener)
        exoPlayer.release()
      }
    }
  }

  val pickAudioLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) {
        viewModel.onAudioFileSelected(uri)
      }
    }

  val saveExportLauncher =
    rememberLauncherForActivityResult(
      ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
      if (uri != null) {
        val savedName = viewModel.suggestedExportFileName()
        scope.launch {
          val ok = viewModel.writeExportToUri(uri)
          if (ok) {
            Toast.makeText(
                context,
                context.getString(R.string.audiotranscribe_srt_saved, savedName),
                Toast.LENGTH_SHORT,
              )
              .show()
          }
        }
      }
    }

  val filteredSegments by
    remember(uiState.segments, uiState.searchQuery) {
      derivedStateOf {
        val q = uiState.searchQuery.trim()
        if (q.isEmpty()) {
          uiState.segments
        } else {
          uiState.segments.filter {
            it.originalText.contains(q, ignoreCase = true) ||
              it.translatedText.contains(q, ignoreCase = true)
          }
        }
      }
    }

  LaunchedEffect(uiState.phase) {
    if (uiState.phase == AudioTranscribePhase.TRANSCRIBING) {
      isSetupExpanded = false
    }
  }

  LaunchedEffect(uiState.activeSegmentId) {
    val activeId = uiState.activeSegmentId ?: return@LaunchedEffect
    if (!uiState.isUserScrolledUp && !listState.isScrollInProgress) {
      val idx = filteredSegments.indexOfFirst { it.id == activeId }
      if (idx >= 0) {
        listState.animateScrollToItem(idx)
      }
    }
  }

  LaunchedEffect(uiState.segments.size, uiState.phase) {
    if (
      uiState.phase == AudioTranscribePhase.TRANSCRIBING &&
        uiState.segments.isNotEmpty() &&
        !uiState.isPlayingAudio &&
        !uiState.isUserScrolledUp &&
        !listState.isScrollInProgress
    ) {
      val lastIdx = (filteredSegments.size - 1).coerceAtLeast(0)
      listState.animateScrollToItem(lastIdx)
    }
  }

  Column(
    modifier =
      Modifier.fillMaxSize()
        .background(MaterialTheme.colorScheme.surface)
        .navigationBarsPadding()
        .padding(bottom = bottomPadding),
  ) {
    AnimatedVisibility(visible = !uiState.isReaderMode || uiState.segments.isEmpty()) {
      SetupAndControlsCard(
        uiState = uiState,
        isExpanded = isSetupExpanded,
        onToggleExpand = { isSetupExpanded = !isSetupExpanded },
        onPickAudio = { pickAudioLauncher.launch(arrayOf("audio/*", "video/*")) },
        onChooseAsrModel = onChooseAsrModel,
        onAsrLanguageCodeSelected = { viewModel.onAsrLanguageCodeSelected(it) },
        onShowAutoDetectOnlyInfo = { showAutoDetectInfoDialog = true },
        onSwitchToForcingAsrModel = { viewModel.switchToForcingAsrModel(it) },
        onSwitchToSystemDefaultAsr = { viewModel.switchToSystemDefaultAsr() },
        onTranslationToggle = { viewModel.onTranslationEnabledChanged(it) },
        onStreamingTranslationToggle = { viewModel.onStreamingTranslationChanged(it) },
        onSelectAiModel = { viewModel.onSelectAiModel(it) },
        onChooseAiModelFromManager = onChooseAiModel,
        onOpenTargetLanguageSheet = { showTargetLanguageSheet = true },
        onStartTranscription = {
          requestNotificationsForBackgroundJobIfNeeded()
          viewModel.startTranscription()
        },
        onTranslateBlocks = {
          requestNotificationsForBackgroundJobIfNeeded()
          viewModel.translateExistingSegments(forceAll = true)
        },
        onCancel = { viewModel.cancelProcessing() },
      )
    }

    AnimatedVisibility(visible = uiState.isBusy) {
      ProgressStatusBanner(
        uiState = uiState,
        onCancel = { viewModel.cancelProcessing() },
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

    if (uiState.mediaPlaybackUnavailable && uiState.selectedAudioUri != null) {
      Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
      ) {
        Text(
          text = stringResource(R.string.audiotranscribe_history_media_unavailable),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.bodySmall,
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
      }
    }

    if (uiState.segments.isNotEmpty()) {
      TranscriptToolbar(
        uiState = uiState,
        matchCount = filteredSegments.size,
        isVideoAvailable =
          uiState.isVideoFile && exoPlayer != null && !uiState.mediaPlaybackUnavailable,
        showVideoPreview = showVideoPreview,
        onSearchQueryChanged = { viewModel.onSearchQueryChanged(it) },
        onViewModeSelected = { viewModel.onViewModeSelected(it) },
        onToggleReaderMode = { viewModel.toggleReaderMode() },
        onOpenExportSheet = { viewModel.setShowSrtPreview(true) },
        onToggleVideoPreview = { showVideoPreview = !showVideoPreview },
      )
    }

    if (
      uiState.isVideoFile &&
        exoPlayer != null &&
        showVideoPreview &&
        !uiState.mediaPlaybackUnavailable
    ) {
      VideoPlayerCard(
        exoPlayer = exoPlayer,
        aspectRatio = uiState.videoAspectRatio,
        isPlaying = isExoPlaying,
        isFullscreenActive = isVideoFullscreen,
        onTogglePlayPause = { viewModel.togglePlayPause() },
        onOpenFullscreen = { isVideoFullscreen = true },
        onHideVideo = {
          isVideoFullscreen = false
          showVideoPreview = false
        },
      )
    }

    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
      if (filteredSegments.isEmpty()) {
        EmptyTranscriptPlaceholder(
          hasSegments = uiState.segments.isNotEmpty(),
          isBusy = uiState.isBusy,
          modifier = Modifier.align(Alignment.Center).padding(32.dp),
        )
      } else {
        LazyColumn(
          state = listState,
          contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.fillMaxSize(),
        ) {
          itemsIndexed(
            items = filteredSegments,
            key = { _, seg -> seg.id },
          ) { idx, segment ->
            val prevSegment = if (idx > 0) filteredSegments[idx - 1] else null
            val gapMs = if (prevSegment != null) segment.startMs - prevSegment.endMs else 0L
            if (gapMs >= 3_000L) {
              PauseDividerChip(pauseSeconds = (gapMs / 1000L).toInt())
            }
            val isBlockActive = uiState.activeSegmentId == segment.id
            OtterTranscriptBlockCard(
              blockNumber = idx + 1,
              segment = segment,
              isActive = isBlockActive,
              activeWordTiming =
                if (isBlockActive) {
                  resolveActiveWordTiming(uiState.playbackPositionMs, segment)
                } else {
                  null
                },
              searchQuery = uiState.searchQuery,
              viewMode = uiState.viewMode,
              showTranslationSection =
                uiState.translationEnabled ||
                  segment.translatedText.isNotBlank() ||
                  segment.isTranslating ||
                  segment.translationError != null,
              isEditEnabled = !uiState.isBusy,
              isRetranslateEnabled =
                !uiState.isBusy &&
                  (uiState.selectedAiModel != null || uiState.availableAiModels.isNotEmpty()),
              onClick = { viewModel.onSegmentClicked(segment) },
              onEditClick = { editingSegmentEntry = (idx + 1) to segment },
              onRetranslateClick = { viewModel.retranslateSegment(segment.id) },
            )
          }
        }
      }
    }

    if (uiState.selectedAudioUri != null && !uiState.mediaPlaybackUnavailable) {
      DockedAudioPlayerBar(
        uiState = uiState,
        onTogglePlayPause = { viewModel.togglePlayPause() },
        onSeekRelative = { delta -> viewModel.seekRelative(delta) },
        onSeekTo = { pos -> viewModel.seekTo(pos) },
        onPlaybackSpeedChanged = { speed -> viewModel.onPlaybackSpeedChanged(speed) },
      )
    }
  }

  if (
    isVideoFullscreen &&
      uiState.isVideoFile &&
      exoPlayer != null &&
      !uiState.mediaPlaybackUnavailable
  ) {
    FullscreenVideoPlayerDialog(
      exoPlayer = exoPlayer,
      uiState = uiState,
      isPlaying = isExoPlaying,
      onTogglePlayPause = { viewModel.togglePlayPause() },
      onSeekRelative = { delta -> viewModel.seekRelative(delta) },
      onSeekTo = { pos -> viewModel.seekTo(pos) },
      onPlaybackSpeedChanged = { speed -> viewModel.onPlaybackSpeedChanged(speed) },
      onUpdateSubtitleVisibility = { viewModel.updateFullscreenSubtitleVisibility(it) },
      onUpdateSubtitleTextSize = { viewModel.updateFullscreenSubtitleTextSize(it) },
      onUpdateSubtitleColor = { viewModel.updateFullscreenSubtitleColor(it) },
      onUpdateSubtitleBackdropStyle = { viewModel.updateFullscreenSubtitleBackdropStyle(it) },
      onUpdateExportResolution = { viewModel.updateSubtitledVideoExportResolution(it) },
      onUpdateSubtitleSettings = { viewModel.updateFullscreenSubtitleSettings(it) },
      onResetSubtitleLayout = { viewModel.resetFullscreenSubtitleLayout() },
      onExportSubtitledVideo = { bgArgb, fgArgb ->
        requestNotificationsForBackgroundJobIfNeeded()
        viewModel.exportSubtitledVideo(wordHighlightBgArgb = bgArgb, wordHighlightFgArgb = fgArgb)
      },
      onCancelSubtitledVideoExport = { viewModel.cancelSubtitledVideoExport() },
      onClearSubtitledVideoExportStatus = { viewModel.clearSubtitledVideoExportStatus() },
      onDismiss = { isVideoFullscreen = false },
    )
  }

  if (showTargetLanguageSheet) {
    TargetLanguagePickerSheet(
      selectedLanguage = uiState.targetLanguage,
      onSelected = {
        viewModel.onTargetLanguageSelected(it)
        showTargetLanguageSheet = false
      },
      onDismiss = { showTargetLanguageSheet = false },
    )
  }

  if (uiState.showSrtPreview) {
    val exportContent = viewModel.buildExportContent()
    val suggestedExportName = viewModel.suggestedExportFileName()
    SrtExportBottomSheet(
      uiState = uiState,
      exportContent = exportContent,
      suggestedFileName = suggestedExportName,
      onExportFormatSelected = { viewModel.onExportFormatSelected(it) },
      onExportModeSelected = { viewModel.onSrtExportModeSelected(it) },
      onSaveFile = { saveExportLauncher.launch(suggestedExportName) },
      onCopy = {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText(suggestedExportName, exportContent))
        Toast.makeText(
            context,
            context.getString(R.string.audiotranscribe_srt_copied),
            Toast.LENGTH_SHORT,
          )
          .show()
      },
      onShare = {
        scope.launch {
          val intent = viewModel.createShareExportIntent()
          if (intent == null) {
            Toast.makeText(
              context,
              context.getString(R.string.audiotranscribe_no_export_content),
              Toast.LENGTH_SHORT,
            ).show()
          } else {
            val chooser =
              Intent.createChooser(intent, context.getString(R.string.audiotranscribe_share_srt))
                .apply { addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            runCatching { context.startActivity(chooser) }
              .onFailure {
                Toast.makeText(
                  context,
                  context.getString(R.string.audiotranscribe_share_failed),
                  Toast.LENGTH_SHORT,
                ).show()
              }
          }
        }
      },
      onDismiss = { viewModel.setShowSrtPreview(false) },
    )
  }

  if (uiState.isHistorySheetOpen) {
    AudioTranscribeHistorySheet(
      sessions = uiState.historySessions,
      activeSessionId = uiState.activeSessionId,
      onSelectSession = { viewModel.loadHistorySession(it) },
      onDeleteSession = { viewModel.deleteHistorySession(it) },
      onClearAll = { viewModel.clearAllHistorySessions() },
      onDismiss = { viewModel.dismissHistorySheet() },
    )
  }

  editingSegmentEntry?.let { (blockNumber, targetSegment) ->
    EditTranscriptSegmentDialog(
      blockNumber = blockNumber,
      segment = targetSegment,
      canAiTranslate = uiState.selectedAiModel != null || uiState.availableAiModels.isNotEmpty(),
      onRetranslateDraft = { draftOriginal ->
        viewModel.translateDraftForEditDialog(targetSegment.id, draftOriginal)
      },
      onSave = { editedOriginal, editedTranslated, updatedTimings ->
        viewModel.saveEditedSegment(
          segmentId = targetSegment.id,
          editedOriginalText = editedOriginal,
          editedTranslatedText = editedTranslated,
          updatedWordTimings = updatedTimings,
          retranslateAfterSave = false,
        )
        editingSegmentEntry = null
      },
      onSaveAndRetranslate = { editedOriginal, editedTranslated, updatedTimings ->
        viewModel.saveEditedSegment(
          segmentId = targetSegment.id,
          editedOriginalText = editedOriginal,
          editedTranslatedText = editedTranslated,
          updatedWordTimings = updatedTimings,
          retranslateAfterSave = true,
        )
        editingSegmentEntry = null
      },
      onDismiss = { editingSegmentEntry = null },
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
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoPlayerCard(
  exoPlayer: ExoPlayer,
  aspectRatio: Float,
  isPlaying: Boolean,
  isFullscreenActive: Boolean,
  onTogglePlayPause: () -> Unit,
  onOpenFullscreen: () -> Unit,
  onHideVideo: () -> Unit,
) {
  val safeAspect = aspectRatio.coerceIn(0.5f, 2.2f)
  val playerBoxModifier =
    if (safeAspect >= 1f) {
      Modifier.fillMaxWidth()
        .heightIn(min = 120.dp, max = 190.dp)
        .aspectRatio(safeAspect)
    } else {
      Modifier.fillMaxWidth().height(180.dp)
    }

  Surface(
    color = Color.Black,
    shape = RoundedCornerShape(16.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
  ) {
    Box(
      contentAlignment = Alignment.Center,
      modifier = playerBoxModifier.clip(RoundedCornerShape(16.dp)),
    ) {
      // Keep only a single PlayerView bound to exoPlayer at a time so fullscreen transitions
      // never leave either surface blank.
      if (!isFullscreenActive) {
        AndroidView(
          factory = { ctx ->
            PlayerView(ctx).apply {
              useController = false
              resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
              player = exoPlayer
            }
          },
          update = { view ->
            if (view.player !== exoPlayer) {
              view.player = exoPlayer
            }
          },
          modifier = Modifier.fillMaxSize(),
        )
      }

      // Transparent tap layer keeps play/pause reliable on top of the Android PlayerView surface.
      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.matchParentSize().clickable(onClick = onTogglePlayPause),
      ) {
        if (!isPlaying) {
          Surface(
            color = Color.Black.copy(alpha = 0.55f),
            shape = CircleShape,
            modifier = Modifier.size(48.dp),
          ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
              Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(30.dp),
              )
            }
          }
        }
      }

      Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier =
          Modifier.align(Alignment.TopEnd)
            .padding(8.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color.Black.copy(alpha = 0.55f)),
      ) {
        IconButton(onClick = onOpenFullscreen, modifier = Modifier.size(34.dp)) {
          Icon(
            imageVector = Icons.Rounded.Fullscreen,
            contentDescription = stringResource(R.string.audiotranscribe_fullscreen_video_cd),
            tint = Color.White,
            modifier = Modifier.size(18.dp),
          )
        }
        IconButton(onClick = onHideVideo, modifier = Modifier.size(34.dp)) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.audiotranscribe_hide_video),
            tint = Color.White,
            modifier = Modifier.size(18.dp),
          )
        }
      }
    }
  }
}

private tailrec fun Context.findActivity(): Activity? =
  when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
  }

@OptIn(UnstableApi::class)
@Composable
private fun FullscreenVideoPlayerDialog(
  exoPlayer: ExoPlayer,
  uiState: AudioTranscribeTranslationUiState,
  isPlaying: Boolean,
  onTogglePlayPause: () -> Unit,
  onSeekRelative: (Long) -> Unit,
  onSeekTo: (Long) -> Unit,
  onPlaybackSpeedChanged: (Float) -> Unit,
  onUpdateSubtitleVisibility: (FullscreenSubtitleVisibility) -> Unit,
  onUpdateSubtitleTextSize: (FullscreenSubtitleTextSize) -> Unit,
  onUpdateSubtitleColor: (FullscreenSubtitleColor) -> Unit,
  onUpdateSubtitleBackdropStyle: (FullscreenSubtitleBackdropStyle) -> Unit,
  onUpdateExportResolution: (SubtitledVideoExportResolution) -> Unit,
  onUpdateSubtitleSettings: ((FullscreenSubtitleSettings) -> FullscreenSubtitleSettings) -> Unit,
  onResetSubtitleLayout: () -> Unit,
  onExportSubtitledVideo: (Int, Int) -> Unit,
  onCancelSubtitledVideoExport: () -> Unit,
  onClearSubtitledVideoExportStatus: () -> Unit,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val density = LocalDensity.current
  val activity = remember(context) { context.findActivity() }
  val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
  var showControls by remember { mutableStateOf(true) }
  var showSubtitleSettings by remember { mutableStateOf(false) }
  var showSpeedMenu by remember { mutableStateOf(false) }
  var isAdjustingSubtitle by remember { mutableStateOf(false) }
  val wordHighlightPrimaryArgb = MaterialTheme.colorScheme.primary.toArgb()
  val wordHighlightOnPrimaryArgb = MaterialTheme.colorScheme.onPrimary.toArgb()
  var containerSizePx by remember { mutableStateOf(IntSize.Zero) }
  var subtitleBoxHeightPx by remember { mutableFloatStateOf(0f) }

  var lastNotifiedExportUri by remember { mutableStateOf<String?>(uiState.exportedSubtitledVideoUri) }
  LaunchedEffect(uiState.exportedSubtitledVideoUri) {
    val exportedUri = uiState.exportedSubtitledVideoUri
    val exportedName = uiState.exportedSubtitledVideoName
    if (exportedUri != null && exportedUri != lastNotifiedExportUri && exportedName != null) {
      lastNotifiedExportUri = exportedUri
      Toast.makeText(
        context,
        context.getString(R.string.audiotranscribe_export_video_saved, exportedName),
        Toast.LENGTH_LONG,
      ).show()
    }
  }

  LaunchedEffect(showControls, isPlaying, showSubtitleSettings, showSpeedMenu, isAdjustingSubtitle) {
    if (showControls && isPlaying && !showSubtitleSettings && !showSpeedMenu && !isAdjustingSubtitle) {
      delay(3_500L)
      showControls = false
    }
  }

  val activeSubtitleSegment =
    remember(uiState.playbackPositionMs, uiState.segments) {
      resolveActiveSubtitleSegment(uiState.playbackPositionMs, uiState.segments)
    }
  val liveSubtitleLines =
    remember(activeSubtitleSegment, uiState.fullscreenSubtitleSettings, uiState.playbackPositionMs) {
      resolveFullscreenSubtitleLines(
        segment = activeSubtitleSegment,
        settings = uiState.fullscreenSubtitleSettings,
        posMs = uiState.playbackPositionMs,
      )
    }
  val previewFallbackSegment =
    remember(uiState.segments) {
      uiState.segments.firstOrNull { it.originalText.isNotBlank() || it.translatedText.isNotBlank() }
    }
  val displaySubtitleLines =
    if (!liveSubtitleLines.isEmpty) {
      liveSubtitleLines
    } else if (
      showSubtitleSettings &&
        uiState.fullscreenSubtitleSettings.visibility != FullscreenSubtitleVisibility.HIDDEN &&
        previewFallbackSegment != null
    ) {
      resolveFullscreenSubtitleLines(
        segment = previewFallbackSegment,
        settings = uiState.fullscreenSubtitleSettings,
        posMs = null,
      )
    } else {
      liveSubtitleLines
    }
  val hasExportableSubtitles =
    uiState.fullscreenSubtitleSettings.visibility != FullscreenSubtitleVisibility.HIDDEN &&
      uiState.segments.any { seg ->
        when (uiState.fullscreenSubtitleSettings.visibility) {
          FullscreenSubtitleVisibility.BOTH ->
            seg.originalText.isNotBlank() || seg.translatedText.isNotBlank()
          FullscreenSubtitleVisibility.ORIGINAL_ONLY -> seg.originalText.isNotBlank()
          FullscreenSubtitleVisibility.TRANSLATED_ONLY -> seg.translatedText.isNotBlank()
          FullscreenSubtitleVisibility.HIDDEN -> false
        }
      }

  val videoFrame =
    remember(containerSizePx, uiState.videoAspectRatio) {
      computeFitVideoFrameRect(
        containerWidthPx = containerSizePx.width.toFloat(),
        containerHeightPx = containerSizePx.height.toFloat(),
        videoAspectRatio = uiState.videoAspectRatio,
      )
    }
  val renderMetrics =
    remember(videoFrame, uiState.fullscreenSubtitleSettings) {
      computeSubtitleRenderMetrics(videoFrame, uiState.fullscreenSubtitleSettings)
    }
  val subtitleBoxPosition =
    remember(videoFrame, uiState.fullscreenSubtitleSettings, renderMetrics.boxWidthPx, subtitleBoxHeightPx) {
      computeSubtitleBoxPosition(
        frame = videoFrame,
        settings = uiState.fullscreenSubtitleSettings,
        boxWidthPx = renderMetrics.boxWidthPx,
        boxHeightPx = subtitleBoxHeightPx,
      )
    }
  val isVideoFrameCropped =
    videoFrame.isValid &&
      (videoFrame.widthPx < containerSizePx.width - 4f ||
        videoFrame.heightPx < containerSizePx.height - 4f)

  val totalMs = uiState.fileDurationMs.coerceAtLeast(1L)
  val curMs = uiState.playbackPositionMs.coerceIn(0L, totalMs)

  Dialog(
    onDismissRequest = onDismiss,
    properties =
      DialogProperties(
        usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false,
      ),
  ) {
    val dialogView = LocalView.current
    DisposableEffect(dialogView, activity) {
      val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
      if (dialogWindow != null) {
        WindowCompat.setDecorFitsSystemWindows(dialogWindow, false)
        dialogWindow.attributes =
          dialogWindow.attributes.apply {
            layoutInDisplayCutoutMode =
              WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
          }
        dialogWindow.insetsController?.apply {
          hide(WindowInsets.Type.systemBars())
          systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
      }
      activity?.window?.insetsController?.apply {
        hide(WindowInsets.Type.systemBars())
        systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
      }
      onDispose {
        dialogWindow?.insetsController?.show(WindowInsets.Type.systemBars())
        activity?.window?.insetsController?.show(WindowInsets.Type.systemBars())
        activity?.window?.let { SystemBars.configureEdgeToEdge(it) }
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
      }
    }

    Box(
      modifier =
        Modifier.fillMaxSize()
          .background(Color.Black)
          .onSizeChanged { containerSizePx = it },
    ) {
      AndroidView(
        factory = { ctx ->
          PlayerView(ctx).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            player = exoPlayer
          }
        },
        update = { view ->
          if (view.player !== exoPlayer) {
            view.player = exoPlayer
          }
        },
        modifier = Modifier.fillMaxSize(),
      )

      // Tap anywhere on the video surface to toggle controls or dismiss the settings popup.
      Box(
        modifier =
          Modifier.matchParentSize().clickable(
            indication = null,
            interactionSource = remember { MutableInteractionSource() },
          ) {
            when {
              showSpeedMenu -> showSpeedMenu = false
              showSubtitleSettings -> showSubtitleSettings = false
              else -> showControls = !showControls
            }
          },
      )

      // Top overlay bar: exit fullscreen, media title, subtitle settings, rotate screen.
      AnimatedVisibility(
        visible = (showControls || showSubtitleSettings || showSpeedMenu) && !isAdjustingSubtitle,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().zIndex(4f),
      ) {
        Box(
          modifier =
            Modifier.fillMaxWidth()
              .background(
                Brush.verticalGradient(
                  colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                )
              )
              .statusBarsPadding()
              .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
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
              Surface(
                color = Color.Black.copy(alpha = 0.45f),
                shape = CircleShape,
              ) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                  Icon(
                    imageVector = Icons.Rounded.FullscreenExit,
                    contentDescription = stringResource(R.string.audiotranscribe_exit_fullscreen_cd),
                    tint = Color.White,
                  )
                }
              }
              if (uiState.selectedAudioName.isNotBlank()) {
                Text(
                  text = uiState.selectedAudioName,
                  style = MaterialTheme.typography.titleSmall,
                  color = Color.White,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }

            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Surface(
                color = Color.Black.copy(alpha = 0.45f),
                shape = CircleShape,
              ) {
                IconButton(
                  onClick = { showSubtitleSettings = !showSubtitleSettings },
                  modifier = Modifier.size(40.dp),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.audiotranscribe_subtitle_settings_cd),
                    tint = if (showSubtitleSettings) MaterialTheme.colorScheme.primary else Color.White,
                  )
                }
              }
              Surface(
                color = Color.Black.copy(alpha = 0.45f),
                shape = CircleShape,
              ) {
                IconButton(
                  onClick = {
                    val nextOrientation =
                      if (isLandscape) {
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                      } else {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                      }
                    activity?.requestedOrientation = nextOrientation
                  },
                  modifier = Modifier.size(40.dp),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.ScreenRotation,
                    contentDescription = stringResource(R.string.audiotranscribe_rotate_screen_cd),
                    tint = Color.White,
                  )
                }
              }
            }
          }
        }
      }

      // Show the rendered video frame bounds while repositioning/resizing on letterboxed/pillarboxed video.
      if (isVideoFrameCropped && (isAdjustingSubtitle || showSubtitleSettings)) {
        val frameWidthDp = with(density) { videoFrame.widthPx.toDp() }
        val frameHeightDp = with(density) { videoFrame.heightPx.toDp() }
        Box(
          modifier =
            Modifier.align(Alignment.TopStart)
              .offset {
                IntOffset(videoFrame.leftPx.roundToInt(), videoFrame.topPx.roundToInt())
              }
              .size(width = frameWidthDp, height = frameHeightDp)
              .border(1.dp, Color.White.copy(alpha = 0.28f))
              .zIndex(2f),
        )
      }

      // Draggable and resizable fullscreen subtitle box positioned in rendered video frame coordinates.
      if (videoFrame.isValid && !displaySubtitleLines.isEmpty) {
        FullscreenSubtitleOverlay(
          originalLine = displaySubtitleLines.originalLine,
          translatedLine = displaySubtitleLines.translatedLine,
          activeWordTiming = displaySubtitleLines.activeOriginalWord,
          settings = uiState.fullscreenSubtitleSettings,
          videoFrame = videoFrame,
          metrics = renderMetrics,
          measuredBoxHeightPx = subtitleBoxHeightPx,
          showResizeChrome = showSubtitleSettings || isAdjustingSubtitle,
          onMeasuredBoxHeightPx = { measuredH -> subtitleBoxHeightPx = measuredH },
          onUpdateSubtitleSettings = onUpdateSubtitleSettings,
          onAdjustingChanged = { adjusting -> isAdjustingSubtitle = adjusting },
          onTap = {
            when {
              showSpeedMenu -> showSpeedMenu = false
              showSubtitleSettings -> showSubtitleSettings = false
              else -> showControls = !showControls
            }
          },
          modifier =
            Modifier.align(Alignment.TopStart)
              .offset {
                IntOffset(
                  subtitleBoxPosition.leftPx.roundToInt(),
                  subtitleBoxPosition.topPx.roundToInt(),
                )
              }
              .zIndex(3f),
        )
      }

      // Bottom-center animated playback control bar (auto-hidden when Subtitle Settings is open or dragging).
      AnimatedVisibility(
        visible = (showControls || showSpeedMenu) && !showSubtitleSettings && !isAdjustingSubtitle,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().zIndex(4f),
      ) {
          Column(
            modifier =
              Modifier.fillMaxWidth()
                .background(
                  Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.80f))
                  )
                )
                .padding(horizontal = 16.dp, vertical = 10.dp),
          ) {
            Slider(
              value = curMs.toFloat(),
              onValueChange = { onSeekTo(it.toLong()) },
              valueRange = 0f..totalMs.toFloat(),
              colors =
                SliderDefaults.colors(
                  thumbColor = Color.White,
                  activeTrackColor = MaterialTheme.colorScheme.primary,
                  inactiveTrackColor = Color.White.copy(alpha = 0.35f),
                ),
              modifier = Modifier.fillMaxWidth().height(28.dp),
            )
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = SrtFormatter.formatUiTimestamp(curMs),
                style =
                  MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = Color.White,
              )
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                IconButton(
                  onClick = { onSeekRelative(-10_000L) },
                  modifier = Modifier.size(40.dp),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Replay10,
                    contentDescription = stringResource(R.string.audiotranscribe_seek_back_10s_cd),
                    tint = Color.White,
                  )
                }
                Surface(
                  color = MaterialTheme.colorScheme.primary,
                  shape = CircleShape,
                  modifier =
                    Modifier.size(46.dp).clip(CircleShape).clickable(onClick = onTogglePlayPause),
                ) {
                  Box(contentAlignment = Alignment.Center) {
                    Icon(
                      imageVector =
                        if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.onPrimary,
                    )
                  }
                }
                IconButton(
                  onClick = { onSeekRelative(10_000L) },
                  modifier = Modifier.size(40.dp),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Forward10,
                    contentDescription = stringResource(R.string.audiotranscribe_seek_forward_10s_cd),
                    tint = Color.White,
                  )
                }
                PlaybackSpeedDropdownControl(
                  playbackSpeed = uiState.playbackSpeed,
                  expanded = showSpeedMenu,
                  onExpandedChange = { showSpeedMenu = it },
                  onPlaybackSpeedChanged = onPlaybackSpeedChanged,
                  onDarkOverlay = true,
                )
              }
              Text(
                text = SrtFormatter.formatUiTimestamp(totalMs),
                style =
                  MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = Color.White,
              )
            }
          }
        }

      // Compact floating status banner when video export continues with Settings closed.
      AnimatedVisibility(
        visible =
          !showSubtitleSettings &&
            (uiState.isExportingSubtitledVideo ||
              uiState.exportedSubtitledVideoUri != null ||
              uiState.subtitledVideoExportError != null),
        enter = fadeIn(),
        exit = fadeOut(),
        modifier =
          Modifier.align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 60.dp, start = 16.dp, end = 16.dp)
            .zIndex(5f),
      ) {
        FullscreenVideoExportStatusPill(
          isExporting = uiState.isExportingSubtitledVideo,
          progress = uiState.subtitledVideoExportProgress,
          exportedName = uiState.exportedSubtitledVideoName,
          exportedUri = uiState.exportedSubtitledVideoUri,
          errorMessage = uiState.subtitledVideoExportError,
          onCancelExport = onCancelSubtitledVideoExport,
          onOpenVideo = { uri -> openExportedVideo(context, uri) },
          onShareVideo = { uri ->
            shareExportedVideo(
              context,
              uri,
              context.getString(R.string.audiotranscribe_export_video_chooser_title),
            )
          },
          onDismissStatus = onClearSubtitledVideoExportStatus,
        )
      }

      AnimatedVisibility(
        visible = showSubtitleSettings,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier =
          Modifier.align(Alignment.TopEnd)
            .statusBarsPadding()
            .padding(top = 62.dp, end = 16.dp, start = 16.dp)
            .zIndex(5f),
      ) {
        FullscreenSubtitleSettingsPopup(
          settings = uiState.fullscreenSubtitleSettings,
          hasExportableSubtitles = hasExportableSubtitles,
          isExportingVideo = uiState.isExportingSubtitledVideo,
          exportProgress = uiState.subtitledVideoExportProgress,
          exportedVideoName = uiState.exportedSubtitledVideoName,
          exportedVideoUri = uiState.exportedSubtitledVideoUri,
          exportErrorMessage = uiState.subtitledVideoExportError,
          onSelectVisibility = onUpdateSubtitleVisibility,
          onSelectTextSize = onUpdateSubtitleTextSize,
          onSelectColor = onUpdateSubtitleColor,
          onSelectBackdropStyle = onUpdateSubtitleBackdropStyle,
          onSelectExportResolution = onUpdateExportResolution,
          onResetLayout = onResetSubtitleLayout,
          onExportVideo = {
            val highlightBg = wordHighlightPrimaryArgb
            val highlightFg = wordHighlightOnPrimaryArgb
            onExportSubtitledVideo(highlightBg, highlightFg)
          },
          onCancelExport = onCancelSubtitledVideoExport,
          onOpenExportedVideo = { uri -> openExportedVideo(context, uri) },
          onShareExportedVideo = { uri ->
            shareExportedVideo(
              context,
              uri,
              context.getString(R.string.audiotranscribe_export_video_chooser_title),
            )
          },
          onClearExportStatus = onClearSubtitledVideoExportStatus,
          onClose = { showSubtitleSettings = false },
        )
      }
    }
  }
}

@Composable
private fun FullscreenSubtitleOverlay(
  originalLine: String,
  translatedLine: String,
  activeWordTiming: TranscriptWordTiming?,
  settings: FullscreenSubtitleSettings,
  videoFrame: VideoFrameRect,
  metrics: SubtitleRenderMetrics,
  measuredBoxHeightPx: Float,
  showResizeChrome: Boolean,
  onMeasuredBoxHeightPx: (Float) -> Unit,
  onUpdateSubtitleSettings: ((FullscreenSubtitleSettings) -> FullscreenSubtitleSettings) -> Unit,
  onAdjustingChanged: (Boolean) -> Unit,
  onTap: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current
  val textColor = Color(settings.textColor.argb)
  val wordHighlightBg = MaterialTheme.colorScheme.primary
  val wordHighlightFg = MaterialTheme.colorScheme.onPrimary

  val currentFrame by rememberUpdatedState(videoFrame)
  val currentBoxWidthPx by rememberUpdatedState(metrics.boxWidthPx)
  val currentBoxHeightPx by rememberUpdatedState(measuredBoxHeightPx)
  val currentOnUpdate by rememberUpdatedState(onUpdateSubtitleSettings)
  val currentOnAdjusting by rememberUpdatedState(onAdjustingChanged)
  val currentOnTap by rememberUpdatedState(onTap)

  val boxWidthDp = with(density) { metrics.boxWidthPx.toDp() }
  val cornerRadiusDp = with(density) { metrics.cornerRadiusPx.toDp() }
  val hPadDp = with(density) { metrics.horizontalPaddingPx.toDp() }
  val vPadDp = with(density) { metrics.verticalPaddingPx.toDp() }
  val lineGapDp = with(density) { metrics.lineSpacingPx.toDp() }
  val origFontSp = with(density) { metrics.originalFontPx.toSp() }
  val origLineHeightSp = with(density) { (metrics.originalFontPx * 1.28f).toSp() }
  val transFontSp = with(density) { metrics.translatedFontPx.toSp() }
  val transLineHeightSp = with(density) { (metrics.translatedFontPx * 1.28f).toSp() }

  val isBackdropNone = settings.backdropStyle == FullscreenSubtitleBackdropStyle.NONE
  val textShadow =
    Shadow(
      color = Color.Black.copy(alpha = if (isBackdropNone) 0.98f else 0.9f),
      offset =
        Offset(
          metrics.shadowOffsetPx * if (isBackdropNone) 1.25f else 1f,
          metrics.shadowOffsetPx * if (isBackdropNone) 1.25f else 1f,
        ),
      blurRadius = metrics.shadowBlurPx * if (isBackdropNone) 1.45f else 1f,
    )
  val backdropColor =
    when (settings.backdropStyle) {
      FullscreenSubtitleBackdropStyle.DARK_PILL -> Color.Black.copy(alpha = 0.65f)
      FullscreenSubtitleBackdropStyle.HIGH_CONTRAST_BOX -> Color(0xF20A0C12)
      FullscreenSubtitleBackdropStyle.NONE -> Color.Transparent
    }
  val backdropCornerDp =
    when (settings.backdropStyle) {
      FullscreenSubtitleBackdropStyle.HIGH_CONTRAST_BOX -> cornerRadiusDp * 0.45f
      FullscreenSubtitleBackdropStyle.DARK_PILL,
      FullscreenSubtitleBackdropStyle.NONE -> cornerRadiusDp
    }
  val backdropBorder =
    when (settings.backdropStyle) {
      FullscreenSubtitleBackdropStyle.HIGH_CONTRAST_BOX ->
        BorderStroke(1.dp, Color.White.copy(alpha = 0.28f))
      FullscreenSubtitleBackdropStyle.DARK_PILL,
      FullscreenSubtitleBackdropStyle.NONE -> null
    }
  val origOutlinePx = (metrics.originalFontPx * 0.14f).coerceAtLeast(2.2f)
  val transOutlinePx = (metrics.translatedFontPx * 0.14f).coerceAtLeast(2.0f)

  Box(
    modifier =
      modifier
        .width(boxWidthDp)
        .wrapContentHeight()
        .onSizeChanged { size ->
          if (size.height > 0) {
            onMeasuredBoxHeightPx(size.height.toFloat())
          }
        }
        .then(
          if (showResizeChrome) {
            Modifier.border(
              width = 1.dp,
              color = Color.White.copy(alpha = 0.65f),
              shape = RoundedCornerShape(cornerRadiusDp),
            )
          } else {
            Modifier
          }
        )
        .pointerInput(Unit) {
          awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var movedOrZoomed = false
            var totalPan = Offset.Zero
            val touchSlop = viewConfiguration.touchSlop
            try {
              do {
                val event = awaitPointerEvent()
                val canceled = event.changes.any { it.isConsumed }
                if (!canceled) {
                  val zoomChange = event.calculateZoom()
                  val panChange = event.calculatePan()
                  totalPan += panChange
                  val isMultiTouch = event.changes.count { it.pressed } > 1
                  if (
                    !movedOrZoomed &&
                      (isMultiTouch ||
                        abs(zoomChange - 1f) > 0.01f ||
                        totalPan.getDistance() > touchSlop)
                  ) {
                    movedOrZoomed = true
                    currentOnAdjusting(true)
                  }
                  if (movedOrZoomed) {
                    val frame = currentFrame
                    val boxW = currentBoxWidthPx
                    val boxH = currentBoxHeightPx
                    if (panChange != Offset.Zero || abs(zoomChange - 1f) > 0.001f) {
                      currentOnUpdate { latest ->
                        var updated =
                          if (panChange != Offset.Zero) {
                            applySubtitleDragPan(
                              settings = latest,
                              frame = frame,
                              boxWidthPx = boxW,
                              boxHeightPx = boxH,
                              panX = panChange.x,
                              panY = panChange.y,
                            )
                          } else {
                            latest
                          }
                        if (abs(zoomChange - 1f) > 0.001f) {
                          updated =
                            applySubtitlePinchZoom(
                              settings = updated,
                              frame = frame,
                              boxHeightPx = boxH,
                              zoomFactor = zoomChange,
                            )
                        }
                        updated
                      }
                    }
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                  }
                }
              } while (event.changes.any { it.pressed })
              if (!movedOrZoomed) {
                currentOnTap()
              }
            } finally {
              if (movedOrZoomed) {
                currentOnAdjusting(false)
              }
            }
          }
        },
  ) {
    Surface(
      color = backdropColor,
      shape = RoundedCornerShape(backdropCornerDp),
      border = backdropBorder,
      modifier = Modifier.align(Alignment.Center),
    ) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(lineGapDp),
        modifier = Modifier.padding(horizontal = hPadDp, vertical = vPadDp),
      ) {
        if (originalLine.isNotEmpty()) {
          val annotatedOriginal =
            remember(originalLine, activeWordTiming, wordHighlightBg, wordHighlightFg) {
              buildWordHighlightedAnnotatedString(
                text = originalLine,
                query = "",
                searchHighlightBg = Color.Transparent,
                searchHighlightFg = Color.Transparent,
                activeWordTiming = activeWordTiming,
                wordHighlightBg = wordHighlightBg,
                wordHighlightFg = wordHighlightFg,
              )
            }
          Box(contentAlignment = Alignment.Center) {
            if (isBackdropNone) {
              Text(
                text = originalLine,
                style =
                  MaterialTheme.typography.bodyLarge.copy(
                    fontSize = origFontSp,
                    lineHeight = origLineHeightSp,
                    fontWeight = FontWeight.Medium,
                    drawStyle =
                      Stroke(
                        width = origOutlinePx,
                        join = StrokeJoin.Round,
                        cap = StrokeCap.Round,
                      ),
                  ),
                color = Color.Black.copy(alpha = 0.92f),
                textAlign = TextAlign.Center,
              )
            }
            Text(
              text = annotatedOriginal,
              style =
                MaterialTheme.typography.bodyLarge.copy(
                  fontSize = origFontSp,
                  lineHeight = origLineHeightSp,
                  fontWeight = FontWeight.Medium,
                  shadow = textShadow,
                ),
              color = textColor,
              textAlign = TextAlign.Center,
            )
          }
        }
        if (translatedLine.isNotEmpty()) {
          Box(contentAlignment = Alignment.Center) {
            if (isBackdropNone) {
              Text(
                text = translatedLine,
                style =
                  MaterialTheme.typography.bodyMedium.copy(
                    fontSize = transFontSp,
                    lineHeight = transLineHeightSp,
                    fontWeight = FontWeight.Normal,
                    drawStyle =
                      Stroke(
                        width = transOutlinePx,
                        join = StrokeJoin.Round,
                        cap = StrokeCap.Round,
                      ),
                  ),
                color = Color.Black.copy(alpha = 0.92f),
                textAlign = TextAlign.Center,
              )
            }
            Text(
              text = translatedLine,
              style =
                MaterialTheme.typography.bodyMedium.copy(
                  fontSize = transFontSp,
                  lineHeight = transLineHeightSp,
                  fontWeight = FontWeight.Normal,
                  shadow = textShadow,
                ),
              color = textColor.copy(alpha = 0.94f),
              textAlign = TextAlign.Center,
            )
          }
        }
      }
    }

    if (showResizeChrome) {
      Box(
        contentAlignment = Alignment.BottomEnd,
        modifier =
          Modifier.align(Alignment.BottomEnd)
            .size(32.dp)
            .pointerInput(Unit) {
              detectDragGestures(
                onDragStart = { currentOnAdjusting(true) },
                onDragEnd = { currentOnAdjusting(false) },
                onDragCancel = { currentOnAdjusting(false) },
                onDrag = { change, dragAmount ->
                  change.consume()
                  val frame = currentFrame
                  val boxH = currentBoxHeightPx
                  currentOnUpdate { latest ->
                    applySubtitleCornerDrag(
                      settings = latest,
                      frame = frame,
                      currentBoxHeightPx = boxH,
                      deltaX = dragAmount.x,
                      deltaY = dragAmount.y,
                    )
                  }
                },
              )
            }
            .padding(3.dp),
      ) {
        Surface(
          color = Color.Black.copy(alpha = 0.72f),
          shape = CircleShape,
          border = BorderStroke(1.dp, Color.White.copy(alpha = 0.85f)),
          modifier = Modifier.size(20.dp),
        ) {
          Canvas(modifier = Modifier.fillMaxSize().padding(4.dp)) {
            val stroke = 2.dp.toPx()
            drawLine(
              color = Color.White,
              start = Offset(size.width * 0.25f, size.height * 0.9f),
              end = Offset(size.width * 0.9f, size.height * 0.9f),
              strokeWidth = stroke,
              cap = StrokeCap.Round,
            )
            drawLine(
              color = Color.White,
              start = Offset(size.width * 0.9f, size.height * 0.25f),
              end = Offset(size.width * 0.9f, size.height * 0.9f),
              strokeWidth = stroke,
              cap = StrokeCap.Round,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun FullscreenVideoExportStatusPill(
  isExporting: Boolean,
  progress: Float,
  exportedName: String?,
  exportedUri: String?,
  errorMessage: String?,
  onCancelExport: () -> Unit,
  onOpenVideo: (String) -> Unit,
  onShareVideo: (String) -> Unit,
  onDismissStatus: () -> Unit,
) {
  Surface(
    color = Color(0xFF1A1C23).copy(alpha = 0.92f),
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
    modifier = Modifier.widthIn(max = 460.dp),
  ) {
    when {
      isExporting -> {
        val pct = (progress * 100f).roundToInt().coerceIn(0, 100)
        Column(
          verticalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text =
                if (pct > 0) stringResource(R.string.audiotranscribe_export_video_progress, pct)
                else stringResource(R.string.audiotranscribe_export_video_preparing),
              style = MaterialTheme.typography.labelMedium,
              color = Color.White,
              modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onCancelExport, contentPadding = PaddingValues(horizontal = 8.dp)) {
              Text(
                text = stringResource(R.string.audiotranscribe_export_video_cancel),
                color = MaterialTheme.colorScheme.error,
              )
            }
          }
          LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
          )
        }
      }
      exportedUri != null && exportedName != null -> {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
          Text(
            text = stringResource(R.string.audiotranscribe_export_video_saved, exportedName),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
          TextButton(
            onClick = { onOpenVideo(exportedUri) },
            contentPadding = PaddingValues(horizontal = 8.dp),
          ) {
            Text(text = stringResource(R.string.audiotranscribe_export_video_open))
          }
          TextButton(
            onClick = { onShareVideo(exportedUri) },
            contentPadding = PaddingValues(horizontal = 8.dp),
          ) {
            Text(text = stringResource(R.string.audiotranscribe_export_video_share))
          }
          IconButton(onClick = onDismissStatus, modifier = Modifier.size(28.dp)) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = stringResource(R.string.close),
              tint = Color.White.copy(alpha = 0.78f),
              modifier = Modifier.size(16.dp),
            )
          }
        }
      }
      errorMessage != null -> {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
          Text(
            text = stringResource(R.string.audiotranscribe_export_video_failed, errorMessage),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.error,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
          IconButton(onClick = onDismissStatus, modifier = Modifier.size(28.dp)) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = stringResource(R.string.close),
              tint = Color.White.copy(alpha = 0.78f),
              modifier = Modifier.size(16.dp),
            )
          }
        }
      }
    }
  }
}

private fun openExportedVideo(context: Context, uriString: String) {
  val uri = Uri.parse(uriString)
  val intent =
    Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, "video/mp4")
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
  runCatching { context.startActivity(intent) }.onFailure {
    Toast.makeText(
      context,
      it.localizedMessage ?: "No video player available",
      Toast.LENGTH_SHORT,
    ).show()
  }
}

private fun shareExportedVideo(context: Context, uriString: String, chooserTitle: String) {
  val uri = Uri.parse(uriString)
  val sendIntent =
    Intent(Intent.ACTION_SEND).apply {
      type = "video/mp4"
      putExtra(Intent.EXTRA_STREAM, uri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
  val chooser =
    Intent.createChooser(sendIntent, chooserTitle).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
  runCatching { context.startActivity(chooser) }
}

@Composable
private fun FullscreenSubtitleSettingsPopup(
  settings: FullscreenSubtitleSettings,
  hasExportableSubtitles: Boolean,
  isExportingVideo: Boolean,
  exportProgress: Float,
  exportedVideoName: String?,
  exportedVideoUri: String?,
  exportErrorMessage: String?,
  onSelectVisibility: (FullscreenSubtitleVisibility) -> Unit,
  onSelectTextSize: (FullscreenSubtitleTextSize) -> Unit,
  onSelectColor: (FullscreenSubtitleColor) -> Unit,
  onSelectBackdropStyle: (FullscreenSubtitleBackdropStyle) -> Unit,
  onSelectExportResolution: (SubtitledVideoExportResolution) -> Unit,
  onResetLayout: () -> Unit,
  onExportVideo: () -> Unit,
  onCancelExport: () -> Unit,
  onOpenExportedVideo: (String) -> Unit,
  onShareExportedVideo: (String) -> Unit,
  onClearExportStatus: () -> Unit,
  onClose: () -> Unit,
) {
  Surface(
    color = Color(0xFF1A1C23).copy(alpha = 0.95f),
    shape = RoundedCornerShape(16.dp),
    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
    modifier =
      Modifier.widthIn(max = 360.dp)
        .heightIn(max = 540.dp)
        .clickable(
          indication = null,
          interactionSource = remember { MutableInteractionSource() },
        ) {},
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(12.dp),
      modifier = Modifier.verticalScroll(rememberScrollState()).padding(14.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = stringResource(R.string.audiotranscribe_subtitle_settings_title),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
          color = Color.White,
        )
        IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.close),
            tint = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.size(18.dp),
          )
        }
      }

      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = stringResource(R.string.audiotranscribe_subtitle_visibility_label),
          style = MaterialTheme.typography.labelMedium,
          color = Color.White.copy(alpha = 0.78f),
        )
        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
          val visibilityOptions =
            listOf(
              FullscreenSubtitleVisibility.BOTH to R.string.audiotranscribe_subtitle_visibility_both,
              FullscreenSubtitleVisibility.ORIGINAL_ONLY to
                R.string.audiotranscribe_subtitle_visibility_transcribed,
              FullscreenSubtitleVisibility.TRANSLATED_ONLY to
                R.string.audiotranscribe_subtitle_visibility_translated,
              FullscreenSubtitleVisibility.HIDDEN to R.string.audiotranscribe_subtitle_visibility_hidden,
            )
          visibilityOptions.forEach { (option, labelRes) ->
            FilterChip(
              selected = settings.visibility == option,
              onClick = { onSelectVisibility(option) },
              label = { Text(text = stringResource(labelRes), maxLines = 1) },
              colors =
                FilterChipDefaults.filterChipColors(
                  containerColor = Color.White.copy(alpha = 0.08f),
                  labelColor = Color.White,
                  selectedContainerColor = MaterialTheme.colorScheme.primary,
                  selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
          }
        }
      }

      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = stringResource(R.string.audiotranscribe_subtitle_size_label),
          style = MaterialTheme.typography.labelMedium,
          color = Color.White.copy(alpha = 0.78f),
        )
        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
          val sizeOptions =
            listOf(
              FullscreenSubtitleTextSize.SMALL to R.string.audiotranscribe_subtitle_size_small,
              FullscreenSubtitleTextSize.MEDIUM to R.string.audiotranscribe_subtitle_size_medium,
              FullscreenSubtitleTextSize.LARGE to R.string.audiotranscribe_subtitle_size_large,
              FullscreenSubtitleTextSize.EXTRA_LARGE to
                R.string.audiotranscribe_subtitle_size_extra_large,
            )
          sizeOptions.forEach { (option, labelRes) ->
            FilterChip(
              selected = settings.textSize == option,
              onClick = { onSelectTextSize(option) },
              label = { Text(text = stringResource(labelRes), maxLines = 1) },
              colors =
                FilterChipDefaults.filterChipColors(
                  containerColor = Color.White.copy(alpha = 0.08f),
                  labelColor = Color.White,
                  selectedContainerColor = MaterialTheme.colorScheme.primary,
                  selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
          }
        }
      }

      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = stringResource(R.string.audiotranscribe_subtitle_color_label),
          style = MaterialTheme.typography.labelMedium,
          color = Color.White.copy(alpha = 0.78f),
        )
        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
          val colorOptions =
            listOf(
              FullscreenSubtitleColor.WHITE to R.string.audiotranscribe_subtitle_color_white,
              FullscreenSubtitleColor.YELLOW to R.string.audiotranscribe_subtitle_color_yellow,
              FullscreenSubtitleColor.CYAN to R.string.audiotranscribe_subtitle_color_cyan,
              FullscreenSubtitleColor.GREEN to R.string.audiotranscribe_subtitle_color_green,
            )
          colorOptions.forEach { (option, labelRes) ->
            val swatchColor = Color(option.argb)
            FilterChip(
              selected = settings.textColor == option,
              onClick = { onSelectColor(option) },
              leadingIcon = {
                Box(
                  modifier =
                    Modifier.size(12.dp)
                      .clip(CircleShape)
                      .background(swatchColor)
                      .border(1.dp, Color.White.copy(alpha = 0.65f), CircleShape)
                )
              },
              label = { Text(text = stringResource(labelRes), maxLines = 1) },
              colors =
                FilterChipDefaults.filterChipColors(
                  containerColor = Color.White.copy(alpha = 0.08f),
                  labelColor = Color.White,
                  selectedContainerColor = MaterialTheme.colorScheme.primary,
                  selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
          }
        }
      }

      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = stringResource(R.string.audiotranscribe_subtitle_backdrop_label),
          style = MaterialTheme.typography.labelMedium,
          color = Color.White.copy(alpha = 0.78f),
        )
        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
          val backdropOptions =
            listOf(
              FullscreenSubtitleBackdropStyle.NONE to
                R.string.audiotranscribe_subtitle_backdrop_none,
              FullscreenSubtitleBackdropStyle.DARK_PILL to
                R.string.audiotranscribe_subtitle_backdrop_dark_pill,
              FullscreenSubtitleBackdropStyle.HIGH_CONTRAST_BOX to
                R.string.audiotranscribe_subtitle_backdrop_high_contrast,
            )
          backdropOptions.forEach { (option, labelRes) ->
            FilterChip(
              selected = settings.backdropStyle == option,
              onClick = { onSelectBackdropStyle(option) },
              label = { Text(text = stringResource(labelRes), maxLines = 1) },
              colors =
                FilterChipDefaults.filterChipColors(
                  containerColor = Color.White.copy(alpha = 0.08f),
                  labelColor = Color.White,
                  selectedContainerColor = MaterialTheme.colorScheme.primary,
                  selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
          }
        }
      }

      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
          text = stringResource(R.string.audiotranscribe_subtitle_drag_hint),
          style = MaterialTheme.typography.labelSmall,
          color = Color.White.copy(alpha = 0.70f),
        )
        OutlinedButton(
          onClick = onResetLayout,
          enabled = settings.hasCustomLayout && !isExportingVideo,
          border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = stringResource(R.string.audiotranscribe_subtitle_reset_layout),
            color =
              if (settings.hasCustomLayout && !isExportingVideo) Color.White
              else Color.White.copy(alpha = 0.42f),
          )
        }
      }

      HorizontalDivider(color = Color.White.copy(alpha = 0.14f))

      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = stringResource(R.string.audiotranscribe_export_video_label),
          style = MaterialTheme.typography.labelMedium,
          color = Color.White.copy(alpha = 0.78f),
        )

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = stringResource(R.string.audiotranscribe_export_resolution_label),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.68f),
          )
          Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          ) {
            val resOptions =
              listOf(
                SubtitledVideoExportResolution.ORIGINAL to
                  R.string.audiotranscribe_export_resolution_original,
                SubtitledVideoExportResolution.FAST_720P to
                  R.string.audiotranscribe_export_resolution_720p_fast,
              )
            resOptions.forEach { (option, labelRes) ->
              FilterChip(
                selected = settings.exportResolution == option,
                onClick = { onSelectExportResolution(option) },
                enabled = !isExportingVideo,
                label = { Text(text = stringResource(labelRes), maxLines = 1) },
                colors =
                  FilterChipDefaults.filterChipColors(
                    containerColor = Color.White.copy(alpha = 0.08f),
                    labelColor = Color.White,
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                  ),
              )
            }
          }
        }

        if (isExportingVideo) {
          val pct = (exportProgress * 100f).roundToInt().coerceIn(0, 100)
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text =
                  if (pct > 0) stringResource(R.string.audiotranscribe_export_video_progress, pct)
                  else stringResource(R.string.audiotranscribe_export_video_preparing),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
              )
              TextButton(onClick = onCancelExport) {
                Text(
                  text = stringResource(R.string.audiotranscribe_export_video_cancel),
                  color = MaterialTheme.colorScheme.error,
                )
              }
            }
            LinearProgressIndicator(
              progress = { exportProgress.coerceIn(0f, 1f) },
              modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
            )
          }
        } else {
          Button(
            onClick = onExportVideo,
            enabled = hasExportableSubtitles,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Icon(
              imageVector = Icons.Rounded.Download,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = stringResource(R.string.audiotranscribe_export_video_button))
          }
          if (!hasExportableSubtitles) {
            Text(
              text = stringResource(R.string.audiotranscribe_export_video_no_subtitles),
              style = MaterialTheme.typography.labelSmall,
              color = Color.White.copy(alpha = 0.56f),
            )
          }
        }

        if (exportedVideoUri != null && exportedVideoName != null && !isExportingVideo) {
          Surface(
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              verticalArrangement = Arrangement.spacedBy(4.dp),
              modifier = Modifier.padding(10.dp),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text =
                    stringResource(R.string.audiotranscribe_export_video_saved, exportedVideoName),
                  style = MaterialTheme.typography.labelSmall,
                  color = Color.White,
                  modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClearExportStatus, modifier = Modifier.size(24.dp)) {
                  Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.close),
                    tint = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.size(14.dp),
                  )
                }
              }
              Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
              ) {
                FilledTonalButton(
                  onClick = { onOpenExportedVideo(exportedVideoUri) },
                  contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                  modifier = Modifier.weight(1f),
                ) {
                  Text(text = stringResource(R.string.audiotranscribe_export_video_open))
                }
                OutlinedButton(
                  onClick = { onShareExportedVideo(exportedVideoUri) },
                  border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                  contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                  modifier = Modifier.weight(1f),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(15.dp),
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    text = stringResource(R.string.audiotranscribe_export_video_share),
                    color = Color.White,
                  )
                }
              }
            }
          }
        }

        if (exportErrorMessage != null && !isExportingVideo) {
          Surface(
            color = MaterialTheme.colorScheme.error.copy(alpha = 0.16f),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              modifier = Modifier.padding(10.dp),
            ) {
              Text(
                text =
                  stringResource(R.string.audiotranscribe_export_video_failed, exportErrorMessage),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
              )
              IconButton(onClick = onClearExportStatus, modifier = Modifier.size(24.dp)) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = stringResource(R.string.close),
                  tint = Color.White.copy(alpha = 0.72f),
                  modifier = Modifier.size(14.dp),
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
private fun formatActiveAsrLanguageSummary(
  uiState: AudioTranscribeTranslationUiState,
  activeAsrLang: Language? = resolveSelectedAsrLanguage(uiState),
): String {
  val isAutoDetectOnly = uiState.asrLanguageControlMode == AsrLanguageControlMode.AUTO_DETECT_ONLY
  val isAutoOrForced = uiState.asrLanguageControlMode == AsrLanguageControlMode.AUTO_OR_FORCED
  val isAuto =
    isAutoDetectOnly || (isAutoOrForced && AsrDefaults.isAutoDetectLanguageCode(uiState.asrLanguageCode))
  return when {
    isAuto -> stringResource(R.string.asr_language_auto_detect)
    isAutoOrForced && activeAsrLang != null ->
      stringResource(
        R.string.audiotranscribe_force_language_label,
        getLanguageName(activeAsrLang),
      )
    activeAsrLang != null -> getLanguageName(activeAsrLang)
    else -> uiState.asrLanguageCode
  }
}

private fun resolveSelectedAsrLanguage(uiState: AudioTranscribeTranslationUiState): Language? {
  return uiState.availableAsrLanguages.firstOrNull {
    it.toLocale().toLanguageTag().equals(uiState.asrLanguageCode, ignoreCase = true)
  } ?: uiState.availableAsrLanguages.firstOrNull()
}

@Composable
private fun SetupAndControlsCard(
  uiState: AudioTranscribeTranslationUiState,
  isExpanded: Boolean,
  onToggleExpand: () -> Unit,
  onPickAudio: () -> Unit,
  onChooseAsrModel: () -> Unit,
  onAsrLanguageCodeSelected: (String) -> Unit,
  onShowAutoDetectOnlyInfo: () -> Unit,
  onSwitchToForcingAsrModel: (com.google.ai.edge.gallery.data.Model) -> Unit,
  onSwitchToSystemDefaultAsr: () -> Unit,
  onTranslationToggle: (Boolean) -> Unit,
  onStreamingTranslationToggle: (Boolean) -> Unit,
  onSelectAiModel: (com.google.ai.edge.gallery.data.Model?) -> Unit,
  onChooseAiModelFromManager: () -> Unit,
  onOpenTargetLanguageSheet: () -> Unit,
  onStartTranscription: () -> Unit,
  onTranslateBlocks: () -> Unit,
  onCancel: () -> Unit,
) {
  var showAsrLangMenu by remember { mutableStateOf(false) }
  var showAiModelMenu by remember { mutableStateOf(false) }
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
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          verticalAlignment = Alignment.Top,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.weight(1f).clickable(enabled = !uiState.isBusy) { onPickAudio() },
        ) {
          Box(
            contentAlignment = Alignment.Center,
            modifier =
              Modifier.size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
          ) {
            Icon(
              imageVector = if (uiState.isVideoFile) Icons.Rounded.VideoFile else Icons.Rounded.AudioFile,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.size(22.dp),
            )
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text =
                if (uiState.selectedAudioUri != null) uiState.selectedAudioName
                else stringResource(R.string.audiotranscribe_pick_audio_title),
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
            val langSummary = formatActiveAsrLanguageSummary(uiState)
            Text(
              text =
                if (uiState.selectedAudioUri != null && uiState.fileDurationMs > 0L) {
                  "${SrtFormatter.formatUiTimestamp(uiState.fileDurationMs)} • ${uiState.asrModelName} • $langSummary"
                } else {
                  stringResource(R.string.audiotranscribe_pick_audio_subtitle)
                },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 4,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        if (uiState.segments.isNotEmpty() || uiState.selectedAudioUri != null) {
          IconButton(onClick = onToggleExpand, modifier = Modifier.size(32.dp)) {
            Icon(
              imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
              contentDescription = null,
            )
          }
        }
      }

      FilledTonalButton(
        onClick = onPickAudio,
        enabled = !uiState.isBusy,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Icon(
          imageVector = if (uiState.isVideoFile) Icons.Rounded.VideoFile else Icons.Rounded.AudioFile,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
          text =
            if (uiState.selectedAudioUri != null) {
              stringResource(R.string.audiotranscribe_change_file)
            } else {
              stringResource(R.string.audiotranscribe_select_file)
            },
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }

      AnimatedVisibility(visible = isExpanded) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

          // ASR Engine + optional spoken language row
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = MaterialTheme.colorScheme.surfaceContainer,
              modifier = Modifier.weight(1f).clickable(enabled = !uiState.isBusy) {
                onChooseAsrModel()
              },
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
              ) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(statusDotColor))
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = stringResource(R.string.audiotranscribe_asr_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  Text(
                    text = uiState.asrModelName.ifBlank { "ASR" },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                  if (uiState.asrSupportsWordTimestamps) {
                    Text(
                      text = stringResource(R.string.audiotranscribe_word_sync_badge),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.primary,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }
              }
            }

            Box {
              val isAutoDetectOnly =
                uiState.asrLanguageControlMode == AsrLanguageControlMode.AUTO_DETECT_ONLY
              val isAutoOrForced =
                uiState.asrLanguageControlMode == AsrLanguageControlMode.AUTO_OR_FORCED
              val isAuto =
                isAutoDetectOnly ||
                  (isAutoOrForced && AsrDefaults.isAutoDetectLanguageCode(uiState.asrLanguageCode))
              val activeAsrLang = resolveSelectedAsrLanguage(uiState)
              val activeLabel = formatActiveAsrLanguageSummary(uiState, activeAsrLang)
              val highlightForced = !isAuto && isAutoOrForced
              Surface(
                shape = RoundedCornerShape(12.dp),
                color =
                  if (highlightForced) {
                    MaterialTheme.colorScheme.secondaryContainer
                  } else {
                    MaterialTheme.colorScheme.surfaceContainer
                  },
                modifier = Modifier.clickable(enabled = !uiState.isBusy) { showAsrLangMenu = true },
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  modifier =
                    Modifier.widthIn(max = 180.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                  Column {
                    Text(
                      text = stringResource(R.string.audiotranscribe_asr_language_label),
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                      text = activeLabel,
                      style = MaterialTheme.typography.bodySmall,
                      fontWeight = FontWeight.Medium,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                      color =
                        if (highlightForced) {
                          MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                          MaterialTheme.colorScheme.onSurface
                        },
                    )
                  }
                  Spacer(Modifier.width(4.dp))
                  Icon(
                    Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                  )
                }
              }
              DropdownMenu(
                expanded = showAsrLangMenu,
                onDismissRequest = { showAsrLangMenu = false },
              ) {
                if (isAutoDetectOnly) {
                  DropdownMenuItem(
                    text = {
                      Column {
                        Text(
                          text = stringResource(R.string.asr_language_auto_detect),
                          fontWeight = FontWeight.Medium,
                        )
                        Text(
                          text =
                            stringResource(
                              R.string.audiotranscribe_asr_auto_detect_runtime_hint,
                              uiState.asrModelName.ifBlank { "This model" },
                            ),
                          style = MaterialTheme.typography.bodySmall,
                          color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                      }
                    },
                    trailingIcon = {
                      Icon(
                        Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                      )
                    },
                    onClick = {
                      showAsrLangMenu = false
                      onShowAutoDetectOnlyInfo()
                    },
                  )
                  HorizontalDivider()
                  uiState.quickSwitchForcingAsrModels.forEach { forcingModel ->
                    DropdownMenuItem(
                      text = {
                        Text(
                          stringResource(
                            R.string.audiotranscribe_switch_to_forcing_model,
                            forcingModel.name,
                          )
                        )
                      },
                      onClick = {
                        showAsrLangMenu = false
                        onSwitchToForcingAsrModel(forcingModel)
                      },
                    )
                  }
                  DropdownMenuItem(
                    text = {
                      Text(
                        stringResource(
                          R.string.audiotranscribe_switch_to_forcing_model,
                          stringResource(R.string.asr_engine_system_default),
                        )
                      )
                    },
                    onClick = {
                      showAsrLangMenu = false
                      onSwitchToSystemDefaultAsr()
                    },
                  )
                  HorizontalDivider()
                  DropdownMenuItem(
                    text = { Text(stringResource(R.string.livechat_switch_asr_model_button)) },
                    onClick = {
                      showAsrLangMenu = false
                      onChooseAsrModel()
                    },
                  )
                } else {
                  if (isAutoOrForced) {
                    DropdownMenuItem(
                      text = { Text(stringResource(R.string.asr_language_auto_detect)) },
                      trailingIcon = {
                        if (isAuto) {
                          Icon(
                            Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                          )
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
                    val isCurrentForced =
                      !isAuto && tag.equals(uiState.asrLanguageCode, ignoreCase = true)
                    DropdownMenuItem(
                      text = {
                        Text(
                          if (isAutoOrForced) {
                            stringResource(
                              R.string.audiotranscribe_force_language_label,
                              getLanguageName(lang),
                            )
                          } else {
                            getLanguageName(lang)
                          }
                        )
                      },
                      trailingIcon = {
                        if (isCurrentForced) {
                          Icon(
                            Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                          )
                        }
                      },
                      onClick = {
                        showAsrLangMenu = false
                        onAsrLanguageCodeSelected(tag)
                      },
                    )
                  }
                  HorizontalDivider()
                  DropdownMenuItem(
                    text = { Text(stringResource(R.string.livechat_switch_asr_model_button)) },
                    onClick = {
                      showAsrLangMenu = false
                      onChooseAsrModel()
                    },
                  )
                }
              }
            }
          }

          // Optional AI Translation Switch + Model + Target Language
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
                text = stringResource(R.string.audiotranscribe_translate_toggle),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
              )
            }
            Switch(
              checked = uiState.translationEnabled,
              onCheckedChange = onTranslationToggle,
              enabled = !uiState.isBusy,
            )
          }

          AnimatedVisibility(visible = uiState.translationEnabled) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                      Modifier.fillMaxWidth().clickable(enabled = !uiState.isBusy) {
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
                          text = stringResource(R.string.audiotranscribe_ai_model_label),
                          style = MaterialTheme.typography.labelSmall,
                          color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                          text =
                            uiState.selectedAiModel?.let { it.displayName.ifEmpty { it.name } }
                              ?: stringResource(R.string.audiotranscribe_ai_model_none),
                          style = MaterialTheme.typography.bodySmall,
                          fontWeight = FontWeight.Medium,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                        )
                      }
                      if (uiState.isInitializingAiModel) {
                        CircularProgressIndicator(
                          strokeWidth = 2.dp,
                          modifier = Modifier.size(16.dp),
                        )
                      } else {
                        Icon(
                          Icons.Rounded.ExpandMore,
                          contentDescription = null,
                          modifier = Modifier.size(18.dp),
                        )
                      }
                    }
                  }
                  DropdownMenu(
                    expanded = showAiModelMenu,
                    onDismissRequest = { showAiModelMenu = false },
                  ) {
                    DropdownMenuItem(
                      text = { Text(stringResource(R.string.audiotranscribe_ai_model_none)) },
                      onClick = {
                        showAiModelMenu = false
                        onSelectAiModel(null)
                      },
                    )
                    uiState.availableAiModels.forEach { aiModel ->
                      DropdownMenuItem(
                        text = { Text(aiModel.displayName.ifEmpty { aiModel.name }) },
                        trailingIcon = {
                          if (aiModel.name == uiState.selectedAiModel?.name) {
                            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                          }
                        },
                        onClick = {
                          showAiModelMenu = false
                          onSelectAiModel(aiModel)
                        },
                      )
                    }
                  }
                }

                Surface(
                  shape = RoundedCornerShape(12.dp),
                  color = MaterialTheme.colorScheme.surfaceContainer,
                  modifier =
                    Modifier.weight(1f).clickable(enabled = !uiState.isBusy) {
                      onOpenTargetLanguageSheet()
                    },
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                  ) {
                    Column(modifier = Modifier.weight(1f)) {
                      Text(
                        text = stringResource(R.string.audiotranscribe_target_language_label),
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
                    Icon(
                      Icons.Rounded.ExpandMore,
                      contentDescription = null,
                      modifier = Modifier.size(18.dp),
                    )
                  }
                }
              }

              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
              ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                  Text(
                    text = stringResource(R.string.audiotranscribe_streaming_translation_toggle),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                  )
                  Text(
                    text = stringResource(R.string.audiotranscribe_streaming_translation_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                Switch(
                  checked = uiState.streamingTranslationEnabled,
                  onCheckedChange = onStreamingTranslationToggle,
                  enabled = !uiState.isBusy,
                )
              }
            }
          }

          // Primary CTAs (each action in its own dedicated row)
          Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            if (uiState.isBusy) {
              OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
              ) {
                Text(stringResource(R.string.audiotranscribe_cancel_button))
              }
            } else {
              Button(
                onClick = onStartTranscription,
                enabled =
                  uiState.selectedAudioUri != null &&
                    uiState.asrReadiness != SpeechEngineReadiness.ERROR,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Icon(
                  imageVector = Icons.Rounded.GraphicEq,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                  text =
                    if (uiState.segments.isEmpty()) {
                      stringResource(R.string.audiotranscribe_start_button)
                    } else {
                      stringResource(R.string.audiotranscribe_retranscribe_button)
                    }
                )
              }

              if (
                uiState.segments.isNotEmpty() &&
                  uiState.translationEnabled &&
                  uiState.selectedAiModel != null
              ) {
                FilledTonalButton(
                  onClick = onTranslateBlocks,
                  shape = RoundedCornerShape(14.dp),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Translate,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                  )
                  Spacer(Modifier.width(8.dp))
                  Text(stringResource(R.string.audiotranscribe_translate_now_button))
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
private fun ProgressStatusBanner(
  uiState: AudioTranscribeTranslationUiState,
  onCancel: () -> Unit,
) {
  Surface(
    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
    shape = RoundedCornerShape(14.dp),
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
  ) {
    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        val statusLabel =
          when (uiState.phase) {
            AudioTranscribePhase.PREPARING_ASR ->
              stringResource(R.string.audiotranscribe_status_preparing_asr)
            AudioTranscribePhase.TRANSLATING ->
              if (uiState.isInitializingAiModel) {
                stringResource(R.string.audiotranscribe_preparing_ai_model)
              } else {
                stringResource(
                  R.string.audiotranscribe_status_translating,
                  uiState.translatedSegmentCount,
                  uiState.segments.size,
                )
              }
            else ->
              if (
                uiState.translationEnabled &&
                  uiState.streamingTranslationEnabled &&
                  uiState.translatedSegmentCount > 0
              ) {
                stringResource(
                  R.string.audiotranscribe_status_transcribing_streaming,
                  SrtFormatter.formatUiTimestamp(uiState.processedDurationMs),
                  SrtFormatter.formatUiTimestamp(uiState.fileDurationMs),
                  uiState.segments.size,
                  uiState.translatedSegmentCount,
                )
              } else {
                stringResource(
                  R.string.audiotranscribe_status_transcribing,
                  SrtFormatter.formatUiTimestamp(uiState.processedDurationMs),
                  SrtFormatter.formatUiTimestamp(uiState.fileDurationMs),
                  uiState.segments.size,
                )
              }
          }
        Text(
          text = statusLabel,
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
          Text(stringResource(R.string.audiotranscribe_cancel_button))
        }
      }
      Spacer(Modifier.height(4.dp))
      if (uiState.phase == AudioTranscribePhase.PREPARING_ASR || uiState.isInitializingAiModel) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(CircleShape))
      } else {
        LinearProgressIndicator(
          progress = { uiState.progressFraction.coerceIn(0f, 1f) },
          modifier = Modifier.fillMaxWidth().clip(CircleShape),
        )
      }
    }
  }
}

@Composable
private fun TranscriptToolbar(
  uiState: AudioTranscribeTranslationUiState,
  matchCount: Int,
  isVideoAvailable: Boolean,
  showVideoPreview: Boolean,
  onSearchQueryChanged: (String) -> Unit,
  onViewModeSelected: (TranscriptViewMode) -> Unit,
  onToggleReaderMode: () -> Unit,
  onOpenExportSheet: () -> Unit,
  onToggleVideoPreview: () -> Unit,
) {
  var showDisplayStyleMenu by remember { mutableStateOf(false) }

  Column(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    AnimatedVisibility(visible = !uiState.isReaderMode) {
      OutlinedTextField(
        value = uiState.searchQuery,
        onValueChange = onSearchQueryChanged,
        singleLine = true,
        placeholder = { Text(stringResource(R.string.audiotranscribe_search_placeholder)) },
        leadingIcon = {
          Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
        },
        trailingIcon = {
          if (uiState.searchQuery.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Text(
                text = "$matchCount",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              IconButton(onClick = { onSearchQueryChanged("") }) {
                Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
              }
            }
          }
        },
        shape = RoundedCornerShape(14.dp),
        colors =
          OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
          ),
        modifier = Modifier.fillMaxWidth(),
      )
    }

    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) {
      FilterChip(
        selected = uiState.isReaderMode,
        onClick = onToggleReaderMode,
        leadingIcon = {
          Icon(
            imageVector = Icons.Rounded.MenuBook,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
          )
        },
        label = { Text(stringResource(R.string.audiotranscribe_reader_mode)) },
        colors =
          FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
          ),
        border =
          FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = uiState.isReaderMode,
            selectedBorderColor = MaterialTheme.colorScheme.primary,
            selectedBorderWidth = 1.5.dp,
          ),
      )

      Box {
        FilterChip(
          selected = false,
          onClick = { showDisplayStyleMenu = true },
          leadingIcon = {
            Icon(
              imageVector = Icons.Rounded.Subtitles,
              contentDescription = null,
              modifier = Modifier.size(16.dp),
            )
          },
          trailingIcon = {
            Icon(
              imageVector = Icons.Rounded.ExpandMore,
              contentDescription = null,
              modifier = Modifier.size(16.dp),
            )
          },
          label = { Text(stringResource(R.string.audiotranscribe_text_display_style)) },
        )

        DropdownMenu(
          expanded = showDisplayStyleMenu,
          onDismissRequest = { showDisplayStyleMenu = false },
        ) {
          val styleOptions =
            listOf(
              TranscriptViewMode.BILINGUAL to R.string.audiotranscribe_view_bilingual,
              TranscriptViewMode.ORIGINAL_ONLY to R.string.audiotranscribe_view_original,
              TranscriptViewMode.TRANSLATED_ONLY to R.string.audiotranscribe_view_translated,
            )
          styleOptions.forEach { (mode, labelRes) ->
            DropdownMenuItem(
              text = { Text(stringResource(labelRes)) },
              trailingIcon = {
                if (uiState.viewMode == mode) {
                  Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                  )
                }
              },
              onClick = {
                showDisplayStyleMenu = false
                onViewModeSelected(mode)
              },
            )
          }
        }
      }

      FilterChip(
        selected = false,
        onClick = onOpenExportSheet,
        leadingIcon = {
          Icon(
            imageVector = Icons.Rounded.Download,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
          )
        },
        label = { Text(stringResource(R.string.audiotranscribe_export_srt)) },
      )

      if (isVideoAvailable) {
        FilterChip(
          selected = showVideoPreview,
          onClick = onToggleVideoPreview,
          leadingIcon = {
            Icon(
              imageVector = Icons.Rounded.VideoFile,
              contentDescription = null,
              modifier = Modifier.size(16.dp),
            )
          },
          label = { Text(stringResource(R.string.audiotranscribe_show_video)) },
        )
      }
    }
  }
}

@Composable
private fun OtterTranscriptBlockCard(
  blockNumber: Int,
  segment: TranscriptSegment,
  isActive: Boolean,
  activeWordTiming: TranscriptWordTiming?,
  searchQuery: String,
  viewMode: TranscriptViewMode,
  showTranslationSection: Boolean,
  isEditEnabled: Boolean,
  isRetranslateEnabled: Boolean,
  onClick: () -> Unit,
  onEditClick: () -> Unit,
  onRetranslateClick: () -> Unit,
) {
  val containerColor by
    animateColorAsState(
      targetValue =
        if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.34f)
        else MaterialTheme.colorScheme.surfaceContainerLow,
      label = "segmentContainerColor",
    )
  val borderColor by
    animateColorAsState(
      targetValue =
        if (isActive) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
      label = "segmentBorderColor",
    )

  Surface(
    color = containerColor,
    shape = RoundedCornerShape(16.dp),
    border = BorderStroke(if (isActive) 1.5.dp else 1.dp, borderColor),
    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      // Otter-style timestamp + block badge row
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Surface(
            color =
              if (isActive) MaterialTheme.colorScheme.primary
              else MaterialTheme.colorScheme.secondaryContainer,
            shape = CircleShape,
          ) {
            Text(
              text = SrtFormatter.formatUiTimestamp(segment.startMs),
              style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
              fontWeight = FontWeight.SemiBold,
              color =
                if (isActive) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            )
          }
          Text(
            text = "${SrtFormatter.formatUiTimestamp(segment.startMs)} – ${SrtFormatter.formatUiTimestamp(segment.endMs)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Text(
            text = "#$blockNumber",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          IconButton(
            onClick = onRetranslateClick,
            enabled =
              isRetranslateEnabled && !segment.isTranslating && segment.originalText.isNotBlank(),
            modifier = Modifier.size(30.dp),
          ) {
            if (segment.isTranslating) {
              CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
            } else {
              Icon(
                imageVector = Icons.Rounded.Translate,
                contentDescription = stringResource(R.string.audiotranscribe_retranslate_card_cd),
                tint =
                  if (isRetranslateEnabled && segment.originalText.isNotBlank()) {
                    MaterialTheme.colorScheme.primary
                  } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                  },
                modifier = Modifier.size(16.dp),
              )
            }
          }
          IconButton(
            onClick = onEditClick,
            enabled = isEditEnabled,
            modifier = Modifier.size(30.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.Edit,
              contentDescription = stringResource(R.string.audiotranscribe_edit_segment_cd),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(16.dp),
            )
          }
        }
      }

      if (viewMode != TranscriptViewMode.TRANSLATED_ONLY || segment.translatedText.isBlank()) {
        SelectionContainer {
          HighlightedTranscriptText(
            text = segment.originalText,
            query = searchQuery,
            activeWordTiming = activeWordTiming,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
      }

      if (showTranslationSection && viewMode != TranscriptViewMode.ORIGINAL_ONLY) {
        Row(
          modifier =
            Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f))
              .padding(horizontal = 10.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(
            modifier =
              Modifier.width(3.dp)
                .height(18.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
          )
          Spacer(Modifier.width(8.dp))
          when {
            segment.translatedText.isNotBlank() ->
              Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.weight(1f),
              ) {
                SelectionContainer {
                  HighlightedTranscriptText(
                    text = segment.translatedText,
                    query = searchQuery,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                  )
                }
                if (segment.isTranslationStale && !segment.isTranslating) {
                  Text(
                    text = stringResource(R.string.audiotranscribe_translation_stale_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                  )
                }
              }
            segment.isTranslating ->
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                Text(
                  text = stringResource(R.string.livetranslate_status_translating),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            segment.translationError != null ->
              Text(
                text = segment.translationError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
              )
            else ->
              Text(
                text = "…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
          }
        }
      }
    }
  }
}

@Composable
private fun HighlightedTranscriptText(
  text: String,
  query: String,
  style: androidx.compose.ui.text.TextStyle,
  color: androidx.compose.ui.graphics.Color,
  activeWordTiming: TranscriptWordTiming? = null,
) {
  val trimmed = query.trim()
  if (trimmed.isEmpty() && activeWordTiming == null) {
    Text(text = text, style = style, color = color)
    return
  }
  val searchHighlightBg = MaterialTheme.colorScheme.tertiaryContainer
  val searchHighlightFg = MaterialTheme.colorScheme.onTertiaryContainer
  val wordHighlightBg = MaterialTheme.colorScheme.primary
  val wordHighlightFg = MaterialTheme.colorScheme.onPrimary
  val annotated =
    remember(
      text,
      trimmed,
      activeWordTiming,
      searchHighlightBg,
      searchHighlightFg,
      wordHighlightBg,
      wordHighlightFg,
    ) {
      buildWordHighlightedAnnotatedString(
        text = text,
        query = trimmed,
        searchHighlightBg = searchHighlightBg,
        searchHighlightFg = searchHighlightFg,
        activeWordTiming = activeWordTiming,
        wordHighlightBg = wordHighlightBg,
        wordHighlightFg = wordHighlightFg,
      )
    }
  Text(text = annotated, style = style, color = color)
}

private fun buildWordHighlightedAnnotatedString(
  text: String,
  query: String,
  searchHighlightBg: Color,
  searchHighlightFg: Color,
  activeWordTiming: TranscriptWordTiming?,
  wordHighlightBg: Color,
  wordHighlightFg: Color,
): AnnotatedString {
  if (query.isEmpty() && activeWordTiming == null) {
    return AnnotatedString(text)
  }
  return buildAnnotatedString {
    append(text)
    if (query.isNotEmpty()) {
      var cursor = 0
      while (cursor < text.length) {
        val matchIdx = text.indexOf(query, startIndex = cursor, ignoreCase = true)
        if (matchIdx < 0) break
        addStyle(
          style =
            SpanStyle(
              background = searchHighlightBg,
              color = searchHighlightFg,
              fontWeight = FontWeight.SemiBold,
            ),
          start = matchIdx,
          end = matchIdx + query.length,
        )
        cursor = matchIdx + query.length
      }
    }
    if (activeWordTiming != null) {
      val wordStart = activeWordTiming.startChar.coerceIn(0, text.length)
      val wordEnd = activeWordTiming.endCharExclusive.coerceIn(wordStart, text.length)
      if (wordEnd > wordStart) {
        addStyle(
          style =
            SpanStyle(
              background = wordHighlightBg,
              color = wordHighlightFg,
              fontWeight = FontWeight.SemiBold,
            ),
          start = wordStart,
          end = wordEnd,
        )
      }
    }
  }
}

@Composable
private fun PauseDividerChip(pauseSeconds: Int) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.Center,
    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
  ) {
    HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    Text(
      text = "${pauseSeconds}s pause",
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 10.dp),
    )
    HorizontalDivider(modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
  }
}

@Composable
private fun DockedAudioPlayerBar(
  uiState: AudioTranscribeTranslationUiState,
  onTogglePlayPause: () -> Unit,
  onSeekRelative: (Long) -> Unit,
  onSeekTo: (Long) -> Unit,
  onPlaybackSpeedChanged: (Float) -> Unit,
) {
  var showSpeedMenu by remember { mutableStateOf(false) }
  val totalMs = uiState.fileDurationMs.coerceAtLeast(1L)
  val curMs = uiState.playbackPositionMs.coerceIn(0L, totalMs)
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    tonalElevation = 4.dp,
    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
      Slider(
        value = curMs.toFloat(),
        onValueChange = { onSeekTo(it.toLong()) },
        valueRange = 0f..totalMs.toFloat(),
        modifier = Modifier.fillMaxWidth().height(26.dp),
      )
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = SrtFormatter.formatUiTimestamp(curMs),
          style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          IconButton(
            onClick = { onSeekRelative(-10_000L) },
            modifier = Modifier.size(40.dp),
          ) {
            Icon(Icons.Rounded.Replay10, contentDescription = "-10s")
          }
          Surface(
            color = MaterialTheme.colorScheme.primary,
            shape = CircleShape,
            modifier = Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onTogglePlayPause),
          ) {
            Box(contentAlignment = Alignment.Center) {
              Icon(
                imageVector = if (uiState.isPlayingAudio) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
              )
            }
          }
          IconButton(
            onClick = { onSeekRelative(10_000L) },
            modifier = Modifier.size(40.dp),
          ) {
            Icon(Icons.Rounded.Forward10, contentDescription = "+10s")
          }
          PlaybackSpeedDropdownControl(
            playbackSpeed = uiState.playbackSpeed,
            expanded = showSpeedMenu,
            onExpandedChange = { showSpeedMenu = it },
            onPlaybackSpeedChanged = onPlaybackSpeedChanged,
            onDarkOverlay = false,
          )
        }
        Text(
          text = SrtFormatter.formatUiTimestamp(totalMs),
          style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun PlaybackSpeedDropdownControl(
  playbackSpeed: Float,
  expanded: Boolean,
  onExpandedChange: (Boolean) -> Unit,
  onPlaybackSpeedChanged: (Float) -> Unit,
  onDarkOverlay: Boolean,
) {
  val isCustomSpeed = kotlin.math.abs(playbackSpeed - 1.0f) >= 0.02f
  Box {
    Surface(
      shape = CircleShape,
      color =
        when {
          onDarkOverlay && isCustomSpeed -> MaterialTheme.colorScheme.primary.copy(alpha = 0.88f)
          onDarkOverlay -> Color.White.copy(alpha = 0.16f)
          isCustomSpeed -> MaterialTheme.colorScheme.primaryContainer
          else -> MaterialTheme.colorScheme.surfaceContainerHighest
        },
      border =
        if (onDarkOverlay) {
          BorderStroke(1.dp, Color.White.copy(alpha = 0.25f))
        } else {
          null
        },
      modifier =
        Modifier.clip(CircleShape).clickable { onExpandedChange(true) },
    ) {
      Text(
        text = formatPlaybackSpeed(playbackSpeed),
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
        fontWeight = FontWeight.SemiBold,
        color =
          when {
            onDarkOverlay -> Color.White
            isCustomSpeed -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurfaceVariant
          },
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
      )
    }

    DropdownMenu(
      expanded = expanded,
      onDismissRequest = { onExpandedChange(false) },
      modifier = Modifier.width(268.dp),
    ) {
      Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = stringResource(R.string.audiotranscribe_playback_speed_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text = formatPlaybackSpeed(playbackSpeed),
            style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
          )
        }

        Slider(
          value = playbackSpeed.coerceIn(MIN_AUDIO_PLAYBACK_SPEED, MAX_AUDIO_PLAYBACK_SPEED),
          onValueChange = { onPlaybackSpeedChanged(normalizePlaybackSpeed(it)) },
          valueRange = MIN_AUDIO_PLAYBACK_SPEED..MAX_AUDIO_PLAYBACK_SPEED,
          modifier = Modifier.fillMaxWidth(),
        )

        Row(
          horizontalArrangement = Arrangement.SpaceBetween,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = formatPlaybackSpeed(MIN_AUDIO_PLAYBACK_SPEED),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Text(
            text = formatPlaybackSpeed(1.0f),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Text(
            text = formatPlaybackSpeed(MAX_AUDIO_PLAYBACK_SPEED),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          AUDIO_PLAYBACK_SPEED_PRESETS.forEach { preset ->
            val selected = kotlin.math.abs(playbackSpeed - preset) < 0.02f
            Surface(
              shape = RoundedCornerShape(8.dp),
              color =
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceContainerHigh,
              modifier =
                Modifier.weight(1f)
                  .clip(RoundedCornerShape(8.dp))
                  .clickable { onPlaybackSpeedChanged(preset) },
            ) {
              Text(
                text = formatPlaybackSpeed(preset),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color =
                  if (selected) MaterialTheme.colorScheme.onPrimary
                  else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.padding(vertical = 6.dp),
              )
            }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditTranscriptSegmentDialog(
  blockNumber: Int,
  segment: TranscriptSegment,
  canAiTranslate: Boolean,
  onRetranslateDraft: suspend (String) -> Result<String>,
  onSave: (String, String, List<TranscriptWordTiming>?) -> Unit,
  onSaveAndRetranslate: (String, String, List<TranscriptWordTiming>?) -> Unit,
  onDismiss: () -> Unit,
) {
  val dialogScope = rememberCoroutineScope()
  val initialDraft =
    remember(segment.id, segment.originalText, segment.safeWordTimings) {
      TranscriptWordEditorHelper.extractDraft(segment)
    }
  val hasWordTimings = initialDraft.slots.isNotEmpty()
  var isWordByWordMode by remember(segment.id) { mutableStateOf(hasWordTimings) }
  var wordSlots by remember(segment.id) { mutableStateOf(initialDraft.slots) }
  var trailingText by remember(segment.id) { mutableStateOf(initialDraft.trailingText) }
  var freeTextOriginal by remember(segment.id) { mutableStateOf(segment.originalText) }
  var editedTranslated by remember(segment.id) { mutableStateOf(segment.translatedText) }
  var isRetranslatingDraft by remember(segment.id) { mutableStateOf(false) }
  var retranslateError by remember(segment.id) { mutableStateOf<String?>(null) }

  val currentOriginalPreview =
    if (isWordByWordMode && wordSlots.isNotEmpty()) {
      TranscriptWordEditorHelper.rebuildFromSlots(wordSlots, trailingText).originalText
    } else {
      freeTextOriginal.trim()
    }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      shape = RoundedCornerShape(24.dp),
      color = MaterialTheme.colorScheme.surface,
      tonalElevation = 6.dp,
      modifier = Modifier.fillMaxWidth(0.94f).widthIn(max = 560.dp).heightIn(max = 680.dp),
    ) {
      Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().padding(20.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = stringResource(R.string.audiotranscribe_edit_dialog_title, blockNumber),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text =
              "${SrtFormatter.formatUiTimestamp(segment.startMs)} – ${SrtFormatter.formatUiTimestamp(segment.endMs)}",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        if (hasWordTimings) {
          Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            FilterChip(
              selected = isWordByWordMode,
              onClick = {
                if (!isWordByWordMode) {
                  val realigned =
                    TranscriptWordEditorHelper.realignAfterFreeTextEdit(segment, freeTextOriginal)
                  val updatedDraft =
                    TranscriptWordEditorHelper.extractDraft(
                      segment.copy(
                        originalText = realigned.originalText,
                        wordTimings = realigned.wordTimings,
                      )
                    )
                  if (updatedDraft.slots.isNotEmpty()) {
                    wordSlots = updatedDraft.slots
                    trailingText = updatedDraft.trailingText
                    isWordByWordMode = true
                  }
                }
              },
              label = { Text(stringResource(R.string.audiotranscribe_edit_mode_words)) },
            )
            FilterChip(
              selected = !isWordByWordMode,
              onClick = {
                if (isWordByWordMode) {
                  freeTextOriginal =
                    TranscriptWordEditorHelper.rebuildFromSlots(wordSlots, trailingText).originalText
                  isWordByWordMode = false
                }
              },
              label = { Text(stringResource(R.string.audiotranscribe_edit_mode_free_text)) },
            )
          }
        }

        Column(
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier =
            Modifier.weight(1f, fill = false)
              .fillMaxWidth()
              .verticalScroll(rememberScrollState()),
        ) {
          if (isWordByWordMode && wordSlots.isNotEmpty()) {
            Text(
              text = stringResource(R.string.audiotranscribe_edit_words_hint),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            wordSlots.forEachIndexed { index, slot ->
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                  Text(
                    text = SrtFormatter.formatWordTimestampMs(slot.startMs),
                    style =
                      MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                      ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                  )
                }

                OutlinedTextField(
                  value = slot.editedWord,
                  onValueChange = { updated ->
                    wordSlots =
                      wordSlots.mapIndexed { idx, cur ->
                        if (idx == index) cur.copy(editedWord = updated) else cur
                      }
                  },
                  singleLine = true,
                  textStyle = MaterialTheme.typography.bodyMedium,
                  shape = RoundedCornerShape(10.dp),
                  modifier = Modifier.weight(1f),
                )

                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                  Text(
                    text = SrtFormatter.formatWordTimestampMs(slot.endMs),
                    style =
                      MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                      ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                  )
                }
              }
            }
          } else {
            OutlinedTextField(
              value = freeTextOriginal,
              onValueChange = { freeTextOriginal = it },
              label = { Text(stringResource(R.string.audiotranscribe_edit_original_label)) },
              minLines = 3,
              maxLines = 6,
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.fillMaxWidth(),
            )
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = stringResource(R.string.audiotranscribe_edit_translated_label),
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (canAiTranslate) {
              TextButton(
                enabled = !isRetranslatingDraft && currentOriginalPreview.isNotBlank(),
                onClick = {
                  retranslateError = null
                  isRetranslatingDraft = true
                  dialogScope.launch {
                    val result = onRetranslateDraft(currentOriginalPreview)
                    isRetranslatingDraft = false
                    result
                      .onSuccess { translated -> editedTranslated = translated }
                      .onFailure { err ->
                        retranslateError = err.message ?: "Translation failed"
                      }
                  }
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
              ) {
                if (isRetranslatingDraft) {
                  CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                } else {
                  Icon(
                    imageVector = Icons.Rounded.Translate,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                  )
                }
                Spacer(Modifier.width(4.dp))
                Text(
                  text =
                    if (isRetranslatingDraft) {
                      stringResource(R.string.audiotranscribe_retranslating_button)
                    } else {
                      stringResource(R.string.audiotranscribe_retranslate_button)
                    }
                )
              }
            }
          }

          retranslateError?.let { msg ->
            Text(
              text = msg,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.error,
            )
          }

          OutlinedTextField(
            value = editedTranslated,
            onValueChange = { editedTranslated = it },
            placeholder = {
              Text(stringResource(R.string.audiotranscribe_edit_translated_placeholder))
            },
            minLines = 2,
            maxLines = 6,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
          )
        }

        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
          verticalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          TextButton(onClick = onDismiss) {
            Text(stringResource(android.R.string.cancel))
          }
          if (canAiTranslate) {
            FilledTonalButton(
              enabled = currentOriginalPreview.isNotBlank() && !isRetranslatingDraft,
              onClick = {
                if (isWordByWordMode && wordSlots.isNotEmpty()) {
                  val rebuilt = TranscriptWordEditorHelper.rebuildFromSlots(wordSlots, trailingText)
                  onSaveAndRetranslate(rebuilt.originalText, editedTranslated, rebuilt.wordTimings)
                } else {
                  onSaveAndRetranslate(freeTextOriginal, editedTranslated, null)
                }
              },
            ) {
              Icon(
                imageVector = Icons.Rounded.Translate,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
              )
              Spacer(Modifier.width(6.dp))
              Text(stringResource(R.string.audiotranscribe_save_and_retranslate))
            }
          }
          Button(
            enabled = currentOriginalPreview.isNotBlank() && !isRetranslatingDraft,
            onClick = {
              if (isWordByWordMode && wordSlots.isNotEmpty()) {
                val rebuilt = TranscriptWordEditorHelper.rebuildFromSlots(wordSlots, trailingText)
                onSave(rebuilt.originalText, editedTranslated, rebuilt.wordTimings)
              } else {
                onSave(freeTextOriginal, editedTranslated, null)
              }
            },
          ) {
            Text(stringResource(R.string.audiotranscribe_edit_save))
          }
        }
      }
    }
  }
}

@Composable
private fun EmptyTranscriptPlaceholder(
  hasSegments: Boolean,
  isBusy: Boolean,
  modifier: Modifier = Modifier,
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(10.dp),
    modifier = modifier,
  ) {
    Icon(
      imageVector = Icons.Rounded.Subtitles,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
      modifier = Modifier.size(48.dp),
    )
    Text(
      text =
        when {
          isBusy -> stringResource(R.string.audiotranscribe_status_preparing_asr)
          hasSegments -> "No transcript blocks match your search."
          else -> stringResource(R.string.audiotranscribe_empty_hint)
        },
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
    Spacer(Modifier.height(16.dp))
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SrtExportBottomSheet(
  uiState: AudioTranscribeTranslationUiState,
  exportContent: String,
  suggestedFileName: String,
  onExportFormatSelected: (TranscriptExportFormat) -> Unit,
  onExportModeSelected: (SrtExportMode) -> Unit,
  onSaveFile: () -> Unit,
  onCopy: () -> Unit,
  onShare: () -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
    Column(
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp),
    ) {
      Text(
        text = stringResource(R.string.audiotranscribe_srt_preview_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
      )
      Text(
        text = suggestedFileName,
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Text(
        text = stringResource(R.string.audiotranscribe_export_format_label),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      ) {
        TranscriptExportFormat.entries.forEach { format ->
          FilterChip(
            selected = uiState.exportFormat == format,
            onClick = { onExportFormatSelected(format) },
            label = { Text(format.label) },
          )
        }
      }

      Text(
        text = stringResource(R.string.audiotranscribe_export_content_label),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      ) {
        FilterChip(
          selected = uiState.srtExportMode == SrtExportMode.BILINGUAL,
          onClick = { onExportModeSelected(SrtExportMode.BILINGUAL) },
          label = { Text(stringResource(R.string.audiotranscribe_view_bilingual)) },
        )
        FilterChip(
          selected = uiState.srtExportMode == SrtExportMode.ORIGINAL_ONLY,
          onClick = { onExportModeSelected(SrtExportMode.ORIGINAL_ONLY) },
          label = { Text(stringResource(R.string.audiotranscribe_view_original)) },
        )
        FilterChip(
          selected = uiState.srtExportMode == SrtExportMode.TRANSLATED_ONLY,
          onClick = { onExportModeSelected(SrtExportMode.TRANSLATED_ONLY) },
          label = { Text(stringResource(R.string.audiotranscribe_view_translated)) },
        )
      }

      Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 260.dp),
      ) {
        SelectionContainer {
          Text(
            text = exportContent.ifBlank { "(No transcript content yet)" },
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
          )
        }
      }

      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Button(
          onClick = onSaveFile,
          enabled = exportContent.isNotBlank(),
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier.weight(1.2f),
        ) {
          Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(stringResource(R.string.audiotranscribe_save_srt), maxLines = 1)
        }
        FilledTonalButton(
          onClick = onCopy,
          enabled = exportContent.isNotBlank(),
          shape = RoundedCornerShape(12.dp),
        ) {
          Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        FilledTonalButton(
          onClick = onShare,
          enabled = exportContent.isNotBlank(),
          shape = RoundedCornerShape(12.dp),
        ) {
          Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
        }
      }
    }
  }
}
