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

package com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatPcmClipBuffer
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatSilenceEndpointDetector
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVoiceClipRecorder
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.livechat.services.LiveChatAudioSessionController
import com.google.ai.edge.gallery.customtasks.livechat.services.LiveChatPcmAudioPlayer
import com.google.ai.edge.gallery.customtasks.livechat.services.POST_TTS_ECHO_TAIL_MS
import com.google.ai.edge.gallery.customtasks.livetranslate.models.DEFAULT_LIVE_TRANSLATE_SYSTEM_PROMPT
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveClausePacingTracker
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveProgressiveClauseBuffer
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistoryEntry
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateMode
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslatePhase
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslatePreferencesStore
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSpeakerSide
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateTtsGroupTracker
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateTurn
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateTypedInputMode
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateUiState
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslatorWarmupHelper
import com.google.ai.edge.gallery.customtasks.livetranslate.models.ProgressiveClauseStep
import com.google.ai.edge.gallery.customtasks.livetranslate.models.ResolvedTranslationDirection
import com.google.ai.edge.gallery.customtasks.livetranslate.services.LiveTranslateHistoryMediaStore
import com.google.ai.edge.gallery.customtasks.livetranslate.services.LiveTranslateTtsSegment
import com.google.ai.edge.gallery.customtasks.livetranslate.services.cancelAsrListening
import com.google.ai.edge.gallery.customtasks.livetranslate.services.enqueueTranslatedTts
import com.google.ai.edge.gallery.customtasks.livetranslate.services.finishStreamingTts
import com.google.ai.edge.gallery.customtasks.livetranslate.services.isAsrRecordingOrPending
import com.google.ai.edge.gallery.customtasks.livetranslate.services.isSingleLocaleAsrEngine
import com.google.ai.edge.gallery.customtasks.livetranslate.services.prepareAsrEngine
import com.google.ai.edge.gallery.customtasks.livetranslate.services.prepareTtsEngine
import com.google.ai.edge.gallery.customtasks.livetranslate.services.prepareTtsEngineIfEvicted
import com.google.ai.edge.gallery.customtasks.livetranslate.services.releaseTtsAudioAfterStop
import com.google.ai.edge.gallery.customtasks.livetranslate.services.resetAsrSegmentAfterEchoIfIdle
import com.google.ai.edge.gallery.customtasks.livetranslate.services.restartAsrCleanly
import com.google.ai.edge.gallery.customtasks.livetranslate.services.scheduleLiveTextLanguageIdRefresh
import com.google.ai.edge.gallery.customtasks.livetranslate.services.scheduleSilenceAutoSubmit
import com.google.ai.edge.gallery.customtasks.livetranslate.services.speakSingleTurnOutLoud
import com.google.ai.edge.gallery.customtasks.livetranslate.services.startContinuousAsrListening
import com.google.ai.edge.gallery.customtasks.livetranslate.services.startStreamingTts
import com.google.ai.edge.gallery.customtasks.livetranslate.services.stopAsrForTurnSubmission
import com.google.ai.edge.gallery.customtasks.livetranslate.services.stopTtsPlayback
import com.google.ai.edge.gallery.customtasks.livetranslate.services.toggleHistoryEntryTtsReplay
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.withContext
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.services.PreparedTtsKeys
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.SpeechEngineKind
import com.google.ai.edge.gallery.data.supplementary.SpeechSelectionUseCase
import com.google.ai.edge.gallery.di.ApplicationScope
import com.google.ai.edge.gallery.di.DefaultDispatcher
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.gallery.runtime.voxnexus.VoxNexusTranslationContext
import com.google.ai.edge.gallery.services.asr.AsrEngineType
import com.google.ai.edge.gallery.services.asr.AsrModelRegistry
import com.google.ai.edge.gallery.services.asr.AsrService
import com.google.ai.edge.gallery.services.asr.AsrServiceProvider
import com.google.ai.edge.gallery.services.asr.AsrSettingsRepository
import com.google.ai.edge.gallery.services.asr.LiveChatEchoCancellationBridge
import com.google.ai.edge.gallery.services.tts.TtsServiceProvider
import com.google.ai.edge.gallery.services.tts.TtsSettingsRepository
import com.google.ai.edge.gallery.services.tts.TtsTextNormalizer
import com.google.ai.edge.litertlm.Contents
import com.google.mlkit.nl.languageid.IdentifiedLanguage
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.languageid.LanguageIdentifier
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal const val TAG = "AGLiveTranslateVM"
private const val MLKIT_LANGUAGE_ID_TIMEOUT_MS = 250L

@HiltViewModel
class LiveTranslateViewModel
@Inject
constructor(
  internal val preferencesStore: LiveTranslatePreferencesStore,
  internal val asrServiceProvider: AsrServiceProvider,
  internal val ttsServiceProvider: TtsServiceProvider,
  internal val asrSettingsRepository: AsrSettingsRepository,
  internal val ttsSettingsRepository: TtsSettingsRepository,
  internal val speechSelectionUseCase: SpeechSelectionUseCase,
  internal val pcmAudioPlayer: LiveChatPcmAudioPlayer,
  internal val audioSessionController: LiveChatAudioSessionController,
  internal val chatSessionRepository: com.google.ai.edge.gallery.data.ChatSessionRepository,
  internal val historyMediaStore: LiveTranslateHistoryMediaStore,
  @param:DefaultDispatcher internal val inferenceDispatcher: CoroutineDispatcher,
  @param:IoDispatcher internal val ioDispatcher: CoroutineDispatcher,
  @param:ApplicationScope
  internal val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
) : ViewModel() {

  private val initialYourLang = preferencesStore.getInitialYourLanguage()
  private val initialTheirLang = preferencesStore.getInitialTheirLanguage(initialYourLang)
  private val initialMode = preferencesStore.getInitialMode()

  internal val _uiState =
    MutableStateFlow(
      LiveTranslateUiState(
        theirLanguage = initialTheirLang,
        yourLanguage = initialYourLang,
        mode = initialMode,
        isHardwareAecSupported = audioSessionController.isHardwareAecSupported,
      )
    )
  val uiState: StateFlow<LiveTranslateUiState> = _uiState.asStateFlow()

  internal fun updateUiState(transform: (LiveTranslateUiState) -> LiveTranslateUiState) {
    _uiState.update(transform)
  }

  val selectedAsrModelID: StateFlow<String>
    get() = asrSettingsRepository.selectedModelId

  internal val selectedAsrEngineType: AsrEngineType?
    get() = AsrModelRegistry.resolveEngineType(selectedAsrModelID.value)

  val selectedTtsModelID: StateFlow<String>
    get() = ttsSettingsRepository.selectedTtsModelID

  internal val sessionEpoch = AtomicLong(0L)
  internal var activeInferenceJob: Job? = null
  @Volatile internal var activeInferenceModel: Model? = null
  @Volatile internal var latestKnownModel: Model? = null
  @Volatile internal var lastSpeakerSide: LiveTranslateSpeakerSide? = null

  internal var prepareAsrJob: Job? = null
  internal var prepareTtsJob: Job? = null
  internal var activeAsrService: AsrService? = null
  internal var historyObserverJob: Job? = null
  internal val sessionSaveMutex = kotlinx.coroutines.sync.Mutex()
  internal val deletedSessionIds: MutableSet<String> =
    java.util.concurrent.ConcurrentHashMap.newKeySet()
  internal var currentSessionIdInternal: String = java.util.UUID.randomUUID().toString()
  internal var currentSessionStartTimestampMs: Long = 0L
  internal var currentModelName: String = ""
  internal val pendingUserAudioByTurnId =
    java.util.concurrent.ConcurrentHashMap<String, Pair<String, Int>>()
  internal val pendingTranslatedAudioByTurnId =
    java.util.concurrent.ConcurrentHashMap<String, Pair<String, Int>>()
  internal val voiceClipRecorder = LiveChatVoiceClipRecorder()
  internal val ttsPcmClipBuffer = LiveChatPcmClipBuffer()
  @Volatile internal var activeTtsCaptureSessionId: String? = null
  @Volatile internal var activeTtsCaptureTurnId: String? = null
  @Volatile internal var dispatchedUtteranceWordCount: Int = 0
  @Volatile internal var dispatchedUtterancePrefix: String = ""
  @Volatile internal var latestFullTranscriptForPacing: String = ""
  @Volatile internal var latestConfirmedTranscriptForPacing: String = ""
  @Volatile internal var latestInterimTranscriptForPacing: String = ""
  internal val clausePacingTracker = LiveClausePacingTracker()
  internal val progressiveClauseBuffer = LiveProgressiveClauseBuffer()
  internal val progressiveClauseLock = Any()
  internal val translationRevisionLock = Any()
  internal data class ProgressiveTurnState(
    val revision: Long,
    val latestSourceText: String,
    val isClosed: Boolean,
    val isEndOfUtterance: Boolean,
    val direction: ResolvedTranslationDirection,
    val model: Model,
    val completedTranslation: String = "",
  )
  internal val turnRevisionStateById =
    java.util.concurrent.ConcurrentHashMap<String, ProgressiveTurnState>()
  internal val completedRevisionByTurnId =
    java.util.concurrent.ConcurrentHashMap<String, Long>()
  @Volatile internal var activeWorkerTurnId: String? = null
  @Volatile internal var activeWorkerTurnRevision: Long = 0L
  @Volatile internal var activeWorkerModel: Model? = null
  internal val activeDirectionByUtteranceGroupId =
    java.util.concurrent.ConcurrentHashMap<Long, ResolvedTranslationDirection>()
  internal val utteranceGroupCounter = AtomicLong(1L)
  @Volatile internal var currentActiveUtteranceGroupId: Long = 1L
  internal val ttsGroupTracker = LiveTranslateTtsGroupTracker()
  internal val ttsArmDispatchLock = Any()
  internal val warmupHelper = LiveTranslatorWarmupHelper()
  internal var liveTranslationQueue: Channel<LiveTranslateWorkItem>? = null
  internal var liveTranslationWorkerJob: Job? = null
  internal val pendingTranslationWorkCount = java.util.concurrent.atomic.AtomicInteger(0)
  internal val turnDirectionMutex = Mutex()
  internal val languageIdentifierLazy: Lazy<LanguageIdentifier> = lazy {
    LanguageIdentification.getClient(
      LanguageIdentificationOptions.Builder()
        .setConfidenceThreshold(LiveTranslateLanguageHelper.MLKIT_CLIENT_THRESHOLD)
        .build()
    )
  }
  internal var possibleLanguagesDetectorOverride: (suspend (String) -> Map<String, Float>)? = null
  @Volatile internal var latestDetectedAsrLanguageCode: String? = null
  @Volatile internal var latestDetectedAsrLanguageConfidence: Float = 0f
  internal var liveTextLidJob: Job? = null
  @Volatile internal var lastLiveTextLidSample: String = ""
  @Volatile internal var liveTextLidCache: Map<String, Float> = emptyMap()
  @Volatile internal var dispatchedSentenceCountInSegment: Int = 0
  @Volatile internal var lastDispatchedAsrLanguageState: Pair<String, Float>? = null

  internal data class LiveTranslateWorkItem(
    val turnEpoch: Long,
    val sessionId: String,
    val utteranceGroupId: Long,
    val turnId: String,
    val model: Model,
    val spokenText: String,
    val direction: ResolvedTranslationDirection,
    val isEndOfUtterance: Boolean,
    val turnRevision: Long = 1L,
    val isWarmupOnly: Boolean = false,
    val archivedSessionId: String? = null,
  )

  internal var asrRecordingJob: Job? = null
  internal var asrAmplitudeJob: Job? = null
  internal var silenceSubmitJob: Job? = null
  internal var postTtsEchoResetJob: Job? = null
  internal val silenceEndpointDetector = LiveChatSilenceEndpointDetector()
  internal val asrSessionEpoch = AtomicLong(0L)
  @Volatile internal var isStoppingAsr: Boolean = false
  @Volatile internal var confirmedAsrTranscript: String = ""
  @Volatile internal var latestRawAsrTranscript: String = ""
  @Volatile internal var ignoredEchoPrefix: String = ""

  internal var ttsPlaybackJob: Job? = null
  internal var ttsStopJob: Job? = null
  internal var ttsChannel: Channel<LiveTranslateTtsSegment>? = null
  internal val ttsPlaybackEpoch = AtomicLong(0L)
  internal val preparedTtsKeys = PreparedTtsKeys()
  internal val ttsServiceConnectionLostModelId = AtomicReference<String?>(null)
  @Volatile internal var lastTtsEndedAtMs: Long = 0L
  internal val recentSpokenTtsLock = Any()
  internal val recentSpokenTtsBuilder = StringBuilder()

  private var onRunningStateChangedCallback: (Boolean) -> Unit = {}

  init {
    observeLiveTranslateHistorySessions()
    viewModelScope.launch {
      asrSettingsRepository.selectedModelId.collect { prepareAsrEngine() }
    }
    viewModelScope.launch {
      combine(
          ttsSettingsRepository.selectedTtsModelID,
          ttsSettingsRepository.selectedTtsVoice,
        ) { modelId, voice ->
          modelId to voice
        }
        .distinctUntilChanged()
        .collect { prepareTtsEngine() }
    }
  }

  fun setRunningStateCallback(callback: (Boolean) -> Unit) {
    onRunningStateChangedCallback = callback
  }

  fun registerModel(model: Model) {
    latestKnownModel = model
    currentModelName = model.name
    onSubsystemReadinessChanged()
  }

  internal fun onSubsystemReadinessChanged() {
    val state = _uiState.value
    val modelReady = latestKnownModel?.instance != null
    val asrReady = state.asrReadiness == SpeechEngineReadiness.READY
    val ttsReady = state.ttsReadiness == SpeechEngineReadiness.READY || !state.mode.speaksOutLoud
    if (state.hasSpeechEngineError && (state.asrReadiness == SpeechEngineReadiness.ERROR || state.mode.speaksOutLoud)) {
      _uiState.update { it.copy(phase = LiveTranslatePhase.ERROR) }
      return
    }
    if (modelReady && asrReady && ttsReady) {
      if (state.phase == LiveTranslatePhase.WARMING || state.phase == LiveTranslatePhase.ERROR) {
        _uiState.update {
          it.copy(
            phase =
              if (it.isSessionListening) LiveTranslatePhase.LISTENING else LiveTranslatePhase.READY
          )
        }
      }
    } else if (state.phase != LiveTranslatePhase.WARMING && !state.isSessionListening) {
      _uiState.update { it.copy(phase = LiveTranslatePhase.WARMING) }
    }
  }

  /** Selects either "Their language" or "Your language", keeping both sides distinct. */
  fun selectLanguage(side: LiveTranslateSpeakerSide, language: Language) {
    val current = _uiState.value
    val updatedTheir: Language
    val updatedYour: Language
    if (side == LiveTranslateSpeakerSide.THEIR_LANGUAGE) {
      updatedTheir = language
      updatedYour = if (current.yourLanguage == language) current.theirLanguage else current.yourLanguage
    } else {
      updatedYour = language
      updatedTheir = if (current.theirLanguage == language) current.yourLanguage else current.theirLanguage
    }
    preferencesStore.saveLanguages(updatedTheir, updatedYour)
    _uiState.update {
      it.copy(
        theirLanguage = updatedTheir,
        yourLanguage = updatedYour,
      )
    }
    val singleLocale = isSingleLocaleAsrEngine()
    val listeningSideChanged =
      (updatedTheir != current.theirLanguage &&
        _uiState.value.activeListeningSide == LiveTranslateSpeakerSide.THEIR_LANGUAGE) ||
        (updatedYour != current.yourLanguage &&
          _uiState.value.activeListeningSide == LiveTranslateSpeakerSide.YOUR_LANGUAGE)
    if (!singleLocale || listeningSideChanged) {
      prepareAsrEngine()
      if (singleLocale && _uiState.value.isSessionListening) {
        restartAsrCleanly()
      }
    }
  }

  /** Swaps Their language and Your language cleanly on both Setup and Conversation views. */
  fun swapLanguages() {
    val current = _uiState.value
    val nextTheir = current.yourLanguage
    val nextYour = current.theirLanguage
    preferencesStore.saveLanguages(nextTheir, nextYour)
    val nextSide =
      if (current.activeListeningSide == LiveTranslateSpeakerSide.THEIR_LANGUAGE) {
        LiveTranslateSpeakerSide.YOUR_LANGUAGE
      } else {
        LiveTranslateSpeakerSide.THEIR_LANGUAGE
      }
    val nextTypedMode =
      when (current.typedInputMode) {
        LiveTranslateTypedInputMode.AUTO -> LiveTranslateTypedInputMode.AUTO
        LiveTranslateTypedInputMode.THEIR_TO_YOUR -> LiveTranslateTypedInputMode.YOUR_TO_THEIR
        LiveTranslateTypedInputMode.YOUR_TO_THEIR -> LiveTranslateTypedInputMode.THEIR_TO_YOUR
      }
    _uiState.update {
      it.copy(
        theirLanguage = nextTheir,
        yourLanguage = nextYour,
        activeListeningSide = nextSide,
        typedInputMode = nextTypedMode,
      )
    }
    prepareAsrEngine()
    if (current.isSessionListening && isSingleLocaleAsrEngine()) {
      restartAsrCleanly()
    }
  }

  /** Switches which speaker side a single-locale ASR engine is actively listening to. */
  fun setActiveSingleLocaleSide(side: LiveTranslateSpeakerSide) {
    val current = _uiState.value
    if (!current.mode.isTwoWay) return
    if (current.activeListeningSide == side) return
    _uiState.update { it.copy(activeListeningSide = side) }
    if (isSingleLocaleAsrEngine()) {
      prepareAsrEngine()
      if (current.isSessionListening) {
        restartAsrCleanly()
      }
    }
  }

  fun setMode(mode: LiveTranslateMode) {
    preferencesStore.saveMode(mode)
    val wasSpeaking = _uiState.value.isSpeakingTts
    _uiState.update {
      it.copy(
        mode = mode,
        activeListeningSide =
          if (!mode.isTwoWay) LiveTranslateSpeakerSide.THEIR_LANGUAGE else it.activeListeningSide,
      )
    }
    if (!mode.speaksOutLoud && wasSpeaking) {
      stopTtsPlayback()
    }
    if (!isSingleLocaleAsrEngine() || !mode.isTwoWay) {
      prepareAsrEngine()
    }
    if (!mode.isTwoWay && isSingleLocaleAsrEngine() && _uiState.value.isSessionListening) {
      restartAsrCleanly()
    }
    onSubsystemReadinessChanged()
  }

  /** Enters the active Live Translate view and starts continuous listening. */
  fun startConversationSession() {
    if (currentSessionStartTimestampMs == 0L) {
      currentSessionStartTimestampMs = System.currentTimeMillis()
    }
    _uiState.update { it.copy(hasStartedSession = true) }
    resumeListening()
  }

  /** Pauses active translation & returns to the Setup screen. */
  fun returnToSetupScreen() {
    pauseListening()
    _uiState.update { it.copy(hasStartedSession = false) }
  }

  fun resumeListening() {
    val state = _uiState.value
    if (state.hasSpeechEngineError && (state.asrReadiness == SpeechEngineReadiness.ERROR || state.mode.speaksOutLoud)) {
      reshowSpeechEngineError()
      return
    }
    if (currentSessionStartTimestampMs == 0L) {
      currentSessionStartTimestampMs = System.currentTimeMillis()
    }
    audioSessionController.activate()
    _uiState.update {
      it.copy(
        hasStartedSession = true,
        isSessionListening = true,
        isEchoCancellationActive = true,
        isHardwareAecSupported = audioSessionController.isHardwareAecSupported,
        phase = LiveTranslatePhase.LISTENING,
        errorMessage = null,
      )
    }
    if (!isAsrRecordingOrPending) {
      startContinuousAsrListening(clearTranscript = true)
    }
    enqueueTranslatorWarmupIfNeeded()
  }

  private fun enqueueTranslatorWarmupIfNeeded() {
    val state = _uiState.value
    if (!state.isTranslationEnabled) return
    val model = latestKnownModel ?: return
    if (model.instance == null) return
    val epoch = sessionEpoch.get()
    val queue = ensureTranslationQueue(epoch)
    val dummyDirection =
      ResolvedTranslationDirection(
        sourceLanguage = state.theirLanguage,
        targetLanguage = state.yourLanguage,
        speakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE,
      )
    queue.trySend(
      LiveTranslateWorkItem(
        turnEpoch = epoch,
        sessionId = currentSessionIdInternal,
        utteranceGroupId = currentActiveUtteranceGroupId,
        turnId = "",
        model = model,
        spokenText = "",
        direction = dummyDirection,
        isEndOfUtterance = false,
        isWarmupOnly = true,
      )
    )
  }

  fun cycleTypedInputMode() {
    _uiState.update { current ->
      current.copy(typedInputMode = current.typedInputMode.next())
    }
  }

  fun setTypedInputMode(mode: LiveTranslateTypedInputMode) {
    _uiState.update { current -> current.copy(typedInputMode = mode) }
  }

  fun submitTypedTextForTranslation(
    rawText: String,
    typedInputMode: LiveTranslateTypedInputMode = _uiState.value.typedInputMode,
  ) {
    val trimmed = rawText.trim()
    if (trimmed.isEmpty()) return
    if (_uiState.value.isSessionListening) {
      pauseListening()
    }
    if (currentSessionStartTimestampMs == 0L) {
      currentSessionStartTimestampMs = System.currentTimeMillis()
    }
    val state = _uiState.value
    val nextGroupId = allocateNextUtteranceGroup()
    _uiState.update { it.copy(activeUtteranceGroupId = nextGroupId) }

    viewModelScope.launch {
      val mlKitScores =
        if (typedInputMode == LiveTranslateTypedInputMode.AUTO) {
          identifyPossibleLanguageScores(trimmed)
        } else {
          emptyMap()
        }
      val direction =
        LiveTranslateLanguageHelper.resolveTypedInputDirection(
          utterance = trimmed,
          theirLanguage = state.theirLanguage,
          yourLanguage = state.yourLanguage,
          typedInputMode = typedInputMode,
          lastSpeakerSide = lastSpeakerSide,
          textLanguageConfidences = mlKitScores,
        )
      lastSpeakerSide = direction.speakerSide
      val model = latestKnownModel
      if (!state.isTranslationEnabled || model == null) {
        val turn =
          LiveTranslateTurn(
            id = UUID.randomUUID().toString(),
            sourceLanguage = direction.sourceLanguage,
            targetLanguage = direction.targetLanguage,
            speakerSide = direction.speakerSide,
            sourceText = trimmed,
            translatedText = "",
            isTranslating = false,
            isExpanded = true,
            isTranscriptionOnly = true,
            utteranceGroupId = nextGroupId,
          )
        _uiState.update { current -> current.copy(turns = current.turns + turn, errorMessage = null) }
        applicationScope.launch(ioDispatcher) { autoSaveCurrentSession() }
        return@launch
      }
      enqueueUtteranceTurnForTranslation(
        model = model,
        spokenText = trimmed,
        spokenAudioPcm16 = null,
        utteranceGroupId = nextGroupId,
        isClosed = true,
        isEndOfUtterance = true,
        explicitDirection = direction,
      )
    }
  }

  fun editUtteranceCard(
    turnIds: List<String>,
    newSourceText: String,
    newTranslatedText: String,
  ) {
    val primaryId = turnIds.firstOrNull() ?: return
    val secondaryIds = turnIds.drop(1).toSet()
    val cleanSource = newSourceText.trim()
    val cleanTranslation = newTranslatedText.trim()
    if (cleanSource.isEmpty() && cleanTranslation.isEmpty()) return

    synchronized(translationRevisionLock) {
      secondaryIds.forEach { id ->
        turnRevisionStateById.remove(id)
        completedRevisionByTurnId.remove(id)
      }
      turnRevisionStateById[primaryId]?.let { cur ->
        turnRevisionStateById[primaryId] =
          cur.copy(
            revision = cur.revision + 1L,
            latestSourceText = cleanSource,
            isClosed = true,
            completedTranslation = cleanTranslation,
          )
      }
    }

    _uiState.update { current ->
      val updatedTurns =
        current.turns.mapNotNull { turn ->
          when (turn.id) {
            in secondaryIds -> null
            primaryId ->
              turn.copy(
                sourceText = cleanSource,
                translatedText = cleanTranslation,
                isTranslating = false,
                isTranscriptionOnly = cleanTranslation.isBlank() && !current.isTranslationEnabled,
                translatedAudioFilePath = null,
                translatedAudioSampleRateHz = 0,
              )
            else -> turn
          }
        }
      current.copy(turns = updatedTurns)
    }
    applicationScope.launch(ioDispatcher) { autoSaveCurrentSession() }
  }

  fun retranslateUtteranceCard(turnIds: List<String>, editedSourceText: String? = null) {
    val primaryId = turnIds.firstOrNull() ?: return
    val secondaryIds = turnIds.drop(1).toSet()
    val model = latestKnownModel
    if (model == null) {
      _uiState.update {
        it.copy(errorMessage = preferencesStore.getString(R.string.history_retranslate_load_model_hint))
      }
      return
    }
    val currentTurns = _uiState.value.turns
    val matchingTurns = currentTurns.filter { it.id == primaryId || it.id in secondaryIds }
    val primary = matchingTurns.firstOrNull() ?: return
    val targetSource =
      (editedSourceText?.trim()
          ?: LiveTranslateSentenceStreamer.joinClauses(matchingTurns.map { it.sourceText }))
        .trim()
    if (targetSource.isEmpty()) return

    val direction =
      ResolvedTranslationDirection(
        sourceLanguage = primary.sourceLanguage,
        targetLanguage = primary.targetLanguage,
        speakerSide = primary.speakerSide,
      )
    val turnEpoch = sessionEpoch.get()
    val nextRev: Long
    synchronized(translationRevisionLock) {
      secondaryIds.forEach { id ->
        turnRevisionStateById.remove(id)
        completedRevisionByTurnId.remove(id)
      }
      val prev = turnRevisionStateById[primaryId]
      nextRev = (prev?.revision ?: 0L) + 1L
      turnRevisionStateById[primaryId] =
        ProgressiveTurnState(
          revision = nextRev,
          latestSourceText = targetSource,
          isClosed = true,
          isEndOfUtterance = false,
          direction = direction,
          model = model,
          completedTranslation = primary.translatedText,
        )
      if (activeWorkerTurnId == primaryId && activeWorkerTurnRevision < nextRev) {
        activeWorkerModel?.let { m -> runCatching { m.runtimeHelper.stopResponse(m) } }
      }
    }

    warmupHelper.preemptActiveWarmupIfRunning()
    _uiState.update { current ->
      val updatedTurns =
        current.turns.mapNotNull { turn ->
          when (turn.id) {
            in secondaryIds -> null
            primaryId ->
              turn.copy(
                sourceText = targetSource,
                isTranslating = true,
                isTranscriptionOnly = false,
                translatedAudioFilePath = null,
                translatedAudioSampleRateHz = 0,
              )
            else -> turn
          }
        }
      current.copy(turns = updatedTurns, isRunningInference = true, errorMessage = null)
    }
    onRunningStateChangedCallback(true)

    val queue = ensureTranslationQueue(turnEpoch)
    pendingTranslationWorkCount.incrementAndGet()
    queue.trySend(
      LiveTranslateWorkItem(
        turnEpoch = turnEpoch,
        sessionId = currentSessionIdInternal,
        utteranceGroupId = primary.utteranceGroupId,
        turnId = primaryId,
        model = model,
        spokenText = targetSource,
        direction = direction,
        isEndOfUtterance = false,
        turnRevision = nextRev,
      )
    )
  }

  fun pauseListening() {
    warmupHelper.invalidateConversation()
    cancelAsrListening()
    cancelActiveInferenceAndTts(markInterrupted = true)
    audioSessionController.deactivate()
    val nextGroup = allocateNextUtteranceGroup()
    _uiState.update {
      it.copy(
        isSessionListening = false,
        isEchoCancellationActive = false,
        phase = LiveTranslatePhase.PAUSED,
        activeUtteranceGroupId = nextGroup,
        liveTranscript = "",
        liveConfirmedTranscript = "",
        liveInterimTranscript = "",
        liveDetectedAsrLanguageCode = null,
        liveDetectedAsrLanguageConfidence = 0f,
        liveDetectedTextLanguageConfidences = emptyMap(),
        silenceEndpointStatus = SilenceEndpointStatus(),
        audioLevel = 0f,
      )
    }
  }

  internal fun allocateNextUtteranceGroup(): Long {
    val next = utteranceGroupCounter.incrementAndGet()
    currentActiveUtteranceGroupId = next
    return next
  }

  fun toggleTurnExpanded(turnId: String) {
    _uiState.update { current ->
      current.copy(
        turns =
          current.turns.map { turn ->
            if (turn.id == turnId) turn.copy(isExpanded = !turn.isExpanded) else turn
          }
      )
    }
  }

  fun replayUtteranceTurns(turns: List<LiveTranslateTurn>) {
    val speakableTurns = turns.filter { it.translatedText.isNotBlank() }
    if (speakableTurns.isEmpty()) return
    val speakableIds = speakableTurns.map { it.id }.toSet()
    val current = _uiState.value
    if (current.isSpeakingTts && current.replayingTurnId in speakableIds) {
      stopTtsPlayback()
      if (!current.isSessionListening && !current.isRunningInference) {
        audioSessionController.deactivate()
        _uiState.update { it.copy(phase = LiveTranslatePhase.PAUSED) }
      }
      return
    }
    audioSessionController.activate()
    val first = speakableTurns.first()
    startStreamingTts(
      replayingTurnId = first.id,
      captureSessionId = if (speakableTurns.any { it.translatedAudioFilePath.isNullOrBlank() }) currentSessionIdInternal else null,
      captureTurnId = first.id,
    )
    for (turn in speakableTurns) {
      val chunks =
        TtsTextNormalizer.segmentTextForLiveStreaming(
          text = turn.translatedText,
          maxUnpunctuatedChars = 160,
        )
      if (chunks.isNotEmpty()) {
        for (chunk in chunks) {
          enqueueTranslatedTts(
            text = chunk.text,
            targetLanguage = turn.targetLanguage,
            turnId = turn.id,
          )
        }
      } else {
        enqueueTranslatedTts(
          text = turn.translatedText,
          targetLanguage = turn.targetLanguage,
          turnId = turn.id,
        )
      }
    }
    finishStreamingTts()
  }

  fun replayTurnTranslation(turn: LiveTranslateTurn) {
    replayUtteranceTurns(listOf(turn))
  }

  suspend fun loadHistoryAudio(path: String?): ByteArray? =
    withContext(ioDispatcher) { historyMediaStore.loadPcmAudio(path) }

  fun toggleHistoryEntryReplay(entry: LiveTranslateHistoryEntry) {
    toggleHistoryEntryTtsReplay(entry)
  }

  fun stopHistoryAudioReplay() {
    if (_uiState.value.isSpeakingTts && _uiState.value.replayingTurnId != null) {
      stopTtsPlayback()
      if (!_uiState.value.isSessionListening && !_uiState.value.isRunningInference) {
        audioSessionController.deactivate()
      }
    }
  }

  internal fun onUserBargeInDetected(
    newlySpokenText: String,
    confirmedText: String = "",
    interimText: String = newlySpokenText,
    detectedLanguageCode: String? = null,
    languageConfidence: Float = 0f,
  ) {
    cancelActiveInferenceAndTts(markInterrupted = true)
    latestDetectedAsrLanguageCode = detectedLanguageCode
    latestDetectedAsrLanguageConfidence = languageConfidence
    val nowMs = SystemClock.elapsedRealtime()
    val changed = silenceEndpointDetector.onUserTranscriptUpdated(newlySpokenText, nowMs)
    if (changed && newlySpokenText.isNotBlank()) {
      voiceClipRecorder.markSpeechActivity()
    }
    val endpointStatus =
      silenceEndpointDetector.status(
        hasPendingTranscript = newlySpokenText.isNotBlank(),
        isFinalizingAsr = isStoppingAsr,
        nowMs = nowMs,
      )
    _uiState.update {
      it.copy(
        phase = LiveTranslatePhase.LISTENING,
        liveTranscript = newlySpokenText,
        liveConfirmedTranscript = confirmedText,
        liveInterimTranscript = interimText,
        liveDetectedAsrLanguageCode = detectedLanguageCode,
        liveDetectedAsrLanguageConfidence = languageConfidence,
        silenceEndpointStatus = endpointStatus,
      )
    }
    if (newlySpokenText.isNotBlank()) {
      scheduleLiveTextLanguageIdRefresh(
        utterance = newlySpokenText,
        asrLanguageCode = detectedLanguageCode,
        asrConfidence = languageConfidence,
      )
    }
    if (changed || silenceSubmitJob?.isActive != true) {
      scheduleSilenceAutoSubmit()
    }
  }

  internal fun cancelActiveInferenceAndTts(markInterrupted: Boolean) {
    sessionEpoch.incrementAndGet()
    val wasRunning = _uiState.value.isRunningInference
    liveTextLidJob?.cancel()
    liveTextLidJob = null
    lastLiveTextLidSample = ""
    liveTextLidCache = emptyMap()
    liveTranslationQueue?.close()
    liveTranslationQueue = null
    liveTranslationWorkerJob?.cancel()
    liveTranslationWorkerJob = null
    activeInferenceJob?.cancel()
    activeInferenceJob = null
    pendingTranslationWorkCount.set(0)
    synchronized(ttsArmDispatchLock) { ttsGroupTracker.reset() }
    synchronized(progressiveClauseLock) { progressiveClauseBuffer.reset() }
    warmupHelper.invalidateConversation()
    synchronized(translationRevisionLock) {
      turnRevisionStateById.clear()
      completedRevisionByTurnId.clear()
      activeWorkerTurnId = null
      activeWorkerTurnRevision = 0L
      activeWorkerModel = null
    }
    dispatchedUtteranceWordCount = 0
    dispatchedUtterancePrefix = ""
    latestFullTranscriptForPacing = ""
    latestConfirmedTranscriptForPacing = ""
    latestInterimTranscriptForPacing = ""
    clausePacingTracker.reset()
    dispatchedSentenceCountInSegment = 0
    lastDispatchedAsrLanguageState = null
    if (wasRunning) {
      activeInferenceModel?.let { model -> runCatching { model.runtimeHelper.stopResponse(model) } }
    }
    activeInferenceModel = null
    stopTtsPlayback()
    onRunningStateChangedCallback(false)
    _uiState.update { current ->
      current.copy(
        isRunningInference = false,
        turns =
          current.turns.map { turn ->
            if (turn.isTranslating) {
              turn.copy(isTranslating = false, wasInterrupted = markInterrupted)
            } else {
              turn
            }
          },
      )
    }
  }

  internal fun isCarriedOverAsrLanguage(
    detectedLanguageCode: String?,
    detectedLanguageConfidence: Float,
  ): Boolean {
    if (dispatchedSentenceCountInSegment <= 0 || detectedLanguageCode.isNullOrBlank()) return false
    val prev = lastDispatchedAsrLanguageState ?: return false
    return prev.first == detectedLanguageCode &&
      kotlin.math.abs(prev.second - detectedLanguageConfidence) < 1e-4f
  }

  internal suspend fun identifyPossibleLanguageScores(text: String): Map<String, Float> {
    val sample = text.trim().take(260)
    if (sample.isEmpty()) return emptyMap()
    possibleLanguagesDetectorOverride?.let { override ->
      return runCatching { override(sample) }.getOrDefault(emptyMap())
    }
    val identifier = runCatching { languageIdentifierLazy.value }.getOrNull() ?: return emptyMap()
    val identified =
      withTimeoutOrNull(MLKIT_LANGUAGE_ID_TIMEOUT_MS) {
        suspendCancellableCoroutine<List<IdentifiedLanguage>> { cont ->
          runCatching {
            identifier
              .identifyPossibleLanguages(sample)
              .addOnSuccessListener { results ->
                if (cont.isActive) cont.resume(results.orEmpty())
              }
              .addOnFailureListener {
                if (cont.isActive) cont.resume(emptyList())
              }
              .addOnCanceledListener {
                if (cont.isActive) cont.resume(emptyList())
              }
          }.onFailure {
            if (cont.isActive) cont.resume(emptyList())
          }
        }
      }.orEmpty()
    if (identified.isEmpty()) return emptyMap()
    val scores = HashMap<String, Float>(identified.size)
    for (item in identified) {
      val iso = LiveTranslateLanguageHelper.normalizeLanguageIsoCode(item.languageTag)
      if (iso.isEmpty() || iso == "und") continue
      val existing = scores[iso] ?: 0f
      if (item.confidence > existing) {
        scores[iso] = item.confidence
      }
    }
    return scores
  }

  internal suspend fun resolveHybridTurnDirection(
    utterance: String,
    state: LiveTranslateUiState,
    asrDetectedLanguageCode: String?,
    asrDetectedConfidence: Float,
    isCarriedOverAsrLanguage: Boolean = false,
  ): ResolvedTranslationDirection {
    val singleLocaleSide = if (isSingleLocaleAsrEngine()) state.activeListeningSide else null
    // When an earlier sentence in the same continuous ASR segment already consumed this acoustic
    // tag without a fresh <lang> update, cap it to a soft prior so ML Kit can handle switches.
    val effectiveAsrConfidence =
      if (isCarriedOverAsrLanguage) {
        asrDetectedConfidence.coerceAtMost(
          LiveTranslateLanguageHelper.ACOUSTIC_HIGH_CONFIDENCE_THRESHOLD - 0.10f
        )
      } else {
        asrDetectedConfidence
      }
    val hasConfidentAcoustic =
      LiveTranslateLanguageHelper.hasHighConfidenceAcousticDirection(
        theirLanguage = state.theirLanguage,
        yourLanguage = state.yourLanguage,
        mode = state.mode,
        singleLocaleActiveSide = singleLocaleSide,
        asrDetectedLanguageCode = asrDetectedLanguageCode,
        asrDetectedConfidence = effectiveAsrConfidence,
      )
    val mlKitScores =
      if (hasConfidentAcoustic) {
        emptyMap()
      } else {
        val sample = utterance.trim().take(260)
        if (sample.isNotEmpty() && sample == lastLiveTextLidSample) {
          liveTextLidCache
        } else {
          identifyPossibleLanguageScores(utterance)
        }
      }
    val trace =
      LiveTranslateLanguageHelper.resolveDirectionWithTrace(
        utterance = utterance,
        theirLanguage = state.theirLanguage,
        yourLanguage = state.yourLanguage,
        mode = state.mode,
        singleLocaleActiveSide = singleLocaleSide,
        lastSpeakerSide = lastSpeakerSide,
        asrDetectedLanguageCode = asrDetectedLanguageCode,
        asrDetectedConfidence = effectiveAsrConfidence,
        textLanguageConfidences = mlKitScores,
      )
    runCatching {
      Log.i(
        TAG,
        "[LT-LID][Router] resolveDirection text=\"${utterance.trim().take(80)}\" pair=${state.theirLanguage}<->${state.yourLanguage} " +
          "asr=${asrDetectedLanguageCode}(raw=${String.format(java.util.Locale.US, "%.3f", asrDetectedConfidence)}, eff=${String.format(java.util.Locale.US, "%.3f", effectiveAsrConfidence)}, carriedOver=$isCarriedOverAsrLanguage) " +
          "skipMlKit=$hasConfidentAcoustic mlKit=$mlKitScores -> ${trace.direction.sourceLanguage}->${trace.direction.targetLanguage} (${trace.direction.speakerSide}) " +
          "tier=${trace.tier} [${trace.detail}]",
      )
    }
    return trace.direction
  }

  internal fun submitCurrentSpokenUtterance() {
    val state = _uiState.value
    val model = latestKnownModel
    if (state.isTranslationEnabled && model == null) return
    if (isStoppingAsr) return
    stopAsrForTurnSubmission {
      spokenText,
      spokenAudioPcm16,
      detectedLanguageCode,
      detectedLanguageConfidence,
      isCarriedOverAsrLanguage ->
      val trimmed = spokenText.trim()
      val submittedGroupId = currentActiveUtteranceGroupId
      val nextGroupId = allocateNextUtteranceGroup()
      _uiState.update { it.copy(activeUtteranceGroupId = nextGroupId) }

      val currentDispatchedWords = dispatchedUtteranceWordCount
      val currentDispatchedPrefix = dispatchedUtterancePrefix
      dispatchedUtteranceWordCount = 0
      dispatchedUtterancePrefix = ""
      latestFullTranscriptForPacing = ""
      latestConfirmedTranscriptForPacing = ""
      latestInterimTranscriptForPacing = ""
      clausePacingTracker.reset()
      val hadStreamingTurns = ttsGroupTracker.hasTurns(submittedGroupId)
      val tailText =
        LiveTranslateSentenceStreamer
          .stripDispatchedPrefix(
            fullText = trimmed,
            confirmedText = "",
            interimText = trimmed,
            dispatchedPrefixText = currentDispatchedPrefix,
            dispatchedWordCount = currentDispatchedWords,
          )
          .remainingFullText
          .trim()
      val hadOpenBeforeEnd: Boolean
      val endStep: ProgressiveClauseStep?
      synchronized(progressiveClauseLock) {
        hadOpenBeforeEnd = progressiveClauseBuffer.currentOpenId != null
        endStep =
          progressiveClauseBuffer.closeAtUtteranceEnd(trailingTailText = tailText) {
            UUID.randomUUID().toString()
          }
      }

      val currentState = _uiState.value
      runCatching {
        Log.i(
          TAG,
          "[LT-LID][Router] submitUtterance tailText=\"${tailText.take(80)}\" hadOpen=$hadOpenBeforeEnd hadStreamingTurns=$hadStreamingTurns asrLang=$detectedLanguageCode asrConf=${String.format(java.util.Locale.US, "%.3f", detectedLanguageConfidence)} carriedOver=$isCarriedOverAsrLanguage",
        )
      }
      when {
        !currentState.isTranslationEnabled -> {
          if (tailText.isNotEmpty()) {
            if (endStep != null && endStep.isExpandingExisting) {
              _uiState.update { cur ->
                cur.copy(
                  turns =
                    cur.turns.map { turn ->
                      if (turn.id == endStep.clauseId) turn.copy(sourceText = endStep.fullSourceText)
                      else turn
                    }
                )
              }
              if (spokenAudioPcm16 != null && spokenAudioPcm16.size >= 2) {
                persistTurnUserAudioAndSave(
                  sessionId = currentSessionIdInternal,
                  turnId = endStep.clauseId,
                  pcmBytes = spokenAudioPcm16,
                  sampleRateHz = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
                )
              } else {
                applicationScope.launch(ioDispatcher) { autoSaveCurrentSession() }
              }
            } else {
              recordTranscriptionOnlyTurn(
                spokenText = tailText,
                spokenAudioPcm16 = spokenAudioPcm16,
                utteranceGroupId = submittedGroupId,
                detectedLanguageCode = detectedLanguageCode,
                detectedLanguageConfidence = detectedLanguageConfidence,
                isCarriedOverAsrLanguage = isCarriedOverAsrLanguage,
              )
            }
          } else if (spokenAudioPcm16 != null && spokenAudioPcm16.size >= 2) {
            attachTrailingAudioToLastUtteranceTurn(spokenAudioPcm16, submittedGroupId)
          }
          if (_uiState.value.isSessionListening && !isAsrRecordingOrPending) {
            _uiState.update { it.copy(phase = LiveTranslatePhase.LISTENING) }
            startContinuousAsrListening(clearTranscript = true)
          }
        }
        model != null && hadOpenBeforeEnd && endStep != null && tailText.isEmpty() -> {
          if (spokenAudioPcm16 != null && spokenAudioPcm16.size >= 2) {
            persistTurnUserAudioAndSave(
              sessionId = currentSessionIdInternal,
              turnId = endStep.clauseId,
              pcmBytes = spokenAudioPcm16,
              sampleRateHz = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
            )
          }
          closeOpenUtteranceTurnAtEnd(
            turnId = endStep.clauseId,
            model = model,
            sessionId = currentSessionIdInternal,
            utteranceGroupId = submittedGroupId,
          )
        }
        model != null && endStep != null && endStep.isExpandingExisting && tailText.isNotEmpty() -> {
          expandUtteranceTurnForTranslation(
            turnId = endStep.clauseId,
            model = model,
            spokenText = endStep.fullSourceText,
            spokenAudioPcm16 = spokenAudioPcm16,
            utteranceGroupId = submittedGroupId,
            isClosed = true,
            isEndOfUtterance = true,
            detectedLanguageCode = detectedLanguageCode,
            detectedLanguageConfidence = detectedLanguageConfidence,
            isCarriedOverAsrLanguage = isCarriedOverAsrLanguage,
          )
        }
        model != null && (tailText.isNotEmpty() || hadStreamingTurns) -> {
          enqueueUtteranceTurnForTranslation(
            turnId = endStep?.clauseId ?: UUID.randomUUID().toString(),
            model = model,
            spokenText = tailText,
            spokenAudioPcm16 = spokenAudioPcm16,
            utteranceGroupId = submittedGroupId,
            isClosed = true,
            isEndOfUtterance = true,
            detectedLanguageCode = detectedLanguageCode,
            detectedLanguageConfidence = detectedLanguageConfidence,
            isCarriedOverAsrLanguage = isCarriedOverAsrLanguage,
          )
        }
        else -> {
          if (_uiState.value.isSessionListening) {
            _uiState.update { it.copy(phase = LiveTranslatePhase.LISTENING) }
            startContinuousAsrListening(clearTranscript = true)
          }
        }
      }
    }
  }

  private fun attachTrailingAudioToLastUtteranceTurn(pcmBytes: ByteArray, groupId: Long) {
    val lastTurnId =
      ttsGroupTracker.turnIdsForGroup(groupId).lastOrNull()
        ?: _uiState.value.turns.lastOrNull { it.utteranceGroupId == groupId }?.id
        ?: _uiState.value.turns.lastOrNull()?.id
        ?: return
    persistTurnUserAudioAndSave(
      sessionId = currentSessionIdInternal,
      turnId = lastTurnId,
      pcmBytes = pcmBytes,
      sampleRateHz = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
    )
  }

  private suspend fun recordTranscriptionOnlyTurn(
    spokenText: String,
    spokenAudioPcm16: ByteArray? = null,
    utteranceGroupId: Long = currentActiveUtteranceGroupId,
    detectedLanguageCode: String? = null,
    detectedLanguageConfidence: Float = 0f,
    isCarriedOverAsrLanguage: Boolean = false,
  ) {
    val state = _uiState.value
    val direction =
      turnDirectionMutex.withLock {
        resolveHybridTurnDirection(
          utterance = spokenText,
          state = state,
          asrDetectedLanguageCode = detectedLanguageCode,
          asrDetectedConfidence = detectedLanguageConfidence,
          isCarriedOverAsrLanguage = isCarriedOverAsrLanguage,
        ).also { lastSpeakerSide = it.speakerSide }
      }
    if (currentSessionStartTimestampMs == 0L) {
      currentSessionStartTimestampMs = System.currentTimeMillis()
    }
    val turnId = UUID.randomUUID().toString()
    val sessionId = currentSessionIdInternal
    val turn =
      LiveTranslateTurn(
        id = turnId,
        sourceLanguage = direction.sourceLanguage,
        targetLanguage = direction.targetLanguage,
        speakerSide = direction.speakerSide,
        sourceText = spokenText,
        translatedText = "",
        isTranslating = false,
        isExpanded = true,
        isTranscriptionOnly = true,
        utteranceGroupId = utteranceGroupId,
      )
    _uiState.update { current ->
      current.copy(
        turns = current.turns + turn,
        errorMessage = null,
        phase =
          if (current.isSessionListening) LiveTranslatePhase.LISTENING
          else LiveTranslatePhase.PAUSED,
      )
    }
    if (spokenAudioPcm16 != null && spokenAudioPcm16.size >= 2) {
      persistTurnUserAudioAndSave(
        sessionId = sessionId,
        turnId = turnId,
        pcmBytes = spokenAudioPcm16,
        sampleRateHz = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
      )
    } else {
      applicationScope.launch(ioDispatcher) { autoSaveCurrentSession() }
    }
    if (_uiState.value.isSessionListening) {
      startContinuousAsrListening(clearTranscript = true)
    }
  }

  internal suspend fun enqueueLiveSentenceClause(
    step: ProgressiveClauseStep,
    spokenAudioPcm16: ByteArray?,
    detectedLanguageCode: String? = null,
    detectedLanguageConfidence: Float = 0f,
    isCarriedOverAsrLanguage: Boolean = false,
  ) {
    val model = latestKnownModel ?: return
    if (step.isExpandingExisting) {
      expandUtteranceTurnForTranslation(
        turnId = step.clauseId,
        model = model,
        spokenText = step.fullSourceText,
        spokenAudioPcm16 = spokenAudioPcm16,
        utteranceGroupId = currentActiveUtteranceGroupId,
        isClosed = step.shouldCloseAfterCommit,
        isEndOfUtterance = false,
        detectedLanguageCode = detectedLanguageCode,
        detectedLanguageConfidence = detectedLanguageConfidence,
        isCarriedOverAsrLanguage = isCarriedOverAsrLanguage,
      )
    } else {
      enqueueUtteranceTurnForTranslation(
        turnId = step.clauseId,
        model = model,
        spokenText = step.fullSourceText,
        spokenAudioPcm16 = spokenAudioPcm16,
        utteranceGroupId = currentActiveUtteranceGroupId,
        isClosed = step.shouldCloseAfterCommit,
        isEndOfUtterance = false,
        detectedLanguageCode = detectedLanguageCode,
        detectedLanguageConfidence = detectedLanguageConfidence,
        isCarriedOverAsrLanguage = isCarriedOverAsrLanguage,
      )
    }
  }

  internal suspend fun enqueueLiveSentenceTranslation(
    spokenText: String,
    spokenAudioPcm16: ByteArray?,
    detectedLanguageCode: String? = null,
    detectedLanguageConfidence: Float = 0f,
    isCarriedOverAsrLanguage: Boolean = false,
  ) {
    val model = latestKnownModel ?: return
    enqueueUtteranceTurnForTranslation(
      model = model,
      spokenText = spokenText,
      spokenAudioPcm16 = spokenAudioPcm16,
      utteranceGroupId = currentActiveUtteranceGroupId,
      isClosed = true,
      isEndOfUtterance = false,
      detectedLanguageCode = detectedLanguageCode,
      detectedLanguageConfidence = detectedLanguageConfidence,
      isCarriedOverAsrLanguage = isCarriedOverAsrLanguage,
    )
  }

  private suspend fun expandUtteranceTurnForTranslation(
    turnId: String,
    model: Model,
    spokenText: String,
    spokenAudioPcm16: ByteArray?,
    utteranceGroupId: Long,
    isClosed: Boolean,
    isEndOfUtterance: Boolean,
    detectedLanguageCode: String? = null,
    detectedLanguageConfidence: Float = 0f,
    isCarriedOverAsrLanguage: Boolean = false,
  ) {
    val state = _uiState.value
    val turnEpoch = sessionEpoch.get()
    val sessionId = currentSessionIdInternal
    val cleanSpoken = spokenText.trim()
    val revSnapshot: Pair<Long, ProgressiveTurnState>?
    synchronized(translationRevisionLock) {
      val prev = turnRevisionStateById[turnId]
      revSnapshot =
        if (prev != null) {
          val nextRev = prev.revision + 1L
          val nextState =
            prev.copy(
              revision = nextRev,
              latestSourceText = cleanSpoken,
              isClosed = isClosed || prev.isClosed,
              isEndOfUtterance = isEndOfUtterance || prev.isEndOfUtterance,
              model = model,
            )
          turnRevisionStateById[turnId] = nextState
          if (activeWorkerTurnId == turnId && activeWorkerTurnRevision < nextRev) {
            activeWorkerModel?.let { m -> runCatching { m.runtimeHelper.stopResponse(m) } }
          }
          nextRev to nextState
        } else {
          null
        }
    }
    if (revSnapshot == null) {
      enqueueUtteranceTurnForTranslation(
        turnId = turnId,
        model = model,
        spokenText = cleanSpoken,
        spokenAudioPcm16 = spokenAudioPcm16,
        utteranceGroupId = utteranceGroupId,
        isClosed = isClosed,
        isEndOfUtterance = isEndOfUtterance,
        detectedLanguageCode = detectedLanguageCode,
        detectedLanguageConfidence = detectedLanguageConfidence,
        isCarriedOverAsrLanguage = isCarriedOverAsrLanguage,
      )
      return
    }

    val (nextRev, nextState) = revSnapshot
    if (isEndOfUtterance) {
      synchronized(ttsArmDispatchLock) { ttsGroupTracker.markPendingEndOfUtterance(utteranceGroupId) }
    }

    _uiState.update { current ->
      current.copy(
        phase =
          if (isEndOfUtterance) LiveTranslatePhase.TRANSLATING
          else if (current.isSessionListening) LiveTranslatePhase.LISTENING
          else LiveTranslatePhase.TRANSLATING,
        isRunningInference = true,
        turns =
          current.turns.map { turn ->
            if (turn.id == turnId) {
              turn.copy(sourceText = cleanSpoken, isTranslating = true)
            } else {
              turn
            }
          },
        errorMessage = null,
      )
    }
    onRunningStateChangedCallback(true)

    if (spokenAudioPcm16 != null && spokenAudioPcm16.size >= 2) {
      persistTurnUserAudioAndSave(
        sessionId = sessionId,
        turnId = turnId,
        pcmBytes = spokenAudioPcm16,
        sampleRateHz = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
      )
    } else {
      applicationScope.launch(ioDispatcher) { autoSaveCurrentSession() }
    }

    val queue = ensureTranslationQueue(turnEpoch)
    warmupHelper.preemptActiveWarmupIfRunning()
    pendingTranslationWorkCount.incrementAndGet()
    queue.trySend(
      LiveTranslateWorkItem(
        turnEpoch = turnEpoch,
        sessionId = sessionId,
        utteranceGroupId = utteranceGroupId,
        turnId = turnId,
        model = model,
        spokenText = cleanSpoken,
        direction = nextState.direction,
        isEndOfUtterance = nextState.isEndOfUtterance,
        turnRevision = nextRev,
      )
    )

    if (isEndOfUtterance) {
      finalizeUtteranceEndSideEffects(
        state = state,
        direction = nextState.direction,
        sessionId = sessionId,
        utteranceGroupId = utteranceGroupId,
      )
    }
  }

  private fun closeOpenUtteranceTurnAtEnd(
    turnId: String,
    model: Model,
    sessionId: String,
    utteranceGroupId: Long,
  ) {
    val state = _uiState.value
    val turnEpoch = sessionEpoch.get()
    val resolved: ProgressiveTurnState?
    val alreadyCompleted: Boolean
    synchronized(translationRevisionLock) {
      val cur = turnRevisionStateById[turnId]
      if (cur == null) {
        resolved = null
        alreadyCompleted = false
      } else {
        val next = cur.copy(isClosed = true, isEndOfUtterance = true)
        turnRevisionStateById[turnId] = next
        resolved = next
        alreadyCompleted = completedRevisionByTurnId[turnId] == next.revision
      }
    }
    if (resolved == null) {
      applicationScope.launch {
        enqueueUtteranceTurnForTranslation(
          model = model,
          spokenText = "",
          spokenAudioPcm16 = null,
          utteranceGroupId = utteranceGroupId,
          isClosed = true,
          isEndOfUtterance = true,
        )
      }
      return
    }
    val speaksOutLoud = state.mode.speaksOutLoud && state.isTranslationEnabled
    synchronized(ttsArmDispatchLock) {
      if (alreadyCompleted) {
        val step =
          ttsGroupTracker.onTurnCompleted(
            groupId = utteranceGroupId,
            turnId = turnId,
            finalTranslatedText = resolved.completedTranslation,
            targetLanguage = resolved.direction.targetLanguage,
            isEndOfUtterance = true,
          )
        if (speaksOutLoud) {
          for (chunk in step.chunksToSpeak) {
            enqueueTranslatedTts(
              text = chunk.text,
              targetLanguage = chunk.targetLanguage,
              turnId = chunk.turnId,
            )
          }
          if (step.shouldCloseStream) {
            finishStreamingTts()
          }
        }
      } else {
        ttsGroupTracker.markPendingEndOfUtterance(utteranceGroupId)
      }
    }
    if (!alreadyCompleted && !_uiState.value.isRunningInference) {
      val queue = ensureTranslationQueue(turnEpoch)
      pendingTranslationWorkCount.incrementAndGet()
      queue.trySend(
        LiveTranslateWorkItem(
          turnEpoch = turnEpoch,
          sessionId = sessionId,
          utteranceGroupId = utteranceGroupId,
          turnId = turnId,
          model = resolved.model,
          spokenText = resolved.latestSourceText,
          direction = resolved.direction,
          isEndOfUtterance = true,
          turnRevision = resolved.revision,
        )
      )
    }
    finalizeUtteranceEndSideEffects(
      state = state,
      direction = resolved.direction,
      sessionId = sessionId,
      utteranceGroupId = utteranceGroupId,
    )
  }

  private fun finalizeUtteranceEndSideEffects(
    state: LiveTranslateUiState,
    direction: ResolvedTranslationDirection,
    sessionId: String,
    utteranceGroupId: Long,
  ) {
    if (state.mode.speaksOutLoud && state.isTranslationEnabled) {
      armTtsForUtteranceGroup(sessionId = sessionId, groupId = utteranceGroupId)
    }
    if (isSingleLocaleAsrEngine() && state.mode.isTwoWay) {
      val nextSide =
        if (direction.speakerSide == LiveTranslateSpeakerSide.THEIR_LANGUAGE) {
          LiveTranslateSpeakerSide.YOUR_LANGUAGE
        } else {
          LiveTranslateSpeakerSide.THEIR_LANGUAGE
        }
      _uiState.update { it.copy(activeListeningSide = nextSide) }
      prepareAsrEngine()
    }
    if (_uiState.value.isSessionListening) {
      startContinuousAsrListening(clearTranscript = true)
    }
  }

  internal suspend fun enqueueUtteranceTurnForTranslation(
    model: Model,
    spokenText: String,
    spokenAudioPcm16: ByteArray? = null,
    utteranceGroupId: Long = currentActiveUtteranceGroupId,
    isClosed: Boolean = true,
    isEndOfUtterance: Boolean = true,
    turnId: String = UUID.randomUUID().toString(),
    detectedLanguageCode: String? = null,
    detectedLanguageConfidence: Float = 0f,
    isCarriedOverAsrLanguage: Boolean = false,
    explicitDirection: ResolvedTranslationDirection? = null,
  ) {
    val state = _uiState.value
    if (currentSessionStartTimestampMs == 0L) {
      currentSessionStartTimestampMs = System.currentTimeMillis()
    }
    val turnEpoch = sessionEpoch.get()
    val sessionId = currentSessionIdInternal
    val cleanSpoken = spokenText.trim()

    if (cleanSpoken.isEmpty()) {
      // Final 1.25 s pause with zero trailing words after previous live sentences were already queued.
      if (isEndOfUtterance) {
        if (spokenAudioPcm16 != null && spokenAudioPcm16.size >= 2) {
          attachTrailingAudioToLastUtteranceTurn(spokenAudioPcm16, utteranceGroupId)
        }
        val flushDirection =
          ResolvedTranslationDirection(
            sourceLanguage = state.theirLanguage,
            targetLanguage = state.yourLanguage,
            speakerSide = lastSpeakerSide ?: LiveTranslateSpeakerSide.THEIR_LANGUAGE,
          )
        synchronized(ttsArmDispatchLock) {
          ttsGroupTracker.markPendingEndOfUtterance(utteranceGroupId)
        }
        val queue = ensureTranslationQueue(turnEpoch)
        pendingTranslationWorkCount.incrementAndGet()
        queue.trySend(
          LiveTranslateWorkItem(
            turnEpoch = turnEpoch,
            sessionId = sessionId,
            utteranceGroupId = utteranceGroupId,
            turnId = "",
            model = model,
            spokenText = "",
            direction = flushDirection,
            isEndOfUtterance = true,
          )
        )
        if (state.mode.speaksOutLoud && state.isTranslationEnabled) {
          armTtsForUtteranceGroup(sessionId = sessionId, groupId = utteranceGroupId)
        }
        if (_uiState.value.isSessionListening) {
          startContinuousAsrListening(clearTranscript = true)
        }
      }
      return
    }

    val direction =
      explicitDirection
        ?: turnDirectionMutex.withLock {
          val existingGroupDirection = activeDirectionByUtteranceGroupId[utteranceGroupId]
          if (existingGroupDirection != null) {
            existingGroupDirection.also { lastSpeakerSide = it.speakerSide }
          } else {
            resolveHybridTurnDirection(
              utterance = cleanSpoken,
              state = state,
              asrDetectedLanguageCode = detectedLanguageCode,
              asrDetectedConfidence = detectedLanguageConfidence,
              isCarriedOverAsrLanguage = isCarriedOverAsrLanguage,
            ).also { resolved ->
              activeDirectionByUtteranceGroupId[utteranceGroupId] = resolved
              if (activeDirectionByUtteranceGroupId.size > 64) {
                val cutoff = utteranceGroupId - 16
                activeDirectionByUtteranceGroupId.keys.filter { it < cutoff }.forEach {
                  activeDirectionByUtteranceGroupId.remove(it)
                }
              }
              lastSpeakerSide = resolved.speakerSide
            }
          }
        }

    val initialTurn =
      LiveTranslateTurn(
        id = turnId,
        sourceLanguage = direction.sourceLanguage,
        targetLanguage = direction.targetLanguage,
        speakerSide = direction.speakerSide,
        sourceText = cleanSpoken,
        translatedText = "",
        isTranslating = true,
        isExpanded = true,
        utteranceGroupId = utteranceGroupId,
      )

    synchronized(translationRevisionLock) {
      turnRevisionStateById[turnId] =
        ProgressiveTurnState(
          revision = 1L,
          latestSourceText = cleanSpoken,
          isClosed = isClosed,
          isEndOfUtterance = isEndOfUtterance,
          direction = direction,
          model = model,
        )
    }

    synchronized(ttsArmDispatchLock) {
      ttsGroupTracker.registerTurn(
        groupId = utteranceGroupId,
        turnId = turnId,
        targetLanguage = direction.targetLanguage,
      )
      if (isEndOfUtterance) {
        ttsGroupTracker.markPendingEndOfUtterance(utteranceGroupId)
      }
    }

    _uiState.update { current ->
      current.copy(
        phase =
          if (isEndOfUtterance) LiveTranslatePhase.TRANSLATING
          else if (current.isSessionListening) LiveTranslatePhase.LISTENING
          else LiveTranslatePhase.TRANSLATING,
        isRunningInference = true,
        turns = current.turns + initialTurn,
        errorMessage = null,
      )
    }
    onRunningStateChangedCallback(true)

    if (spokenAudioPcm16 != null && spokenAudioPcm16.size >= 2) {
      persistTurnUserAudioAndSave(
        sessionId = sessionId,
        turnId = turnId,
        pcmBytes = spokenAudioPcm16,
        sampleRateHz = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
      )
    } else {
      applicationScope.launch(ioDispatcher) { autoSaveCurrentSession() }
    }

    val queue = ensureTranslationQueue(turnEpoch)
    warmupHelper.preemptActiveWarmupIfRunning()
    pendingTranslationWorkCount.incrementAndGet()
    queue.trySend(
      LiveTranslateWorkItem(
        turnEpoch = turnEpoch,
        sessionId = sessionId,
        utteranceGroupId = utteranceGroupId,
        turnId = turnId,
        model = model,
        spokenText = cleanSpoken,
        direction = direction,
        isEndOfUtterance = isEndOfUtterance,
        turnRevision = 1L,
      )
    )

    if (isEndOfUtterance) {
      finalizeUtteranceEndSideEffects(
        state = state,
        direction = direction,
        sessionId = sessionId,
        utteranceGroupId = utteranceGroupId,
      )
    }
  }

  private fun armTtsForUtteranceGroup(sessionId: String, groupId: Long) {
    synchronized(ttsArmDispatchLock) {
      if (ttsGroupTracker.isGroupArmed(groupId)) return
      val firstTurnId = ttsGroupTracker.turnIdsForGroup(groupId).firstOrNull()
      startStreamingTts(
        replayingTurnId = firstTurnId,
        captureSessionId = sessionId,
        captureTurnId = firstTurnId,
      )
      val armResult = ttsGroupTracker.armGroup(groupId)
      for (chunk in armResult.readyChunks) {
        enqueueTranslatedTts(
          text = chunk.text,
          targetLanguage = chunk.targetLanguage,
          turnId = chunk.turnId,
        )
      }
      if (armResult.shouldCloseStreamImmediately) {
        finishStreamingTts()
      }
    }
  }

  internal fun ensureTranslationQueue(epoch: Long): Channel<LiveTranslateWorkItem> {
    val existing = liveTranslationQueue
    if (existing != null && liveTranslationWorkerJob?.isActive == true) {
      return existing
    }
    val freshQueue = Channel<LiveTranslateWorkItem>(capacity = Channel.UNLIMITED)
    liveTranslationQueue = freshQueue
    liveTranslationWorkerJob =
      viewModelScope.launch(inferenceDispatcher) {
        for (item in freshQueue) {
          if (sessionEpoch.get() != item.turnEpoch || sessionEpoch.get() != epoch) {
            if (!item.isWarmupOnly) {
              pendingTranslationWorkCount.updateAndGet { c -> (c - 1).coerceAtLeast(0) }
            }
            continue
          }
          if (item.isWarmupOnly) {
            if (freshQueue.isEmpty && sessionEpoch.get() == item.turnEpoch) {
              try {
                kotlinx.coroutines.coroutineScope {
                  warmupHelper.runWarmupIfNeeded(
                    model = item.model,
                    systemInstruction = DEFAULT_LIVE_TRANSLATE_SYSTEM_PROMPT,
                    sampleTargetLanguage = _uiState.value.yourLanguage,
                    isStillValid = {
                      sessionEpoch.get() == item.turnEpoch &&
                        freshQueue.isEmpty &&
                        _uiState.value.isTranslationEnabled
                    },
                    coroutineScope = this,
                  )
                }
              } catch (e: CancellationException) {
                throw e
              } catch (_: Exception) {
              }
            }
            continue
          }
          try {
            processLiveTranslationWorkItem(item, isQueueIdle = { freshQueue.isEmpty })
          } finally {
            val remaining = pendingTranslationWorkCount.updateAndGet { c -> (c - 1).coerceAtLeast(0) }
            if (remaining == 0 && sessionEpoch.get() == item.turnEpoch) {
              _uiState.update { current ->
                current.copy(
                  isRunningInference = false,
                  phase =
                    when {
                      current.isSpeakingTts -> LiveTranslatePhase.SPEAKING
                      current.isSessionListening -> LiveTranslatePhase.LISTENING
                      else -> LiveTranslatePhase.PAUSED
                    },
                )
              }
              onRunningStateChangedCallback(false)
              applicationScope.launch(ioDispatcher) { autoSaveCurrentSession() }
            }
          }
        }
      }
    return freshQueue
  }

  private suspend fun processLiveTranslationWorkItem(
    item: LiveTranslateWorkItem,
    isQueueIdle: () -> Boolean = { true },
  ) {
    if (sessionEpoch.get() != item.turnEpoch) return
    val state = _uiState.value
    val speaksOutLoud = state.mode.speaksOutLoud && state.isTranslationEnabled

    if (item.spokenText.isBlank()) {
      if (item.isEndOfUtterance) {
        synchronized(ttsArmDispatchLock) {
          val step = ttsGroupTracker.onFlushCompleted(item.utteranceGroupId)
          if (speaksOutLoud) {
            for (chunk in step.chunksToSpeak) {
              enqueueTranslatedTts(
                text = chunk.text,
                targetLanguage = chunk.targetLanguage,
                turnId = chunk.turnId,
              )
            }
            if (step.shouldCloseStream) {
              finishStreamingTts()
            }
          }
        }
      }
      return
    }

    val runRevision =
      synchronized(translationRevisionLock) {
        val latest = turnRevisionStateById[item.turnId]
        if (latest != null && item.turnRevision < latest.revision) {
          null
        } else {
          activeWorkerTurnId = item.turnId
          activeWorkerTurnRevision = latest?.revision ?: item.turnRevision
          activeWorkerModel = item.model
          latest?.revision ?: item.turnRevision
        }
      } ?: return

    val runSourceText =
      synchronized(translationRevisionLock) {
        turnRevisionStateById[item.turnId]?.latestSourceText ?: item.spokenText
      }
    val prompt =
      LiveTranslateLanguageHelper.buildTranslationPrompt(
        sourceText = runSourceText,
        sourceLanguage = item.direction.sourceLanguage,
        targetLanguage = item.direction.targetLanguage,
      )
    activeInferenceModel = item.model
    val itemCompleted = kotlinx.coroutines.CompletableDeferred<Unit>()
    val itemFinalizedInTracker = AtomicBoolean(false)
    val completionScope = viewModelScope

    fun finalizeTrackerTurn(finalTranslated: String, isClosed: Boolean, isEndOfUtterance: Boolean) {
      if (!isClosed) return
      if (!itemFinalizedInTracker.compareAndSet(false, true)) return
      synchronized(ttsArmDispatchLock) {
        val step =
          ttsGroupTracker.onTurnCompleted(
            groupId = item.utteranceGroupId,
            turnId = item.turnId,
            finalTranslatedText = finalTranslated,
            targetLanguage = item.direction.targetLanguage,
            isEndOfUtterance = isEndOfUtterance,
          )
        if (_uiState.value.mode.speaksOutLoud && _uiState.value.isTranslationEnabled) {
          for (chunk in step.chunksToSpeak) {
            enqueueTranslatedTts(
              text = chunk.text,
              targetLanguage = chunk.targetLanguage,
              turnId = chunk.turnId,
            )
          }
          if (step.shouldCloseStream) {
            finishStreamingTts()
          }
        }
      }
    }

    try {
      kotlinx.coroutines.coroutineScope {
        ensureActive()
        warmupHelper.ensurePreparedBeforeTurn(
          model = item.model,
          systemInstruction = DEFAULT_LIVE_TRANSLATE_SYSTEM_PROMPT,
        )
        ensureActive()

        val rawBuilder = StringBuilder()

        item.model.runtimeHelper.runInference(
          model = item.model,
          input = prompt,
          extraContext =
            VoxNexusTranslationContext.create(
              sourceText = runSourceText,
              targetLanguage = item.direction.targetLanguage,
              sourceLanguage = item.direction.sourceLanguage,
            ),
          resultListener = { partialResult, done, _ ->
            if (sessionEpoch.get() != item.turnEpoch) {
              itemCompleted.complete(Unit)
              return@runInference
            }
            val latestRevState = turnRevisionStateById[item.turnId]
            if (latestRevState != null && latestRevState.revision > runRevision) {
              if (done) itemCompleted.complete(Unit)
              return@runInference
            }
            if (partialResult.isNotEmpty()) {
              rawBuilder.append(partialResult)
              val sanitized =
                LiveTranslateLanguageHelper.sanitizeTranslationOutput(
                  rawBuilder.toString(),
                  runSourceText,
                )
              if (sanitized.isNotBlank() && item.archivedSessionId == null) {
                updateTurnText(turnId = item.turnId, text = sanitized, isTranslating = !done)
                if (!done && latestRevState?.isClosed != false) {
                  synchronized(ttsArmDispatchLock) {
                    if (_uiState.value.mode.speaksOutLoud && _uiState.value.isTranslationEnabled) {
                      val chunks =
                        ttsGroupTracker.onPartialTranslation(
                          groupId = item.utteranceGroupId,
                          turnId = item.turnId,
                          sanitizedText = sanitized,
                          targetLanguage = item.direction.targetLanguage,
                        )
                      for (chunk in chunks) {
                        enqueueTranslatedTts(
                          text = chunk.text,
                          targetLanguage = chunk.targetLanguage,
                          turnId = chunk.turnId,
                        )
                      }
                    }
                  }
                }
              }
            }
            if (done) {
              activeInferenceModel = null
              val finalTranslated =
                LiveTranslateLanguageHelper.sanitizeTranslationOutput(
                  rawBuilder.toString(),
                  runSourceText,
                )
              val completionSnapshot: ProgressiveTurnState?
              val superseded: Boolean
              synchronized(translationRevisionLock) {
                val cur = turnRevisionStateById[item.turnId]
                superseded = cur != null && cur.revision > runRevision
                if (!superseded) {
                  completionSnapshot =
                    cur?.copy(completedTranslation = finalTranslated)?.also {
                      turnRevisionStateById[item.turnId] = it
                    }
                  completedRevisionByTurnId[item.turnId] = runRevision
                } else {
                  completionSnapshot = null
                }
              }
              if (!superseded) {
                if (item.archivedSessionId != null) {
                  completionScope.launch(ioDispatcher) {
                    updateArchivedHistoryEntry(
                      sessionId = item.archivedSessionId,
                      entryId = item.turnId,
                      newSourceText = runSourceText,
                      newTranslatedText = finalTranslated,
                    )
                    _uiState.update { cur ->
                      cur.copy(retranslatingHistoryEntryIds = cur.retranslatingHistoryEntryIds - item.turnId)
                    }
                  }
                } else {
                  _uiState.update { current ->
                    current.copy(
                      turns =
                        current.turns.map { turn ->
                          if (turn.id == item.turnId) {
                            val nextText =
                              if (finalTranslated.isNotBlank()) finalTranslated else turn.translatedText
                            turn.copy(translatedText = nextText, isTranslating = false)
                          } else {
                            turn
                          }
                        }
                    )
                  }
                  finalizeTrackerTurn(
                    finalTranslated = finalTranslated,
                    isClosed = completionSnapshot?.isClosed ?: true,
                    isEndOfUtterance = completionSnapshot?.isEndOfUtterance ?: item.isEndOfUtterance,
                  )
                  completionScope.launch(ioDispatcher) { autoSaveCurrentSession() }
                }
              }
              itemCompleted.complete(Unit)
            }
          },
          cleanUpListener = {
            if (sessionEpoch.get() != item.turnEpoch) {
              itemCompleted.complete(Unit)
              return@runInference
            }
            activeInferenceModel = null
            val fallbackTranslated =
              LiveTranslateLanguageHelper.sanitizeTranslationOutput(
                rawBuilder.toString(),
                runSourceText,
              )
            val completionSnapshot: ProgressiveTurnState?
            val superseded: Boolean
            synchronized(translationRevisionLock) {
              val cur = turnRevisionStateById[item.turnId]
              superseded = cur != null && cur.revision > runRevision
              if (!superseded) {
                val effective =
                  fallbackTranslated.ifBlank {
                    _uiState.value.turns.firstOrNull { it.id == item.turnId }?.translatedText.orEmpty()
                  }
                completionSnapshot =
                  cur?.copy(completedTranslation = effective)?.also {
                    turnRevisionStateById[item.turnId] = it
                  }
                completedRevisionByTurnId[item.turnId] = runRevision
              } else {
                completionSnapshot = null
              }
            }
            if (!superseded) {
              if (item.archivedSessionId != null) {
                if (fallbackTranslated.isNotBlank()) {
                  completionScope.launch(ioDispatcher) {
                    updateArchivedHistoryEntry(
                      sessionId = item.archivedSessionId,
                      entryId = item.turnId,
                      newSourceText = runSourceText,
                      newTranslatedText = fallbackTranslated,
                    )
                  }
                }
                _uiState.update { cur ->
                  cur.copy(retranslatingHistoryEntryIds = cur.retranslatingHistoryEntryIds - item.turnId)
                }
              } else {
                _uiState.update { current ->
                  current.copy(
                    turns =
                      current.turns.map { turn ->
                        if (turn.id == item.turnId) {
                          turn.copy(
                            translatedText =
                              turn.translatedText.ifBlank { fallbackTranslated },
                            isTranslating = false,
                          )
                        } else {
                          turn
                        }
                      }
                  )
                }
                finalizeTrackerTurn(
                  finalTranslated = fallbackTranslated,
                  isClosed = completionSnapshot?.isClosed ?: true,
                  isEndOfUtterance = completionSnapshot?.isEndOfUtterance ?: item.isEndOfUtterance,
                )
                completionScope.launch(ioDispatcher) { autoSaveCurrentSession() }
              }
            }
            itemCompleted.complete(Unit)
          },
          onError = { errorMsg ->
            if (sessionEpoch.get() != item.turnEpoch) {
              itemCompleted.complete(Unit)
              return@runInference
            }
            activeInferenceModel = null
            val superseded =
              synchronized(translationRevisionLock) {
                (turnRevisionStateById[item.turnId]?.revision ?: runRevision) > runRevision
              }
            if (!superseded) {
              if (item.archivedSessionId != null) {
                _uiState.update { cur ->
                  cur.copy(retranslatingHistoryEntryIds = cur.retranslatingHistoryEntryIds - item.turnId)
                }
              } else {
                val displayError =
                  errorMsg.trim().ifEmpty {
                    preferencesStore.getString(R.string.livetranslate_error_fallback)
                  }
                _uiState.update { current ->
                  current.copy(
                    errorMessage = displayError,
                    turns =
                      current.turns.map { turn ->
                        if (turn.id == item.turnId) turn.copy(isTranslating = false) else turn
                      },
                  )
                }
                finalizeTrackerTurn(
                  finalTranslated = "",
                  isClosed = turnRevisionStateById[item.turnId]?.isClosed ?: true,
                  isEndOfUtterance =
                    turnRevisionStateById[item.turnId]?.isEndOfUtterance ?: item.isEndOfUtterance,
                )
              }
            }
            itemCompleted.complete(Unit)
          },
          coroutineScope = this,
        )
        itemCompleted.await()
      }
    } catch (e: Exception) {
      if (e is CancellationException) throw e
      activeInferenceModel = null
      val superseded =
        synchronized(translationRevisionLock) {
          (turnRevisionStateById[item.turnId]?.revision ?: runRevision) > runRevision
        }
      if (!superseded) {
        if (item.archivedSessionId != null) {
          _uiState.update { cur ->
            cur.copy(retranslatingHistoryEntryIds = cur.retranslatingHistoryEntryIds - item.turnId)
          }
        } else {
          _uiState.update { current ->
            current.copy(
              errorMessage =
                e.message?.takeIf { it.isNotBlank() }
                  ?: preferencesStore.getString(R.string.livetranslate_error_fallback),
              turns =
                current.turns.map { turn ->
                  if (turn.id == item.turnId) turn.copy(isTranslating = false) else turn
                },
            )
          }
          finalizeTrackerTurn(
            finalTranslated = "",
            isClosed = turnRevisionStateById[item.turnId]?.isClosed ?: true,
            isEndOfUtterance =
              turnRevisionStateById[item.turnId]?.isEndOfUtterance ?: item.isEndOfUtterance,
          )
        }
      }
    } finally {
      synchronized(translationRevisionLock) {
        if (activeWorkerTurnId == item.turnId && activeWorkerTurnRevision == runRevision) {
          activeWorkerTurnId = null
          activeWorkerTurnRevision = 0L
          activeWorkerModel = null
        }
      }
      if (sessionEpoch.get() == item.turnEpoch && isQueueIdle()) {
        warmupHelper.prepareNextAfterTurnIfIdle(
          model = item.model,
          systemInstruction = DEFAULT_LIVE_TRANSLATE_SYSTEM_PROMPT,
          isQueueIdle = isQueueIdle,
        )
      }
    }
  }

  private fun updateTurnText(turnId: String, text: String, isTranslating: Boolean) {
    _uiState.update { current ->
      current.copy(
        turns =
          current.turns.map { turn ->
            if (turn.id == turnId) {
              turn.copy(translatedText = text, isTranslating = isTranslating)
            } else {
              turn
            }
          }
      )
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
              it.hasSpeechEngineError && it.mode.speaksOutLoud -> LiveTranslatePhase.ERROR
              it.isSessionListening -> LiveTranslatePhase.LISTENING
              else -> LiveTranslatePhase.PAUSED
            }
        )
      }
      if (state.isSessionListening) {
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

  fun clearConversation() {
    cancelActiveInferenceAndTts(markInterrupted = false)
    liveTextLidJob?.cancel()
    liveTextLidJob = null
    latestDetectedAsrLanguageCode = null
    latestDetectedAsrLanguageConfidence = 0f
    lastLiveTextLidSample = ""
    liveTextLidCache = emptyMap()
    dispatchedSentenceCountInSegment = 0
    lastDispatchedAsrLanguageState = null
    lastSpeakerSide = null
    synchronized(recentSpokenTtsLock) { recentSpokenTtsBuilder.clear() }
    LiveChatEchoCancellationBridge.resetAll()
    currentSessionIdInternal = java.util.UUID.randomUUID().toString()
    currentSessionStartTimestampMs =
      if (_uiState.value.isSessionListening) System.currentTimeMillis() else 0L
    refreshActiveSessionFlagInHistory()
    val nextGroup = allocateNextUtteranceGroup()
    _uiState.update {
      it.copy(
        turns = emptyList(),
        activeUtteranceGroupId = nextGroup,
        liveTranscript = "",
        liveConfirmedTranscript = "",
        liveInterimTranscript = "",
        liveDetectedAsrLanguageCode = null,
        liveDetectedAsrLanguageConfidence = 0f,
        liveDetectedTextLanguageConfidences = emptyMap(),
        silenceEndpointStatus = SilenceEndpointStatus(),
        errorMessage = null,
      )
    }
    if (_uiState.value.isSessionListening) {
      restartAsrCleanly()
    }
  }

  internal fun pauseForSpeechEngineFailure() {
    cancelAsrListening()
    cancelActiveInferenceAndTts(markInterrupted = false)
    audioSessionController.deactivate()
    _uiState.update {
      it.copy(
        isSessionListening = false,
        isEchoCancellationActive = false,
        phase = LiveTranslatePhase.ERROR,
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

  fun openHistorySheet() {
    _uiState.update { it.copy(isHistorySheetOpen = true) }
  }

  fun dismissHistorySheet() {
    _uiState.update { it.copy(isHistorySheetOpen = false) }
  }

  fun startNewSession() {
    stopTtsPlayback()
    cancelActiveInferenceAndTts(markInterrupted = false)
    val shouldKeepListening = _uiState.value.isSessionListening
    cancelAsrListening()
    currentSessionIdInternal = java.util.UUID.randomUUID().toString()
    currentSessionStartTimestampMs = if (shouldKeepListening) System.currentTimeMillis() else 0L
    refreshActiveSessionFlagInHistory()
    val nextGroup = allocateNextUtteranceGroup()
    _uiState.update {
      it.copy(
        turns = emptyList(),
        activeUtteranceGroupId = nextGroup,
        liveTranscript = "",
        liveConfirmedTranscript = "",
        liveInterimTranscript = "",
        silenceEndpointStatus = com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus(),
        audioLevel = 0f,
        isRunningInference = false,
        isSpeakingTts = false,
        replayingTurnId = null,
        errorMessage = null,
        phase = if (shouldKeepListening) LiveTranslatePhase.LISTENING else it.phase,
      )
    }
    if (shouldKeepListening) {
      startContinuousAsrListening()
    }
  }

  fun deleteHistorySession(sessionId: String) {
    deleteHistorySessionById(sessionId)
  }

  fun clearAllHistorySessions() {
    deleteAllLiveTranslateHistory()
  }

  fun toggleTranslationEnabled() {
    val enabling = !_uiState.value.isTranslationEnabled
    if (!enabling) {
      warmupHelper.invalidateConversation()
      cancelActiveInferenceAndTts(markInterrupted = false)
    } else {
      enqueueTranslatorWarmupIfNeeded()
    }
    _uiState.update { cur ->
      val updatedTurns =
        if (!enabling) {
          cur.turns.map { turn ->
            if (turn.isTranslating) {
              turn.copy(isTranslating = false, isTranscriptionOnly = turn.translatedText.isBlank())
            } else {
              turn
            }
          }
        } else {
          cur.turns
        }
      val nextPhase =
        when {
          !enabling && cur.isSessionListening -> LiveTranslatePhase.LISTENING
          !enabling && !cur.isSessionListening && cur.hasStartedSession -> LiveTranslatePhase.PAUSED
          else -> cur.phase
        }
      cur.copy(
        isTranslationEnabled = enabling,
        turns = updatedTurns,
        isRunningInference = if (!enabling) false else cur.isRunningInference,
        isSpeakingTts = if (!enabling) false else cur.isSpeakingTts,
        replayingTurnId = if (!enabling) null else cur.replayingTurnId,
        phase = nextPhase,
      )
    }
    if (!enabling) {
      applicationScope.launch(ioDispatcher) { autoSaveCurrentSession() }
      if (_uiState.value.isSessionListening && !_uiState.value.isRecordingAsr) {
        startContinuousAsrListening()
      }
    }
  }

  fun onAppBackgrounded() {
    if (_uiState.value.isSessionListening) {
      pauseListening()
    } else {
      stopTtsPlayback()
      cancelAsrListening()
      audioSessionController.deactivate()
    }
  }

  fun onScreenResume() {
    prepareTtsEngineIfEvicted()
  }

  override fun onCleared() {
    super.onCleared()
    cancelAsrListening()
    cancelActiveInferenceAndTts(markInterrupted = false)
    releaseTtsAudioAfterStop()
    audioSessionController.deactivate()
  }
}
