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

package com.google.ai.edge.gallery.customtasks.audiotranscribe.viewmodels

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleColor
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleSettings
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleTextSize
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.FullscreenSubtitleVisibility
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtExportMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtFormatter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SubtitleSegmentSplitter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptExportFormat
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptViewMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptWordEditorHelper
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptWordTiming
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.normalizePlaybackSpeed
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.resolveActiveSubtitleSegment
import com.google.ai.edge.gallery.customtasks.audiotranscribe.services.AudioTranscribeHistoryRepository
import com.google.ai.edge.gallery.customtasks.audiotranscribe.services.FileAsrTranscriber
import com.google.ai.edge.gallery.customtasks.audiotranscribe.services.StreamingAudioFileDecoder
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.defaultMainLanguage
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.mapEngineLocalesToLanguages
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toLocale
import com.google.ai.edge.gallery.data.Model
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
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrEngineType
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import com.google.ai.edge.gallery.services.asr.AsrModelRegistry
import com.google.ai.edge.gallery.services.asr.AsrService
import com.google.ai.edge.gallery.services.asr.AsrServiceProvider
import com.google.ai.edge.gallery.services.asr.AsrServiceStatus
import com.google.ai.edge.gallery.services.asr.AsrSessionSettings
import com.google.ai.edge.gallery.customtasks.audiotranscribe.services.VideoSubtitleExporter
import com.google.ai.edge.gallery.services.asr.AsrSettingsRepository
import com.google.ai.edge.gallery.services.asr.AsrUnavailabilityReason
import com.google.ai.edge.litertlm.Contents
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "AGAudioTranscribeVM"
private const val PLAYBACK_TICK_MS = 60L
private const val SEGMENT_CHANNEL_CAPACITY = 4

/** Abstraction allowing a Compose video player ([ExoPlayer]) to drive transcript playback sync. */
interface TranscriptPlaybackController {
  val isPlaying: Boolean
  val currentPositionMs: Long
  fun play()
  fun pause()
  fun seekTo(positionMs: Long)
  fun setPlaybackSpeed(speed: Float) {}
}

@HiltViewModel
class AudioTranscribeTranslationViewModel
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
) : ViewModel() {

  private val _uiState =
    MutableStateFlow(
      AudioTranscribeTranslationUiState(
        targetLanguage = defaultMainLanguage(),
        asrLanguageCode = asrSettingsRepository.selectedLanguageCode.value.ifBlank { "en-US" },
      )
    )
  val uiState: StateFlow<AudioTranscribeTranslationUiState> = _uiState.asStateFlow()

  private var onInitializeAiModelCallback: (Model) -> Unit = {}
  private var onRunningStateChangedCallback: (Boolean) -> Unit = {}

  private var activeAsrService: AsrService? = null
  private var prepareAsrJob: Job? = null
  private var pipelineJob: Job? = null
  private var translationJob: Job? = null
  private var mediaPlayer: MediaPlayer? = null
  private var externalPlaybackController: TranscriptPlaybackController? = null
  private var playbackTickerJob: Job? = null
  private var quickSwitchResolveJob: Job? = null
  private var videoExportJob: Job? = null
  private var activeVideoExportToken: String? = null
  private var hasInitializedHostSelection = false
  private var currentSessionId: String = UUID.randomUUID().toString()
  private var currentSessionStartTimestampMs: Long = 0L

  init {
    viewModelScope.launch {
      historyRepository.ensureLoaded()
      historyRepository.sessions.collect { sessions ->
        _uiState.update { it.copy(historySessions = sessions) }
      }
    }
    viewModelScope.launch {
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
    viewModelScope.launch {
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
    val displayName =
      model?.displayName?.ifEmpty { model.name } ?: metadata.name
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
      viewModelScope.launch {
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
      viewModelScope.launch {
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

  fun onAsrLanguageSelected(language: Language) {
    onAsrLanguageCodeSelected(language.toLocale().toLanguageTag())
  }

  fun onAsrLanguageCodeSelected(languageCode: String) {
    asrSettingsRepository.setSelectedLanguageCode(languageCode)
    syncAsrEngineMetadata()
    prepareAsrEngine()
  }

  /** Switches active ASR to a language-forcing model (e.g., Granite Speech 5.0 2B ASR). */
  fun switchToForcingAsrModel(model: Model) {
    asrSettingsRepository.setSelectedModel(model)
    asrServiceProvider.releaseAll(except = asrSettingsRepository.selectedEngineType.value)
  }

  /** Switches active ASR to the built-in Android System speech recognizer. */
  fun switchToSystemDefaultAsr() {
    asrSettingsRepository.setSelectedEngineType(AsrEngineType.SYSTEM_DEFAULT)
    asrServiceProvider.releaseAll(except = AsrEngineType.SYSTEM_DEFAULT)
  }

  fun onTranslationEnabledChanged(enabled: Boolean) {
    _uiState.update { current ->
      val fallbackModel =
        current.selectedAiModel ?: current.availableAiModels.firstOrNull()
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

    // Pause active playback while encoding so MediaCodec hardware instances do not contend.
    externalPlaybackController?.let { controller ->
      if (runCatching { controller.isPlaying }.getOrDefault(false)) {
        runCatching { controller.pause() }
      }
    }
    pauseMediaPlayer()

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

    videoExportJob =
      viewModelScope.launch {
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
    viewModelScope.launch {
      historyRepository.deleteSession(sessionId)
      if (_uiState.value.activeSessionId == sessionId) {
        currentSessionId = UUID.randomUUID().toString()
        currentSessionStartTimestampMs = 0L
        _uiState.update { it.copy(activeSessionId = null) }
      }
    }
  }

  fun clearAllHistorySessions() {
    viewModelScope.launch {
      historyRepository.clearAll()
      currentSessionId = UUID.randomUUID().toString()
      currentSessionStartTimestampMs = 0L
      _uiState.update { it.copy(activeSessionId = null) }
    }
  }

  fun loadHistorySession(session: AudioTranscribeHistorySession) {
    cancelProcessing(saveHistory = false)
    releaseMediaPlayer()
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
    if (!session.isVideoFile && uriStr != null) {
      prepareMediaPlayer(Uri.parse(uriStr))
    }
  }

  fun onMediaPlaybackError() {
    _uiState.update { it.copy(isPlayingAudio = false, mediaPlaybackUnavailable = true) }
  }

  fun setUserScrolledUp(scrolledUp: Boolean) {
    _uiState.update { it.copy(isUserScrolledUp = scrolledUp) }
  }

  fun onAudioFileSelected(uri: Uri) {
    cancelProcessing()
    cancelSubtitledVideoExport()
    releaseMediaPlayer()
    runCatching {
      context.contentResolver.takePersistableUriPermission(
        uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION,
      )
    }
    viewModelScope.launch {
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
      if (!metadata.isVideo) {
        prepareMediaPlayer(uri)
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
    pauseMediaPlayer()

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

    pipelineJob =
      viewModelScope.launch {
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

          _uiState.update { it.copy(phase = AudioTranscribePhase.TRANSCRIBING) }
          val segmentChannel = Channel<AudioSpeechSegment>(SEGMENT_CHANNEL_CAPACITY)
          val totalDurationHint = _uiState.value.fileDurationMs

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

          var processedBlocks = 0
          var nextSegmentUiIndex = 0
          for (audioSeg in segmentChannel) {
            currentCoroutineContext().ensureActive()
            val transcription =
              try {
                fileAsrTranscriber.transcribeSegmentWithTimings(service, audioSeg.pcm16Bytes)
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
              processedBlocks += entries.size
              _uiState.update { current ->
                current.copy(
                  segments = current.segments + entries,
                  totalSegmentsDiscovered = processedBlocks,
                )
              }
              autoSaveCurrentSession()
            } else {
              processedBlocks++
              _uiState.update { it.copy(totalSegmentsDiscovered = processedBlocks) }
            }
          }
          producerJob.join()

          val latestState = _uiState.value
          if (
            latestState.translationEnabled &&
              latestState.selectedAiModel != null &&
              latestState.segments.isNotEmpty()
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
    translationJob =
      viewModelScope.launch {
        onRunningStateChangedCallback(true)
        try {
          translateExistingSegmentsInternal(
            aiModel = aiModel,
            targetLanguage = state.targetLanguage,
            forceAll = forceAll,
          )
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
        }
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
        translatedSegmentCount = if (forceAll) 0 else it.segments.count { s -> s.translatedText.isNotBlank() },
        errorMessage = null,
      )
    }

    ensureAiModelInitialized(aiModel)
    val segmentsSnapshot = _uiState.value.segments
    var completedCount = 0

    for (segment in segmentsSnapshot) {
      currentCoroutineContext().ensureActive()
      if (!forceAll && segment.translatedText.isNotBlank()) {
        completedCount++
        continue
      }
      updateSegment(segment.id) { it.copy(isTranslating = true, translationError = null) }
      try {
        val translated =
          translateSingleSegmentWithLlm(
            model = aiModel,
            sourceText = segment.originalText,
            targetLanguage = targetLanguage,
          )
        completedCount++
        updateSegment(segment.id) {
          it.copy(translatedText = translated, isTranslating = false, translationError = null)
        }
        val total = segmentsSnapshot.size.coerceAtLeast(1)
        _uiState.update {
          it.copy(
            translatedSegmentCount = completedCount,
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
        withContext(kotlinx.coroutines.Dispatchers.Main) { onInitializeAiModelCallback(model) }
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
  ): String =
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
        coroutineScope = viewModelScope,
      )

      try {
        completion.await()
      } catch (e: CancellationException) {
        runCatching { model.runtimeHelper.stopResponse(model) }
        throw e
      }
    }

  fun cancelProcessing(saveHistory: Boolean = true) {
    pipelineJob?.cancel()
    translationJob?.cancel()
    viewModelScope.launch {
      runCatching { activeAsrService?.cancelRecording() }
    }
    _uiState.update { current ->
      current.copy(
        phase =
          if (current.segments.isNotEmpty()) AudioTranscribePhase.CANCELLED
          else AudioTranscribePhase.IDLE,
        segments = current.segments.map { it.copy(isTranslating = false) },
      )
    }
    if (saveHistory) {
      viewModelScope.launch { autoSaveCurrentSession() }
    }
    onRunningStateChangedCallback(false)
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

  fun saveEditedSegment(
    segmentId: String,
    editedOriginalText: String,
    editedTranslatedText: String,
    updatedWordTimings: List<TranscriptWordTiming>? = null,
  ) {
    val existing = _uiState.value.segments.firstOrNull { it.id == segmentId } ?: return
    val cleanOriginal = editedOriginalText.trim()
    val cleanTranslated = editedTranslatedText.trim()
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
              translationError = null,
              wordTimings = resolvedTimings,
            )
          } else {
            seg
          }
        }
      current.copy(
        segments = updatedSegments,
        translatedSegmentCount = updatedSegments.count { it.translatedText.isNotBlank() },
      )
    }
    viewModelScope.launch { autoSaveCurrentSession() }
  }

  private fun updateSegment(id: String, transform: (TranscriptSegment) -> TranscriptSegment) {
    _uiState.update { current ->
      current.copy(
        segments =
          current.segments.map { seg ->
            if (seg.id == id) transform(seg) else seg
          }
      )
    }
  }

  private fun prepareMediaPlayer(uri: Uri) {
    viewModelScope.launch(ioDispatcher) {
      try {
        val player =
          MediaPlayer().apply {
            setDataSource(context, uri)
            prepare()
            setOnCompletionListener {
              playbackTickerJob?.cancel()
              _uiState.update { state ->
                state.copy(isPlayingAudio = false, playbackPositionMs = 0L, activeSegmentId = null)
              }
              runCatching { seekTo(0) }
            }
          }
        mediaPlayer = player
        val dur = player.duration.toLong().coerceAtLeast(0L)
        if (dur > 0L) {
          _uiState.update { it.copy(fileDurationMs = maxOf(it.fileDurationMs, dur)) }
        }
      } catch (e: Exception) {
        Log.w(TAG, "MediaPlayer failed to prepare for $uri", e)
        _uiState.update { it.copy(mediaPlaybackUnavailable = true) }
      }
    }
  }

  fun attachExternalPlaybackController(controller: TranscriptPlaybackController) {
    externalPlaybackController = controller
    runCatching { controller.setPlaybackSpeed(_uiState.value.playbackSpeed) }
    if (controller.isPlaying) {
      startExternalPlaybackTicker()
    }
  }

  fun detachExternalPlaybackController(controller: TranscriptPlaybackController) {
    if (externalPlaybackController === controller) {
      playbackTickerJob?.cancel()
      externalPlaybackController = null
    }
  }

  fun onExternalPlaybackStateChanged(
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long = 0L,
  ) {
    val activeId = findActiveSegmentId(positionMs, _uiState.value.segments)
    _uiState.update { state ->
      state.copy(
        isPlayingAudio = isPlaying,
        playbackPositionMs = positionMs.coerceAtLeast(0L),
        activeSegmentId = activeId,
        fileDurationMs = if (durationMs > 0L) maxOf(state.fileDurationMs, durationMs) else state.fileDurationMs,
      )
    }
    if (isPlaying) {
      if (playbackTickerJob?.isActive != true) {
        startExternalPlaybackTicker()
      }
    } else {
      playbackTickerJob?.cancel()
    }
  }

  private fun startExternalPlaybackTicker() {
    playbackTickerJob?.cancel()
    playbackTickerJob =
      viewModelScope.launch {
        while (isActive) {
          val controller = externalPlaybackController ?: break
          val playing = runCatching { controller.isPlaying }.getOrDefault(false)
          val pos = runCatching { controller.currentPositionMs }.getOrDefault(0L)
          val activeId = findActiveSegmentId(pos, _uiState.value.segments)
          _uiState.update {
            it.copy(
              playbackPositionMs = pos.coerceAtLeast(0L),
              activeSegmentId = activeId,
              isPlayingAudio = playing,
            )
          }
          if (!playing) break
          delay(PLAYBACK_TICK_MS)
        }
      }
  }

  fun togglePlayPause() {
    val external = externalPlaybackController
    if (external != null) {
      if (external.isPlaying) {
        external.pause()
      } else {
        external.play()
        startExternalPlaybackTicker()
      }
      return
    }
    val player = mediaPlayer ?: return
    if (player.isPlaying) {
      pauseMediaPlayer()
    } else {
      startMediaPlayer()
    }
  }

  fun onPlaybackSpeedChanged(speed: Float) {
    val normalized = normalizePlaybackSpeed(speed)
    _uiState.update { it.copy(playbackSpeed = normalized) }
    externalPlaybackController?.let { controller ->
      runCatching { controller.setPlaybackSpeed(normalized) }
    }
    mediaPlayer?.let { player ->
      if (runCatching { player.isPlaying }.getOrDefault(false)) {
        applyMediaPlayerSpeed(player, normalized)
      }
    }
  }

  private fun applyMediaPlayerSpeed(player: MediaPlayer, speed: Float) {
    runCatching {
      val activeSpeed = runCatching { player.playbackParams.speed }.getOrDefault(1.0f)
      if (kotlin.math.abs(activeSpeed - speed) > 0.01f) {
        player.playbackParams = player.playbackParams.setSpeed(speed)
      }
    }
  }

  private fun startMediaPlayer() {
    val player = mediaPlayer ?: return
    runCatching {
      player.start()
      applyMediaPlayerSpeed(player, _uiState.value.playbackSpeed)
    }
    _uiState.update { it.copy(isPlayingAudio = true) }
    playbackTickerJob?.cancel()
    playbackTickerJob =
      viewModelScope.launch {
        while (isActive) {
          val pos = runCatching { player.currentPosition.toLong() }.getOrDefault(0L)
          val activeId = findActiveSegmentId(pos, _uiState.value.segments)
          _uiState.update {
            it.copy(
              playbackPositionMs = pos,
              activeSegmentId = activeId,
              isPlayingAudio = runCatching { player.isPlaying }.getOrDefault(false),
            )
          }
          if (!runCatching { player.isPlaying }.getOrDefault(false)) break
          delay(PLAYBACK_TICK_MS)
        }
      }
  }

  private fun pauseMediaPlayer() {
    playbackTickerJob?.cancel()
    mediaPlayer?.let { player ->
      if (runCatching { player.isPlaying }.getOrDefault(false)) {
        runCatching { player.pause() }
      }
    }
    _uiState.update { it.copy(isPlayingAudio = false) }
  }

  fun seekTo(positionMs: Long) {
    val clamped = positionMs.coerceIn(0L, _uiState.value.fileDurationMs.coerceAtLeast(0L))
    val external = externalPlaybackController
    if (external != null) {
      external.seekTo(clamped)
      val activeId = findActiveSegmentId(clamped, _uiState.value.segments)
      _uiState.update { it.copy(playbackPositionMs = clamped, activeSegmentId = activeId) }
      return
    }
    val player = mediaPlayer ?: return
    runCatching { player.seekTo(clamped.toInt()) }
    val activeId = findActiveSegmentId(clamped, _uiState.value.segments)
    _uiState.update { it.copy(playbackPositionMs = clamped, activeSegmentId = activeId) }
  }

  fun seekRelative(deltaMs: Long) {
    seekTo(_uiState.value.playbackPositionMs + deltaMs)
  }

  fun onSegmentClicked(segment: TranscriptSegment) {
    seekTo(segment.startMs)
    val external = externalPlaybackController
    if (external != null) {
      if (!external.isPlaying) {
        external.play()
        startExternalPlaybackTicker()
      }
      return
    }
    if (mediaPlayer != null && !_uiState.value.isPlayingAudio) {
      startMediaPlayer()
    }
  }

  private fun findActiveSegmentId(posMs: Long, segments: List<TranscriptSegment>): String? =
    resolveActiveSubtitleSegment(posMs, segments)?.id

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

  fun currentExportMimeType(): String = _uiState.value.exportFormat.mimeType

  fun buildSrtContent(): String =
    SrtFormatter.formatSrt(_uiState.value.segments, _uiState.value.srtExportMode)

  fun suggestedSrtFileName(): String =
    SrtFormatter.buildSrtFileName(_uiState.value.selectedAudioName)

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

  suspend fun writeSrtToUri(uri: Uri): Boolean = writeExportToUri(uri)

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

  suspend fun createShareSrtIntent(): Intent? = createShareExportIntent()

  private fun releaseMediaPlayer() {
    playbackTickerJob?.cancel()
    mediaPlayer?.let { player ->
      runCatching { if (player.isPlaying) player.stop() }
      runCatching { player.release() }
    }
    mediaPlayer = null
  }

  override fun onCleared() {
    super.onCleared()
    pipelineJob?.cancel()
    translationJob?.cancel()
    prepareAsrJob?.cancel()
    videoExportJob?.cancel()
    releaseMediaPlayer()
    onRunningStateChangedCallback(false)
  }
}
