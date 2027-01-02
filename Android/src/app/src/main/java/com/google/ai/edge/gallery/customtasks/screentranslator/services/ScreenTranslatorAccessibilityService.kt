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

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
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
import com.google.ai.edge.gallery.customtasks.screentranslator.models.AccessibilityScreenTextNode
import com.google.ai.edge.gallery.customtasks.screentranslator.models.EditableInputBoxSnapshot
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "AGScreenTransA11y"
private const val MAX_VISIBLE_NODES = 120

/** Fullscreen captured bitmap paired with physical display dimensions for exact overlay mapping. */
data class CapturedScreenFrame(
  val bitmap: Bitmap,
  val displayWidthPx: Int,
  val displayHeightPx: Int,
  val appLabel: String = "",
  val packageName: String = "",
)

/** Outcome of writing translated text back into a target chat or search input field. */
data class InputBoxInjectionResult(
  val success: Boolean,
  val message: String,
)

/**
 * Dedicated Android [AccessibilityService] for **Screen Translator**:
 * - Captures clean screen frames on Android 12–16 without per-session consent popups.
 * - Extracts crisp visible UI text nodes (filtered cleanly from our own overlays) for Universal Copy.
 * - Reads active chat input fields (`EditText`) and injects translated replies in place.
 */
class ScreenTranslatorAccessibilityService : AccessibilityService() {

  private val lastEditableNodeRef = AtomicReference<AccessibilityNodeInfo?>(null)

  override fun onServiceConnected() {
    super.onServiceConnected()
    instance = this
    _isConnected.value = true
    Log.i(TAG, "Screen Translator AccessibilityService connected")
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    // Runs on-demand when the user triggers Screen Translator from the floating bubble.
  }

  override fun onInterrupt() {
    Log.w(TAG, "Screen Translator AccessibilityService interrupted")
  }

  override fun onUnbind(intent: android.content.Intent?): Boolean {
    lastEditableNodeRef.set(null)
    if (instance === this) instance = null
    _isConnected.value = false
    return super.onUnbind(intent)
  }

  override fun onDestroy() {
    lastEditableNodeRef.set(null)
    if (instance === this) instance = null
    _isConnected.value = false
    super.onDestroy()
  }

  /**
   * Captures a physical screenshot via [AccessibilityService.takeScreenshot] paired with raw display
   * width/height so normalized OCR coordinates align 1:1 with overlay windows.
   */
  suspend fun takeVisualScreenshot(maxLongestSide: Int = 1440): CapturedScreenFrame? {
    val deferred = CompletableDeferred<CapturedScreenFrame?>()
    val mainExecutor = ContextCompat.getMainExecutor(this)
    try {
      takeScreenshot(
        Display.DEFAULT_DISPLAY,
        mainExecutor,
        object : TakeScreenshotCallback {
          override fun onSuccess(screenshot: ScreenshotResult) {
            val hwBuffer = screenshot.hardwareBuffer
            val frame =
              try {
                val wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                if (wrapped == null || wrapped.isRecycled) {
                  null
                } else {
                  val fullW = wrapped.width.coerceAtLeast(1)
                  val fullH = wrapped.height.coerceAtLeast(1)
                  val target =
                    LiveChatScreenShareHelper.computeScaledDimensionsPreservingAspect(
                      width = fullW,
                      height = fullH,
                      maxLongestSide = maxLongestSide,
                    )
                  val soft = wrapped.copy(Bitmap.Config.ARGB_8888, false)
                  wrapped.recycle()
                  val finalBmp =
                    if (soft == null) {
                      null
                    } else if (soft.width != target.width || soft.height != target.height) {
                      val scaled = soft.scale(target.width, target.height)
                      if (scaled !== soft) soft.recycle()
                      scaled
                    } else {
                      soft
                    }
                  finalBmp?.let {
                    CapturedScreenFrame(
                      bitmap = it,
                      displayWidthPx = fullW,
                      displayHeightPx = fullH,
                    )
                  }
                }
              } catch (e: Exception) {
                Log.w(TAG, "Failed wrapping Accessibility screenshot", e)
                null
              } finally {
                runCatching { hwBuffer.close() }
              }
            if (!deferred.isCompleted) deferred.complete(frame)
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
    return withTimeoutOrNull(2_800L) { deferred.await() }
  }

  /**
   * Collects visible text nodes and metadata from the foreground application window while ignoring
   * Screen Translator's own floating windows.
   */
  suspend fun captureVisibleTextNodes(
    ownPackageName: String,
    overlayTitlePrefix: String,
  ): Triple<String, String, List<AccessibilityScreenTextNode>> =
    withContext(Dispatchers.Main.immediate) {
      val metrics = resources.displayMetrics
      val screenW = metrics.widthPixels.coerceAtLeast(1)
      val screenH = metrics.heightPixels.coerceAtLeast(1)
      val root = findTargetAppRoot(ownPackageName, overlayTitlePrefix)
        ?: return@withContext Triple("", "", emptyList())

      val pkg = root.packageName?.toString().orEmpty()
      val label = resolveAppLabel(pkg)
      val nodes = ArrayList<AccessibilityScreenTextNode>(MAX_VISIBLE_NODES)
      val idGen = AtomicInteger(1)
      val seen = HashSet<String>()

      collectTextNodesRecursive(
        node = root,
        screenW = screenW,
        screenH = screenH,
        idGen = idGen,
        seen = seen,
        out = nodes,
        depth = 0,
      )
      Triple(pkg, label, nodes)
    }

  /** Reads the focused chat/message input field (or the bottom-most visible editable `EditText`). */
  suspend fun readFocusedOrActiveInputBox(
    ownPackageName: String,
    overlayTitlePrefix: String,
  ): EditableInputBoxSnapshot? =
    withContext(Dispatchers.Main.immediate) {
      val targetRoot = findTargetAppRoot(ownPackageName, overlayTitlePrefix)
      val focused =
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { node ->
          node.isEditable &&
            node.isVisibleToUser &&
            !(node.packageName?.toString() == ownPackageName &&
              node.window?.title?.toString().orEmpty().startsWith(overlayTitlePrefix))
        }
      val chosen = focused ?: targetRoot?.let { findBestEditableNode(it) }
      if (chosen == null) {
        lastEditableNodeRef.set(null)
        return@withContext null
      }
      chosen.refresh()
      val bounds = Rect()
      chosen.getBoundsInScreen(bounds)
      lastEditableNodeRef.set(chosen)
      val actualText =
        if (chosen.isShowingHintText) "" else chosen.text?.toString().orEmpty()
      EditableInputBoxSnapshot(
        packageName = chosen.packageName?.toString().orEmpty(),
        text = actualText,
        leftPx = bounds.left,
        topPx = bounds.top,
        rightPx = bounds.right,
        bottomPx = bounds.bottom,
      )
    }

  /** Writes [translatedText] directly into the active chat input field (`ACTION_SET_TEXT` or paste). */
  suspend fun replaceInputBoxText(
    ownPackageName: String,
    overlayTitlePrefix: String,
    translatedText: String,
  ): InputBoxInjectionResult =
    withContext(Dispatchers.Main.immediate) {
      val root = findTargetAppRoot(ownPackageName, overlayTitlePrefix)
      val cached = lastEditableNodeRef.get()?.takeIf { runCatching { it.refresh() }.getOrDefault(false) && it.isVisibleToUser }
      val target =
        cached
          ?: findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable && it.isVisibleToUser }
          ?: root?.let { findBestEditableNode(it) }

      if (target == null) {
        return@withContext InputBoxInjectionResult(
          success = false,
          message = "No active chat input box found on screen",
        )
      }

      target.refresh()
      target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
      target.performAction(AccessibilityNodeInfo.ACTION_CLICK)

      val args =
        Bundle().apply {
          putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
            translatedText,
          )
        }
      val replaced =
        if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
          true
        } else {
          // Select-all + paste fallback for custom WebView/IME chat composers.
          val existingLen =
            if (target.isShowingHintText) 0 else target.text?.length ?: 0
          if (existingLen > 0) {
            val selArgs =
              Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
              }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
          }
          val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
          clipboard?.setPrimaryClip(ClipData.newPlainText("screen_translator_input", translatedText))
          target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }

      if (replaced) {
        lastEditableNodeRef.set(target)
        InputBoxInjectionResult(success = true, message = "Updated chat input field")
      } else {
        InputBoxInjectionResult(success = false, message = "Could not inject text into this field")
      }
    }

  private fun findTargetAppRoot(
    ownPackageName: String,
    overlayTitlePrefix: String,
  ): AccessibilityNodeInfo? {
    val allWindows = runCatching { windows }.getOrNull().orEmpty()
    val candidateWindows =
      allWindows.filter { win ->
        val root = win.root ?: return@filter false
        val pkg = root.packageName?.toString().orEmpty()
        val title = win.title?.toString().orEmpty()
        val isOwnOverlay =
          pkg == ownPackageName &&
            (title.startsWith(overlayTitlePrefix) ||
              title.contains("ScreenTranslator", ignoreCase = true) ||
              title.contains("SkyDive", ignoreCase = true))
        win.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
          !isOwnOverlay &&
          win.type == AccessibilityWindowInfo.TYPE_APPLICATION
      }
    val focused =
      candidateWindows.firstOrNull { it.isFocused || it.isActive } ?: candidateWindows.firstOrNull()
    if (focused?.root != null) {
      return focused.root
    }
    val fallback = rootInActiveWindow ?: return null
    val pkg = fallback.packageName?.toString().orEmpty()
    val title = fallback.window?.title?.toString().orEmpty()
    if (pkg == ownPackageName && title.startsWith(overlayTitlePrefix)) return null
    return fallback
  }

  private fun findBestEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
    fun dfs(node: AccessibilityNodeInfo?, depth: Int) {
      if (node == null || depth > 28) return
      if (node.isVisibleToUser && node.isEditable) {
        val r = Rect()
        node.getBoundsInScreen(r)
        if (!r.isEmpty) {
          candidates.add(node to r)
        }
      }
      for (i in 0 until node.childCount) {
        dfs(node.getChild(i), depth + 1)
      }
    }
    dfs(root, 0)
    // Prefer focused or lower/larger composer box (typical messaging chat bar).
    return candidates
      .maxByOrNull { (node, rect) ->
        (if (node.isFocused) 10_000 else 0) + rect.bottom + (rect.width() / 8)
      }
      ?.first
  }

  private fun collectTextNodesRecursive(
    node: AccessibilityNodeInfo?,
    screenW: Int,
    screenH: Int,
    idGen: AtomicInteger,
    seen: HashSet<String>,
    out: MutableList<AccessibilityScreenTextNode>,
    depth: Int,
  ) {
    if (node == null || depth > 35 || out.size >= MAX_VISIBLE_NODES) return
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
      val rawText = if (node.isShowingHintText) "" else node.text?.toString().orEmpty().trim()
      val contentDesc = node.contentDescription?.toString().orEmpty().trim()
      val label = rawText.ifEmpty { if (node.isClickable && node.childCount == 0) contentDesc else "" }
      if (label.isNotEmpty() && !node.isPassword) {
        val sig = "$label|${bounds.left}|${bounds.top}|${bounds.right}|${bounds.bottom}"
        if (seen.add(sig)) {
          out.add(
            AccessibilityScreenTextNode(
              id = idGen.getAndIncrement(),
              leftPx = bounds.left.coerceIn(0, screenW),
              topPx = bounds.top.coerceIn(0, screenH),
              rightPx = bounds.right.coerceIn(0, screenW),
              bottomPx = bounds.bottom.coerceIn(0, screenH),
              text = label,
              isEditable = node.isEditable,
              isClickable = node.isClickable,
            )
          )
        }
      }
    }

    for (i in 0 until node.childCount) {
      if (out.size >= MAX_VISIBLE_NODES) break
      collectTextNodesRecursive(
        node = node.getChild(i),
        screenW = screenW,
        screenH = screenH,
        idGen = idGen,
        seen = seen,
        out = out,
        depth = depth + 1,
      )
    }
  }

  private fun resolveAppLabel(packageName: String): String {
    if (packageName.isBlank()) return ""
    return runCatching {
      val info = packageManager.getApplicationInfo(packageName, 0)
      packageManager.getApplicationLabel(info).toString()
    }.getOrDefault("")
  }

  companion object {
    @Volatile var instance: ScreenTranslatorAccessibilityService? = null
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
      val expected = ComponentName(context, ScreenTranslatorAccessibilityService::class.java)
      val splitter = TextUtils.SimpleStringSplitter(':')
      splitter.setString(enabledServices)
      while (splitter.hasNext()) {
        val parsed = ComponentName.unflattenFromString(splitter.next())
        if (parsed != null && parsed == expected) return true
      }
      return false
    }
  }
}
