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

package com.google.ai.edge.gallery.customtasks.audiotranscribe.services

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.ai.edge.gallery.MainActivity
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribePhase
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeTranslationUiState
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtFormatter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SubtitledVideoExportResolution
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val PROGRESS_CHANNEL_ID = "audiotranscribe_jobs_channel"
private const val COMPLETION_CHANNEL_ID = "audiotranscribe_done_channel"
private const val FOREGROUND_NOTIFICATION_ID = 4308
private const val COMPLETION_NOTIFICATION_ID = 4309
private const val NOTIFICATION_THROTTLE_MS = 450L

/**
 * Android 14–16 `dataSync` Foreground Service keeping long file transcriptions, streaming/batch AI
 * translations, and subtitled video exports running reliably when backgrounded or screen-off, with
 * a live progress notification bar and one-tap **Cancel** action.
 */
@AndroidEntryPoint
class AudioTranscribeForegroundService : Service() {

  @Inject lateinit var jobManager: AudioTranscribeJobManager

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var observerJob: Job? = null
  private var completionObserverJob: Job? = null
  private var lastNotifyMs = 0L
  private var lastNotifySignature = ""

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    ensureChannels()
    when (intent?.action) {
      ACTION_CANCEL -> {
        jobManager.cancelAllForegroundWork()
        tearDownForeground()
        return START_NOT_STICKY
      }
      ACTION_START_OR_SYNC,
      null -> {
        val currentState = jobManager.uiState.value
        val initialNotification = buildProgressNotification(currentState)
        startForeground(
          FOREGROUND_NOTIFICATION_ID,
          initialNotification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        if (!isAnyForegroundJobActive(currentState)) {
          tearDownForeground()
          return START_NOT_STICKY
        }
        startObservingJobs()
        return START_NOT_STICKY
      }
      else -> return START_NOT_STICKY
    }
  }

  private fun startObservingJobs() {
    if (completionObserverJob == null) {
      completionObserverJob =
        serviceScope.launch {
          jobManager.completionEvents.collect { event ->
            postCompletionNotificationIfBackgrounded(event)
          }
        }
    }
    if (observerJob?.isActive == true) return
    observerJob =
      serviceScope.launch {
        jobManager.uiState.collect { state ->
          if (!isAnyForegroundJobActive(state)) {
            tearDownForeground()
            return@collect
          }
          val sig = buildNotificationSignature(state)
          val now = SystemClock.elapsedRealtime()
          if (sig != lastNotifySignature && (now - lastNotifyMs >= NOTIFICATION_THROTTLE_MS || lastNotifyMs == 0L)) {
            lastNotifyMs = now
            lastNotifySignature = sig
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(FOREGROUND_NOTIFICATION_ID, buildProgressNotification(state))
          }
        }
      }
  }

  private fun tearDownForeground() {
    observerJob?.cancel()
    observerJob = null
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  override fun onDestroy() {
    observerJob?.cancel()
    completionObserverJob?.cancel()
    serviceScope.cancel()
    super.onDestroy()
  }

  private fun isAnyForegroundJobActive(state: AudioTranscribeTranslationUiState): Boolean =
    state.isBusy || state.isExportingSubtitledVideo

  private fun buildNotificationSignature(state: AudioTranscribeTranslationUiState): String {
    val exportPct = (state.subtitledVideoExportProgress * 100f).roundToInt().coerceIn(0, 100)
    val jobPct = (state.progressFraction * 100f).roundToInt().coerceIn(0, 100)
    return "${state.phase}|${state.isExportingSubtitledVideo}|$exportPct|$jobPct|" +
      "${state.segments.size}|${state.translatedSegmentCount}|${state.isInitializingAiModel}"
  }

  private fun buildProgressNotification(state: AudioTranscribeTranslationUiState): Notification {
    val openAppIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    val openPendingIntent =
      PendingIntent.getActivity(
        this,
        301,
        openAppIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val cancelIntent =
      Intent(this, AudioTranscribeForegroundService::class.java).apply {
        action = ACTION_CANCEL
      }
    val cancelPendingIntent =
      PendingIntent.getService(
        this,
        302,
        cancelIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val title: String
    val text: String
    val progressPct: Int
    val indeterminate: Boolean

    if (state.isExportingSubtitledVideo) {
      val pct = (state.subtitledVideoExportProgress * 100f).roundToInt().coerceIn(0, 100)
      val resLabel =
        if (state.fullscreenSubtitleSettings.exportResolution == SubtitledVideoExportResolution.FAST_720P) {
          getString(R.string.audiotranscribe_export_resolution_720p_fast)
        } else {
          getString(R.string.audiotranscribe_export_resolution_original)
        }
      title = getString(R.string.audiotranscribe_notification_exporting_title)
      text =
        if (pct > 0) "${state.selectedAudioName.ifBlank { "video.mp4" }} • $pct% ($resLabel)"
        else getString(R.string.audiotranscribe_export_video_preparing)
      progressPct = pct
      indeterminate = pct <= 0
    } else {
      when (state.phase) {
        AudioTranscribePhase.PREPARING_ASR -> {
          title = getString(R.string.audiotranscribe_notification_preparing_title)
          text = state.selectedAudioName.ifBlank { state.asrModelName }
          progressPct = 0
          indeterminate = true
        }
        AudioTranscribePhase.TRANSLATING -> {
          title = getString(R.string.audiotranscribe_notification_translating_title)
          text =
            if (state.isInitializingAiModel) {
              getString(R.string.audiotranscribe_preparing_ai_model)
            } else {
              getString(
                R.string.audiotranscribe_status_translating,
                state.translatedSegmentCount,
                state.segments.size,
              )
            }
          progressPct = (state.progressFraction * 100f).roundToInt().coerceIn(0, 100)
          indeterminate = state.isInitializingAiModel
        }
        else -> {
          title = getString(R.string.audiotranscribe_notification_transcribing_title)
          val processedStr = SrtFormatter.formatUiTimestamp(state.processedDurationMs)
          val totalStr = SrtFormatter.formatUiTimestamp(state.fileDurationMs)
          text =
            if (state.translationEnabled && state.streamingTranslationEnabled && state.translatedSegmentCount > 0) {
              getString(
                R.string.audiotranscribe_status_transcribing_streaming,
                processedStr,
                totalStr,
                state.segments.size,
                state.translatedSegmentCount,
              )
            } else {
              getString(
                R.string.audiotranscribe_status_transcribing,
                processedStr,
                totalStr,
                state.segments.size,
              )
            }
          progressPct = (state.progressFraction * 100f).roundToInt().coerceIn(0, 100)
          indeterminate = state.fileDurationMs <= 0L && progressPct <= 0
        }
      }
    }

    return NotificationCompat.Builder(this, PROGRESS_CHANNEL_ID)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle(title)
      .setContentText(text)
      .setContentIntent(openPendingIntent)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setSilent(true)
      .setProgress(100, progressPct, indeterminate)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .addAction(
        0,
        getString(R.string.audiotranscribe_notification_cancel),
        cancelPendingIntent,
      )
      .build()
  }

  private fun postCompletionNotificationIfBackgrounded(event: AudioTranscribeCompletionEvent) {
    val isAppForeground =
      runCatching {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
      }.getOrDefault(false)
    if (isAppForeground) return
    if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
          PackageManager.PERMISSION_GRANTED
    ) {
      return
    }
    val openAppIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    val openPendingIntent =
      PendingIntent.getActivity(
        this,
        303,
        openAppIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val (title, body) =
      when (event) {
        is AudioTranscribeCompletionEvent.TranscriptionFinished ->
          getString(R.string.audiotranscribe_notification_transcribe_done_title) to
            getString(
              R.string.audiotranscribe_notification_transcribe_done_body,
              event.fileName.ifBlank { "Transcript" },
              event.blockCount,
            )
        is AudioTranscribeCompletionEvent.VideoExportFinished ->
          getString(R.string.audiotranscribe_notification_export_done_title) to
            getString(R.string.audiotranscribe_export_video_saved, event.fileName)
      }
    val notification =
      NotificationCompat.Builder(this, COMPLETION_CHANNEL_ID)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle(title)
        .setContentText(body)
        .setContentIntent(openPendingIntent)
        .setAutoCancel(true)
        .build()
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    nm.notify(COMPLETION_NOTIFICATION_ID, notification)
  }

  private fun ensureChannels() {
    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (manager.getNotificationChannel(PROGRESS_CHANNEL_ID) == null) {
      val progressChannel =
        NotificationChannel(
          PROGRESS_CHANNEL_ID,
          getString(R.string.audiotranscribe_notification_channel_name),
          NotificationManager.IMPORTANCE_LOW,
        ).apply {
          setShowBadge(false)
        }
      manager.createNotificationChannel(progressChannel)
    }
    if (manager.getNotificationChannel(COMPLETION_CHANNEL_ID) == null) {
      val doneChannel =
        NotificationChannel(
          COMPLETION_CHANNEL_ID,
          getString(R.string.audiotranscribe_notification_channel_name),
          NotificationManager.IMPORTANCE_DEFAULT,
        )
      manager.createNotificationChannel(doneChannel)
    }
  }

  companion object {
    private const val ACTION_START_OR_SYNC =
      "com.google.ai.edge.gallery.audiotranscribe.ACTION_START_OR_SYNC"
    private const val ACTION_CANCEL = "com.google.ai.edge.gallery.audiotranscribe.ACTION_CANCEL"

    fun startOrSync(context: Context) {
      val intent =
        Intent(context, AudioTranscribeForegroundService::class.java).apply {
          action = ACTION_START_OR_SYNC
        }
      runCatching { ContextCompat.startForegroundService(context, intent) }
    }
  }
}
