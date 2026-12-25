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

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatScreenShareOverlayUiModel
import kotlin.math.abs
import kotlin.math.roundToInt

private const val TAG = "AGLiveChatScreenOverlay"
private const val CAPTURE_FLASH_WINDOW_MS = 1_600L

/**
 * Floating draggable capsule overlay shown over other apps when Live Chat Screen Share is active
 * and overlay permission is granted. Mirrors voice status and provides 1-tap mute, interrupt,
 * open-in-app, and stop-sharing controls without covering the shared screen.
 */
class LiveChatScreenShareOverlayController(
  private val context: Context,
  private val onToggleMic: () -> Unit,
  private val onInterrupt: () -> Unit,
  private val onReturnToApp: () -> Unit,
  private val onStopScreenShare: () -> Unit,
) {
  private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

  private var rootContainer: LinearLayout? = null
  private var layoutParams: WindowManager.LayoutParams? = null
  private var statusDotDrawable: GradientDrawable? = null
  private var statusTextView: TextView? = null
  private var micButton: ImageButton? = null
  private var micButtonBg: GradientDrawable? = null
  private var stopAiButton: ImageButton? = null

  val isShowing: Boolean
    get() = rootContainer != null

  @SuppressLint("ClickableViewAccessibility")
  fun show(initialState: LiveChatScreenShareOverlayUiModel) {
    if (rootContainer != null) {
      update(initialState)
      return
    }
    val params =
      WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
          WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
      ).apply {
        gravity = Gravity.TOP or Gravity.START
        val bounds = windowManager.currentWindowMetrics.bounds
        val estimatedWidth = dp(248)
        x = ((bounds.width() - estimatedWidth) / 2).coerceAtLeast(dp(12))
        y = dp(48)
      }

    val containerBg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(999).toFloat()
        setColor(Color.argb(236, 20, 23, 30))
        setStroke(dp(1), Color.argb(90, 255, 255, 255))
      }

    val container =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = containerBg
        elevation = dp(10).toFloat()
        setPadding(dp(12), dp(6), dp(8), dp(6))
      }

    val dotDrawable =
      GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#4ADE80"))
      }
    statusDotDrawable = dotDrawable
    val dotView =
      View(context).apply {
        background = dotDrawable
        layoutParams =
          LinearLayout.LayoutParams(dp(9), dp(9)).apply {
            marginEnd = dp(8)
          }
      }

    val label =
      TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(Color.WHITE)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        maxLines = 1
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
          ).apply {
            marginEnd = dp(8)
          }
      }
    statusTextView = label

    val micBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    micButtonBg = micBg
    val micBtn =
      createCircleIconButton(
        iconResId = R.drawable.ic_livechat_mic,
        contentDescription = context.getString(R.string.livechat_cd_mute_mic),
        bg = micBg,
        onClick = onToggleMic,
      )
    micButton = micBtn

    val stopAiBg =
      GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#DC2626"))
      }
    val stopAiBtn =
      createCircleIconButton(
        iconResId = R.drawable.ic_livechat_stop,
        contentDescription = context.getString(R.string.livechat_cd_interrupt),
        bg = stopAiBg,
        onClick = onInterrupt,
      )
    stopAiButton = stopAiBtn

    val openBg =
      GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.argb(46, 255, 255, 255))
      }
    val openBtn =
      createCircleIconButton(
        iconResId = R.drawable.ic_livechat_open_in_new,
        contentDescription = context.getString(R.string.livechat_screen_share_return_cd),
        bg = openBg,
        onClick = onReturnToApp,
      )

    val closeBg =
      GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.argb(46, 255, 255, 255))
      }
    val closeBtn =
      createCircleIconButton(
        iconResId = R.drawable.ic_livechat_close,
        contentDescription = context.getString(R.string.livechat_screen_share_stop_cd),
        bg = closeBg,
        onClick = onStopScreenShare,
      )

    container.addView(dotView)
    container.addView(label)
    container.addView(micBtn)
    container.addView(stopAiBtn)
    container.addView(openBtn)
    container.addView(closeBtn)

    attachDragTouchListener(container)

    try {
      windowManager.addView(container, params)
      rootContainer = container
      layoutParams = params
      update(initialState)
    } catch (e: Exception) {
      Log.e(TAG, "Failed adding Live Chat Screen Share overlay", e)
      rootContainer = null
      layoutParams = null
    }
  }

  fun update(state: LiveChatScreenShareOverlayUiModel) {
    val label = statusTextView ?: return
    val micBtn = micButton ?: return
    val micBg = micButtonBg ?: return
    val stopBtn = stopAiButton ?: return
    val dot = statusDotDrawable ?: return

    val recentlyCaptured =
      state.lastCapturedAtMs > 0L &&
        (System.currentTimeMillis() - state.lastCapturedAtMs) <= CAPTURE_FLASH_WINDOW_MS

    val statusText =
      when {
        state.isSpeakingTts -> context.getString(R.string.livechat_status_speaking)
        state.isRunningInference -> context.getString(R.string.livechat_status_thinking)
        recentlyCaptured -> context.getString(R.string.livechat_screen_share_captured_short)
        state.isLiveSessionActive -> context.getString(R.string.livechat_status_listening)
        state.phase == LiveChatPhase.WARMING -> context.getString(R.string.livechat_status_ready)
        else -> context.getString(R.string.livechat_status_paused)
      }
    label.text = statusText

    val dotColor =
      when {
        recentlyCaptured -> Color.parseColor("#34D399")
        state.isSpeakingTts -> Color.parseColor("#60A5FA")
        state.isRunningInference -> Color.parseColor("#FBBF24")
        state.isLiveSessionActive -> Color.parseColor("#4ADE80")
        else -> Color.parseColor("#9CA3AF")
      }
    dot.setColor(dotColor)

    micBtn.setImageResource(
      if (state.isLiveSessionActive) R.drawable.ic_livechat_mic else R.drawable.ic_livechat_mic_off
    )
    micBtn.contentDescription =
      if (state.isLiveSessionActive) {
        context.getString(R.string.livechat_cd_mute_mic)
      } else {
        context.getString(R.string.livechat_cd_resume_mic)
      }
    micBg.setColor(
      if (state.isLiveSessionActive) Color.parseColor("#2563EB") else Color.argb(60, 255, 255, 255)
    )

    stopBtn.visibility =
      if (state.isSpeakingTts || state.isRunningInference) View.VISIBLE else View.GONE
  }

  fun dismiss() {
    val view = rootContainer ?: return
    rootContainer = null
    layoutParams = null
    statusDotDrawable = null
    statusTextView = null
    micButton = null
    micButtonBg = null
    stopAiButton = null
    runCatching { windowManager.removeView(view) }
  }

  private fun createCircleIconButton(
    iconResId: Int,
    contentDescription: String,
    bg: GradientDrawable,
    onClick: () -> Unit,
  ): ImageButton =
    ImageButton(context).apply {
      setImageResource(iconResId)
      scaleType = ImageView.ScaleType.CENTER_INSIDE
      background = bg
      this.contentDescription = contentDescription
      setPadding(dp(7), dp(7), dp(7), dp(7))
      layoutParams =
        LinearLayout.LayoutParams(dp(32), dp(32)).apply {
          marginStart = dp(4)
        }
      setOnClickListener { onClick() }
    }

  @SuppressLint("ClickableViewAccessibility")
  private fun attachDragTouchListener(view: View) {
    var downRawX = 0f
    var downRawY = 0f
    var startParamX = 0
    var startParamY = 0
    var dragging = false

    view.setOnTouchListener { _, event ->
      val params = layoutParams ?: return@setOnTouchListener false
      val root = rootContainer ?: return@setOnTouchListener false
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          downRawX = event.rawX
          downRawY = event.rawY
          startParamX = params.x
          startParamY = params.y
          dragging = false
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = event.rawX - downRawX
          val dy = event.rawY - downRawY
          if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
            dragging = true
          }
          if (dragging) {
            val bounds = windowManager.currentWindowMetrics.bounds
            val maxX = (bounds.width() - root.width.coerceAtLeast(dp(120))).coerceAtLeast(0)
            val maxY = (bounds.height() - root.height.coerceAtLeast(dp(44))).coerceAtLeast(0)
            params.x = (startParamX + dx.roundToInt()).coerceIn(0, maxX)
            params.y = (startParamY + dy.roundToInt()).coerceIn(0, maxY)
            runCatching { windowManager.updateViewLayout(root, params) }
          }
          dragging
        }
        MotionEvent.ACTION_UP,
        MotionEvent.ACTION_CANCEL -> {
          dragging
        }
        else -> false
      }
    }
  }

  private fun dp(value: Int): Int =
    TypedValue.applyDimension(
      TypedValue.COMPLEX_UNIT_DIP,
      value.toFloat(),
      context.resources.displayMetrics,
    )
      .roundToInt()
}
