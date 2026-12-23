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

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livecaption.models.FloatingWindowBounds
import com.google.ai.edge.gallery.customtasks.livecaption.models.FloatingWindowBoundsCalculator
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionDisplayMode
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionFontSize
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionUiState
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toEnglishName
import kotlin.math.abs
import kotlin.math.roundToInt

private const val TAG = "AGLiveCaptionOverlay"
private const val RECENT_ENTRIES_IN_OVERLAY = 5

/**
 * Manages the semi-transparent, draggable, and resizeable `TYPE_APPLICATION_OVERLAY` window used
 * to display live transcribed captions and optional AI translations over any app.
 */
class LiveCaptionFloatingWindowController(
  private val context: Context,
  private val onTogglePause: () -> Unit,
  private val onCycleOpacity: () -> Unit,
  private val onCycleFontSize: () -> Unit,
  private val onStopRequested: () -> Unit,
) {
  private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

  private var rootView: FrameLayout? = null
  private var containerBg: GradientDrawable? = null
  private var statusDotView: View? = null
  private var statusDotDrawable: GradientDrawable? = null
  private var titleTextView: TextView? = null
  private var scrollView: ScrollView? = null
  private var originalTextView: TextView? = null
  private var translatedTextView: TextView? = null
  private var layoutParams: WindowManager.LayoutParams? = null
  private var lastRenderedTextKey: String = ""

  val isShowing: Boolean
    get() = rootView != null

  @SuppressLint("ClickableViewAccessibility")
  fun show(initialState: LiveCaptionUiState) {
    if (rootView != null) {
      update(initialState)
      return
    }
    val metrics = context.resources.displayMetrics
    val screenW = metrics.widthPixels
    val screenH = metrics.heightPixels
    val initialWidth = (screenW * 0.88f).roundToInt().coerceAtLeast(dp(240))
    val initialHeight = dp(180).coerceAtMost((screenH * 0.45f).roundToInt())
    val initialX = ((screenW - initialWidth) / 2).coerceAtLeast(dp(8))
    val initialY = dp(84)

    val params =
      WindowManager.LayoutParams(
        initialWidth,
        initialHeight,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
          WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
      ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = initialX
        y = initialY
      }

    val bg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(16).toFloat()
        setStroke(dp(1), Color.argb(95, 255, 255, 255))
      }
    containerBg = bg

    val root =
      FrameLayout(context).apply {
        background = bg
        elevation = dp(8).toFloat()
        clipChildren = true
        clipToPadding = true
      }

    val column =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams =
          FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
          )
      }

    // Header bar (draggable handle + status badge + compact controls)
    val header =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(6), dp(8), dp(4))
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
          )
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
          LinearLayout.LayoutParams(dp(8), dp(8)).apply {
            marginEnd = dp(8)
          }
      }
    statusDotView = dotView

    val titleView =
      TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(Color.argb(235, 240, 244, 255))
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        maxLines = 1
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
      }
    titleTextView = titleView

    val pauseBtn = createHeaderChipButton("❚❚") { onTogglePause() }
    val opacityBtn = createHeaderChipButton("◐") { onCycleOpacity() }
    val fontBtn = createHeaderChipButton("A+") { onCycleFontSize() }
    val closeBtn = createHeaderChipButton("✕") { onStopRequested() }

    header.addView(dotView)
    header.addView(titleView)
    header.addView(pauseBtn)
    header.addView(opacityBtn)
    header.addView(fontBtn)
    header.addView(closeBtn)

    // Scrollable caption body
    val scroll =
      ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        setPadding(dp(14), dp(2), dp(22), dp(14))
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
          )
      }
    scrollView = scroll

    val captionStack =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams =
          FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
          )
      }

    val originalView =
      TextView(context).apply {
        setTextColor(Color.WHITE)
        setShadowLayer(3f, 0f, 1.5f, Color.argb(180, 0, 0, 0))
        setLineSpacing(dp(2).toFloat(), 1.08f)
      }
    originalTextView = originalView

    val translatedView =
      TextView(context).apply {
        setTextColor(Color.parseColor("#8CE6FF"))
        setShadowLayer(3f, 0f, 1.5f, Color.argb(190, 0, 0, 0))
        setLineSpacing(dp(2).toFloat(), 1.08f)
        setPadding(0, dp(6), 0, 0)
      }
    translatedTextView = translatedView

    captionStack.addView(originalView)
    captionStack.addView(translatedView)
    scroll.addView(captionStack)

    column.addView(header)
    column.addView(scroll)
    root.addView(column)

    // Visible bottom-right resize corner handle
    val resizeGrip =
      ResizeCornerGripView(context).apply {
        val gripSize = dp(34)
        layoutParams =
          FrameLayout.LayoutParams(gripSize, gripSize).apply {
            gravity = Gravity.BOTTOM or Gravity.END
          }
      }
    root.addView(resizeGrip)

    attachDragBehavior(header)
    attachDragBehavior(scroll)
    attachResizeBehavior(resizeGrip)

    try {
      windowManager.addView(root, params)
      rootView = root
      layoutParams = params
      update(initialState)
    } catch (e: Exception) {
      Log.e(TAG, "Failed adding Live Caption overlay window", e)
      rootView = null
      layoutParams = null
    }
  }

  fun recenter() {
    val view = rootView ?: return
    val params = layoutParams ?: return
    val metrics = context.resources.displayMetrics
    params.x = ((metrics.widthPixels - params.width) / 2).coerceAtLeast(dp(8))
    params.y = dp(84)
    runCatching { windowManager.updateViewLayout(view, params) }
  }

  fun update(state: LiveCaptionUiState) {
    val bg = containerBg ?: return
    val alphaInt = (state.overlayOpacity.coerceIn(0.25f, 0.96f) * 255).roundToInt()
    bg.setColor(Color.argb(alphaInt, 15, 18, 24))
    bg.setStroke(dp(1), Color.argb((alphaInt * 0.45f).roundToInt().coerceIn(45, 140), 255, 255, 255))

    statusDotDrawable?.setColor(
      if (state.isPaused) Color.parseColor("#FBBF24") else Color.parseColor("#4ADE80")
    )

    val titleText =
      when {
        state.isPaused -> context.getString(R.string.livecaption_paused_overlay_text)
        state.translationEnabled && state.selectedAiModel != null ->
          "${context.getString(R.string.livecaption_task_title)} • ${state.targetLanguage.toEnglishName()}"
        else -> context.getString(R.string.livecaption_task_title)
      }
    titleTextView?.text = titleText

    val font: LiveCaptionFontSize = state.fontSize
    originalTextView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, font.originalSp)
    translatedTextView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, font.translatedSp)

    val recentEntries = state.entries.takeLast(RECENT_ENTRIES_IN_OVERLAY)
    val liveTail = state.liveOriginalText.trim()

    val showOriginal =
      state.displayMode == LiveCaptionDisplayMode.BILINGUAL ||
        state.displayMode == LiveCaptionDisplayMode.ORIGINAL_ONLY ||
        !state.translationEnabled
    val showTranslated =
      state.translationEnabled &&
        (state.displayMode == LiveCaptionDisplayMode.BILINGUAL ||
          state.displayMode == LiveCaptionDisplayMode.TRANSLATED_ONLY)

    val origBuilder = SpannableStringBuilder()
    for (entry in recentEntries) {
      if (entry.sourceText.isBlank()) continue
      if (origBuilder.isNotEmpty()) origBuilder.append('\n')
      origBuilder.append(entry.sourceText.trim())
    }
    if (liveTail.isNotEmpty()) {
      if (origBuilder.isNotEmpty()) origBuilder.append('\n')
      val start = origBuilder.length
      origBuilder.append(liveTail)
      origBuilder.setSpan(
        ForegroundColorSpan(ColorUtils.setAlphaComponent(Color.WHITE, 215)),
        start,
        origBuilder.length,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
      )
      origBuilder.setSpan(
        StyleSpan(Typeface.ITALIC),
        start,
        origBuilder.length,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
      )
    }

    val transBuilder = SpannableStringBuilder()
    for (entry in recentEntries) {
      val line =
        when {
          entry.translatedText.isNotBlank() -> entry.translatedText.trim()
          entry.isTranslating -> "…"
          else -> ""
        }
      if (line.isNotEmpty()) {
        if (transBuilder.isNotEmpty()) transBuilder.append('\n')
        transBuilder.append(line)
      }
    }

    val hasAnyContent = origBuilder.isNotEmpty() || transBuilder.isNotEmpty()
    val origTv = originalTextView
    val transTv = translatedTextView
    if (origTv != null && transTv != null) {
      if (!hasAnyContent) {
        origTv.visibility = View.VISIBLE
        origTv.text =
          if (state.isPaused) {
            context.getString(R.string.livecaption_paused_overlay_text)
          } else {
            context.getString(R.string.livecaption_waiting_audio)
          }
        origTv.setTextColor(Color.argb(190, 220, 228, 240))
        transTv.visibility = View.GONE
      } else {
        origTv.setTextColor(Color.WHITE)
        origTv.visibility = if (showOriginal && origBuilder.isNotEmpty()) View.VISIBLE else View.GONE
        origTv.text = origBuilder
        transTv.visibility =
          if (showTranslated && transBuilder.isNotEmpty()) View.VISIBLE else View.GONE
        transTv.text = transBuilder
      }
    }

    val newKey = "$origBuilder|$transBuilder|$showOriginal|$showTranslated|${state.isPaused}"
    if (newKey != lastRenderedTextKey) {
      lastRenderedTextKey = newKey
      scrollView?.post { scrollView?.fullScroll(View.FOCUS_DOWN) }
    }
  }

  fun dismiss() {
    val view = rootView
    rootView = null
    layoutParams = null
    containerBg = null
    statusDotView = null
    statusDotDrawable = null
    titleTextView = null
    scrollView = null
    originalTextView = null
    translatedTextView = null
    if (view != null) {
      runCatching { windowManager.removeView(view) }
    }
  }

  private fun createHeaderChipButton(label: String, onClick: () -> Unit): TextView {
    val pillBg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10).toFloat()
        setColor(Color.argb(55, 255, 255, 255))
      }
    return TextView(context).apply {
      text = label
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
      setTextColor(Color.WHITE)
      gravity = Gravity.CENTER
      background = pillBg
      setPadding(dp(7), dp(3), dp(7), dp(3))
      layoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
          )
          .apply { marginStart = dp(5) }
      setOnClickListener { onClick() }
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun attachDragBehavior(target: View) {
    var downRawX = 0f
    var downRawY = 0f
    var startX = 0
    var startY = 0
    var isDragging = false

    target.setOnTouchListener { _, event ->
      val view = rootView ?: return@setOnTouchListener false
      val params = layoutParams ?: return@setOnTouchListener false
      val metrics = context.resources.displayMetrics
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          downRawX = event.rawX
          downRawY = event.rawY
          startX = params.x
          startY = params.y
          isDragging = false
          false
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = (event.rawX - downRawX).roundToInt()
          val dy = (event.rawY - downRawY).roundToInt()
          if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
            isDragging = true
          }
          if (isDragging) {
            val next =
              FloatingWindowBoundsCalculator.clampMove(
                current = FloatingWindowBounds(startX, startY, params.width, params.height),
                deltaX = dx,
                deltaY = dy,
                screenWidth = metrics.widthPixels,
                screenHeight = metrics.heightPixels,
                edgeMarginPx = dp(6),
              )
            params.x = next.x
            params.y = next.y
            runCatching { windowManager.updateViewLayout(view, params) }
            true
          } else {
            false
          }
        }
        MotionEvent.ACTION_UP,
        MotionEvent.ACTION_CANCEL -> {
          val consumed = isDragging
          isDragging = false
          consumed
        }
        else -> false
      }
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun attachResizeBehavior(handle: View) {
    var downRawX = 0f
    var downRawY = 0f
    var startW = 0
    var startH = 0
    var startX = 0
    var startY = 0

    handle.setOnTouchListener { _, event ->
      val view = rootView ?: return@setOnTouchListener false
      val params = layoutParams ?: return@setOnTouchListener false
      val metrics = context.resources.displayMetrics
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          downRawX = event.rawX
          downRawY = event.rawY
          startW = params.width
          startH = params.height
          startX = params.x
          startY = params.y
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val dw = (event.rawX - downRawX).roundToInt()
          val dh = (event.rawY - downRawY).roundToInt()
          val next =
            FloatingWindowBoundsCalculator.clampResize(
              current = FloatingWindowBounds(startX, startY, startW, startH),
              deltaWidth = dw,
              deltaHeight = dh,
              screenWidth = metrics.widthPixels,
              screenHeight = metrics.heightPixels,
              minWidthPx = dp(210),
              minHeightPx = dp(104),
              edgeMarginPx = dp(6),
            )
          params.width = next.width
          params.height = next.height
          runCatching { windowManager.updateViewLayout(view, params) }
          true
        }
        else -> true
      }
    }
  }

  private fun dp(value: Int): Int =
    (value * context.resources.displayMetrics.density).roundToInt()

  private class ResizeCornerGripView(context: Context) : View(context) {
    private val paint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 255, 255, 255)
        strokeWidth = 2.2f * context.resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
      }

    override fun onDraw(canvas: Canvas) {
      super.onDraw(canvas)
      val d = context.resources.displayMetrics.density
      val pad = 7f * d
      val w = width.toFloat() - pad
      val h = height.toFloat() - pad
      canvas.drawLine(w - 11f * d, h, w, h - 11f * d, paint)
      canvas.drawLine(w - 5f * d, h, w, h - 5f * d, paint)
    }
  }
}
