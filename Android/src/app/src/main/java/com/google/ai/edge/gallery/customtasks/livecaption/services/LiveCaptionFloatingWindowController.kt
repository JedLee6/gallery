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
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan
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
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionEntry
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionFontSize
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionUiState
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveSpeechEndpointUiPhase
import com.google.ai.edge.gallery.customtasks.livechat.views.formatSilenceCountdownSeconds
import com.google.ai.edge.gallery.customtasks.livechat.views.resolveStreamingEndpointPhase
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toEnglishName
import kotlin.math.abs
import kotlin.math.roundToInt

private const val TAG = "AGLiveCaptionOverlay"
private const val RECENT_ENTRIES_IN_OVERLAY = 5
private const val SPINNER_TICK_MS = 80L
private const val AUTO_FADE_CHECK_MS = 600L
private const val AUTO_FADE_IDLE_THRESHOLD_MS = 5_000L
private const val AUTO_FADE_DIM_ALPHA = 0.28f
private const val ACCENT_TEAL_HEX = "#4FD1C5"
private const val TRANSLATION_BLUE_HEX = "#8CE6FF"

/**
 * Manages the semi-transparent, draggable, and resizeable `TYPE_APPLICATION_OVERLAY` window used
 * to display live transcribed captions and optional AI translations over any app.
 *
 * Supports switching directly between Bilingual (top half original, bottom half translated separated
 * by a thin horizontal line), Original, and Translation modes, plus inline ASR recognizing/1.25 s
 * countdown and translation loading indicators.
 */
class LiveCaptionFloatingWindowController(
  private val context: Context,
  private val onTogglePause: () -> Unit,
  private val onCycleOpacity: () -> Unit,
  private val onCycleFontSize: () -> Unit,
  private val onDisplayModeSelected: (LiveCaptionDisplayMode) -> Unit,
  private val onOverlayStyleSelected: (com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle) -> Unit = {},
  private val onToggleTouchLock: () -> Unit = {},
  private val onToggleCompactMode: () -> Unit = {},
  private val onToggleMinimizeToBubble: () -> Unit = {},
  private val onStopRequested: () -> Unit,
) {
  private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
  private val mainHandler = Handler(Looper.getMainLooper())

  private var rootView: FrameLayout? = null
  private var containerBg: GradientDrawable? = null
  private var statusDotView: View? = null
  private var statusDotDrawable: GradientDrawable? = null
  private var titleTextView: TextView? = null
  private var styleButtonView: TextView? = null
  private var compactButtonView: TextView? = null
  private var lockButtonView: TextView? = null
  private var resizeGripView: View? = null
  private var styleSelectorBar: LinearLayout? = null
  private var modeChipViews: Map<LiveCaptionDisplayMode, TextView> = emptyMap()
  private var isStyleSelectorExpanded: Boolean = false

  private var unlockHandleView: TextView? = null
  private var unlockHandleParams: WindowManager.LayoutParams? = null

  private var originalScrollView: ScrollView? = null
  private var splitDividerView: View? = null
  private var translatedScrollView: ScrollView? = null
  private var originalTextView: TextView? = null
  private var translatedTextView: TextView? = null
  private var layoutParams: WindowManager.LayoutParams? = null
  private var lastOrigKey: String = ""
  private var lastTransKey: String = ""

  private var expandedBounds: FloatingWindowBounds? = null
  private var compactY: Int? = null
  private var currentCompactMode: Boolean = false
  private var currentTouchLocked: Boolean = false
  private var currentAutoFadeEnabled: Boolean = true
  private var currentPaused: Boolean = false

  private var lastActivityMs: Long = SystemClock.elapsedRealtime()
  private var lastActivitySignature: String = ""
  private var isAutoFaded: Boolean = false
  private var isAutoFadeScheduled: Boolean = false

  private var spinnerPhaseDeg: Float = 0f
  private var hasActiveOriginalSpinner: Boolean = false
  private var hasActiveTranslatedSpinner: Boolean = false
  private var isSpinnerTickScheduled: Boolean = false

  private val autoFadeCheckRunnable =
    object : Runnable {
      override fun run() {
        isAutoFadeScheduled = false
        val root = rootView ?: return
        val shouldDim =
          currentAutoFadeEnabled &&
            !currentPaused &&
            !hasActiveOriginalSpinner &&
            !hasActiveTranslatedSpinner &&
            (SystemClock.elapsedRealtime() - lastActivityMs >= AUTO_FADE_IDLE_THRESHOLD_MS)
        setOverlayDimmed(root, shouldDim)
        scheduleAutoFadeTickIfNeeded()
      }
    }

  private val spinnerTickRunnable =
    object : Runnable {
      override fun run() {
        isSpinnerTickScheduled = false
        if (rootView == null || (!hasActiveOriginalSpinner && !hasActiveTranslatedSpinner)) {
          return
        }
        spinnerPhaseDeg = (spinnerPhaseDeg + 32f) % 360f
        if (hasActiveOriginalSpinner) originalTextView?.invalidate()
        if (hasActiveTranslatedSpinner) translatedTextView?.invalidate()
        scheduleSpinnerTickIfNeeded()
      }
    }

  private var headerRowView: LinearLayout? = null
  private var bodyContainerView: LinearLayout? = null
  private var overlayColumnView: LinearLayout? = null
  private var minimizeButtonView: TextView? = null
  private var overlayStyleChipViews: Map<com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle, TextView> = emptyMap()
  private var edgeBubbleView: LinearLayout? = null
  private var edgeBubbleDotDrawable: GradientDrawable? = null
  private var edgeBubbleBounds: FloatingWindowBounds? = null
  private var currentMinimizedToBubble: Boolean = false
  private var currentOverlayStyle: com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle =
    com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.BOXED
  private var currentCinemaControlsRevealed: Boolean = false
  private var lastLayoutScreenW: Int = 0
  private var lastLayoutScreenH: Int = 0
  private var lastCinemaDisplayMode: LiveCaptionDisplayMode? = null
  private var cinemaY: Int? = null
  private val cinemaControlsTimeoutMs = 4_000L
  private val cinemaHideControlsRunnable =
    Runnable {
      if (currentCinemaControlsRevealed &&
        currentOverlayStyle == com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.CINEMA &&
        !currentMinimizedToBubble
      ) {
        currentCinemaControlsRevealed = false
        headerRowView?.visibility = View.GONE
        isStyleSelectorExpanded = false
        styleSelectorBar?.visibility = View.GONE
      }
    }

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
    val initialWidth = (screenW * 0.90f).roundToInt().coerceAtLeast(dp(240))
    val initialHeight = dp(210).coerceAtMost((screenH * 0.45f).roundToInt())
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
    overlayColumnView = column

    // Header bar (draggable handle + status badge + style & compact controls)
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
    headerRowView = header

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
            marginEnd = dp(6)
          }
      }
    statusDotView = dotView

    val titleView =
      TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        setTextColor(Color.argb(235, 240, 244, 255))
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        maxLines = 1
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
      }
    titleTextView = titleView

    val styleBtn =
      createHeaderChipButton("${displayModeLabel(initialState.displayMode)} ▾") {
        isStyleSelectorExpanded = !isStyleSelectorExpanded
        styleSelectorBar?.visibility = if (isStyleSelectorExpanded) View.VISIBLE else View.GONE
        if (currentOverlayStyle == com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.CINEMA) {
          mainHandler.removeCallbacks(cinemaHideControlsRunnable)
          if (!isStyleSelectorExpanded) {
            mainHandler.postDelayed(cinemaHideControlsRunnable, cinemaControlsTimeoutMs)
          }
        }
      }
    styleButtonView = styleBtn

    val compactBtn =
      createHeaderChipButton(if (initialState.isOverlayCompactMode) "◫" else "▬") {
        onToggleCompactMode()
      }
    compactBtn.contentDescription = context.getString(R.string.livecaption_overlay_compact_label)
    compactButtonView = compactBtn

    val lockBtn = createHeaderChipButton("🔒") { onToggleTouchLock() }
    lockBtn.contentDescription = context.getString(R.string.livecaption_overlay_lock_label)
    lockButtonView = lockBtn

    val pauseBtn = createHeaderChipButton("❚❚") { onTogglePause() }
    val opacityBtn = createHeaderChipButton("◐") { onCycleOpacity() }
    val fontBtn = createHeaderChipButton("A+") { onCycleFontSize() }
    val minimizeBtn =
      createHeaderChipButton("−") {
        onToggleMinimizeToBubble()
      }
    minimizeBtn.contentDescription = context.getString(R.string.livecaption_overlay_minimize_cd)
    minimizeButtonView = minimizeBtn
    val closeBtn = createHeaderChipButton("✕") { onStopRequested() }

    header.addView(dotView)
    header.addView(titleView)
    header.addView(styleBtn)
    header.addView(compactBtn)
    header.addView(lockBtn)
    header.addView(pauseBtn)
    header.addView(opacityBtn)
    header.addView(fontBtn)
    header.addView(minimizeBtn)
    header.addView(closeBtn)

    // Inline Text Display & Visual Style selector panel shown on tapping styleBtn.
    val chooserContainer =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setPadding(dp(12), dp(2), dp(12), dp(6))
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
          )
      }
    val chooserRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
          )
      }
    val builtChips = LinkedHashMap<LiveCaptionDisplayMode, TextView>()
    for (mode in LiveCaptionDisplayMode.entries) {
      val chip =
        createHeaderChipButton(displayModeLabel(mode)) {
          onDisplayModeSelected(mode)
          isStyleSelectorExpanded = false
          styleSelectorBar?.visibility = View.GONE
        }
      builtChips[mode] = chip
      chooserRow.addView(chip)
    }
    modeChipViews = builtChips

    val stylePresetRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(0, dp(4), 0, 0)
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
          )
      }
    val builtStyleChips =
      LinkedHashMap<com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle, TextView>()
    for (styleOption in com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.entries) {
      val chip =
        createHeaderChipButton(overlayStyleLabel(styleOption)) {
          onOverlayStyleSelected(styleOption)
          isStyleSelectorExpanded = false
          styleSelectorBar?.visibility = View.GONE
        }
      builtStyleChips[styleOption] = chip
      stylePresetRow.addView(chip)
    }
    overlayStyleChipViews = builtStyleChips

    chooserContainer.addView(chooserRow)
    chooserContainer.addView(stylePresetRow)
    styleSelectorBar = chooserContainer

    // Body container holding split original (top half) and translated (bottom half) panes.
    val bodyContainer =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
          )
      }
    bodyContainerView = bodyContainer

    val origScroll =
      ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        isFillViewport = false
        setPadding(dp(14), dp(4), dp(22), dp(8))
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
          )
      }
    originalScrollView = origScroll

    val originalView =
      OutlinedSubtitleTextView(context).apply {
        setTextColor(Color.WHITE)
        setShadowLayer(3f, 0f, 1.5f, Color.argb(180, 0, 0, 0))
        setLineSpacing(dp(2).toFloat(), 1.08f)
      }
    originalTextView = originalView
    origScroll.addView(originalView)

    // Thin horizontal line dividing upper original space and lower translated space in Bilingual mode.
    val divider =
      View(context).apply {
        setBackgroundColor(Color.argb(95, 255, 255, 255))
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(1).coerceAtLeast(1),
          ).apply {
            setMargins(dp(14), dp(2), dp(14), dp(2))
          }
      }
    splitDividerView = divider

    val transScroll =
      ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        isFillViewport = false
        setPadding(dp(14), dp(6), dp(22), dp(14))
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
          )
      }
    translatedScrollView = transScroll

    val translatedView =
      OutlinedSubtitleTextView(context).apply {
        setTextColor(Color.parseColor(TRANSLATION_BLUE_HEX))
        setShadowLayer(3f, 0f, 1.5f, Color.argb(190, 0, 0, 0))
        setLineSpacing(dp(2).toFloat(), 1.08f)
      }
    translatedTextView = translatedView
    transScroll.addView(translatedView)

    bodyContainer.addView(origScroll)
    bodyContainer.addView(divider)
    bodyContainer.addView(transScroll)

    column.addView(header)
    column.addView(chooserContainer)
    column.addView(bodyContainer)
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
    resizeGripView = resizeGrip
    root.addView(resizeGrip)

    // Collapsed Edge Bubble Pill ("CC") shown when minimized without stopping MediaProjection
    val bubbleBg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(18).toFloat()
        setColor(Color.argb(232, 16, 22, 34))
        setStroke(dp(1), Color.argb(165, 96, 165, 250))
      }
    val bubbleDotDrawable =
      GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#4ADE80"))
      }
    edgeBubbleDotDrawable = bubbleDotDrawable
    val bubbleDot =
      View(context).apply {
        background = bubbleDotDrawable
        layoutParams =
          LinearLayout.LayoutParams(dp(8), dp(8)).apply {
            marginEnd = dp(5)
          }
      }
    val bubbleLabel =
      TextView(context).apply {
        text = context.getString(R.string.livecaption_overlay_edge_pill_text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(Color.WHITE)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
      }
    val bubbleContainer =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        background = bubbleBg
        elevation = dp(10).toFloat()
        visibility = View.GONE
        contentDescription = context.getString(R.string.livecaption_overlay_restore_cd)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        layoutParams =
          FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
          )
        addView(bubbleDot)
        addView(bubbleLabel)
      }
    edgeBubbleView = bubbleContainer
    root.addView(bubbleContainer)

    val handleCinemaTap: () -> Unit = {
      if (currentOverlayStyle == com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.CINEMA &&
        !currentMinimizedToBubble
      ) {
        revealOrToggleCinemaControls()
      }
    }
    attachDragBehavior(header)
    attachDragBehavior(origScroll, onTap = handleCinemaTap)
    attachDragBehavior(transScroll, onTap = handleCinemaTap)
    attachResizeBehavior(resizeGrip)
    attachEdgeBubbleTouchBehavior(bubbleContainer)

    try {
      windowManager.addView(root, params)
      rootView = root
      layoutParams = params
      expandedBounds =
        FloatingWindowBounds(params.x, params.y, params.width, params.height)
      lastActivityMs = SystemClock.elapsedRealtime()
      update(initialState)
      scheduleAutoFadeTickIfNeeded()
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

    currentPaused = state.isPaused
    currentAutoFadeEnabled = state.isOverlayAutoFadeEnabled
    applyPresentationModeIfChanged(state)
    applyTouchLockIfChanged(state.isOverlayTouchLocked && !state.isOverlayMinimizedToBubble)

    val dotColor = if (state.isPaused) Color.parseColor("#FBBF24") else Color.parseColor("#4ADE80")
    statusDotDrawable?.setColor(dotColor)
    edgeBubbleDotDrawable?.setColor(dotColor)

    val titleText =
      when {
        state.isOverlayCompactMode -> ""
        state.isPaused -> context.getString(R.string.livecaption_paused_overlay_text)
        state.translationEnabled && state.selectedAiModel != null ->
          "${context.getString(R.string.livecaption_task_title)} • ${state.targetLanguage.toEnglishName()}"
        else -> context.getString(R.string.livecaption_task_title)
      }
    titleTextView?.text = titleText

    styleButtonView?.text = "${displayModeLabel(state.displayMode)} ▾"
    updateModeChipHighlights(state.displayMode)
    updateOverlayStyleChipHighlights(state.overlayStyle)

    compactButtonView?.let { btn ->
      val isBoxedCompact =
        state.overlayStyle == com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.BOXED &&
          state.isOverlayCompactMode
      btn.text = if (isBoxedCompact) "◫" else "▬"
      (btn.background as? GradientDrawable)?.setColor(
        if (isBoxedCompact) Color.parseColor("#3B82F6")
        else Color.argb(55, 255, 255, 255)
      )
    }
    lockButtonView?.let { btn ->
      (btn.background as? GradientDrawable)?.setColor(
        if (state.isOverlayTouchLocked) Color.parseColor("#3B82F6")
        else Color.argb(55, 255, 255, 255)
      )
    }

    val isCinema =
      !state.isOverlayMinimizedToBubble &&
        state.overlayStyle == com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.CINEMA
    val font: LiveCaptionFontSize = state.fontSize
    originalTextView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, font.originalSp)
    translatedTextView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, font.translatedSp)
    originalTextView?.maxLines =
      when {
        isCinema -> 2
        state.isOverlayCompactMode -> 2
        else -> Int.MAX_VALUE
      }
    translatedTextView?.maxLines =
      when {
        isCinema -> 2
        state.isOverlayCompactMode -> 2
        else -> Int.MAX_VALUE
      }

    val showOriginalPane =
      state.displayMode == LiveCaptionDisplayMode.BILINGUAL ||
        state.displayMode == LiveCaptionDisplayMode.ORIGINAL_ONLY
    val showTranslatedPane =
      state.displayMode == LiveCaptionDisplayMode.BILINGUAL ||
        state.displayMode == LiveCaptionDisplayMode.TRANSLATED_ONLY

    originalScrollView?.visibility = if (showOriginalPane) View.VISIBLE else View.GONE
    translatedScrollView?.visibility = if (showTranslatedPane) View.VISIBLE else View.GONE
    splitDividerView?.visibility =
      if (state.displayMode == LiveCaptionDisplayMode.BILINGUAL && !isCinema) View.VISIBLE else View.GONE

    val groupedRecentCards =
      rememberGroupedOverlayEntries(
        entries = state.entries,
        maxGroups = if (state.isOverlayCompactMode || isCinema) 1 else RECENT_ENTRIES_IN_OVERLAY,
      )
    val confirmedTail = state.liveConfirmedText.trim()
    val interimTail =
      when {
        state.liveInterimText.isNotBlank() -> state.liveInterimText.trim()
        confirmedTail.isBlank() && state.liveOriginalText.isNotBlank() -> state.liveOriginalText.trim()
        else -> ""
      }
    val hasActiveSpeech =
      !state.isPaused &&
        state.isCapturing &&
        (state.liveOriginalText.isNotBlank() || state.audioLevel >= 0.05f)
    val endpointPhase =
      resolveStreamingEndpointPhase(
        isStreaming = hasActiveSpeech,
        status = state.silenceEndpointStatus,
      )

    val origBuilder = SpannableStringBuilder()
    var lastCardContinuesActive = false
    groupedRecentCards.forEachIndexed { index, group ->
      val joinedSource =
        LiveTranslateSentenceStreamer.joinClauses(group.map { it.sourceText })
      if (joinedSource.isBlank()) return@forEachIndexed
      if (origBuilder.isNotEmpty()) origBuilder.append('\n')
      origBuilder.append(joinedSource)
      if (
        index == groupedRecentCards.lastIndex &&
          state.activeUtteranceGroupId > 0L &&
          group.first().utteranceGroupId == state.activeUtteranceGroupId
      ) {
        lastCardContinuesActive = true
      }
    }
    if (confirmedTail.isNotEmpty()) {
      if (origBuilder.isNotEmpty()) {
        if (lastCardContinuesActive) {
          val joinedWithPrev =
            LiveTranslateSentenceStreamer.joinClauses(listOf(origBuilder.toString(), confirmedTail))
          origBuilder.clear()
          origBuilder.append(joinedWithPrev)
        } else {
          origBuilder.append('\n')
          origBuilder.append(confirmedTail)
        }
      } else {
        origBuilder.append(confirmedTail)
      }
    }
    if (interimTail.isNotEmpty()) {
      if (origBuilder.isNotEmpty()) {
        val prevText = origBuilder.toString()
        val needsBreak = confirmedTail.isEmpty() && !lastCardContinuesActive
        if (needsBreak) {
          origBuilder.append('\n')
        } else {
          val joinedPreview =
            LiveTranslateSentenceStreamer.joinClauses(listOf(prevText, interimTail))
          if (joinedPreview.length > prevText.length + interimTail.length) {
            origBuilder.append(' ')
          }
        }
      }
      val start = origBuilder.length
      origBuilder.append(interimTail)
      origBuilder.setSpan(
        ForegroundColorSpan(Color.parseColor("#B8C2D4")),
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

    var origSpinner = false
    when (endpointPhase) {
      LiveSpeechEndpointUiPhase.NONE -> Unit
      LiveSpeechEndpointUiPhase.RECOGNIZING -> {
        if (origBuilder.isEmpty()) {
          val hintStart = origBuilder.length
          origBuilder.append(context.getString(R.string.livecaption_waiting_audio))
          origBuilder.setSpan(
            ForegroundColorSpan(Color.argb(195, 220, 228, 240)),
            hintStart,
            origBuilder.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
          )
        }
        origBuilder.append(' ')
        val spanStart = origBuilder.length
        origBuilder.append("◌")
        origBuilder.setSpan(
          OverlaySpinnerSpan(
            color = Color.parseColor(ACCENT_TEAL_HEX),
            phaseProvider = { spinnerPhaseDeg },
          ),
          spanStart,
          origBuilder.length,
          Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        origSpinner = true
      }
      LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN -> {
        if (origBuilder.isNotEmpty()) {
          origBuilder.append(' ')
          val spanStart = origBuilder.length
          val countdown = formatSilenceCountdownSeconds(state.silenceEndpointStatus.remainingMs)
          val totalMs = state.silenceEndpointStatus.totalMs.coerceAtLeast(1L).toFloat()
          val fraction =
            (state.silenceEndpointStatus.remainingMs.toFloat() / totalMs).coerceIn(0f, 1f)
          origBuilder.append("($countdown)")
          origBuilder.setSpan(
            OverlayCountdownPillSpan(
              text = countdown,
              fraction = fraction,
              accentColor = Color.parseColor(ACCENT_TEAL_HEX),
              pillBgColor = Color.argb(210, 25, 34, 48),
            ),
            spanStart,
            origBuilder.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
          )
        }
      }
    }
    hasActiveOriginalSpinner = showOriginalPane && origSpinner

    val origTv = originalTextView
    if (origTv != null && showOriginalPane) {
      if (origBuilder.isEmpty()) {
        origTv.text =
          if (state.isPaused) {
            context.getString(R.string.livecaption_paused_overlay_text)
          } else {
            context.getString(R.string.livecaption_waiting_audio)
          }
        origTv.setTextColor(Color.argb(190, 220, 228, 240))
      } else {
        origTv.setTextColor(Color.WHITE)
        origTv.text = origBuilder
      }
    }

    val transBuilder = SpannableStringBuilder()
    var anyTranslating = false
    for (group in groupedRecentCards) {
      val joinedTx =
        LiveTranslateSentenceStreamer.joinClauses(
          group.mapNotNull { it.translatedText.trim().takeIf { txt -> txt.isNotEmpty() } }
        )
      if (joinedTx.isNotEmpty()) {
        if (transBuilder.isNotEmpty()) transBuilder.append('\n')
        transBuilder.append(joinedTx)
      }
      if (group.any { it.isTranslating }) {
        anyTranslating = true
      }
    }
    val showTranslationLoading =
      anyTranslating ||
        (state.translationEnabled &&
          state.selectedAiModel != null &&
          endpointPhase != LiveSpeechEndpointUiPhase.NONE)
    if (showTranslationLoading) {
      if (transBuilder.isEmpty()) {
        val hintStart = transBuilder.length
        transBuilder.append(context.getString(R.string.livecaption_translating_label))
        transBuilder.setSpan(
          ForegroundColorSpan(Color.argb(210, 140, 230, 255)),
          hintStart,
          transBuilder.length,
          Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
      }
      transBuilder.append(' ')
      val spanStart = transBuilder.length
      transBuilder.append("◌")
      transBuilder.setSpan(
        OverlaySpinnerSpan(
          color = Color.parseColor(TRANSLATION_BLUE_HEX),
          phaseProvider = { spinnerPhaseDeg },
        ),
        spanStart,
        transBuilder.length,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
      )
    }
    hasActiveTranslatedSpinner = showTranslatedPane && showTranslationLoading

    val transTv = translatedTextView
    if (transTv != null && showTranslatedPane) {
      if (transBuilder.isEmpty()) {
        transTv.text =
          if (!state.translationEnabled || state.selectedAiModel == null) {
            context.getString(R.string.livecaption_overlay_enable_translation_hint)
          } else {
            context.getString(R.string.livecaption_overlay_translation_empty_hint)
          }
        transTv.setTextColor(Color.argb(170, 200, 224, 240))
      } else {
        transTv.setTextColor(Color.parseColor(TRANSLATION_BLUE_HEX))
        transTv.text = transBuilder
      }
    }

    val nextOrigKey =
      "$origBuilder|${state.isPaused}|${state.displayMode}|${endpointPhase}|${state.silenceEndpointStatus.remainingMs}"
    if (nextOrigKey != lastOrigKey) {
      lastOrigKey = nextOrigKey
      originalScrollView?.post { originalScrollView?.fullScroll(View.FOCUS_DOWN) }
    }

    val nextTransKey = "$transBuilder|${state.translationEnabled}|${state.displayMode}|$showTranslationLoading"
    if (nextTransKey != lastTransKey) {
      lastTransKey = nextTransKey
      translatedScrollView?.post { translatedScrollView?.fullScroll(View.FOCUS_DOWN) }
    }

    val activitySig =
      "${state.liveOriginalText}|${state.liveConfirmedText}|${state.liveInterimText}|${state.entries.lastOrNull()?.id}|${state.entries.lastOrNull()?.translatedText}|${state.isPaused}|${state.displayMode}|${state.isOverlayCompactMode}|${state.overlayStyle}|${state.isOverlayMinimizedToBubble}"
    val isActivelySpeaking =
      !state.isPaused &&
        (hasActiveOriginalSpinner ||
          hasActiveTranslatedSpinner ||
          state.silenceEndpointStatus.phase != LiveSpeechEndpointUiPhase.NONE ||
          state.audioLevel >= 0.05f)
    if (state.isOverlayMinimizedToBubble) {
      rootView?.let { setOverlayDimmed(it, dimmed = false) }
    } else if (activitySig != lastActivitySignature || isActivelySpeaking) {
      lastActivitySignature = activitySig
      recordOverlayActivity()
    } else if (!state.isOverlayAutoFadeEnabled) {
      rootView?.let { setOverlayDimmed(it, dimmed = false) }
    }

    scheduleSpinnerTickIfNeeded()
    scheduleAutoFadeTickIfNeeded()
  }

  fun dismiss() {
    mainHandler.removeCallbacks(spinnerTickRunnable)
    mainHandler.removeCallbacks(autoFadeCheckRunnable)
    mainHandler.removeCallbacks(cinemaHideControlsRunnable)
    isSpinnerTickScheduled = false
    isAutoFadeScheduled = false
    hasActiveOriginalSpinner = false
    hasActiveTranslatedSpinner = false
    dismissUnlockHandle()
    val view = rootView
    rootView = null
    layoutParams = null
    containerBg = null
    overlayColumnView = null
    headerRowView = null
    bodyContainerView = null
    statusDotView = null
    statusDotDrawable = null
    titleTextView = null
    styleButtonView = null
    compactButtonView = null
    lockButtonView = null
    minimizeButtonView = null
    resizeGripView = null
    edgeBubbleView = null
    edgeBubbleDotDrawable = null
    styleSelectorBar = null
    modeChipViews = emptyMap()
    overlayStyleChipViews = emptyMap()
    expandedBounds = null
    edgeBubbleBounds = null
    compactY = null
    cinemaY = null
    currentCompactMode = false
    currentMinimizedToBubble = false
    currentOverlayStyle =
      com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.BOXED
    currentCinemaControlsRevealed = false
    lastLayoutScreenW = 0
    lastLayoutScreenH = 0
    lastCinemaDisplayMode = null
    currentTouchLocked = false
    isAutoFaded = false
    originalScrollView = null
    splitDividerView = null
    translatedScrollView = null
    originalTextView = null
    translatedTextView = null
    if (view != null) {
      runCatching { windowManager.removeView(view) }
    }
  }

  private fun recordOverlayActivity() {
    lastActivityMs = SystemClock.elapsedRealtime()
    rootView?.let { setOverlayDimmed(it, dimmed = false) }
  }

  private fun setOverlayDimmed(root: View, dimmed: Boolean) {
    if (isAutoFaded == dimmed) return
    isAutoFaded = dimmed
    root.animate().cancel()
    root
      .animate()
      .alpha(if (dimmed) AUTO_FADE_DIM_ALPHA else 1f)
      .setDuration(if (dimmed) 350L else 160L)
      .start()
  }

  private fun scheduleAutoFadeTickIfNeeded() {
    if (currentAutoFadeEnabled && !isAutoFadeScheduled && rootView != null) {
      isAutoFadeScheduled = true
      mainHandler.postDelayed(autoFadeCheckRunnable, AUTO_FADE_CHECK_MS)
    }
  }

  private fun applyTouchLockIfChanged(locked: Boolean) {
    if (currentTouchLocked == locked) return
    currentTouchLocked = locked
    val view = rootView ?: return
    val params = layoutParams ?: return
    if (locked) {
      isStyleSelectorExpanded = false
      styleSelectorBar?.visibility = View.GONE
      params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
      runCatching { windowManager.updateViewLayout(view, params) }
      showUnlockHandle(anchorParams = params)
    } else {
      params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
      runCatching { windowManager.updateViewLayout(view, params) }
      dismissUnlockHandle()
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun showUnlockHandle(anchorParams: WindowManager.LayoutParams) {
    if (unlockHandleView != null) return
    val metrics = context.resources.displayMetrics
    val handleBg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(16).toFloat()
        setColor(Color.argb(220, 26, 115, 232))
        setStroke(dp(1), Color.argb(170, 255, 255, 255))
      }
    val handleView =
      TextView(context).apply {
        text = "🔒 ${context.getString(R.string.livecaption_overlay_unlock_label)}"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(Color.WHITE)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        background = handleBg
        elevation = dp(10).toFloat()
        setPadding(dp(10), dp(5), dp(10), dp(5))
      }
    val handleParams =
      WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
          WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
      ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = (anchorParams.x + anchorParams.width - dp(92)).coerceIn(dp(8), metrics.widthPixels - dp(96))
        y = (anchorParams.y - dp(34)).coerceAtLeast(dp(36))
      }

    var downRawX = 0f
    var downRawY = 0f
    var startX = 0
    var startY = 0
    var dragged = false
    handleView.setOnTouchListener { _, event ->
      val p = unlockHandleParams ?: return@setOnTouchListener false
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          downRawX = event.rawX
          downRawY = event.rawY
          startX = p.x
          startY = p.y
          dragged = false
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = (event.rawX - downRawX).roundToInt()
          val dy = (event.rawY - downRawY).roundToInt()
          if (!dragged && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
            dragged = true
          }
          if (dragged) {
            p.x = (startX + dx).coerceIn(dp(4), metrics.widthPixels - dp(80))
            p.y = (startY + dy).coerceIn(dp(24), metrics.heightPixels - dp(40))
            runCatching { windowManager.updateViewLayout(handleView, p) }
          }
          true
        }
        MotionEvent.ACTION_UP -> {
          if (!dragged) {
            onToggleTouchLock()
          }
          true
        }
        else -> false
      }
    }

    try {
      windowManager.addView(handleView, handleParams)
      unlockHandleView = handleView
      unlockHandleParams = handleParams
    } catch (e: Exception) {
      Log.w(TAG, "Unable to attach overlay unlock handle", e)
    }
  }

  private fun dismissUnlockHandle() {
    val handle = unlockHandleView
    unlockHandleView = null
    unlockHandleParams = null
    if (handle != null) {
      runCatching { windowManager.removeView(handle) }
    }
  }

  private fun applyPresentationModeIfChanged(state: LiveCaptionUiState) {
    val view = rootView ?: return
    val params = layoutParams ?: return
    val metrics = context.resources.displayMetrics
    val screenW = metrics.widthPixels
    val screenH = metrics.heightPixels
    val density = metrics.density

    val minimized = state.isOverlayMinimizedToBubble
    val nextStyle = state.overlayStyle
    val nextCompact =
      !minimized &&
        nextStyle == com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.BOXED &&
        state.isOverlayCompactMode
    val screenChanged = screenW != lastLayoutScreenW || screenH != lastLayoutScreenH
    val cinemaDisplayChanged =
      !minimized &&
        nextStyle == com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.CINEMA &&
        lastCinemaDisplayMode != state.displayMode

    if (
      minimized == currentMinimizedToBubble &&
        nextStyle == currentOverlayStyle &&
        nextCompact == currentCompactMode &&
        !screenChanged &&
        !cinemaDisplayChanged
    ) {
      return
    }

    // Preserve previous BOXED bounds before leaving normal boxed layout.
    if (!currentMinimizedToBubble &&
      currentOverlayStyle == com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.BOXED &&
      !currentCompactMode &&
      (minimized || nextStyle != com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.BOXED || nextCompact)
    ) {
      expandedBounds = FloatingWindowBounds(params.x, params.y, params.width, params.height)
    }

    val wasMinimized = currentMinimizedToBubble
    val wasStyle = currentOverlayStyle
    val wasCompact = currentCompactMode

    currentMinimizedToBubble = minimized
    currentOverlayStyle = nextStyle
    currentCompactMode = nextCompact
    lastLayoutScreenW = screenW
    lastLayoutScreenH = screenH
    lastCinemaDisplayMode =
      if (nextStyle == com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.CINEMA) {
        state.displayMode
      } else {
        null
      }

    if (minimized) {
      mainHandler.removeCallbacks(cinemaHideControlsRunnable)
      currentCinemaControlsRevealed = false
      isStyleSelectorExpanded = false
      styleSelectorBar?.visibility = View.GONE
      overlayColumnView?.visibility = View.GONE
      resizeGripView?.visibility = View.GONE
      edgeBubbleView?.visibility = View.VISIBLE
      view.background = null
      view.elevation = 0f

      val pillW = dp(64)
      val pillH = dp(36)
      val existing = edgeBubbleBounds
      val seed =
        existing?.copy(width = pillW, height = pillH)
          ?: FloatingWindowBounds(
            x = screenW - pillW - dp(8),
            y = (screenH * 0.62f).roundToInt(),
            width = pillW,
            height = pillH,
          )
      val snapped =
        FloatingWindowBoundsCalculator.snapToNearestHorizontalEdge(
          bounds = seed,
          screenWidth = screenW,
          screenHeight = screenH,
          edgeMarginPx = dp(8),
          topMarginPx = dp(48),
          bottomMarginPx = dp(48),
        )
      edgeBubbleBounds = snapped
      params.width = snapped.width
      params.height = snapped.height
      params.x = snapped.x
      params.y = snapped.y
      runCatching { windowManager.updateViewLayout(view, params) }
      return
    }

    edgeBubbleView?.visibility = View.GONE
    overlayColumnView?.visibility = View.VISIBLE

    val isCinema =
      nextStyle == com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.CINEMA
    if (isCinema) {
      if (wasStyle != nextStyle || wasMinimized) {
        currentCinemaControlsRevealed = false
        isStyleSelectorExpanded = false
        styleSelectorBar?.visibility = View.GONE
        if (wasStyle != nextStyle && !screenChanged) {
          cinemaY = null
        }
      }
      if (screenChanged) {
        cinemaY = null
      }
      view.background = null
      view.elevation = 0f
      resizeGripView?.visibility = View.GONE
      headerRowView?.apply {
        visibility = if (currentCinemaControlsRevealed) View.VISIBLE else View.GONE
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(Color.argb(205, 15, 18, 24))
            setStroke(dp(1), Color.argb(100, 255, 255, 255))
          }
      }
      (originalTextView as? OutlinedSubtitleTextView)?.setOutlineEnabled(true)
      (translatedTextView as? OutlinedSubtitleTextView)?.setOutlineEnabled(true)
      originalTextView?.gravity = Gravity.CENTER_HORIZONTAL
      translatedTextView?.gravity = Gravity.CENTER_HORIZONTAL
      originalScrollView?.isFillViewport = true
      translatedScrollView?.isFillViewport = true
      (originalTextView?.layoutParams as? FrameLayout.LayoutParams)?.gravity = Gravity.BOTTOM
      (translatedTextView?.layoutParams as? FrameLayout.LayoutParams)?.gravity = Gravity.BOTTOM
      originalScrollView?.setPadding(dp(12), dp(4), dp(12), dp(4))
      translatedScrollView?.setPadding(dp(12), dp(2), dp(12), dp(4))

      val cinemaBounds =
        FloatingWindowBoundsCalculator.cinemaSubtitleBounds(
          screenWidth = screenW,
          screenHeight = screenH,
          isBilingual = state.displayMode == LiveCaptionDisplayMode.BILINGUAL,
          density = density,
        )
      val targetY =
        (cinemaY ?: cinemaBounds.y).coerceIn(
          dp(24),
          (screenH - cinemaBounds.height - dp(10)).coerceAtLeast(dp(24)),
        )
      params.width = cinemaBounds.width
      params.height = cinemaBounds.height
      params.x = cinemaBounds.x
      params.y = targetY
      runCatching { windowManager.updateViewLayout(view, params) }
    } else {
      mainHandler.removeCallbacks(cinemaHideControlsRunnable)
      currentCinemaControlsRevealed = false
      view.background = containerBg
      view.elevation = dp(8).toFloat()
      headerRowView?.visibility = View.VISIBLE
      headerRowView?.background = null
      (originalTextView as? OutlinedSubtitleTextView)?.setOutlineEnabled(false)
      (translatedTextView as? OutlinedSubtitleTextView)?.setOutlineEnabled(false)
      originalTextView?.gravity = Gravity.START
      translatedTextView?.gravity = Gravity.START
      originalScrollView?.isFillViewport = false
      translatedScrollView?.isFillViewport = false
      (originalTextView?.layoutParams as? FrameLayout.LayoutParams)?.gravity = Gravity.TOP
      (translatedTextView?.layoutParams as? FrameLayout.LayoutParams)?.gravity = Gravity.TOP
      originalScrollView?.setPadding(dp(14), dp(4), dp(22), dp(8))
      translatedScrollView?.setPadding(dp(14), dp(6), dp(22), dp(14))

      resizeGripView?.visibility = if (nextCompact) View.GONE else View.VISIBLE
      if (nextCompact) {
        val compactHeight =
          if (state.displayMode == LiveCaptionDisplayMode.BILINGUAL) dp(122) else dp(86)
        val compactWidth = (screenW * 0.94f).roundToInt().coerceAtLeast(dp(240))
        val targetX = ((screenW - compactWidth) / 2).coerceAtLeast(dp(6))
        val defaultBottomY = (screenH * 0.72f).roundToInt()
        val targetY =
          (compactY ?: defaultBottomY).coerceIn(
            dp(24),
            (screenH - compactHeight - dp(12)).coerceAtLeast(dp(24)),
          )
        params.width = compactWidth
        params.height = compactHeight
        params.x = targetX
        params.y = targetY
        runCatching { windowManager.updateViewLayout(view, params) }
      } else {
        if (wasCompact && !wasMinimized) {
          compactY = params.y
        }
        val restore = expandedBounds
        if (restore != null) {
          val clamped =
            FloatingWindowBoundsCalculator.clampMove(
              current = restore,
              deltaX = 0,
              deltaY = 0,
              screenWidth = screenW,
              screenHeight = screenH,
              edgeMarginPx = dp(6),
            )
          params.width = clamped.width
          params.height = clamped.height
          params.x = clamped.x
          params.y = clamped.y
          runCatching { windowManager.updateViewLayout(view, params) }
        }
      }
    }
  }

  private fun revealOrToggleCinemaControls() {
    mainHandler.removeCallbacks(cinemaHideControlsRunnable)
    val nextRevealed = !currentCinemaControlsRevealed
    currentCinemaControlsRevealed = nextRevealed
    if (nextRevealed) {
      headerRowView?.visibility = View.VISIBLE
      recordOverlayActivity()
      mainHandler.postDelayed(cinemaHideControlsRunnable, cinemaControlsTimeoutMs)
    } else {
      headerRowView?.visibility = View.GONE
      isStyleSelectorExpanded = false
      styleSelectorBar?.visibility = View.GONE
    }
  }

  private fun scheduleSpinnerTickIfNeeded() {
    if ((hasActiveOriginalSpinner || hasActiveTranslatedSpinner) && !isSpinnerTickScheduled && rootView != null) {
      isSpinnerTickScheduled = true
      mainHandler.postDelayed(spinnerTickRunnable, SPINNER_TICK_MS)
    }
  }

  private fun displayModeLabel(mode: LiveCaptionDisplayMode): String =
    when (mode) {
      LiveCaptionDisplayMode.BILINGUAL -> context.getString(R.string.livecaption_mode_bilingual)
      LiveCaptionDisplayMode.ORIGINAL_ONLY -> context.getString(R.string.livecaption_mode_original)
      LiveCaptionDisplayMode.TRANSLATED_ONLY -> context.getString(R.string.livecaption_mode_translated)
    }

  private fun overlayStyleLabel(
    style: com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle
  ): String =
    when (style) {
      com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.BOXED ->
        context.getString(R.string.livecaption_overlay_style_boxed)
      com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.CINEMA ->
        context.getString(R.string.livecaption_overlay_style_cinema)
    }

  private fun updateModeChipHighlights(activeMode: LiveCaptionDisplayMode) {
    modeChipViews.forEach { (mode, view) ->
      val bg = view.background as? GradientDrawable ?: return@forEach
      val selected = mode == activeMode
      bg.setColor(if (selected) Color.parseColor("#3B82F6") else Color.argb(55, 255, 255, 255))
      view.setTypeface(Typeface.DEFAULT, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }
  }

  private fun updateOverlayStyleChipHighlights(
    activeStyle: com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle
  ) {
    overlayStyleChipViews.forEach { (style, view) ->
      val bg = view.background as? GradientDrawable ?: return@forEach
      val selected = style == activeStyle
      bg.setColor(if (selected) Color.parseColor("#3B82F6") else Color.argb(55, 255, 255, 255))
      view.setTypeface(Typeface.DEFAULT, if (selected) Typeface.BOLD else Typeface.NORMAL)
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
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
      setTextColor(Color.WHITE)
      gravity = Gravity.CENTER
      background = pillBg
      setPadding(dp(6), dp(3), dp(6), dp(3))
      layoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
          )
          .apply { marginStart = dp(3) }
      setOnClickListener { onClick() }
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun attachDragBehavior(target: View, onTap: (() -> Unit)? = null) {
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
          recordOverlayActivity()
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
            when {
              currentOverlayStyle == com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle.CINEMA ->
                cinemaY = next.y
              currentCompactMode -> compactY = next.y
              else -> expandedBounds = next
            }
            runCatching { windowManager.updateViewLayout(view, params) }
            true
          } else {
            false
          }
        }
        MotionEvent.ACTION_UP -> {
          val consumed = isDragging
          if (!isDragging) {
            onTap?.invoke()
          }
          isDragging = false
          consumed
        }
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
  private fun attachEdgeBubbleTouchBehavior(target: View) {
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
          true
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
            edgeBubbleBounds = next
            runCatching { windowManager.updateViewLayout(view, params) }
          }
          true
        }
        MotionEvent.ACTION_UP -> {
          if (isDragging) {
            val snapped =
              FloatingWindowBoundsCalculator.snapToNearestHorizontalEdge(
                bounds = FloatingWindowBounds(params.x, params.y, params.width, params.height),
                screenWidth = metrics.widthPixels,
                screenHeight = metrics.heightPixels,
                edgeMarginPx = dp(8),
                topMarginPx = dp(48),
                bottomMarginPx = dp(48),
              )
            params.x = snapped.x
            params.y = snapped.y
            edgeBubbleBounds = snapped
            runCatching { windowManager.updateViewLayout(view, params) }
          } else {
            onToggleMinimizeToBubble()
          }
          isDragging = false
          true
        }
        MotionEvent.ACTION_CANCEL -> {
          isDragging = false
          true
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
          recordOverlayActivity()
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
          if (!currentCompactMode) {
            expandedBounds = next
          }
          runCatching { windowManager.updateViewLayout(view, params) }
          true
        }
        else -> true
      }
    }
  }

  private fun dp(value: Int): Int =
    (value * context.resources.displayMetrics.density).roundToInt()

  private class OverlaySpinnerSpan(
    private val color: Int,
    private val phaseProvider: () -> Float,
  ) : ReplacementSpan() {
    private val arcPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
      }
    private val ovalRect = RectF()

    override fun getSize(
      paint: Paint,
      text: CharSequence,
      start: Int,
      end: Int,
      fm: Paint.FontMetricsInt?,
    ): Int {
      val diameter = (paint.textSize * 0.85f).roundToInt().coerceAtLeast(16)
      return diameter + (paint.textSize * 0.35f).roundToInt()
    }

    override fun draw(
      canvas: Canvas,
      text: CharSequence,
      start: Int,
      end: Int,
      x: Float,
      top: Int,
      y: Int,
      bottom: Int,
      paint: Paint,
    ) {
      val d = (paint.textSize * 0.78f).coerceAtLeast(14f)
      val stroke = (d * 0.16f).coerceAtLeast(2.2f)
      val cy = (top + bottom) * 0.5f
      val left = x + stroke
      ovalRect.set(left, cy - d * 0.5f, left + d, cy + d * 0.5f)
      arcPaint.strokeWidth = stroke
      arcPaint.color = ColorUtils.setAlphaComponent(color, 64)
      canvas.drawOval(ovalRect, arcPaint)
      arcPaint.color = color
      canvas.drawArc(ovalRect, phaseProvider(), 265f, false, arcPaint)
    }
  }

  private class OverlayCountdownPillSpan(
    private val text: String,
    private val fraction: Float,
    private val accentColor: Int,
    private val pillBgColor: Int,
  ) : ReplacementSpan() {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
      }
    private val rect = RectF()
    private val arcRect = RectF()

    override fun getSize(
      paint: Paint,
      text: CharSequence,
      start: Int,
      end: Int,
      fm: Paint.FontMetricsInt?,
    ): Int {
      val labelSize = paint.textSize * 0.68f
      labelPaint.textSize = labelSize
      val circleSize = labelSize * 1.05f
      val hPad = labelSize * 0.55f
      val gap = labelSize * 0.32f
      return (hPad * 2 + circleSize + gap + labelPaint.measureText(this.text)).roundToInt()
    }

    override fun draw(
      canvas: Canvas,
      text: CharSequence,
      start: Int,
      end: Int,
      x: Float,
      top: Int,
      y: Int,
      bottom: Int,
      paint: Paint,
    ) {
      val labelSize = paint.textSize * 0.68f
      labelPaint.textSize = labelSize
      labelPaint.color = accentColor
      val circleSize = labelSize * 1.05f
      val hPad = labelSize * 0.55f
      val gap = labelSize * 0.32f
      val pillH = labelSize * 1.65f
      val pillW = hPad * 2 + circleSize + gap + labelPaint.measureText(this.text)
      val cy = (top + bottom) * 0.5f

      rect.set(x, cy - pillH * 0.5f, x + pillW, cy + pillH * 0.5f)
      val corner = pillH * 0.5f
      bgPaint.color = pillBgColor
      canvas.drawRoundRect(rect, corner, corner, bgPaint)

      borderPaint.strokeWidth = 1.6f
      borderPaint.color = ColorUtils.setAlphaComponent(accentColor, 130)
      canvas.drawRoundRect(rect, corner, corner, borderPaint)

      val cx = x + hPad + circleSize * 0.5f
      arcRect.set(
        cx - circleSize * 0.5f,
        cy - circleSize * 0.5f,
        cx + circleSize * 0.5f,
        cy + circleSize * 0.5f,
      )
      borderPaint.strokeWidth = (circleSize * 0.17f).coerceAtLeast(2f)
      borderPaint.color = ColorUtils.setAlphaComponent(accentColor, 64)
      canvas.drawOval(arcRect, borderPaint)
      borderPaint.color = accentColor
      canvas.drawArc(arcRect, -90f, 360f * fraction.coerceIn(0f, 1f), false, borderPaint)

      val fontMetrics = labelPaint.fontMetrics
      val textBaseline = cy - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
      canvas.drawText(this.text, x + hPad + circleSize + gap, textBaseline, labelPaint)
    }
  }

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

  private class OutlinedSubtitleTextView(context: Context) : TextView(context) {
    private var outlineEnabled: Boolean = false
    private var strokeLayout: android.text.StaticLayout? = null
    private var strokeDirty: Boolean = true
    private val strokePaint =
      android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
      }

    fun setOutlineEnabled(enabled: Boolean) {
      if (outlineEnabled == enabled) return
      outlineEnabled = enabled
      strokeDirty = true
      if (enabled) {
        setShadowLayer(5f, 0f, 2f, Color.argb(235, 0, 0, 0))
      } else {
        setShadowLayer(3f, 0f, 1.5f, Color.argb(180, 0, 0, 0))
        strokeLayout = null
      }
      invalidate()
    }

    override fun setText(text: CharSequence?, type: BufferType?) {
      super.setText(text, type)
      strokeDirty = true
    }

    override fun setTextSize(unit: Int, size: Float) {
      super.setTextSize(unit, size)
      strokeDirty = true
    }

    override fun setGravity(gravity: Int) {
      super.setGravity(gravity)
      strokeDirty = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
      super.onSizeChanged(w, h, oldw, oldh)
      if (w != oldw) strokeDirty = true
    }

    override fun onDraw(canvas: Canvas) {
      if (outlineEnabled && !text.isNullOrEmpty()) {
        val built = ensureStrokeLayout()
        if (built != null) {
          canvas.save()
          canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
          built.draw(canvas)
          canvas.restore()
        }
      }
      super.onDraw(canvas)
    }

    private fun ensureStrokeLayout(): android.text.StaticLayout? {
      if (!strokeDirty && strokeLayout != null) return strokeLayout
      val availW = (width - totalPaddingLeft - totalPaddingRight).coerceAtLeast(1)
      val source = text ?: return null
      val strokeChars: CharSequence =
        if (source is Spanned) {
          val copy = SpannableStringBuilder(source)
          copy.getSpans(0, copy.length, ForegroundColorSpan::class.java).forEach { copy.removeSpan(it) }
          copy
        } else {
          source
        }
      strokePaint.set(paint)
      strokePaint.style = Paint.Style.STROKE
      strokePaint.strokeWidth = (textSize * 0.22f).coerceIn(3f, 8f)
      strokePaint.strokeJoin = Paint.Join.ROUND
      strokePaint.strokeCap = Paint.Cap.ROUND
      strokePaint.color = Color.argb(242, 0, 0, 0)
      val alignment =
        if ((gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.CENTER_HORIZONTAL) {
          android.text.Layout.Alignment.ALIGN_CENTER
        } else {
          android.text.Layout.Alignment.ALIGN_NORMAL
        }
      strokeLayout =
        android.text.StaticLayout.Builder
          .obtain(strokeChars, 0, strokeChars.length, strokePaint, availW)
          .setAlignment(alignment)
          .setLineSpacing(lineSpacingExtra, lineSpacingMultiplier)
          .setIncludePad(includeFontPadding)
          .build()
      strokeDirty = false
      return strokeLayout
    }
  }

  private fun rememberGroupedOverlayEntries(
    entries: List<LiveCaptionEntry>,
    maxGroups: Int = RECENT_ENTRIES_IN_OVERLAY,
  ): List<List<LiveCaptionEntry>> {
    val tail = entries.takeLast(maxGroups * 3)
    if (tail.isEmpty()) return emptyList()
    val grouped = mutableListOf<MutableList<LiveCaptionEntry>>()
    for (entry in tail) {
      val prev = grouped.lastOrNull()
      val canJoin =
        prev != null &&
          entry.utteranceGroupId > 0L &&
          prev.first().utteranceGroupId == entry.utteranceGroupId
      if (canJoin) {
        prev!!.add(entry)
      } else {
        grouped.add(mutableListOf(entry))
      }
    }
    return grouped.takeLast(maxGroups)
  }
}
