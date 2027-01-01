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
import com.google.ai.edge.gallery.customtasks.offlinelens.models.LensTextSelection
import com.google.ai.edge.gallery.customtasks.offlinelens.models.LensTileRegion
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensImageTiler
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensOrientationMode
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensScanMode
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensSelectionHelper
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensTextFormatter
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensUiState
import com.google.ai.edge.gallery.customtasks.offlinelens.models.PaddleOcrSpottingParser
import com.google.ai.edge.gallery.customtasks.offlinelens.models.ParsedSpottingOutput
import com.google.ai.edge.gallery.customtasks.offlinelens.models.SpottedTextBlock
import com.google.ai.edge.gallery.customtasks.offlinelens.models.isPpOcrV6OnnxModel
import com.google.ai.edge.gallery.customtasks.offlinelens.services.PpOcrV6OnnxEngine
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
import java.util.Locale
import javax.inject.Inject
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
  @param:ApplicationContext private val context: Context,
  private val ttsServiceProvider: TtsServiceProvider,
  private val ttsSettingsRepository: TtsSettingsRepository,
  private val speechSelectionUseCase: SpeechSelectionUseCase,
  private val pcmAudioPlayer: LiveChatPcmAudioPlayer,
  @param:DefaultDispatcher private val inferenceDispatcher: CoroutineDispatcher,
  @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

  private val _uiState = MutableStateFlow(OfflineLensUiState())
  val uiState: StateFlow<OfflineLensUiState> = _uiState.asStateFlow()

  private val _currentBitmap = MutableStateFlow<Bitmap?>(null)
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
  private var imageLoadJob: Job? = null

  private var lastListenText: String = ""
  private var lastListenBlockId: String? = null
  private var lastPreparedTtsKey: String? = null
  private var activeTtsService: TtsService? = null

  fun setRunningStateCallback(callback: (Boolean) -> Unit) {
    onRunningStateChangedCallback = callback
  }

  fun registerHostContext(
    ocrModel: Model,
    isOcrReady: Boolean,
    availableTranslatorModels: List<Model>,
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
      current.copy(
        ocrModel = ocrModel,
        isOcrModelReady = isOcrReady || ocrModel.instance != null,
        availableTranslatorModels = availableTranslatorModels,
        selectedTranslatorModel = retainedTranslator,
      )
    }
  }

  fun syncTranslatorModelStatus() {
    val translator = _uiState.value.selectedTranslatorModel ?: return
    val initStatus = translator.initStatusFlow.value
    val isInProgress = initStatus is Model.InitializationStatus.Initializing
    _uiState.update { it.copy(isTranslatorInitializing = isInProgress) }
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

  fun onCapturedPhoto(bitmap: Bitmap) {
    if (bitmap.isRecycled) return
    val immutableCopy =
      bitmap.copy(bitmap.config ?: Bitmap.Config.ARGB_8888, false) ?: return
    stopAllWork()
    _currentBitmap.value = immutableCopy
    _uiState.update {
      it.copy(
        isCameraMode = false,
        isLoadingImage = false,
        spottedBlocks = emptyList(),
        rawFallbackText = "",
        selection = null,
        translatedText = "",
        showTranslatedOverlay = false,
        scanDurationMs = null,
        errorMessage = null,
      )
    }
    scanCurrentBitmap()
  }

  fun loadGalleryUri(uri: Uri) {
    stopAllWork()
    imageLoadJob?.cancel()
    _uiState.update {
      it.copy(
        isCameraMode = false,
        isLoadingImage = true,
        spottedBlocks = emptyList(),
        rawFallbackText = "",
        selection = null,
        translatedText = "",
        showTranslatedOverlay = false,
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
    val matrix = Matrix().apply { postRotate(90f) }
    val rotated =
      runCatching { Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true) }
        .getOrNull() ?: return
    _currentBitmap.value = rotated
    _uiState.update {
      it.copy(
        isCameraMode = false,
        spottedBlocks = emptyList(),
        rawFallbackText = "",
        selection = null,
        translatedText = "",
        showTranslatedOverlay = false,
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
          _uiState.update { current ->
            current.copy(
              isScanning = false,
              spottedBlocks = finalBlocks,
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
    _uiState.update { it.copy(targetLanguage = language) }
    if (_uiState.value.translatedText.isNotBlank() || _uiState.value.showTranslatedOverlay) {
      translateSelectionAndOverlay(enableOverlayAfter = _uiState.value.showTranslatedOverlay)
    }
  }

  fun selectTranslatorModel(model: Model) {
    _uiState.update { it.copy(selectedTranslatorModel = model, errorMessage = null) }
  }

  fun toggleTranslatedOverlay(enabled: Boolean) {
    val state = _uiState.value
    if (enabled && state.spottedBlocks.none { !it.translatedText.isNullOrBlank() }) {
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

          // 1. Translate the active selection or full spotted text cleanly for the sheet.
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

          // 2. Also batch-translate merged paragraphs and distribute back across constituent lines
          // so rotated overlay cards render localized text seamlessly in place.
          val bitmapAspect =
            _currentBitmap.value?.let {
              it.width.toFloat() / it.height.coerceAtLeast(1).toFloat()
            } ?: 1f
          val targetBlocks = _uiState.value.selectedBlocksForTranslation
          val paragraphs =
            linkedMapOf<String, MutableList<SpottedTextBlock>>()
              .apply {
                for (block in targetBlocks) {
                  getOrPut(block.paragraphId) { mutableListOf() }.add(block)
                }
              }
              .entries
              .take(MAX_OVERLAY_BLOCKS_TO_TRANSLATE)
              .map { it.key to it.value.toList() }

          if (paragraphs.size == 1) {
            val lineTranslations =
              OfflineLensTextFormatter.distributeParagraphTranslationAcrossLines(
                translatedParagraph = cleanTranslation,
                linesInParagraph = paragraphs.first().second,
                aspectRatio = bitmapAspect,
              )
            _uiState.update { current ->
              current.copy(
                spottedBlocks =
                  current.spottedBlocks.map { block ->
                    block.copy(translatedText = lineTranslations[block.id])
                  },
                showTranslatedOverlay = enableOverlayAfter,
              )
            }
          } else if (paragraphs.size > 1) {
            val translatedById = mutableMapOf<String, String>()
            if (isVoxNexusMtModel(translator)) {
              for ((_, linesInPara) in paragraphs) {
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
                  val distributed =
                    OfflineLensTextFormatter.distributeParagraphTranslationAcrossLines(
                      translatedParagraph = txParagraph,
                      linesInParagraph = chunk[idx].second,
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
                      block.copy(translatedText = translatedById[block.id])
                    },
                  showTranslatedOverlay = enableOverlayAfter,
                )
              }
            }
          }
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
    imageLoadJob?.cancel()
    imageLoadJob = null
    _uiState.update { it.copy(isTranslating = false, isScanning = false) }
    updateHostBusyState()
  }

  private fun updateHostBusyState() {
    val state = _uiState.value
    onRunningStateChangedCallback(state.isScanning || state.isTranslating)
  }

  override fun onCleared() {
    super.onCleared()
    stopAllWork()
    if (languageIdentifierLazy.isInitialized()) {
      runCatching { languageIdentifierLazy.value.close() }
    }
  }
}
