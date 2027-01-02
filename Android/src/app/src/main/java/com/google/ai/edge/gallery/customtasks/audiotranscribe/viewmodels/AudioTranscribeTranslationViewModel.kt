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

package com.google.ai.edge.gallery.customtasks.audiotranscribe.viewmodels

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeHistorySession
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeTranslationUiState
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleBackdropStyle
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleColor
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleSettings
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleTextSize
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleVisibility
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtExportMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtFormatter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SubtitledVideoExportResolution
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptExportFormat
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptViewMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptWordTiming
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.resolveActiveSubtitleSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.services.AudioTranscribeJobManager
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.proto.Language
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "AGAudioTranscribeVM"
private const val PLAYBACK_TICK_MS = 60L

/** Abstraction allowing a Compose video player ([ExoPlayer]) to drive transcript playback sync. */
interface TranscriptPlaybackController {
  val isPlaying: Boolean
  val currentPositionMs: Long
  fun play()
  fun pause()
  fun seekTo(positionMs: Long)
  fun setPlaybackSpeed(speed: Float) {}
}

/**
 * Screen ViewModel binding Compose media playback controls to the process-scoped
 * [AudioTranscribeJobManager], ensuring transcription, translation, and subtitled video exports keep
 * running in the Foreground Service across screen transitions and backgrounding.
 */
@HiltViewModel
class AudioTranscribeTranslationViewModel
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  private val jobManager: AudioTranscribeJobManager,
  @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

  val uiState: StateFlow<AudioTranscribeTranslationUiState> = jobManager.uiState

  private var mediaPlayer: MediaPlayer? = null
  private var externalPlaybackController: TranscriptPlaybackController? = null
  private var playbackTickerJob: Job? = null

  init {
    jobManager.setPausePlaybackCallback { pauseAllPlaybackForBackgroundJob() }
    viewModelScope.launch {
      jobManager.uiState
        .map { it.selectedAudioUri to it.isVideoFile }
        .distinctUntilChanged()
        .collect { (uriStr, isVideo) ->
          releaseMediaPlayer()
          if (!isVideo && !uriStr.isNullOrBlank()) {
            prepareMediaPlayer(Uri.parse(uriStr))
          }
        }
    }
  }

  private fun pauseAllPlaybackForBackgroundJob() {
    externalPlaybackController?.let { controller ->
      if (runCatching { controller.isPlaying }.getOrDefault(false)) {
        runCatching { controller.pause() }
      }
    }
    pauseMediaPlayer()
  }

  fun setRunningStateCallback(callback: (Boolean) -> Unit) =
    jobManager.setRunningStateCallback(callback)

  fun registerHostContext(
    selectedModel: Model,
    availableAiModels: List<Model>,
    onInitializeAiModel: (Model) -> Unit,
  ) = jobManager.registerHostContext(selectedModel, availableAiModels, onInitializeAiModel)

  fun syncSelectedAiModelStatus(model: Model) = jobManager.syncSelectedAiModelStatus(model)

  fun prepareAsrEngine() = jobManager.prepareAsrEngine()

  fun dismissSpeechEngineError() = jobManager.dismissSpeechEngineError()

  fun onAsrLanguageCodeSelected(languageCode: String) =
    jobManager.onAsrLanguageCodeSelected(languageCode)

  fun switchToForcingAsrModel(model: Model) = jobManager.switchToForcingAsrModel(model)

  fun switchToSystemDefaultAsr() = jobManager.switchToSystemDefaultAsr()

  fun onTranslationEnabledChanged(enabled: Boolean) = jobManager.onTranslationEnabledChanged(enabled)

  fun onStreamingTranslationChanged(enabled: Boolean) =
    jobManager.onStreamingTranslationChanged(enabled)

  fun onSelectAiModel(model: Model?) = jobManager.onSelectAiModel(model)

  fun onTargetLanguageSelected(language: Language) = jobManager.onTargetLanguageSelected(language)

  fun onSearchQueryChanged(query: String) = jobManager.onSearchQueryChanged(query)

  fun onViewModeSelected(mode: TranscriptViewMode) = jobManager.onViewModeSelected(mode)

  fun onSrtExportModeSelected(mode: SrtExportMode) = jobManager.onSrtExportModeSelected(mode)

  fun onExportFormatSelected(format: TranscriptExportFormat) =
    jobManager.onExportFormatSelected(format)

  fun setShowSrtPreview(show: Boolean) = jobManager.setShowSrtPreview(show)

  fun toggleReaderMode() = jobManager.toggleReaderMode()

  fun setReaderMode(enabled: Boolean) = jobManager.setReaderMode(enabled)

  fun setUserScrolledUp(scrolledUp: Boolean) = jobManager.setUserScrolledUp(scrolledUp)

  fun updateFullscreenSubtitleVisibility(visibility: FullscreenSubtitleVisibility) =
    jobManager.updateFullscreenSubtitleVisibility(visibility)

  fun updateFullscreenSubtitleTextSize(textSize: FullscreenSubtitleTextSize) =
    jobManager.updateFullscreenSubtitleTextSize(textSize)

  fun updateFullscreenSubtitleColor(textColor: FullscreenSubtitleColor) =
    jobManager.updateFullscreenSubtitleColor(textColor)

  fun updateFullscreenSubtitleBackdropStyle(backdropStyle: FullscreenSubtitleBackdropStyle) =
    jobManager.updateFullscreenSubtitleBackdropStyle(backdropStyle)

  fun updateSubtitledVideoExportResolution(resolution: SubtitledVideoExportResolution) =
    jobManager.updateSubtitledVideoExportResolution(resolution)

  fun updateFullscreenSubtitleSettings(
    transform: (FullscreenSubtitleSettings) -> FullscreenSubtitleSettings,
  ) = jobManager.updateFullscreenSubtitleSettings(transform)

  fun resetFullscreenSubtitleLayout() = jobManager.resetFullscreenSubtitleLayout()

  fun exportSubtitledVideo(
    wordHighlightBgArgb: Int,
    wordHighlightFgArgb: Int,
  ) = jobManager.exportSubtitledVideo(wordHighlightBgArgb, wordHighlightFgArgb)

  fun cancelSubtitledVideoExport() = jobManager.cancelSubtitledVideoExport()

  fun clearSubtitledVideoExportStatus() = jobManager.clearSubtitledVideoExportStatus()

  fun openHistorySheet() = jobManager.openHistorySheet()

  fun dismissHistorySheet() = jobManager.dismissHistorySheet()

  fun deleteHistorySession(sessionId: String) = jobManager.deleteHistorySession(sessionId)

  fun clearAllHistorySessions() = jobManager.clearAllHistorySessions()

  fun loadHistorySession(session: AudioTranscribeHistorySession) =
    jobManager.loadHistorySession(session)

  fun onAudioFileSelected(uri: Uri) = jobManager.onAudioFileSelected(uri)

  fun startTranscription() = jobManager.startTranscription()

  fun translateExistingSegments(forceAll: Boolean = false) =
    jobManager.translateExistingSegments(forceAll)

  fun retranslateSegment(segmentId: String) = jobManager.retranslateSegment(segmentId)

  suspend fun translateDraftForEditDialog(
    segmentId: String,
    editedOriginalText: String,
  ): Result<String> = jobManager.translateDraftForEditDialog(segmentId, editedOriginalText)

  fun cancelProcessing(saveHistory: Boolean = true) = jobManager.cancelProcessing(saveHistory)

  fun saveEditedSegment(
    segmentId: String,
    editedOriginalText: String,
    editedTranslatedText: String,
    updatedWordTimings: List<TranscriptWordTiming>? = null,
    retranslateAfterSave: Boolean = false,
  ) =
    jobManager.saveEditedSegment(
      segmentId = segmentId,
      editedOriginalText = editedOriginalText,
      editedTranslatedText = editedTranslatedText,
      updatedWordTimings = updatedWordTimings,
      retranslateAfterSave = retranslateAfterSave,
    )

  fun onMediaPlaybackError() {
    jobManager.updatePlaybackState(
      isPlayingAudio = false,
      mediaPlaybackUnavailable = true,
    )
  }

  private fun prepareMediaPlayer(uri: Uri) {
    viewModelScope.launch(ioDispatcher) {
      try {
        val player =
          MediaPlayer().apply {
            setDataSource(context, uri)
            prepare()
            setOnCompletionListener {
              playbackTickerJob?.cancel()
              jobManager.updatePlaybackState(
                isPlayingAudio = false,
                playbackPositionMs = 0L,
                activeSegmentId = null,
              )
              runCatching { seekTo(0) }
            }
          }
        mediaPlayer = player
        val dur = player.duration.toLong().coerceAtLeast(0L)
        if (dur > 0L) {
          jobManager.updatePlaybackState(fileDurationMs = dur)
        }
      } catch (e: Exception) {
        Log.w(TAG, "MediaPlayer failed to prepare for $uri", e)
        jobManager.updatePlaybackState(mediaPlaybackUnavailable = true)
      }
    }
  }

  fun attachExternalPlaybackController(controller: TranscriptPlaybackController) {
    externalPlaybackController = controller
    runCatching { controller.setPlaybackSpeed(uiState.value.playbackSpeed) }
    if (controller.isPlaying) {
      startExternalPlaybackTicker()
    }
  }

  fun detachExternalPlaybackController(controller: TranscriptPlaybackController) {
    if (externalPlaybackController === controller) {
      playbackTickerJob?.cancel()
      externalPlaybackController = null
    }
  }

  fun onExternalPlaybackStateChanged(
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long = 0L,
  ) {
    val activeId = findActiveSegmentId(positionMs, uiState.value.segments)
    jobManager.updatePlaybackState(
      isPlayingAudio = isPlaying,
      playbackPositionMs = positionMs.coerceAtLeast(0L),
      activeSegmentId = activeId,
      fileDurationMs = durationMs,
    )
    if (isPlaying) {
      if (playbackTickerJob?.isActive != true) {
        startExternalPlaybackTicker()
      }
    } else {
      playbackTickerJob?.cancel()
    }
  }

  private fun startExternalPlaybackTicker() {
    playbackTickerJob?.cancel()
    playbackTickerJob =
      viewModelScope.launch {
        while (isActive) {
          val controller = externalPlaybackController ?: break
          val playing = runCatching { controller.isPlaying }.getOrDefault(false)
          val pos = runCatching { controller.currentPositionMs }.getOrDefault(0L)
          val activeId = findActiveSegmentId(pos, uiState.value.segments)
          jobManager.updatePlaybackState(
            playbackPositionMs = pos.coerceAtLeast(0L),
            activeSegmentId = activeId,
            isPlayingAudio = playing,
          )
          if (!playing) break
          delay(PLAYBACK_TICK_MS)
        }
      }
  }

  fun togglePlayPause() {
    val external = externalPlaybackController
    if (external != null) {
      if (external.isPlaying) {
        external.pause()
      } else {
        external.play()
        startExternalPlaybackTicker()
      }
      return
    }
    val player = mediaPlayer ?: return
    if (player.isPlaying) {
      pauseMediaPlayer()
    } else {
      startMediaPlayer()
    }
  }

  fun onPlaybackSpeedChanged(speed: Float) {
    jobManager.onPlaybackSpeedChanged(speed)
    val normalized = uiState.value.playbackSpeed
    externalPlaybackController?.let { controller ->
      runCatching { controller.setPlaybackSpeed(normalized) }
    }
    mediaPlayer?.let { player ->
      if (runCatching { player.isPlaying }.getOrDefault(false)) {
        applyMediaPlayerSpeed(player, normalized)
      }
    }
  }

  private fun applyMediaPlayerSpeed(player: MediaPlayer, speed: Float) {
    runCatching {
      val activeSpeed = runCatching { player.playbackParams.speed }.getOrDefault(1.0f)
      if (kotlin.math.abs(activeSpeed - speed) > 0.01f) {
        player.playbackParams = player.playbackParams.setSpeed(speed)
      }
    }
  }

  private fun startMediaPlayer() {
    val player = mediaPlayer ?: return
    runCatching {
      player.start()
      applyMediaPlayerSpeed(player, uiState.value.playbackSpeed)
    }
    jobManager.updatePlaybackState(isPlayingAudio = true)
    playbackTickerJob?.cancel()
    playbackTickerJob =
      viewModelScope.launch {
        while (isActive) {
          val pos = runCatching { player.currentPosition.toLong() }.getOrDefault(0L)
          val activeId = findActiveSegmentId(pos, uiState.value.segments)
          jobManager.updatePlaybackState(
            playbackPositionMs = pos,
            activeSegmentId = activeId,
            isPlayingAudio = runCatching { player.isPlaying }.getOrDefault(false),
          )
          if (!runCatching { player.isPlaying }.getOrDefault(false)) break
          delay(PLAYBACK_TICK_MS)
        }
      }
  }

  private fun pauseMediaPlayer() {
    playbackTickerJob?.cancel()
    mediaPlayer?.let { player ->
      if (runCatching { player.isPlaying }.getOrDefault(false)) {
        runCatching { player.pause() }
      }
    }
    jobManager.updatePlaybackState(isPlayingAudio = false)
  }

  fun seekTo(positionMs: Long) {
    val clamped = positionMs.coerceIn(0L, uiState.value.fileDurationMs.coerceAtLeast(0L))
    val external = externalPlaybackController
    if (external != null) {
      external.seekTo(clamped)
      val activeId = findActiveSegmentId(clamped, uiState.value.segments)
      jobManager.updatePlaybackState(playbackPositionMs = clamped, activeSegmentId = activeId)
      return
    }
    val player = mediaPlayer ?: return
    runCatching { player.seekTo(clamped.toInt()) }
    val activeId = findActiveSegmentId(clamped, uiState.value.segments)
    jobManager.updatePlaybackState(playbackPositionMs = clamped, activeSegmentId = activeId)
  }

  fun seekRelative(deltaMs: Long) {
    seekTo(uiState.value.playbackPositionMs + deltaMs)
  }

  fun onSegmentClicked(segment: TranscriptSegment) {
    seekTo(segment.startMs)
    val external = externalPlaybackController
    if (external != null) {
      if (!external.isPlaying) {
        external.play()
        startExternalPlaybackTicker()
      }
      return
    }
    if (mediaPlayer != null && !uiState.value.isPlayingAudio) {
      startMediaPlayer()
    }
  }

  private fun findActiveSegmentId(posMs: Long, segments: List<TranscriptSegment>): String? =
    resolveActiveSubtitleSegment(posMs, segments)?.id

  fun buildExportContent(): String = jobManager.buildExportContent()

  fun suggestedExportFileName(): String = jobManager.suggestedExportFileName()

  fun currentExportMimeType(): String = uiState.value.exportFormat.mimeType

  fun buildSrtContent(): String =
    SrtFormatter.formatSrt(uiState.value.segments, uiState.value.srtExportMode)

  fun suggestedSrtFileName(): String =
    SrtFormatter.buildSrtFileName(uiState.value.selectedAudioName)

  suspend fun writeExportToUri(uri: Uri): Boolean = jobManager.writeExportToUri(uri)

  suspend fun writeSrtToUri(uri: Uri): Boolean = writeExportToUri(uri)

  suspend fun createShareExportIntent(): Intent? = jobManager.createShareExportIntent()

  suspend fun createShareSrtIntent(): Intent? = createShareExportIntent()

  private fun releaseMediaPlayer() {
    playbackTickerJob?.cancel()
    mediaPlayer?.let { player ->
      runCatching { if (player.isPlaying) player.stop() }
      runCatching { player.release() }
    }
    mediaPlayer = null
  }

  override fun onCleared() {
    super.onCleared()
    releaseMediaPlayer()
    jobManager.setPausePlaybackCallback {}
  }
}
