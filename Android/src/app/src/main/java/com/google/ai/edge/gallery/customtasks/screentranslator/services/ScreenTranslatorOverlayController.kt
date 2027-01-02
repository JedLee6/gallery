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

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenOverlayBackdropStyle
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTextBlock
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslateMode
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslatorPhase
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslatorUiState
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toNameResId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Manages Screen Translator's system `TYPE_APPLICATION_OVERLAY` windows:
 * 1. Full-screen result / Universal-Copy / Region-Selector / Chat-Input-Box layer (shown only while
 *    results, selection, or input preview are active so underlying apps stay 100% interactive).
 * 2. Persistent draggable floating bubble + quick-action bar with spot-drop translation support.
 */
class ScreenTranslatorOverlayController(
  private val context: Context,
  private val onBubbleTapped: () -> Unit,
  private val onToggleQuickMenu: () -> Unit,
  private val onTriggerMode: (ScreenTranslateMode) -> Unit,
  private val onDropSpotTranslate: (Float, Float) -> Unit,
  private val onSubmitRegion: (RectF, Boolean) -> Unit,
  private val onToggleBlockSelection: (String) -> Unit,
  private val onSelectAllBlocks: (Boolean) -> Unit,
  private val onCopyBlock: (String) -> Unit,
  private val onCopyAllBlocks: (Boolean) -> Unit,
  private val onTranslateSelectedBlocks: () -> Unit,
  private val onToggleShowOriginal: () -> Unit,
  private val onToggleAutoLoop: () -> Unit,
  private val onTranslateInputDraft: (String, Boolean) -> Unit,
  private val onApplyInputTranslation: (String?) -> Unit,
  private val onUndoInputReplacement: () -> Unit,
  private val onSwapLanguages: () -> Unit,
  private val onDismissOverlay: () -> Unit,
  private val onOpenAppSettings: () -> Unit,
  private val onStopBubble: () -> Unit,
) {

  private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

  private var bubbleRoot: LinearLayout? = null
  private var bubbleParams: WindowManager.LayoutParams? = null
  private var bubbleDotView: View? = null
  private var bubbleBadgeText: TextView? = null
  private var bubbleSpotHintText: TextView? = null
  private var quickMenuContainer: LinearLayout? = null

  private var overlayRoot: FrameLayout? = null
  private var overlayParams: WindowManager.LayoutParams? = null
  private var isOverlayFocusableIme = false
  private var lastRenderedOverlaySignature: String = ""
  private var currentRegionRect = RectF()

  val isShowing: Boolean
    get() = bubbleRoot != null

  fun show(initialState: ScreenTranslatorUiState) {
    ensureBubbleWindow(initialState)
    update(initialState)
  }

  fun recenterBubble() {
    val root = bubbleRoot ?: return
    val params = bubbleParams ?: return
    val metrics = context.resources.displayMetrics
    params.x = dp(12)
    params.y = (metrics.heightPixels * 0.36f).roundToInt()
    runCatching { windowManager.updateViewLayout(root, params) }
  }

  /**
   * Hides all overlay windows cleanly for a couple display frames before capturing an underlying
   * app/game/manga screenshot so our bubble and prior overlays never pollute OCR frames.
   */
  suspend fun runWithOverlaysHidden(
    block: suspend () -> CapturedScreenFrame?,
  ): CapturedScreenFrame? =
    withContext(Dispatchers.Main.immediate) {
      val prevBubbleVis = bubbleRoot?.visibility ?: View.GONE
      val prevOverlayVis = overlayRoot?.visibility ?: View.GONE
      bubbleRoot?.visibility = View.INVISIBLE
      overlayRoot?.visibility = View.INVISIBLE
      try {
        delay(95L)
        block()
      } finally {
        bubbleRoot?.visibility = prevBubbleVis
        overlayRoot?.visibility = prevOverlayVis
      }
    }

  fun update(state: ScreenTranslatorUiState) {
    if (bubbleRoot == null) return
    updateBubbleAppearance(state)

    val needsResultWindow =
      state.phase == ScreenTranslatorPhase.SELECTING_REGION ||
        state.phase == ScreenTranslatorPhase.SHOWING_OVERLAY ||
        state.phase == ScreenTranslatorPhase.TRANSLATING ||
        state.phase == ScreenTranslatorPhase.INPUT_PREVIEW ||
        (state.phase == ScreenTranslatorPhase.ERROR && !state.errorMessage.isNullOrBlank())

    if (!needsResultWindow) {
      removeOverlayWindow()
      return
    }

    ensureOverlayWindow()
    val sig = buildOverlaySignature(state)
    if (sig != lastRenderedOverlaySignature) {
      lastRenderedOverlaySignature = sig
      rebuildOverlayContent(state)
    }
  }

  fun dismiss() {
    removeOverlayWindow()
    bubbleRoot?.let { runCatching { windowManager.removeViewImmediate(it) } }
    bubbleRoot = null
    bubbleParams = null
    bubbleDotView = null
    bubbleBadgeText = null
    bubbleSpotHintText = null
    quickMenuContainer = null
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun ensureBubbleWindow(state: ScreenTranslatorUiState) {
    if (bubbleRoot != null) return
    val metrics = context.resources.displayMetrics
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
        title = "${SCREEN_TRANSLATOR_OVERLAY_TITLE_PREFIX}_Bubble"
        x = (metrics.widthPixels - dp(72)).coerceAtLeast(dp(12))
        y = (metrics.heightPixels * 0.36f).roundToInt()
      }

    val container =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
      }

    val bubblePill =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(26).toFloat()
            setColor(0xEE182030.toInt())
            setStroke(dp(1), 0x8864B5F6.toInt())
          }
      }

    val dot =
      View(context).apply {
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xFF4CAF50.toInt())
          }
      }
    bubbleDotView = dot

    val iconLabel =
      TextView(context).apply {
        text = "文A"
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(6), 0, dp(4), 0)
      }
    bubbleBadgeText = iconLabel

    val menuChevron =
      TextView(context).apply {
        text = "⋮"
        setTextColor(0xCCFFFFFF.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(6), dp(1), dp(4), dp(1))
        setOnClickListener { onToggleQuickMenu() }
      }

    bubblePill.addView(dot, LinearLayout.LayoutParams(dp(9), dp(9)))
    bubblePill.addView(iconLabel)
    bubblePill.addView(menuChevron)

    val spotHint =
      TextView(context).apply {
        visibility = View.GONE
        text = "Drop to translate"
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setPadding(dp(8), dp(3), dp(8), dp(3))
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(0xD91A73E8.toInt())
          }
      }
    bubbleSpotHintText = spotHint

    // Draggable bubble touch listener (short tap triggers active mode; drag outside edge zone can
    // spot-translate right under the bubble drop coordinate!).
    var dragSpotModeEnabled = state.dragBubbleSpotTranslate
    var initialX = 0
    var initialY = 0
    var initialRawX = 0f
    var initialRawY = 0f
    var dragging = false
    bubblePill.setOnTouchListener { v, event ->
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          dragSpotModeEnabled = lastKnownDragSpotEnabled
          initialX = params.x
          initialY = params.y
          initialRawX = event.rawX
          initialRawY = event.rawY
          dragging = false
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = event.rawX - initialRawX
          val dy = event.rawY - initialRawY
          if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
            dragging = true
          }
          if (dragging) {
            val screenW = context.resources.displayMetrics.widthPixels.coerceAtLeast(100)
            val screenH = context.resources.displayMetrics.heightPixels.coerceAtLeast(100)
            params.x = (initialX + dx).roundToInt().coerceIn(0, screenW - v.width.coerceAtLeast(dp(48)))
            params.y = (initialY + dy).roundToInt().coerceIn(dp(20), screenH - dp(80))
            runCatching { windowManager.updateViewLayout(container, params) }

            val centerX = params.x + v.width * 0.5f
            val inContentArea = centerX > screenW * 0.14f && centerX < screenW * 0.86f
            if (dragSpotModeEnabled && inContentArea) {
              spotHint.visibility = View.VISIBLE
              spotHint.text = "Release to spot-translate"
            } else {
              spotHint.visibility = View.GONE
            }
          }
          true
        }
        MotionEvent.ACTION_UP,
        MotionEvent.ACTION_CANCEL -> {
          spotHint.visibility = View.GONE
          if (!dragging) {
            onBubbleTapped()
          } else {
            val screenW = context.resources.displayMetrics.widthPixels.coerceAtLeast(100)
            val centerX = params.x + v.width * 0.5f
            val centerY = params.y + v.height * 0.5f
            val inContentArea = centerX > screenW * 0.14f && centerX < screenW * 0.86f
            if (dragSpotModeEnabled && inContentArea && event.actionMasked == MotionEvent.ACTION_UP) {
              onDropSpotTranslate(centerX, centerY)
            } else {
              // Snap gently toward nearest screen margin for comfortable one-handed parking.
              params.x =
                if (centerX < screenW * 0.5f) dp(10)
                else (screenW - v.width.coerceAtLeast(dp(56)) - dp(10)).coerceAtLeast(dp(10))
              runCatching { windowManager.updateViewLayout(container, params) }
            }
          }
          true
        }
        else -> false
      }
    }

    val quickMenu =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        setPadding(dp(8), dp(8), dp(8), dp(8))
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor(0xF0151822.toInt())
            setStroke(dp(1), 0x44FFFFFF)
          }
      }
    quickMenuContainer = quickMenu

    container.addView(spotHint)
    container.addView(
      bubblePill,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
      ).apply { topMargin = dp(4) },
    )
    container.addView(
      quickMenu,
      LinearLayout.LayoutParams(
        dp(168),
        LinearLayout.LayoutParams.WRAP_CONTENT,
      ).apply { topMargin = dp(6) },
    )

    bubbleRoot = container
    bubbleParams = params
    runCatching { windowManager.addView(container, params) }
  }

  private var lastKnownDragSpotEnabled = true

  private fun updateBubbleAppearance(state: ScreenTranslatorUiState) {
    lastKnownDragSpotEnabled = state.dragBubbleSpotTranslate
    val dotDrawable = bubbleDotView?.background as? GradientDrawable
    val dotColor =
      when {
        state.isBusy -> 0xFF42A5F5.toInt()
        state.autoLoopEnabled -> 0xFFFFB300.toInt()
        state.phase == ScreenTranslatorPhase.ERROR -> 0xFFEF5350.toInt()
        else -> 0xFF4CAF50.toInt()
      }
    dotDrawable?.setColor(dotColor)

    bubbleBadgeText?.text =
      when {
        state.isBusy -> "…"
        state.activeMode == ScreenTranslateMode.COPY -> "Copy"
        state.activeMode == ScreenTranslateMode.MANGA -> "漫画"
        state.activeMode == ScreenTranslateMode.REGION -> "Area"
        state.activeMode == ScreenTranslateMode.INPUT_BOX -> "Chat"
        else -> "文A"
      }

    val quickMenu = quickMenuContainer ?: return
    if (!state.isQuickMenuExpanded) {
      quickMenu.visibility = View.GONE
      return
    }
    quickMenu.visibility = View.VISIBLE
    quickMenu.removeAllViews()

    fun addMenuAction(label: String, active: Boolean = false, colorHex: Int = Color.WHITE, onClick: () -> Unit) {
      val row =
        TextView(context).apply {
          text = label
          setTextColor(colorHex)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
          typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
          setPadding(dp(10), dp(7), dp(10), dp(7))
          if (active) {
            background =
              GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(0x4464B5F6)
              }
          }
          setOnClickListener { onClick() }
        }
      quickMenu.addView(
        row,
        LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.MATCH_PARENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ),
      )
    }

    addMenuAction(
      label = context.getString(R.string.screentranslator_mode_full),
      active = state.activeMode == ScreenTranslateMode.FULL_SCREEN,
    ) { onTriggerMode(ScreenTranslateMode.FULL_SCREEN) }
    addMenuAction(
      label = context.getString(R.string.screentranslator_mode_region),
      active = state.activeMode == ScreenTranslateMode.REGION,
    ) { onTriggerMode(ScreenTranslateMode.REGION) }
    addMenuAction(
      label = context.getString(R.string.screentranslator_mode_copy),
      active = state.activeMode == ScreenTranslateMode.COPY,
    ) { onTriggerMode(ScreenTranslateMode.COPY) }
    addMenuAction(
      label = context.getString(R.string.screentranslator_mode_manga),
      active = state.activeMode == ScreenTranslateMode.MANGA,
    ) { onTriggerMode(ScreenTranslateMode.MANGA) }
    addMenuAction(
      label = context.getString(R.string.screentranslator_mode_input),
      active = state.activeMode == ScreenTranslateMode.INPUT_BOX,
    ) { onTriggerMode(ScreenTranslateMode.INPUT_BOX) }

    addMenuDivider(quickMenu)
    addMenuAction(
      label = if (state.autoLoopEnabled) "Auto Live: ON" else "Auto Live: OFF",
      active = state.autoLoopEnabled,
      colorHex = if (state.autoLoopEnabled) 0xFFFFD54F.toInt() else Color.WHITE,
    ) { onToggleAutoLoop() }
    if (state.phase != ScreenTranslatorPhase.IDLE) {
      addMenuAction(label = "Clear overlays") { onDismissOverlay() }
    }
    addMenuAction(label = "Open Screen Translator") { onOpenAppSettings() }
    addMenuAction(label = "Hide bubble", colorHex = 0xFFEF9A9A.toInt()) { onStopBubble() }
  }

  private fun ensureOverlayWindow() {
    if (overlayRoot != null) return
    val metrics = context.resources.displayMetrics
    val params =
      WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        overlayFlags(focusableIme = false),
        PixelFormat.TRANSLUCENT,
      ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "${SCREEN_TRANSLATOR_OVERLAY_TITLE_PREFIX}_Result"
        layoutInDisplayCutoutMode =
          WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
      }

    val root = FrameLayout(context)
    overlayRoot = root
    overlayParams = params
    isOverlayFocusableIme = false
    runCatching { windowManager.addView(root, params) }

    // Keep floating bubble always on top of the result overlay!
    val bRoot = bubbleRoot
    val bParams = bubbleParams
    if (bRoot != null && bParams != null) {
      runCatching {
        windowManager.removeViewImmediate(bRoot)
        windowManager.addView(bRoot, bParams)
      }
    }
    if (currentRegionRect.isEmpty) {
      val w = metrics.widthPixels.toFloat()
      val h = metrics.heightPixels.toFloat()
      currentRegionRect = RectF(w * 0.14f, h * 0.28f, w * 0.86f, h * 0.56f)
    }
  }

  private fun removeOverlayWindow() {
    lastRenderedOverlaySignature = ""
    isOverlayFocusableIme = false
    overlayRoot?.let { runCatching { windowManager.removeViewImmediate(it) } }
    overlayRoot = null
    overlayParams = null
  }

  private fun setOverlayImeFocusable(focusable: Boolean) {
    val root = overlayRoot ?: return
    val params = overlayParams ?: return
    if (isOverlayFocusableIme == focusable) return
    isOverlayFocusableIme = focusable
    params.flags = overlayFlags(focusable)
    runCatching { windowManager.updateViewLayout(root, params) }
  }

  private fun overlayFlags(focusableIme: Boolean): Int {
    val base =
      WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
    return if (focusableIme) base else (base or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
  }

  private fun buildOverlaySignature(state: ScreenTranslatorUiState): String {
    val blocksSig =
      state.blocks.joinToString(";") {
        "${it.id}:${it.isSelected}:${it.translatedText.hashCode()}:${it.isTranslating}"
      }
    return "${state.phase}|${state.activeMode}|${state.backdropStyle}|${state.showOriginalOnOverlay}|" +
      "${state.autoLoopEnabled}|${state.errorMessage}|${state.editableInputBox?.text}|" +
      "${state.inputTranslatedText}|${state.inputTargetLanguage.name}|${state.statusMessage}|$blocksSig"
  }

  private fun rebuildOverlayContent(state: ScreenTranslatorUiState) {
    val root = overlayRoot ?: return
    root.removeAllViews()
    setOverlayImeFocusable(false)

    when (state.phase) {
      ScreenTranslatorPhase.SELECTING_REGION -> buildRegionSelectorView(root)
      ScreenTranslatorPhase.INPUT_PREVIEW -> buildInputBoxPreviewView(root, state)
      ScreenTranslatorPhase.ERROR -> buildErrorOverlayPill(root, state.errorMessage.orEmpty())
      ScreenTranslatorPhase.SHOWING_OVERLAY,
      ScreenTranslatorPhase.TRANSLATING -> {
        if (state.activeMode == ScreenTranslateMode.COPY || state.translatorModel == null) {
          buildUniversalCopyOverlay(root, state)
        } else {
          buildTranslatedOverlayCards(root, state)
        }
      }
      else -> Unit
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun buildRegionSelectorView(root: FrameLayout) {
    val metrics = context.resources.displayMetrics
    val w = metrics.widthPixels.toFloat().coerceAtLeast(100f)
    val h = metrics.heightPixels.toFloat().coerceAtLeast(100f)
    if (currentRegionRect.isEmpty) {
      currentRegionRect = RectF(w * 0.14f, h * 0.28f, w * 0.86f, h * 0.56f)
    }

    val marqueeView = RegionMarqueeCanvasView(context, currentRegionRect)
    var drawStartX = 0f
    var drawStartY = 0f
    marqueeView.setOnTouchListener { _, ev ->
      when (ev.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          drawStartX = ev.x.coerceIn(0f, w)
          drawStartY = ev.y.coerceIn(0f, h)
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val x1 = min(drawStartX, ev.x.coerceIn(0f, w))
          val y1 = min(drawStartY, ev.y.coerceIn(0f, h))
          val x2 = max(drawStartX, ev.x.coerceIn(0f, w))
          val y2 = max(drawStartY, ev.y.coerceIn(0f, h))
          if (x2 - x1 >= dp(28) && y2 - y1 >= dp(24)) {
            currentRegionRect.set(x1, y1, x2, y2)
            marqueeView.invalidate()
          }
          true
        }
        else -> true
      }
    }
    root.addView(
      marqueeView,
      FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
      ),
    )

    val bottomDock =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            setColor(0xEE181C26.toInt())
            setStroke(dp(1), 0x55FFFFFF)
          }
      }
    bottomDock.addView(makeActionChip("Translate Area", 0xFF1A73E8.toInt()) {
      onSubmitRegion(RectF(currentRegionRect), false)
    })
    bottomDock.addView(makeActionChip("Copy Area", 0xFF2B3242.toInt()) {
      onSubmitRegion(RectF(currentRegionRect), true)
    })
    bottomDock.addView(makeActionChip("Cancel", 0xFF442222.toInt()) { onDismissOverlay() })

    root.addView(
      bottomDock,
      FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.WRAP_CONTENT,
        FrameLayout.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
      ).apply { bottomMargin = dp(48) },
    )
  }

  private fun buildTranslatedOverlayCards(root: FrameLayout, state: ScreenTranslatorUiState) {
    val metrics = context.resources.displayMetrics
    val screenW = metrics.widthPixels.coerceAtLeast(1)
    val screenH = metrics.heightPixels.coerceAtLeast(1)

    // Semi-transparent dismissible scrim so tapping outside cards returns cleanly to underlying app.
    val scrim =
      View(context).apply {
        setBackgroundColor(0x28000000)
        setOnClickListener { onDismissOverlay() }
      }
    root.addView(
      scrim,
      FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
      ),
    )

    for (block in state.blocks) {
      val shownText =
        if (state.showOriginalOnOverlay || block.translatedText.isBlank()) block.originalText
        else block.translatedText
      if (shownText.isBlank()) continue

      val (bgColor, fgColor, borderStrokeColor, outlineHalo) =
        resolveCardColors(block, state.backdropStyle)

      val cardView =
        TextView(context).apply {
          text = shownText
          setTextColor(fgColor)
          val estFontSp = ((block.heightPx / metrics.scaledDensity) * 0.48f).coerceIn(11f, 16f)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, estFontSp)
          typeface =
            if (block.isVertical || state.activeMode == ScreenTranslateMode.MANGA) Typeface.DEFAULT_BOLD
            else Typeface.DEFAULT
          maxLines = 8
          ellipsize = TextUtils.TruncateAt.END
          setPadding(dp(5), dp(3), dp(5), dp(3))
          if (outlineHalo) {
            setShadowLayer(dp(4).toFloat(), 0f, 0f, Color.BLACK)
          }
          background =
            GradientDrawable().apply {
              shape = GradientDrawable.RECTANGLE
              cornerRadius =
                if (state.backdropStyle == ScreenOverlayBackdropStyle.COMIC_WHITE) dp(10).toFloat()
                else dp(6).toFloat()
              setColor(bgColor)
              if (borderStrokeColor != Color.TRANSPARENT) {
                setStroke(dp(1), borderStrokeColor)
              }
            }
          setOnClickListener {
            onCopyBlock(shownText)
            Toast.makeText(
                context,
                context.getString(R.string.screentranslator_copied_toast, shownText.length),
                Toast.LENGTH_SHORT,
              )
              .show()
          }
          setOnLongClickListener {
            val alt =
              if (shownText == block.originalText && block.translatedText.isNotBlank()) block.translatedText
              else block.originalText
            onCopyBlock(alt)
            Toast.makeText(
                context,
                context.getString(R.string.screentranslator_copied_toast, alt.length),
                Toast.LENGTH_SHORT,
              )
              .show()
            true
          }
        }

      val cardW = block.widthPx.roundToInt().coerceIn(dp(48), (screenW * 0.92f).roundToInt())
      val left = block.leftPx.roundToInt().coerceIn(dp(4), (screenW - cardW - dp(4)).coerceAtLeast(dp(4)))
      val top = block.topPx.roundToInt().coerceIn(dp(24), (screenH - dp(60)).coerceAtLeast(dp(24)))

      root.addView(
        cardView,
        FrameLayout.LayoutParams(
          FrameLayout.LayoutParams.WRAP_CONTENT,
          FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
          width = cardW
          leftMargin = left
          topMargin = top
        },
      )
    }

    // Bottom floating overlay control strip
    val controlBar =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(7), dp(10), dp(7))
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            setColor(0xEE141822.toInt())
            setStroke(dp(1), 0x44FFFFFF)
          }
      }
    controlBar.addView(
      makeActionChip(
        if (state.showOriginalOnOverlay) "Translation" else "Original",
        0xFF283044.toInt(),
      ) { onToggleShowOriginal() }
    )
    controlBar.addView(makeActionChip("Copy All", 0xFF1A73E8.toInt()) {
      onCopyAllBlocks(!state.showOriginalOnOverlay)
      Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    })
    controlBar.addView(
      makeActionChip(if (state.autoLoopEnabled) "Auto ON" else "Re-scan", 0xFF283044.toInt()) {
        if (state.autoLoopEnabled) onToggleAutoLoop() else onTriggerMode(state.activeMode)
      }
    )
    controlBar.addView(makeActionChip("Close", 0xFF472525.toInt()) { onDismissOverlay() })

    root.addView(
      controlBar,
      FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.WRAP_CONTENT,
        FrameLayout.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
      ).apply { bottomMargin = dp(42) },
    )
  }

  private fun buildUniversalCopyOverlay(root: FrameLayout, state: ScreenTranslatorUiState) {
    val metrics = context.resources.displayMetrics
    val screenW = metrics.widthPixels.coerceAtLeast(1)
    val screenH = metrics.heightPixels.coerceAtLeast(1)

    val scrim =
      View(context).apply {
        setBackgroundColor(0x55000000)
        setOnClickListener { onDismissOverlay() }
      }
    root.addView(
      scrim,
      FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
      ),
    )

    for (block in state.blocks) {
      val box =
        View(context).apply {
          background =
            GradientDrawable().apply {
              shape = GradientDrawable.RECTANGLE
              cornerRadius = dp(5).toFloat()
              setColor(if (block.isSelected) 0x5534A853 else 0x3342A5F5)
              setStroke(dp(2), if (block.isSelected) 0xFF66BB6A.toInt() else 0xFF8AB4F8.toInt())
            }
          setOnClickListener { onToggleBlockSelection(block.id) }
        }
      val w = block.widthPx.roundToInt().coerceIn(dp(28), screenW)
      val h = block.heightPx.roundToInt().coerceIn(dp(22), screenH)
      root.addView(
        box,
        FrameLayout.LayoutParams(w, h).apply {
          leftMargin = block.leftPx.roundToInt().coerceIn(0, (screenW - w).coerceAtLeast(0))
          topMargin = block.topPx.roundToInt().coerceIn(0, (screenH - h).coerceAtLeast(0))
        },
      )
    }

    val chosen = state.blocks.filter { it.isSelected }.ifEmpty { state.blocks }
    val previewStr =
      chosen.joinToString("\n") {
        if (it.translatedText.isNotBlank() && !state.showOriginalOnOverlay) it.translatedText
        else it.originalText
      }
    val allSelected = state.blocks.isNotEmpty() && state.blocks.all { it.isSelected }

    val sheet =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(0xF5151923.toInt())
            setStroke(dp(1), 0x55FFFFFF)
          }
      }

    val header =
      TextView(context).apply {
        text =
          if (state.blocks.any { it.isSelected }) "${state.blocks.count { it.isSelected }} selected — tap boxes on screen to toggle"
          else "${state.blocks.size} blocks spotted — tap any box to select"
        setTextColor(0xFFBDC7D8.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      }
    val previewTv =
      TextView(context).apply {
        text = previewStr.ifBlank { "No text selected" }
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        maxLines = 4
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, dp(6), 0, dp(10))
      }

    val actions =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
      }
    actions.addView(makeActionChip(if (allSelected) "None" else "All", 0xFF283044.toInt()) {
      onSelectAllBlocks(!allSelected)
    })
    if (state.translatorModel != null) {
      actions.addView(makeActionChip("Translate", 0xFF2E4D3B.toInt()) {
        onTranslateSelectedBlocks()
      })
    }
    actions.addView(makeActionChip("Copy", 0xFF1A73E8.toInt()) {
      val len = onCopyAllBlocks(false)
      Toast.makeText(
          context,
          context.getString(R.string.screentranslator_copied_toast, len),
          Toast.LENGTH_SHORT,
        )
        .show()
    })
    actions.addView(makeActionChip("Close", 0xFF472525.toInt()) { onDismissOverlay() })

    sheet.addView(header)
    sheet.addView(previewTv)
    sheet.addView(actions)

    root.addView(
      sheet,
      FrameLayout.LayoutParams(
        (screenW * 0.94f).roundToInt(),
        FrameLayout.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
      ).apply { bottomMargin = dp(28) },
    )
  }

  private fun buildInputBoxPreviewView(root: FrameLayout, state: ScreenTranslatorUiState) {
    val metrics = context.resources.displayMetrics
    val screenW = metrics.widthPixels.coerceAtLeast(1)

    val scrim =
      View(context).apply {
        setBackgroundColor(0x66000000)
        setOnClickListener { onDismissOverlay() }
      }
    root.addView(
      scrim,
      FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
      ),
    )

    val card =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(0xF6161B26.toInt())
            setStroke(dp(1), 0x6664B5F6)
          }
      }

    val titleRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }
    val titleTv =
      TextView(context).apply {
        text = "Chat Input -> ${context.getString(state.inputTargetLanguage.toNameResId())}"
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.DEFAULT_BOLD
      }
    titleRow.addView(titleTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    titleRow.addView(makeActionChip("Swap", 0xFF283044.toInt()) { onSwapLanguages() })
    card.addView(titleRow)

    var localDraft = state.editableInputBox?.text.orEmpty()
    val inputEt =
      EditText(context).apply {
        setText(localDraft)
        hint = "Type or paste your message…"
        setHintTextColor(0x88FFFFFF.toInt())
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        maxLines = 4
        imeOptions = EditorInfo.IME_ACTION_DONE
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(0xFF222938.toInt())
          }
        setOnTouchListener { v, _ ->
          setOverlayImeFocusable(true)
          v.requestFocus()
          val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
          imm?.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
          false
        }
        addTextChangedListener(
          object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
              localDraft = s?.toString().orEmpty()
            }
          }
        )
      }
    card.addView(
      inputEt,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
      ).apply { topMargin = dp(10) },
    )

    if (state.inputTranslatedText.isNotBlank()) {
      val resultTv =
        TextView(context).apply {
          text = state.inputTranslatedText
          setTextColor(0xFFA5D6A7.toInt())
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
          setPadding(dp(10), dp(8), dp(10), dp(8))
          background =
            GradientDrawable().apply {
              shape = GradientDrawable.RECTANGLE
              cornerRadius = dp(12).toFloat()
              setColor(0x2834A853)
            }
        }
      card.addView(
        resultTv,
        LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.MATCH_PARENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) },
      )
    }

    if (state.statusMessage.isNotBlank() || !state.errorMessage.isNullOrBlank()) {
      val statusTv =
        TextView(context).apply {
          text = state.errorMessage ?: state.statusMessage
          setTextColor(
            if (state.errorMessage != null) 0xFFEF9A9A.toInt() else 0xFFB0BEC5.toInt()
          )
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
          setPadding(0, dp(6), 0, 0)
        }
      card.addView(statusTv)
    }

    val btnRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
      }
    btnRow.addView(makeActionChip("Translate", 0xFF283044.toInt()) {
      setOverlayImeFocusable(false)
      onTranslateInputDraft(localDraft, false)
    })
    if (state.inputTranslatedText.isNotBlank()) {
      btnRow.addView(makeActionChip("Replace Input", 0xFF1A73E8.toInt()) {
        setOverlayImeFocusable(false)
        onApplyInputTranslation(state.inputTranslatedText)
      })
    } else {
      btnRow.addView(makeActionChip("Translate & Insert", 0xFF1A73E8.toInt()) {
        setOverlayImeFocusable(false)
        onTranslateInputDraft(localDraft, true)
      })
    }
    if (!state.editableInputBox?.undoPreviousText.isNullOrBlank()) {
      btnRow.addView(makeActionChip("Undo", 0xFF5A4322.toInt()) { onUndoInputReplacement() })
    }
    btnRow.addView(makeActionChip("Close", 0xFF472525.toInt()) { onDismissOverlay() })

    card.addView(
      btnRow,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
      ).apply { topMargin = dp(10) },
    )

    root.addView(
      card,
      FrameLayout.LayoutParams(
        (screenW * 0.92f).roundToInt(),
        FrameLayout.LayoutParams.WRAP_CONTENT,
        Gravity.CENTER_HORIZONTAL or Gravity.TOP,
      ).apply { topMargin = dp(78) },
    )
  }

  private fun buildErrorOverlayPill(root: FrameLayout, message: String) {
    val pill =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(10), dp(12), dp(10))
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor(0xF02B171A.toInt())
            setStroke(dp(1), 0xFFEF5350.toInt())
          }
      }
    val msgTv =
      TextView(context).apply {
        text = message
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
      }
    pill.addView(msgTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    pill.addView(makeActionChip("Close", 0xFF5A2525.toInt()) { onDismissOverlay() })

    root.addView(
      pill,
      FrameLayout.LayoutParams(
        (context.resources.displayMetrics.widthPixels * 0.9f).roundToInt(),
        FrameLayout.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
      ).apply { bottomMargin = dp(48) },
    )
  }

  private data class ResolvedCardStyle(
    val bgColor: Int,
    val fgColor: Int,
    val borderColor: Int,
    val halo: Boolean,
  )

  private fun resolveCardColors(
    block: ScreenTextBlock,
    style: ScreenOverlayBackdropStyle,
  ): ResolvedCardStyle =
    when (style) {
      ScreenOverlayBackdropStyle.AUTO_SAMPLE ->
        ResolvedCardStyle(
          bgColor = block.backdropColorArgb,
          fgColor = block.textColorArgb,
          borderColor = 0x338AB4F8,
          halo = false,
        )
      ScreenOverlayBackdropStyle.DARK_PILL ->
        ResolvedCardStyle(
          bgColor = 0xE8121620.toInt(),
          fgColor = Color.WHITE,
          borderColor = 0x558AB4F8,
          halo = false,
        )
      ScreenOverlayBackdropStyle.COMIC_WHITE ->
        ResolvedCardStyle(
          bgColor = 0xF5FAFAFC.toInt(),
          fgColor = Color.rgb(18, 20, 24),
          borderColor = 0xCC22262E.toInt(),
          halo = false,
        )
      ScreenOverlayBackdropStyle.TRANSPARENT_OUTLINE ->
        ResolvedCardStyle(
          bgColor = Color.TRANSPARENT,
          fgColor = Color.WHITE,
          borderColor = Color.TRANSPARENT,
          halo = true,
        )
    }

  private fun makeActionChip(label: String, bgHex: Int, onClick: () -> Unit): TextView =
    TextView(context).apply {
      text = label
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      typeface = Typeface.DEFAULT_BOLD
      setPadding(dp(10), dp(6), dp(10), dp(6))
      background =
        GradientDrawable().apply {
          shape = GradientDrawable.RECTANGLE
          cornerRadius = dp(14).toFloat()
          setColor(bgHex)
        }
      layoutParams =
        LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.WRAP_CONTENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(6) }
      setOnClickListener { onClick() }
    }

  private fun addMenuDivider(parent: LinearLayout) {
    parent.addView(
      View(context).apply { setBackgroundColor(0x33FFFFFF) },
      LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
        topMargin = dp(4)
        bottomMargin = dp(4)
      },
    )
  }

  private fun dp(value: Int): Int =
    (value * context.resources.displayMetrics.density).roundToInt()

  private class RegionMarqueeCanvasView(
    context: Context,
    private val marqueeRect: RectF,
  ) : View(context) {
    private val dimPaint = Paint().apply { color = 0x80000000.toInt() }
    private val strokePaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF64B5F6.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
      }
    private val fillPaint = Paint().apply { color = 0x1A64B5F6 }
    private val labelPaint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
      }

    override fun onDraw(canvas: Canvas) {
      super.onDraw(canvas)
      val w = width.toFloat()
      val h = height.toFloat()
      // Dim outside the region marquee cleanly.
      canvas.drawRect(0f, 0f, w, marqueeRect.top, dimPaint)
      canvas.drawRect(0f, marqueeRect.top, marqueeRect.left, marqueeRect.bottom, dimPaint)
      canvas.drawRect(marqueeRect.right, marqueeRect.top, w, marqueeRect.bottom, dimPaint)
      canvas.drawRect(0f, marqueeRect.bottom, w, h, dimPaint)

      val r = 10f * resources.displayMetrics.density
      canvas.drawRoundRect(marqueeRect, r, r, fillPaint)
      canvas.drawRoundRect(marqueeRect, r, r, strokePaint)
      canvas.drawText(
        "Drag finger to select text area",
        marqueeRect.centerX(),
        (marqueeRect.top - 10f * resources.displayMetrics.density).coerceAtLeast(36f),
        labelPaint,
      )
    }
  }
}
