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

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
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
import android.widget.ScrollView
import android.widget.TextView
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveSpeechEndpointUiPhase
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDivePhase
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDiveUiState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val TAG = "AGSkyDiveOverlay"
const val SKYDIVE_OVERLAY_WINDOW_TITLE = "SkyDiveFloatingController"

/**
 * Draggable, collapsible `TYPE_APPLICATION_OVERLAY` window giving the user instant access to
 * voice-to-command transcription, direct command text editing, and live AI execution logs over
 * any running app.
 */
class SkyDiveFloatingWindowController(
  private val context: Context,
  private val onToggleMic: () -> Unit,
  private val onToggleScreenShare: () -> Unit,
  private val onDraftChanged: (String) -> Unit,
  private val onRunCommand: (String) -> Unit,
  private val onStopExecution: () -> Unit,
  private val onToggleCollapsed: () -> Unit,
  private val onCloseRequested: () -> Unit,
) {
  private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
  private val mainHandler = Handler(Looper.getMainLooper())

  private var rootView: FrameLayout? = null
  private var layoutParams: WindowManager.LayoutParams? = null
  private var expandedContainer: LinearLayout? = null
  private var collapsedPill: LinearLayout? = null
  private var statusDotDrawable: GradientDrawable? = null
  private var collapsedDotDrawable: GradientDrawable? = null
  private var titleStatusView: TextView? = null
  private var ampFillView: View? = null
  private var ampBarContainer: FrameLayout? = null
  private var commandEditText: EditText? = null
  private var micButton: TextView? = null
  private var runOrStopButton: TextView? = null
  private var screenShareButton: TextView? = null
  private var stepLogScrollView: ScrollView? = null
  private var stepLogTextView: TextView? = null

  private var isSyncingTextFromState = false
  private var isFocusableForIme = false
  private var expandedWidthPx = 0

  val isShowing: Boolean
    get() = rootView != null

  @SuppressLint("ClickableViewAccessibility")
  fun show(initialState: SkyDiveUiState) {
    if (rootView != null) {
      update(initialState)
      return
    }

    val metrics = context.resources.displayMetrics
    val screenW = metrics.widthPixels
    expandedWidthPx = (screenW * 0.88f).roundToInt().coerceIn(dp(260), dp(440))

    val params =
      WindowManager.LayoutParams(
        if (initialState.isOverlayCollapsed) WindowManager.LayoutParams.WRAP_CONTENT
        else expandedWidthPx,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        baseFlags(focusable = false),
        PixelFormat.TRANSLUCENT,
      ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = SKYDIVE_OVERLAY_WINDOW_TITLE
        x = ((screenW - expandedWidthPx) / 2).coerceAtLeast(dp(8))
        y = dp(76)
      }

    val root =
      FrameLayout(context).apply {
        elevation = dp(10).toFloat()
        setOnTouchListener { _, event ->
          if (event.action == MotionEvent.ACTION_OUTSIDE && isFocusableForIme) {
            setImeFocusEnabled(false)
          }
          false
        }
      }

    // Expanded panel card
    val cardBg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(18).toFloat()
        setColor(Color.argb(232, 16, 20, 29))
        setStroke(dp(1), Color.argb(120, 255, 255, 255))
      }

    val expanded =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = cardBg
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams =
          FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
          )
      }

    // Header bar (draggable)
    val header =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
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
          LinearLayout.LayoutParams(dp(9), dp(9)).apply {
            marginEnd = dp(8)
          }
      }

    val titleView =
      TextView(context).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        maxLines = 1
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
      }
    titleStatusView = titleView

    val collapseBtn = createChipButton("—", bgColor = Color.argb(55, 255, 255, 255)) {
      setImeFocusEnabled(false)
      onToggleCollapsed()
    }
    val closeBtn = createChipButton("✕", bgColor = Color.argb(65, 239, 68, 68)) {
      setImeFocusEnabled(false)
      onCloseRequested()
    }

    header.addView(dotView)
    header.addView(titleView)
    header.addView(collapseBtn)
    header.addView(closeBtn)

    // Amplitude indicator strip while listening
    val ampBg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(2).toFloat()
        setColor(Color.argb(45, 255, 255, 255))
      }
    val ampFillBg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(2).toFloat()
        setColor(Color.parseColor("#F87171"))
      }
    val ampFill =
      View(context).apply {
        background = ampFillBg
        layoutParams = FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT)
      }
    ampFillView = ampFill
    val ampBar =
      FrameLayout(context).apply {
        background = ampBg
        visibility = View.GONE
        addView(ampFill)
        layoutParams =
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)).apply {
            topMargin = dp(6)
          }
      }
    ampBarContainer = ampBar

    // Command input / voice transcript field
    val editBg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(12).toFloat()
        setColor(Color.argb(55, 255, 255, 255))
        setStroke(dp(1), Color.argb(70, 255, 255, 255))
      }
    val editText =
      EditText(context).apply {
        background = editBg
        setTextColor(Color.WHITE)
        setHintTextColor(Color.argb(150, 210, 218, 235))
        hint = context.getString(R.string.skydive_command_hint)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        maxLines = 3
        imeOptions = EditorInfo.IME_ACTION_SEND
        setSingleLine(false)
        setOnTouchListener { view, event ->
          if (event.action == MotionEvent.ACTION_UP) {
            setImeFocusEnabled(true)
            view.requestFocus()
            view.post {
              val imm =
                context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
              imm?.showSoftInput(view, 0)
            }
          }
          false
        }
        setOnEditorActionListener { _, actionId, _ ->
          if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
            val cmd = text?.toString()?.trim().orEmpty()
            setImeFocusEnabled(false)
            if (cmd.isNotEmpty()) {
              onRunCommand(cmd)
            }
            true
          } else {
            false
          }
        }
        addTextChangedListener(
          object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
              if (!isSyncingTextFromState) {
                onDraftChanged(s?.toString().orEmpty())
              }
            }
          }
        )
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
          ).apply {
            topMargin = dp(8)
          }
      }
    commandEditText = editText

    // Action row: Speak / Run or Stop
    val actionRow =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
          ).apply {
            topMargin = dp(8)
          }
      }

    val micBtn =
      createActionButton(
        label = context.getString(R.string.skydive_speak_button),
        bgColor = Color.parseColor("#2563EB"),
      ) {
        setImeFocusEnabled(false)
        onToggleMic()
      }.apply {
        layoutParams =
          LinearLayout.LayoutParams(0, dp(38), 1f).apply {
            marginEnd = dp(6)
          }
      }
    micButton = micBtn

    val runBtn =
      createActionButton(
        label = context.getString(R.string.skydive_send_button),
        bgColor = Color.parseColor("#0D9488"),
      ) {
        setImeFocusEnabled(false)
        if (currentIsExecuting) {
          onStopExecution()
        } else {
          val cmd = commandEditText?.text?.toString()?.trim().orEmpty()
          if (cmd.isNotEmpty()) {
            onRunCommand(cmd)
          } else {
            onToggleMic()
          }
        }
      }.apply {
        layoutParams =
          LinearLayout.LayoutParams(0, dp(38), 1f).apply {
            marginEnd = dp(6)
          }
      }
    runOrStopButton = runBtn

    val screenBtn =
      createActionButton(
        label = context.getString(R.string.skydive_floating_screen_chip),
        bgColor = Color.parseColor("#334155"),
      ) {
        setImeFocusEnabled(false)
        onToggleScreenShare()
      }.apply {
        setPadding(dp(10), 0, dp(10), 0)
        layoutParams =
          LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(38))
      }
    screenShareButton = screenBtn

    actionRow.addView(micBtn)
    actionRow.addView(runBtn)
    actionRow.addView(screenBtn)

    // Scrollable execution log area
    val stepLogView =
      TextView(context).apply {
        setTextColor(Color.argb(225, 224, 232, 248))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        setLineSpacing(dp(2).toFloat(), 1.08f)
      }
    stepLogTextView = stepLogView

    val logScroll =
      ScrollView(context).apply {
        visibility = View.GONE
        isVerticalScrollBarEnabled = false
        addView(stepLogView)
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(96),
          ).apply {
            topMargin = dp(8)
          }
      }
    stepLogScrollView = logScroll

    expanded.addView(header)
    expanded.addView(ampBar)
    expanded.addView(editText)
    expanded.addView(actionRow)
    expanded.addView(logScroll)
    expandedContainer = expanded

    // Collapsed draggable floating bubble pill
    val pillBg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(24).toFloat()
        setColor(Color.argb(232, 16, 20, 29))
        setStroke(dp(1), Color.argb(145, 96, 165, 250))
      }
    val pillDotBg =
      GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#4ADE80"))
      }
    collapsedDotDrawable = pillDotBg

    val pill =
      LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = pillBg
        setPadding(dp(12), dp(9), dp(12), dp(9))
        visibility = View.GONE
        layoutParams =
          FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
          )
      }
    val pillDot =
      View(context).apply {
        background = pillDotBg
        layoutParams =
          LinearLayout.LayoutParams(dp(9), dp(9)).apply {
            marginEnd = dp(6)
          }
      }
    val pillLabel =
      TextView(context).apply {
        text = "SkyDive"
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
      }
    pill.addView(pillDot)
    pill.addView(pillLabel)
    collapsedPill = pill

    root.addView(expanded)
    root.addView(pill)

    attachDragBehavior(header)
    attachDragBehavior(pill) { onToggleCollapsed() }

    try {
      windowManager.addView(root, params)
      rootView = root
      layoutParams = params
      update(initialState)
    } catch (e: Exception) {
      Log.e(TAG, "Failed attaching SkyDive overlay window", e)
      rootView = null
      layoutParams = null
    }
  }

  @Volatile private var currentIsExecuting: Boolean = false

  fun update(state: SkyDiveUiState) {
    val root = rootView ?: return
    val params = layoutParams ?: return
    currentIsExecuting = state.isExecuting

    val collapsed = state.isOverlayCollapsed
    val desiredWidth =
      if (collapsed) WindowManager.LayoutParams.WRAP_CONTENT else expandedWidthPx
    if (params.width != desiredWidth) {
      params.width = desiredWidth
      runCatching { windowManager.updateViewLayout(root, params) }
    }
    expandedContainer?.visibility = if (collapsed) View.GONE else View.VISIBLE
    collapsedPill?.visibility = if (collapsed) View.VISIBLE else View.GONE

    val dotColor =
      when {
        !state.permissions.hasAccessibility -> Color.parseColor("#FBBF24")
        state.isListening -> Color.parseColor("#F87171")
        state.isExecuting -> Color.parseColor("#60A5FA")
        state.phase == SkyDivePhase.ERROR -> Color.parseColor("#EF4444")
        else -> Color.parseColor("#4ADE80")
      }
    statusDotDrawable?.setColor(dotColor)
    collapsedDotDrawable?.setColor(dotColor)

    val headerText =
      when {
        !state.permissions.hasAccessibility ->
          "SkyDive • ${context.getString(R.string.skydive_status_need_accessibility)}"
        state.isListening &&
          state.silenceEndpointStatus.phase == LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN -> {
          val remainSec =
            (state.silenceEndpointStatus.remainingMs.coerceAtLeast(100L)) / 1000f
          "SkyDive • ${context.getString(R.string.skydive_auto_send_hint, remainSec)}"
        }
        state.isListening -> "SkyDive • ${context.getString(R.string.skydive_status_listening)}"
        state.isExecuting ->
          "SkyDive • ${state.statusMessage.ifBlank { context.getString(R.string.skydive_status_executing) }}"
        state.statusMessage.isNotBlank() -> "SkyDive • ${state.statusMessage}"
        else -> "SkyDive • ${context.getString(R.string.skydive_status_ready)}"
      }
    titleStatusView?.text = headerText

    ampBarContainer?.visibility = if (state.isListening) View.VISIBLE else View.GONE
    if (state.isListening) {
      val containerW = (expandedWidthPx - dp(24)).coerceAtLeast(100)
      val barW = (containerW * state.audioLevel.coerceIn(0.05f, 1f)).roundToInt()
      ampFillView?.layoutParams =
        (ampFillView?.layoutParams as? FrameLayout.LayoutParams)?.apply { width = barW }
    }

    val editText = commandEditText
    if (editText != null && (state.isListening || !isFocusableForIme)) {
      if (editText.text?.toString() != state.commandDraft) {
        isSyncingTextFromState = true
        editText.setText(state.commandDraft)
        editText.setSelection(editText.text?.length ?: 0)
        isSyncingTextFromState = false
      }
    }

    micButton?.apply {
      text =
        if (state.isListening) context.getString(R.string.skydive_stop_mic_button)
        else context.getString(R.string.skydive_speak_button)
      (background as? GradientDrawable)?.setColor(
        if (state.isListening) Color.parseColor("#DC2626") else Color.parseColor("#2563EB")
      )
    }

    runOrStopButton?.apply {
      text =
        if (state.isExecuting) context.getString(R.string.skydive_stop_ai_button)
        else context.getString(R.string.skydive_send_button)
      (background as? GradientDrawable)?.setColor(
        if (state.isExecuting) Color.parseColor("#B91C1C") else Color.parseColor("#0D9488")
      )
    }

    screenShareButton?.apply {
      text =
        if (state.isScreenShareActive) {
          context.getString(R.string.skydive_floating_screen_active_chip)
        } else {
          context.getString(R.string.skydive_floating_screen_chip)
        }
      (background as? GradientDrawable)?.setColor(
        if (state.isScreenShareActive) Color.parseColor("#059669") else Color.parseColor("#334155")
      )
    }

    val stepSummaryText =
      if (state.liveStepLogs.isNotEmpty()) {
        state.liveStepLogs.joinToString("\n") { step ->
          val prefix = if (step.success) "•" else "!"
          "$prefix Step ${step.stepNumber}: ${step.actionLabel} — ${step.detail}"
        }
      } else if (!state.errorMessage.isNullOrBlank()) {
        state.errorMessage
      } else {
        ""
      }

    if (stepSummaryText.isNotBlank()) {
      stepLogScrollView?.visibility = View.VISIBLE
      stepLogTextView?.text = stepSummaryText
      stepLogScrollView?.post { stepLogScrollView?.fullScroll(View.FOCUS_DOWN) }
    } else {
      stepLogScrollView?.visibility = View.GONE
    }
  }

  /**
   * Temporarily makes the overlay invisible & untouchable if [targetScreenRect] overlaps the
   * floating window so Accessibility gesture dispatches hit the underlying app instead of SkyDive.
   */
  suspend fun <T> runAvoidingOverlap(targetScreenRect: Rect?, block: suspend () -> T): T {
    val root = rootView
    val params = layoutParams
    if (root == null || params == null || targetScreenRect == null) {
      return block()
    }
    val overlayRect =
      withContext(Dispatchers.Main.immediate) {
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        Rect(loc[0], loc[1], loc[0] + root.width, loc[1] + root.height)
      }
    val overlaps = Rect.intersects(overlayRect, targetScreenRect)
    if (!overlaps) {
      return block()
    }

    withContext(Dispatchers.Main.immediate) {
      root.visibility = View.INVISIBLE
      params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
      runCatching { windowManager.updateViewLayout(root, params) }
    }
    delay(80L)
    return try {
      block()
    } finally {
      withContext(Dispatchers.Main.immediate) {
        if (rootView === root) {
          root.visibility = View.VISIBLE
          params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
          runCatching { windowManager.updateViewLayout(root, params) }
        }
      }
    }
  }

  fun recenter() {
    val view = rootView ?: return
    val params = layoutParams ?: return
    val metrics = context.resources.displayMetrics
    params.x = ((metrics.widthPixels - expandedWidthPx) / 2).coerceAtLeast(dp(8))
    params.y = dp(76)
    runCatching { windowManager.updateViewLayout(view, params) }
  }

  fun dismiss() {
    val view = rootView ?: return
    mainHandler.removeCallbacksAndMessages(null)
    runCatching { windowManager.removeViewImmediate(view) }
    rootView = null
    layoutParams = null
    expandedContainer = null
    collapsedPill = null
    commandEditText = null
    micButton = null
    runOrStopButton = null
    screenShareButton = null
    stepLogScrollView = null
    stepLogTextView = null
    isFocusableForIme = false
  }

  private fun baseFlags(focusable: Boolean): Int {
    val common =
      WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
    return if (focusable) {
      common or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
    } else {
      common or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
    }
  }

  private fun setImeFocusEnabled(enabled: Boolean) {
    val root = rootView ?: return
    val params = layoutParams ?: return
    if (isFocusableForIme == enabled) return
    isFocusableForIme = enabled
    params.flags = baseFlags(focusable = enabled)
    runCatching { windowManager.updateViewLayout(root, params) }
    if (!enabled) {
      val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
      commandEditText?.windowToken?.let { imm?.hideSoftInputFromWindow(it, 0) }
      commandEditText?.clearFocus()
    }
  }

  @SuppressLint("ClickableViewAccessibility")
  private fun attachDragBehavior(target: View, onClickWhenNotDragged: (() -> Unit)? = null) {
    var downRawX = 0f
    var downRawY = 0f
    var startWinX = 0
    var startWinY = 0
    var dragged = false

    target.setOnTouchListener { _, event ->
      val view = rootView ?: return@setOnTouchListener false
      val params = layoutParams ?: return@setOnTouchListener false
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          downRawX = event.rawX
          downRawY = event.rawY
          startWinX = params.x
          startWinY = params.y
          dragged = false
          onClickWhenNotDragged != null
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = event.rawX - downRawX
          val dy = event.rawY - downRawY
          if (!dragged && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
            dragged = true
          }
          if (dragged) {
            val metrics = context.resources.displayMetrics
            val maxX = (metrics.widthPixels - view.width).coerceAtLeast(0)
            val maxY = (metrics.heightPixels - view.height).coerceAtLeast(0)
            params.x = (startWinX + dx.roundToInt()).coerceIn(0, maxX)
            params.y = (startWinY + dy.roundToInt()).coerceIn(0, maxY)
            runCatching { windowManager.updateViewLayout(view, params) }
          }
          dragged || onClickWhenNotDragged != null
        }
        MotionEvent.ACTION_UP -> {
          if (!dragged && onClickWhenNotDragged != null) {
            onClickWhenNotDragged()
          }
          dragged || onClickWhenNotDragged != null
        }
        else -> false
      }
    }
  }

  private fun createChipButton(label: String, bgColor: Int, onClick: () -> Unit): TextView {
    val bg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10).toFloat()
        setColor(bgColor)
      }
    return TextView(context).apply {
      text = label
      background = bg
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
      gravity = Gravity.CENTER
      setPadding(dp(9), dp(4), dp(9), dp(4))
      setOnClickListener { onClick() }
      layoutParams =
        LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.WRAP_CONTENT,
          LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
          marginStart = dp(6)
        }
    }
  }

  private fun createActionButton(label: String, bgColor: Int, onClick: () -> Unit): TextView {
    val bg =
      GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(12).toFloat()
        setColor(bgColor)
      }
    return TextView(context).apply {
      text = label
      background = bg
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
      typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
      gravity = Gravity.CENTER
      setOnClickListener { onClick() }
    }
  }

  private fun dp(value: Int): Int =
    (value * context.resources.displayMetrics.density).roundToInt()
}
