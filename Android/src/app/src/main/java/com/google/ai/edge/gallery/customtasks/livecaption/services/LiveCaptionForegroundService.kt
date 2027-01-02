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

package com.google.ai.edge.gallery.customtasks.livecaption.services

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
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val TAG = "AGLiveCaptionService"
private const val CHANNEL_ID = "live_caption_channel"
private const val NOTIFICATION_ID = 4102

/**
 * Foreground `mediaProjection` service hosting the device playback audio capture pipeline and the
 * floating draggable/resizeable Live Caption overlay window.
 */
@AndroidEntryPoint
class LiveCaptionForegroundService : Service() {

  @Inject lateinit var sessionManager: LiveCaptionSessionManager

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var overlayController: LiveCaptionFloatingWindowController? = null
  private var stateObserverJob: Job? = null
  private var lastNotifiedTouchLocked: Boolean = false
  private var lastNotifiedIncludeMic: Boolean = false

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> {
        serviceScope.launch {
          sessionManager.stopSession()
          tearDownOverlayAndStop()
        }
        return START_NOT_STICKY
      }
      ACTION_SHOW_OVERLAY -> {
        sessionManager.setOverlayMinimizedToBubble(false)
        ensureOverlayVisible()
        overlayController?.recenter()
        return START_NOT_STICKY
      }
      ACTION_UNLOCK_OVERLAY -> {
        sessionManager.setOverlayTouchLocked(false)
        return START_NOT_STICKY
      }
      ACTION_START -> {
        lastNotifiedTouchLocked = false
        lastNotifiedIncludeMic = sessionManager.uiState.value.includeMicrophone
        ensureNotificationChannel()
        val hasRecordAudio =
          ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val serviceType =
          if (hasRecordAudio) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
              ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
          } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
          }
        startForeground(
          NOTIFICATION_ID,
          buildNotification(isTouchLocked = false, includeMicrophone = lastNotifiedIncludeMic),
          serviceType,
        )

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData = extractResultDataIntent(intent)
        if (resultCode != Activity.RESULT_OK || resultData == null) {
          Log.w(TAG, "Missing valid MediaProjection result payload")
          tearDownOverlayAndStop()
          return START_NOT_STICKY
        }

        val projectionManager =
          getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection =
          try {
            projectionManager.getMediaProjection(resultCode, resultData)
          } catch (e: Exception) {
            Log.e(TAG, "Failed obtaining MediaProjection", e)
            null
          }
        if (projection == null) {
          tearDownOverlayAndStop()
          return START_NOT_STICKY
        }

        ensureOverlayVisible()
        observeSessionState()
        serviceScope.launch {
          val started = sessionManager.startWithMediaProjection(projection)
          if (!started) {
            tearDownOverlayAndStop()
          }
        }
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
          if (
            lastNotifiedTouchLocked != state.isOverlayTouchLocked ||
              lastNotifiedIncludeMic != state.includeMicrophone
          ) {
            lastNotifiedTouchLocked = state.isOverlayTouchLocked
            lastNotifiedIncludeMic = state.includeMicrophone
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(
              NOTIFICATION_ID,
              buildNotification(
                isTouchLocked = state.isOverlayTouchLocked,
                includeMicrophone = state.includeMicrophone,
              ),
            )
          }
          if (state.isFloatingWindowVisible && Settings.canDrawOverlays(this@LiveCaptionForegroundService)) {
            if (overlayController?.isShowing != true) {
              ensureOverlayVisible()
            }
            overlayController?.update(state)
          } else {
            overlayController?.dismiss()
          }
        }
      }
  }

  private fun ensureOverlayVisible() {
    if (!Settings.canDrawOverlays(this)) return
    if (overlayController == null) {
      overlayController =
        LiveCaptionFloatingWindowController(
          context = this,
          onTogglePause = { sessionManager.togglePause() },
          onCycleOpacity = { sessionManager.cycleOverlayOpacity() },
          onCycleFontSize = { sessionManager.cycleFontSize() },
          onDisplayModeSelected = { mode -> sessionManager.setDisplayMode(mode) },
          onOverlayStyleSelected = { style -> sessionManager.setOverlayStyle(style) },
          onToggleTouchLock = { sessionManager.toggleOverlayTouchLock() },
          onToggleCompactMode = { sessionManager.toggleOverlayCompactMode() },
          onToggleMinimizeToBubble = { sessionManager.toggleOverlayMinimizedToBubble() },
          onStopRequested = {
            serviceScope.launch {
              sessionManager.stopSession()
              tearDownOverlayAndStop()
            }
          },
        )
    }
    overlayController?.show(sessionManager.uiState.value)
  }

  private fun tearDownOverlayAndStop() {
    stateObserverJob?.cancel()
    stateObserverJob = null
    overlayController?.dismiss()
    overlayController = null
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  override fun onDestroy() {
    stateObserverJob?.cancel()
    overlayController?.dismiss()
    overlayController = null
    serviceScope.launch { sessionManager.stopSession() }
    serviceScope.cancel()
    super.onDestroy()
  }

  private fun ensureNotificationChannel() {
    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (manager.getNotificationChannel(CHANNEL_ID) != null) return
    val channel =
      NotificationChannel(
        CHANNEL_ID,
        getString(R.string.livecaption_task_title),
        NotificationManager.IMPORTANCE_LOW,
      )
    manager.createNotificationChannel(channel)
  }

  private fun buildNotification(
    isTouchLocked: Boolean = false,
    includeMicrophone: Boolean = false,
  ): Notification {
    val openAppIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    val openAppPendingIntent =
      PendingIntent.getActivity(
        this,
        101,
        openAppIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val stopIntent = Intent(this, LiveCaptionForegroundService::class.java).apply { action = ACTION_STOP }
    val stopPendingIntent =
      PendingIntent.getService(
        this,
        102,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val bodyRes =
      if (includeMicrophone) R.string.livecaption_notification_text_with_mic
      else R.string.livecaption_notification_text
    val builder =
      NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle(getString(R.string.livecaption_notification_title))
        .setContentText(getString(bodyRes))
        .setContentIntent(openAppPendingIntent)
        .setOngoing(true)
        .addAction(
          0,
          getString(R.string.livecaption_notification_stop),
          stopPendingIntent,
        )
    if (isTouchLocked) {
      val unlockIntent =
        Intent(this, LiveCaptionForegroundService::class.java).apply {
          action = ACTION_UNLOCK_OVERLAY
        }
      val unlockPendingIntent =
        PendingIntent.getService(
          this,
          103,
          unlockIntent,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
      builder.addAction(
        0,
        getString(R.string.livecaption_notification_unlock),
        unlockPendingIntent,
      )
    }
    return builder.build()
  }

  @Suppress("DEPRECATION")
  private fun extractResultDataIntent(intent: Intent): Intent? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
    } else {
      intent.getParcelableExtra(EXTRA_RESULT_DATA)
    }

  companion object {
    private const val ACTION_START = "com.google.ai.edge.gallery.livecaption.ACTION_START"
    private const val ACTION_STOP = "com.google.ai.edge.gallery.livecaption.ACTION_STOP"
    private const val ACTION_SHOW_OVERLAY =
      "com.google.ai.edge.gallery.livecaption.ACTION_SHOW_OVERLAY"
    private const val ACTION_UNLOCK_OVERLAY =
      "com.google.ai.edge.gallery.livecaption.ACTION_UNLOCK_OVERLAY"
    private const val EXTRA_RESULT_CODE = "extra_result_code"
    private const val EXTRA_RESULT_DATA = "extra_result_data"

    fun startWithProjection(context: Context, resultCode: Int, data: Intent) {
      val intent =
        Intent(context, LiveCaptionForegroundService::class.java).apply {
          action = ACTION_START
          putExtra(EXTRA_RESULT_CODE, resultCode)
          putExtra(EXTRA_RESULT_DATA, data)
        }
      ContextCompat.startForegroundService(context, intent)
    }

    fun showOrRecenterOverlay(context: Context) {
      val intent =
        Intent(context, LiveCaptionForegroundService::class.java).apply {
          action = ACTION_SHOW_OVERLAY
        }
      runCatching { context.startService(intent) }
    }

    fun stopService(context: Context) {
      val intent =
        Intent(context, LiveCaptionForegroundService::class.java).apply {
          action = ACTION_STOP
        }
      runCatching { context.startService(intent) }
    }
  }
}
