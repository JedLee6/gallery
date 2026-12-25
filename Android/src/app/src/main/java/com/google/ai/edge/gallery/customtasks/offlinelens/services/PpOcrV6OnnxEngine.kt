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

package com.google.ai.edge.gallery.customtasks.offlinelens.services

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import com.google.ai.edge.gallery.customtasks.offlinelens.models.LensGeometry
import com.google.ai.edge.gallery.customtasks.offlinelens.models.LensOrientedQuad
import com.google.ai.edge.gallery.customtasks.offlinelens.models.LensTileRegion
import com.google.ai.edge.gallery.customtasks.offlinelens.models.NormalizedRect
import com.google.ai.edge.gallery.customtasks.offlinelens.models.ParsedSpottingOutput
import com.google.ai.edge.gallery.customtasks.offlinelens.models.PpOcrV6ConfigParser
import com.google.ai.edge.gallery.customtasks.offlinelens.models.PpOcrV6DetConfig
import com.google.ai.edge.gallery.customtasks.offlinelens.models.PpOcrV6PostProcessor
import com.google.ai.edge.gallery.customtasks.offlinelens.models.PpOcrV6RecConfig
import com.google.ai.edge.gallery.customtasks.offlinelens.models.SpottedTextBlock
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.TMP_FILE_EXT
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val TAG = "AGPpOcrV6Onnx"
private const val DET_ONNX_FILE = "det.onnx"
private const val DET_YML_FILE = "det.yml"
private const val REC_YML_FILE = "rec.yml"
private const val MIN_RECOGNITION_SCORE = 0.30f
private const val DOWNLOAD_TIMEOUT_MS = 30_000

/** Active ONNX Runtime sessions and parsed configurations held inside [Model.instance]. */
class PpOcrV6ModelInstance(
  val detSession: OrtSession,
  val recSession: OrtSession,
  val detConfig: PpOcrV6DetConfig,
  val recConfig: PpOcrV6RecConfig,
  val detInputName: String,
  val detOutputName: String,
  val recInputName: String,
  val recOutputName: String,
) : AutoCloseable {
  @Volatile var isClosed: Boolean = false
    private set

  override fun close() {
    if (isClosed) return
    isClosed = true
    runCatching { detSession.close() }
    runCatching { recSession.close() }
  }
}

/**
 * Pure ONNX Runtime execution engine for official Android-ready `PP-OCRv6_{tiny,small,medium}`
 * two-stage text detection (`DBNet`) + perspective crop + text recognition (`SVTR CTC`).
 */
object PpOcrV6OnnxEngine {

  private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

  fun initialize(
    context: Context,
    model: Model,
    onDone: (String) -> Unit,
  ) {
    if (model.instance is PpOcrV6ModelInstance) {
      onDone("")
      return
    }
    try {
      val recFile = File(model.getPath(context))
      if (!recFile.isFile) {
        onDone("Missing ONNX recognition model: ${recFile.name}")
        return
      }
      val modelDir = recFile.parentFile
      if (modelDir == null || !modelDir.exists()) {
        onDone("Missing PP-OCRv6 directory for ${model.name}")
        return
      }

      // Ensure companion files (`det.onnx`, `det.yml`, `rec.yml`) exist even if optional checkbox
      // was unchecked earlier during download.
      val missingFileError = ensureCompanionFiles(model, modelDir)
      if (missingFileError != null) {
        onDone(missingFileError)
        return
      }

      val detFile = File(modelDir, DET_ONNX_FILE)
      val detYmlFile = File(modelDir, DET_YML_FILE)
      val recYmlFile = File(modelDir, REC_YML_FILE)

      val detConfig =
        if (detYmlFile.isFile) PpOcrV6ConfigParser.parseDetConfig(detYmlFile.readText())
        else PpOcrV6DetConfig()
      val recConfig =
        if (recYmlFile.isFile) PpOcrV6ConfigParser.parseRecConfig(recYmlFile.readText())
        else {
          onDone("Missing recognition dictionary YAML: ${recYmlFile.name}")
          return
        }

      val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
      val sessionOpts =
        OrtSession.SessionOptions().apply {
          setIntraOpNumThreads(threads)
          setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }

      val detSession =
        sessionOpts.use { opts -> env.createSession(detFile.absolutePath, opts) }
      val recOpts =
        OrtSession.SessionOptions().apply {
          setIntraOpNumThreads(threads)
          setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
      val recSession =
        try {
          recOpts.use { opts -> env.createSession(recFile.absolutePath, opts) }
        } catch (t: Throwable) {
          runCatching { detSession.close() }
          throw t
        }

      val instance =
        PpOcrV6ModelInstance(
          detSession = detSession,
          recSession = recSession,
          detConfig = detConfig,
          recConfig = recConfig,
          detInputName = detSession.inputNames.firstOrNull() ?: "x",
          detOutputName = detSession.outputNames.firstOrNull() ?: "fetch_name_0",
          recInputName = recSession.inputNames.firstOrNull() ?: "x",
          recOutputName = recSession.outputNames.firstOrNull() ?: "fetch_name_0",
        )
      model.instance = instance
      onDone("")
    } catch (e: Exception) {
      Log.w(TAG, "Failed to initialize PP-OCRv6 model '${model.name}'", e)
      model.instance = null
      onDone(e.message?.takeIf { it.isNotBlank() } ?: "Failed to load ${model.name}")
    }
  }

  fun cleanUp(model: Model, onDone: () -> Unit) {
    val current = model.instance
    if (current is AutoCloseable) {
      runCatching { current.close() }
    }
    model.instance = null
    onDone()
  }

  suspend fun detectAndRecognize(
    model: Model,
    tileBitmap: Bitmap,
    tileRegion: LensTileRegion,
    idPrefix: String,
    limitSideLen: Int = 960,
  ): ParsedSpottingOutput {
    val instance =
      model.instance as? PpOcrV6ModelInstance
        ?: throw IllegalStateException("${model.name} is not initialized")

    currentCoroutineContext().ensureActive()

    val (detW, detH) =
      PpOcrV6PostProcessor.computeDetectionResizeDimensions(
        srcWidth = tileBitmap.width,
        srcHeight = tileBitmap.height,
        limitSideLen = limitSideLen,
      )
    val resizedDetBitmap =
      if (tileBitmap.width == detW && tileBitmap.height == detH) {
        tileBitmap
      } else {
        tileBitmap.scale(detW, detH)
      }

    val candidateQuads =
      try {
        runDetectionPass(instance = instance, detBitmap = resizedDetBitmap, width = detW, height = detH)
      } finally {
        if (resizedDetBitmap !== tileBitmap && !resizedDetBitmap.isRecycled) {
          resizedDetBitmap.recycle()
        }
      }

    if (candidateQuads.isEmpty()) {
      return ParsedSpottingOutput(blocks = emptyList(), unlocalizedFallbackText = "")
    }

    val blocks = ArrayList<SpottedTextBlock>(candidateQuads.size)
    candidateQuads.forEachIndexed { idx, tileQuad ->
      currentCoroutineContext().ensureActive()
      val recResult = runRecognitionOnQuad(instance = instance, tileBitmap = tileBitmap, quad = tileQuad)
      val text = recResult.first
      val score = recResult.second
      if (text.isNotEmpty() && score >= MIN_RECOGNITION_SCORE) {
        val mappedPoints =
          tileQuad.points().map { pt ->
            val unrotated =
              LensGeometry.inverseRotateNormalizedPoint(pt, tileRegion.rotationClockwiseDeg)
            com.google.ai.edge.gallery.customtasks.offlinelens.models.NormalizedPoint(
              x = tileRegion.projectX(unrotated.x),
              y = tileRegion.projectY(unrotated.y),
            )
          }
        val box =
          NormalizedRect(
            left = mappedPoints.minOf { it.x }.coerceIn(0f, 1f),
            top = mappedPoints.minOf { it.y }.coerceIn(0f, 1f),
            right = mappedPoints.maxOf { it.x }.coerceIn(0f, 1f),
            bottom = mappedPoints.maxOf { it.y }.coerceIn(0f, 1f),
          )
        if (box.width > 0f && box.height > 0f) {
          blocks.add(
            SpottedTextBlock(
              id = "${idPrefix}_v6_$idx",
              text = text,
              quad = mappedPoints,
              boundingBox = box,
              fromDetailTile = tileRegion.isDetailTile,
            )
          )
        }
      }
    }

    return ParsedSpottingOutput(blocks = blocks, unlocalizedFallbackText = "")
  }

  private fun runDetectionPass(
    instance: PpOcrV6ModelInstance,
    detBitmap: Bitmap,
    width: Int,
    height: Int,
  ): List<LensOrientedQuad> {
    val pixelCount = width * height
    val pixels = IntArray(pixelCount)
    detBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    val inputFloats = FloatArray(3 * pixelCount)
    PpOcrV6PostProcessor.fillDetInputBgrNchw(
      argbPixels = pixels,
      width = width,
      height = height,
      detConfig = instance.detConfig,
      out = inputFloats,
    )

    val shape = longArrayOf(1L, 3L, height.toLong(), width.toLong())
    return OnnxTensor.createTensor(env, FloatBuffer.wrap(inputFloats), shape).use { inputTensor ->
      instance.detSession.run(mapOf(instance.detInputName to inputTensor)).use { result ->
        val outTensor = result.get(0) as OnnxTensor
        val info = outTensor.info as TensorInfo
        val outShape = info.shape
        val outH = outShape.getOrNull(2)?.toInt() ?: height
        val outW = outShape.getOrNull(3)?.toInt() ?: width
        val probMap = FloatArray(outW * outH)
        outTensor.floatBuffer.get(probMap)
        PpOcrV6PostProcessor.extractTextQuadsFromProbabilityMap(
          probMap = probMap,
          mapWidth = outW,
          mapHeight = outH,
          detConfig = instance.detConfig,
        )
      }
    }
  }

  private fun runRecognitionOnQuad(
    instance: PpOcrV6ModelInstance,
    tileBitmap: Bitmap,
    quad: LensOrientedQuad,
  ): Pair<String, Float> {
    val srcW = tileBitmap.width.toFloat().coerceAtLeast(1f)
    val srcH = tileBitmap.height.toFloat().coerceAtLeast(1f)

    val tlX = quad.tl.x * srcW
    val tlY = quad.tl.y * srcH
    val trX = quad.tr.x * srcW
    val trY = quad.tr.y * srcH
    val brX = quad.br.x * srcW
    val brY = quad.br.y * srcH
    val blX = quad.bl.x * srcW
    val blY = quad.bl.y * srcH

    val cropW = maxOf(hypot(trX - tlX, trY - tlY), hypot(brX - blX, brY - blY)).roundToInt().coerceIn(8, 3200)
    val cropH = maxOf(hypot(blX - tlX, blY - tlY), hypot(brX - trX, brY - trY)).roundToInt().coerceIn(8, 1600)

    val warped = createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
    var uprightCrop: Bitmap = warped
    try {
      val srcPts = floatArrayOf(tlX, tlY, trX, trY, brX, brY, blX, blY)
      val dstPts =
        floatArrayOf(0f, 0f, cropW.toFloat(), 0f, cropW.toFloat(), cropH.toFloat(), 0f, cropH.toFloat())
      val matrix = Matrix()
      val mappedOk = matrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)
      if (!mappedOk) return "" to 0f

      val canvas = Canvas(warped)
      canvas.drawColor(Color.WHITE)
      canvas.drawBitmap(tileBitmap, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))

      // Follow PaddleX `CropByPolys`: rotate vertical text crops 90° CCW so recognition runs left-to-right.
      if (cropH.toFloat() / cropW.toFloat().coerceAtLeast(1f) >= 1.5f) {
        val rotMatrix = Matrix().apply { postRotate(-90f) }
        uprightCrop = Bitmap.createBitmap(warped, 0, 0, cropW, cropH, rotMatrix, true)
      }

      val recConfig = instance.recConfig
      val (resizedW, paddedW) =
        PpOcrV6PostProcessor.computeRecognitionDimensions(
          cropWidth = uprightCrop.width,
          cropHeight = uprightCrop.height,
          recHeight = recConfig.recHeight,
          recWidth = recConfig.recWidth,
        )
      val scaledRec =
        if (uprightCrop.width == resizedW && uprightCrop.height == recConfig.recHeight) {
          uprightCrop
        } else {
          uprightCrop.scale(resizedW, recConfig.recHeight)
        }
      try {
        val recPixels = IntArray(resizedW * recConfig.recHeight)
        scaledRec.getPixels(recPixels, 0, resizedW, 0, 0, resizedW, recConfig.recHeight)
        val inputFloats = FloatArray(3 * recConfig.recHeight * paddedW)
        PpOcrV6PostProcessor.fillRecInputBgrNchw(
          argbPixels = recPixels,
          resizedW = resizedW,
          recHeight = recConfig.recHeight,
          paddedW = paddedW,
          out = inputFloats,
        )
        val shape = longArrayOf(1L, 3L, recConfig.recHeight.toLong(), paddedW.toLong())
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(inputFloats), shape).use { tensor ->
          instance.recSession.run(mapOf(instance.recInputName to tensor)).use { result ->
            val outTensor = result.get(0) as OnnxTensor
            val outShape = (outTensor.info as TensorInfo).shape
            val timeSteps = outShape.getOrNull(1)?.toInt() ?: 0
            val vocabSize = outShape.getOrNull(2)?.toInt() ?: recConfig.vocabulary.size
            val probs = FloatArray(timeSteps * vocabSize)
            outTensor.floatBuffer.get(probs)
            PpOcrV6PostProcessor.decodeCtcProbabilities(
              probabilities = probs,
              timeSteps = timeSteps,
              vocabSize = vocabSize,
              vocabulary = recConfig.vocabulary,
            )
          }
        }
      } finally {
        if (scaledRec !== uprightCrop && !scaledRec.isRecycled) {
          scaledRec.recycle()
        }
      }
    } finally {
      if (uprightCrop !== warped && !uprightCrop.isRecycled) {
        uprightCrop.recycle()
      }
      if (!warped.isRecycled) {
        warped.recycle()
      }
    }
  }

  private fun ensureCompanionFiles(model: Model, modelDir: File): String? {
    val extraFiles = model.downloadInfo.extraDataFiles
    for (extra in extraFiles) {
      val target = File(modelDir, extra.downloadFileName)
      if (target.isFile && target.length() > 0L) continue
      if (extra.url.isBlank()) {
        return "Missing companion file: ${extra.downloadFileName}"
      }
      val tmpFile = File(modelDir, "${extra.downloadFileName}.$TMP_FILE_EXT")
      try {
        val conn =
          (URL(extra.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = DOWNLOAD_TIMEOUT_MS
            readTimeout = DOWNLOAD_TIMEOUT_MS
            instanceFollowRedirects = true
            model.downloadInfo.accessToken?.takeIf { it.isNotBlank() }?.let { token ->
              if (extra.url.startsWith("https://huggingface.co/")) {
                setRequestProperty("Authorization", "Bearer $token")
              }
            }
          }
        conn.connect()
        if (conn.responseCode !in 200..299) {
          return "Failed to fetch ${extra.downloadFileName} (HTTP ${conn.responseCode})"
        }
        conn.inputStream.use { input ->
          FileOutputStream(tmpFile).use { output -> input.copyTo(output) }
        }
        if (target.exists()) target.delete()
        if (!tmpFile.renameTo(target)) {
          return "Failed to save ${extra.downloadFileName}"
        }
      } catch (e: Exception) {
        runCatching { tmpFile.delete() }
        return "Missing ${extra.downloadFileName}: ${e.message ?: "download failed"}"
      }
    }
    val required = listOf(DET_ONNX_FILE, DET_YML_FILE, REC_YML_FILE)
    val missing = required.firstOrNull { !File(modelDir, it).isFile }
    return if (missing != null) "Missing PP-OCRv6 file: $missing" else null
  }
}
