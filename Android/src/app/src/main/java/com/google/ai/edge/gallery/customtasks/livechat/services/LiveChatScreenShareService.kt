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

package com.google.ai.edge.gallery.customtasks.livechat.services

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.ai.edge.gallery.MainActivity
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatScreenShareOverlayUiModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val TAG = "AGLiveChatScreenSvc"
private const val CHANNEL_ID = "live_chat_screen_share_channel"
private const val NOTIFICATION_ID = 4105

/**
 * Foreground `mediaProjection|microphone` service keeping Live Chat voice conversation, full-duplex
 * ASR/TTS, and on-demand screen capture active when switching to other apps during Share Screen.
 */
@AndroidEntryPoint
class LiveChatScreenShareService : Service() {

  @Inject lateinit var screenShareController: LiveChatScreenShareController

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var overlayController: LiveChatScreenShareOverlayController? = null
  private var stateObserverJob: Job? = null
  private var lastNotificationStatusKey: String = ""

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> {
        if (screenShareController.isScreenShareActive.value) {
          screenShareController.stopScreenShare()
        }
        tearDownAndStop()
        return START_NOT_STICKY
      }
      ACTION_TOGGLE_MIC -> {
        screenShareController.requestToggleMic()
        return START_NOT_STICKY
      }
      ACTION_START -> {
        ensureNotificationChannel()
        val hasMicPermission =
          ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val serviceType =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMicPermission) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
              ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
          } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
          }
        startForeground(
          NOTIFICATION_ID,
          buildNotification(screenShareController.overlayUiModel.value),
          serviceType,
        )

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData = extractResultDataIntent(intent)
        if (resultCode != Activity.RESULT_OK || resultData == null) {
          Log.w(TAG, "Missing valid MediaProjection consent result")
          tearDownAndStop()
          return START_NOT_STICKY
        }

        val projectionManager =
          getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection =
          try {
            projectionManager.getMediaProjection(resultCode, resultData)
          } catch (e: Exception) {
            Log.e(TAG, "Failed creating MediaProjection", e)
            null
          }
        if (projection == null) {
          tearDownAndStop()
          return START_NOT_STICKY
        }

        if (!screenShareController.startWithProjection(projection)) {
          tearDownAndStop()
          return START_NOT_STICKY
        }

        observeOverlayAndLifecycle()
        return START_NOT_STICKY
      }
      else -> return START_NOT_STICKY
    }
  }

  private fun observeOverlayAndLifecycle() {
    stateObserverJob?.cancel()
    stateObserverJob =
      serviceScope.launch {
        screenShareController.overlayUiModel.collect { model ->
          if (!model.isActive) {
            tearDownAndStop()
            return@collect
          }
          val statusKey =
            "${model.phase}_${model.isLiveSessionActive}_${model.isSpeakingTts}_${model.isRunningInference}"
          if (statusKey != lastNotificationStatusKey) {
            lastNotificationStatusKey = statusKey
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            runCatching { manager.notify(NOTIFICATION_ID, buildNotification(model)) }
          }
          val canDraw = runCatching { Settings.canDrawOverlays(this@LiveChatScreenShareService) }
            .getOrDefault(false)
          if (!model.isAppInForeground && canDraw) {
            ensureOverlayController().let { controller ->
              if (controller.isShowing) {
                controller.update(model)
              } else {
                controller.show(model)
              }
            }
          } else {
            overlayController?.dismiss()
          }
        }
      }
  }

  private fun ensureOverlayController(): LiveChatScreenShareOverlayController =
    overlayController
      ?: LiveChatScreenShareOverlayController(
          context = this,
          onToggleMic = { screenShareController.requestToggleMic() },
          onInterrupt = { screenShareController.requestInterruptOrSendNow() },
          onReturnToApp = { bringAppToForeground() },
          onStopScreenShare = {
            screenShareController.stopScreenShare()
            tearDownAndStop()
          },
        )
        .also { overlayController = it }

  private fun bringAppToForeground() {
    val openIntent =
      Intent(this, MainActivity::class.java).apply {
        flags =
          Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_SINGLE_TOP or
            Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    runCatching { startActivity(openIntent) }
  }

  private fun tearDownAndStop() {
    stateObserverJob?.cancel()
    stateObserverJob = null
    overlayController?.dismiss()
    overlayController = null
    lastNotificationStatusKey = ""
    runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    stopSelf()
  }

  override fun onDestroy() {
    stateObserverJob?.cancel()
    overlayController?.dismiss()
    overlayController = null
    if (screenShareController.isScreenShareActive.value) {
      screenShareController.stopScreenShare()
    }
    serviceScope.cancel()
    super.onDestroy()
  }

  private fun ensureNotificationChannel() {
    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (manager.getNotificationChannel(CHANNEL_ID) != null) return
    val channel =
      NotificationChannel(
        CHANNEL_ID,
        getString(R.string.livechat_screen_share_notification_channel),
        NotificationManager.IMPORTANCE_LOW,
      )
    manager.createNotificationChannel(channel)
  }

  private fun buildNotification(model: LiveChatScreenShareOverlayUiModel): Notification {
    val openAppIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    val openAppPendingIntent =
      PendingIntent.getActivity(
        this,
        2101,
        openAppIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val toggleMicIntent =
      Intent(this, LiveChatScreenShareService::class.java).apply { action = ACTION_TOGGLE_MIC }
    val toggleMicPendingIntent =
      PendingIntent.getService(
        this,
        2102,
        toggleMicIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val stopIntent =
      Intent(this, LiveChatScreenShareService::class.java).apply { action = ACTION_STOP }
    val stopPendingIntent =
      PendingIntent.getService(
        this,
        2103,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val statusText =
      when {
        model.isSpeakingTts -> getString(R.string.livechat_status_speaking)
        model.isRunningInference -> getString(R.string.livechat_status_thinking)
        model.isLiveSessionActive -> getString(R.string.livechat_status_listening)
        model.phase == LiveChatPhase.PAUSED -> getString(R.string.livechat_status_paused)
        else -> getString(R.string.livechat_screen_share_notification_text)
      }
    val micActionLabel =
      if (model.isLiveSessionActive) {
        getString(R.string.livechat_cd_mute_mic)
      } else {
        getString(R.string.livechat_cd_resume_mic)
      }

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle(getString(R.string.livechat_screen_share_notification_title))
      .setContentText("$statusText • ${getString(R.string.livechat_screen_share_notification_text)}")
      .setContentIntent(openAppPendingIntent)
      .setOngoing(true)
      .addAction(0, micActionLabel, toggleMicPendingIntent)
      .addAction(0, getString(R.string.livechat_screen_share_stop_button), stopPendingIntent)
      .build()
  }

  @Suppress("DEPRECATION")
  private fun extractResultDataIntent(intent: Intent): Intent? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
    } else {
      intent.getParcelableExtra(EXTRA_RESULT_DATA)
    }

  companion object {
    private const val ACTION_START = "com.google.ai.edge.gallery.livechat.SCREEN_SHARE_START"
    private const val ACTION_STOP = "com.google.ai.edge.gallery.livechat.SCREEN_SHARE_STOP"
    private const val ACTION_TOGGLE_MIC =
      "com.google.ai.edge.gallery.livechat.SCREEN_SHARE_TOGGLE_MIC"
    private const val EXTRA_RESULT_CODE = "extra_result_code"
    private const val EXTRA_RESULT_DATA = "extra_result_data"

    fun startWithProjection(context: Context, resultCode: Int, data: Intent) {
      val intent =
        Intent(context, LiveChatScreenShareService::class.java).apply {
          action = ACTION_START
          putExtra(EXTRA_RESULT_CODE, resultCode)
          putExtra(EXTRA_RESULT_DATA, data)
        }
      ContextCompat.startForegroundService(context, intent)
    }

    fun stopService(context: Context) {
      val intent =
        Intent(context, LiveChatScreenShareService::class.java).apply { action = ACTION_STOP }
      runCatching { context.startService(intent) }
    }
  }
}
