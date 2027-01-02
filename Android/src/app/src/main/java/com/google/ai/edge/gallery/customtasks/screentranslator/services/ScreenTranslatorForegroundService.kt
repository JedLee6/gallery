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

package com.google.ai.edge.gallery.customtasks.screentranslator.services

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.ai.edge.gallery.MainActivity
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslateMode
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val CHANNEL_ID = "screen_translator_channel"
private const val NOTIFICATION_ID = 4401

/**
 * Foreground service hosting the persistent Screen Translator floating bubble and optional
 * `mediaProjection` screen capture stream across applications, games, manga, and chats.
 */
@AndroidEntryPoint
class ScreenTranslatorForegroundService : Service() {

  @Inject lateinit var sessionManager: ScreenTranslatorSessionManager

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var overlayController: ScreenTranslatorOverlayController? = null
  private var stateObserverJob: Job? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    ensureNotificationChannel()
    when (intent?.action) {
      ACTION_STOP -> {
        sessionManager.disableBubble()
        tearDownOverlayAndStop()
        return START_NOT_STICKY
      }
      ACTION_SHOW_BUBBLE -> {
        ensureOverlayVisible()
        overlayController?.recenterBubble()
        return START_NOT_STICKY
      }
      ACTION_SCAN_SCREEN -> {
        ensureOverlayVisible()
        sessionManager.triggerModeAction(ScreenTranslateMode.FULL_SCREEN)
        return START_NOT_STICKY
      }
      ACTION_START_WITH_PROJECTION -> {
        startForeground(
          NOTIFICATION_ID,
          buildNotification(),
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
        )
        sessionManager.onBubbleServiceStarted()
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
        startForeground(
          NOTIFICATION_ID,
          buildNotification(),
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        sessionManager.onBubbleServiceStarted()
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
          if (state.isBubbleEnabled && Settings.canDrawOverlays(this@ScreenTranslatorForegroundService)) {
            if (overlayController?.isShowing != true) {
              ensureOverlayVisible()
            }
            overlayController?.update(state)
          } else {
            overlayController?.dismiss()
            if (!state.isBubbleEnabled) {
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
        ScreenTranslatorOverlayController(
          context = this,
          onBubbleTapped = { sessionManager.triggerModeAction() },
          onToggleQuickMenu = { sessionManager.toggleQuickMenuExpanded() },
          onTriggerMode = { mode -> sessionManager.triggerModeAction(mode) },
          onDropSpotTranslate = { x, y -> sessionManager.triggerBubbleDropSpotTranslate(x, y) },
          onSubmitRegion = { rect, copyOnly -> sessionManager.submitSelectedRegion(rect, copyOnly) },
          onToggleBlockSelection = { id -> sessionManager.toggleBlockSelection(id) },
          onSelectAllBlocks = { selected -> sessionManager.selectAllBlocks(selected) },
          onCopyBlock = { text -> sessionManager.copySingleBlock(text) },
          onCopyAllBlocks = { preferTranslated ->
            sessionManager.copyAllOrSelectedBlocks(preferTranslated)
          },
          onTranslateSelectedBlocks = { sessionManager.translateSelectedCopyBlocks() },
          onToggleShowOriginal = { sessionManager.toggleShowOriginalOnOverlay() },
          onToggleAutoLoop = { sessionManager.toggleAutoLoop() },
          onTranslateInputDraft = { text, insertNow ->
            sessionManager.translateCustomInputDraftAndMaybeInsert(text, insertNow)
          },
          onApplyInputTranslation = { txt -> sessionManager.applyTranslatedTextToChatInput(txt) },
          onUndoInputReplacement = { sessionManager.undoChatInputReplacement() },
          onSwapLanguages = { sessionManager.swapTargetLanguages() },
          onDismissOverlay = { sessionManager.dismissOverlayResults() },
          onOpenAppSettings = {
            sessionManager.collapseQuickMenu()
            val intent =
              Intent(this, MainActivity::class.java).apply {
                flags =
                  Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
              }
            runCatching { startActivity(intent) }
          },
          onStopBubble = {
            sessionManager.disableBubble()
            tearDownOverlayAndStop()
          },
        )
      overlayController = controller
      sessionManager.attachOverlayCaptureHideGuard { block ->
        controller.runWithOverlaysHidden(block)
      }
    }
    overlayController?.show(sessionManager.uiState.value)
  }

  private fun tearDownOverlayAndStop() {
    stateObserverJob?.cancel()
    stateObserverJob = null
    sessionManager.attachOverlayCaptureHideGuard(null)
    overlayController?.dismiss()
    overlayController = null
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  override fun onDestroy() {
    stateObserverJob?.cancel()
    sessionManager.attachOverlayCaptureHideGuard(null)
    overlayController?.dismiss()
    overlayController = null
    sessionManager.disableBubble()
    serviceScope.cancel()
    super.onDestroy()
  }

  private fun ensureNotificationChannel() {
    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (manager.getNotificationChannel(CHANNEL_ID) != null) return
    val channel =
      NotificationChannel(
        CHANNEL_ID,
        getString(R.string.screentranslator_task_title),
        NotificationManager.IMPORTANCE_LOW,
      ).apply { setShowBadge(false) }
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
        401,
        openAppIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val scanIntent =
      Intent(this, ScreenTranslatorForegroundService::class.java).apply { action = ACTION_SCAN_SCREEN }
    val scanPendingIntent =
      PendingIntent.getService(
        this,
        402,
        scanIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val stopIntent =
      Intent(this, ScreenTranslatorForegroundService::class.java).apply { action = ACTION_STOP }
    val stopPendingIntent =
      PendingIntent.getService(
        this,
        403,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle(getString(R.string.screentranslator_notification_title))
      .setContentText(getString(R.string.screentranslator_notification_text))
      .setContentIntent(openAppPendingIntent)
      .setOngoing(true)
      .addAction(0, getString(R.string.screentranslator_notification_scan), scanPendingIntent)
      .addAction(0, getString(R.string.screentranslator_notification_stop), stopPendingIntent)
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
    private const val ACTION_START = "com.google.ai.edge.gallery.screentranslator.ACTION_START"
    private const val ACTION_START_WITH_PROJECTION =
      "com.google.ai.edge.gallery.screentranslator.ACTION_START_WITH_PROJECTION"
    private const val ACTION_STOP = "com.google.ai.edge.gallery.screentranslator.ACTION_STOP"
    private const val ACTION_SHOW_BUBBLE =
      "com.google.ai.edge.gallery.screentranslator.ACTION_SHOW_BUBBLE"
    private const val ACTION_SCAN_SCREEN =
      "com.google.ai.edge.gallery.screentranslator.ACTION_SCAN_SCREEN"
    private const val EXTRA_RESULT_CODE = "extra_result_code"
    private const val EXTRA_RESULT_DATA = "extra_result_data"

    fun startService(context: Context) {
      val intent =
        Intent(context, ScreenTranslatorForegroundService::class.java).apply { action = ACTION_START }
      ContextCompat.startForegroundService(context, intent)
    }

    fun startWithProjection(context: Context, resultCode: Int, data: Intent) {
      val intent =
        Intent(context, ScreenTranslatorForegroundService::class.java).apply {
          action = ACTION_START_WITH_PROJECTION
          putExtra(EXTRA_RESULT_CODE, resultCode)
          putExtra(EXTRA_RESULT_DATA, data)
        }
      ContextCompat.startForegroundService(context, intent)
    }

    fun showOrRecenterBubble(context: Context) {
      val intent =
        Intent(context, ScreenTranslatorForegroundService::class.java).apply {
          action = ACTION_SHOW_BUBBLE
        }
      runCatching { context.startService(intent) }
    }

    fun stopService(context: Context) {
      val intent =
        Intent(context, ScreenTranslatorForegroundService::class.java).apply { action = ACTION_STOP }
      runCatching { context.startService(intent) }
    }
  }
}
