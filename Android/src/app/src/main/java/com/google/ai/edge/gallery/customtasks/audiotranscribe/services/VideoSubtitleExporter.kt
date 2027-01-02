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

package com.google.ai.edge.gallery.customtasks.audiotranscribe.services

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleBackdropStyle
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleSettings
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleVisibility
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.VideoFrameRect
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.buildSubtitledVideoDisplayName
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.computeSubtitleBoxPosition
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.computeSubtitleRenderMetrics
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.resolveActiveSubtitleSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.resolveFullscreenSubtitleLines
import com.google.ai.edge.gallery.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "AGVideoSubExporter"
private const val PROGRESS_POLL_INTERVAL_MS = 150L
private const val MAX_OVERLAY_DIMENSION_PX = 1920
private const val EXPORT_MOVIES_SUBFOLDER = "AIEdgeGallery"

/** Result metadata returned when a video with burned-in subtitles is exported to MediaStore. */
data class SubtitledVideoExportResult(
  val contentUri: Uri,
  val displayName: String,
  val relativePath: String = "${Environment.DIRECTORY_MOVIES}/$EXPORT_MOVIES_SUBFOLDER",
)

/**
 * Burns the current transcript/translation subtitles—including visibility mode, text color/size,
 * active spoken-word highlight, dragged position, and resized width/scale—into a new MP4 copy of
 * the source video and saves it to `Movies/AIEdgeGallery/`.
 */
@Singleton
class VideoSubtitleExporter
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

  @OptIn(UnstableApi::class)
  suspend fun exportVideoWithSubtitles(
    sourceUri: Uri,
    sourceFileName: String?,
    segments: List<TranscriptSegment>,
    settings: FullscreenSubtitleSettings,
    wordHighlightBgArgb: Int,
    wordHighlightFgArgb: Int,
    onProgress: (Float) -> Unit,
  ): SubtitledVideoExportResult {
    require(settings.visibility != FullscreenSubtitleVisibility.HIDDEN) {
      "Subtitles are hidden"
    }
    require(segments.any { it.originalText.isNotBlank() || it.translatedText.isNotBlank() }) {
      "No subtitles available to embed"
    }

    val snapshotSegments = segments.map { it.copy(wordTimings = it.safeWordTimings.toList()) }
    val displayName = buildSubtitledVideoDisplayName(sourceFileName)
    val exportDir = File(context.cacheDir, "subtitled_video_exports").apply { mkdirs() }
    val tempFile = File(exportDir, "tmp_${System.currentTimeMillis()}.mp4")

    val targetShortEdgePx =
      settings.exportResolution.maxShortEdgePx?.let { targetLimit ->
        val srcShortEdge = withContext(ioDispatcher) { readSourceShortEdgePx(sourceUri) }
        if (srcShortEdge != null && srcShortEdge > targetLimit) targetLimit else null
      }

    fun newOverlay(): SubtitleBitmapOverlay =
      SubtitleBitmapOverlay(
        segments = snapshotSegments,
        settings = settings,
        wordHighlightBgArgb = wordHighlightBgArgb,
        wordHighlightFgArgb = wordHighlightFgArgb,
      )

    try {
      onProgress(0f)
      try {
        runTransformerOnce(
          sourceUri = sourceUri,
          overlay = newOverlay(),
          targetShortEdgePx = targetShortEdgePx,
          tempOutputFile = tempFile,
          hdrMode = Composition.HDR_MODE_KEEP_HDR,
          onProgress = { encodeProgress -> onProgress((encodeProgress * 0.94f).coerceIn(0f, 0.94f)) },
        )
      } catch (e: ExportException) {
        currentCoroutineContext().ensureActive()
        Log.w(
          TAG,
          "Primary video subtitle export failed (${e.errorCodeName}); retrying with OpenGL HDR tone mapping",
          e,
        )
        runTransformerOnce(
          sourceUri = sourceUri,
          overlay = newOverlay(),
          targetShortEdgePx = targetShortEdgePx,
          tempOutputFile = tempFile,
          hdrMode = Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL,
          onProgress = { encodeProgress ->
            onProgress((encodeProgress * 0.94f).coerceIn(0f, 0.94f))
          },
        )
      }

      currentCoroutineContext().ensureActive()
      onProgress(0.96f)
      val savedUri = withContext(ioDispatcher) { saveMp4ToMediaStore(tempFile, displayName) }
      onProgress(1f)
      return SubtitledVideoExportResult(contentUri = savedUri, displayName = displayName)
    } finally {
      runCatching {
        if (tempFile.exists()) {
          tempFile.delete()
        }
      }
    }
  }

  private fun readSourceShortEdgePx(sourceUri: Uri): Int? =
    runCatching {
      val retriever = MediaMetadataRetriever()
      try {
        retriever.setDataSource(context, sourceUri)
        val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
        val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
        if (w != null && h != null && w > 0 && h > 0) min(w, h) else null
      } finally {
        runCatching { retriever.release() }
      }
    }.getOrNull()

  @OptIn(UnstableApi::class)
  private suspend fun runTransformerOnce(
    sourceUri: Uri,
    overlay: SubtitleBitmapOverlay,
    targetShortEdgePx: Int?,
    tempOutputFile: File,
    hdrMode: Int,
    onProgress: (Float) -> Unit,
  ): ExportResult =
    withContext(Dispatchers.Main.immediate) {
      val completion = CompletableDeferred<ExportResult>()
      val videoEffects =
        buildList<Effect> {
          if (targetShortEdgePx != null) {
            add(Presentation.createForShortSide(targetShortEdgePx))
          }
          add(OverlayEffect(listOf(overlay)))
        }
      val editedMediaItem =
        EditedMediaItem.Builder(MediaItem.fromUri(sourceUri))
          .setEffects(Effects(emptyList(), videoEffects))
          .build()
      val sequence = EditedMediaItemSequence.Builder(listOf(editedMediaItem)).build()
      val composition = Composition.Builder(listOf(sequence)).setHdrMode(hdrMode).build()

      val transformer =
        Transformer.Builder(context)
          .addListener(
            object : Transformer.Listener {
              override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                if (!completion.isCompleted) {
                  completion.complete(exportResult)
                }
              }

              override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException,
              ) {
                if (!completion.isCompleted) {
                  completion.completeExceptionally(exportException)
                }
              }
            }
          )
          .build()

      val progressHolder = ProgressHolder()
      val progressJob =
        launch {
          while (isActive && !completion.isCompleted) {
            if (transformer.getProgress(progressHolder) == Transformer.PROGRESS_STATE_AVAILABLE) {
              onProgress((progressHolder.progress / 100f).coerceIn(0f, 0.99f))
            }
            delay(PROGRESS_POLL_INTERVAL_MS)
          }
        }

      try {
        if (tempOutputFile.exists()) {
          tempOutputFile.delete()
        }
        transformer.start(composition, tempOutputFile.absolutePath)
        completion.await()
      } catch (t: Throwable) {
        runCatching { transformer.cancel() }
        throw t
      } finally {
        progressJob.cancel()
      }
    }

  private fun saveMp4ToMediaStore(sourceFile: File, displayName: String): Uri {
    val resolver = context.contentResolver
    val relativePath = "${Environment.DIRECTORY_MOVIES}/$EXPORT_MOVIES_SUBFOLDER"
    val values =
      ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, relativePath)
        put(MediaStore.Video.Media.IS_PENDING, 1)
      }
    val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val itemUri =
      resolver.insert(collection, values)
        ?: error("Failed to create MediaStore video entry for $displayName")
    try {
      resolver.openOutputStream(itemUri)?.use { output ->
        sourceFile.inputStream().use { input -> input.copyTo(output) }
      } ?: error("Failed to open output stream for $itemUri")
      val readyValues = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
      resolver.update(itemUri, readyValues, null, null)
      return itemUri
    } catch (t: Throwable) {
      runCatching { resolver.delete(itemUri, null, null) }
      throw t
    }
  }
}

/**
 * Dynamic full-frame [BitmapOverlay] that renders time-synced bilingual subtitles with optional
 * spoken-word highlight matching [FullscreenSubtitleSettings].
 *
 * Alternates between two preallocated `ARGB_8888` bitmaps whenever visible subtitle state changes
 * so [BitmapOverlay.getTextureId] reliably re-uploads the updated OpenGL texture while skipping
 * redundant uploads across frames with identical text/word highlight.
 */
@OptIn(UnstableApi::class)
private class SubtitleBitmapOverlay(
  private val segments: List<TranscriptSegment>,
  private val settings: FullscreenSubtitleSettings,
  private val wordHighlightBgArgb: Int,
  private val wordHighlightFgArgb: Int,
) : BitmapOverlay() {

  private data class RenderStateKey(
    val hasContent: Boolean,
    val originalLine: String,
    val translatedLine: String,
    val activeWordStart: Int,
    val activeWordEnd: Int,
  )

  private val lock = Any()
  private var overlayWidth = 1280
  private var overlayHeight = 720
  private var bitmaps = arrayOfNulls<Bitmap>(2)
  private var nextBitmapIndex = 0
  private var lastKey: RenderStateKey? = null
  private var lastBitmap: Bitmap? = null
  private var isReleased = false

  private val pillPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.FILL
    }
  private val boxBorderPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.argb(72, 255, 255, 255)
      style = Paint.Style.STROKE
    }
  private val pillRect = RectF()
  private val strokePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
  private val originalPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
  private val translatedPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

  override fun configure(videoSize: Size) {
    synchronized(lock) {
      super.configure(videoSize)
      val rawW = videoSize.width.coerceAtLeast(2)
      val rawH = videoSize.height.coerceAtLeast(2)
      val maxDim = max(rawW, rawH)
      val scale = if (maxDim > MAX_OVERLAY_DIMENSION_PX) MAX_OVERLAY_DIMENSION_PX.toFloat() / maxDim else 1f
      val targetW = (rawW * scale).roundToInt().coerceAtLeast(2)
      val targetH = (rawH * scale).roundToInt().coerceAtLeast(2)
      if (targetW != overlayWidth || targetH != overlayHeight || bitmaps[0] == null) {
        releaseBitmapsLocked()
        overlayWidth = targetW
        overlayHeight = targetH
        lastKey = null
        lastBitmap = null
        nextBitmapIndex = 0
        allocateBitmapsLocked()
      }
    }
  }

  override fun getBitmap(presentationTimeUs: Long): Bitmap {
    synchronized(lock) {
      if (bitmaps[0] == null && !isReleased) {
        allocateBitmapsLocked()
      }
      val posMs = (presentationTimeUs / 1_000L).coerceAtLeast(0L)
      val activeSegment = resolveActiveSubtitleSegment(posMs, segments)
      val lines =
        resolveFullscreenSubtitleLines(
          segment = activeSegment,
          settings = settings,
          posMs = posMs,
        )
      val activeWord = lines.activeOriginalWord
      val key =
        if (lines.isEmpty) {
          RenderStateKey(
            hasContent = false,
            originalLine = "",
            translatedLine = "",
            activeWordStart = -1,
            activeWordEnd = -1,
          )
        } else {
          RenderStateKey(
            hasContent = true,
            originalLine = lines.originalLine,
            translatedLine = lines.translatedLine,
            activeWordStart = activeWord?.startChar ?: -1,
            activeWordEnd = activeWord?.endCharExclusive ?: -1,
          )
        }

      val cached = lastBitmap
      if (key == lastKey && cached != null && !cached.isRecycled) {
        return cached
      }

      val targetBitmap =
        bitmaps[nextBitmapIndex]?.takeIf { !it.isRecycled }
          ?: Bitmap.createBitmap(overlayWidth, overlayHeight, Bitmap.Config.ARGB_8888).also {
            bitmaps[nextBitmapIndex] = it
          }
      nextBitmapIndex = 1 - nextBitmapIndex

      val canvas = Canvas(targetBitmap)
      canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

      if (key.hasContent) {
        drawSubtitles(
          canvas = canvas,
          originalLine = lines.originalLine,
          translatedLine = lines.translatedLine,
          activeWordStart = key.activeWordStart,
          activeWordEnd = key.activeWordEnd,
        )
      }

      lastKey = key
      lastBitmap = targetBitmap
      return targetBitmap
    }
  }

  private fun drawSubtitles(
    canvas: Canvas,
    originalLine: String,
    translatedLine: String,
    activeWordStart: Int,
    activeWordEnd: Int,
  ) {
    val frame =
      VideoFrameRect(
        leftPx = 0f,
        topPx = 0f,
        widthPx = overlayWidth.toFloat(),
        heightPx = overlayHeight.toFloat(),
      )
    val metrics = computeSubtitleRenderMetrics(frame, settings)
    val textArgb = settings.textColor.argb.toInt()
    val isBackdropNone = settings.backdropStyle == FullscreenSubtitleBackdropStyle.NONE
    val shadowArgb = Color.argb(if (isBackdropNone) 250 else 230, 0, 0, 0)
    val shadowBlur = if (isBackdropNone) metrics.shadowBlurPx * 1.45f else metrics.shadowBlurPx
    val shadowOffset = if (isBackdropNone) metrics.shadowOffsetPx * 1.25f else metrics.shadowOffsetPx

    val origTypeface =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Typeface.create(Typeface.DEFAULT, 500, false)
      } else {
        Typeface.DEFAULT
      }
    originalPaint.apply {
      textSize = metrics.originalFontPx
      color = textArgb
      typeface = origTypeface
      setShadowLayer(shadowBlur, shadowOffset, shadowOffset, shadowArgb)
    }

    val transAlphaRgb =
      Color.argb(
        (0.94f * 255).roundToInt(),
        Color.red(textArgb),
        Color.green(textArgb),
        Color.blue(textArgb),
      )
    translatedPaint.apply {
      textSize = metrics.translatedFontPx
      color = transAlphaRgb
      typeface = Typeface.DEFAULT
      setShadowLayer(shadowBlur, shadowOffset, shadowOffset, shadowArgb)
    }

    val innerMaxTextWidth =
      (metrics.boxWidthPx - metrics.horizontalPaddingPx * 2f).roundToInt().coerceAtLeast(16)

    val originalStrokeLayout =
      if (isBackdropNone && originalLine.isNotEmpty()) {
        strokePaint.apply {
          set(originalPaint)
          style = Paint.Style.STROKE
          strokeJoin = Paint.Join.ROUND
          strokeCap = Paint.Cap.ROUND
          strokeWidth = max(2.2f, metrics.originalFontPx * 0.14f)
          color = Color.argb(235, 0, 0, 0)
          clearShadowLayer()
        }
        buildStaticLayout(originalLine, strokePaint, innerMaxTextWidth)
      } else {
        null
      }

    val originalLayout =
      if (originalLine.isNotEmpty()) {
        val styledOriginal: CharSequence =
          if (activeWordStart in 0 until activeWordEnd && activeWordEnd <= originalLine.length) {
            SpannableStringBuilder(originalLine).apply {
              setSpan(
                BackgroundColorSpan(wordHighlightBgArgb),
                activeWordStart,
                activeWordEnd,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
              )
              setSpan(
                ForegroundColorSpan(wordHighlightFgArgb),
                activeWordStart,
                activeWordEnd,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
              )
              setSpan(
                StyleSpan(Typeface.BOLD),
                activeWordStart,
                activeWordEnd,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
              )
            }
          } else {
            originalLine
          }
        buildStaticLayout(styledOriginal, originalPaint, innerMaxTextWidth)
      } else {
        null
      }

    val translatedStrokeLayout =
      if (isBackdropNone && translatedLine.isNotEmpty()) {
        strokePaint.apply {
          set(translatedPaint)
          style = Paint.Style.STROKE
          strokeJoin = Paint.Join.ROUND
          strokeCap = Paint.Cap.ROUND
          strokeWidth = max(2.0f, metrics.translatedFontPx * 0.14f)
          color = Color.argb(235, 0, 0, 0)
          clearShadowLayer()
        }
        buildStaticLayout(translatedLine, strokePaint, innerMaxTextWidth)
      } else {
        null
      }

    val translatedLayout =
      if (translatedLine.isNotEmpty()) {
        buildStaticLayout(translatedLine, translatedPaint, innerMaxTextWidth)
      } else {
        null
      }

    if (originalLayout == null && translatedLayout == null) return

    val gapPx = if (originalLayout != null && translatedLayout != null) metrics.lineSpacingPx else 0f
    val contentHeight =
      (originalLayout?.height ?: 0).toFloat() + gapPx + (translatedLayout?.height ?: 0).toFloat()
    val boxHeightPx =
      (contentHeight + metrics.verticalPaddingPx * 2f).coerceIn(1f, frame.heightPx)
    val boxPos =
      computeSubtitleBoxPosition(
        frame = frame,
        settings = settings,
        boxWidthPx = metrics.boxWidthPx,
        boxHeightPx = boxHeightPx,
      )

    val maxLineWidth =
      max(
        originalLayout?.let { maxLayoutLineWidth(it) } ?: 0f,
        translatedLayout?.let { maxLayoutLineWidth(it) } ?: 0f,
      )
    val pillWidth =
      (ceil(maxLineWidth) + metrics.horizontalPaddingPx * 2f).coerceIn(1f, metrics.boxWidthPx)
    val boxCenterX = boxPos.leftPx + metrics.boxWidthPx * 0.5f

    pillRect.set(
      boxCenterX - pillWidth * 0.5f,
      boxPos.topPx,
      boxCenterX + pillWidth * 0.5f,
      boxPos.topPx + boxHeightPx,
    )
    when (settings.backdropStyle) {
      FullscreenSubtitleBackdropStyle.DARK_PILL -> {
        pillPaint.color = Color.argb((0.65f * 255).roundToInt(), 0, 0, 0)
        canvas.drawRoundRect(pillRect, metrics.cornerRadiusPx, metrics.cornerRadiusPx, pillPaint)
      }
      FullscreenSubtitleBackdropStyle.HIGH_CONTRAST_BOX -> {
        val boxCorner = metrics.cornerRadiusPx * 0.45f
        pillPaint.color = Color.argb(242, 10, 12, 18)
        canvas.drawRoundRect(pillRect, boxCorner, boxCorner, pillPaint)
        boxBorderPaint.strokeWidth = max(1f, metrics.unitScale)
        canvas.drawRoundRect(pillRect, boxCorner, boxCorner, boxBorderPaint)
      }
      FullscreenSubtitleBackdropStyle.NONE -> Unit
    }

    val textDrawLeft = boxCenterX - innerMaxTextWidth * 0.5f
    var drawY = boxPos.topPx + metrics.verticalPaddingPx
    if (originalLayout != null) {
      canvas.save()
      canvas.translate(textDrawLeft, drawY)
      originalStrokeLayout?.draw(canvas)
      originalLayout.draw(canvas)
      canvas.restore()
      drawY += originalLayout.height + gapPx
    }
    if (translatedLayout != null) {
      canvas.save()
      canvas.translate(textDrawLeft, drawY)
      translatedStrokeLayout?.draw(canvas)
      translatedLayout.draw(canvas)
      canvas.restore()
    }
  }

  private fun buildStaticLayout(
    text: CharSequence,
    paint: TextPaint,
    maxWidthPx: Int,
  ): StaticLayout =
    StaticLayout.Builder.obtain(text, 0, text.length, paint, maxWidthPx)
      .setAlignment(Layout.Alignment.ALIGN_CENTER)
      .setIncludePad(false)
      .setLineSpacing(0f, 1.12f)
      .build()

  private fun maxLayoutLineWidth(layout: StaticLayout): Float {
    var widest = 0f
    for (i in 0 until layout.lineCount) {
      widest = max(widest, layout.getLineWidth(i))
    }
    return widest
  }

  private fun allocateBitmapsLocked() {
    bitmaps[0] = Bitmap.createBitmap(overlayWidth, overlayHeight, Bitmap.Config.ARGB_8888)
    bitmaps[1] = Bitmap.createBitmap(overlayWidth, overlayHeight, Bitmap.Config.ARGB_8888)
  }

  private fun releaseBitmapsLocked() {
    for (i in bitmaps.indices) {
      bitmaps[i]?.let { bmp ->
        if (!bmp.isRecycled) {
          bmp.recycle()
        }
      }
      bitmaps[i] = null
    }
    lastBitmap = null
    lastKey = null
  }

  override fun release() {
    synchronized(lock) {
      isReleased = true
      releaseBitmapsLocked()
      super.release()
    }
  }
}
