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

package com.google.ai.edge.gallery.customtasks.offlinelens.viewmodels

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.common.decodeSampledBitmapFromUri
import com.google.ai.edge.gallery.common.openSafeInputStream
import com.google.ai.edge.gallery.common.rotateBitmap
import com.google.ai.edge.gallery.customtasks.livechat.services.LiveChatPcmAudioPlayer
import com.google.ai.edge.gallery.customtasks.livechat.services.resolveSegmentLanguageAndVoice
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.offlinelens.models.LensSpatialMerger
import com.google.ai.edge.gallery.customtasks.offlinelens.models.LensTextSelection
import com.google.ai.edge.gallery.customtasks.offlinelens.models.LensTileRegion
import com.google.ai.edge.gallery.customtasks.offlinelens.models.NormalizedRect
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensHistoryRecord
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensImageExporter
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensImageTiler
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensInpaintHelper
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensOrientationMode
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensScanMode
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensSelectionHelper
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensTextFormatter
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensUiState
import com.google.ai.edge.gallery.customtasks.offlinelens.models.PaddleOcrSpottingParser
import com.google.ai.edge.gallery.customtasks.offlinelens.models.ParsedSpottingOutput
import com.google.ai.edge.gallery.customtasks.offlinelens.models.SpottedTextBlock
import com.google.ai.edge.gallery.customtasks.offlinelens.models.isPpOcrV6OnnxModel
import com.google.ai.edge.gallery.customtasks.offlinelens.services.OfflineLensHistoryMediaStore
import com.google.ai.edge.gallery.customtasks.offlinelens.services.PpOcrV6OnnxEngine
import com.google.ai.edge.gallery.data.ChatSessionRepository
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.ALL_SUPPORTED_LANGUAGES
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toIsoLanguageCode
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.services.collectDirectPlayback
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.SpeechEngineError
import com.google.ai.edge.gallery.data.SpeechEngineErrorCause
import com.google.ai.edge.gallery.data.SpeechEngineKind
import com.google.ai.edge.gallery.data.supplementary.SpeechSelectionUseCase
import com.google.ai.edge.gallery.di.DefaultDispatcher
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.runtime.aicore.EXTRA_CONTEXT_EPHEMERAL_INFERENCE
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.gallery.runtime.voxnexus.VoxNexusTranslationContext
import com.google.ai.edge.gallery.runtime.voxnexus.isVoxNexusMtModel
import com.google.ai.edge.gallery.services.tts.DEFAULT_TTS_LANGUAGE_CODE
import com.google.ai.edge.gallery.services.tts.TtsConfig
import com.google.ai.edge.gallery.services.tts.TtsModelIdentifier
import com.google.ai.edge.gallery.services.tts.TtsOutput
import com.google.ai.edge.gallery.services.tts.TtsQueueMode
import com.google.ai.edge.gallery.services.tts.TtsService
import com.google.ai.edge.gallery.services.tts.TtsServiceProvider
import com.google.ai.edge.gallery.services.tts.TtsSettingsRepository
import com.google.ai.edge.gallery.services.tts.TtsTextNormalizer
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.languageid.LanguageIdentifier
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.sync.Mutex
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "AGOfflineLensVM"
private const val MAX_IMAGE_DECODE_DIM = 2048
private const val MODEL_INIT_TIMEOUT_MS = 45_000L
private const val LANG_ID_TIMEOUT_MS = 600L
private const val OVERLAY_TRANSLATE_CHUNK_SIZE = 12
private const val MAX_OVERLAY_BLOCKS_TO_TRANSLATE = 24

/**
 * Coordinates Offline Lens pure `PaddleOCR-VL-1.6` (`Spotting:`) inference across camera/gallery
 * photos, interactive polygon highlighting, language-detected TTS playback ("Listen"), and local
 * on-device LLM translation + overlay rendering.
 */
@HiltViewModel
class OfflineLensViewModel
@Inject
constructor(
  @param:ApplicationContext internal val context: Context,
  private val ttsServiceProvider: TtsServiceProvider,
  private val ttsSettingsRepository: TtsSettingsRepository,
  private val speechSelectionUseCase: SpeechSelectionUseCase,
  private val pcmAudioPlayer: LiveChatPcmAudioPlayer,
  internal val chatSessionRepository: ChatSessionRepository,
  internal val historyMediaStore: OfflineLensHistoryMediaStore,
  @param:DefaultDispatcher private val inferenceDispatcher: CoroutineDispatcher,
  @param:IoDispatcher internal val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

  internal val _uiState = MutableStateFlow(OfflineLensUiState())
  val uiState: StateFlow<OfflineLensUiState> = _uiState.asStateFlow()

  internal val _currentBitmap = MutableStateFlow<Bitmap?>(null)
  val currentBitmap: StateFlow<Bitmap?> = _currentBitmap.asStateFlow()

  private val languageIdentifierLazy: Lazy<LanguageIdentifier> = lazy {
    LanguageIdentification.getClient(
      LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.45f).build()
    )
  }

  private var onInitializeModelFn: (Model) -> Unit = {}
  private var onCleanupModelFn: (Model) -> Unit = {}
  private var onRunningStateChangedCallback: (Boolean) -> Unit = {}

  private var scanJob: Job? = null
  private var speakJob: Job? = null
  private var translateJob: Job? = null
  private var askAiJob: Job? = null
  private var imageLoadJob: Job? = null
  internal var historyObserverJob: Job? = null

  internal var currentScanId: String = UUID.randomUUID().toString()
  internal var currentScanTimestampMs: Long = 0L
  internal var currentImageFilePath: String? = null
  internal val translatedParagraphsById = linkedMapOf<String, String>()
  internal val deletedScanIds = mutableSetOf<String>()
  internal val scanSaveMutex = Mutex()
  private var currentViewportNormRect: NormalizedRect? = null

  private var lastListenText: String = ""
  private var lastListenBlockId: String? = null
  private var lastPreparedTtsKey: String? = null
  private var activeTtsService: TtsService? = null

  init {
    observeHistoryRecords()
  }

  fun setRunningStateCallback(callback: (Boolean) -> Unit) {
    onRunningStateChangedCallback = callback
  }

  fun registerHostContext(
    ocrModel: Model,
    isOcrReady: Boolean,
    availableTranslatorModels: List<Model>,
    availableAiModels: List<Model> = emptyList(),
    onInitializeModel: (Model) -> Unit,
    onCleanupModel: (Model) -> Unit,
  ) {
    onInitializeModelFn = onInitializeModel
    onCleanupModelFn = onCleanupModel
    _uiState.update { current ->
      val retainedTranslator =
        current.selectedTranslatorModel?.let { chosen ->
          availableTranslatorModels.firstOrNull { it.name == chosen.name }
        } ?: availableTranslatorModels.firstOrNull()
      val retainedAi =
        current.selectedAiModel?.let { chosen ->
          availableAiModels.firstOrNull { it.name == chosen.name }
        } ?: availableAiModels.firstOrNull()
      current.copy(
        ocrModel = ocrModel,
        isOcrModelReady = isOcrReady || ocrModel.instance != null,
        availableTranslatorModels = availableTranslatorModels,
        selectedTranslatorModel = retainedTranslator,
        availableAiModels = availableAiModels,
        selectedAiModel = retainedAi,
      )
    }
  }

  fun syncTranslatorModelStatus() {
    val state = _uiState.value
    val txInit = state.selectedTranslatorModel?.initStatusFlow?.value
    val aiInit = state.selectedAiModel?.initStatusFlow?.value
    _uiState.update {
      it.copy(
        isTranslatorInitializing = txInit is Model.InitializationStatus.Initializing,
        isAiModelInitializing = aiInit is Model.InitializationStatus.Initializing,
      )
    }
  }

  fun onViewportChanged(viewportNormRect: NormalizedRect) {
    currentViewportNormRect = viewportNormRect
  }

  fun returnToCameraViewfinder() {
    stopSpeaking()
    stopScan()
    translateJob?.cancel()
    _uiState.update {
      it.copy(
        isCameraMode = true,
        isScanning = false,
        isTranslating = false,
        showTranslatedOverlay = false,
        errorMessage = null,
      )
    }
  }

  fun toggleCameraFacing() {
    _uiState.update { it.copy(useFrontCamera = !it.useFrontCamera) }
  }

  private fun resetScanSessionState(rotateOnly: Boolean) {
    if (!rotateOnly) {
      currentScanId = UUID.randomUUID().toString()
      currentScanTimestampMs = System.currentTimeMillis()
    }
    currentImageFilePath = null
    translatedParagraphsById.clear()
    currentViewportNormRect = null
  }

  fun onCapturedPhoto(bitmap: Bitmap) {
    if (bitmap.isRecycled) return
    val immutableCopy =
      bitmap.copy(bitmap.config ?: Bitmap.Config.ARGB_8888, false) ?: return
    stopAllWork()
    resetScanSessionState(rotateOnly = false)
    _currentBitmap.value = immutableCopy
    _uiState.update {
      it.copy(
        isCameraMode = false,
        isLoadingImage = false,
        spottedBlocks = emptyList(),
        overlayParagraphs = emptyList(),
        translatedParagraphsCount = 0,
        totalParagraphsCount = 0,
        rawFallbackText = "",
        selection = null,
        translatedText = "",
        showTranslatedOverlay = false,
        aiPromptText = "",
        aiAnswerText = "",
        isRegionToolActive = false,
        activeRegionNorm = null,
        regionCropPreviewBitmap = null,
        scanDurationMs = null,
        errorMessage = null,
      )
    }
    scanCurrentBitmap()
  }

  fun loadGalleryUri(uri: Uri) {
    stopAllWork()
    imageLoadJob?.cancel()
    resetScanSessionState(rotateOnly = false)
    _uiState.update {
      it.copy(
        isCameraMode = false,
        isLoadingImage = true,
        spottedBlocks = emptyList(),
        overlayParagraphs = emptyList(),
        translatedParagraphsCount = 0,
        totalParagraphsCount = 0,
        rawFallbackText = "",
        selection = null,
        translatedText = "",
        showTranslatedOverlay = false,
        aiPromptText = "",
        aiAnswerText = "",
        isRegionToolActive = false,
        activeRegionNorm = null,
        regionCropPreviewBitmap = null,
        scanDurationMs = null,
        errorMessage = null,
      )
    }
    imageLoadJob =
      viewModelScope.launch {
        val loaded =
          withContext(ioDispatcher) {
            runCatching { decodeOrientedBitmapFromUri(uri) }.getOrNull()
          }
        if (loaded == null) {
          _uiState.update {
            it.copy(
              isLoadingImage = false,
              isCameraMode = _currentBitmap.value == null,
              errorMessage = context.getString(R.string.offline_lens_no_text_found),
            )
          }
          return@launch
        }
        _currentBitmap.value = loaded
        _uiState.update { it.copy(isLoadingImage = false) }
        scanCurrentBitmap()
      }
  }

  private fun decodeOrientedBitmapFromUri(uri: Uri): Bitmap? {
    val orientation =
      openSafeInputStream(context, uri)?.use { stream ->
        runCatching {
          ExifInterface(stream)
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
      } ?: ExifInterface.ORIENTATION_NORMAL
    val sampled =
      decodeSampledBitmapFromUri(
        context = context,
        uri = uri,
        reqWidth = MAX_IMAGE_DECODE_DIM,
        reqHeight = MAX_IMAGE_DECODE_DIM,
      ) ?: return null
    val rotated = rotateBitmap(sampled, orientation)
    if (rotated !== sampled && !sampled.isRecycled) {
      sampled.recycle()
    }
    return rotated
  }

  fun setScanMode(mode: OfflineLensScanMode) {
    if (_uiState.value.scanMode == mode) return
    _uiState.update { it.copy(scanMode = mode) }
    if (!_uiState.value.isCameraMode && _currentBitmap.value != null) {
      scanCurrentBitmap()
    }
  }

  fun setOrientationMode(mode: OfflineLensOrientationMode) {
    if (_uiState.value.orientationMode == mode) return
    _uiState.update { it.copy(orientationMode = mode) }
    if (!_uiState.value.isCameraMode && _currentBitmap.value != null) {
      scanCurrentBitmap()
    }
  }

  fun rotateCurrentPhoto90() {
    val src = _currentBitmap.value ?: return
    stopAllWork()
    resetScanSessionState(rotateOnly = true)
    val matrix = Matrix().apply { postRotate(90f) }
    val rotated =
      runCatching { Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true) }
        .getOrNull() ?: return
    _currentBitmap.value = rotated
    _uiState.update {
      it.copy(
        isCameraMode = false,
        spottedBlocks = emptyList(),
        overlayParagraphs = emptyList(),
        translatedParagraphsCount = 0,
        totalParagraphsCount = 0,
        rawFallbackText = "",
        selection = null,
        translatedText = "",
        showTranslatedOverlay = false,
        activeRegionNorm = null,
        regionCropPreviewBitmap = null,
        scanDurationMs = null,
        errorMessage = null,
      )
    }
    scanCurrentBitmap()
  }

  fun scanCurrentBitmap() {
    val sourceBitmap = _currentBitmap.value ?: return
    val ocrModel = _uiState.value.ocrModel ?: return
    stopScan()
    translateJob?.cancel()

    scanJob =
      viewModelScope.launch {
        val ready = ensureModelInitialized(ocrModel)
        if (!ready) {
          val initErr =
            (ocrModel.initStatusFlow.value as? Model.InitializationStatus.Failed)
              ?.error
              ?.message
              ?.takeIf { it.isNotBlank() }
          _uiState.update {
            it.copy(
              isScanning = false,
              errorMessage =
                initErr ?: context.getString(R.string.offline_lens_preparing_ocr_named, ocrModel.name),
            )
          }
          updateHostBusyState()
          return@launch
        }
        _uiState.update { it.copy(isOcrModelReady = true) }

        val isOnnx = isPpOcrV6OnnxModel(ocrModel)
        val scanMode = _uiState.value.scanMode
        val aspectRatio = sourceBitmap.width.toFloat() / sourceBitmap.height.coerceAtLeast(1).toFloat()
        val orientationMode = _uiState.value.orientationMode
        val tiles =
          if (isOnnx) {
            OfflineLensImageTiler.planOnnxTiles(
              imageWidth = sourceBitmap.width,
              imageHeight = sourceBitmap.height,
              scanMode = scanMode,
              orientationMode = orientationMode,
            )
          } else {
            OfflineLensImageTiler.planTiles(
              imageWidth = sourceBitmap.width,
              imageHeight = sourceBitmap.height,
              scanMode = scanMode,
              orientationMode = orientationMode,
            )
          }
        val startedMs = SystemClock.elapsedRealtime()
        _uiState.update {
          it.copy(
            isScanning = true,
            scanProgressCurrent = 0,
            scanProgressTotal = tiles.size,
            spottedBlocks = emptyList(),
            rawFallbackText = "",
            selection = null,
            translatedText = "",
            showTranslatedOverlay = false,
            scanDurationMs = null,
            errorMessage = null,
          )
        }
        updateHostBusyState()

        val allDetections = mutableListOf<SpottedTextBlock>()
        val fallbackParts = mutableListOf<String>()
        var lastError: String? = null

        try {
          for ((index, tile) in tiles.withIndex()) {
            currentCoroutineContext().ensureActive()
            _uiState.update { it.copy(scanProgressCurrent = index + 1) }

            val parsed =
              inferSingleTile(
                ocrModel = ocrModel,
                isOnnx = isOnnx,
                scanMode = scanMode,
                sourceBitmap = sourceBitmap,
                tile = tile,
                idPrefix = "t$index",
              )
            if (parsed.blocks.isNotEmpty()) {
              allDetections.addAll(parsed.blocks)
              val merged =
                PaddleOcrSpottingParser.mergeTileDetections(
                  allDetections,
                  aspectRatio = aspectRatio,
                )
              _uiState.update { it.copy(spottedBlocks = merged) }
            } else if (parsed.unlocalizedFallbackText.isNotBlank()) {
              fallbackParts.add(parsed.unlocalizedFallbackText)
            }
          }

          // Automatic rotated fallback (90° -> 270° -> 180°) when upright orientation finds no text.
          if (
            orientationMode == OfflineLensOrientationMode.AUTO &&
              allDetections.isEmpty() &&
              fallbackParts.isEmpty()
          ) {
            val fallbackTiles = OfflineLensImageTiler.planRotationFallbackTiles()
            _uiState.update { it.copy(scanProgressTotal = tiles.size + fallbackTiles.size) }
            for ((rotIdx, tile) in fallbackTiles.withIndex()) {
              currentCoroutineContext().ensureActive()
              _uiState.update { it.copy(scanProgressCurrent = tiles.size + rotIdx + 1) }

              val parsed =
                inferSingleTile(
                  ocrModel = ocrModel,
                  isOnnx = isOnnx,
                  scanMode = scanMode,
                  sourceBitmap = sourceBitmap,
                  tile = tile,
                  idPrefix = "rot${tile.rotationClockwiseDeg}",
                )
              if (parsed.blocks.isNotEmpty()) {
                allDetections.addAll(parsed.blocks)
                val merged =
                  PaddleOcrSpottingParser.mergeTileDetections(
                    allDetections,
                    aspectRatio = aspectRatio,
                  )
                _uiState.update { it.copy(spottedBlocks = merged) }
                break
              } else if (parsed.unlocalizedFallbackText.isNotBlank()) {
                fallbackParts.add(parsed.unlocalizedFallbackText)
              }
            }
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Offline Lens scan failed (${ocrModel.name})", e)
          lastError = e.message?.takeIf { it.isNotBlank() }
        } finally {
          val elapsedMs = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
          val finalBlocks =
            PaddleOcrSpottingParser.mergeTileDetections(allDetections, aspectRatio = aspectRatio)
          val finalFallback =
            if (finalBlocks.isEmpty()) fallbackParts.joinToString("\n").trim() else ""
          val totalParaCount = finalBlocks.map { it.paragraphId }.toSet().size
          translatedParagraphsById.clear()
          _uiState.update { current ->
            current.copy(
              isScanning = false,
              spottedBlocks = finalBlocks,
              overlayParagraphs = emptyList(),
              translatedParagraphsCount = 0,
              totalParagraphsCount = totalParaCount,
              rawFallbackText = finalFallback,
              scanDurationMs = elapsedMs,
              errorMessage =
                lastError
                  ?: if (finalBlocks.isEmpty() && finalFallback.isEmpty()) {
                    context.getString(R.string.offline_lens_no_text_found)
                  } else {
                    current.errorMessage
                  },
            )
          }
          updateHostBusyState()
          if (finalBlocks.isNotEmpty() || finalFallback.isNotEmpty()) {
            viewModelScope.launch { autoSaveCurrentScan() }
          }
        }
      }
  }

  private suspend fun inferSingleTile(
    ocrModel: Model,
    isOnnx: Boolean,
    scanMode: OfflineLensScanMode,
    sourceBitmap: Bitmap,
    tile: LensTileRegion,
    idPrefix: String,
  ): ParsedSpottingOutput {
    val maxTileDim = if (isOnnx) 1600 else 784
    val tileBitmap =
      withContext(ioDispatcher) {
        OfflineLensImageTiler.cropTileBitmap(
          source = sourceBitmap,
          tile = tile,
          maxOutputDimension = maxTileDim,
        )
      }
    return try {
      if (isOnnx) {
        val limitSideLen = if (scanMode == OfflineLensScanMode.AUTO_TILED) 960 else 640
        withContext(inferenceDispatcher) {
          PpOcrV6OnnxEngine.detectAndRecognize(
            model = ocrModel,
            tileBitmap = tileBitmap,
            tileRegion = tile,
            idPrefix = idPrefix,
            limitSideLen = limitSideLen,
          )
        }
      } else {
        val rawOutput = runSingleSpottingInference(model = ocrModel, image = tileBitmap)
        PaddleOcrSpottingParser.parse(rawOutput = rawOutput, tileRegion = tile, idPrefix = idPrefix)
      }
    } finally {
      if (tileBitmap !== sourceBitmap && !tileBitmap.isRecycled) {
        tileBitmap.recycle()
      }
    }
  }

  private suspend fun runSingleSpottingInference(model: Model, image: Bitmap): String =
    withContext(inferenceDispatcher) {
      currentCoroutineContext().ensureActive()
      val completion = CompletableDeferred<String>()
      val rawBuilder = StringBuilder()

      model.runtimeHelper.runInference(
        model = model,
        input = "Spotting:",
        images = listOf(image),
        extraContext = mapOf(EXTRA_CONTEXT_EPHEMERAL_INFERENCE to "true"),
        resultListener = { partialResult, done, _ ->
          if (partialResult.isNotEmpty()) {
            rawBuilder.append(partialResult)
          }
          if (done && !completion.isCompleted) {
            completion.complete(rawBuilder.toString())
          }
        },
        cleanUpListener = {
          if (!completion.isCompleted) {
            completion.complete(rawBuilder.toString())
          }
        },
        onError = { msg ->
          if (!completion.isCompleted) {
            completion.completeExceptionally(IllegalStateException(msg.ifBlank { "OCR error" }))
          }
        },
        coroutineScope = this,
      )

      try {
        completion.await()
      } catch (e: CancellationException) {
        runCatching { model.runtimeHelper.stopResponse(model) }
        throw e
      }
    }

  fun stopScan() {
    scanJob?.cancel()
    scanJob = null
    _uiState.value.ocrModel?.let { model ->
      if (model.instance != null) {
        runCatching { model.runtimeHelper.stopResponse(model) }
      }
    }
    _uiState.update { it.copy(isScanning = false) }
    updateHostBusyState()
  }

  fun onTapPoint(nx: Float, ny: Float, aspectRatio: Float) {
    _uiState.update { current ->
      current.copy(
        selection =
          OfflineLensSelectionHelper.selectWordAtPoint(
            lines = current.spottedBlocks,
            px = nx,
            py = ny,
            aspectRatio = aspectRatio,
          )
      )
    }
  }

  fun onDoubleTapPoint(nx: Float, ny: Float, aspectRatio: Float) {
    _uiState.update { current ->
      current.copy(
        selection =
          OfflineLensSelectionHelper.selectParagraphAtPoint(
            lines = current.spottedBlocks,
            px = nx,
            py = ny,
            aspectRatio = aspectRatio,
          )
      )
    }
  }

  fun updateSelection(selection: LensTextSelection?) {
    _uiState.update { current -> current.copy(selection = selection) }
  }

  fun selectAllText() {
    _uiState.update { current ->
      current.copy(selection = OfflineLensSelectionHelper.selectAll(current.spottedBlocks))
    }
  }

  fun clearSelection() {
    _uiState.update { it.copy(selection = null) }
  }

  fun toggleResultSheetExpanded() {
    _uiState.update { it.copy(isResultSheetExpanded = !it.isResultSheetExpanded) }
  }

  fun toggleListenSelected(overrideText: String? = null, blockId: String? = null) {
    if (_uiState.value.isSpeaking) {
      stopSpeaking()
      return
    }
    val text = (overrideText ?: _uiState.value.activeTextForActions).trim()
    if (text.isEmpty() || !TtsTextNormalizer.hasSpeakableContent(text)) return

    lastListenText = text
    lastListenBlockId = blockId
    speakJob?.cancel()
    speakJob =
      viewModelScope.launch {
        _uiState.update {
          it.copy(
            isSpeaking = true,
            speakingBlockId = blockId,
            ttsReadiness = SpeechEngineReadiness.WARMING,
            speechEngineError = null,
          )
        }
        try {
          val detectedTag = identifyLanguageTag(text)
          val selectedId = ttsSettingsRepository.selectedTtsModelID.value
          val initialConfig = buildTtsConfig(modelId = selectedId, detectedLanguageTag = detectedTag)
          val (service, config) = resolvePreparedTtsService(initialConfig)
          activeTtsService = service
          _uiState.update { it.copy(ttsReadiness = SpeechEngineReadiness.READY) }

          val normalizedSpeech = TtsTextNormalizer.cleanMarkdownForSpeech(text)
          val output = service.synthesize(normalizedSpeech, config)
          when (output) {
            is TtsOutput.AudioStream -> {
              withContext(ioDispatcher) {
                val played = pcmAudioPlayer.playStream(pcmFlow = output.flow)
                if (played) {
                  pcmAudioPlayer.finishStream()
                }
              }
            }
            is TtsOutput.DirectPlayback -> {
              collectDirectPlayback(output = output, onStarted = {})
            }
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Offline Lens Listen TTS playback failed", e)
          _uiState.update {
            it.copy(
              ttsReadiness = SpeechEngineReadiness.ERROR,
              speechEngineError =
                SpeechEngineError(
                  kind = SpeechEngineKind.VOICE,
                  cause = SpeechEngineErrorCause.OTHER,
                ),
            )
          }
        } finally {
          withContext(NonCancellable + ioDispatcher) {
            runCatching { pcmAudioPlayer.release() }
          }
          activeTtsService = null
          _uiState.update { it.copy(isSpeaking = false, speakingBlockId = null) }
        }
      }
  }

  private fun buildTtsConfig(modelId: String, detectedLanguageTag: String?): TtsConfig {
    val isSystem = TtsModelIdentifier.isSystemEngine(modelId)
    val savedVoice =
      ttsSettingsRepository.selectedTtsVoice.value.takeIf {
        it.isNotBlank() && it != TtsSettingsRepository.DEFAULT_SYSTEM_VOICE
      }
    val savedLang = ttsSettingsRepository.selectedLanguageCode.value.trim()
    val service = ttsServiceProvider.serviceOrNull(forModelId = modelId)
    val supportedTags =
      speechSelectionUseCase.ttsModelFor(modelId)?.let { speechSelectionUseCase.supportedLanguageCodes(it) }
        ?: service?.availableModels?.find { it.modelId == modelId }?.supportedLanguages.orEmpty()
    val defaultLang =
      savedLang.ifBlank {
        Locale.getDefault().toLanguageTag().ifBlank { DEFAULT_TTS_LANGUAGE_CODE }
      }
    val (resolvedLang, resolvedVoice) =
      resolveSegmentLanguageAndVoice(
        requestedLanguageCode = detectedLanguageTag,
        defaultLanguageCode = defaultLang,
        defaultVoiceId = savedVoice,
        isSystemEngine = isSystem,
        supportedLanguages = supportedTags,
      )
    return TtsConfig(
      modelId = modelId,
      languageCode = resolvedLang,
      voiceId = resolvedVoice,
      queueMode = TtsQueueMode.FLUSH,
      useVoiceCommunication = false,
    )
  }

  private suspend fun resolvePreparedTtsService(initialConfig: TtsConfig): Pair<TtsService, TtsConfig> {
    val primaryId = initialConfig.modelId.orEmpty()
    val primaryService = ttsServiceProvider.serviceOrNull(forModelId = primaryId)
    val primarySupported =
      speechSelectionUseCase.ttsModelFor(primaryId)?.let {
        speechSelectionUseCase.supportedLanguageCodes(it)
      } ?: primaryService?.availableModels?.find { it.modelId == primaryId }?.supportedLanguages.orEmpty()

    val canServeLanguage =
      TtsModelIdentifier.isSystemEngine(primaryId) ||
        primarySupported.isEmpty() ||
        primarySupported.any {
          it.equals(initialConfig.languageCode, ignoreCase = true) ||
            it.substringBefore('-').equals(initialConfig.languageCode?.substringBefore('-'), ignoreCase = true)
        }

    val chosenService: TtsService
    val chosenConfig: TtsConfig
    if (primaryService != null && canServeLanguage) {
      chosenService = primaryService
      chosenConfig = initialConfig
    } else {
      val fallbackService =
        ttsServiceProvider.serviceOrNull(forModelId = TtsModelIdentifier.ANDROID_NATIVE)
          ?: primaryService
          ?: ttsServiceProvider.service(forConfig = initialConfig)
      chosenService = fallbackService
      chosenConfig =
        initialConfig.copy(
          modelId = TtsModelIdentifier.ANDROID_NATIVE,
          voiceId = null,
        )
    }

    val key = "${chosenConfig.modelId}_${chosenConfig.languageCode}_${chosenConfig.voiceId}"
    if (lastPreparedTtsKey != key || !chosenService.isModelLoaded(chosenConfig.modelId)) {
      ttsServiceProvider.prepareService(chosenConfig)
      lastPreparedTtsKey = key
    }
    return chosenService to chosenConfig
  }

  private suspend fun identifyLanguageTag(text: String): String? {
    val sample = text.trim().take(260)
    if (sample.isEmpty()) return null
    val raw =
      withTimeoutOrNull(LANG_ID_TIMEOUT_MS) {
        suspendCancellableCoroutine<String?> { cont ->
          languageIdentifierLazy.value
            .identifyLanguage(sample)
            .addOnSuccessListener { tag ->
              if (cont.isActive) {
                cont.resume(tag.takeUnless { it == "und" || it.isBlank() })
              }
            }
            .addOnFailureListener {
              if (cont.isActive) cont.resume(null)
            }
        }
      } ?: return null
    return normalizeBcp47Tag(raw)
  }

  private fun normalizeBcp47Tag(rawTag: String): String =
    when (rawTag.lowercase(Locale.ROOT).substringBefore('-')) {
      "zh" -> "zh-CN"
      "en" -> "en-US"
      "de" -> "de-DE"
      "fr" -> "fr-FR"
      "es" -> "es-ES"
      "it" -> "it-IT"
      "pt" -> "pt-BR"
      "ja" -> "ja-JP"
      "ko" -> "ko-KR"
      "ru" -> "ru-RU"
      "ar" -> "ar-SA"
      "hi" -> "hi-IN"
      else -> rawTag
    }

  fun retryListenLastText() {
    if (lastListenText.isNotBlank()) {
      toggleListenSelected(overrideText = lastListenText, blockId = lastListenBlockId)
    }
  }

  fun dismissSpeechEngineError() {
    _uiState.update { it.copy(speechEngineError = null) }
  }

  fun stopSpeaking() {
    speakJob?.cancel()
    speakJob = null
    pcmAudioPlayer.requestStopAndFlushImmediately()
    runCatching { activeTtsService?.stop() }
    runCatching { ttsServiceProvider.stopAll() }
    activeTtsService = null
    _uiState.update { it.copy(isSpeaking = false, speakingBlockId = null) }
  }

  fun setTargetLanguage(language: Language) {
    val changed = _uiState.value.targetLanguage != language
    if (changed) {
      translatedParagraphsById.clear()
    }
    _uiState.update {
      it.copy(
        targetLanguage = language,
        overlayParagraphs = if (changed) emptyList() else it.overlayParagraphs,
        translatedParagraphsCount = if (changed) 0 else it.translatedParagraphsCount,
      )
    }
    if (_uiState.value.translatedText.isNotBlank() || _uiState.value.showTranslatedOverlay) {
      translateSelectionAndOverlay(enableOverlayAfter = _uiState.value.showTranslatedOverlay)
    }
  }

  fun selectTranslatorModel(model: Model) {
    _uiState.update { it.copy(selectedTranslatorModel = model, errorMessage = null) }
  }

  fun selectAiModel(model: Model) {
    _uiState.update { it.copy(selectedAiModel = model, errorMessage = null) }
  }

  fun setRegionToolActive(enabled: Boolean) {
    _uiState.update {
      it.copy(
        isRegionToolActive = enabled,
        selection = if (enabled) null else it.selection,
      )
    }
  }

  fun setActiveRegion(regionNorm: NormalizedRect?) {
    val clean =
      regionNorm?.let { r ->
        NormalizedRect(
          left = r.left.coerceIn(0f, 0.96f),
          top = r.top.coerceIn(0f, 0.96f),
          right = r.right.coerceIn((r.left + 0.04f).coerceAtMost(1f), 1f),
          bottom = r.bottom.coerceIn((r.top + 0.04f).coerceAtMost(1f), 1f),
        )
      }
    _uiState.update {
      it.copy(
        activeRegionNorm = clean,
        selection = null,
        regionCropPreviewBitmap = if (clean == null) null else it.regionCropPreviewBitmap,
      )
    }
    if (clean == null) return
    val src = _currentBitmap.value ?: return
    viewModelScope.launch {
      val thumb =
        withContext(ioDispatcher) {
          OfflineLensInpaintHelper.cropRegionToBitmap(src, clean, maxLongestDim = 360)
        }
      _uiState.update { cur ->
        if (cur.activeRegionNorm == clean) cur.copy(regionCropPreviewBitmap = thumb) else cur
      }
    }
  }

  fun clearActiveRegion() {
    _uiState.update {
      it.copy(
        isRegionToolActive = false,
        activeRegionNorm = null,
        regionCropPreviewBitmap = null,
      )
    }
  }

  /** Runs focused high-res tiled OCR ONLY on [activeRegionNorm] and merges crisp results back. */
  fun scanActiveRegionWithDetailedTiles() {
    val region = _uiState.value.activeRegionNorm ?: return
    val sourceBitmap = _currentBitmap.value ?: return
    val ocrModel = _uiState.value.ocrModel ?: return
    stopScan()
    translateJob?.cancel()

    scanJob =
      viewModelScope.launch {
        val ready = ensureModelInitialized(ocrModel)
        if (!ready) {
          _uiState.update {
            it.copy(
              isScanning = false,
              errorMessage =
                context.getString(R.string.offline_lens_preparing_ocr_named, ocrModel.name),
            )
          }
          updateHostBusyState()
          return@launch
        }

        val regionBitmap =
          withContext(ioDispatcher) {
            OfflineLensInpaintHelper.cropRegionToBitmap(
              sourceBitmap,
              region,
              maxLongestDim = 1600,
            )
          } ?: return@launch

        val isOnnx = isPpOcrV6OnnxModel(ocrModel)
        val orientationMode = _uiState.value.orientationMode
        val tiles =
          if (isOnnx) {
            OfflineLensImageTiler.planOnnxTiles(
              imageWidth = regionBitmap.width,
              imageHeight = regionBitmap.height,
              scanMode = OfflineLensScanMode.AUTO_TILED,
              orientationMode = orientationMode,
            )
          } else {
            OfflineLensImageTiler.planTiles(
              imageWidth = regionBitmap.width,
              imageHeight = regionBitmap.height,
              scanMode = OfflineLensScanMode.AUTO_TILED,
              orientationMode = orientationMode,
            )
          }

        val startedMs = SystemClock.elapsedRealtime()
        _uiState.update {
          it.copy(
            isScanning = true,
            isRegionToolActive = false,
            scanProgressCurrent = 0,
            scanProgressTotal = tiles.size,
            errorMessage = null,
          )
        }
        updateHostBusyState()

        val cropDetections = mutableListOf<SpottedTextBlock>()
        try {
          val cropAspect =
            regionBitmap.width.toFloat() / regionBitmap.height.coerceAtLeast(1).toFloat()
          for ((index, tile) in tiles.withIndex()) {
            currentCoroutineContext().ensureActive()
            _uiState.update { it.copy(scanProgressCurrent = index + 1) }
            val parsed =
              inferSingleTile(
                ocrModel = ocrModel,
                isOnnx = isOnnx,
                scanMode = OfflineLensScanMode.AUTO_TILED,
                sourceBitmap = regionBitmap,
                tile = tile,
                idPrefix = "r${index}_",
              )
            if (parsed.blocks.isNotEmpty()) {
              cropDetections.addAll(parsed.blocks)
            }
          }

          val mergedCrop =
            PaddleOcrSpottingParser.mergeTileDetections(cropDetections, aspectRatio = cropAspect)
          val mappedToFull =
            OfflineLensTextFormatter.projectRegionBlocksToFullImage(
              cropBlocks = mergedCrop,
              region = region,
              paragraphPrefix = "reg_${SystemClock.elapsedRealtime()}_",
            )
          val fullAspect =
            sourceBitmap.width.toFloat() / sourceBitmap.height.coerceAtLeast(1).toFloat()
          val outsideBlocks =
            _uiState.value.spottedBlocks.filterNot { it.boundingBox.intersects(region) }
          val combined =
            LensSpatialMerger.sortOrientedReadingOrder(outsideBlocks + mappedToFull, fullAspect)
          val overlays =
            withContext(ioDispatcher) {
              OfflineLensInpaintHelper.buildInpaintedParagraphOverlays(
                bitmap = sourceBitmap,
                blocks = combined,
                translatedParagraphsById = translatedParagraphsById.toMap(),
                aspectRatio = fullAspect,
              )
            }

          _uiState.update { current ->
            current.copy(
              isScanning = false,
              spottedBlocks = combined,
              overlayParagraphs = overlays,
              translatedParagraphsCount = overlays.size,
              totalParagraphsCount = combined.map { it.paragraphId }.toSet().size,
              isResultSheetExpanded = true,
              scanDurationMs = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L),
              errorMessage =
                if (mappedToFull.isEmpty()) context.getString(R.string.offline_lens_no_text_found)
                else null,
            )
          }
          if (mappedToFull.isNotEmpty()) {
            autoSaveCurrentScan()
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Offline Lens region scan failed", e)
          _uiState.update {
            it.copy(isScanning = false, errorMessage = e.message ?: "Region scan failed")
          }
        } finally {
          if (regionBitmap !== sourceBitmap && !regionBitmap.isRecycled) {
            regionBitmap.recycle()
          }
          updateHostBusyState()
        }
      }
  }

  fun toggleTranslatedOverlay(enabled: Boolean) {
    val state = _uiState.value
    if (enabled && state.overlayParagraphs.isEmpty() && state.spottedBlocks.none { !it.translatedText.isNullOrBlank() }) {
      translateSelectionAndOverlay(enableOverlayAfter = true)
    } else {
      _uiState.update { it.copy(showTranslatedOverlay = enabled) }
    }
  }

  fun translateSelectionAndOverlay(enableOverlayAfter: Boolean = _uiState.value.showTranslatedOverlay) {
    val state = _uiState.value
    val activeText = state.activeTextForActions.trim()
    if (activeText.isEmpty()) return

    val translator = state.selectedTranslatorModel ?: state.availableTranslatorModels.firstOrNull()
    if (translator == null) {
      _uiState.update {
        it.copy(
          isResultSheetExpanded = true,
          errorMessage = context.getString(R.string.offline_lens_no_translator_model_hint),
        )
      }
      return
    }

    translateJob?.cancel()
    translateJob =
      viewModelScope.launch {
        _uiState.update {
          it.copy(
            isTranslating = true,
            isResultSheetExpanded = true,
            errorMessage = null,
          )
        }
        updateHostBusyState()

        try {
          val translatorReady = ensureTranslatorReadyWithRamFallback(translator)
          if (!translatorReady) {
            _uiState.update {
              it.copy(
                isTranslating = false,
                errorMessage = context.getString(R.string.offline_lens_initializing_translator),
              )
            }
            updateHostBusyState()
            return@launch
          }

          val detectedTag = identifyLanguageTag(activeText)
          val detectedIso = detectedTag?.substringBefore('-')?.lowercase(Locale.ROOT)
          val sourceLanguage =
            ALL_SUPPORTED_LANGUAGES.firstOrNull { it.toIsoLanguageCode() == detectedIso }
              ?: Language.LANGUAGE_ENGLISH

          // 1. Translate the active selection / region / full spotted text for the sheet.
          val fullPrompt =
            LiveTranslateLanguageHelper.buildTranslationPrompt(
              sourceText = activeText,
              sourceLanguage = sourceLanguage,
              targetLanguage = _uiState.value.targetLanguage,
            )
          val rawTranslation =
            runSingleTranslationInference(
              model = translator,
              prompt = fullPrompt,
              extraTranslationContext =
                VoxNexusTranslationContext.create(
                  sourceText = activeText,
                  targetLanguage = _uiState.value.targetLanguage,
                  sourceLanguageTag = detectedTag,
                ),
            )
          val cleanTranslation =
            LiveTranslateLanguageHelper.sanitizeTranslationOutput(rawTranslation, activeText)
          _uiState.update {
            it.copy(
              translatedText = cleanTranslation,
              showTranslatedOverlay = enableOverlayAfter,
            )
          }

          // 2. Batch-translate merged paragraphs prioritizing blocks in the current viewport first
          // so zoomed-in documents translate visible regions immediately without dropping context.
          val srcBitmap = _currentBitmap.value
          val bitmapAspect =
            srcBitmap?.let { it.width.toFloat() / it.height.coerceAtLeast(1).toFloat() } ?: 1f
          val targetBlocks = _uiState.value.selectedBlocksForTranslation
          val allParagraphs =
            linkedMapOf<String, MutableList<SpottedTextBlock>>()
              .apply {
                for (block in targetBlocks) {
                  getOrPut(block.paragraphId) { mutableListOf() }.add(block)
                }
              }
              .entries
              .map { it.key to it.value.toList() }

          val candidateParagraphs =
            allParagraphs.filter { (id, _) -> id !in translatedParagraphsById }.ifEmpty { allParagraphs }
          val paragraphs =
            OfflineLensInpaintHelper.prioritizeParagraphsForTranslation(
              paragraphs = candidateParagraphs,
              viewportNormRect = currentViewportNormRect,
              maxCount = MAX_OVERLAY_BLOCKS_TO_TRANSLATE,
            )

          if (paragraphs.size == 1) {
            val (onlyParaId, onlyLines) = paragraphs.first()
            translatedParagraphsById[onlyParaId] = cleanTranslation
            val lineTranslations =
              OfflineLensTextFormatter.distributeParagraphTranslationAcrossLines(
                translatedParagraph = cleanTranslation,
                linesInParagraph = onlyLines,
                aspectRatio = bitmapAspect,
              )
            _uiState.update { current ->
              current.copy(
                spottedBlocks =
                  current.spottedBlocks.map { block ->
                    val tx = lineTranslations[block.id] ?: block.translatedText
                    block.copy(translatedText = tx)
                  },
                showTranslatedOverlay = enableOverlayAfter,
              )
            }
          } else if (paragraphs.size > 1) {
            val translatedById = mutableMapOf<String, String>()
            if (isVoxNexusMtModel(translator)) {
              for ((paraId, linesInPara) in paragraphs) {
                currentCoroutineContext().ensureActive()
                val joinedPara =
                  linesInPara
                    .joinToString(" ") { it.text.trim() }
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                if (joinedPara.isEmpty()) continue
                val txParagraph =
                  runSingleTranslationInference(
                    model = translator,
                    prompt = joinedPara,
                    extraTranslationContext =
                      VoxNexusTranslationContext.create(
                        sourceText = joinedPara,
                        targetLanguage = _uiState.value.targetLanguage,
                        sourceLanguageTag = detectedTag,
                      ),
                  ).trim()
                if (txParagraph.isNotEmpty()) {
                  translatedParagraphsById[paraId] = txParagraph
                  val distributed =
                    OfflineLensTextFormatter.distributeParagraphTranslationAcrossLines(
                      translatedParagraph = txParagraph,
                      linesInParagraph = linesInPara,
                      aspectRatio = bitmapAspect,
                    )
                  translatedById.putAll(distributed)
                }
              }
            } else {
              for (chunk in paragraphs.chunked(OVERLAY_TRANSLATE_CHUNK_SIZE)) {
                currentCoroutineContext().ensureActive()
                val batchPrompt =
                  OfflineLensTextFormatter.buildParagraphTranslationPrompt(
                    paragraphs = chunk,
                    targetLanguage = _uiState.value.targetLanguage,
                  )
                val batchRaw = runSingleTranslationInference(translator, batchPrompt)
                val parsed =
                  OfflineLensTextFormatter.parseNumberedOverlayTranslations(
                    rawOutput = batchRaw,
                    expectedCount = chunk.size,
                  )
                parsed.forEach { (idx, txParagraph) ->
                  val (paraId, linesInPara) = chunk[idx]
                  translatedParagraphsById[paraId] = txParagraph
                  val distributed =
                    OfflineLensTextFormatter.distributeParagraphTranslationAcrossLines(
                      translatedParagraph = txParagraph,
                      linesInParagraph = linesInPara,
                      aspectRatio = bitmapAspect,
                    )
                  translatedById.putAll(distributed)
                }
              }
            }
            if (translatedById.isNotEmpty()) {
              _uiState.update { current ->
                current.copy(
                  spottedBlocks =
                    current.spottedBlocks.map { block ->
                      val tx = translatedById[block.id] ?: block.translatedText
                      block.copy(translatedText = tx)
                    },
                  showTranslatedOverlay = enableOverlayAfter,
                )
              }
            }
          }

          val finalBlocks = _uiState.value.spottedBlocks
          val overlays =
            withContext(ioDispatcher) {
              OfflineLensInpaintHelper.buildInpaintedParagraphOverlays(
                bitmap = srcBitmap,
                blocks = finalBlocks,
                translatedParagraphsById = translatedParagraphsById.toMap(),
                aspectRatio = bitmapAspect,
              )
            }
          val totalParaCount = finalBlocks.map { it.paragraphId }.toSet().size
          _uiState.update {
            it.copy(
              overlayParagraphs = overlays,
              translatedParagraphsCount = overlays.size,
              totalParagraphsCount = totalParaCount,
              showTranslatedOverlay = enableOverlayAfter && overlays.isNotEmpty(),
            )
          }
          autoSaveCurrentScan()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Offline Lens translation failed", e)
          _uiState.update {
            it.copy(
              errorMessage = e.message?.takeIf { m -> m.isNotBlank() } ?: "Translation failed",
            )
          }
        } finally {
          _uiState.update { it.copy(isTranslating = false) }
          updateHostBusyState()
        }
      }
  }

  /** Queries local multimodal VLM (or text LLM + OCR text) about the photo or cropped selection. */
  fun askAiAboutImageOrSelection(question: String) {
    val cleanQ = question.trim()
    if (cleanQ.isEmpty()) return
    val state = _uiState.value
    val aiModel = state.selectedAiModel ?: state.availableAiModels.firstOrNull()
    if (aiModel == null) {
      _uiState.update {
        it.copy(
          isResultSheetExpanded = true,
          errorMessage = context.getString(R.string.offline_lens_ask_ai_no_model_hint),
        )
      }
      return
    }

    askAiJob?.cancel()
    askAiJob =
      viewModelScope.launch {
        _uiState.update {
          it.copy(
            isAskingAi = true,
            aiPromptText = cleanQ,
            aiAnswerText = "",
            isResultSheetExpanded = true,
            errorMessage = null,
          )
        }
        updateHostBusyState()

        var visualBitmap: Bitmap? = null
        try {
          val ready = ensureTranslatorReadyWithRamFallback(aiModel)
          if (!ready) {
            _uiState.update {
              it.copy(
                isAskingAi = false,
                errorMessage = context.getString(R.string.offline_lens_initializing_translator),
              )
            }
            updateHostBusyState()
            return@launch
          }

          val src = _currentBitmap.value
          val activeRegion = _uiState.value.activeRegionNorm
          if (aiModel.supportImage && src != null && !src.isRecycled) {
            val cropRect = activeRegion ?: NormalizedRect(0f, 0f, 1f, 1f)
            visualBitmap =
              withContext(ioDispatcher) {
                OfflineLensInpaintHelper.cropRegionToBitmap(src, cropRect, maxLongestDim = 1024)
              }
          }

          val ocrContext = _uiState.value.activeTextForActions
          val promptWithContext =
            OfflineLensTextFormatter.buildAskAiPrompt(
              userQuestion = cleanQ,
              ocrContextText = ocrContext,
              hasImageAttached = visualBitmap != null,
              isRegionCrop = activeRegion != null,
            )

          val answer =
            try {
              runStreamingAskAiInference(
                model = aiModel,
                prompt = promptWithContext,
                image = visualBitmap,
              )
            } catch (imageErr: Exception) {
              if (imageErr is CancellationException) throw imageErr
              if (visualBitmap != null) {
                Log.w(TAG, "VLM image inference failed; retrying with OCR context", imageErr)
                runStreamingAskAiInference(
                  model = aiModel,
                  prompt =
                    OfflineLensTextFormatter.buildAskAiPrompt(
                      userQuestion = cleanQ,
                      ocrContextText = ocrContext,
                      hasImageAttached = false,
                      isRegionCrop = false,
                    ),
                  image = null,
                )
              } else {
                throw imageErr
              }
            }

          _uiState.update { it.copy(aiAnswerText = answer.trim()) }
          if (answer.isNotBlank()) {
            autoSaveCurrentScan()
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Offline Lens Ask AI failed", e)
          _uiState.update {
            it.copy(errorMessage = e.message?.takeIf { m -> m.isNotBlank() } ?: "AI query failed")
          }
        } finally {
          if (visualBitmap != null && visualBitmap !== _currentBitmap.value && !visualBitmap.isRecycled) {
            visualBitmap.recycle()
          }
          _uiState.update { it.copy(isAskingAi = false) }
          updateHostBusyState()
        }
      }
  }

  fun stopAskAi() {
    askAiJob?.cancel()
    askAiJob = null
    _uiState.value.selectedAiModel?.let { model ->
      if (model.instance != null) runCatching { model.runtimeHelper.stopResponse(model) }
    }
    _uiState.update { it.copy(isAskingAi = false) }
    updateHostBusyState()
  }

  private suspend fun runStreamingAskAiInference(
    model: Model,
    prompt: String,
    image: Bitmap?,
  ): String =
    withContext(inferenceDispatcher) {
      currentCoroutineContext().ensureActive()
      val completion = CompletableDeferred<String>()
      val builder = StringBuilder()

      model.runtimeHelper.runInference(
        model = model,
        input = prompt,
        images = if (image != null) listOf(image) else emptyList(),
        extraContext = mapOf(EXTRA_CONTEXT_EPHEMERAL_INFERENCE to "true"),
        resultListener = { partial, done, _ ->
          if (partial.isNotEmpty()) {
            builder.append(partial)
            val snapshot = builder.toString()
            _uiState.update { it.copy(aiAnswerText = snapshot) }
          }
          if (done && !completion.isCompleted) {
            completion.complete(builder.toString())
          }
        },
        cleanUpListener = {
          if (!completion.isCompleted) completion.complete(builder.toString())
        },
        onError = { msg ->
          if (!completion.isCompleted) {
            completion.completeExceptionally(IllegalStateException(msg.ifBlank { "AI query failed" }))
          }
        },
        coroutineScope = this,
      )

      try {
        completion.await()
      } catch (e: CancellationException) {
        runCatching { model.runtimeHelper.stopResponse(model) }
        throw e
      }
    }

  suspend fun exportTranslatedBitmapForShare(): File? {
    val src = _currentBitmap.value ?: return null
    val overlays = ensureBuiltOverlaysForExport(src) ?: return null
    _uiState.update { it.copy(isExportingImage = true) }
    return try {
      withContext(ioDispatcher) {
        val baked = OfflineLensImageExporter.renderTranslatedBitmapForExport(src, overlays)
        try {
          OfflineLensImageExporter.saveExportedBitmapForShare(context, baked)
        } finally {
          if (baked !== src && !baked.isRecycled) baked.recycle()
        }
      }
    } finally {
      _uiState.update { it.copy(isExportingImage = false) }
    }
  }

  suspend fun saveTranslatedBitmapToGallery(): Boolean {
    val src = _currentBitmap.value ?: return false
    val overlays = ensureBuiltOverlaysForExport(src) ?: return false
    _uiState.update { it.copy(isExportingImage = true) }
    return try {
      withContext(ioDispatcher) {
        val baked = OfflineLensImageExporter.renderTranslatedBitmapForExport(src, overlays)
        try {
          OfflineLensImageExporter.saveExportedBitmapToGallery(context, baked) != null
        } finally {
          if (baked !== src && !baked.isRecycled) baked.recycle()
        }
      }
    } finally {
      _uiState.update { it.copy(isExportingImage = false) }
    }
  }

  private suspend fun ensureBuiltOverlaysForExport(
    src: Bitmap,
  ): List<com.google.ai.edge.gallery.customtasks.offlinelens.models.InpaintedParagraphOverlay>? {
    val existing = _uiState.value.overlayParagraphs
    if (existing.isNotEmpty()) return existing
    val blocks = _uiState.value.spottedBlocks
    if (blocks.isEmpty()) return null
    val aspect = src.width.toFloat() / src.height.coerceAtLeast(1).toFloat()
    val rebuilt =
      withContext(ioDispatcher) {
        OfflineLensInpaintHelper.buildInpaintedParagraphOverlays(
          bitmap = src,
          blocks = blocks,
          translatedParagraphsById = translatedParagraphsById.toMap(),
          aspectRatio = aspect,
        )
      }
    return rebuilt.takeIf { it.isNotEmpty() }
  }

  fun openHistoryRecord(record: OfflineLensHistoryRecord) = openHistoryRecordInternal(record)

  fun deleteHistoryRecord(scanId: String) = deleteHistoryRecordInternal(scanId)

  fun clearAllHistory() = clearAllHistoryInternal()

  private suspend fun ensureTranslatorReadyWithRamFallback(translator: Model): Boolean {
    if (translator.instance != null) return true
    if (ensureModelInitialized(translator)) return true

    // If keeping PaddleOCR-VL-1.6 resident exhausted device RAM, unload OCR cleanly and retry.
    val ocrModel = _uiState.value.ocrModel
    if (ocrModel != null && ocrModel.name != translator.name && ocrModel.instance != null) {
      Log.i(TAG, "Freeing PaddleOCR model memory before loading translator '${translator.name}'")
      withContext(inferenceDispatcher) { onCleanupModelFn(ocrModel) }
      _uiState.update { it.copy(isOcrModelReady = false) }
      return ensureModelInitialized(translator)
    }
    return false
  }

  private suspend fun runSingleTranslationInference(
    model: Model,
    prompt: String,
    extraTranslationContext: Map<String, String> = emptyMap(),
  ): String =
    withContext(inferenceDispatcher) {
      currentCoroutineContext().ensureActive()
      val completion = CompletableDeferred<String>()
      val rawBuilder = StringBuilder()

      model.runtimeHelper.runInference(
        model = model,
        input = prompt,
        extraContext = extraTranslationContext + (EXTRA_CONTEXT_EPHEMERAL_INFERENCE to "true"),
        resultListener = { partialResult, done, _ ->
          if (partialResult.isNotEmpty()) {
            rawBuilder.append(partialResult)
          }
          if (done && !completion.isCompleted) {
            completion.complete(rawBuilder.toString())
          }
        },
        cleanUpListener = {
          if (!completion.isCompleted) {
            completion.complete(rawBuilder.toString())
          }
        },
        onError = { msg ->
          if (!completion.isCompleted) {
            completion.completeExceptionally(IllegalStateException(msg.ifBlank { "Translation error" }))
          }
        },
        coroutineScope = this,
      )

      try {
        completion.await()
      } catch (e: CancellationException) {
        runCatching { model.runtimeHelper.stopResponse(model) }
        throw e
      }
    }

  private suspend fun ensureModelInitialized(model: Model): Boolean {
    if (model.instance != null) return true
    if (model.initStatusFlow.value !is Model.InitializationStatus.Initializing) {
      onInitializeModelFn(model)
    }
    val status =
      withTimeoutOrNull(MODEL_INIT_TIMEOUT_MS) {
        model.initStatusFlow.first {
          it is Model.InitializationStatus.Initialized || it is Model.InitializationStatus.Failed
        }
      }
    return status is Model.InitializationStatus.Initialized && model.instance != null
  }

  fun clearErrorMessage() {
    _uiState.update { it.copy(errorMessage = null) }
  }

  fun stopAllWork() {
    stopSpeaking()
    stopScan()
    translateJob?.cancel()
    translateJob = null
    stopAskAi()
    imageLoadJob?.cancel()
    imageLoadJob = null
    _uiState.update { it.copy(isTranslating = false, isScanning = false, isAskingAi = false) }
    updateHostBusyState()
  }

  private fun updateHostBusyState() {
    val state = _uiState.value
    onRunningStateChangedCallback(state.isScanning || state.isTranslating || state.isAskingAi)
  }

  override fun onCleared() {
    super.onCleared()
    stopAllWork()
    if (languageIdentifierLazy.isInitialized()) {
      runCatching { languageIdentifierLazy.value.close() }
    }
  }
}
