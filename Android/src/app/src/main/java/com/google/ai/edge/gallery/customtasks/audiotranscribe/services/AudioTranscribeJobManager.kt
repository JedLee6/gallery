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

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.FileProvider
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioPauseSegmenter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioSpeechSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeHistorySession
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribePhase
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeTranslationUiState
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranslationPromptHelper
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.DEFAULT_SUBTITLE_CENTER_X
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.DEFAULT_SUBTITLE_CENTER_Y
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.DEFAULT_SUBTITLE_TEXT_SCALE
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.DEFAULT_SUBTITLE_WIDTH_FRACTION
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleBackdropStyle
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleColor
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleSettings
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleTextSize
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleVisibility
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtExportMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtFormatter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SubtitleSegmentSplitter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SubtitledVideoExportResolution
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptExportFormat
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptViewMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptWordEditorHelper
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptWordTiming
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.normalizePlaybackSpeed
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.defaultMainLanguage
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.mapEngineLocalesToLanguages
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toLocale
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.RuntimeType
import com.google.ai.edge.gallery.data.SpeechEngineError
import com.google.ai.edge.gallery.data.SpeechEngineErrorCause
import com.google.ai.edge.gallery.data.SpeechEngineKind
import com.google.ai.edge.gallery.data.supplementary.SpeechModality
import com.google.ai.edge.gallery.data.supplementary.SpeechSelectionUseCase
import com.google.ai.edge.gallery.data.supplementary.toSpeechEngineErrorCause
import com.google.ai.edge.gallery.di.DefaultDispatcher
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.gallery.runtime.voxnexus.VoxNexusTranslationContext
import com.google.ai.edge.gallery.runtime.voxnexus.isVoxNexusMtModel
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrEngineType
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import com.google.ai.edge.gallery.services.asr.AsrModelRegistry
import com.google.ai.edge.gallery.services.asr.AsrService
import com.google.ai.edge.gallery.services.asr.AsrServiceProvider
import com.google.ai.edge.gallery.services.asr.AsrServiceStatus
import com.google.ai.edge.gallery.services.asr.AsrSessionSettings
import com.google.ai.edge.gallery.services.asr.AsrSettingsRepository
import com.google.ai.edge.gallery.services.asr.AsrUnavailabilityReason
import com.google.ai.edge.litertlm.Contents
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "AGAudioTranscribeJobMgr"
private const val SEGMENT_CHANNEL_CAPACITY = 4
private const val WAKE_LOCK_TIMEOUT_MS = 2 * 60 * 60 * 1000L // 2h safety ceiling
private const val STREAMING_AUTOSAVE_EVERY_N_TRANSLATIONS = 4

/** Outcome notification event emitted when a backgrounded transcription or export finishes. */
sealed interface AudioTranscribeCompletionEvent {
  data class TranscriptionFinished(val fileName: String, val blockCount: Int) :
    AudioTranscribeCompletionEvent

  data class VideoExportFinished(val fileName: String, val contentUri: String) :
    AudioTranscribeCompletionEvent
}

/**
 * Application-scoped coordinator owning Audio/Video Translate & Transcribe state and executing
 * long-running ASR transcription, streaming/batch neighbor-context translation, per-card
 * re-translation, and subtitled MP4 export independently of ViewModel lifecycle, backed by
 * [AudioTranscribeForegroundService] and a partial wake lock on Android 14–16.
 */
@Singleton
class AudioTranscribeJobManager
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  private val streamingAudioFileDecoder: StreamingAudioFileDecoder,
  private val fileAsrTranscriber: FileAsrTranscriber,
  private val videoSubtitleExporter: VideoSubtitleExporter,
  private val historyRepository: AudioTranscribeHistoryRepository,
  private val asrServiceProvider: AsrServiceProvider,
  private val asrSettingsRepository: AsrSettingsRepository,
  private val speechSelectionUseCase: SpeechSelectionUseCase,
  @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
  @param:DefaultDispatcher private val inferenceDispatcher: CoroutineDispatcher,
) {

  private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private val _uiState =
    MutableStateFlow(
      AudioTranscribeTranslationUiState(
        targetLanguage = defaultMainLanguage(),
        asrLanguageCode = asrSettingsRepository.selectedLanguageCode.value.ifBlank { "en-US" },
      )
    )
  val uiState: StateFlow<AudioTranscribeTranslationUiState> = _uiState.asStateFlow()

  private val _completionEvents =
    MutableSharedFlow<AudioTranscribeCompletionEvent>(extraBufferCapacity = 4)
  val completionEvents: SharedFlow<AudioTranscribeCompletionEvent> = _completionEvents.asSharedFlow()

  /** Serializes single-instance translator LLM/ONNX inference calls cleanly. */
  private val translatorMutex = Mutex()
  /** Serializes turns only when BOTH ASR and Translator share the LiteRT-LM runtime. */
  private val litertLmTurnMutex = Mutex()

  private var onInitializeAiModelCallback: (Model) -> Unit = {}
  private var onRunningStateChangedCallback: (Boolean) -> Unit = {}
  private var onPausePlaybackCallback: () -> Unit = {}

  private var activeAsrService: AsrService? = null
  private var prepareAsrJob: Job? = null
  private var pipelineJob: Job? = null
  private var translationJob: Job? = null
  private val perCardTranslationJobs = ConcurrentHashMap<String, Job>()
  private var videoExportJob: Job? = null
  private var activeVideoExportToken: String? = null
  private var quickSwitchResolveJob: Job? = null

  private var hasInitializedHostSelection = false
  private var currentSessionId: String = UUID.randomUUID().toString()
  private var currentSessionStartTimestampMs: Long = 0L

  private val wakeLockLock = Any()
  private var activeWakeLock: PowerManager.WakeLock? = null

  init {
    managerScope.launch {
      historyRepository.ensureLoaded()
      historyRepository.sessions.collect { sessions ->
        _uiState.update { it.copy(historySessions = sessions) }
      }
    }
    managerScope.launch {
      combine(
          asrSettingsRepository.selectedModelId,
          AsrModelRegistry.allowlistModelsFlow,
          speechSelectionUseCase.hasRegisteredModelsFlow(SpeechModality.ASR),
        ) { modelId, _, hasAsrModels ->
          modelId to hasAsrModels
        }
        .distinctUntilChanged()
        .collect {
          syncAsrEngineMetadata()
          prepareAsrEngine()
        }
    }
    managerScope.launch {
      asrSettingsRepository.selectedLanguageCode.collect { code ->
        val trimmed = code.ifBlank { AsrDefaults.LANGUAGE_CODE }
        if (trimmed != _uiState.value.asrLanguageCode) {
          syncAsrEngineMetadata()
          prepareAsrEngine()
        }
      }
    }
  }

  fun setRunningStateCallback(callback: (Boolean) -> Unit) {
    onRunningStateChangedCallback = callback
    callback(_uiState.value.isBusy)
  }

  fun setPausePlaybackCallback(callback: () -> Unit) {
    onPausePlaybackCallback = callback
  }

  fun registerHostContext(
    selectedModel: Model,
    availableAiModels: List<Model>,
    onInitializeAiModel: (Model) -> Unit,
  ) {
    onInitializeAiModelCallback = onInitializeAiModel
    _uiState.update { current ->
      val nextAiModel =
        when {
          !hasInitializedHostSelection && selectedModel.isLlm -> selectedModel
          selectedModel.isLlm &&
            current.selectedAiModel?.name == selectedModel.name -> selectedModel
          current.selectedAiModel != null ->
            availableAiModels.firstOrNull { it.name == current.selectedAiModel.name }
              ?: current.selectedAiModel
          else -> null
        }
      val nextTranslationEnabled =
        if (!hasInitializedHostSelection && selectedModel.isLlm) true else current.translationEnabled
      hasInitializedHostSelection = true
      val isInit = nextAiModel?.initStatusFlow?.value is Model.InitializationStatus.Initializing
      current.copy(
        availableAiModels = availableAiModels,
        selectedAiModel = nextAiModel,
        translationEnabled = nextTranslationEnabled,
        isInitializingAiModel = isInit,
      )
    }
  }

  fun syncSelectedAiModelStatus(model: Model) {
    val currentAi = _uiState.value.selectedAiModel ?: return
    if (currentAi.name != model.name) return
    val status = model.initStatusFlow.value
    _uiState.update {
      it.copy(
        selectedAiModel = model,
        isInitializingAiModel = status is Model.InitializationStatus.Initializing,
      )
    }
  }

  private fun syncAsrEngineMetadata() {
    val modelId = asrSettingsRepository.selectedModelId.value
    val engineType = AsrModelRegistry.resolveEngineType(modelId) ?: AsrEngineType.SYSTEM_DEFAULT
    val model = speechSelectionUseCase.asrModelFor(engineType, modelId)
    val metadata = AsrModelRegistry.metadataFor(engineType)
    val displayName = model?.displayName?.ifEmpty { model.name } ?: metadata.name
    val controlMode = AsrModelRegistry.languageControlMode(modelId, model)
    val localeTags =
      model?.let { AsrModelRegistry.supportedLanguages(it) }.orEmpty().ifEmpty {
        if (engineType == AsrEngineType.SYSTEM_DEFAULT) {
          AsrModelRegistry.MLKIT_ADVANCED_SUPPORTED_LOCALES
        } else {
          AsrModelRegistry.supportedLanguages(engineType)
        }
      }
    val languageList =
      if (controlMode == AsrLanguageControlMode.AUTO_DETECT_ONLY || localeTags.isEmpty()) {
        emptyList()
      } else {
        mapEngineLocalesToLanguages(localeTags)
      }
    val rawCode = asrSettingsRepository.selectedLanguageCode.value
    val resolvedCode =
      when {
        controlMode == AsrLanguageControlMode.AUTO_OR_FORCED -> {
          if (AsrDefaults.isAutoDetectLanguageCode(rawCode)) {
            AsrDefaults.AUTO_DETECT_LANGUAGE_CODE
          } else if (languageList.any { it.toLocale().toLanguageTag().equals(rawCode, true) }) {
            rawCode
          } else {
            AsrDefaults.AUTO_DETECT_LANGUAGE_CODE
          }
        }
        controlMode == AsrLanguageControlMode.FORCED_SINGLE -> {
          if (
            AsrDefaults.isAutoDetectLanguageCode(rawCode) ||
              (languageList.isNotEmpty() &&
                languageList.none { it.toLocale().toLanguageTag().equals(rawCode, true) })
          ) {
            languageList.firstOrNull()?.toLocale()?.toLanguageTag() ?: AsrDefaults.LANGUAGE_CODE
          } else {
            rawCode
          }
        }
        else -> AsrDefaults.AUTO_DETECT_LANGUAGE_CODE
      }
    _uiState.update {
      it.copy(
        asrModelName = displayName,
        asrEngineType = engineType,
        asrLanguageControlMode = controlMode,
        availableAsrLanguages = languageList,
        asrSupportsWordTimestamps =
          AsrModelRegistry.supportsWordTimestamps(modelId) ||
            AsrModelRegistry.supportsWordTimestamps(displayName),
        asrLanguageCode = resolvedCode,
      )
    }
    refreshQuickSwitchForcingModels(activeModelId = modelId, activeModelName = model?.name.orEmpty())
  }

  private fun refreshQuickSwitchForcingModels(activeModelId: String, activeModelName: String) {
    quickSwitchResolveJob?.cancel()
    quickSwitchResolveJob =
      managerScope.launch {
        val forcingModels =
          withContext(ioDispatcher) {
            val candidates = mutableListOf<Model>()
            val seenNames = mutableSetOf<String>()

            for (candidate in AsrModelRegistry.registeredAllowlistModels) {
              val id = candidate.modelId.ifEmpty { candidate.name }
              if (
                candidate.name == activeModelName ||
                  candidate.modelId == activeModelId ||
                  candidate.name == activeModelId
              ) {
                continue
              }
              if (
                AsrModelRegistry.languageControlMode(id, candidate) ==
                  AsrLanguageControlMode.AUTO_DETECT_ONLY
              ) {
                continue
              }
              val path = runCatching { candidate.getPath(context) }.getOrNull().orEmpty()
              val isDownloaded = path.isNotEmpty() && File(path).let { it.isFile && it.length() > 0L }
              if (isDownloaded && seenNames.add(candidate.name)) {
                candidates += candidate
              }
            }

            for (candidate in speechSelectionUseCase.selectableModels(SpeechModality.ASR)) {
              val id = candidate.modelId.ifEmpty { candidate.name }
              if (
                candidate.name == activeModelName ||
                  candidate.modelId == activeModelId ||
                  candidate.name == activeModelId
              ) {
                continue
              }
              if (
                AsrModelRegistry.languageControlMode(id, candidate) !=
                  AsrLanguageControlMode.AUTO_DETECT_ONLY &&
                  seenNames.add(candidate.name)
              ) {
                candidates += candidate
              }
            }
            candidates.toList()
          }
        _uiState.update { it.copy(quickSwitchForcingAsrModels = forcingModels) }
      }
  }

  fun prepareAsrEngine() {
    _uiState.update {
      it.copy(
        asrReadiness = SpeechEngineReadiness.WARMING,
        speechEngineError = null,
      )
    }
    val previousJob = prepareAsrJob
    prepareAsrJob =
      managerScope.launch {
        previousJob?.cancelAndJoin()
        val (service, errorCause) = prepareSelectedAsrService()
        if (service != null) {
          activeAsrService = service
          _uiState.update {
            it.copy(
              asrReadiness = SpeechEngineReadiness.READY,
              speechEngineError = null,
            )
          }
        } else {
          _uiState.update {
            it.copy(
              asrReadiness = SpeechEngineReadiness.ERROR,
              speechEngineError =
                SpeechEngineError(
                  kind = SpeechEngineKind.SPEECH_RECOGNITION,
                  cause = errorCause ?: SpeechEngineErrorCause.OTHER,
                ),
            )
          }
        }
      }
  }

  private suspend fun prepareSelectedAsrService(): Pair<AsrService?, SpeechEngineErrorCause?> {
    val modelId = asrSettingsRepository.selectedModelId.value
    val engineType = AsrModelRegistry.resolveEngineType(modelId)
    val service = engineType?.let { asrServiceProvider.serviceOrNull(it) }
    if (engineType == null || service == null) {
      return null to SpeechEngineErrorCause.NOT_SUPPORTED
    }
    return try {
      val controlMode = _uiState.value.asrLanguageControlMode
      val rawLanguageTag = _uiState.value.asrLanguageCode
      val languageTag =
        if (
          controlMode != AsrLanguageControlMode.AUTO_OR_FORCED &&
            AsrDefaults.isAutoDetectLanguageCode(rawLanguageTag)
        ) {
          AsrDefaults.LANGUAGE_CODE
        } else {
          rawLanguageTag.ifBlank { AsrDefaults.LANGUAGE_CODE }
        }
      val cause = checkEngineAndLanguageCause(engineType, modelId, service, languageTag)
      if (cause != null) {
        return null to cause
      }
      val settings =
        AsrSessionSettings(
          modelId = modelId,
          languageCode = languageTag,
          showInterimResults = false,
        )
      val prepared =
        asrServiceProvider.prepareServiceOrNull(engineType, settings.preparationConfig())
          ?: return null to SpeechEngineErrorCause.NOT_SUPPORTED
      prepared to null
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "ASR preparation failed for Transcribe & Translation", e)
      null to SpeechEngineErrorCause.OTHER
    }
  }

  private suspend fun checkEngineAndLanguageCause(
    engineType: AsrEngineType,
    modelId: String,
    service: AsrService,
    languageTag: String,
  ): SpeechEngineErrorCause? {
    val installsLanguagePacks = AsrModelRegistry.metadataFor(engineType).installsLanguagePacks
    val model = speechSelectionUseCase.asrModelFor(engineType, modelId)
    val engineCause =
      when {
        model != null -> speechSelectionUseCase.resolveState(model).toSpeechEngineErrorCause()
        !AsrModelRegistry.isSystemEngine(engineType) &&
          speechSelectionUseCase.hasRegisteredModels(SpeechModality.ASR) ->
          SpeechEngineErrorCause.NOT_SUPPORTED
        else -> null
      }
    if (engineCause != null) return engineCause
    if (!installsLanguagePacks) return null
    return if (model != null) {
      speechSelectionUseCase.resolveLanguageState(model, languageTag).toSpeechEngineErrorCause()
    } else {
      when (service.checkLanguageStatus(languageTag)) {
        AsrServiceStatus.Ready -> null
        AsrServiceStatus.NotDownloaded -> SpeechEngineErrorCause.LANGUAGE_NOT_INSTALLED
        AsrServiceStatus.Unavailable ->
          if (
            service.unavailabilityReason ==
              AsrUnavailabilityReason.SPEECH_SERVICES_OUTDATED_OR_MISSING
          ) {
            SpeechEngineErrorCause.SPEECH_SERVICES_OUTDATED
          } else {
            SpeechEngineErrorCause.NOT_SUPPORTED
          }
        else -> SpeechEngineErrorCause.OTHER
      }
    }
  }

  fun dismissSpeechEngineError() {
    _uiState.update { it.copy(speechEngineError = null) }
  }

  fun onAsrLanguageCodeSelected(languageCode: String) {
    asrSettingsRepository.setSelectedLanguageCode(languageCode)
    syncAsrEngineMetadata()
    prepareAsrEngine()
  }

  fun switchToForcingAsrModel(model: Model) {
    asrSettingsRepository.setSelectedModel(model)
    asrServiceProvider.releaseAll(except = asrSettingsRepository.selectedEngineType.value)
  }

  fun switchToSystemDefaultAsr() {
    asrSettingsRepository.setSelectedEngineType(AsrEngineType.SYSTEM_DEFAULT)
    asrServiceProvider.releaseAll(except = AsrEngineType.SYSTEM_DEFAULT)
  }

  fun onTranslationEnabledChanged(enabled: Boolean) {
    _uiState.update { current ->
      val fallbackModel = current.selectedAiModel ?: current.availableAiModels.firstOrNull()
      current.copy(
        translationEnabled = enabled,
        selectedAiModel = if (enabled) fallbackModel else current.selectedAiModel,
      )
    }
    val modelToInit = _uiState.value.selectedAiModel
    if (
      enabled &&
        modelToInit != null &&
        (modelToInit.initStatusFlow.value is Model.InitializationStatus.Idle ||
          modelToInit.initStatusFlow.value is Model.InitializationStatus.Failed)
    ) {
      onInitializeAiModelCallback(modelToInit)
    }
  }

  fun onStreamingTranslationChanged(enabled: Boolean) {
    _uiState.update { it.copy(streamingTranslationEnabled = enabled) }
  }

  fun onSelectAiModel(model: Model?) {
    _uiState.update {
      it.copy(
        selectedAiModel = model,
        translationEnabled = model != null,
        isInitializingAiModel =
          model?.initStatusFlow?.value is Model.InitializationStatus.Initializing,
        errorMessage = null,
      )
    }
    if (
      model != null &&
        (model.initStatusFlow.value is Model.InitializationStatus.Idle ||
          model.initStatusFlow.value is Model.InitializationStatus.Failed)
    ) {
      onInitializeAiModelCallback(model)
    }
  }

  fun onTargetLanguageSelected(language: Language) {
    _uiState.update { it.copy(targetLanguage = language) }
  }

  fun onSearchQueryChanged(query: String) {
    _uiState.update { it.copy(searchQuery = query) }
  }

  fun onViewModeSelected(mode: TranscriptViewMode) {
    _uiState.update { it.copy(viewMode = mode) }
  }

  fun onSrtExportModeSelected(mode: SrtExportMode) {
    _uiState.update { it.copy(srtExportMode = mode) }
  }

  fun onExportFormatSelected(format: TranscriptExportFormat) {
    _uiState.update { it.copy(exportFormat = format) }
  }

  fun setShowSrtPreview(show: Boolean) {
    _uiState.update { it.copy(showSrtPreview = show) }
  }

  fun toggleReaderMode() {
    _uiState.update { it.copy(isReaderMode = !it.isReaderMode) }
  }

  fun setReaderMode(enabled: Boolean) {
    _uiState.update { it.copy(isReaderMode = enabled) }
  }

  fun setUserScrolledUp(scrolledUp: Boolean) {
    _uiState.update { it.copy(isUserScrolledUp = scrolledUp) }
  }

  fun onPlaybackSpeedChanged(speed: Float) {
    val normalized = normalizePlaybackSpeed(speed)
    _uiState.update { it.copy(playbackSpeed = normalized) }
  }

  fun updatePlaybackState(
    playbackPositionMs: Long = _uiState.value.playbackPositionMs,
    isPlayingAudio: Boolean = _uiState.value.isPlayingAudio,
    activeSegmentId: String? = _uiState.value.activeSegmentId,
    fileDurationMs: Long = _uiState.value.fileDurationMs,
    mediaPlaybackUnavailable: Boolean = _uiState.value.mediaPlaybackUnavailable,
  ) {
    _uiState.update { state ->
      state.copy(
        playbackPositionMs = playbackPositionMs.coerceAtLeast(0L),
        isPlayingAudio = isPlayingAudio,
        activeSegmentId = activeSegmentId,
        fileDurationMs = maxOf(state.fileDurationMs, fileDurationMs),
        mediaPlaybackUnavailable = mediaPlaybackUnavailable,
      )
    }
  }

  fun updateFullscreenSubtitleVisibility(visibility: FullscreenSubtitleVisibility) {
    _uiState.update { state ->
      state.copy(
        fullscreenSubtitleSettings = state.fullscreenSubtitleSettings.copy(visibility = visibility)
      )
    }
  }

  fun updateFullscreenSubtitleTextSize(textSize: FullscreenSubtitleTextSize) {
    _uiState.update { state ->
      state.copy(
        fullscreenSubtitleSettings = state.fullscreenSubtitleSettings.copy(textSize = textSize)
      )
    }
  }

  fun updateFullscreenSubtitleColor(textColor: FullscreenSubtitleColor) {
    _uiState.update { state ->
      state.copy(
        fullscreenSubtitleSettings = state.fullscreenSubtitleSettings.copy(textColor = textColor)
      )
    }
  }

  fun updateFullscreenSubtitleBackdropStyle(backdropStyle: FullscreenSubtitleBackdropStyle) {
    _uiState.update { state ->
      state.copy(
        fullscreenSubtitleSettings =
          state.fullscreenSubtitleSettings.copy(backdropStyle = backdropStyle)
      )
    }
  }

  fun updateSubtitledVideoExportResolution(resolution: SubtitledVideoExportResolution) {
    _uiState.update { state ->
      state.copy(
        fullscreenSubtitleSettings =
          state.fullscreenSubtitleSettings.copy(exportResolution = resolution)
      )
    }
  }

  fun updateFullscreenSubtitleSettings(
    transform: (FullscreenSubtitleSettings) -> FullscreenSubtitleSettings,
  ) {
    _uiState.update { state ->
      state.copy(fullscreenSubtitleSettings = transform(state.fullscreenSubtitleSettings))
    }
  }

  fun resetFullscreenSubtitleLayout() {
    _uiState.update { state ->
      state.copy(
        fullscreenSubtitleSettings =
          state.fullscreenSubtitleSettings.copy(
            normalizedCenterX = DEFAULT_SUBTITLE_CENTER_X,
            normalizedCenterY = DEFAULT_SUBTITLE_CENTER_Y,
            normalizedWidthFraction = DEFAULT_SUBTITLE_WIDTH_FRACTION,
            textScaleFactor = DEFAULT_SUBTITLE_TEXT_SCALE,
          )
      )
    }
  }

  fun exportSubtitledVideo(
    wordHighlightBgArgb: Int,
    wordHighlightFgArgb: Int,
  ) {
    val state = _uiState.value
    if (state.isExportingSubtitledVideo || !state.isVideoFile) return
    val uriStr = state.selectedAudioUri ?: return
    val hasVisibleSubtitles =
      state.fullscreenSubtitleSettings.visibility != FullscreenSubtitleVisibility.HIDDEN &&
        state.segments.any { seg ->
          when (state.fullscreenSubtitleSettings.visibility) {
            FullscreenSubtitleVisibility.BOTH ->
              seg.originalText.isNotBlank() || seg.translatedText.isNotBlank()
            FullscreenSubtitleVisibility.ORIGINAL_ONLY -> seg.originalText.isNotBlank()
            FullscreenSubtitleVisibility.TRANSLATED_ONLY -> seg.translatedText.isNotBlank()
            FullscreenSubtitleVisibility.HIDDEN -> false
          }
        }
    if (!hasVisibleSubtitles) {
      _uiState.update {
        it.copy(
          subtitledVideoExportError =
            context.getString(R.string.audiotranscribe_export_video_no_subtitles)
        )
      }
      return
    }

    onPausePlaybackCallback()

    val exportToken = UUID.randomUUID().toString()
    activeVideoExportToken = exportToken
    videoExportJob?.cancel()
    _uiState.update {
      it.copy(
        isExportingSubtitledVideo = true,
        subtitledVideoExportProgress = 0f,
        exportedSubtitledVideoUri = null,
        exportedSubtitledVideoName = null,
        subtitledVideoExportError = null,
      )
    }
    syncForegroundExecutionState()

    videoExportJob =
      managerScope.launch {
        try {
          val result =
            videoSubtitleExporter.exportVideoWithSubtitles(
              sourceUri = Uri.parse(uriStr),
              sourceFileName = state.selectedAudioName,
              segments = state.segments,
              settings = state.fullscreenSubtitleSettings,
              wordHighlightBgArgb = wordHighlightBgArgb,
              wordHighlightFgArgb = wordHighlightFgArgb,
              onProgress = { progress ->
                if (activeVideoExportToken == exportToken) {
                  _uiState.update {
                    it.copy(subtitledVideoExportProgress = progress.coerceIn(0f, 1f))
                  }
                }
              },
            )
          if (activeVideoExportToken == exportToken) {
            _uiState.update {
              it.copy(
                isExportingSubtitledVideo = false,
                subtitledVideoExportProgress = 1f,
                exportedSubtitledVideoUri = result.contentUri.toString(),
                exportedSubtitledVideoName = result.displayName,
                subtitledVideoExportError = null,
              )
            }
            _completionEvents.tryEmit(
              AudioTranscribeCompletionEvent.VideoExportFinished(
                fileName = result.displayName,
                contentUri = result.contentUri.toString(),
              )
            )
          }
        } catch (e: CancellationException) {
          if (activeVideoExportToken == exportToken) {
            _uiState.update {
              it.copy(
                isExportingSubtitledVideo = false,
                subtitledVideoExportProgress = 0f,
                subtitledVideoExportError = null,
              )
            }
          }
          throw e
        } catch (t: Throwable) {
          Log.w(TAG, "Failed to export video with embedded subtitles", t)
          if (activeVideoExportToken == exportToken) {
            _uiState.update {
              it.copy(
                isExportingSubtitledVideo = false,
                subtitledVideoExportProgress = 0f,
                subtitledVideoExportError =
                  t.localizedMessage?.takeIf { msg -> msg.isNotBlank() }
                    ?: t::class.java.simpleName,
              )
            }
          }
        } finally {
          syncForegroundExecutionState()
        }
      }
  }

  fun cancelSubtitledVideoExport() {
    activeVideoExportToken = null
    videoExportJob?.cancel()
    videoExportJob = null
    _uiState.update {
      it.copy(
        isExportingSubtitledVideo = false,
        subtitledVideoExportProgress = 0f,
        subtitledVideoExportError = null,
      )
    }
    syncForegroundExecutionState()
  }

  fun clearSubtitledVideoExportStatus() {
    _uiState.update {
      it.copy(
        exportedSubtitledVideoUri = null,
        exportedSubtitledVideoName = null,
        subtitledVideoExportError = null,
      )
    }
  }

  fun openHistorySheet() {
    _uiState.update { it.copy(isHistorySheetOpen = true) }
  }

  fun dismissHistorySheet() {
    _uiState.update { it.copy(isHistorySheetOpen = false) }
  }

  fun deleteHistorySession(sessionId: String) {
    managerScope.launch {
      historyRepository.deleteSession(sessionId)
      if (_uiState.value.activeSessionId == sessionId) {
        currentSessionId = UUID.randomUUID().toString()
        currentSessionStartTimestampMs = 0L
        _uiState.update { it.copy(activeSessionId = null) }
      }
    }
  }

  fun clearAllHistorySessions() {
    managerScope.launch {
      historyRepository.clearAll()
      currentSessionId = UUID.randomUUID().toString()
      currentSessionStartTimestampMs = 0L
      _uiState.update { it.copy(activeSessionId = null) }
    }
  }

  fun loadHistorySession(session: AudioTranscribeHistorySession) {
    cancelProcessing(saveHistory = false)
    currentSessionId = session.sessionId
    currentSessionStartTimestampMs = session.startTimestampMs
    val restoredTargetLang =
      runCatching { Language.valueOf(session.targetLanguageName) }
        .getOrDefault(_uiState.value.targetLanguage)
    val hasTranslations =
      session.translationEnabled || session.segments.any { it.translatedText.isNotBlank() }
    val uriStr = session.audioUri?.takeIf { it.isNotBlank() }
    _uiState.update { current ->
      current.copy(
        selectedAudioUri = uriStr,
        selectedAudioName = session.audioName,
        fileDurationMs = session.fileDurationMs,
        processedDurationMs = session.fileDurationMs,
        progressFraction = 1f,
        playbackPositionMs = 0L,
        isPlayingAudio = false,
        activeSegmentId = null,
        phase = AudioTranscribePhase.COMPLETED,
        translationEnabled = hasTranslations,
        targetLanguage = restoredTargetLang,
        segments = session.segments.map { it.copy(isTranslating = false) },
        searchQuery = "",
        errorMessage = null,
        translatedSegmentCount = session.segments.count { it.translatedText.isNotBlank() },
        totalSegmentsDiscovered = session.segments.size,
        isVideoFile = session.isVideoFile,
        videoAspectRatio = session.videoAspectRatio.coerceIn(0.4f, 2.5f),
        isHistorySheetOpen = false,
        activeSessionId = session.sessionId,
        mediaPlaybackUnavailable = false,
        isExportingSubtitledVideo = false,
        subtitledVideoExportProgress = 0f,
        exportedSubtitledVideoUri = null,
        exportedSubtitledVideoName = null,
        subtitledVideoExportError = null,
      )
    }
    activeVideoExportToken = null
    videoExportJob?.cancel()
    videoExportJob = null
    syncForegroundExecutionState()
  }

  fun onAudioFileSelected(uri: Uri) {
    cancelProcessing()
    cancelSubtitledVideoExport()
    runCatching {
      context.contentResolver.takePersistableUriPermission(
        uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION,
      )
    }
    managerScope.launch {
      val metadata = withContext(ioDispatcher) { streamingAudioFileDecoder.inspectFileMetadata(uri) }
      currentSessionId = UUID.randomUUID().toString()
      currentSessionStartTimestampMs = 0L
      _uiState.update {
        it.copy(
          selectedAudioUri = uri.toString(),
          selectedAudioName = metadata.displayName,
          fileDurationMs = metadata.durationMs,
          isVideoFile = metadata.isVideo,
          videoAspectRatio = metadata.videoAspectRatio,
          processedDurationMs = 0L,
          progressFraction = 0f,
          playbackPositionMs = 0L,
          isPlayingAudio = false,
          activeSegmentId = null,
          phase = AudioTranscribePhase.IDLE,
          segments = emptyList(),
          translatedSegmentCount = 0,
          totalSegmentsDiscovered = 0,
          errorMessage = null,
          activeSessionId = null,
          mediaPlaybackUnavailable = false,
          isExportingSubtitledVideo = false,
          subtitledVideoExportProgress = 0f,
          exportedSubtitledVideoUri = null,
          exportedSubtitledVideoName = null,
          subtitledVideoExportError = null,
        )
      }
    }
  }

  fun startTranscription() {
    val state = _uiState.value
    val uriStr = state.selectedAudioUri ?: return
    val uri = Uri.parse(uriStr)

    if (
      state.asrEngineType == AsrEngineType.SYSTEM_DEFAULT &&
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
    ) {
      _uiState.update {
        it.copy(
          phase = AudioTranscribePhase.ERROR,
          errorMessage =
            "System Speech Recognition on Android 12 or older cannot transcribe audio files. " +
              "Please choose Parakeet, Cohere, Qwen3-ASR, Fun-ASR, Whisper, or ML Kit ASR.",
        )
      }
      return
    }

    pipelineJob?.cancel()
    translationJob?.cancel()
    cancelAllPerCardJobs()
    onPausePlaybackCallback()

    currentSessionId = UUID.randomUUID().toString()
    currentSessionStartTimestampMs = System.currentTimeMillis()
    _uiState.update {
      it.copy(
        phase = AudioTranscribePhase.PREPARING_ASR,
        processedDurationMs = 0L,
        progressFraction = 0f,
        segments = emptyList(),
        translatedSegmentCount = 0,
        totalSegmentsDiscovered = 0,
        errorMessage = null,
        activeSessionId = currentSessionId,
        mediaPlaybackUnavailable = false,
      )
    }
    onRunningStateChangedCallback(true)
    syncForegroundExecutionState()

    pipelineJob =
      managerScope.launch {
        try {
          prepareAsrJob?.join()
          var service = activeAsrService
          if (service == null) {
            val (prepared, errorCause) = prepareSelectedAsrService()
            if (prepared == null) {
              _uiState.update {
                it.copy(
                  phase = AudioTranscribePhase.ERROR,
                  asrReadiness = SpeechEngineReadiness.ERROR,
                  speechEngineError =
                    SpeechEngineError(
                      kind = SpeechEngineKind.SPEECH_RECOGNITION,
                      cause = errorCause ?: SpeechEngineErrorCause.OTHER,
                    ),
                )
              }
              return@launch
            }
            service = prepared
            activeAsrService = prepared
            _uiState.update { it.copy(asrReadiness = SpeechEngineReadiness.READY) }
          }

          val initialSnap = _uiState.value
          val streamAiModel =
            if (
              initialSnap.translationEnabled &&
                initialSnap.streamingTranslationEnabled &&
                initialSnap.selectedAiModel != null
            ) {
              initialSnap.selectedAiModel
            } else {
              null
            }
          val asrModelId = asrSettingsRepository.selectedModelId.value
          val asrModel = speechSelectionUseCase.asrModelFor(initialSnap.asrEngineType, asrModelId)
          val shareLiteRtMutex =
            streamAiModel != null &&
              asrModel?.backendSpec?.runtimeType == RuntimeType.LITERT_LM &&
              !isVoxNexusMtModel(streamAiModel)
          val streamingTargetLang = initialSnap.targetLanguage

          _uiState.update { it.copy(phase = AudioTranscribePhase.TRANSCRIBING) }
          val segmentChannel = Channel<AudioSpeechSegment>(SEGMENT_CHANNEL_CAPACITY)
          val streamingTranslateQueue =
            if (streamAiModel != null) Channel<String>(Channel.UNLIMITED) else null
          val totalDurationHint = _uiState.value.fileDurationMs

          coroutineScope {
            val producerJob =
              launch(ioDispatcher) {
                val segmenter = AudioPauseSegmenter()
                var lastProgressUpdateMs = 0L
                try {
                  val finalDecodedMs =
                    streamingAudioFileDecoder.streamMono16kChunks(
                      uri = uri,
                      knownDurationMs = totalDurationHint,
                    ) { samples, decodedMs, totalMs ->
                      currentCoroutineContext().ensureActive()
                      val splitSegments = segmenter.processChunk(samples)
                      for (seg in splitSegments) {
                        segmentChannel.send(seg)
                      }
                      if (decodedMs - lastProgressUpdateMs >= 400L || splitSegments.isNotEmpty()) {
                        lastProgressUpdateMs = decodedMs
                        val frac =
                          if (totalMs > 0L) (decodedMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 0.99f)
                          else 0f
                        _uiState.update {
                          it.copy(
                            fileDurationMs = maxOf(it.fileDurationMs, totalMs),
                            processedDurationMs = decodedMs,
                            progressFraction = frac,
                          )
                        }
                      }
                    }
                  for (tailSeg in segmenter.flush()) {
                    segmentChannel.send(tailSeg)
                  }
                  _uiState.update {
                    it.copy(
                      fileDurationMs = maxOf(it.fileDurationMs, finalDecodedMs),
                      processedDurationMs = finalDecodedMs,
                    )
                  }
                } finally {
                  segmentChannel.close()
                }
              }

            val streamingTranslatorJob =
              if (streamAiModel != null && streamingTranslateQueue != null) {
                launch {
                  var aiReady = false
                  var aiInitFailureMsg: String? = null
                  var translatedSinceSave = 0
                  for (segmentId in streamingTranslateQueue) {
                    currentCoroutineContext().ensureActive()
                    if (aiInitFailureMsg != null) {
                      updateSegment(segmentId) {
                        it.copy(isTranslating = false, translationError = aiInitFailureMsg)
                      }
                      continue
                    }
                    val currentList = _uiState.value.segments
                    val segIdx = currentList.indexOfFirst { it.id == segmentId }
                    if (segIdx < 0) continue
                    val targetSeg = currentList[segIdx]
                    if (targetSeg.originalText.isBlank()) continue

                    if (!aiReady) {
                      try {
                        if (shareLiteRtMutex) {
                          litertLmTurnMutex.withLock { ensureAiModelInitialized(streamAiModel) }
                        } else {
                          ensureAiModelInitialized(streamAiModel)
                        }
                        aiReady = true
                      } catch (e: CancellationException) {
                        throw e
                      } catch (e: Exception) {
                        val msg = e.message ?: "Translation model failed to initialize"
                        aiInitFailureMsg = msg
                        updateSegment(segmentId) {
                          it.copy(isTranslating = false, translationError = msg)
                        }
                        _uiState.update { it.copy(errorMessage = it.errorMessage ?: msg) }
                        continue
                      }
                    }

                    updateSegment(segmentId) {
                      it.copy(isTranslating = true, translationError = null)
                    }
                    try {
                      val freshList = _uiState.value.segments
                      val freshIdx = freshList.indexOfFirst { it.id == segmentId }.coerceAtLeast(0)
                      val freshSeg = freshList.getOrNull(freshIdx) ?: targetSeg
                      val (prevCtx, nextCtx) =
                        AudioTranslationPromptHelper.resolveNeighborContext(freshList, freshIdx)
                      val translated =
                        if (shareLiteRtMutex) {
                          litertLmTurnMutex.withLock {
                            translateSingleSegmentWithLlm(
                              model = streamAiModel,
                              sourceText = freshSeg.originalText,
                              targetLanguage = streamingTargetLang,
                              prevContext = prevCtx,
                              nextContext = nextCtx,
                            )
                          }
                        } else {
                          translateSingleSegmentWithLlm(
                            model = streamAiModel,
                            sourceText = freshSeg.originalText,
                            targetLanguage = streamingTargetLang,
                            prevContext = prevCtx,
                            nextContext = nextCtx,
                          )
                        }
                      _uiState.update { current ->
                        val nextSegments =
                          current.segments.map { seg ->
                            if (seg.id == segmentId) {
                              seg.copy(
                                translatedText = translated,
                                isTranslating = false,
                                isTranslationStale = false,
                                translationError = null,
                              )
                            } else {
                              seg
                            }
                          }
                        val doneCount = nextSegments.count { it.translatedText.isNotBlank() }
                        val nextFraction =
                          if (current.phase == AudioTranscribePhase.TRANSLATING) {
                            doneCount.toFloat() / nextSegments.size.coerceAtLeast(1).toFloat()
                          } else {
                            current.progressFraction
                          }
                        current.copy(
                          segments = nextSegments,
                          translatedSegmentCount = doneCount,
                          progressFraction = nextFraction,
                        )
                      }
                      translatedSinceSave++
                      if (translatedSinceSave >= STREAMING_AUTOSAVE_EVERY_N_TRANSLATIONS) {
                        translatedSinceSave = 0
                        autoSaveCurrentSession()
                      }
                    } catch (e: CancellationException) {
                      updateSegment(segmentId) { it.copy(isTranslating = false) }
                      throw e
                    } catch (e: Exception) {
                      Log.w(TAG, "Streaming segment translation failed for '$segmentId': ${e.message}", e)
                      updateSegment(segmentId) {
                        it.copy(
                          isTranslating = false,
                          translationError = e.message ?: "Translation failed",
                        )
                      }
                    }
                  }
                }
              } else {
                null
              }

            var nextSegmentUiIndex = 0
            try {
              for (audioSeg in segmentChannel) {
                currentCoroutineContext().ensureActive()
                val transcription =
                  try {
                    if (shareLiteRtMutex) {
                      litertLmTurnMutex.withLock {
                        fileAsrTranscriber.transcribeSegmentWithTimings(service, audioSeg.pcm16Bytes)
                      }
                    } else {
                      fileAsrTranscriber.transcribeSegmentWithTimings(service, audioSeg.pcm16Bytes)
                    }
                  } catch (e: CancellationException) {
                    throw e
                  } catch (e: Exception) {
                    Log.w(TAG, "Segment #${audioSeg.index} ASR failed: ${e.message}", e)
                    null
                  }
                val recognizedText = transcription?.text?.trim().orEmpty()
                if (recognizedText.isNotBlank()) {
                  val entries =
                    SubtitleSegmentSplitter.splitToSubtitleSegments(
                      startMs = audioSeg.startMs,
                      endMs = audioSeg.endMs,
                      text = recognizedText,
                      startingIndex = nextSegmentUiIndex,
                      asrWordTimings = transcription?.wordTimings.orEmpty(),
                    )
                  nextSegmentUiIndex += entries.size
                  _uiState.update { current ->
                    val merged = current.segments + entries
                    current.copy(
                      segments = merged,
                      totalSegmentsDiscovered = merged.size,
                    )
                  }
                  if (streamingTranslateQueue != null) {
                    for (entry in entries) {
                      streamingTranslateQueue.trySend(entry.id)
                    }
                  }
                  autoSaveCurrentSession()
                }
              }
              producerJob.join()
            } finally {
              streamingTranslateQueue?.close()
            }

            if (streamingTranslatorJob != null) {
              if (!streamingTranslatorJob.isCompleted) {
                _uiState.update { current ->
                  val total = current.segments.size.coerceAtLeast(1)
                  val done = current.segments.count { it.translatedText.isNotBlank() }
                  current.copy(
                    phase = AudioTranscribePhase.TRANSLATING,
                    translatedSegmentCount = done,
                    progressFraction = done.toFloat() / total.toFloat(),
                  )
                }
              }
              streamingTranslatorJob.join()
            }
          }

          val latestState = _uiState.value
          if (
            latestState.translationEnabled &&
              latestState.selectedAiModel != null &&
              latestState.segments.isNotEmpty() &&
              !latestState.streamingTranslationEnabled
          ) {
            translateExistingSegmentsInternal(
              aiModel = latestState.selectedAiModel,
              targetLanguage = latestState.targetLanguage,
              forceAll = true,
            )
          } else {
            _uiState.update {
              it.copy(
                phase = AudioTranscribePhase.COMPLETED,
                progressFraction = 1f,
              )
            }
            autoSaveCurrentSession()
          }
          val finishedSnap = _uiState.value
          if (finishedSnap.phase == AudioTranscribePhase.COMPLETED) {
            _completionEvents.tryEmit(
              AudioTranscribeCompletionEvent.TranscriptionFinished(
                fileName = finishedSnap.selectedAudioName,
                blockCount = finishedSnap.segments.size,
              )
            )
          }
        } catch (e: CancellationException) {
          _uiState.update {
            if (it.phase == AudioTranscribePhase.CANCELLED || !it.isBusy) it
            else it.copy(phase = AudioTranscribePhase.CANCELLED)
          }
        } catch (e: Exception) {
          Log.e(TAG, "Transcription pipeline failed", e)
          _uiState.update {
            it.copy(
              phase = AudioTranscribePhase.ERROR,
              errorMessage = e.message ?: "Transcription failed.",
            )
          }
        } finally {
          onRunningStateChangedCallback(false)
          syncForegroundExecutionState()
        }
      }
  }

  fun translateExistingSegments(forceAll: Boolean = false) {
    val state = _uiState.value
    val aiModel = state.selectedAiModel
    if (aiModel == null) {
      _uiState.update {
        it.copy(
          errorMessage = "Please select an AI model first to translate the transcript.",
          phase = AudioTranscribePhase.ERROR,
        )
      }
      return
    }
    if (state.segments.isEmpty() || state.isBusy) return
    translationJob?.cancel()
    cancelAllPerCardJobs()
    onRunningStateChangedCallback(true)
    _uiState.update { it.copy(phase = AudioTranscribePhase.TRANSLATING, errorMessage = null) }
    syncForegroundExecutionState()

    translationJob =
      managerScope.launch {
        try {
          translateExistingSegmentsInternal(
            aiModel = aiModel,
            targetLanguage = state.targetLanguage,
            forceAll = forceAll,
          )
          val doneSnap = _uiState.value
          if (doneSnap.phase == AudioTranscribePhase.COMPLETED) {
            _completionEvents.tryEmit(
              AudioTranscribeCompletionEvent.TranscriptionFinished(
                fileName = doneSnap.selectedAudioName,
                blockCount = doneSnap.segments.size,
              )
            )
          }
        } catch (e: CancellationException) {
          _uiState.update {
            if (it.phase == AudioTranscribePhase.TRANSLATING) {
              it.copy(phase = AudioTranscribePhase.CANCELLED)
            } else {
              it
            }
          }
        } catch (e: Exception) {
          Log.e(TAG, "Translation failed", e)
          _uiState.update {
            it.copy(
              phase = AudioTranscribePhase.ERROR,
              errorMessage = e.message ?: "Translation failed.",
            )
          }
        } finally {
          onRunningStateChangedCallback(false)
          syncForegroundExecutionState()
        }
      }
  }

  /**
   * Re-translates a single card using its latest [TranscriptSegment.originalText] and read-only
   * neighboring `<prev_context>` / `<next_context>` lines.
   */
  fun retranslateSegment(segmentId: String) {
    val state = _uiState.value
    if (state.isBusy) return
    val aiModel = state.selectedAiModel ?: state.availableAiModels.firstOrNull()
    if (aiModel == null) {
      _uiState.update {
        it.copy(
          errorMessage = "Please select an AI model first to translate this card.",
        )
      }
      return
    }
    if (state.selectedAiModel == null || !state.translationEnabled) {
      _uiState.update {
        it.copy(
          selectedAiModel = aiModel,
          translationEnabled = true,
        )
      }
    }

    perCardTranslationJobs.remove(segmentId)?.cancel()
    val job =
      managerScope.launch {
        try {
          val targetLang = _uiState.value.targetLanguage
          ensureAiModelInitialized(aiModel)
          val snapshotList = _uiState.value.segments
          val idx = snapshotList.indexOfFirst { it.id == segmentId }
          if (idx < 0) return@launch
          val targetSeg = snapshotList[idx]
          if (targetSeg.originalText.isBlank()) return@launch
          val sourceSnapshot = targetSeg.originalText

          updateSegment(segmentId) { it.copy(isTranslating = true, translationError = null) }
          val (prevCtx, nextCtx) =
            AudioTranslationPromptHelper.resolveNeighborContext(snapshotList, idx)
          val translated =
            translateSingleSegmentWithLlm(
              model = aiModel,
              sourceText = sourceSnapshot,
              targetLanguage = targetLang,
              prevContext = prevCtx,
              nextContext = nextCtx,
            )
          _uiState.update { current ->
            val updated =
              current.segments.map { seg ->
                if (seg.id == segmentId) {
                  val sourceStillMatches = seg.originalText == sourceSnapshot
                  seg.copy(
                    translatedText = translated,
                    isTranslating = false,
                    isTranslationStale = !sourceStillMatches,
                    translationError = null,
                  )
                } else {
                  seg
                }
              }
            current.copy(
              segments = updated,
              translatedSegmentCount = updated.count { it.translatedText.isNotBlank() },
            )
          }
          autoSaveCurrentSession()
        } catch (e: CancellationException) {
          updateSegment(segmentId) { it.copy(isTranslating = false) }
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Per-card re-translation failed for '$segmentId': ${e.message}", e)
          updateSegment(segmentId) {
            it.copy(isTranslating = false, translationError = e.message ?: "Translation failed")
          }
        } finally {
          perCardTranslationJobs.remove(segmentId)
        }
      }
    perCardTranslationJobs[segmentId] = job
  }

  /**
   * Translates edited source text inside the Edit dialog using neighboring cards' context without
   * mutating the persisted card until the user confirms Save.
   */
  suspend fun translateDraftForEditDialog(
    segmentId: String,
    editedOriginalText: String,
  ): Result<String> {
    val cleanSource = editedOriginalText.trim()
    if (cleanSource.isEmpty()) return Result.success("")
    val state = _uiState.value
    val aiModel = state.selectedAiModel ?: state.availableAiModels.firstOrNull()
      ?: return Result.failure(
        IllegalStateException("Please select an AI model first to translate this card.")
      )
    return try {
      ensureAiModelInitialized(aiModel)
      val list = _uiState.value.segments
      val idx = list.indexOfFirst { it.id == segmentId }
      val (prevCtx, nextCtx) =
        if (idx >= 0) AudioTranslationPromptHelper.resolveNeighborContext(list, idx)
        else null to null
      val translated =
        translateSingleSegmentWithLlm(
          model = aiModel,
          sourceText = cleanSource,
          targetLanguage = state.targetLanguage,
          prevContext = prevCtx,
          nextContext = nextCtx,
        )
      Result.success(translated)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  private suspend fun translateExistingSegmentsInternal(
    aiModel: Model,
    targetLanguage: Language,
    forceAll: Boolean,
  ) {
    _uiState.update {
      it.copy(
        phase = AudioTranscribePhase.TRANSLATING,
        translatedSegmentCount =
          if (forceAll) 0 else it.segments.count { s -> s.translatedText.isNotBlank() && !s.isTranslationStale },
        errorMessage = null,
      )
    }

    ensureAiModelInitialized(aiModel)
    val segmentsSnapshot = _uiState.value.segments
    var completedCount = 0

    for (idx in segmentsSnapshot.indices) {
      currentCoroutineContext().ensureActive()
      val segment = segmentsSnapshot[idx]
      if (!forceAll && segment.translatedText.isNotBlank() && !segment.isTranslationStale) {
        completedCount++
        continue
      }
      if (segment.originalText.isBlank()) {
        completedCount++
        continue
      }
      val (prevCtx, nextCtx) =
        AudioTranslationPromptHelper.resolveNeighborContext(segmentsSnapshot, idx)
      updateSegment(segment.id) { it.copy(isTranslating = true, translationError = null) }
      try {
        val translated =
          translateSingleSegmentWithLlm(
            model = aiModel,
            sourceText = segment.originalText,
            targetLanguage = targetLanguage,
            prevContext = prevCtx,
            nextContext = nextCtx,
          )
        completedCount++
        updateSegment(segment.id) {
          it.copy(
            translatedText = translated,
            isTranslating = false,
            isTranslationStale = false,
            translationError = null,
          )
        }
        val total = segmentsSnapshot.size.coerceAtLeast(1)
        _uiState.update {
          it.copy(
            translatedSegmentCount = it.segments.count { s -> s.translatedText.isNotBlank() },
            progressFraction = completedCount.toFloat() / total.toFloat(),
          )
        }
      } catch (e: CancellationException) {
        updateSegment(segment.id) { it.copy(isTranslating = false) }
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Segment translation failed for '${segment.id}': ${e.message}", e)
        updateSegment(segment.id) {
          it.copy(isTranslating = false, translationError = e.message ?: "Translation failed")
        }
      }
    }

    _uiState.update {
      it.copy(
        phase = AudioTranscribePhase.COMPLETED,
        progressFraction = 1f,
        translatedSegmentCount = it.segments.count { s -> s.translatedText.isNotBlank() },
      )
    }
    autoSaveCurrentSession()
  }

  private suspend fun ensureAiModelInitialized(model: Model) {
    val curStatus = model.initStatusFlow.value
    if (curStatus is Model.InitializationStatus.Initialized && model.instance != null) {
      return
    }
    _uiState.update { it.copy(isInitializingAiModel = true) }
    try {
      if (curStatus !is Model.InitializationStatus.Initializing) {
        withContext(Dispatchers.Main) { onInitializeAiModelCallback(model) }
      }
      val resolved =
        model.initStatusFlow.first {
          it is Model.InitializationStatus.Initialized || it is Model.InitializationStatus.Failed
        }
      if (resolved is Model.InitializationStatus.Failed) {
        throw resolved.error
      }
    } finally {
      _uiState.update { it.copy(isInitializingAiModel = false) }
    }
  }

  private suspend fun translateSingleSegmentWithLlm(
    model: Model,
    sourceText: String,
    targetLanguage: Language,
    prevContext: String? = null,
    nextContext: String? = null,
  ): String =
    translatorMutex.withLock {
      withContext(inferenceDispatcher) {
        currentCoroutineContext().ensureActive()
        model.runtimeHelper.resetConversation(
          model = model,
          supportImage = false,
          supportAudio = false,
          systemInstruction = Contents.of(AudioTranslationPromptHelper.SYSTEM_INSTRUCTION),
        )
        currentCoroutineContext().ensureActive()

        val prompt =
          AudioTranslationPromptHelper.buildSegmentTranslationPrompt(
            text = sourceText,
            targetLanguage = targetLanguage,
            prevContext = prevContext,
            nextContext = nextContext,
          )
        val forcedSourceTag =
          _uiState.value.let { state ->
            if (state.asrLanguageControlMode == AsrLanguageControlMode.FORCED_SINGLE) {
              state.asrLanguageCode
            } else {
              null
            }
          }
        val completion = CompletableDeferred<String>()
        val rawBuilder = StringBuilder()

        model.runtimeHelper.runInference(
          model = model,
          input = prompt,
          extraContext =
            VoxNexusTranslationContext.create(
              sourceText = sourceText,
              targetLanguage = targetLanguage,
              sourceLanguageTag = forcedSourceTag,
            ),
          resultListener = { partialResult, done, _ ->
            if (partialResult.isNotEmpty()) {
              rawBuilder.append(partialResult)
            }
            if (done && !completion.isCompleted) {
              completion.complete(
                AudioTranslationPromptHelper.sanitizeOutput(
                  rawOutput = rawBuilder.toString(),
                  sourceText = sourceText,
                )
              )
            }
          },
          cleanUpListener = {
            if (!completion.isCompleted) {
              completion.complete(
                AudioTranslationPromptHelper.sanitizeOutput(
                  rawOutput = rawBuilder.toString(),
                  sourceText = sourceText,
                )
              )
            }
          },
          onError = { errorMsg ->
            if (!completion.isCompleted) {
              completion.completeExceptionally(IllegalStateException(errorMsg))
            }
          },
          coroutineScope = managerScope,
        )

        try {
          completion.await()
        } catch (e: CancellationException) {
          runCatching { model.runtimeHelper.stopResponse(model) }
          throw e
        }
      }
    }

  fun saveEditedSegment(
    segmentId: String,
    editedOriginalText: String,
    editedTranslatedText: String,
    updatedWordTimings: List<TranscriptWordTiming>? = null,
    retranslateAfterSave: Boolean = false,
  ) {
    val existing = _uiState.value.segments.firstOrNull { it.id == segmentId } ?: return
    val cleanOriginal = editedOriginalText.trim()
    val cleanTranslated = editedTranslatedText.trim()
    val originalChanged = cleanOriginal != existing.originalText.trim()
    val translatedChanged = cleanTranslated != existing.translatedText.trim()
    val markStale =
      when {
        retranslateAfterSave -> false
        translatedChanged -> false
        cleanTranslated.isNotBlank() && (originalChanged || existing.isTranslationStale) -> true
        else -> false
      }
    val resolvedTimings =
      when {
        cleanOriginal.isEmpty() -> emptyList()
        updatedWordTimings != null -> updatedWordTimings
        existing.safeWordTimings.isNotEmpty() ->
          TranscriptWordEditorHelper.realignAfterFreeTextEdit(existing, cleanOriginal).wordTimings
        else -> emptyList()
      }
    _uiState.update { current ->
      val updatedSegments =
        current.segments.map { seg ->
          if (seg.id == segmentId) {
            seg.copy(
              originalText = cleanOriginal,
              translatedText = cleanTranslated,
              isTranslating = false,
              isTranslationStale = markStale,
              translationError = null,
              wordTimings = resolvedTimings,
            )
          } else {
            seg
          }
        }
      current.copy(
        segments = updatedSegments,
        translationEnabled =
          current.translationEnabled || cleanTranslated.isNotBlank() || retranslateAfterSave,
        translatedSegmentCount = updatedSegments.count { it.translatedText.isNotBlank() },
      )
    }
    managerScope.launch { autoSaveCurrentSession() }
    if (retranslateAfterSave && cleanOriginal.isNotBlank()) {
      retranslateSegment(segmentId)
    }
  }

  fun cancelProcessing(saveHistory: Boolean = true) {
    pipelineJob?.cancel()
    translationJob?.cancel()
    cancelAllPerCardJobs()
    managerScope.launch { runCatching { activeAsrService?.cancelRecording() } }
    _uiState.update { current ->
      current.copy(
        phase =
          if (current.segments.isNotEmpty()) AudioTranscribePhase.CANCELLED
          else AudioTranscribePhase.IDLE,
        segments = current.segments.map { it.copy(isTranslating = false) },
      )
    }
    if (saveHistory) {
      managerScope.launch { autoSaveCurrentSession() }
    }
    onRunningStateChangedCallback(false)
    syncForegroundExecutionState()
  }

  /** Cancels any active foreground transcription/translation and/or video export work. */
  fun cancelAllForegroundWork() {
    val state = _uiState.value
    if (state.isBusy) {
      cancelProcessing(saveHistory = true)
    }
    if (state.isExportingSubtitledVideo) {
      cancelSubtitledVideoExport()
    }
  }

  private fun cancelAllPerCardJobs() {
    val keys = perCardTranslationJobs.keys.toList()
    for (key in keys) {
      perCardTranslationJobs.remove(key)?.cancel()
    }
  }

  private suspend fun autoSaveCurrentSession() {
    val state = _uiState.value
    val nonBlankSegments = state.segments.filter { it.originalText.isNotBlank() }
    if (nonBlankSegments.isEmpty()) return
    val sessionId =
      currentSessionId.ifBlank { UUID.randomUUID().toString().also { currentSessionId = it } }
    val startMs =
      currentSessionStartTimestampMs.takeIf { it > 0L }
        ?: System.currentTimeMillis().also { currentSessionStartTimestampMs = it }
    val title = LiveTranslateLanguageHelper.buildSessionTitle(nonBlankSegments.first().originalText)
    historyRepository.upsertSession(
      AudioTranscribeHistorySession(
        sessionId = sessionId,
        title = title,
        startTimestampMs = startMs,
        audioUri = state.selectedAudioUri,
        audioName = state.selectedAudioName,
        fileDurationMs = state.fileDurationMs,
        isVideoFile = state.isVideoFile,
        videoAspectRatio = state.videoAspectRatio,
        asrModelName = state.asrModelName,
        asrLanguageCode = state.asrLanguageCode,
        translationEnabled =
          state.translationEnabled || nonBlankSegments.any { it.translatedText.isNotBlank() },
        targetLanguageName = state.targetLanguage.name,
        segments = nonBlankSegments,
      )
    )
    _uiState.update { current ->
      if (current.activeSessionId == null) current.copy(activeSessionId = sessionId) else current
    }
  }

  private fun updateSegment(id: String, transform: (TranscriptSegment) -> TranscriptSegment) {
    _uiState.update { current ->
      current.copy(segments = current.segments.map { seg -> if (seg.id == id) transform(seg) else seg })
    }
  }

  fun buildExportContent(): String =
    SrtFormatter.formatTranscript(
      segments = _uiState.value.segments,
      mode = _uiState.value.srtExportMode,
      format = _uiState.value.exportFormat,
      audioFileName = _uiState.value.selectedAudioName,
    )

  fun suggestedExportFileName(): String =
    SrtFormatter.buildExportFileName(
      audioFileName = _uiState.value.selectedAudioName,
      format = _uiState.value.exportFormat,
    )

  suspend fun writeExportToUri(uri: Uri): Boolean =
    withContext(ioDispatcher) {
      runCatching {
        val content = buildExportContent()
        context.contentResolver.openOutputStream(uri)?.use { stream ->
          stream.write(content.toByteArray(Charsets.UTF_8))
          stream.flush()
        } ?: error("Failed to open output stream")
        true
      }.getOrElse { e ->
        Log.e(TAG, "Failed writing exported transcript file", e)
        false
      }
    }

  suspend fun createShareExportIntent(): Intent? =
    withContext(ioDispatcher) {
      runCatching {
        val content = buildExportContent()
        if (content.isBlank()) return@runCatching null
        val fileName = suggestedExportFileName()
        val mime = _uiState.value.exportFormat.shareMimeType
        val dir = File(context.cacheDir, "srt_exports").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        Intent(Intent.ACTION_SEND).apply {
          type = mime
          putExtra(Intent.EXTRA_STREAM, uri)
          putExtra(Intent.EXTRA_SUBJECT, fileName)
          clipData = ClipData.newUri(context.contentResolver, fileName, uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
      }.onFailure { error ->
        Log.w(TAG, "Failed creating share export intent", error)
      }.getOrNull()
    }

  private fun syncForegroundExecutionState() {
    val state = _uiState.value
    val active = state.isBusy || state.isExportingSubtitledVideo
    synchronized(wakeLockLock) {
      if (active) {
        val wl =
          activeWakeLock
            ?: (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
              ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AGGallery::AudioTranscribeJob")
              ?.apply { setReferenceCounted(false) }
              ?.also { activeWakeLock = it }
        if (wl != null && !wl.isHeld) {
          runCatching { wl.acquire(WAKE_LOCK_TIMEOUT_MS) }
        }
      } else {
        activeWakeLock?.let { wl ->
          if (wl.isHeld) {
            runCatching { wl.release() }
          }
        }
      }
    }
    if (active) {
      AudioTranscribeForegroundService.startOrSync(context)
    }
  }
}
