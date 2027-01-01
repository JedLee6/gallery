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

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatScreenShareHelper
import com.google.ai.edge.gallery.customtasks.skydive.models.SKYDIVE_MAX_NODES_IN_PROMPT
import com.google.ai.edge.gallery.customtasks.skydive.models.ScreenNodeInfo
import com.google.ai.edge.gallery.customtasks.skydive.models.ScreenSnapshot
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDiveAction
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "AGSkyDiveA11y"

/** Outcome returned after attempting a UI action via [SkyDiveAccessibilityService]. */
data class ActionExecutionOutcome(
  val success: Boolean,
  val message: String,
)

/**
 * System [AccessibilityService] backing SkyDive phone control.
 *
 * Captures the currently focused application window's UI hierarchy (excluding SkyDive's own
 * floating controller overlay) and performs taps, text input, scrolling, app launches, and global
 * navigation actions on behalf of the on-device AI agent.
 */
class SkyDiveAccessibilityService : AccessibilityService() {

  private val activeNodeMap = ConcurrentHashMap<Int, AccessibilityNodeInfo>()

  override fun onServiceConnected() {
    super.onServiceConnected()
    instance = this
    _isConnected.value = true
    Log.i(TAG, "SkyDive AccessibilityService connected")
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    // Screen inspection runs on-demand per agent step; no heavy work inside event callbacks.
  }

  override fun onInterrupt() {
    Log.w(TAG, "SkyDive AccessibilityService interrupted")
  }

  override fun onUnbind(intent: Intent?): Boolean {
    activeNodeMap.clear()
    if (instance === this) {
      instance = null
    }
    _isConnected.value = false
    return super.onUnbind(intent)
  }

  override fun onDestroy() {
    activeNodeMap.clear()
    if (instance === this) {
      instance = null
    }
    _isConnected.value = false
    super.onDestroy()
  }

  /**
   * Captures a compact, numbered [ScreenSnapshot] of the foreground application UI while
   * filtering out SkyDive's own floating window.
   */
  suspend fun captureScreenSnapshot(
    ownPackageName: String,
    overlayWindowTitle: String,
  ): ScreenSnapshot =
    withContext(Dispatchers.Main.immediate) {
      val metrics = resources.displayMetrics
      val screenW = metrics.widthPixels.coerceAtLeast(1)
      val screenH = metrics.heightPixels.coerceAtLeast(1)

      val targetRoot = findTargetAppRoot(ownPackageName, overlayWindowTitle)
      activeNodeMap.clear()

      if (targetRoot == null) {
        return@withContext ScreenSnapshot(
          packageName = "",
          appName = "",
          screenWidthPx = screenW,
          screenHeightPx = screenH,
          capturedTimestampMs = System.currentTimeMillis(),
          nodes = emptyList(),
        )
      }

      val pkg = targetRoot.packageName?.toString().orEmpty()
      val appLabel = resolveAppLabel(pkg)
      val collected = ArrayList<ScreenNodeInfo>(SKYDIVE_MAX_NODES_IN_PROMPT)
      val idCounter = AtomicInteger(1)
      val seenSignatures = HashSet<String>()

      collectNodesRecursive(
        node = targetRoot,
        screenW = screenW,
        screenH = screenH,
        idCounter = idCounter,
        seenSignatures = seenSignatures,
        outNodes = collected,
        depth = 0,
      )

      ScreenSnapshot(
        packageName = pkg,
        appName = appLabel,
        screenWidthPx = screenW,
        screenHeightPx = screenH,
        capturedTimestampMs = System.currentTimeMillis(),
        nodes = collected,
      )
    }

  /** Executes a single [SkyDiveAction] using Accessibility node actions or gesture fallbacks. */
  suspend fun executeAction(
    action: SkyDiveAction,
    runWithoutOverlayOverlap: suspend (Rect?, suspend () -> Boolean) -> Boolean,
    resolveLaunchIntent: (String) -> Pair<String, Intent?>,
  ): ActionExecutionOutcome {
    return when (action) {
      is SkyDiveAction.OpenApp -> {
        val (resolvedLabel, intent) = resolveLaunchIntent(action.appName)
        if (intent == null) {
          ActionExecutionOutcome(
            success = false,
            message = "Could not find installed app matching '${action.appName}'",
          )
        } else {
          intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
          )
          val launched =
            withContext(Dispatchers.Main.immediate) {
              runCatching {
                startActivity(intent)
                true
              }.getOrElse { err ->
                Log.w(TAG, "Failed starting '$resolvedLabel': ${err.message}", err)
                false
              }
            }
          if (launched) {
            ActionExecutionOutcome(success = true, message = "Opened $resolvedLabel")
          } else {
            ActionExecutionOutcome(success = false, message = "Failed to launch $resolvedLabel")
          }
        }
      }

      is SkyDiveAction.TapNode -> {
        val node = withContext(Dispatchers.Main.immediate) { activeNodeMap[action.nodeId] }
        if (node == null) {
          ActionExecutionOutcome(
            success = false,
            message = "Element [${action.nodeId}] is not on the current screen",
          )
        } else {
          val bounds = Rect()
          val clickedByAction =
            withContext(Dispatchers.Main.immediate) {
              node.refresh()
              node.getBoundsInScreen(bounds)
              performClickIfSameTarget(node, bounds)
            }
          if (clickedByAction) {
            ActionExecutionOutcome(
              success = true,
              message = "Clicked element [${action.nodeId}]",
            )
          } else if (!bounds.isEmpty) {
            val tapped =
              runWithoutOverlayOverlap(bounds) {
                dispatchTapGesture(bounds.centerX().toFloat(), bounds.centerY().toFloat())
              }
            ActionExecutionOutcome(
              success = tapped,
              message =
                if (tapped) "Tapped element [${action.nodeId}] @(${bounds.centerX()},${bounds.centerY()})"
                else "Tap gesture failed on [${action.nodeId}]",
            )
          } else {
            ActionExecutionOutcome(
              success = false,
              message = "Element [${action.nodeId}] could not be clicked",
            )
          }
        }
      }

      is SkyDiveAction.TapCoordinates -> {
        val metrics = resources.displayMetrics
        val px =
          (action.normX.coerceIn(0, 1000) / 1000f) * metrics.widthPixels.coerceAtLeast(1)
        val py =
          (action.normY.coerceIn(0, 1000) / 1000f) * metrics.heightPixels.coerceAtLeast(1)
        val tapRect =
          Rect((px - 24).toInt(), (py - 24).toInt(), (px + 24).toInt(), (py + 24).toInt())
        val tapped = runWithoutOverlayOverlap(tapRect) { dispatchTapGesture(px, py) }
        ActionExecutionOutcome(
          success = tapped,
          message =
            if (tapped) "Tapped @(${action.normX},${action.normY})"
            else "Coordinate tap failed @(${action.normX},${action.normY})",
        )
      }

      is SkyDiveAction.TypeText -> executeTypeText(action, runWithoutOverlayOverlap)

      is SkyDiveAction.Scroll -> executeScroll(action, runWithoutOverlayOverlap)

      is SkyDiveAction.SwipeDirection ->
        executeSwipeDirection(
          direction = action.direction,
          normX = action.normX,
          normY = action.normY,
          runWithoutOverlayOverlap = runWithoutOverlayOverlap,
        )

      is SkyDiveAction.SwipeCoordinates ->
        executeSwipeCoordinates(
          startNormX = action.startNormX,
          startNormY = action.startNormY,
          endNormX = action.endNormX,
          endNormY = action.endNormY,
          runWithoutOverlayOverlap = runWithoutOverlayOverlap,
        )

      is SkyDiveAction.SwipeSequence ->
        executeSwipeSequence(action, runWithoutOverlayOverlap)

      is SkyDiveAction.PressBack -> {
        val ok = withContext(Dispatchers.Main.immediate) { performGlobalAction(GLOBAL_ACTION_BACK) }
        ActionExecutionOutcome(ok, if (ok) "Pressed Back" else "Back action failed")
      }

      is SkyDiveAction.PressHome -> {
        val ok = withContext(Dispatchers.Main.immediate) { performGlobalAction(GLOBAL_ACTION_HOME) }
        ActionExecutionOutcome(ok, if (ok) "Pressed Home" else "Home action failed")
      }

      is SkyDiveAction.PressRecents -> {
        val ok =
          withContext(Dispatchers.Main.immediate) { performGlobalAction(GLOBAL_ACTION_RECENTS) }
        ActionExecutionOutcome(ok, if (ok) "Opened Recents" else "Recents action failed")
      }

      is SkyDiveAction.Wait -> {
        delay(action.durationMs.coerceIn(300L, 5_000L))
        ActionExecutionOutcome(true, "Waited ${action.durationMs}ms")
      }

      is SkyDiveAction.Done -> ActionExecutionOutcome(true, action.summary)
      is SkyDiveAction.Fail -> ActionExecutionOutcome(false, action.summary)
    }
  }

  private suspend fun executeTypeText(
    action: SkyDiveAction.TypeText,
    runWithoutOverlayOverlap: suspend (Rect?, suspend () -> Boolean) -> Boolean,
  ): ActionExecutionOutcome {
    var targetNode =
      withContext(Dispatchers.Main.immediate) {
        val candidate = action.nodeId?.let { activeNodeMap[it] }
        candidate?.refresh()
        candidate ?: findFocusedOrFirstEditableNode()
      }

    // If the model targeted a non-editable search button/bar, click it first so its EditText opens.
    if (targetNode != null && !targetNode.isEditable) {
      val clickRect = Rect()
      withContext(Dispatchers.Main.immediate) { targetNode.getBoundsInScreen(clickRect) }
      val clicked =
        withContext(Dispatchers.Main.immediate) { performClickWalkingParents(targetNode) } ||
          (!clickRect.isEmpty &&
            runWithoutOverlayOverlap(clickRect) {
              dispatchTapGesture(clickRect.centerX().toFloat(), clickRect.centerY().toFloat())
            })
      if (clicked) {
        delay(450L)
        targetNode = withContext(Dispatchers.Main.immediate) { findFocusedOrFirstEditableNode() }
      }
    }

    if (targetNode == null) {
      return ActionExecutionOutcome(
        success = false,
        message = "No editable input field found on screen",
      )
    }

    val inputBounds = Rect()
    val setTextOk =
      withContext(Dispatchers.Main.immediate) {
        targetNode.refresh()
        targetNode.getBoundsInScreen(inputBounds)
        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args =
          Bundle().apply {
            putCharSequence(
              AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
              action.text,
            )
          }
        if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
          true
        } else {
          // Fallback to clipboard paste for custom editors/WebViews.
          val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
          clipboard?.setPrimaryClip(ClipData.newPlainText("skydive_input", action.text))
          targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
      }

    if (!setTextOk) {
      return ActionExecutionOutcome(
        success = false,
        message = "Could not enter text into field",
      )
    }

    if (action.submit) {
      delay(200L)
      withContext(Dispatchers.Main.immediate) {
        val focused = findFocusedOrFirstEditableNode() ?: targetNode
        focused.refresh()
        focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
      }
    }

    return ActionExecutionOutcome(
      success = true,
      message = "Entered \"${action.text}\"${if (action.submit) " and submitted" else ""}",
    )
  }

  private suspend fun executeScroll(
    action: SkyDiveAction.Scroll,
    runWithoutOverlayOverlap: suspend (Rect?, suspend () -> Boolean) -> Boolean,
  ): ActionExecutionOutcome {
    val dir = action.direction.lowercase()
    val hasSparseUi = activeNodeMap.size < 10
    if ((dir == "down" || dir == "up") && !hasSparseUi) {
      val scrollable =
        withContext(Dispatchers.Main.immediate) {
          val candidate = action.nodeId?.let { activeNodeMap[it] }
          candidate?.takeIf { it.refresh() && it.isScrollable } ?: findFirstScrollableNode()
        }
      if (scrollable != null) {
        val scrollAction =
          if (dir == "down") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
          else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val ok = withContext(Dispatchers.Main.immediate) { scrollable.performAction(scrollAction) }
        if (ok) {
          return ActionExecutionOutcome(true, "Scrolled $dir")
        }
      }
    }

    // Visual scroll fallback: move finger in opposite direction to reveal desired content side.
    val metrics = resources.displayMetrics
    val w = metrics.widthPixels.coerceAtLeast(100).toFloat()
    val h = metrics.heightPixels.coerceAtLeast(100).toFloat()
    val (sx, sy, ex, ey) =
      when (dir) {
        "up" -> listOf(w * 0.5f, h * 0.28f, w * 0.5f, h * 0.76f)
        "left" -> listOf(w * 0.22f, h * 0.52f, w * 0.78f, h * 0.52f)
        "right" -> listOf(w * 0.78f, h * 0.52f, w * 0.22f, h * 0.52f)
        else -> listOf(w * 0.5f, h * 0.76f, w * 0.5f, h * 0.28f)
      }
    val swipeBounds =
      Rect(
        minOf(sx, ex).toInt(),
        minOf(sy, ey).toInt(),
        maxOf(sx, ex).toInt(),
        maxOf(sy, ey).toInt(),
      )
    val ok =
      runWithoutOverlayOverlap(swipeBounds) {
        dispatchSwipeGesture(startX = sx, startY = sy, endX = ex, endY = ey, durationMs = 320L)
      }
    return ActionExecutionOutcome(ok, if (ok) "Scrolled $dir" else "Scroll $dir failed")
  }

  private suspend fun executeSwipeDirection(
    direction: String,
    normX: Int,
    normY: Int,
    runWithoutOverlayOverlap: suspend (Rect?, suspend () -> Boolean) -> Boolean,
  ): ActionExecutionOutcome {
    val metrics = resources.displayMetrics
    val w = metrics.widthPixels.coerceAtLeast(100).toFloat()
    val h = metrics.heightPixels.coerceAtLeast(100).toFloat()
    val cx = (normX.coerceIn(220, 780) / 1000f) * w
    val cy = (normY.coerceIn(260, 760) / 1000f) * h
    val dx = w * 0.24f
    val dy = h * 0.18f
    val minX = w * 0.14f
    val maxX = w * 0.86f
    val minY = h * 0.20f
    val maxY = h * 0.82f

    // Physical finger movement in exact `direction` (so swipe "left" pushes 2048 tiles LEFT).
    val (sx, sy, ex, ey) =
      when (direction.lowercase()) {
        "left" -> listOf((cx + dx).coerceAtMost(maxX), cy, (cx - dx).coerceAtLeast(minX), cy)
        "right" -> listOf((cx - dx).coerceAtLeast(minX), cy, (cx + dx).coerceAtMost(maxX), cy)
        "up" -> listOf(cx, (cy + dy).coerceAtMost(maxY), cx, (cy - dy).coerceAtLeast(minY))
        else -> listOf(cx, (cy - dy).coerceAtLeast(minY), cx, (cy + dy).coerceAtMost(maxY))
      }

    val swipeBounds =
      Rect(
        (minOf(sx, ex) - 24).toInt(),
        (minOf(sy, ey) - 24).toInt(),
        (maxOf(sx, ex) + 24).toInt(),
        (maxOf(sy, ey) + 24).toInt(),
      )
    val ok =
      runWithoutOverlayOverlap(swipeBounds) {
        dispatchSwipeGesture(startX = sx, startY = sy, endX = ex, endY = ey, durationMs = 220L)
      }
    return ActionExecutionOutcome(ok, if (ok) "Swiped $direction" else "Swipe $direction failed")
  }

  private suspend fun executeSwipeCoordinates(
    startNormX: Int,
    startNormY: Int,
    endNormX: Int,
    endNormY: Int,
    runWithoutOverlayOverlap: suspend (Rect?, suspend () -> Boolean) -> Boolean,
  ): ActionExecutionOutcome {
    val metrics = resources.displayMetrics
    val w = metrics.widthPixels.coerceAtLeast(100).toFloat()
    val h = metrics.heightPixels.coerceAtLeast(100).toFloat()
    val sx = (startNormX.coerceIn(20, 980) / 1000f) * w
    val sy = (startNormY.coerceIn(40, 960) / 1000f) * h
    val ex = (endNormX.coerceIn(20, 980) / 1000f) * w
    val ey = (endNormY.coerceIn(40, 960) / 1000f) * h
    val swipeBounds =
      Rect(
        (minOf(sx, ex) - 24).toInt(),
        (minOf(sy, ey) - 24).toInt(),
        (maxOf(sx, ex) + 24).toInt(),
        (maxOf(sy, ey) + 24).toInt(),
      )
    val ok =
      runWithoutOverlayOverlap(swipeBounds) {
        dispatchSwipeGesture(startX = sx, startY = sy, endX = ex, endY = ey, durationMs = 240L)
      }
    return ActionExecutionOutcome(
      ok,
      if (ok) "Swiped @($startNormX,$startNormY)->@($endNormX,$endNormY)" else "Coordinate swipe failed",
    )
  }

  private suspend fun executeSwipeSequence(
    action: SkyDiveAction.SwipeSequence,
    runWithoutOverlayOverlap: suspend (Rect?, suspend () -> Boolean) -> Boolean,
  ): ActionExecutionOutcome {
    val metrics = resources.displayMetrics
    val w = metrics.widthPixels.coerceAtLeast(100).toFloat()
    val h = metrics.heightPixels.coerceAtLeast(100).toFloat()
    val cx = (action.normX.coerceIn(220, 780) / 1000f) * w
    val cy = (action.normY.coerceIn(260, 760) / 1000f) * h
    val dx = w * 0.24f
    val dy = h * 0.18f
    val minX = w * 0.14f
    val maxX = w * 0.86f
    val minY = h * 0.20f
    val maxY = h * 0.82f
    val boardRect = Rect(minX.toInt(), minY.toInt(), maxX.toInt(), maxY.toInt())

    val ok =
      runWithoutOverlayOverlap(boardRect) {
        var anyOk = false
        for (dir in action.directions) {
          val (sx, sy, ex, ey) =
            when (dir.lowercase()) {
              "left" -> listOf((cx + dx).coerceAtMost(maxX), cy, (cx - dx).coerceAtLeast(minX), cy)
              "right" -> listOf((cx - dx).coerceAtLeast(minX), cy, (cx + dx).coerceAtMost(maxX), cy)
              "up" -> listOf(cx, (cy + dy).coerceAtMost(maxY), cx, (cy - dy).coerceAtLeast(minY))
              else -> listOf(cx, (cy - dy).coerceAtLeast(minY), cx, (cy + dy).coerceAtMost(maxY))
            }
          val stepOk = dispatchSwipeGesture(sx, sy, ex, ey, durationMs = 200L)
          if (stepOk) anyOk = true
          delay(220L)
        }
        anyOk
      }
    return ActionExecutionOutcome(
      ok,
      if (ok) "Executed swipes: ${action.directions.joinToString(" -> ")}"
      else "Swipe sequence failed",
    )
  }

  /**
   * Captures a full-screen screenshot via [AccessibilityService.takeScreenshot] (API 30+, supported
   * across `minSdk = 31`) scaled cleanly to an immutable software `ARGB_8888` bitmap.
   */
  suspend fun takeVisualScreenshot(maxLongestSide: Int = 768): Bitmap? {
    val deferred = CompletableDeferred<Bitmap?>()
    val mainExecutor = ContextCompat.getMainExecutor(this)
    try {
      takeScreenshot(
        Display.DEFAULT_DISPLAY,
        mainExecutor,
        object : TakeScreenshotCallback {
          override fun onSuccess(screenshot: ScreenshotResult) {
            val hwBuffer = screenshot.hardwareBuffer
            val bitmap =
              try {
                val wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                if (wrapped == null || wrapped.isRecycled) {
                  null
                } else {
                  val target =
                    LiveChatScreenShareHelper.computeScaledDimensionsPreservingAspect(
                      width = wrapped.width,
                      height = wrapped.height,
                      maxLongestSide = maxLongestSide,
                    )
                  val soft = wrapped.copy(Bitmap.Config.ARGB_8888, false)
                  wrapped.recycle()
                  if (soft == null) {
                    null
                  } else if (soft.width != target.width || soft.height != target.height) {
                    val scaled = soft.scale(target.width, target.height)
                    if (scaled !== soft) soft.recycle()
                    scaled
                  } else {
                    soft
                  }
                }
              } catch (e: Exception) {
                Log.w(TAG, "Failed wrapping Accessibility screenshot", e)
                null
              } finally {
                runCatching { hwBuffer.close() }
              }
            if (!deferred.isCompleted) deferred.complete(bitmap)
          }

          override fun onFailure(errorCode: Int) {
            Log.w(TAG, "Accessibility takeScreenshot failed with code $errorCode")
            if (!deferred.isCompleted) deferred.complete(null)
          }
        },
      )
    } catch (e: Exception) {
      Log.w(TAG, "takeScreenshot threw exception", e)
      return null
    }
    return withTimeoutOrNull(2_500L) { deferred.await() }
  }

  private fun findTargetAppRoot(
    ownPackageName: String,
    overlayWindowTitle: String,
  ): AccessibilityNodeInfo? {
    val allWindows = runCatching { windows }.getOrNull().orEmpty()
    val candidateWindows =
      allWindows.filter { win ->
        val root = win.root ?: return@filter false
        val pkg = root.packageName?.toString().orEmpty()
        val title = win.title?.toString().orEmpty()
        val isOwnOverlay =
          pkg == ownPackageName &&
            (title == overlayWindowTitle ||
              title.contains("SkyDive") ||
              win.type == AccessibilityWindowInfo.TYPE_SYSTEM)
        win.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
          !isOwnOverlay &&
          win.type == AccessibilityWindowInfo.TYPE_APPLICATION
      }
    val focusedApp =
      candidateWindows.firstOrNull { it.isFocused || it.isActive } ?: candidateWindows.firstOrNull()
    if (focusedApp?.root != null) {
      return focusedApp.root
    }
    val fallback = rootInActiveWindow ?: return null
    val fallbackPkg = fallback.packageName?.toString().orEmpty()
    val fallbackWindowTitle = fallback.window?.title?.toString().orEmpty()
    if (fallbackPkg == ownPackageName && fallbackWindowTitle == overlayWindowTitle) {
      return null
    }
    return fallback
  }

  @Suppress("DEPRECATION")
  private fun collectNodesRecursive(
    node: AccessibilityNodeInfo?,
    screenW: Int,
    screenH: Int,
    idCounter: AtomicInteger,
    seenSignatures: HashSet<String>,
    outNodes: MutableList<ScreenNodeInfo>,
    depth: Int,
  ) {
    if (node == null || depth > 35 || outNodes.size >= SKYDIVE_MAX_NODES_IN_PROMPT) return
    if (!node.isVisibleToUser) return

    val bounds = Rect()
    node.getBoundsInScreen(bounds)
    val inBounds =
      !bounds.isEmpty &&
        bounds.right > 0 &&
        bounds.bottom > 0 &&
        bounds.left < screenW &&
        bounds.top < screenH

    if (inBounds) {
      val text = node.text?.toString().orEmpty().trim()
      val desc = node.contentDescription?.toString().orEmpty().trim()
      val resId = node.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
      val classShort = node.className?.toString()?.substringAfterLast('.').orEmpty()
      val isInteractive = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable

      // Summarize clickable containers whose own text/desc is blank by inspecting immediate descendants.
      val effectiveText =
        if (text.isEmpty() && desc.isEmpty() && node.isClickable) {
          summarizeChildLabels(node)
        } else {
          text
        }

      val looksLikeUnflaggedControl =
        resId.isNotEmpty() &&
          bounds.width() >= 18 &&
          bounds.height() >= 18 &&
          bounds.width() <= (screenW * 0.45f).toInt() &&
          bounds.height() <= (screenH * 0.20f).toInt() &&
          (classShort.contains("Button", ignoreCase = true) ||
            classShort.contains("Image", ignoreCase = true) ||
            classShort.contains("Icon", ignoreCase = true))

      val isMeaningful =
        node.isEditable ||
          node.isClickable && (effectiveText.isNotEmpty() || desc.isNotEmpty() || resId.isNotEmpty()) ||
          node.isScrollable ||
          node.isCheckable ||
          effectiveText.isNotEmpty() ||
          desc.isNotEmpty() ||
          looksLikeUnflaggedControl

      if (isMeaningful) {
        val cx = bounds.centerX().coerceIn(0, screenW)
        val cy = bounds.centerY().coerceIn(0, screenH)
        val normX = ((cx * 1000f) / screenW).toInt().coerceIn(0, 1000)
        val normY = ((cy * 1000f) / screenH).toInt().coerceIn(0, 1000)
        val role =
          resolveRoleTag(
            classShort = classShort,
            isEditable = node.isEditable,
            isScrollable = node.isScrollable,
            isCheckable = node.isCheckable,
            isClickable = node.isClickable,
          )
        val sig = "$role|$effectiveText|$desc|$resId|$normX|$normY"
        if (seenSignatures.add(sig)) {
          val id = idCounter.getAndIncrement()
          activeNodeMap[id] = node
          outNodes +=
            ScreenNodeInfo(
              id = id,
              roleTag = role,
              text = effectiveText,
              contentDescription = desc,
              resourceIdShort = resId,
              classNameShort = classShort,
              leftPx = bounds.left,
              topPx = bounds.top,
              rightPx = bounds.right,
              bottomPx = bounds.bottom,
              centerX = cx,
              centerY = cy,
              normalizedCenterX = normX,
              normalizedCenterY = normY,
              isClickable = node.isClickable,
              isEditable = node.isEditable,
              isScrollable = node.isScrollable,
              isFocused = node.isFocused,
              isChecked = node.isChecked,
              isSelected = node.isSelected,
              isPassword = node.isPassword,
            )
        }
      }
    }

    for (i in 0 until node.childCount) {
      if (outNodes.size >= SKYDIVE_MAX_NODES_IN_PROMPT) break
      collectNodesRecursive(
        node = node.getChild(i),
        screenW = screenW,
        screenH = screenH,
        idCounter = idCounter,
        seenSignatures = seenSignatures,
        outNodes = outNodes,
        depth = depth + 1,
      )
    }
  }

  private fun summarizeChildLabels(parent: AccessibilityNodeInfo): String {
    val parts = ArrayList<String>(2)
    fun visit(node: AccessibilityNodeInfo, depth: Int) {
      if (depth > 3 || parts.size >= 2) return
      for (i in 0 until node.childCount) {
        val child = node.getChild(i) ?: continue
        val t = child.text?.toString()?.trim().orEmpty()
        val d = child.contentDescription?.toString()?.trim().orEmpty()
        val label = t.ifEmpty { d }
        if (label.isNotEmpty() && label !in parts) {
          parts += label
          if (parts.size >= 2) return
        } else {
          visit(child, depth + 1)
        }
      }
    }
    visit(parent, 0)
    return parts.joinToString(" · ")
  }

  private fun resolveRoleTag(
    classShort: String,
    isEditable: Boolean,
    isScrollable: Boolean,
    isCheckable: Boolean,
    isClickable: Boolean,
  ): String {
    val lower = classShort.lowercase()
    return when {
      isEditable || lower.contains("edittext") -> "INPUT"
      isCheckable && lower.contains("switch") -> "SWITCH"
      isCheckable -> "CHECK"
      lower.contains("tab") -> "TAB"
      isScrollable && !isClickable -> "SCROLL"
      isClickable || lower.contains("button") -> "BTN"
      lower.contains("image") && !isClickable -> "IMG"
      else -> "TEXT"
    }
  }

  private fun performClickIfSameTarget(
    startNode: AccessibilityNodeInfo,
    targetBounds: Rect,
  ): Boolean {
    if (startNode.isClickable && startNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
      return true
    }
    val parent = startNode.parent ?: return false
    if (!parent.isClickable) return false
    val parentBounds = Rect()
    parent.getBoundsInScreen(parentBounds)
    val sameTightBounds =
      kotlin.math.abs(parentBounds.width() - targetBounds.width()) <= 96 &&
        kotlin.math.abs(parentBounds.height() - targetBounds.height()) <= 96
    return sameTightBounds && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
  }

  private fun performClickWalkingParents(startNode: AccessibilityNodeInfo): Boolean {
    var cursor: AccessibilityNodeInfo? = startNode
    var steps = 0
    while (cursor != null && steps < 5) {
      if (cursor.isClickable && cursor.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
        return true
      }
      cursor = cursor.parent
      steps++
    }
    return false
  }

  private fun findFocusedOrFirstEditableNode(): AccessibilityNodeInfo? {
    findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable && it.isVisibleToUser }
      ?.let { return it }
    val root = rootInActiveWindow ?: return null
    fun dfs(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
      if (node == null || depth > 25) return null
      if (node.isVisibleToUser && node.isEditable) return node
      for (i in 0 until node.childCount) {
        dfs(node.getChild(i), depth + 1)?.let { return it }
      }
      return null
    }
    return dfs(root, 0)
  }

  private fun findFirstScrollableNode(): AccessibilityNodeInfo? {
    val root = rootInActiveWindow ?: return null
    fun dfs(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
      if (node == null || depth > 20) return null
      if (node.isVisibleToUser && node.isScrollable) return node
      for (i in 0 until node.childCount) {
        dfs(node.getChild(i), depth + 1)?.let { return it }
      }
      return null
    }
    return dfs(root, 0)
  }

  private suspend fun dispatchTapGesture(xPx: Float, yPx: Float): Boolean {
    val path = Path().apply { moveTo(xPx.coerceAtLeast(1f), yPx.coerceAtLeast(1f)) }
    val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    return dispatchGestureSuspend(gesture)
  }

  private suspend fun dispatchSwipeGesture(
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    durationMs: Long,
  ): Boolean {
    val path =
      Path().apply {
        moveTo(startX.coerceAtLeast(1f), startY.coerceAtLeast(1f))
        lineTo(endX.coerceAtLeast(1f), endY.coerceAtLeast(1f))
      }
    val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(120L))
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    return dispatchGestureSuspend(gesture)
  }

  private suspend fun dispatchGestureSuspend(gesture: GestureDescription): Boolean {
    val deferred = CompletableDeferred<Boolean>()
    val accepted =
      withContext(Dispatchers.Main.immediate) {
        dispatchGesture(
          gesture,
          object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
              if (!deferred.isCompleted) deferred.complete(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
              if (!deferred.isCompleted) deferred.complete(false)
            }
          },
          null,
        )
      }
    if (!accepted) return false
    return withTimeoutOrNull(3_000L) { deferred.await() } ?: false
  }

  private fun resolveAppLabel(packageName: String): String {
    if (packageName.isBlank()) return ""
    return runCatching {
      val appInfo = packageManager.getApplicationInfo(packageName, 0)
      packageManager.getApplicationLabel(appInfo).toString()
    }.getOrDefault("")
  }

  companion object {
    @Volatile var instance: SkyDiveAccessibilityService? = null
      private set

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    fun isServiceEnabled(context: Context): Boolean {
      if (instance != null) return true
      val enabledServices =
        runCatching {
          Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
          )
        }.getOrNull() ?: return false
      val expectedComponent = ComponentName(context, SkyDiveAccessibilityService::class.java)
      val splitter = TextUtils.SimpleStringSplitter(':')
      splitter.setString(enabledServices)
      while (splitter.hasNext()) {
        val raw = splitter.next()
        val parsed = ComponentName.unflattenFromString(raw)
        if (parsed != null && parsed == expectedComponent) {
          return true
        }
      }
      return false
    }
  }
}
