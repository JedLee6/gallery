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

package com.google.ai.edge.gallery.customtasks.livecaption.services

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjection
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionDisplayMode
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionEntry
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionFontSize
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionPhase
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionTranscriptTracker
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionTranslationPromptHelper
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionUiState
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatSilenceEndpointDetector
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVoiceClipRecorder
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.livetranslate.models.DispatchedStripResult
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveClauseCommitTrigger
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveClausePacingTracker
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
import com.google.ai.edge.gallery.customtasks.livetranslate.services.splitConfirmedAndInterim
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.asrRecordingErrorCause
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.defaultMainLanguage
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.mapEngineLocalesToLanguages
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toLocale
import com.google.ai.edge.gallery.data.ChatSessionRepository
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
import com.google.ai.edge.gallery.services.asr.AsrRecordingOptions
import com.google.ai.edge.gallery.services.asr.AsrService
import com.google.ai.edge.gallery.services.asr.AsrServiceError
import com.google.ai.edge.gallery.services.asr.AsrServiceProvider
import com.google.ai.edge.gallery.services.asr.AsrServiceStatus
import com.google.ai.edge.gallery.services.asr.AsrSessionSettings
import com.google.ai.edge.gallery.services.asr.AsrSettingsRepository
import com.google.ai.edge.gallery.services.asr.AsrUnavailabilityReason
import com.google.ai.edge.litertlm.Contents
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

private const val TAG = "AGLiveCaptionMgr"
private const val SILENCE_TICK_INTERVAL_MS = 50L
private const val ASR_RESTART_DELAY_MS = 200L
private const val MAX_STORED_CAPTION_ENTRIES = 200

/**
 * Process-scoped coordinator owning Audio Live Caption playback capture, continuous ASR streaming,
 * live sentence-by-sentence segmentation + 1.25s quiet-voice endpointing, streaming AI translation,
 * auto-saved history + audio clip recording, and overlay UI state.
 */
@Singleton
class LiveCaptionSessionManager
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  private val asrServiceProvider: AsrServiceProvider,
  private val asrSettingsRepository: AsrSettingsRepository,
  private val speechSelectionUseCase: SpeechSelectionUseCase,
  internal val chatSessionRepository: ChatSessionRepository,
  internal val historyMediaStore: LiveCaptionHistoryMediaStore,
  @param:IoDispatcher internal val ioDispatcher: CoroutineDispatcher,
  @param:DefaultDispatcher private val inferenceDispatcher: CoroutineDispatcher,
) {
  internal val sessionScope = CoroutineScope(SupervisorJob() + ioDispatcher)
  private val transcriptTracker = LiveCaptionTranscriptTracker()
  private val silenceEndpointDetector = LiveChatSilenceEndpointDetector()
  private val audioClipRecorder = LiveChatVoiceClipRecorder()
  private val sessionEpoch = AtomicLong(0L)
  private val utteranceGroupCounter = AtomicLong(1L)
  @Volatile private var activeUtteranceGroupId: Long = 1L
  private val activeSegmentDispatchedWords = AtomicInteger(0)
  @Volatile private var activeSegmentDispatchedPrefix: String = ""
  @Volatile private var lastRawCumulativeText: String = ""
  @Volatile private var lastRawConfirmedText: String = ""
  @Volatile private var lastRawInterimText: String = ""
  private val clausePacingTracker = LiveClausePacingTracker()
  private val pacingLock = Any()

  internal val sessionSaveMutex = Mutex()
  internal val deletedSessionIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
  internal val pendingAudioByEntryId = ConcurrentHashMap<String, Pair<String, Int>>()
  @Volatile internal var currentSessionIdInternal: String = UUID.randomUUID().toString()
  @Volatile internal var currentSessionStartTimestampMs: Long = 0L

  internal val _uiState =
    MutableStateFlow(
      LiveCaptionUiState(
        targetLanguage = defaultMainLanguage(),
        asrLanguageCode = asrSettingsRepository.selectedLanguageCode.value.ifBlank { "en-US" },
      )
    )
  val uiState: StateFlow<LiveCaptionUiState> = _uiState.asStateFlow()

  val isRunning: Boolean
    get() = _uiState.value.isBusy

  private var onInitializeAiModelCallback: (Model) -> Unit = {}
  private var hasInitializedHostSelection = false

  private var activeAsrService: AsrService? = null
  private var prepareAsrJob: Job? = null
  internal var historyObserverJob: Job? = null
  private var captureController: PlaybackAudioCaptureController? = null
  private var asrLoopJob: Job? = null
  private var amplitudeJob: Job? = null
  private var pauseFlushJob: Job? = null
  private var translationWorkerJob: Job? = null
  private var translationQueue: Channel<Pair<String, String>>? = null

  init {
    refreshPermissions()
    syncAsrEngineMetadata()
    observeLiveCaptionHistorySessions()
    sessionScope.launch {
      asrSettingsRepository.selectedModelId.collect {
        syncAsrEngineMetadata()
        prepareAsrEngine()
      }
    }
    sessionScope.launch {
      asrSettingsRepository.selectedLanguageCode.collect { code ->
        val trimmed = code.ifBlank { AsrDefaults.LANGUAGE_CODE }
        if (trimmed != _uiState.value.asrLanguageCode) {
          syncAsrEngineMetadata()
          prepareAsrEngine()
        }
      }
    }
  }

  fun refreshPermissions() {
    val hasRecordAudio =
      ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    val hasOverlay = Settings.canDrawOverlays(context)
    _uiState.update {
      it.copy(
        hasRecordAudioPermission = hasRecordAudio,
        hasOverlayPermission = hasOverlay,
      )
    }
  }

  fun registerHostContext(
    selectedModel: Model,
    availableAiModels: List<Model>,
    onInitializeAiModel: (Model) -> Unit,
  ) {
    onInitializeAiModelCallback = onInitializeAiModel
    refreshPermissions()
    _uiState.update { current ->
      val nextAiModel =
        when {
          !hasInitializedHostSelection && selectedModel.isLlm -> selectedModel
          selectedModel.isLlm && current.selectedAiModel?.name == selectedModel.name ->
            selectedModel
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
    if (status is Model.InitializationStatus.Initialized && _uiState.value.translationEnabled) {
      enqueueRecentUntranslatedEntries()
    }
  }

  fun onAsrLanguageSelected(language: Language) {
    onAsrLanguageCodeSelected(language.toLocale().toLanguageTag())
  }

  fun onAsrLanguageCodeSelected(languageCode: String) {
    asrSettingsRepository.setSelectedLanguageCode(languageCode)
    syncAsrEngineMetadata()
    prepareAsrEngine()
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
    } else if (enabled && modelToInit?.initStatusFlow?.value is Model.InitializationStatus.Initialized) {
      enqueueRecentUntranslatedEntries()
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
    } else if (model?.initStatusFlow?.value is Model.InitializationStatus.Initialized) {
      enqueueRecentUntranslatedEntries()
    }
  }

  fun onTargetLanguageSelected(language: Language) {
    _uiState.update { it.copy(targetLanguage = language) }
  }

  fun setOverlayOpacity(opacity: Float) {
    val clamped =
      opacity.coerceIn(
        LiveCaptionUiState.MIN_OVERLAY_OPACITY,
        LiveCaptionUiState.MAX_OVERLAY_OPACITY,
      )
    _uiState.update { it.copy(overlayOpacity = clamped) }
  }

  fun cycleOverlayOpacity() {
    val current = _uiState.value.overlayOpacity
    val next =
      when {
        current < 0.55f -> 0.74f
        current < 0.85f -> 0.90f
        else -> 0.45f
      }
    setOverlayOpacity(next)
  }

  fun setFontSize(fontSize: LiveCaptionFontSize) {
    _uiState.update { it.copy(fontSize = fontSize) }
  }

  fun cycleFontSize() {
    _uiState.update { it.copy(fontSize = it.fontSize.next()) }
  }

  fun setDisplayMode(mode: LiveCaptionDisplayMode) {
    _uiState.update { it.copy(displayMode = mode) }
    val state = _uiState.value
    if (
      mode == LiveCaptionDisplayMode.TRANSLATED_ONLY &&
        !state.translationEnabled &&
        state.selectedAiModel != null
    ) {
      onTranslationEnabledChanged(true)
    }
  }

  fun setFloatingWindowVisible(visible: Boolean) {
    _uiState.update { it.copy(isFloatingWindowVisible = visible) }
  }

  suspend fun loadHistoryAudio(path: String?): ByteArray? =
    withContext(ioDispatcher) { historyMediaStore.loadPcmAudio(path) }

  fun deleteHistorySession(sessionId: String) = deleteCaptionHistorySession(sessionId)

  fun clearAllHistory() = clearAllCaptionHistorySessions()

  fun clearCaptions() {
    transcriptTracker.resetForNewSegment()
    silenceEndpointDetector.reset()
    audioClipRecorder.reset()
    activeSegmentDispatchedWords.set(0)
    val nextGroup = allocateNextUtteranceGroup()
    if (!isRunning) {
      currentSessionIdInternal = UUID.randomUUID().toString()
      currentSessionStartTimestampMs = 0L
      pendingAudioByEntryId.clear()
    }
    _uiState.update {
      it.copy(
        entries = emptyList(),
        activeUtteranceGroupId = nextGroup,
        liveOriginalText = "",
        liveConfirmedText = "",
        liveInterimText = "",
        silenceEndpointStatus = SilenceEndpointStatus(),
      )
    }
  }

  fun dismissSpeechEngineError() {
    _uiState.update { it.copy(speechEngineError = null) }
  }

  fun prepareAsrEngine() {
    _uiState.update {
      it.copy(asrReadiness = SpeechEngineReadiness.WARMING, speechEngineError = null)
    }
    val previousJob = prepareAsrJob
    prepareAsrJob =
      sessionScope.launch {
        previousJob?.cancelAndJoin()
        val (service, errorCause) = prepareSelectedAsrService()
        if (service != null) {
          activeAsrService = service
          _uiState.update {
            it.copy(asrReadiness = SpeechEngineReadiness.READY, speechEngineError = null)
          }
          if (_uiState.value.phase == LiveCaptionPhase.CAPTURING && !_uiState.value.isPaused) {
            restartAsrStreamForSession(sessionEpoch.get())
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

  /**
   * Starts internal playback audio capture using [projection], prepares ASR + translation queue,
   * and emits live transcribed/translated captions.
   */
  internal suspend fun startWithMediaProjection(projection: MediaProjection): Boolean {
    val epoch = sessionEpoch.incrementAndGet()
    stopInternalResources()
    transcriptTracker.resetForNewSegment()
    silenceEndpointDetector.reset()
    audioClipRecorder.reset()
    synchronized(pacingLock) {
      activeSegmentDispatchedWords.set(0)
      activeSegmentDispatchedPrefix = ""
      lastRawCumulativeText = ""
      lastRawConfirmedText = ""
      lastRawInterimText = ""
      clausePacingTracker.reset()
    }
    pendingAudioByEntryId.clear()
    currentSessionIdInternal = UUID.randomUUID().toString()
    currentSessionStartTimestampMs = System.currentTimeMillis()
    val nextGroup = allocateNextUtteranceGroup()
    _uiState.update {
      it.copy(
        phase = LiveCaptionPhase.PREPARING,
        isPaused = false,
        isFloatingWindowVisible = true,
        audioLevel = 0f,
        entries = emptyList(),
        activeUtteranceGroupId = nextGroup,
        liveOriginalText = "",
        liveConfirmedText = "",
        liveInterimText = "",
        silenceEndpointStatus = SilenceEndpointStatus(),
        errorMessage = null,
        speechEngineError = null,
      )
    }

    val currentState = _uiState.value
    val modelToPrepare = currentState.selectedAiModel
    if (
      currentState.translationEnabled &&
        modelToPrepare != null &&
        (modelToPrepare.initStatusFlow.value is Model.InitializationStatus.Idle ||
          modelToPrepare.initStatusFlow.value is Model.InitializationStatus.Failed)
    ) {
      onInitializeAiModelCallback(modelToPrepare)
    }

    val controller =
      PlaybackAudioCaptureController(
        scope = sessionScope,
        ioDispatcher = ioDispatcher,
        onAmplitude = { level ->
          if (sessionEpoch.get() == epoch && _uiState.value.phase == LiveCaptionPhase.CAPTURING && !_uiState.value.isPaused) {
            val nowMs = SystemClock.elapsedRealtime()
            val hasPendingTranscript = _uiState.value.liveOriginalText.isNotBlank()
            val extended =
              silenceEndpointDetector.onAudioAmplitude(
                level = level,
                hasPendingTranscript = hasPendingTranscript,
                nowMs = nowMs,
              )
            val nextStatus =
              silenceEndpointDetector.status(
                hasPendingTranscript = hasPendingTranscript,
                isFinalizingAsr = false,
                nowMs = nowMs,
              )
            _uiState.update { cur ->
              cur.copy(
                audioLevel = level,
                silenceEndpointStatus =
                  if (hasPendingTranscript && cur.silenceEndpointStatus != nextStatus) nextStatus
                  else cur.silenceEndpointStatus,
              )
            }
            if (extended && hasPendingTranscript && pauseFlushJob?.isActive != true) {
              scheduleSilenceCountdown(epoch)
            }
          }
        },
        onPcmChunk = { bytes, lengthBytes, amplitude ->
          if (sessionEpoch.get() == epoch && _uiState.value.phase == LiveCaptionPhase.CAPTURING && !_uiState.value.isPaused) {
            audioClipRecorder.onAudioChunk(bytes, lengthBytes, amplitude)
          }
        },
        onProjectionStoppedBySystem = {
          if (sessionEpoch.get() == epoch) {
            sessionScope.launch { stopSession() }
            LiveCaptionForegroundService.stopService(context)
          }
        },
      )

    if (!controller.start(projection)) {
      _uiState.update {
        it.copy(
          phase = LiveCaptionPhase.ERROR,
          isFloatingWindowVisible = false,
          errorMessage = context.getString(R.string.livecaption_capture_error_unsupported),
        )
      }
      return false
    }
    captureController = controller

    prepareAsrJob?.join()
    val (service, errorCause) = prepareSelectedAsrService()
    if (service == null) {
      controller.stop()
      captureController = null
      _uiState.update {
        it.copy(
          phase = LiveCaptionPhase.ERROR,
          isFloatingWindowVisible = false,
          asrReadiness = SpeechEngineReadiness.ERROR,
          speechEngineError =
            SpeechEngineError(
              kind = SpeechEngineKind.SPEECH_RECOGNITION,
              cause = errorCause ?: SpeechEngineErrorCause.OTHER,
            ),
        )
      }
      return false
    }
    activeAsrService = service

    val txQueue = Channel<Pair<String, String>>(Channel.UNLIMITED)
    translationQueue = txQueue
    translationWorkerJob = sessionScope.launch { runTranslationWorker(epoch, txQueue) }

    _uiState.update {
      it.copy(
        phase = LiveCaptionPhase.CAPTURING,
        isPaused = false,
        isFloatingWindowVisible = true,
        asrReadiness = SpeechEngineReadiness.READY,
      )
    }

    restartAsrStreamForSession(epoch)
    return true
  }

  fun togglePause() {
    val state = _uiState.value
    if (state.phase != LiveCaptionPhase.CAPTURING) return
    val nextPaused = !state.isPaused
    _uiState.update { it.copy(isPaused = nextPaused, audioLevel = 0f) }
    captureController?.setPaused(nextPaused)
    if (nextPaused) {
      pauseFlushJob?.cancel()
      flushPendingLiveTail()
      asrLoopJob?.cancel()
      asrLoopJob = null
      sessionScope.launch { runCatching { activeAsrService?.cancelRecording() } }
    } else {
      restartAsrStreamForSession(sessionEpoch.get())
    }
  }

  suspend fun stopSession() {
    sessionEpoch.incrementAndGet()
    flushPendingLiveTail()
    stopInternalResources()
    autoSaveCurrentSession()
    _uiState.update {
      it.copy(
        phase = LiveCaptionPhase.IDLE,
        isPaused = false,
        isFloatingWindowVisible = false,
        audioLevel = 0f,
        liveOriginalText = "",
        liveConfirmedText = "",
        liveInterimText = "",
        silenceEndpointStatus = SilenceEndpointStatus(),
      )
    }
  }

  private fun restartAsrStreamForSession(epoch: Long) {
    asrLoopJob?.cancel()
    amplitudeJob?.cancel()
    asrLoopJob = sessionScope.launch { runContinuousAsrLoop(epoch) }
  }

  private suspend fun runContinuousAsrLoop(epoch: Long) {
    while (
      sessionEpoch.get() == epoch &&
        _uiState.value.phase == LiveCaptionPhase.CAPTURING &&
        !_uiState.value.isPaused &&
        currentCoroutineContext().isActive
    ) {
      val service = activeAsrService ?: prepareSelectedAsrService().first ?: break
      val controller = captureController ?: break
      transcriptTracker.resetForNewSegment()
      synchronized(pacingLock) {
        activeSegmentDispatchedWords.set(0)
        activeSegmentDispatchedPrefix = ""
        lastRawCumulativeText = ""
        lastRawConfirmedText = ""
        lastRawInterimText = ""
        clausePacingTracker.reset()
      }
      silenceEndpointDetector.reset()
      var sessionFailedFatal = false

      try {
        service
          .startRecording(
            AsrRecordingOptions(
              showInterimResults = true,
              enableEchoCancellation = false,
              enableContinuousVad = true,
              externalAudioSource = { controller.openPipeReader() },
            )
          )
          .catch { e ->
            if (sessionEpoch.get() != epoch || _uiState.value.isPaused) return@catch
            val error = e as? AsrServiceError ?: AsrServiceError.Unknown(e.message ?: "ASR error", e)
            if (error is AsrServiceError.NoSpeechDetected) {
              flushPendingLiveTail()
            } else {
              val engineType = _uiState.value.asrEngineType
              val installsPacks = AsrModelRegistry.metadataFor(engineType).installsLanguagePacks
              val cause = asrRecordingErrorCause(error, installsPacks)
              if (cause != null) {
                sessionFailedFatal = true
                _uiState.update {
                  it.copy(
                    phase = LiveCaptionPhase.ERROR,
                    asrReadiness = SpeechEngineReadiness.ERROR,
                    speechEngineError =
                      SpeechEngineError(SpeechEngineKind.SPEECH_RECOGNITION, cause),
                    errorMessage = e.message,
                  )
                }
              } else {
                Log.w(TAG, "Transient ASR error in Live Caption; restarting stream", e)
              }
            }
          }
          .collect { cumulativeText ->
            if (
              sessionEpoch.get() != epoch ||
                _uiState.value.phase != LiveCaptionPhase.CAPTURING ||
                _uiState.value.isPaused
            ) {
              return@collect
            }
            handleLiveTranscriptEmission(
              epoch = epoch,
              cumulativeText = cumulativeText,
              snapshot = service.currentTranscriptSnapshot.value,
            )
          }
      } catch (e: CancellationException) {
        withContext(NonCancellable) { runCatching { service.cancelRecording() } }
        throw e
      }

      if (sessionFailedFatal) {
        stopSession()
        LiveCaptionForegroundService.stopService(context)
        break
      }

      // Segment finished cleanly (for example System Speech utterance end or ASR restart); flush
      // remaining tail and re-attach seamlessly to the uninterrupted PlaybackAudioCapture stream.
      flushPendingLiveTail()
      delay(ASR_RESTART_DELAY_MS)
    }
  }

  private fun handleLiveTranscriptEmission(
    epoch: Long,
    cumulativeText: String,
    snapshot: com.google.ai.edge.gallery.services.asr.AsrTranscriptSnapshot,
  ) {
    val cleanCumulative = cumulativeText.trim()
    if (cleanCumulative.isEmpty()) return

    val (confirmed, interim) =
      splitConfirmedAndInterim(
        cleanUserText = cleanCumulative,
        rawConfirmedText = snapshot.finalText,
        rawInterimText = snapshot.interimText,
        ignoredPrefix = "",
      )

    val nowMs = SystemClock.elapsedRealtime()
    val completedSentences: List<String>
    val stripped: DispatchedStripResult
    synchronized(pacingLock) {
      lastRawCumulativeText = cleanCumulative
      lastRawConfirmedText = confirmed
      lastRawInterimText = interim

      var currentStrip =
        LiveTranslateSentenceStreamer.stripDispatchedPrefix(
          fullText = cleanCumulative,
          confirmedText = confirmed,
          interimText = interim,
          dispatchedPrefixText = activeSegmentDispatchedPrefix,
          dispatchedWordCount = activeSegmentDispatchedWords.get(),
        )

      completedSentences =
        LiveTranslateSentenceStreamer.extractCompletedSentences(
          remainingConfirmedText = currentStrip.remainingConfirmedText,
          remainingFullText = currentStrip.remainingFullText,
        )
      if (completedSentences.isNotEmpty()) {
        for (sentence in completedSentences) {
          activeSegmentDispatchedWords.addAndGet(LiveTranslateSentenceStreamer.countWords(sentence))
          activeSegmentDispatchedPrefix =
            LiveTranslateSentenceStreamer.joinClauses(listOf(activeSegmentDispatchedPrefix, sentence))
        }
        currentStrip =
          LiveTranslateSentenceStreamer.stripDispatchedPrefix(
            fullText = cleanCumulative,
            confirmedText = confirmed,
            interimText = interim,
            dispatchedPrefixText = activeSegmentDispatchedPrefix,
            dispatchedWordCount = activeSegmentDispatchedWords.get(),
          )
        clausePacingTracker.onImmediateClausesCommitted(
          remainingAfterCommit = currentStrip.remainingFullText,
          nowMs = nowMs,
        )
      }
      clausePacingTracker.onPendingTranscriptChanged(
        remainingFullText = currentStrip.remainingFullText,
        nowMs = nowMs,
      )
      stripped = currentStrip
    }

    val groupId = activeUtteranceGroupId
    if (completedSentences.isNotEmpty()) {
      for (sentence in completedSentences) {
        val sentenceAudio = audioClipRecorder.consumeUtterance()
        commitCaptionSegment(
          sourceText = sentence,
          audioPcm16 = sentenceAudio,
          utteranceGroupId = groupId,
        )
      }
    }

    val remainingFull = stripped.remainingFullText
    val hasGroupEntries = _uiState.value.entries.any { it.utteranceGroupId == groupId }
    val changed =
      when {
        remainingFull.isNotBlank() ->
          silenceEndpointDetector.onUserTranscriptUpdated(remainingFull, nowMs)
        completedSentences.isNotEmpty() || hasGroupEntries ->
          silenceEndpointDetector.onUserTranscriptUpdated(cleanCumulative, nowMs)
        else -> {
          silenceEndpointDetector.reset()
          false
        }
      }
    if (changed && (remainingFull.isNotBlank() || completedSentences.isNotEmpty())) {
      audioClipRecorder.markSpeechActivity()
    }
    val endpointStatus =
      silenceEndpointDetector.status(
        hasPendingTranscript = remainingFull.isNotBlank(),
        isFinalizingAsr = false,
        nowMs = nowMs,
      )

    _uiState.update {
      it.copy(
        liveOriginalText = remainingFull,
        liveConfirmedText = stripped.remainingConfirmedText,
        liveInterimText = stripped.remainingInterimText,
        silenceEndpointStatus = endpointStatus,
      )
    }

    if (remainingFull.isNotBlank() || hasGroupEntries || completedSentences.isNotEmpty()) {
      if (changed || pauseFlushJob?.isActive != true) {
        scheduleSilenceCountdown(epoch)
      }
    } else {
      pauseFlushJob?.cancel()
    }
  }

  private fun scheduleSilenceCountdown(epoch: Long) {
    pauseFlushJob?.cancel()
    pauseFlushJob =
      sessionScope.launch {
        while (
          sessionEpoch.get() == epoch &&
            _uiState.value.phase == LiveCaptionPhase.CAPTURING &&
            !_uiState.value.isPaused
        ) {
          val nowMs = SystemClock.elapsedRealtime()
          val state = _uiState.value
          val hasPendingText = state.liveOriginalText.isNotBlank()
          val groupId = state.activeUtteranceGroupId
          val hasGroupEntries = state.entries.any { it.utteranceGroupId == groupId }
          val hasPendingWork = hasPendingText || hasGroupEntries
          if (!hasPendingWork) {
            if (state.silenceEndpointStatus.phase != com.google.ai.edge.gallery.customtasks.livechat.models.LiveSpeechEndpointUiPhase.NONE) {
              _uiState.update { it.copy(silenceEndpointStatus = SilenceEndpointStatus()) }
            }
            return@launch
          }

          silenceEndpointDetector.onAudioAmplitude(
            level = state.audioLevel,
            hasPendingTranscript = true,
            nowMs = nowMs,
          )

          if (hasPendingText) {
            var forcedToCommit: Pair<LiveClauseCommitTrigger, List<String>>? = null
            var updatedStrip: DispatchedStripResult? = null
            synchronized(pacingLock) {
              val rawFull = lastRawCumulativeText.ifBlank { state.liveOriginalText }
              if (rawFull.isNotBlank()) {
                val rawConfirmed =
                  if (lastRawCumulativeText.isNotBlank()) lastRawConfirmedText
                  else state.liveConfirmedText
                val rawInterim =
                  if (lastRawCumulativeText.isNotBlank()) lastRawInterimText
                  else state.liveInterimText
                val currentStrip =
                  LiveTranslateSentenceStreamer.stripDispatchedPrefix(
                    fullText = rawFull,
                    confirmedText = rawConfirmed,
                    interimText = rawInterim,
                    dispatchedPrefixText = activeSegmentDispatchedPrefix,
                    dispatchedWordCount = activeSegmentDispatchedWords.get(),
                  )
                val quietDurationMs = silenceEndpointDetector.quietDurationMs(nowMs)
                val forced =
                  clausePacingTracker.evaluateForcedCommit(
                    remainingConfirmedText = currentStrip.remainingConfirmedText,
                    remainingFullText = currentStrip.remainingFullText,
                    quietDurationMs = quietDurationMs,
                    lastSpeechActivityMs = nowMs - quietDurationMs,
                    isFinalizingAsr = false,
                    nowMs = nowMs,
                  )
                if (forced != null) {
                  forcedToCommit = forced
                  for (clause in forced.second) {
                    activeSegmentDispatchedWords.addAndGet(
                      LiveTranslateSentenceStreamer.countWords(clause)
                    )
                    activeSegmentDispatchedPrefix =
                      LiveTranslateSentenceStreamer.joinClauses(
                        listOf(activeSegmentDispatchedPrefix, clause)
                      )
                  }
                  val nextStrip =
                    LiveTranslateSentenceStreamer.stripDispatchedPrefix(
                      fullText = rawFull,
                      confirmedText = rawConfirmed,
                      interimText = rawInterim,
                      dispatchedPrefixText = activeSegmentDispatchedPrefix,
                      dispatchedWordCount = activeSegmentDispatchedWords.get(),
                    )
                  clausePacingTracker.onImmediateClausesCommitted(
                    remainingAfterCommit = nextStrip.remainingFullText,
                    nowMs = nowMs,
                  )
                  updatedStrip = nextStrip
                }
              }
            }

            forcedToCommit?.let { (_, forcedClauses) ->
              for (clause in forcedClauses) {
                val clauseAudio = audioClipRecorder.consumeUtterance()
                commitCaptionSegment(
                  sourceText = clause,
                  audioPcm16 = clauseAudio,
                  utteranceGroupId = groupId,
                )
              }
              updatedStrip?.let { next ->
                _uiState.update {
                  it.copy(
                    liveOriginalText = next.remainingFullText,
                    liveConfirmedText = next.remainingConfirmedText,
                    liveInterimText = next.remainingInterimText,
                  )
                }
              }
            }
          }

          val currentState = _uiState.value
          val stillHasPendingText = currentState.liveOriginalText.isNotBlank()
          val status =
            silenceEndpointDetector.status(
              hasPendingTranscript = stillHasPendingText,
              isFinalizingAsr = false,
              nowMs = nowMs,
            )
          if (_uiState.value.silenceEndpointStatus != status) {
            _uiState.update { it.copy(silenceEndpointStatus = status) }
          }
          val remainingMs = silenceEndpointDetector.remainingDelayMs(nowMs)
          if (remainingMs <= 0L) break
          val clauseWakeMs =
            if (stillHasPendingText) {
              clausePacingTracker.nextWakeDelayMs(nowMs).let {
                if (it <= 0L) SILENCE_TICK_INTERVAL_MS else it
              }
            } else {
              SILENCE_TICK_INTERVAL_MS
            }
          delay(minOf(remainingMs, clauseWakeMs, SILENCE_TICK_INTERVAL_MS))
        }
        val state = _uiState.value
        val hasGroupEntries = state.entries.any { it.utteranceGroupId == state.activeUtteranceGroupId }
        if (
          sessionEpoch.get() == epoch &&
            state.phase == LiveCaptionPhase.CAPTURING &&
            !state.isPaused &&
            (state.liveOriginalText.isNotBlank() || hasGroupEntries)
        ) {
          flushPendingLiveTail()
        }
      }
  }

  private fun flushPendingLiveTail() {
    pauseFlushJob?.cancel()
    val tail = _uiState.value.liveOriginalText.trim()
    val finishingGroupId = activeUtteranceGroupId
    val hadGroupEntries = _uiState.value.entries.any { it.utteranceGroupId == finishingGroupId }
    val nextGroupId =
      if (tail.isNotEmpty() || hadGroupEntries) allocateNextUtteranceGroup()
      else finishingGroupId
    synchronized(pacingLock) {
      clausePacingTracker.reset()
      if (tail.isNotEmpty()) {
        activeSegmentDispatchedWords.addAndGet(LiveTranslateSentenceStreamer.countWords(tail))
        activeSegmentDispatchedPrefix =
          LiveTranslateSentenceStreamer.joinClauses(listOf(activeSegmentDispatchedPrefix, tail))
      }
    }
    silenceEndpointDetector.reset()
    _uiState.update {
      it.copy(
        activeUtteranceGroupId = nextGroupId,
        liveOriginalText = "",
        liveConfirmedText = "",
        liveInterimText = "",
        silenceEndpointStatus = SilenceEndpointStatus(),
      )
    }
    if (tail.isNotEmpty()) {
      val tailAudio = audioClipRecorder.consumeUtterance()
      commitCaptionSegment(
        sourceText = tail,
        audioPcm16 = tailAudio,
        utteranceGroupId = finishingGroupId,
      )
    }
  }

  private fun allocateNextUtteranceGroup(): Long {
    val next = utteranceGroupCounter.incrementAndGet()
    activeUtteranceGroupId = next
    return next
  }

  private fun commitCaptionSegment(
    sourceText: String,
    audioPcm16: ByteArray? = null,
    utteranceGroupId: Long = activeUtteranceGroupId,
  ) {
    val trimmed = sourceText.trim()
    if (trimmed.isEmpty()) return
    val state = _uiState.value
    val aiModel = state.selectedAiModel
    val shouldTranslate = state.translationEnabled && aiModel != null
    val sessionIdSnapshot = currentSessionIdInternal
    val entryId = UUID.randomUUID().toString()
    val newEntry =
      LiveCaptionEntry(
        id = entryId,
        sourceText = trimmed,
        isTranslating = shouldTranslate,
        timestampMs = System.currentTimeMillis(),
        utteranceGroupId = utteranceGroupId,
      )
    _uiState.update { cur ->
      val updated = (cur.entries + newEntry).takeLast(MAX_STORED_CAPTION_ENTRIES)
      cur.copy(entries = updated)
    }
    if (audioPcm16 != null && audioPcm16.size >= 2) {
      persistEntryAudioAndSave(
        sessionId = sessionIdSnapshot,
        entryId = entryId,
        pcmBytes = audioPcm16,
        sampleRateHz = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
      )
    } else {
      sessionScope.launch { autoSaveCurrentSession() }
    }
    if (shouldTranslate) {
      translationQueue?.trySend(entryId to trimmed)
    }
  }

  private fun enqueueRecentUntranslatedEntries() {
    val state = _uiState.value
    val aiModel = state.selectedAiModel ?: return
    if (!state.translationEnabled) return
    val queue = translationQueue ?: return
    val recentUntranslated =
      state.entries.filter {
        it.translatedText.isBlank() && !it.isTranslating && it.translationError == null
      }
    for (entry in recentUntranslated) {
      updateEntry(entry.id) { it.copy(isTranslating = true) }
      queue.trySend(entry.id to entry.sourceText)
    }
  }

  private suspend fun runTranslationWorker(epoch: Long, queue: Channel<Pair<String, String>>) {
    for ((entryId, sourceText) in queue) {
      if (sessionEpoch.get() != epoch) break
      val state = _uiState.value
      val model = state.selectedAiModel
      if (!state.translationEnabled || model == null) {
        updateEntry(entryId) { it.copy(isTranslating = false) }
        continue
      }
      if (model.initStatusFlow.value is Model.InitializationStatus.Initializing) {
        model.initStatusFlow.first { it !is Model.InitializationStatus.Initializing }
      }
      if (
        sessionEpoch.get() != epoch ||
          !_uiState.value.translationEnabled ||
          model.initStatusFlow.value !is Model.InitializationStatus.Initialized
      ) {
        updateEntry(entryId) { it.copy(isTranslating = false) }
        continue
      }
      val targetLang = _uiState.value.targetLanguage
      try {
        val translated =
          translateSegmentWithLlm(
            model = model,
            sourceText = sourceText,
            targetLanguage = targetLang,
            onPartialTranslation = { partial ->
              if (sessionEpoch.get() == epoch) {
                updateEntry(entryId) {
                  it.copy(translatedText = partial, isTranslating = true, translationError = null)
                }
              }
            },
          )
        updateEntry(entryId) {
          it.copy(translatedText = translated, isTranslating = false, translationError = null)
        }
        autoSaveCurrentSession()
      } catch (e: CancellationException) {
        updateEntry(entryId) { it.copy(isTranslating = false) }
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Live Caption segment translation failed", e)
        updateEntry(entryId) {
          it.copy(isTranslating = false, translationError = e.message ?: "Translation failed")
        }
        autoSaveCurrentSession()
      }
    }
  }

  private suspend fun translateSegmentWithLlm(
    model: Model,
    sourceText: String,
    targetLanguage: Language,
    onPartialTranslation: (String) -> Unit = {},
  ): String =
    withContext(inferenceDispatcher) {
      currentCoroutineContext().ensureActive()
      model.runtimeHelper.resetConversation(
        model = model,
        supportImage = false,
        supportAudio = false,
        systemInstruction = Contents.of(LiveCaptionTranslationPromptHelper.SYSTEM_INSTRUCTION),
      )
      currentCoroutineContext().ensureActive()

      val prompt = LiveCaptionTranslationPromptHelper.buildPrompt(sourceText, targetLanguage)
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
            val partialClean =
              LiveCaptionTranslationPromptHelper.sanitizeOutput(
                rawOutput = rawBuilder.toString(),
                sourceText = sourceText,
              )
            if (partialClean.isNotBlank()) {
              onPartialTranslation(partialClean)
            }
          }
          if (done && !completion.isCompleted) {
            completion.complete(
              LiveCaptionTranslationPromptHelper.sanitizeOutput(
                rawOutput = rawBuilder.toString(),
                sourceText = sourceText,
              )
            )
          }
        },
        cleanUpListener = {
          if (!completion.isCompleted) {
            completion.complete(
              LiveCaptionTranslationPromptHelper.sanitizeOutput(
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
        coroutineScope = sessionScope,
      )

      try {
        completion.await()
      } catch (e: CancellationException) {
        runCatching { model.runtimeHelper.stopResponse(model) }
        throw e
      }
    }

  private fun updateEntry(id: String, transform: (LiveCaptionEntry) -> LiveCaptionEntry) {
    _uiState.update { current ->
      current.copy(
        entries = current.entries.map { entry -> if (entry.id == id) transform(entry) else entry }
      )
    }
  }

  private suspend fun stopInternalResources() {
    pauseFlushJob?.cancel()
    pauseFlushJob = null
    amplitudeJob?.cancel()
    amplitudeJob = null
    asrLoopJob?.cancel()
    asrLoopJob = null
    translationQueue?.close()
    translationQueue = null
    translationWorkerJob?.cancel()
    translationWorkerJob = null
    runCatching { activeAsrService?.cancelRecording() }
    captureController?.stop()
    captureController = null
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
        asrLanguageCode = resolvedCode,
      )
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
          showInterimResults = true,
        )
      val prepared =
        asrServiceProvider.prepareServiceOrNull(engineType, settings.preparationConfig())
          ?: return null to SpeechEngineErrorCause.NOT_SUPPORTED
      prepared to null
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "ASR preparation failed for Audio Live Caption", e)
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
}
