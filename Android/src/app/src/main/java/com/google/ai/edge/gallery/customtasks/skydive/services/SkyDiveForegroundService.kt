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

package com.google.ai.edge.gallery.customtasks.skydive.services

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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.ai.edge.gallery.MainActivity
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.skydive.views.SkyDiveScreenShareConsentActivity
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val CHANNEL_ID = "skydive_control_channel"
private const val NOTIFICATION_ID = 4207

/**
 * Foreground microphone service hosting the SkyDive draggable floating voice/command controller
 * window across applications.
 */
@AndroidEntryPoint
class SkyDiveForegroundService : Service() {

  @Inject lateinit var sessionManager: SkyDiveSessionManager

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var overlayController: SkyDiveFloatingWindowController? = null
  private var stateObserverJob: Job? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> {
        sessionManager.stopScreenShare()
        sessionManager.disableFloatingOverlay()
        tearDownOverlayAndStop()
        return START_NOT_STICKY
      }
      ACTION_SHOW_OVERLAY -> {
        ensureOverlayVisible()
        overlayController?.recenter()
        return START_NOT_STICKY
      }
      ACTION_START_WITH_PROJECTION -> {
        ensureNotificationChannel()
        val hasMicPermission =
          ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val serviceType =
          if (hasMicPermission) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
              ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
          } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
          }
        startForeground(NOTIFICATION_ID, buildNotification(), serviceType)
        sessionManager.onFloatingServiceStarted()
        ensureOverlayVisible()
        observeSessionState()
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData = extractResultDataIntent(intent)
        if (resultCode == Activity.RESULT_OK && resultData != null) {
          val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
          val projection =
            runCatching { projectionManager.getMediaProjection(resultCode, resultData) }.getOrNull()
          if (projection != null) {
            sessionManager.startWithMediaProjection(projection)
          }
        }
        return START_NOT_STICKY
      }
      ACTION_START -> {
        ensureNotificationChannel()
        startForeground(
          NOTIFICATION_ID,
          buildNotification(),
          ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
        sessionManager.onFloatingServiceStarted()
        ensureOverlayVisible()
        observeSessionState()
        return START_NOT_STICKY
      }
      else -> return START_NOT_STICKY
    }
  }

  private fun observeSessionState() {
    stateObserverJob?.cancel()
    stateObserverJob =
      serviceScope.launch {
        sessionManager.uiState.collect { state ->
          if (state.isOverlayEnabled && Settings.canDrawOverlays(this@SkyDiveForegroundService)) {
            if (overlayController?.isShowing != true) {
              ensureOverlayVisible()
            }
            overlayController?.update(state)
          } else {
            overlayController?.dismiss()
            if (!state.isOverlayEnabled) {
              tearDownOverlayAndStop()
            }
          }
        }
      }
  }

  private fun ensureOverlayVisible() {
    if (!Settings.canDrawOverlays(this)) return
    if (overlayController == null) {
      val controller =
        SkyDiveFloatingWindowController(
          context = this,
          onToggleMic = { sessionManager.toggleVoiceCommand() },
          onToggleScreenShare = {
            if (sessionManager.uiState.value.isScreenShareActive) {
              sessionManager.stopScreenShare()
            } else {
              SkyDiveScreenShareConsentActivity.launch(this)
            }
          },
          onDraftChanged = { text -> sessionManager.updateCommandDraft(text) },
          onRunCommand = { cmd -> sessionManager.submitCommand(cmd) },
          onStopExecution = { sessionManager.stopExecution() },
          onToggleCollapsed = { sessionManager.toggleOverlayCollapsed() },
          onCloseRequested = {
            sessionManager.stopScreenShare()
            sessionManager.disableFloatingOverlay()
            tearDownOverlayAndStop()
          },
        )
      overlayController = controller
      sessionManager.attachOverlayGestureGuard { rect, block ->
        controller.runAvoidingOverlap(rect, block)
      }
    }
    overlayController?.show(sessionManager.uiState.value)
  }

  private fun tearDownOverlayAndStop() {
    stateObserverJob?.cancel()
    stateObserverJob = null
    sessionManager.attachOverlayGestureGuard(null)
    overlayController?.dismiss()
    overlayController = null
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  override fun onDestroy() {
    stateObserverJob?.cancel()
    sessionManager.attachOverlayGestureGuard(null)
    overlayController?.dismiss()
    overlayController = null
    sessionManager.stopScreenShare()
    sessionManager.disableFloatingOverlay()
    serviceScope.cancel()
    super.onDestroy()
  }

  private fun ensureNotificationChannel() {
    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (manager.getNotificationChannel(CHANNEL_ID) != null) return
    val channel =
      NotificationChannel(
        CHANNEL_ID,
        getString(R.string.skydive_task_title),
        NotificationManager.IMPORTANCE_LOW,
      )
    manager.createNotificationChannel(channel)
  }

  private fun buildNotification(): Notification {
    val openAppIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    val openAppPendingIntent =
      PendingIntent.getActivity(
        this,
        201,
        openAppIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val showOverlayIntent =
      Intent(this, SkyDiveForegroundService::class.java).apply { action = ACTION_SHOW_OVERLAY }
    val showPendingIntent =
      PendingIntent.getService(
        this,
        202,
        showOverlayIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val stopIntent =
      Intent(this, SkyDiveForegroundService::class.java).apply { action = ACTION_STOP }
    val stopPendingIntent =
      PendingIntent.getService(
        this,
        203,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle(getString(R.string.skydive_notification_title))
      .setContentText(getString(R.string.skydive_notification_text))
      .setContentIntent(openAppPendingIntent)
      .setOngoing(true)
      .addAction(0, getString(R.string.skydive_notification_show), showPendingIntent)
      .addAction(0, getString(R.string.skydive_notification_stop), stopPendingIntent)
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
    private const val ACTION_START = "com.google.ai.edge.gallery.skydive.ACTION_START"
    private const val ACTION_START_WITH_PROJECTION =
      "com.google.ai.edge.gallery.skydive.ACTION_START_WITH_PROJECTION"
    private const val ACTION_STOP = "com.google.ai.edge.gallery.skydive.ACTION_STOP"
    private const val ACTION_SHOW_OVERLAY =
      "com.google.ai.edge.gallery.skydive.ACTION_SHOW_OVERLAY"
    private const val EXTRA_RESULT_CODE = "extra_result_code"
    private const val EXTRA_RESULT_DATA = "extra_result_data"

    fun startService(context: Context) {
      val intent = Intent(context, SkyDiveForegroundService::class.java).apply { action = ACTION_START }
      ContextCompat.startForegroundService(context, intent)
    }

    fun startWithProjection(context: Context, resultCode: Int, data: Intent) {
      val intent =
        Intent(context, SkyDiveForegroundService::class.java).apply {
          action = ACTION_START_WITH_PROJECTION
          putExtra(EXTRA_RESULT_CODE, resultCode)
          putExtra(EXTRA_RESULT_DATA, data)
        }
      ContextCompat.startForegroundService(context, intent)
    }

    fun showOrRecenterOverlay(context: Context) {
      val intent =
        Intent(context, SkyDiveForegroundService::class.java).apply {
          action = ACTION_SHOW_OVERLAY
        }
      runCatching { context.startService(intent) }
    }

    fun stopService(context: Context) {
      val intent = Intent(context, SkyDiveForegroundService::class.java).apply { action = ACTION_STOP }
      runCatching { context.startService(intent) }
    }
  }
}
