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

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.core.graphics.scale
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatScreenShareHelper
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatScreenShareOverlayUiModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "AGLiveChatScreenShare"
private const val PREVIEW_DECODE_THROTTLE_MS = 280L
private const val FIRST_FRAME_WAIT_TIMEOUT_MS = 650L

/**
 * Coordinates Live Chat MediaProjection screen sharing across the ViewModel, foreground service, and
 * optional floating overlay pill.
 */
interface LiveChatScreenShareController {
  val isScreenShareActive: StateFlow<Boolean>
  val latestPreviewBitmap: StateFlow<Bitmap?>
  val overlayUiModel: StateFlow<LiveChatScreenShareOverlayUiModel>

  fun hasOverlayPermission(): Boolean

  fun startScreenShareService(resultCode: Int, data: Intent)

  fun stopScreenShare()

  fun startWithProjection(projection: MediaProjection): Boolean

  fun captureCurrentScreenshot(): Bitmap?

  suspend fun awaitScreenshot(): Bitmap?

  fun markScreenshotCaptured()

  fun setAppInForeground(inForeground: Boolean)

  fun updateVoiceSessionState(
    phase: LiveChatPhase,
    isLiveSessionActive: Boolean,
    isSpeakingTts: Boolean,
    isRunningInference: Boolean,
    audioLevel: Float,
  )

  fun registerCallbacks(
    onToggleMic: () -> Unit,
    onInterruptOrSendNow: () -> Unit,
    onStopScreenShare: () -> Unit,
    onStopService: () -> Unit = {},
  )

  fun unregisterCallbacks()

  fun requestToggleMic()

  fun requestInterruptOrSendNow()
}

/** No-op [LiveChatScreenShareController] for JVM unit tests. */
internal object NoOpLiveChatScreenShareController : LiveChatScreenShareController {
  private val activeFlow = MutableStateFlow(false)
  private val previewFlow = MutableStateFlow<Bitmap?>(null)
  private val overlayFlow = MutableStateFlow(LiveChatScreenShareOverlayUiModel())

  override val isScreenShareActive: StateFlow<Boolean> = activeFlow.asStateFlow()
  override val latestPreviewBitmap: StateFlow<Bitmap?> = previewFlow.asStateFlow()
  override val overlayUiModel: StateFlow<LiveChatScreenShareOverlayUiModel> =
    overlayFlow.asStateFlow()

  override fun hasOverlayPermission(): Boolean = false

  override fun startScreenShareService(resultCode: Int, data: Intent) {}

  override fun stopScreenShare() {
    activeFlow.value = false
  }

  override fun startWithProjection(projection: MediaProjection): Boolean = false

  override fun captureCurrentScreenshot(): Bitmap? = null

  override suspend fun awaitScreenshot(): Bitmap? = null

  override fun markScreenshotCaptured() {}

  override fun setAppInForeground(inForeground: Boolean) {}

  override fun updateVoiceSessionState(
    phase: LiveChatPhase,
    isLiveSessionActive: Boolean,
    isSpeakingTts: Boolean,
    isRunningInference: Boolean,
    audioLevel: Float,
  ) {}

  override fun registerCallbacks(
    onToggleMic: () -> Unit,
    onInterruptOrSendNow: () -> Unit,
    onStopScreenShare: () -> Unit,
    onStopService: () -> Unit,
  ) {}

  override fun unregisterCallbacks() {}

  override fun requestToggleMic() {}

  override fun requestInterruptOrSendNow() {}
}

/**
 * Android [MediaProjection] + [VirtualDisplay] + [ImageReader] implementation supplying fresh,
 * aspect-preserving full-screen screenshots to Live Chat when the user finishes talking.
 */
@Singleton
class AndroidLiveChatScreenShareController
@Inject
constructor(@ApplicationContext private val context: Context) : LiveChatScreenShareController {

  private val appContext = context.applicationContext
  private val captureLock = Any()

  private val _isScreenShareActive = MutableStateFlow(false)
  override val isScreenShareActive: StateFlow<Boolean> = _isScreenShareActive.asStateFlow()

  private val _latestPreviewBitmap = MutableStateFlow<Bitmap?>(null)
  override val latestPreviewBitmap: StateFlow<Bitmap?> = _latestPreviewBitmap.asStateFlow()

  private val _overlayUiModel =
    MutableStateFlow(
      LiveChatScreenShareOverlayUiModel(hasOverlayPermission = hasOverlayPermission())
    )
  override val overlayUiModel: StateFlow<LiveChatScreenShareOverlayUiModel> =
    _overlayUiModel.asStateFlow()

  private val isRunning = AtomicBoolean(false)
  private val latestBitmapRef = AtomicReference<Bitmap?>(null)
  private val firstFrameDeferred = AtomicReference<CompletableDeferred<Bitmap?>?>(null)

  private var mediaProjection: MediaProjection? = null
  private var projectionCallback: MediaProjection.Callback? = null
  private var virtualDisplay: VirtualDisplay? = null
  private var imageReader: ImageReader? = null
  private var captureThread: HandlerThread? = null
  private var captureHandler: Handler? = null
  @Volatile private var lastDecodedAtMs: Long = 0L

  @Volatile private var onToggleMicCallback: () -> Unit = {}
  @Volatile private var onInterruptCallback: () -> Unit = {}
  @Volatile private var onStopScreenShareCallback: () -> Unit = {}
  @Volatile private var onStopServiceCallback: () -> Unit = {}

  override fun hasOverlayPermission(): Boolean =
    runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)

  override fun startScreenShareService(resultCode: Int, data: Intent) {
    LiveChatScreenShareService.startWithProjection(appContext, resultCode, data)
  }

  override fun startWithProjection(projection: MediaProjection): Boolean {
    stopCaptureResources(stopProjection = true)

    val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    val bounds = windowManager?.currentWindowMetrics?.bounds
    val displayMetrics = appContext.resources.displayMetrics
    val rawWidth = bounds?.width()?.takeIf { it > 0 } ?: displayMetrics.widthPixels
    val rawHeight = bounds?.height()?.takeIf { it > 0 } ?: displayMetrics.heightPixels
    val densityDpi =
      appContext.resources.configuration.densityDpi.takeIf { it > 0 } ?: displayMetrics.densityDpi

    val captureSize =
      LiveChatScreenShareHelper.computeCaptureDimensions(
        displayWidth = rawWidth,
        displayHeight = rawHeight,
        maxLongestSide = LiveChatScreenShareHelper.DEFAULT_VIRTUAL_DISPLAY_MAX_DIMENSION,
      )

    val callback =
      object : MediaProjection.Callback() {
        override fun onStop() {
          Log.i(TAG, "Screen share MediaProjection stopped by system")
          if (isRunning.get()) {
            stopScreenShare()
          }
        }
      }

    try {
      projection.registerCallback(callback, Handler(Looper.getMainLooper()))
    } catch (e: Exception) {
      Log.e(TAG, "Failed registering MediaProjection callback", e)
      runCatching { projection.stop() }
      return false
    }

    val thread = HandlerThread("LiveChatScreenShare").apply { start() }
    val handler = Handler(thread.looper)

    val reader =
      try {
        ImageReader.newInstance(
          captureSize.width,
          captureSize.height,
          PixelFormat.RGBA_8888,
          /* maxImages= */ 2,
        )
      } catch (e: Exception) {
        Log.e(TAG, "Failed creating ImageReader", e)
        runCatching { projection.unregisterCallback(callback) }
        runCatching { projection.stop() }
        runCatching { thread.quitSafely() }
        return false
      }

    reader.setOnImageAvailableListener(
      { activeReader ->
        var image: Image? = null
        synchronized(captureLock) {
          try {
            image = activeReader.acquireLatestImage()
            val frame = image ?: return@synchronized
            val nowMs = SystemClock.elapsedRealtime()
            val hasInitialFrame = latestBitmapRef.get() != null
            val hasWaiter = firstFrameDeferred.get() != null
            if (!hasInitialFrame || hasWaiter || nowMs - lastDecodedAtMs >= PREVIEW_DECODE_THROTTLE_MS) {
              val decoded = decodeImageToBitmap(frame, captureSize.width, captureSize.height)
              if (decoded != null) {
                latestBitmapRef.set(decoded)
                lastDecodedAtMs = nowMs
                _latestPreviewBitmap.value = createPreviewThumbnail(decoded)
                firstFrameDeferred.getAndSet(null)?.complete(decoded.immutableCopy())
              }
            }
          } catch (e: Exception) {
            Log.w(TAG, "Failed reading VirtualDisplay frame", e)
          } finally {
            runCatching { image?.close() }
          }
        }
      },
      handler,
    )

    val display =
      try {
        projection.createVirtualDisplay(
          "LiveChatScreenShare",
          captureSize.width,
          captureSize.height,
          densityDpi,
          DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
          reader.surface,
          null,
          handler,
        )
      } catch (e: Exception) {
        Log.e(TAG, "Failed creating VirtualDisplay", e)
        runCatching { reader.setOnImageAvailableListener(null, null) }
        runCatching { reader.close() }
        runCatching { projection.unregisterCallback(callback) }
        runCatching { projection.stop() }
        runCatching { thread.quitSafely() }
        return false
      }

    if (display == null) {
      runCatching { reader.setOnImageAvailableListener(null, null) }
      runCatching { reader.close() }
      runCatching { projection.unregisterCallback(callback) }
      runCatching { projection.stop() }
      runCatching { thread.quitSafely() }
      return false
    }

    synchronized(captureLock) {
      mediaProjection = projection
      projectionCallback = callback
      imageReader = reader
      virtualDisplay = display
      captureThread = thread
      captureHandler = handler
      lastDecodedAtMs = 0L
    }
    isRunning.set(true)
    _isScreenShareActive.value = true
    _overlayUiModel.update {
      it.copy(isActive = true, hasOverlayPermission = hasOverlayPermission())
    }
    return true
  }

  override fun captureCurrentScreenshot(): Bitmap? {
    if (!isRunning.get()) return null
    synchronized(captureLock) {
      val reader = imageReader
      if (reader != null) {
        var latestImage: Image? = null
        try {
          latestImage = reader.acquireLatestImage()
          if (latestImage != null) {
            val decoded = decodeImageToBitmap(latestImage, reader.width, reader.height)
            if (decoded != null) {
              latestBitmapRef.set(decoded)
              lastDecodedAtMs = SystemClock.elapsedRealtime()
              _latestPreviewBitmap.value = createPreviewThumbnail(decoded)
            }
          }
        } catch (e: Exception) {
          Log.w(TAG, "Could not pull latest frame on demand", e)
        } finally {
          runCatching { latestImage?.close() }
        }
      }
    }
    return latestBitmapRef.get()?.immutableCopy()
  }

  override suspend fun awaitScreenshot(): Bitmap? {
    captureCurrentScreenshot()?.let { return it }
    if (!isRunning.get()) return null
    val deferred = CompletableDeferred<Bitmap?>()
    firstFrameDeferred.getAndSet(deferred)?.complete(null)
    captureCurrentScreenshot()?.let { immediate ->
      firstFrameDeferred.compareAndSet(deferred, null)
      deferred.complete(immediate)
      return immediate
    }
    val awaited = withTimeoutOrNull(FIRST_FRAME_WAIT_TIMEOUT_MS) { deferred.await() }
    firstFrameDeferred.compareAndSet(deferred, null)
    return awaited?.immutableCopy() ?: captureCurrentScreenshot()
  }

  override fun markScreenshotCaptured() {
    val nowMs = System.currentTimeMillis()
    _overlayUiModel.update { it.copy(lastCapturedAtMs = nowMs) }
  }

  override fun stopScreenShare() {
    val wasActive = isRunning.getAndSet(false) || _isScreenShareActive.value
    stopCaptureResources(stopProjection = true)
    _isScreenShareActive.value = false
    _latestPreviewBitmap.value = null
    _overlayUiModel.update {
      it.copy(isActive = false, lastCapturedAtMs = 0L)
    }
    if (wasActive) {
      onStopScreenShareCallback.invoke()
      onStopServiceCallback.invoke()
    }
    LiveChatScreenShareService.stopService(appContext)
  }

  override fun setAppInForeground(inForeground: Boolean) {
    val canOverlay = hasOverlayPermission()
    _overlayUiModel.update {
      it.copy(isAppInForeground = inForeground, hasOverlayPermission = canOverlay)
    }
  }

  override fun updateVoiceSessionState(
    phase: LiveChatPhase,
    isLiveSessionActive: Boolean,
    isSpeakingTts: Boolean,
    isRunningInference: Boolean,
    audioLevel: Float,
  ) {
    _overlayUiModel.update {
      it.copy(
        phase = phase,
        isLiveSessionActive = isLiveSessionActive,
        isSpeakingTts = isSpeakingTts,
        isRunningInference = isRunningInference,
        audioLevel = audioLevel,
        hasOverlayPermission = hasOverlayPermission(),
      )
    }
  }

  override fun registerCallbacks(
    onToggleMic: () -> Unit,
    onInterruptOrSendNow: () -> Unit,
    onStopScreenShare: () -> Unit,
    onStopService: () -> Unit,
  ) {
    onToggleMicCallback = onToggleMic
    onInterruptCallback = onInterruptOrSendNow
    onStopScreenShareCallback = onStopScreenShare
    onStopServiceCallback = onStopService
  }

  override fun unregisterCallbacks() {
    onToggleMicCallback = {}
    onInterruptCallback = {}
    onStopScreenShareCallback = {}
    onStopServiceCallback = {}
  }

  override fun requestToggleMic() {
    onToggleMicCallback.invoke()
  }

  override fun requestInterruptOrSendNow() {
    onInterruptCallback.invoke()
  }

  private fun stopCaptureResources(stopProjection: Boolean) {
    firstFrameDeferred.getAndSet(null)?.complete(null)
    synchronized(captureLock) {
      runCatching { imageReader?.setOnImageAvailableListener(null, null) }
      runCatching { virtualDisplay?.release() }
      virtualDisplay = null
      runCatching { imageReader?.close() }
      imageReader = null
      if (stopProjection) {
        val proj = mediaProjection
        val cb = projectionCallback
        mediaProjection = null
        projectionCallback = null
        if (proj != null && cb != null) {
          runCatching { proj.unregisterCallback(cb) }
        }
        if (proj != null) {
          runCatching { proj.stop() }
        }
      }
      runCatching { captureThread?.quitSafely() }
      captureThread = null
      captureHandler = null
      latestBitmapRef.set(null)
      lastDecodedAtMs = 0L
    }
  }

  private fun decodeImageToBitmap(image: Image, expectedWidth: Int, expectedHeight: Int): Bitmap? {
    val planes = image.planes
    if (planes.isEmpty()) return null
    val plane = planes[0]
    val buffer = plane.buffer ?: return null
    val width = image.width.takeIf { it > 0 } ?: expectedWidth
    val height = image.height.takeIf { it > 0 } ?: expectedHeight
    val pixelStride = plane.pixelStride
    val rowStride = plane.rowStride
    if (pixelStride <= 0 || rowStride <= 0 || width <= 0 || height <= 0) return null

    val rowPadding = (rowStride - pixelStride * width).coerceAtLeast(0)
    val paddedWidth = width + rowPadding / pixelStride
    if (paddedWidth <= 0) return null

    buffer.rewind()
    val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
    padded.copyPixelsFromBuffer(buffer)
    return if (paddedWidth == width) {
      padded
    } else {
      val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
      padded.recycle()
      cropped
    }
  }

  private fun createPreviewThumbnail(bitmap: Bitmap): Bitmap? {
    if (bitmap.isRecycled) return null
    val target =
      LiveChatScreenShareHelper.computeScaledDimensionsPreservingAspect(
        width = bitmap.width,
        height = bitmap.height,
        maxLongestSide = 280,
      )
    return runCatching { bitmap.scale(target.width, target.height) }.getOrNull()
  }

  private fun Bitmap.immutableCopy(): Bitmap? =
    takeUnless { it.isRecycled }?.copy(config ?: Bitmap.Config.ARGB_8888, false)
}
