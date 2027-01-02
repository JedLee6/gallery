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

package com.google.ai.edge.gallery.customtasks.livechat.viewmodels

import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import androidx.core.graphics.scale
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.DEFAULT_LIVE_CHAT_SYSTEM_PROMPT
import com.google.ai.edge.gallery.customtasks.livechat.models.LIVE_CHAT_GREETING_RES_IDS
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatAcousticBargeInDetector
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatAudioRoutePreference
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatBargeInSensitivity
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatGreetingPicker
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatLanguageFormatter
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatPcmClipBuffer
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatPreferencesStore
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatScreenShareHelper
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatSilenceEndpointDetector
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTtsSegment
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTurn
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatUiState
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVisionAttachmentSource
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVoiceClipRecorder
import com.google.ai.edge.gallery.customtasks.livechat.models.normalizeLiveChatTtsSpeed
import com.google.ai.edge.gallery.customtasks.livechat.models.withMicMuted
import com.google.ai.edge.gallery.customtasks.livechat.models.withMicUnmuted
import com.google.ai.edge.gallery.customtasks.livechat.services.LIVE_TTS_SAMPLE_RATE_HZ
import com.google.ai.edge.gallery.customtasks.livechat.services.LiveChatAudioSessionController
import com.google.ai.edge.gallery.customtasks.livechat.services.LiveChatHistoryMediaStore
import com.google.ai.edge.gallery.customtasks.livechat.services.LiveChatPcmAudioPlayer
import com.google.ai.edge.gallery.customtasks.livechat.services.LiveChatScreenShareController
import com.google.ai.edge.gallery.customtasks.livechat.services.POST_TTS_ECHO_TAIL_MS
import com.google.ai.edge.gallery.customtasks.livechat.services.cancelAsrListening
import com.google.ai.edge.gallery.customtasks.livechat.services.enqueueTtsSegment
import com.google.ai.edge.gallery.customtasks.livechat.services.finishStreamingTts
import com.google.ai.edge.gallery.customtasks.livechat.services.isAsrRecordingOrPending
import com.google.ai.edge.gallery.customtasks.livechat.services.prepareAsrEngine
import com.google.ai.edge.gallery.customtasks.livechat.services.prepareTtsEngine
import com.google.ai.edge.gallery.customtasks.livechat.services.prepareTtsEngineIfEvicted
import com.google.ai.edge.gallery.customtasks.livechat.services.releaseTtsAudioAfterStop
import com.google.ai.edge.gallery.customtasks.livechat.services.replayActiveTurnAudioOrSpeech
import com.google.ai.edge.gallery.customtasks.livechat.services.replayHistoryTurnSpeech
import com.google.ai.edge.gallery.customtasks.livechat.services.resetAsrSegmentAfterEchoIfIdle
import com.google.ai.edge.gallery.customtasks.livechat.services.scheduleSilenceAutoSubmit
import com.google.ai.edge.gallery.customtasks.livechat.services.startContinuousAsrListening
import com.google.ai.edge.gallery.customtasks.livechat.services.startStreamingTts
import com.google.ai.edge.gallery.customtasks.livechat.services.stopActiveTurnReplay
import com.google.ai.edge.gallery.customtasks.livechat.services.stopAsrForTurnSubmission
import com.google.ai.edge.gallery.customtasks.livechat.services.stopHistorySpeechReplay
import com.google.ai.edge.gallery.customtasks.livechat.services.stopTtsPlayback
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.mapEngineLocalesToLanguages
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toLocale
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.services.PreparedTtsKeys
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.data.ChatSessionRepository
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.SpeechEngineKind
import com.google.ai.edge.gallery.data.TtsVoice
import com.google.ai.edge.gallery.data.supplementary.SpeechSelectionUseCase
import com.google.ai.edge.gallery.di.ApplicationScope
import com.google.ai.edge.gallery.di.DefaultDispatcher
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.proto.ChatSessionProto
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.runtime.EXTRA_CONTEXT_MULTI_TURN_VISION_SESSION
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrEngineType
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import com.google.ai.edge.gallery.services.asr.AsrModelRegistry
import com.google.ai.edge.gallery.services.asr.AsrService
import com.google.ai.edge.gallery.services.asr.AsrServiceProvider
import com.google.ai.edge.gallery.services.asr.AsrSettingsRepository
import com.google.ai.edge.gallery.services.asr.LiveChatEchoCancellationBridge
import com.google.ai.edge.gallery.services.tts.TtsModelIdentifier
import com.google.ai.edge.gallery.services.tts.TtsOutput
import com.google.ai.edge.gallery.services.tts.TtsServiceProvider
import com.google.ai.edge.gallery.services.tts.TtsSettingsRepository
import com.google.ai.edge.gallery.services.tts.TtsTextNormalizer
import com.google.ai.edge.litertlm.Contents
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.languageid.LanguageIdentifier
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val TAG = "AGLiveChatViewModel"
internal const val BARGE_IN_DUCK_CONFIRM_WINDOW_MS = 400L
internal const val BARGE_IN_DUCK_VOLUME_GAIN = 0.2f
private const val CAMERA_FRAME_WAIT_TIMEOUT_MS = 800L
private const val MAX_RETAINED_TURN_THUMBNAILS = 12

@HiltViewModel
class LiveChatViewModel
@Inject
constructor(
  internal val preferencesStore: LiveChatPreferencesStore,
  internal val asrServiceProvider: AsrServiceProvider,
  internal val ttsServiceProvider: TtsServiceProvider,
  internal val asrSettingsRepository: AsrSettingsRepository,
  internal val ttsSettingsRepository: TtsSettingsRepository,
  internal val speechSelectionUseCase: SpeechSelectionUseCase,
  internal val chatSessionRepository: ChatSessionRepository,
  internal val historyMediaStore: LiveChatHistoryMediaStore,
  internal val pcmAudioPlayer: LiveChatPcmAudioPlayer,
  internal val audioSessionController: LiveChatAudioSessionController,
  internal val screenShareController: LiveChatScreenShareController,
  @param:DefaultDispatcher internal val inferenceDispatcher: CoroutineDispatcher,
  @param:IoDispatcher internal val ioDispatcher: CoroutineDispatcher,
  @param:ApplicationScope
  internal val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
) : ViewModel() {

  internal val _uiState =
    MutableStateFlow(
      LiveChatUiState(
        isHardwareAecSupported = audioSessionController.isHardwareAecSupported,
        silenceThresholdMs = preferencesStore.getSilenceThresholdMs(),
        bargeInSensitivity = preferencesStore.getBargeInSensitivity(),
        ttsSpeed = preferencesStore.getTtsSpeed(),
        audioRouteState = audioSessionController.audioRouteState.value,
      )
    )
  val uiState: StateFlow<LiveChatUiState> = _uiState.asStateFlow()

  internal fun updateUiState(transform: (LiveChatUiState) -> LiveChatUiState) {
    _uiState.update(transform)
  }

  private val _systemPromptOverride =
    MutableStateFlow(preferencesStore.getSystemPromptOverride())
  val systemPromptOverride: StateFlow<String?> = _systemPromptOverride.asStateFlow()

  val selectedAsrModelID: StateFlow<String>
    get() = asrSettingsRepository.selectedModelId

  internal val selectedAsrEngineType: AsrEngineType?
    get() = AsrModelRegistry.resolveEngineType(selectedAsrModelID.value)

  val selectedTtsModelID: StateFlow<String>
    get() = ttsSettingsRepository.selectedTtsModelID

  val historySessions: StateFlow<List<ChatSessionProto>> =
    chatSessionRepository.chatSessions
      .map { sessions ->
        sessions
          .filter { it.taskId == BuiltInTaskId.LLM_LIVE_CHAT }
          .sortedByDescending { it.timestampMs }
      }
      .stateIn(scope = viewModelScope, started = SharingStarted.Eagerly, initialValue = emptyList())

  internal val sessionEpoch = AtomicLong(0L)
  internal var activeInferenceJob: Job? = null
  @Volatile internal var activeInferenceModel: Model? = null
  @Volatile internal var latestKnownModel: Model? = null
  @Volatile internal var isConversationInitialized: Boolean = false
  @Volatile internal var activeSessionModelName: String? = null
  @Volatile internal var activeSessionModelInstance: Any? = null
  @Volatile internal var activeSystemPromptText: String? = null
  @Volatile internal var activeConversationTurnCount: Int = 0
  @Volatile internal var activePrewarmJob: Job? = null

  internal val sessionSaveMutex = Mutex()
  internal val deletedSessionIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
  @Volatile internal var currentSessionIdInternal: String = UUID.randomUUID().toString()
  @Volatile internal var currentSessionStartTimestampMs: Long = 0L

  internal var prepareAsrJob: Job? = null
  internal var prepareTtsJob: Job? = null
  internal var activeAsrService: AsrService? = null
  internal var asrRecordingJob: Job? = null
  internal var asrAmplitudeJob: Job? = null
  internal var silenceSubmitJob: Job? = null
  internal var postTtsEchoResetJob: Job? = null
  internal var bargeInDuckJob: Job? = null
  internal val silenceEndpointDetector =
    LiveChatSilenceEndpointDetector(silenceThresholdMs = preferencesStore.getSilenceThresholdMs())
  internal val acousticBargeInDetector =
    LiveChatAcousticBargeInDetector(initialSensitivity = preferencesStore.getBargeInSensitivity())
  internal val voiceClipRecorder = LiveChatVoiceClipRecorder()
  internal val ttsPcmClipBuffer = LiveChatPcmClipBuffer()
  internal val pendingTurnAudioById = ConcurrentHashMap<String, Pair<String, Int>>()
  @Volatile internal var activeRunAssistantTurnId: String? = null
  @Volatile internal var activeTtsCaptureSessionId: String? = null
  @Volatile internal var activeTtsCaptureTurnId: String? = null
  internal val asrSessionEpoch = AtomicLong(0L)
  @Volatile internal var isStoppingAsr: Boolean = false
  @Volatile internal var confirmedAsrTranscript: String = ""
  @Volatile internal var latestRawAsrTranscript: String = ""
  @Volatile internal var ignoredEchoPrefix: String = ""
  @Volatile internal var latestDetectedAsrLanguageCode: String? = null
  @Volatile internal var lastSubmittedAsrDetectedLanguageCode: String? = null

  internal var ttsPlaybackJob: Job? = null
  internal var ttsStopJob: Job? = null
  internal var ttsChannel: Channel<LiveChatTtsSegment>? = null
  internal val ttsPlaybackEpoch = AtomicLong(0L)
  internal val preparedTtsKeys = PreparedTtsKeys()
  internal val ttsServiceConnectionLostModelId = AtomicReference<String?>(null)
  @Volatile internal var lastTtsEndedAtMs: Long = 0L
  internal val recentSpokenTtsLock = Any()
  internal val recentSpokenTtsBuilder = StringBuilder()
  internal val languageIdentifierLazy: Lazy<LanguageIdentifier> = lazy {
    LanguageIdentification.getClient(
      LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.15f).build()
    )
  }

  private val latestCameraBitmapRef = AtomicReference<Bitmap?>(null)
  private val pendingCameraFrameDeferred = AtomicReference<CompletableDeferred<Bitmap?>?>(null)
  private var onRunningStateChangedCallback: (Boolean) -> Unit = {}
  @Volatile private var entryGreetingPlayed: Boolean = false
  @Volatile private var isAwaitingScreenShareConsent: Boolean = false
  @Volatile private var isAppInForegroundInternal: Boolean = true

  init {
    pcmAudioPlayer.setPlaybackSpeed(preferencesStore.getTtsSpeed())
    audioSessionController.setAudioRoutePreference(preferencesStore.getAudioRoutePreference())
    screenShareController.setAppInForeground(true)
    screenShareController.registerCallbacks(
      onToggleMic = { toggleMicActive() },
      onInterruptOrSendNow = { interruptOrSendNow() },
      onStopScreenShare = {
        _uiState.update {
          it.copy(
            isScreenShareEnabled = false,
            latestScreenCapturePreview = null,
          )
        }
        if (!isAppInForegroundInternal && _uiState.value.isLiveSessionActive) {
          pauseLiveSession()
        }
      },
    )
    viewModelScope.launch {
      screenShareController.isScreenShareActive.collect { active ->
        _uiState.update {
          it.copy(
            isScreenShareEnabled = active,
            hasOverlayPermission = screenShareController.hasOverlayPermission(),
            latestScreenCapturePreview = if (active) it.latestScreenCapturePreview else null,
          )
        }
      }
    }
    viewModelScope.launch {
      screenShareController.latestPreviewBitmap.collect { preview ->
        if (_uiState.value.isScreenShareEnabled) {
          _uiState.update { it.copy(latestScreenCapturePreview = preview) }
        }
      }
    }
    viewModelScope.launch {
      _uiState
        .map { state ->
          listOf(
            state.phase,
            state.isLiveSessionActive,
            state.isSpeakingTts,
            state.isRunningInference,
            state.audioLevel,
          )
        }
        .distinctUntilChanged()
        .collect {
          val state = _uiState.value
          screenShareController.updateVoiceSessionState(
            phase = state.phase,
            isLiveSessionActive = state.isLiveSessionActive,
            isSpeakingTts = state.isSpeakingTts,
            isRunningInference = state.isRunningInference,
            audioLevel = state.audioLevel,
          )
        }
    }
    viewModelScope.launch {
      combine(
          asrSettingsRepository.selectedModelId,
          asrSettingsRepository.selectedLanguageCode,
          AsrModelRegistry.allowlistModelsFlow,
        ) { modelId, lang, _ ->
          modelId to lang
        }
        .distinctUntilChanged()
        .collect {
          syncAsrLanguageMetadata()
          prepareAsrEngine()
        }
    }
    viewModelScope.launch {
      combine(
          ttsSettingsRepository.selectedTtsModelID,
          ttsSettingsRepository.selectedTtsVoice,
          ttsSettingsRepository.selectedLanguageCode,
        ) { modelId, voice, lang ->
          Triple(modelId, voice, lang)
        }
        .distinctUntilChanged()
        .collect {
          syncTtsControlsMetadata()
          prepareTtsEngine()
        }
    }
    viewModelScope.launch {
      audioSessionController.audioRouteState.collect { routeState ->
        _uiState.update { it.copy(audioRouteState = routeState) }
      }
    }
    syncTtsControlsMetadata()
  }

  private fun syncTtsControlsMetadata() {
    val rawEngineId = ttsSettingsRepository.selectedTtsModelID.value.ifEmpty { TtsModelIdentifier.ANDROID_NATIVE }
    val effectiveEngineId =
      if (TtsModelIdentifier.isSystemEngine(rawEngineId)) TtsModelIdentifier.ANDROID_NATIVE
      else rawEngineId
    val matchingModel = speechSelectionUseCase.ttsModelFor(effectiveEngineId)
    val service = ttsServiceProvider.serviceOrNull(forModelId = effectiveEngineId)
    val selectedLang =
      ttsSettingsRepository.selectedLanguageCode.value.ifBlank { Locale.getDefault().toLanguageTag() }
    val rawVoices =
      ttsSettingsRepository
        .getAvailableVoicesForEngine(effectiveEngineId, listOfNotNull(matchingModel))
        .filter { it.id != TtsSettingsRepository.DEFAULT_SYSTEM_VOICE && it.id.isNotBlank() }
    val filteredVoices = ttsSettingsRepository.filterVoicesForLanguage(rawVoices, selectedLang)
    val orderedVoices =
      if (filteredVoices.isNotEmpty()) {
        filteredVoices + rawVoices.filter { v -> filteredVoices.none { it.id == v.id } }
      } else {
        rawVoices
      }
    val autoVoice =
      TtsVoice(
        id = "",
        displayName = preferencesStore.getString(R.string.tts_feature_voice_auto),
        locale = selectedLang,
      )
    val savedVoice = ttsSettingsRepository.selectedTtsVoice.value
    val resolvedVoiceId =
      if (savedVoice == TtsSettingsRepository.DEFAULT_SYSTEM_VOICE || savedVoice.isBlank()) {
        ""
      } else if (orderedVoices.any { it.id == savedVoice }) {
        savedVoice
      } else {
        savedVoice
      }
    val supportsSpeed = service?.supportsSpeedControl != false
    _uiState.update {
      it.copy(
        availableTtsVoices = listOf(autoVoice) + orderedVoices,
        selectedTtsVoiceId = resolvedVoiceId,
        ttsSupportsSpeedControl = supportsSpeed,
      )
    }
  }

  fun setSilenceThresholdMs(thresholdMs: Long) {
    val clamped = LiveChatSilenceEndpointDetector.clampThresholdMs(thresholdMs)
    preferencesStore.saveSilenceThresholdMs(clamped)
    silenceEndpointDetector.setSilenceThresholdMs(clamped)
    val nowMs = android.os.SystemClock.elapsedRealtime()
    val state = _uiState.value
    val nextStatus =
      if (state.liveTranscript.isNotBlank()) {
        silenceEndpointDetector.status(
          hasPendingTranscript = true,
          isFinalizingAsr = isStoppingAsr,
          nowMs = nowMs,
        )
      } else {
        state.silenceEndpointStatus.copy(totalMs = clamped)
      }
    _uiState.update {
      it.copy(silenceThresholdMs = clamped, silenceEndpointStatus = nextStatus)
    }
  }

  fun setBargeInSensitivity(sensitivity: LiveChatBargeInSensitivity) {
    preferencesStore.saveBargeInSensitivity(sensitivity)
    acousticBargeInDetector.setSensitivity(sensitivity)
    _uiState.update { it.copy(bargeInSensitivity = sensitivity) }
  }

  fun setTtsSpeed(speed: Float) {
    val normalized = normalizeLiveChatTtsSpeed(speed)
    preferencesStore.saveTtsSpeed(normalized)
    pcmAudioPlayer.setPlaybackSpeed(normalized)
    _uiState.update { it.copy(ttsSpeed = normalized) }
  }

  fun setTtsVoice(voiceId: String) {
    val nextPref =
      if (voiceId.isBlank()) TtsSettingsRepository.DEFAULT_SYSTEM_VOICE else voiceId
    ttsSettingsRepository.setSelectedTtsVoice(nextPref)
    _uiState.update { it.copy(selectedTtsVoiceId = voiceId) }
  }

  fun setAudioRoutePreference(preference: LiveChatAudioRoutePreference) {
    preferencesStore.saveAudioRoutePreference(preference)
    audioSessionController.setAudioRoutePreference(preference)
    _uiState.update { it.copy(audioRouteState = audioSessionController.audioRouteState.value) }
  }

  fun setAsrLanguageCode(languageCode: String) {
    val prev = asrSettingsRepository.selectedLanguageCode.value
    asrSettingsRepository.setSelectedLanguageCode(languageCode)
    syncAsrLanguageMetadata()
    if (
      prev != languageCode &&
        _uiState.value.isLiveSessionActive &&
        _uiState.value.asrLanguageControlMode == AsrLanguageControlMode.FORCED_SINGLE
    ) {
      viewModelScope.launch {
        cancelAsrListening()
        prepareAsrJob?.join()
        if (_uiState.value.isLiveSessionActive) {
          startContinuousAsrListening(clearTranscript = false)
        }
      }
    }
  }

  private fun syncAsrLanguageMetadata() {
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
    val languages =
      if (controlMode == AsrLanguageControlMode.AUTO_DETECT_ONLY || localeTags.isEmpty()) {
        emptyList()
      } else {
        mapEngineLocalesToLanguages(localeTags)
      }
    val rawCode = asrSettingsRepository.selectedLanguageCode.value
    val resolvedCode =
      when {
        controlMode == AsrLanguageControlMode.AUTO_OR_FORCED &&
          AsrDefaults.isAutoDetectLanguageCode(rawCode) -> AsrDefaults.AUTO_DETECT_LANGUAGE_CODE
        controlMode == AsrLanguageControlMode.FORCED_SINGLE &&
          AsrDefaults.isAutoDetectLanguageCode(rawCode) ->
          languages.firstOrNull()?.toLocale()?.toLanguageTag() ?: AsrDefaults.LANGUAGE_CODE
        else -> rawCode.ifBlank { AsrDefaults.LANGUAGE_CODE }
      }
    _uiState.update {
      it.copy(
        asrModelDisplayName = displayName,
        asrLanguageCode = resolvedCode,
        asrLanguageControlMode = controlMode,
        availableAsrLanguages = languages,
      )
    }
  }

  fun setRunningStateCallback(callback: (Boolean) -> Unit) {
    onRunningStateChangedCallback = callback
  }

  fun updateLatestCameraBitmap(bitmap: Bitmap?) {
    latestCameraBitmapRef.set(bitmap)
    if (bitmap != null && !bitmap.isRecycled) {
      val waiter = pendingCameraFrameDeferred.getAndSet(null)
      if (waiter != null && !waiter.isCompleted) {
        waiter.complete(bitmap.frozenCopy() ?: bitmap)
      }
    }
  }

  fun setCameraEnabled(enabled: Boolean) {
    if (enabled && _uiState.value.isScreenShareEnabled) {
      screenShareController.stopScreenShare()
    }
    _uiState.update {
      it.copy(
        isCameraEnabled = enabled,
        isScreenShareEnabled = if (enabled) false else it.isScreenShareEnabled,
        latestScreenCapturePreview = if (enabled) null else it.latestScreenCapturePreview,
      )
    }
    if (!enabled) {
      latestCameraBitmapRef.set(null)
      pendingCameraFrameDeferred.getAndSet(null)?.complete(null)
    }
  }

  fun setAwaitingScreenShareConsent(awaiting: Boolean) {
    isAwaitingScreenShareConsent = awaiting
  }

  fun refreshScreenSharePermissions() {
    val hasOverlay = screenShareController.hasOverlayPermission()
    _uiState.update { it.copy(hasOverlayPermission = hasOverlay) }
    screenShareController.setAppInForeground(isAppInForegroundInternal)
  }

  fun onScreenShareConsentGranted(resultCode: Int, data: Intent) {
    isAwaitingScreenShareConsent = false
    if (_uiState.value.isCameraEnabled) {
      setCameraEnabled(false)
    }
    _uiState.update {
      it.copy(
        isCameraEnabled = false,
        isScreenShareEnabled = true,
        hasOverlayPermission = screenShareController.hasOverlayPermission(),
      )
    }
    screenShareController.setAppInForeground(isAppInForegroundInternal)
    screenShareController.startScreenShareService(resultCode, data)
    if (!_uiState.value.isLiveSessionActive && !_uiState.value.hasSpeechEngineError) {
      startOrResumeLiveSession()
    }
  }

  fun stopScreenShare() {
    isAwaitingScreenShareConsent = false
    screenShareController.stopScreenShare()
    _uiState.update {
      it.copy(
        isScreenShareEnabled = false,
        latestScreenCapturePreview = null,
      )
    }
  }

  fun toggleCameraFacing() {
    latestCameraBitmapRef.set(null)
    pendingCameraFrameDeferred.getAndSet(null)?.complete(null)
    _uiState.update { it.copy(useFrontCamera = !it.useFrontCamera) }
  }

  /**
   * Captures a prepared visual snapshot (from active Screen Share or Camera) when vision is enabled
   * on a vision-capable model.
   */
  internal fun captureVisualAttachment(): Pair<Bitmap, LiveChatVisionAttachmentSource>? {
    val state = _uiState.value
    val source =
      LiveChatScreenShareHelper.resolveVisionAttachmentSource(
        isCameraEnabled = state.isCameraEnabled,
        isScreenShareEnabled = state.isScreenShareEnabled,
        modelSupportsImage = latestKnownModel?.supportImage == true,
      )
    return when (source) {
      LiveChatVisionAttachmentSource.SCREEN_SHARE -> {
        val raw = screenShareController.captureCurrentScreenshot() ?: return null
        val prepared = prepareScreenShareBitmap(raw) ?: return null
        screenShareController.markScreenshotCaptured()
        _uiState.update { it.copy(lastScreenCapturedAtMs = System.currentTimeMillis()) }
        prepared to LiveChatVisionAttachmentSource.SCREEN_SHARE
      }
      LiveChatVisionAttachmentSource.CAMERA -> {
        val frame = captureCameraSnapshotBitmap() ?: return null
        frame to LiveChatVisionAttachmentSource.CAMERA
      }
      LiveChatVisionAttachmentSource.NONE -> null
    }
  }

  /**
   * Captures an immutable snapshot of the latest live camera frame when vision is enabled on a
   * vision-capable model, following the same frozen-copy approach as XR Language Teacher.
   */
  internal fun captureCameraSnapshotBitmap(): Bitmap? {
    val state = _uiState.value
    if (!state.isCameraEnabled || state.isScreenShareEnabled || latestKnownModel?.supportImage != true) {
      return null
    }
    return latestCameraBitmapRef.get()?.takeUnless { it.isRecycled }?.frozenCopy()
  }

  private suspend fun awaitCameraSnapshotBitmap(
    timeoutMs: Long = CAMERA_FRAME_WAIT_TIMEOUT_MS
  ): Bitmap? {
    captureCameraSnapshotBitmap()?.let { return it }
    val state = _uiState.value
    if (!state.isCameraEnabled || state.isScreenShareEnabled || latestKnownModel?.supportImage != true) {
      return null
    }
    val deferred = CompletableDeferred<Bitmap?>()
    pendingCameraFrameDeferred.getAndSet(deferred)?.complete(null)
    captureCameraSnapshotBitmap()?.let { immediate ->
      pendingCameraFrameDeferred.compareAndSet(deferred, null)
      deferred.complete(immediate)
      return immediate
    }
    val received = withTimeoutOrNull(timeoutMs) { deferred.await() }
    pendingCameraFrameDeferred.compareAndSet(deferred, null)
    return received ?: captureCameraSnapshotBitmap()
  }

  fun saveSystemPromptOverride(prompt: String) {
    val trimmed = prompt.trim()
    val effective = trimmed.takeIf { it.isNotEmpty() && it != DEFAULT_LIVE_CHAT_SYSTEM_PROMPT }
    preferencesStore.saveSystemPromptOverride(effective)
    _systemPromptOverride.value = effective
    isConversationInitialized = false
    latestKnownModel?.let { prewarmConversationSession(it) }
  }

  fun registerModel(model: Model) {
    latestKnownModel = model
    if (model.instance == null) return
    if (activeSessionModelName != null && activeSessionModelName != model.name) {
      resetLiveSession(model = model, startListeningIfActive = _uiState.value.isLiveSessionActive)
    }
    if (activeSessionModelInstance !== model.instance) {
      val prompt = effectiveSystemPrompt()
      isConversationInitialized = true
      activeConversationTurnCount = 0
      activeSessionModelName = model.name
      activeSessionModelInstance = model.instance
      activeSystemPromptText = prompt
    }
    onSubsystemReadinessChanged()
  }

  internal fun effectiveSystemPrompt(): String =
    _systemPromptOverride.value?.takeIf { it.isNotBlank() } ?: DEFAULT_LIVE_CHAT_SYSTEM_PROMPT

  internal fun onSubsystemReadinessChanged() {
    val state = _uiState.value
    val modelReady = latestKnownModel?.instance != null
    val asrReady = state.asrReadiness == SpeechEngineReadiness.READY
    val ttsReady = state.ttsReadiness == SpeechEngineReadiness.READY
    if (state.hasSpeechEngineError) {
      _uiState.update { it.copy(phase = LiveChatPhase.ERROR) }
      return
    }
    if (modelReady && asrReady && ttsReady) {
      if (state.phase == LiveChatPhase.WARMING || state.phase == LiveChatPhase.ERROR) {
        _uiState.update {
          it.copy(
            phase = if (it.isLiveSessionActive) LiveChatPhase.LISTENING else LiveChatPhase.READY
          )
        }
      }
    } else if (state.phase != LiveChatPhase.WARMING && !state.isLiveSessionActive) {
      _uiState.update { it.copy(phase = LiveChatPhase.WARMING) }
    }
  }

  /**
   * Speaks a short random greeting when the user first enters the Live Chat page.
   *
   * The greeting goes through the same streaming TTS pipeline as a normal AI reply, so it is
   * registered as spoken text for echo cancellation and highlighted word-by-word in the transcript.
   * It only plays once per page entry (ViewModel lifetime) and only after the TTS engine is ready,
   * so it never overlaps the warm-up overlay or an in-flight AI turn.
   */
  fun playEntryGreeting() {
    if (entryGreetingPlayed) return
    val state = _uiState.value
    if (
      state.ttsReadiness != SpeechEngineReadiness.READY ||
        state.hasSpeechEngineError ||
        state.isRunningInference ||
        state.isSpeakingTts
    ) {
      return
    }
    val greetings = LIVE_CHAT_GREETING_RES_IDS.map { preferencesStore.getString(it) }
    val greeting =
      LiveChatGreetingPicker.pick(greetings, previous = preferencesStore.getLastEntryGreeting())
        ?: return
    entryGreetingPlayed = true
    preferencesStore.saveLastEntryGreeting(greeting)
    if (currentSessionStartTimestampMs == 0L) {
      currentSessionStartTimestampMs = System.currentTimeMillis()
    }
    val greetingTurnId = UUID.randomUUID().toString()

    _uiState.update {
      it.copy(
        turns =
          it.turns +
            LiveChatTurn(id = greetingTurnId, isUser = false, text = greeting)
      )
    }
    // Establish the communication audio route before playback so speaker routing and the AEC
    // reference are ready even when microphone permission has not been granted yet.
    audioSessionController.activate()
    startStreamingTts(captureSessionId = currentSessionIdInternal, captureTurnId = greetingTurnId)
    enqueueTtsSegment(LiveChatTtsSegment(text = greeting))
    finishStreamingTts()
  }

  /** Starts or unmutes the full-duplex Live Chat microphone with echo cancellation active. */
  fun startOrResumeLiveSession() {
    val state = _uiState.value
    if (state.hasSpeechEngineError) {
      reshowSpeechEngineError()
      return
    }
    audioSessionController.activate()
    _uiState.update { it.withMicUnmuted(audioSessionController.isHardwareAecSupported) }
    if (!isAsrRecordingOrPending) {
      startContinuousAsrListening(clearTranscript = true)
    }
  }

  /** Mutes the microphone without interrupting any ongoing AI generation or TTS playback. */
  fun muteMicrophone() {
    cancelAsrListening()
    val state = _uiState.value
    if (!state.isRunningInference && !state.isSpeakingTts) {
      audioSessionController.deactivate()
    }
    _uiState.update { it.withMicMuted() }
  }

  /** Pauses the entire Live Chat session (stops ASR, AI generation, TTS playback, and audio). */
  fun pauseLiveSession() {
    cancelAsrListening()
    cancelActiveInferenceAndTts(markInterrupted = true)
    audioSessionController.deactivate()
    _uiState.update {
      it.copy(
        isLiveSessionActive = false,
        isEchoCancellationActive = false,
        phase = LiveChatPhase.PAUSED,
        liveTranscript = "",
        silenceEndpointStatus = SilenceEndpointStatus(),
        audioLevel = 0f,
      )
    }
  }

  /** Toggles microphone mute/unmute only; does not interrupt AI speaking. */
  fun toggleMicActive() {
    if (_uiState.value.isLiveSessionActive) {
      muteMicrophone()
    } else {
      startOrResumeLiveSession()
    }
  }

  /**
   * Manually interrupts the speaking/thinking AI assistant (or immediately submits spoken words if
   * the user is in the middle of speaking).
   */
  fun interruptOrSendNow() {
    val state = _uiState.value
    when {
      state.isSpeakingTts || state.isRunningInference -> {
        interruptAssistantOnly()
      }
      state.isRecordingAsr && state.liveTranscript.isNotBlank() -> {
        submitCurrentSpokenUtterance()
      }
    }
  }

  /** Interrupts AI generation + TTS playback and keeps ASR listening seamlessly. */
  internal fun onUserBargeInDetected(newlySpokenText: String) {
    restoreTtsVolumeFromDuck()
    acousticBargeInDetector.reset()
    cancelActiveInferenceAndTts(markInterrupted = true)
    val nowMs = android.os.SystemClock.elapsedRealtime()
    val transcriptChanged = silenceEndpointDetector.onUserTranscriptUpdated(newlySpokenText, nowMs)
    val endpointStatus =
      silenceEndpointDetector.status(
        hasPendingTranscript = newlySpokenText.isNotBlank(),
        isFinalizingAsr = isStoppingAsr,
        nowMs = nowMs,
      )
    _uiState.update {
      it.copy(
        phase = LiveChatPhase.LISTENING,
        liveTranscript = newlySpokenText,
        silenceEndpointStatus = endpointStatus,
      )
    }
    if (transcriptChanged || silenceSubmitJob?.isActive != true) {
      scheduleSilenceAutoSubmit()
    }
  }

  /**
   * Briefly ducks TTS volume (~400 ms) on an acoustic energy spike so genuine user speech can be
   * confirmed by ASR, rather than letting coughs or background clinks abort long replies.
   */
  internal fun onAcousticBargeInDetected() {
    if (!_uiState.value.isSpeakingTts) {
      acousticBargeInDetector.reset()
      return
    }
    if (bargeInDuckJob?.isActive == true) return
    val epochSnapshot = ttsPlaybackEpoch.get()
    val asrEpochSnapshot = asrSessionEpoch.get()
    pcmAudioPlayer.setVolumeGain(BARGE_IN_DUCK_VOLUME_GAIN)
    _uiState.update { it.copy(isTtsDucked = true) }
    bargeInDuckJob =
      viewModelScope.launch {
        delay(BARGE_IN_DUCK_CONFIRM_WINDOW_MS)
        if (
          ttsPlaybackEpoch.get() == epochSnapshot &&
            _uiState.value.isSpeakingTts &&
            asrSessionEpoch.get() == asrEpochSnapshot
        ) {
          pcmAudioPlayer.setVolumeGain(1.0f)
          _uiState.update { it.copy(isTtsDucked = false) }
          acousticBargeInDetector.rearmAfterFalseTrigger(
            nowMs = android.os.SystemClock.elapsedRealtime()
          )
        }
      }
  }

  internal fun restoreTtsVolumeFromDuck() {
    bargeInDuckJob?.cancel()
    bargeInDuckJob = null
    pcmAudioPlayer.setVolumeGain(1.0f)
    if (_uiState.value.isTtsDucked) {
      _uiState.update { it.copy(isTtsDucked = false) }
    }
  }

  private fun interruptAssistantOnly() {
    cancelActiveInferenceAndTts(markInterrupted = true)
    _uiState.update {
      it.copy(
        phase = if (it.isLiveSessionActive) LiveChatPhase.LISTENING else LiveChatPhase.PAUSED
      )
    }
    if (_uiState.value.isLiveSessionActive) {
      if (!isAsrRecordingOrPending) {
        startContinuousAsrListening(clearTranscript = true)
      }
    } else {
      audioSessionController.deactivate()
    }
  }

  private fun cancelActiveInferenceAndTts(markInterrupted: Boolean) {
    sessionEpoch.incrementAndGet()
    restoreTtsVolumeFromDuck()
    val wasRunningInference = _uiState.value.isRunningInference
    activeInferenceJob?.cancel()
    activeInferenceJob = null
    if (wasRunningInference) {
      // Cancelling an in-flight LiteRT-LM Conversation poisons that native Conversation instance
      // for future turns; mark it uninitialized so the next turn resets and replays history cleanly.
      // Keep activeSessionModelInstance intact so registerModel() does not mistakenly re-mark it true.
      isConversationInitialized = false
      activeInferenceModel?.let { model ->
        runCatching { model.runtimeHelper.stopResponse(model) }
      }
    }
    activeInferenceModel = null
    val capturedTtsSessionId = activeTtsCaptureSessionId
    val capturedTtsTurnId = activeTtsCaptureTurnId
    val capturedTtsPcm =
      if (capturedTtsSessionId != null && capturedTtsTurnId != null) ttsPcmClipBuffer.consume()
      else null
    val partialAssistantTurnId = activeRunAssistantTurnId
    activeRunAssistantTurnId = null
    stopTtsPlayback()
    onRunningStateChangedCallback(false)

    val partialDialogue = _uiState.value.assistantDialogue.trim()
    val shouldRecordPartialTurn =
      markInterrupted && wasRunningInference && partialDialogue.isNotEmpty()
    val interruptedTurnId = partialAssistantTurnId ?: UUID.randomUUID().toString()
    _uiState.update { current ->
      val updatedTurns =
        if (shouldRecordPartialTurn) {
          current.turns +
            LiveChatTurn(
              id = interruptedTurnId,
              isUser = false,
              text = partialDialogue,
              wasInterrupted = true,
            )
        } else {
          current.turns
        }
      current.copy(
        isRunningInference = false,
        isWaitingForFirstToken = false,
        turns = updatedTurns,
      )
    }
    if (shouldRecordPartialTurn) {
      if (capturedTtsPcm != null && capturedTtsSessionId != null) {
        persistTurnAudioAndSave(
          sessionId = capturedTtsSessionId,
          turnId = interruptedTurnId,
          pcmBytes = capturedTtsPcm,
          sampleRateHz = LIVE_TTS_SAMPLE_RATE_HZ,
        )
      } else {
        saveCurrentLiveSession()
      }
    } else if (
      capturedTtsPcm != null &&
        capturedTtsSessionId != null &&
        capturedTtsTurnId != null &&
        _uiState.value.turns.any { it.id == capturedTtsTurnId }
    ) {
      persistTurnAudioAndSave(
        sessionId = capturedTtsSessionId,
        turnId = capturedTtsTurnId,
        pcmBytes = capturedTtsPcm,
        sampleRateHz = LIVE_TTS_SAMPLE_RATE_HZ,
      )
    }
  }

  internal fun submitCurrentSpokenUtterance() {
    val model = latestKnownModel ?: return
    if (isStoppingAsr) return
    val preStopAttachment = captureVisualAttachment()
    stopAsrForTurnSubmission { spokenText, spokenAudioPcm16 ->
      val trimmed = spokenText.trim()
      val detectedTurnLang =
        lastSubmittedAsrDetectedLanguageCode
          ?: _uiState.value.asrLanguageCode.takeUnless { AsrDefaults.isAutoDetectLanguageCode(it) }
      lastSubmittedAsrDetectedLanguageCode = null
      if (trimmed.isNotEmpty()) {
        val finalAttachment =
          when {
            _uiState.value.isScreenShareEnabled && model.supportImage ->
              captureVisualAttachment() ?: preStopAttachment
            _uiState.value.isCameraEnabled && model.supportImage ->
              preStopAttachment ?: captureVisualAttachment()
            else -> preStopAttachment
          }
        runLiveTurn(
          model = model,
          userText = trimmed,
          capturedBitmap = finalAttachment?.first,
          visionSource = finalAttachment?.second ?: LiveChatVisionAttachmentSource.NONE,
          userAudioPcm16 = spokenAudioPcm16,
          userAudioSampleRateHz = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
          turnAsrLanguageHint = detectedTurnLang,
        )
      } else if (_uiState.value.isLiveSessionActive) {
        _uiState.update { it.copy(phase = LiveChatPhase.LISTENING) }
        startContinuousAsrListening(clearTranscript = true)
      }
    }
  }

  /** Submits a typed text message into the Live Chat conversation. */
  fun sendTextMessage(rawText: String) {
    val text = rawText.trim()
    val model = latestKnownModel ?: return
    if (text.isEmpty()) return
    val capturedAttachment = captureVisualAttachment()
    if (isAsrRecordingOrPending) {
      cancelAsrListening()
    }
    if (_uiState.value.isRunningInference || _uiState.value.isSpeakingTts) {
      cancelActiveInferenceAndTts(markInterrupted = true)
    }
    val forcedOrRecentLang =
      _uiState.value.asrLanguageCode.takeUnless { AsrDefaults.isAutoDetectLanguageCode(it) }
        ?: _uiState.value.asrDetectedLanguageCode
    runLiveTurn(
      model = model,
      userText = text,
      capturedBitmap = capturedAttachment?.first,
      visionSource = capturedAttachment?.second ?: LiveChatVisionAttachmentSource.NONE,
      turnAsrLanguageHint = forcedOrRecentLang,
    )
  }

  /** Replays an active assistant or user turn aloud (uses recorded PCM clip when available). */
  fun toggleTurnReplay(turnId: String) {
    replayActiveTurnAudioOrSpeech(turnId)
  }

  /** Stops any in-flight inline turn audio replay. */
  fun stopTurnReplay() {
    stopActiveTurnReplay()
  }

  /** Replaces a misheard user turn with [editedText] and regenerates from that point forward. */
  fun editAndResendTurn(turnId: String, editedText: String) {
    val cleanEdit = editedText.trim()
    val model = latestKnownModel ?: return
    if (cleanEdit.isEmpty()) return
    val currentTurns = _uiState.value.turns
    val editIndex = currentTurns.indexOfFirst { it.id == turnId && it.isUser }
    if (editIndex < 0) return
    val originalTurn = currentTurns[editIndex]
    val preservedBitmap = originalTurn.attachedImage?.takeUnless { it.isRecycled }
    val preservedSource =
      if (preservedBitmap != null) originalTurn.visionSource else LiveChatVisionAttachmentSource.NONE

    if (isAsrRecordingOrPending) {
      cancelAsrListening()
    }
    cancelActiveInferenceAndTts(markInterrupted = false)
    isConversationInitialized = false
    val retainedTurns = currentTurns.take(editIndex)
    _uiState.update { it.copy(turns = retainedTurns, assistantDialogue = "", errorMessage = null) }
    val langHint =
      _uiState.value.asrLanguageCode.takeUnless { AsrDefaults.isAutoDetectLanguageCode(it) }
        ?: _uiState.value.asrDetectedLanguageCode
    runLiveTurn(
      model = model,
      userText = cleanEdit,
      capturedBitmap = preservedBitmap,
      visionSource = preservedSource,
      turnAsrLanguageHint = langHint,
    )
  }

  /** Regenerates [assistantTurnId] in-place as a shorter, more concise spoken response. */
  fun makeAssistantTurnShorter(assistantTurnId: String) {
    val model = latestKnownModel ?: return
    if (_uiState.value.isRunningInference) return
    val currentTurns = _uiState.value.turns
    val assistantIndex = currentTurns.indexOfFirst { it.id == assistantTurnId && !it.isUser }
    if (assistantIndex < 0) return
    val targetAssistantTurn = currentTurns[assistantIndex]

    var precedingUserIndex = -1
    for (i in assistantIndex - 1 downTo 0) {
      if (currentTurns[i].isUser) {
        precedingUserIndex = i
        break
      }
    }

    if (isAsrRecordingOrPending) {
      cancelAsrListening()
    }
    cancelActiveInferenceAndTts(markInterrupted = false)
    isConversationInitialized = false
    val retainedTurns = currentTurns.take(assistantIndex)
    _uiState.update { it.copy(turns = retainedTurns, assistantDialogue = "", errorMessage = null) }

    val langHint =
      _uiState.value.asrLanguageCode.takeUnless { AsrDefaults.isAutoDetectLanguageCode(it) }
        ?: _uiState.value.asrDetectedLanguageCode
    if (precedingUserIndex >= 0) {
      val userTurn = currentTurns[precedingUserIndex]
      val concisePrompt =
        "${userTurn.text}\n\nPrevious answer: \"${targetAssistantTurn.text}\"\n\n" +
          "(Please rewrite your response to be much shorter and more concise — 1 to 2 short spoken sentences.)"
      runLiveTurn(
        model = model,
        userText = userTurn.text,
        capturedBitmap = userTurn.attachedImage?.takeUnless { it.isRecycled },
        visionSource = userTurn.visionSource,
        turnAsrLanguageHint = langHint,
        llmInputText = concisePrompt,
        appendUserTurn = false,
      )
    } else {
      val concisePrompt =
        "Please express the following much more concisely in one short, natural spoken sentence:\n\n\"${targetAssistantTurn.text}\""
      runLiveTurn(
        model = model,
        userText = targetAssistantTurn.text,
        turnAsrLanguageHint = langHint,
        llmInputText = concisePrompt,
        appendUserTurn = false,
      )
    }
  }

  internal fun runLiveTurn(
    model: Model,
    userText: String,
    capturedBitmap: Bitmap? = null,
    visionSource: LiveChatVisionAttachmentSource = LiveChatVisionAttachmentSource.NONE,
    userAudioPcm16: ByteArray? = null,
    userAudioSampleRateHz: Int = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
    turnAsrLanguageHint: String? = null,
    llmInputText: String = userText,
    appendUserTurn: Boolean = true,
  ) {
    latestKnownModel = model
    val turnEpoch = sessionEpoch.incrementAndGet()
    if (currentSessionStartTimestampMs == 0L) {
      currentSessionStartTimestampMs = System.currentTimeMillis()
    }
    val turnSessionId = currentSessionIdInternal
    val initialSource =
      if (visionSource != LiveChatVisionAttachmentSource.NONE) {
        visionSource
      } else {
        LiveChatScreenShareHelper.resolveVisionAttachmentSource(
          isCameraEnabled = _uiState.value.isCameraEnabled,
          isScreenShareEnabled = _uiState.value.isScreenShareEnabled,
          modelSupportsImage = model.supportImage,
        )
      }
    val initialCapturedFrame =
      if (initialSource != LiveChatVisionAttachmentSource.NONE && model.supportImage) {
        capturedBitmap?.takeUnless { it.isRecycled } ?: captureVisualAttachment()?.first
      } else {
        null
      }
    val turnThumbnail =
      if (appendUserTurn) initialCapturedFrame?.let { createTurnThumbnail(it) } else null
    val userTurnId = UUID.randomUUID().toString()
    val assistantTurnId = UUID.randomUUID().toString()
    activeRunAssistantTurnId = assistantTurnId
    val userTurn =
      if (appendUserTurn) {
        LiveChatTurn(
          id = userTurnId,
          isUser = true,
          text = userText,
          attachedImage = turnThumbnail,
          visionSource = if (turnThumbnail != null) initialSource else LiveChatVisionAttachmentSource.NONE,
        )
      } else {
        null
      }
    val stateTurns = _uiState.value.turns
    val previousTurns =
      if (!appendUserTurn && stateTurns.lastOrNull()?.isUser == true) {
        stateTurns.dropLast(1)
      } else {
        stateTurns
      }

    _uiState.update { state ->
      val updatedTurns =
        if (userTurn != null) trimOldTurnThumbnails(state.turns + userTurn) else state.turns
      state.copy(
        phase = LiveChatPhase.THINKING,
        isRunningInference = true,
        isWaitingForFirstToken = true,
        assistantDialogue = "",
        turns = updatedTurns,
        errorMessage = null,
      )
    }
    onRunningStateChangedCallback(true)

    if (appendUserTurn && userAudioPcm16 != null && userAudioPcm16.size >= 2) {
      persistTurnAudioAndSave(
        sessionId = turnSessionId,
        turnId = userTurnId,
        pcmBytes = userAudioPcm16,
        sampleRateHz = userAudioSampleRateHz,
      )
    } else if (appendUserTurn) {
      saveCurrentLiveSession()
    }
    if (appendUserTurn && turnThumbnail != null) {
      persistTurnImageAndSave(
        sessionId = turnSessionId,
        turnId = userTurnId,
        bitmap = turnThumbnail,
        visionSource = initialSource,
      )
    }

    startStreamingTts(
      captureSessionId = turnSessionId,
      captureTurnId = assistantTurnId,
      turnAsrLanguageHint = turnAsrLanguageHint,
    )

    // Restart echo-cancelled ASR listening immediately so the user can interrupt even while the AI
    // is thinking or speaking.
    if (_uiState.value.isLiveSessionActive) {
      startContinuousAsrListening(clearTranscript = true)
    }

    activeInferenceModel = model
    val prewarmToAwait = activePrewarmJob
    val systemPrompt = effectiveSystemPrompt()
    val supportImage = model.supportImage

    activeInferenceJob =
      viewModelScope.launch(inferenceDispatcher) {
        prewarmToAwait?.join()
        ensureActive()

        val snapshotBitmap =
          if (supportImage) {
            when (initialSource) {
              LiveChatVisionAttachmentSource.SCREEN_SHARE -> {
                val frame =
                  initialCapturedFrame?.takeUnless { it.isRecycled }
                    ?: screenShareController.awaitScreenshot()?.let { raw ->
                      screenShareController.markScreenshotCaptured()
                      _uiState.update { it.copy(lastScreenCapturedAtMs = System.currentTimeMillis()) }
                      prepareScreenShareBitmap(raw)
                    }
                if (frame != null && appendUserTurn && turnThumbnail == null) {
                  attachTurnImageIfMissing(
                    turnId = userTurnId,
                    bitmap = frame,
                    source = LiveChatVisionAttachmentSource.SCREEN_SHARE,
                  )
                }
                frame
              }
              LiveChatVisionAttachmentSource.CAMERA -> {
                val rawCameraFrame =
                  initialCapturedFrame?.takeUnless { it.isRecycled } ?: awaitCameraSnapshotBitmap()
                if (rawCameraFrame != null && appendUserTurn && turnThumbnail == null) {
                  attachTurnImageIfMissing(
                    turnId = userTurnId,
                    bitmap = rawCameraFrame,
                    source = LiveChatVisionAttachmentSource.CAMERA,
                  )
                }
                rawCameraFrame?.let { prepareFrameBitmap(it) }
              }
              LiveChatVisionAttachmentSource.NONE -> null
            }
          } else {
            null
          }

        val canReuseConversation =
          isConversationInitialized &&
            activeSessionModelName == model.name &&
            activeSessionModelInstance === model.instance &&
            activeSystemPromptText == systemPrompt
        val needsReset = !canReuseConversation
        if (needsReset) {
          model.runtimeHelper.resetConversation(
            model = model,
            supportImage = supportImage,
            supportAudio = false,
            systemInstruction = Contents.of(systemPrompt),
          )
          ensureActive()
          isConversationInitialized = true
          activeConversationTurnCount = 0
          activeSessionModelName = model.name
          activeSessionModelInstance = model.instance
          activeSystemPromptText = systemPrompt
        }
        activeConversationTurnCount++

        val promptInput =
          if (needsReset && previousTurns.isNotEmpty()) {
            buildReplayPrompt(previousTurns.takeLast(6), llmInputText)
          } else {
            llmInputText
          }

        val fullReplyBuilder = StringBuilder()
        var consumedTtsChars = 0

        try {
          model.runtimeHelper.runInference(
            model = model,
            input = promptInput,
            images = listOfNotNull(snapshotBitmap),
            extraContext =
              buildMap {
                if (model.isAiCore && supportImage) {
                  put(EXTRA_CONTEXT_MULTI_TURN_VISION_SESSION, "true")
                }
              },
            resultListener = { partialResult, done, _ ->
              if (sessionEpoch.get() != turnEpoch) return@runInference
              if (partialResult.isNotEmpty()) {
                fullReplyBuilder.append(partialResult)
                val accumulated = fullReplyBuilder.toString()
                val displayDialogue = accumulated.trimStart()
                _uiState.update {
                  it.copy(
                    isWaitingForFirstToken = false,
                    assistantDialogue = displayDialogue,
                  )
                }
                if (accumulated.length > consumedTtsChars) {
                  val unconsumed = accumulated.substring(consumedTtsChars)
                  val maxClauseChars =
                    if (consumedTtsChars > 0) {
                      TtsTextNormalizer.LIVE_STREAMING_CONTINUATION_CLAUSE_TRIGGER_CHARS
                    } else {
                      TtsTextNormalizer.LIVE_STREAMING_CLAUSE_TRIGGER_CHARS
                    }
                  val consumed =
                    LiveChatLanguageFormatter.consumeStreamingSegments(
                      unconsumedRaw = unconsumed,
                      maxUnpunctuatedChars = maxClauseChars,
                      isFinal = false,
                    )
                  for (segment in consumed.segments) {
                    enqueueTtsSegment(segment)
                  }
                  consumedTtsChars += consumed.consumedCharsDelta
                }
              }
              if (done) {
                activeInferenceModel = null
                val rawUntrimmed = fullReplyBuilder.toString()
                val rawResponse = rawUntrimmed.trim()
                if (rawResponse.isEmpty()) {
                  // Defensive: an unexpected native cancellation returns done=true with empty text.
                  // Force a fresh conversation reset on the next turn so the session cannot wedge.
                  isConversationInitialized = false
                }
                if (rawUntrimmed.length > consumedTtsChars) {
                  val finalConsumed =
                    LiveChatLanguageFormatter.consumeStreamingSegments(
                      unconsumedRaw = rawUntrimmed.substring(consumedTtsChars),
                      maxUnpunctuatedChars =
                        TtsTextNormalizer.LIVE_STREAMING_CONTINUATION_CLAUSE_TRIGGER_CHARS,
                      isFinal = true,
                    )
                  for (segment in finalConsumed.segments) {
                    enqueueTtsSegment(segment)
                  }
                  consumedTtsChars = rawUntrimmed.length
                }
                finishStreamingTts()
                if (activeRunAssistantTurnId == assistantTurnId) {
                  activeRunAssistantTurnId = null
                }
                val pendingAudio = pendingTurnAudioById.remove(assistantTurnId)
                val assistantTurn =
                  if (rawResponse.isNotEmpty()) {
                    LiveChatTurn(
                      id = assistantTurnId,
                      isUser = false,
                      text = rawResponse,
                      audioFilePath = pendingAudio?.first,
                      audioSampleRateHz = pendingAudio?.second ?: 0,
                    )
                  } else {
                    null
                  }
                _uiState.update { current ->
                  val updatedTurns =
                    if (assistantTurn != null) current.turns + assistantTurn else current.turns
                  current.copy(
                    isRunningInference = false,
                    isWaitingForFirstToken = false,
                    assistantDialogue = rawResponse.ifEmpty { current.assistantDialogue },
                    turns = updatedTurns,
                    phase =
                      when {
                        current.isSpeakingTts -> LiveChatPhase.SPEAKING
                        current.isLiveSessionActive -> LiveChatPhase.LISTENING
                        else -> LiveChatPhase.PAUSED
                      },
                  )
                }
                saveCurrentLiveSession()
                onRunningStateChangedCallback(false)
              }
            },
            cleanUpListener = {
              if (sessionEpoch.get() != turnEpoch) return@runInference
              activeInferenceModel = null
              finishStreamingTts()
              _uiState.update { current ->
                current.copy(
                  isRunningInference = false,
                  isWaitingForFirstToken = false,
                  phase =
                    when {
                      current.isSpeakingTts -> LiveChatPhase.SPEAKING
                      current.isLiveSessionActive && current.phase == LiveChatPhase.THINKING ->
                        LiveChatPhase.LISTENING
                      !current.isLiveSessionActive && current.phase == LiveChatPhase.THINKING ->
                        LiveChatPhase.PAUSED
                      else -> current.phase
                    },
                )
              }
              onRunningStateChangedCallback(false)
            },
            onError = { errorMsg ->
              if (sessionEpoch.get() != turnEpoch) return@runInference
              activeInferenceModel = null
              isConversationInitialized = false
              Log.w(TAG, "Live Chat inference error: $errorMsg")
              stopTtsPlayback()
              val displayError =
                errorMsg.trim().ifEmpty {
                  preferencesStore.getString(R.string.livechat_inference_error_fallback)
                }
              _uiState.update { current ->
                current.copy(
                  isRunningInference = false,
                  isWaitingForFirstToken = false,
                  errorMessage = displayError,
                  phase =
                    if (current.isLiveSessionActive) LiveChatPhase.LISTENING else LiveChatPhase.PAUSED,
                )
              }
              if (!_uiState.value.isLiveSessionActive && !_uiState.value.isSpeakingTts) {
                audioSessionController.deactivate()
              }
              onRunningStateChangedCallback(false)
            },
            coroutineScope = this,
          )
        } catch (e: Exception) {
          if (e is CancellationException && !isActive) throw e
          activeInferenceModel = null
          isConversationInitialized = false
          Log.w(TAG, "Failed to run Live Chat inference", e)
          stopTtsPlayback()
          _uiState.update { current ->
            current.copy(
              isRunningInference = false,
              isWaitingForFirstToken = false,
              errorMessage =
                e.message?.takeIf { it.isNotBlank() }
                  ?: preferencesStore.getString(R.string.livechat_inference_error_fallback),
              phase =
                if (current.isLiveSessionActive) LiveChatPhase.LISTENING else LiveChatPhase.PAUSED,
            )
          }
          if (!_uiState.value.isLiveSessionActive && !_uiState.value.isSpeakingTts) {
            audioSessionController.deactivate()
          }
          onRunningStateChangedCallback(false)
        }
      }
  }

  internal fun onTtsPlaybackFinished(playbackEpoch: Long) {
    if (ttsPlaybackEpoch.get() != playbackEpoch) return
    val state = _uiState.value
    if (!state.isRunningInference) {
      _uiState.update {
        it.copy(
          phase =
            when {
              it.hasSpeechEngineError -> LiveChatPhase.ERROR
              it.isLiveSessionActive -> LiveChatPhase.LISTENING
              else -> LiveChatPhase.PAUSED
            }
        )
      }
      if (state.isLiveSessionActive) {
        postTtsEchoResetJob?.cancel()
        postTtsEchoResetJob =
          viewModelScope.launch {
            delay(POST_TTS_ECHO_TAIL_MS + 100L)
            resetAsrSegmentAfterEchoIfIdle()
          }
      } else {
        audioSessionController.deactivate()
      }
    }
  }

  fun resetLiveSession(model: Model? = latestKnownModel, startListeningIfActive: Boolean = true) {
    sessionEpoch.incrementAndGet()
    val previousSessionId = currentSessionIdInternal
    val previousTurnId = activeTtsCaptureTurnId
    val capturedLeftoverAudio =
      if (previousTurnId != null && _uiState.value.turns.any { it.id == previousTurnId }) {
        ttsPcmClipBuffer.consume()
      } else {
        null
      }
    if (capturedLeftoverAudio != null && previousTurnId != null) {
      persistTurnAudioAndSave(
        sessionId = previousSessionId,
        turnId = previousTurnId,
        pcmBytes = capturedLeftoverAudio,
        sampleRateHz = LIVE_TTS_SAMPLE_RATE_HZ,
      )
    }
    activeRunAssistantTurnId = null
    activeInferenceJob?.cancel()
    activeInferenceJob = null
    activePrewarmJob?.cancel()
    activePrewarmJob = null
    (model ?: activeInferenceModel)?.let { target ->
      runCatching { target.runtimeHelper.stopResponse(target) }
    }
    activeInferenceModel = null
    isConversationInitialized = false
    activeConversationTurnCount = 0
    activeSessionModelName = null
    activeSessionModelInstance = null
    activeSystemPromptText = null
    currentSessionIdInternal = UUID.randomUUID().toString()
    currentSessionStartTimestampMs = 0L
    synchronized(recentSpokenTtsLock) { recentSpokenTtsBuilder.clear() }
    LiveChatEchoCancellationBridge.resetAll()
    stopTtsPlayback()
    cancelAsrListening()
    onRunningStateChangedCallback(false)

    val keepActive = startListeningIfActive && _uiState.value.isLiveSessionActive
    _uiState.update {
      it.copy(
        isRunningInference = false,
        isWaitingForFirstToken = false,
        assistantDialogue = "",
        liveTranscript = "",
        silenceEndpointStatus = SilenceEndpointStatus(totalMs = it.silenceThresholdMs),
        turns = emptyList(),
        errorMessage = null,
        phase = if (keepActive) LiveChatPhase.LISTENING else LiveChatPhase.PAUSED,
      )
    }
    if (model != null) {
      prewarmConversationSession(model)
    }
    if (keepActive) {
      startContinuousAsrListening(clearTranscript = true)
    }
  }

  private fun prewarmConversationSession(model: Model) {
    if (model.instance == null) return
    val prompt = effectiveSystemPrompt()
    activePrewarmJob?.cancel()
    activePrewarmJob = viewModelScope.launch(inferenceDispatcher) {
      if (_uiState.value.isRunningInference) return@launch
      runCatching {
        model.runtimeHelper.resetConversation(
          model = model,
          supportImage = model.supportImage,
          supportAudio = false,
          systemInstruction = Contents.of(prompt),
        )
        isConversationInitialized = true
        activeConversationTurnCount = 0
        activeSessionModelName = model.name
        activeSessionModelInstance = model.instance
        activeSystemPromptText = prompt
      }
    }
  }

  internal fun pauseForSpeechEngineFailure() {
    cancelAsrListening()
    cancelActiveInferenceAndTts(markInterrupted = false)
    audioSessionController.deactivate()
    _uiState.update {
      it.copy(
        isLiveSessionActive = false,
        isEchoCancellationActive = false,
        phase = LiveChatPhase.ERROR,
      )
    }
  }

  fun dismissSpeechEngineError() {
    _uiState.update { it.copy(isSpeechEngineErrorDismissed = true) }
  }

  fun reshowSpeechEngineError() {
    _uiState.update { it.copy(isSpeechEngineErrorDismissed = false) }
  }

  fun retrySpeechEngine(kind: SpeechEngineKind) {
    dismissSpeechEngineError()
    when (kind) {
      SpeechEngineKind.SPEECH_RECOGNITION -> prepareAsrEngine()
      SpeechEngineKind.VOICE -> prepareTtsEngine()
    }
  }

  fun clearErrorMessage() {
    _uiState.update { it.copy(errorMessage = null) }
  }

  fun onAppBackgrounded() {
    isAppInForegroundInternal = false
    screenShareController.setAppInForeground(false)
    if (_uiState.value.isScreenShareEnabled || isAwaitingScreenShareConsent) {
      // Keep full-duplex voice, TTS, and MediaProjection screen capture active in background!
      return
    }
    if (_uiState.value.isLiveSessionActive) {
      pauseLiveSession()
    } else {
      stopTtsPlayback()
      cancelAsrListening()
      audioSessionController.deactivate()
    }
  }

  fun onScreenResume() {
    isAppInForegroundInternal = true
    screenShareController.setAppInForeground(true)
    refreshScreenSharePermissions()
    prepareTtsEngineIfEvicted()
  }

  suspend fun loadHistoryImage(path: String?): Bitmap? =
    withContext(ioDispatcher) { historyMediaStore.loadImage(path) }

  suspend fun loadHistoryAudio(path: String?): ByteArray? =
    withContext(ioDispatcher) { historyMediaStore.loadPcmAudio(path) }

  fun toggleHistoryAudioReplay(turnId: String, text: String) {
    replayHistoryTurnSpeech(turnId = turnId, rawText = text)
  }

  fun stopHistoryAudioReplay() {
    stopHistorySpeechReplay()
  }

  override fun onCleared() {
    super.onCleared()
    restoreTtsVolumeFromDuck()
    screenShareController.unregisterCallbacks()
    if (_uiState.value.isScreenShareEnabled) {
      screenShareController.stopScreenShare()
    }
    LiveChatEchoCancellationBridge.setProcessedPcm16Listener(null)
    pcmAudioPlayer.setAudioWrittenListener(null)
    voiceClipRecorder.reset()
    ttsPcmClipBuffer.clear()
    cancelAsrListening()
    cancelActiveInferenceAndTts(markInterrupted = false)
    releaseTtsAudioAfterStop()
    audioSessionController.deactivate()
    if (languageIdentifierLazy.isInitialized()) {
      runCatching { languageIdentifierLazy.value.close() }
    }
  }

  private fun prepareScreenShareBitmap(bitmap: Bitmap): Bitmap? {
    if (bitmap.isRecycled) return null
    return try {
      val dims =
        LiveChatScreenShareHelper.computeScaledDimensionsPreservingAspect(
          width = bitmap.width,
          height = bitmap.height,
          maxLongestSide = LiveChatScreenShareHelper.DEFAULT_MODEL_SCREEN_MAX_DIMENSION,
        )
      if (dims.width == bitmap.width && dims.height == bitmap.height) {
        bitmap.frozenCopy() ?: bitmap
      } else {
        bitmap.scale(dims.width, dims.height)
      }
    } catch (e: Exception) {
      Log.w(TAG, "Failed to scale screen capture bitmap", e)
      null
    }
  }

  private fun attachTurnImageIfMissing(
    turnId: String,
    bitmap: Bitmap,
    source: LiveChatVisionAttachmentSource,
  ) {
    val lazyThumb = createTurnThumbnail(bitmap) ?: return
    val sessionId = currentSessionIdInternal
    _uiState.update { current ->
      val updatedTurns =
        current.turns.map { turn ->
          if (turn.id == turnId && turn.attachedImage == null) {
            turn.copy(attachedImage = lazyThumb, visionSource = source)
          } else {
            turn
          }
        }
      current.copy(turns = trimOldTurnThumbnails(updatedTurns))
    }
    persistTurnImageAndSave(
      sessionId = sessionId,
      turnId = turnId,
      bitmap = lazyThumb,
      visionSource = source,
    )
  }

  private fun createTurnThumbnail(bitmap: Bitmap): Bitmap? {
    if (bitmap.isRecycled) return null
    return try {
      val dims =
        LiveChatScreenShareHelper.computeScaledDimensionsPreservingAspect(
          width = bitmap.width,
          height = bitmap.height,
          maxLongestSide = LiveChatScreenShareHelper.DEFAULT_MODEL_SCREEN_MAX_DIMENSION,
        )
      val scaled =
        if (dims.width == bitmap.width && dims.height == bitmap.height) {
          bitmap.frozenCopy() ?: bitmap
        } else {
          bitmap.scale(dims.width, dims.height)
        }
      scaled.frozenCopy() ?: scaled
    } catch (e: Exception) {
      null
    }
  }

  private fun trimOldTurnThumbnails(turns: List<LiveChatTurn>): List<LiveChatTurn> {
    var retainedCount = 0
    return turns.asReversed().map { turn ->
      if (turn.attachedImage == null) {
        turn
      } else {
        retainedCount++
        if (retainedCount <= MAX_RETAINED_TURN_THUMBNAILS) turn
        else turn.copy(attachedImage = null)
      }
    }.asReversed()
  }

  private fun buildReplayPrompt(history: List<LiveChatTurn>, currentInput: String): String =
    buildString {
      appendLine("Conversation so far:")
      for (turn in history) {
        val speaker = if (turn.isUser) "User" else "Assistant"
        appendLine("$speaker: ${turn.text}")
      }
      appendLine()
      append("User: ")
      append(currentInput)
    }

  private fun prepareFrameBitmap(bitmap: Bitmap, targetSize: Int = 512): Bitmap? {
    if (bitmap.isRecycled) return null
    return try {
      val minDim = minOf(bitmap.width, bitmap.height)
      val sx = (bitmap.width - minDim) / 2
      val sy = (bitmap.height - minDim) / 2
      val square = Bitmap.createBitmap(bitmap, sx, sy, minDim, minDim)
      if (minDim > targetSize) {
        val scaled = square.scale(targetSize, targetSize)
        if (square !== bitmap && square !== scaled) {
          square.recycle()
        }
        scaled
      } else {
        square
      }
    } catch (e: Exception) {
      Log.w(TAG, "Failed to prepare camera frame", e)
      null
    }
  }
}

private fun Bitmap.frozenCopy(): Bitmap? =
  takeUnless { it.isRecycled }?.copy(config ?: Bitmap.Config.ARGB_8888, false)
