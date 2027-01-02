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
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistorySession
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistorySummaryState
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionOverlayStyle
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionPhase
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionSummaryPromptHelper
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionTranscriptTracker
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionTranslationPromptHelper
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionUiState
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatSilenceEndpointDetector
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVoiceClipRecorder
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.livetranslate.models.DispatchedStripResult
import com.google.ai.edge.gallery.customtasks.livetranslate.models.ExtractedLiveClause
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveClauseBoundaryKind
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveClauseCommitTrigger
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveClausePacingTracker
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveProgressiveClauseBuffer
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslatorWarmupHelper
import com.google.ai.edge.gallery.customtasks.livetranslate.models.ProgressiveClauseStep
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
import kotlinx.coroutines.withTimeoutOrNull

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
  private val progressiveClauseBuffer = LiveProgressiveClauseBuffer()
  private val pacingLock = Any()

  private data class CaptionTranslationState(
    val revision: Long,
    val latestSourceText: String,
  )

  private data class CaptionTranslationWorkItem(
    val entryId: String,
    val revision: Long,
    val isWarmupOnly: Boolean = false,
  )

  private val warmupHelper = LiveTranslatorWarmupHelper()
  private val translationStateById = ConcurrentHashMap<String, CaptionTranslationState>()
  private val activeSummaryJobs = ConcurrentHashMap<String, Job>()
  private val translationJobLock = Any()
  @Volatile private var activeTranslatingEntryId: String? = null
  @Volatile private var activeTranslatingRevision: Long = 0L
  @Volatile private var activeTranslatingModel: Model? = null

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
  private var translationQueue: Channel<CaptionTranslationWorkItem>? = null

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
    captureController?.setIncludeMicrophone(_uiState.value.includeMicrophone && hasRecordAudio)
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
      enqueueTranslatorWarmupIfNeeded()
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
    if (!enabled) {
      warmupHelper.invalidateConversation()
    }
    if (
      enabled &&
        modelToInit != null &&
        (modelToInit.initStatusFlow.value is Model.InitializationStatus.Idle ||
          modelToInit.initStatusFlow.value is Model.InitializationStatus.Failed)
    ) {
      onInitializeAiModelCallback(modelToInit)
    } else if (enabled && modelToInit?.initStatusFlow?.value is Model.InitializationStatus.Initialized) {
      enqueueRecentUntranslatedEntries()
      enqueueTranslatorWarmupIfNeeded()
    }
  }

  fun onSelectAiModel(model: Model?) {
    warmupHelper.invalidateConversation()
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
      enqueueTranslatorWarmupIfNeeded()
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
    _uiState.update {
      it.copy(
        isFloatingWindowVisible = visible,
        isOverlayMinimizedToBubble = if (visible) false else it.isOverlayMinimizedToBubble,
      )
    }
  }

  fun setOverlayStyle(style: LiveCaptionOverlayStyle) {
    _uiState.update {
      it.copy(
        overlayStyle = style,
        isOverlayMinimizedToBubble = false,
      )
    }
  }

  fun setOverlayMinimizedToBubble(minimized: Boolean) {
    _uiState.update {
      it.copy(
        isOverlayMinimizedToBubble = minimized,
        isOverlayTouchLocked = if (minimized) false else it.isOverlayTouchLocked,
      )
    }
  }

  fun toggleOverlayMinimizedToBubble() {
    setOverlayMinimizedToBubble(!_uiState.value.isOverlayMinimizedToBubble)
  }

  fun onIncludeMicrophoneChanged(enabled: Boolean) {
    refreshPermissions()
    val hasRecordAudio = _uiState.value.hasRecordAudioPermission
    _uiState.update { it.copy(includeMicrophone = enabled) }
    captureController?.setIncludeMicrophone(enabled && hasRecordAudio)
  }

  fun setOverlayTouchLocked(locked: Boolean) {
    _uiState.update { it.copy(isOverlayTouchLocked = locked) }
  }

  fun toggleOverlayTouchLock() {
    setOverlayTouchLocked(!_uiState.value.isOverlayTouchLocked)
  }

  fun setOverlayCompactMode(compact: Boolean) {
    _uiState.update { it.copy(isOverlayCompactMode = compact) }
  }

  fun toggleOverlayCompactMode() {
    setOverlayCompactMode(!_uiState.value.isOverlayCompactMode)
  }

  fun setOverlayAutoFadeEnabled(enabled: Boolean) {
    _uiState.update { it.copy(isOverlayAutoFadeEnabled = enabled) }
  }

  fun editCaptionEntries(
    entryIds: List<String>,
    newSourceText: String,
    newTranslatedText: String,
  ) {
    val primaryId = entryIds.firstOrNull() ?: return
    val secondaryIds = entryIds.drop(1).toSet()
    val cleanSource = newSourceText.trim()
    val cleanTranslation = newTranslatedText.trim()
    if (cleanSource.isEmpty() && cleanTranslation.isEmpty()) return

    synchronized(translationJobLock) {
      secondaryIds.forEach { id -> translationStateById.remove(id) }
      translationStateById[primaryId]?.let { cur ->
        translationStateById[primaryId] =
          cur.copy(revision = cur.revision + 1L, latestSourceText = cleanSource)
      }
    }

    _uiState.update { cur ->
      val updated =
        cur.entries.mapNotNull { entry ->
          when (entry.id) {
            in secondaryIds -> null
            primaryId ->
              entry.copy(
                sourceText = cleanSource,
                translatedText = cleanTranslation,
                isTranslating = false,
                translationError = null,
              )
            else -> entry
          }
        }
      cur.copy(entries = updated)
    }
    sessionScope.launch { autoSaveCurrentSession() }
  }

  fun retranslateCaptionEntries(
    entryIds: List<String>,
    editedSourceText: String? = null,
  ): Boolean {
    val primaryId = entryIds.firstOrNull() ?: return false
    val secondaryIds = entryIds.drop(1).toSet()
    val state = _uiState.value
    val model =
      state.selectedAiModel?.takeIf { it.initStatusFlow.value is Model.InitializationStatus.Initialized }
        ?: state.availableAiModels.firstOrNull {
          it.initStatusFlow.value is Model.InitializationStatus.Initialized
        }
    if (model == null) {
      _uiState.update {
        it.copy(errorMessage = context.getString(R.string.history_retranslate_load_model_hint))
      }
      return false
    }
    val matching = state.entries.filter { it.id == primaryId || it.id in secondaryIds }
    if (matching.isEmpty()) return false
    val targetSource =
      (editedSourceText?.trim()
          ?: LiveTranslateSentenceStreamer.joinClauses(matching.map { it.sourceText }))
        .trim()
    if (targetSource.isEmpty()) return false

    _uiState.update { cur ->
      val updated =
        cur.entries.mapNotNull { entry ->
          when (entry.id) {
            in secondaryIds -> null
            primaryId ->
              entry.copy(
                sourceText = targetSource,
                isTranslating = true,
                translationError = null,
              )
            else -> entry
          }
        }
      cur.copy(entries = updated, translationEnabled = true, selectedAiModel = cur.selectedAiModel ?: model)
    }

    val activeQueue = translationQueue
    if (activeQueue != null && isRunning) {
      synchronized(translationJobLock) {
        secondaryIds.forEach { id -> translationStateById.remove(id) }
      }
      enqueueCaptionTranslationRevision(entryId = primaryId, sourceText = targetSource)
    } else {
      warmupHelper.preemptActiveWarmupIfRunning()
      _uiState.update { it.copy(retranslatingHistoryEntryIds = it.retranslatingHistoryEntryIds + primaryId) }
      sessionScope.launch {
        try {
          val translated =
            translateSegmentWithLlm(
              model = model,
              sourceText = targetSource,
              targetLanguage = state.targetLanguage,
              forceReset = true,
            )
          updateEntry(primaryId) {
            val nextTx = if (translated.isNotBlank()) translated else it.translatedText
            it.copy(translatedText = nextTx, isTranslating = false, translationError = null)
          }
          autoSaveCurrentSession()
        } catch (e: CancellationException) {
          updateEntry(primaryId) { it.copy(isTranslating = false) }
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Offline Live Caption card re-translation failed", e)
          updateEntry(primaryId) {
            it.copy(isTranslating = false, translationError = e.message ?: "Translation failed")
          }
        } finally {
          _uiState.update {
            it.copy(retranslatingHistoryEntryIds = it.retranslatingHistoryEntryIds - primaryId)
          }
        }
      }
    }
    return true
  }

  fun editHistoryEntry(
    sessionId: String,
    entryId: String,
    newSourceText: String,
    newTranslatedText: String,
  ) {
    val cleanSource = newSourceText.trim()
    val cleanTranslation = newTranslatedText.trim()
    if (cleanSource.isEmpty() && cleanTranslation.isEmpty()) return

    if (sessionId == currentSessionIdInternal && isRunning) {
      editCaptionEntries(listOf(entryId), cleanSource, cleanTranslation)
      return
    }
    if (sessionId == currentSessionIdInternal) {
      _uiState.update { cur ->
        cur.copy(
          entries =
            cur.entries.map { entry ->
              if (entry.id == entryId) {
                entry.copy(
                  sourceText = cleanSource,
                  translatedText = cleanTranslation,
                  isTranslating = false,
                  translationError = null,
                )
              } else {
                entry
              }
            }
        )
      }
    }
    sessionScope.launch(ioDispatcher) {
      updateArchivedHistoryEntry(
        sessionId = sessionId,
        entryId = entryId,
        newSourceText = cleanSource,
        newTranslatedText = cleanTranslation,
      )
    }
  }

  fun retranslateHistoryEntry(
    sessionId: String,
    entry: LiveCaptionEntry,
    editedSourceText: String? = null,
  ): Boolean {
    if (sessionId == currentSessionIdInternal && isRunning) {
      return retranslateCaptionEntries(listOf(entry.id), editedSourceText)
    }

    val state = _uiState.value
    val model =
      state.selectedAiModel?.takeIf { it.initStatusFlow.value is Model.InitializationStatus.Initialized }
        ?: state.availableAiModels.firstOrNull {
          it.initStatusFlow.value is Model.InitializationStatus.Initialized
        }
    if (model == null) {
      _uiState.update {
        it.copy(errorMessage = context.getString(R.string.history_retranslate_load_model_hint))
      }
      return false
    }
    val targetSource = (editedSourceText?.trim() ?: entry.sourceText).trim()
    if (targetSource.isEmpty()) return false

    val session = state.historySessions.firstOrNull { it.sessionId == sessionId }
    val targetLanguage = session?.targetLanguage ?: state.targetLanguage
    _uiState.update {
      it.copy(retranslatingHistoryEntryIds = it.retranslatingHistoryEntryIds + entry.id)
    }
    sessionScope.launch {
      try {
        if (editedSourceText != null) {
          updateArchivedHistoryEntry(
            sessionId = sessionId,
            entryId = entry.id,
            newSourceText = targetSource,
            newTranslatedText = null,
          )
        }
        val translated =
          translateSegmentWithLlm(
            model = model,
            sourceText = targetSource,
            targetLanguage = targetLanguage,
            forceReset = true,
          )
        if (translated.isNotBlank()) {
          updateArchivedHistoryEntry(
            sessionId = sessionId,
            entryId = entry.id,
            newSourceText = targetSource,
            newTranslatedText = translated,
          )
          if (sessionId == currentSessionIdInternal) {
            updateEntry(entry.id) {
              it.copy(sourceText = targetSource, translatedText = translated, isTranslating = false)
            }
          }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Archived Live Caption history re-translation failed", e)
      } finally {
        _uiState.update {
          it.copy(retranslatingHistoryEntryIds = it.retranslatingHistoryEntryIds - entry.id)
        }
      }
    }
    return true
  }

  /**
   * Runs one-tap on-device AI summarization over [session] entries, streaming progress into
   * [LiveCaptionUiState.historySummariesBySessionId]. Returns `false` if no transcript text or no
   * AI model is available to summarize with.
   */
  fun summarizeHistorySession(session: LiveCaptionHistorySession): Boolean {
    val sessionId = session.sessionId
    if (activeSummaryJobs[sessionId]?.isActive == true) {
      return true
    }
    val chunks =
      LiveCaptionSummaryPromptHelper.splitTranscriptIntoChunks(
        entries = session.entries,
        sessionStartMs = session.startTimestampMs,
      )
    if (chunks.isEmpty()) return false

    val state = _uiState.value
    val readyModel =
      state.selectedAiModel?.takeIf { it.initStatusFlow.value is Model.InitializationStatus.Initialized }
        ?: state.availableAiModels.firstOrNull {
          it.initStatusFlow.value is Model.InitializationStatus.Initialized
        }
    val model = readyModel ?: state.selectedAiModel ?: state.availableAiModels.firstOrNull()
    if (model == null) {
      _uiState.update {
        it.copy(errorMessage = context.getString(R.string.livecaption_summary_no_model_hint))
      }
      return false
    }

    updateSessionSummaryState(
      sessionId = sessionId,
      state = LiveCaptionHistorySummaryState(summaryText = "", isGenerating = true, errorMessage = null),
    )

    val job =
      sessionScope.launch {
        try {
          if (model.initStatusFlow.value !is Model.InitializationStatus.Initialized) {
            if (
              model.initStatusFlow.value is Model.InitializationStatus.Idle ||
                model.initStatusFlow.value is Model.InitializationStatus.Failed
            ) {
              onInitializeAiModelCallback(model)
            }
            val settledStatus =
              withTimeoutOrNull(45_000L) {
                model.initStatusFlow.first {
                  it is Model.InitializationStatus.Initialized ||
                    it is Model.InitializationStatus.Failed
                }
              }
            if (settledStatus !is Model.InitializationStatus.Initialized) {
              updateSessionSummaryState(
                sessionId = sessionId,
                state =
                  LiveCaptionHistorySummaryState(
                    summaryText = "",
                    isGenerating = false,
                    errorMessage = context.getString(R.string.livecaption_summary_no_model_hint),
                  ),
              )
              return@launch
            }
          }

          warmupHelper.preemptActiveWarmupIfRunning()
          val finalSummary =
            if (chunks.size == 1) {
              runSummaryPromptWithLlm(
                model = model,
                prompt = LiveCaptionSummaryPromptHelper.buildSinglePassPrompt(chunks[0]),
                onPartialSummary = { partial ->
                  updateSessionSummaryState(
                    sessionId = sessionId,
                    state =
                      LiveCaptionHistorySummaryState(
                        summaryText = partial,
                        isGenerating = true,
                        errorMessage = null,
                      ),
                  )
                },
              )
            } else {
              val sectionSummaries = mutableListOf<String>()
              for (chunk in chunks) {
                val part =
                  runSummaryPromptWithLlm(
                    model = model,
                    prompt = LiveCaptionSummaryPromptHelper.buildSinglePassPrompt(chunk),
                  )
                if (part.isNotBlank()) {
                  sectionSummaries.add(part)
                }
              }
              if (sectionSummaries.isEmpty()) {
                ""
              } else {
                runSummaryPromptWithLlm(
                  model = model,
                  prompt = LiveCaptionSummaryPromptHelper.buildMergeSummariesPrompt(sectionSummaries),
                  onPartialSummary = { partial ->
                    updateSessionSummaryState(
                      sessionId = sessionId,
                      state =
                        LiveCaptionHistorySummaryState(
                          summaryText = partial,
                          isGenerating = true,
                          errorMessage = null,
                        ),
                    )
                  },
                )
              }
            }

          updateSessionSummaryState(
            sessionId = sessionId,
            state =
              if (finalSummary.isBlank()) {
                LiveCaptionHistorySummaryState(
                  summaryText = "",
                  isGenerating = false,
                  errorMessage = context.getString(R.string.livecaption_summary_failed),
                )
              } else {
                LiveCaptionHistorySummaryState(
                  summaryText = finalSummary,
                  isGenerating = false,
                  errorMessage = null,
                )
              },
          )
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Failed generating AI summary for session $sessionId", e)
          updateSessionSummaryState(
            sessionId = sessionId,
            state =
              LiveCaptionHistorySummaryState(
                summaryText = "",
                isGenerating = false,
                errorMessage = e.message ?: context.getString(R.string.livecaption_summary_failed),
              ),
          )
        } finally {
          warmupHelper.invalidateConversation()
          activeSummaryJobs.remove(sessionId)
        }
      }
    activeSummaryJobs[sessionId] = job
    return true
  }

  private fun updateSessionSummaryState(sessionId: String, state: LiveCaptionHistorySummaryState) {
    _uiState.update { cur ->
      cur.copy(historySummariesBySessionId = cur.historySummariesBySessionId + (sessionId to state))
    }
  }

  private suspend fun runSummaryPromptWithLlm(
    model: Model,
    prompt: String,
    onPartialSummary: (String) -> Unit = {},
  ): String =
    withContext(inferenceDispatcher) {
      currentCoroutineContext().ensureActive()
      warmupHelper.ensurePreparedBeforeTurn(
        model = model,
        systemInstruction = LiveCaptionSummaryPromptHelper.SYSTEM_INSTRUCTION,
        forceReset = true,
      )
      currentCoroutineContext().ensureActive()

      val completion = CompletableDeferred<String>()
      val rawBuilder = StringBuilder()

      model.runtimeHelper.runInference(
        model = model,
        input = prompt,
        resultListener = { partialResult, done, _ ->
          if (partialResult.isNotEmpty()) {
            rawBuilder.append(partialResult)
            val cleaned = LiveCaptionSummaryPromptHelper.sanitizeSummaryOutput(rawBuilder.toString())
            if (cleaned.isNotBlank()) {
              onPartialSummary(cleaned)
            }
          }
          if (done && !completion.isCompleted) {
            completion.complete(
              LiveCaptionSummaryPromptHelper.sanitizeSummaryOutput(rawBuilder.toString())
            )
          }
        },
        cleanUpListener = {
          if (!completion.isCompleted) {
            completion.complete(
              LiveCaptionSummaryPromptHelper.sanitizeSummaryOutput(rawBuilder.toString())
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

  suspend fun loadHistoryAudio(path: String?): ByteArray? =
    withContext(ioDispatcher) { historyMediaStore.loadPcmAudio(path) }

  fun deleteHistorySession(sessionId: String) = deleteCaptionHistorySession(sessionId)

  fun clearAllHistory() = clearAllCaptionHistorySessions()

  fun clearCaptions() {
    warmupHelper.invalidateConversation()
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
      progressiveClauseBuffer.reset()
    }
    synchronized(translationJobLock) {
      translationStateById.clear()
      activeTranslatingEntryId = null
      activeTranslatingRevision = 0L
      activeTranslatingModel = null
    }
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
      progressiveClauseBuffer.reset()
    }
    synchronized(translationJobLock) {
      translationStateById.clear()
      activeTranslatingEntryId = null
      activeTranslatingRevision = 0L
      activeTranslatingModel = null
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
        isOverlayTouchLocked = false,
        isOverlayMinimizedToBubble = false,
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

    val includeMicNow = currentState.includeMicrophone && currentState.hasRecordAudioPermission
    if (!controller.start(projection, includeMicrophone = includeMicNow)) {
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

    val txQueue = Channel<CaptionTranslationWorkItem>(Channel.UNLIMITED)
    translationQueue = txQueue
    translationWorkerJob = sessionScope.launch { runTranslationWorker(epoch, txQueue) }
    enqueueTranslatorWarmupIfNeeded(txQueue)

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
      warmupHelper.invalidateConversation()
      pauseFlushJob?.cancel()
      flushPendingLiveTail()
      asrLoopJob?.cancel()
      asrLoopJob = null
      sessionScope.launch { runCatching { activeAsrService?.cancelRecording() } }
    } else {
      restartAsrStreamForSession(sessionEpoch.get())
      enqueueTranslatorWarmupIfNeeded()
    }
  }

  suspend fun stopSession() {
    sessionEpoch.incrementAndGet()
    warmupHelper.invalidateConversation()
    flushPendingLiveTail()
    stopInternalResources()
    autoSaveCurrentSession()
    _uiState.update {
      it.copy(
        phase = LiveCaptionPhase.IDLE,
        isPaused = false,
        isFloatingWindowVisible = false,
        isOverlayTouchLocked = false,
        isOverlayMinimizedToBubble = false,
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
    val groupId = activeUtteranceGroupId
    val clauseSteps: List<ProgressiveClauseStep>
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

      val completedClauses =
        LiveTranslateSentenceStreamer.extractCompletedClauses(
          remainingConfirmedText = currentStrip.remainingConfirmedText,
          remainingFullText = currentStrip.remainingFullText,
          priorOpenClauseText = progressiveClauseBuffer.currentOpenSourceText,
        )
      clauseSteps =
        if (completedClauses.isNotEmpty()) {
          buildList {
            for (clause in completedClauses) {
              activeSegmentDispatchedWords.addAndGet(
                LiveTranslateSentenceStreamer.countWords(clause.text)
              )
              activeSegmentDispatchedPrefix =
                LiveTranslateSentenceStreamer.joinClauses(
                  listOf(activeSegmentDispatchedPrefix, clause.text)
                )
              add(progressiveClauseBuffer.advance(clause) { UUID.randomUUID().toString() })
            }
          }.also {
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
        } else {
          emptyList()
        }
      clausePacingTracker.onPendingTranscriptChanged(
        remainingFullText = currentStrip.remainingFullText,
        nowMs = nowMs,
      )
      stripped = currentStrip
    }

    if (clauseSteps.isNotEmpty()) {
      for (step in clauseSteps) {
        val clauseAudio = if (step.shouldCloseAfterCommit) audioClipRecorder.consumeUtterance() else null
        applyCaptionClauseStep(step = step, audioPcm16 = clauseAudio, utteranceGroupId = groupId)
      }
    }

    val remainingFull = stripped.remainingFullText
    val hasGroupEntries = _uiState.value.entries.any { it.utteranceGroupId == groupId }
    val changed =
      when {
        remainingFull.isNotBlank() ->
          silenceEndpointDetector.onUserTranscriptUpdated(remainingFull, nowMs)
        clauseSteps.isNotEmpty() || hasGroupEntries ->
          silenceEndpointDetector.onUserTranscriptUpdated(cleanCumulative, nowMs)
        else -> {
          silenceEndpointDetector.reset()
          false
        }
      }
    if (changed && (remainingFull.isNotBlank() || clauseSteps.isNotEmpty())) {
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

    if (remainingFull.isNotBlank() || hasGroupEntries || clauseSteps.isNotEmpty()) {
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

          val shouldTranslateNow = state.translationEnabled && state.selectedAiModel != null
          if (hasPendingText && shouldTranslateNow) {
            var forcedSteps: List<ProgressiveClauseStep> = emptyList()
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
                  clausePacingTracker.evaluateForcedClauses(
                    remainingConfirmedText = currentStrip.remainingConfirmedText,
                    remainingFullText = currentStrip.remainingFullText,
                    quietDurationMs = quietDurationMs,
                    lastSpeechActivityMs = nowMs - quietDurationMs,
                    isFinalizingAsr = false,
                    nowMs = nowMs,
                    priorOpenClauseText = progressiveClauseBuffer.currentOpenSourceText,
                  )
                if (forced != null) {
                  forcedSteps =
                    buildList {
                      for (clause in forced.second) {
                        activeSegmentDispatchedWords.addAndGet(
                          LiveTranslateSentenceStreamer.countWords(clause.text)
                        )
                        activeSegmentDispatchedPrefix =
                          LiveTranslateSentenceStreamer.joinClauses(
                            listOf(activeSegmentDispatchedPrefix, clause.text)
                          )
                        add(progressiveClauseBuffer.advance(clause) { UUID.randomUUID().toString() })
                      }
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

            if (forcedSteps.isNotEmpty()) {
              for (step in forcedSteps) {
                val clauseAudio =
                  if (step.shouldCloseAfterCommit) audioClipRecorder.consumeUtterance() else null
                applyCaptionClauseStep(
                  step = step,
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
            if (
              stillHasPendingText &&
                currentState.translationEnabled &&
                currentState.selectedAiModel != null
            ) {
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
    val endStep: ProgressiveClauseStep?
    val hadOnlyOpenWithoutTail: Boolean
    synchronized(pacingLock) {
      clausePacingTracker.reset()
      val hadOpen = progressiveClauseBuffer.currentOpenId != null
      hadOnlyOpenWithoutTail = hadOpen && tail.isEmpty()
      endStep =
        progressiveClauseBuffer.closeAtUtteranceEnd(trailingTailText = tail) {
          UUID.randomUUID().toString()
        }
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
    if (endStep != null) {
      val tailAudio = audioClipRecorder.consumeUtterance()
      if (hadOnlyOpenWithoutTail) {
        if (tailAudio != null && tailAudio.size >= 2) {
          persistEntryAudioAndSave(
            sessionId = currentSessionIdInternal,
            entryId = endStep.clauseId,
            pcmBytes = tailAudio,
            sampleRateHz = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
          )
        }
      } else {
        applyCaptionClauseStep(
          step = endStep,
          audioPcm16 = tailAudio,
          utteranceGroupId = finishingGroupId,
        )
      }
    }
  }

  private fun allocateNextUtteranceGroup(): Long {
    val next = utteranceGroupCounter.incrementAndGet()
    activeUtteranceGroupId = next
    return next
  }

  private fun applyCaptionClauseStep(
    step: ProgressiveClauseStep,
    audioPcm16: ByteArray? = null,
    utteranceGroupId: Long = activeUtteranceGroupId,
  ) {
    val trimmed = step.fullSourceText.trim()
    if (trimmed.isEmpty()) return
    val state = _uiState.value
    val aiModel = state.selectedAiModel
    val shouldTranslate = state.translationEnabled && aiModel != null
    val sessionIdSnapshot = currentSessionIdInternal
    val entryId = step.clauseId
    val entryExists = step.isExpandingExisting && _uiState.value.entries.any { it.id == entryId }

    if (entryExists) {
      // Preserve the previous visible translation ("translated A") until the updated clause
      // ("A + B") produces its first translated token, then swap cleanly.
      updateEntry(entryId) { existing ->
        existing.copy(
          sourceText = trimmed,
          isTranslating = shouldTranslate,
          translationError = if (shouldTranslate) null else existing.translationError,
        )
      }
    } else {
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
    }

    if (audioPcm16 != null && audioPcm16.size >= 2) {
      persistEntryAudioAndSave(
        sessionId = sessionIdSnapshot,
        entryId = entryId,
        pcmBytes = audioPcm16,
        sampleRateHz = LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
      )
    } else if (step.shouldCloseAfterCommit || entryExists) {
      sessionScope.launch { autoSaveCurrentSession() }
    }
    if (shouldTranslate) {
      enqueueCaptionTranslationRevision(entryId = entryId, sourceText = trimmed)
    }
  }

  private fun enqueueTranslatorWarmupIfNeeded(
    targetQueue: Channel<CaptionTranslationWorkItem>? = translationQueue,
  ) {
    val state = _uiState.value
    if (!state.translationEnabled || state.selectedAiModel == null) return
    if (state.phase != LiveCaptionPhase.CAPTURING && state.phase != LiveCaptionPhase.PREPARING) {
      return
    }
    targetQueue?.trySend(
      CaptionTranslationWorkItem(
        entryId = "__warmup__",
        revision = 0L,
        isWarmupOnly = true,
      )
    )
  }

  private fun enqueueCaptionTranslationRevision(entryId: String, sourceText: String) {
    warmupHelper.preemptActiveWarmupIfRunning()
    val nextRev: Long
    synchronized(translationJobLock) {
      nextRev = (translationStateById[entryId]?.revision ?: 0L) + 1L
      translationStateById[entryId] = CaptionTranslationState(nextRev, sourceText)
      if (activeTranslatingEntryId == entryId && activeTranslatingRevision < nextRev) {
        activeTranslatingModel?.let { runningModel ->
          runCatching { runningModel.runtimeHelper.stopResponse(runningModel) }
        }
      }
    }
    translationQueue?.trySend(CaptionTranslationWorkItem(entryId = entryId, revision = nextRev))
  }

  private fun enqueueRecentUntranslatedEntries() {
    val state = _uiState.value
    val aiModel = state.selectedAiModel ?: return
    if (!state.translationEnabled) return
    val recentUntranslated =
      state.entries.filter {
        it.translatedText.isBlank() && !it.isTranslating && it.translationError == null
      }
    for (entry in recentUntranslated) {
      updateEntry(entry.id) { it.copy(isTranslating = true) }
      enqueueCaptionTranslationRevision(entryId = entry.id, sourceText = entry.sourceText)
    }
  }

  private suspend fun runTranslationWorker(
    epoch: Long,
    queue: Channel<CaptionTranslationWorkItem>,
  ) {
    for (workItem in queue) {
      if (sessionEpoch.get() != epoch) break
      val state = _uiState.value
      val model = state.selectedAiModel
      if (workItem.isWarmupOnly) {
        if (!state.translationEnabled || model == null || !queue.isEmpty) continue
        if (model.initStatusFlow.value is Model.InitializationStatus.Initializing) {
          model.initStatusFlow.first { it !is Model.InitializationStatus.Initializing }
        }
        if (
          sessionEpoch.get() != epoch ||
            !_uiState.value.translationEnabled ||
            model.initStatusFlow.value !is Model.InitializationStatus.Initialized ||
            !queue.isEmpty
        ) {
          continue
        }
        runCatching {
          warmupHelper.runWarmupIfNeeded(
            model = model,
            systemInstruction = LiveCaptionTranslationPromptHelper.SYSTEM_INSTRUCTION,
            sampleTargetLanguage = _uiState.value.targetLanguage,
            isStillValid = {
              sessionEpoch.get() == epoch &&
                _uiState.value.translationEnabled &&
                !_uiState.value.isPaused &&
                queue.isEmpty
            },
            coroutineScope = sessionScope,
          )
        }
        continue
      }
      val entryId = workItem.entryId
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

      val runSnapshot =
        synchronized(translationJobLock) {
          val latest = translationStateById[entryId]
          if (latest == null || workItem.revision < latest.revision) {
            null
          } else {
            activeTranslatingEntryId = entryId
            activeTranslatingRevision = latest.revision
            activeTranslatingModel = model
            latest
          }
        } ?: continue

      val runRev = runSnapshot.revision
      val sourceText = runSnapshot.latestSourceText
      val targetLang = _uiState.value.targetLanguage
      try {
        val translated =
          translateSegmentWithLlm(
            model = model,
            sourceText = sourceText,
            targetLanguage = targetLang,
            onPartialTranslation = { partial ->
              if (
                sessionEpoch.get() == epoch &&
                  translationStateById[entryId]?.revision == runRev &&
                  partial.isNotBlank()
              ) {
                updateEntry(entryId) {
                  it.copy(translatedText = partial, isTranslating = true, translationError = null)
                }
              }
            },
          )
        val superseded = (translationStateById[entryId]?.revision ?: 0L) > runRev
        if (!superseded) {
          updateEntry(entryId) {
            val nextText = if (translated.isNotBlank()) translated else it.translatedText
            it.copy(translatedText = nextText, isTranslating = false, translationError = null)
          }
          autoSaveCurrentSession()
        }
      } catch (e: CancellationException) {
        val superseded = (translationStateById[entryId]?.revision ?: 0L) > runRev
        if (!superseded) {
          updateEntry(entryId) { it.copy(isTranslating = false) }
        }
        throw e
      } catch (e: Exception) {
        val superseded = (translationStateById[entryId]?.revision ?: 0L) > runRev
        if (!superseded) {
          Log.w(TAG, "Live Caption segment translation failed", e)
          updateEntry(entryId) {
            it.copy(isTranslating = false, translationError = e.message ?: "Translation failed")
          }
          autoSaveCurrentSession()
        }
      } finally {
        synchronized(translationJobLock) {
          if (activeTranslatingEntryId == entryId && activeTranslatingRevision == runRev) {
            activeTranslatingEntryId = null
            activeTranslatingRevision = 0L
            activeTranslatingModel = null
          }
        }
        warmupHelper.prepareNextAfterTurnIfIdle(
          model = model,
          systemInstruction = LiveCaptionTranslationPromptHelper.SYSTEM_INSTRUCTION,
          isQueueIdle = { queue.isEmpty && sessionEpoch.get() == epoch },
        )
      }
    }
  }

  private suspend fun translateSegmentWithLlm(
    model: Model,
    sourceText: String,
    targetLanguage: Language,
    onPartialTranslation: (String) -> Unit = {},
    forceReset: Boolean = false,
  ): String =
    withContext(inferenceDispatcher) {
      currentCoroutineContext().ensureActive()
      warmupHelper.ensurePreparedBeforeTurn(
        model = model,
        systemInstruction = LiveCaptionTranslationPromptHelper.SYSTEM_INSTRUCTION,
        forceReset = forceReset,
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
    synchronized(pacingLock) {
      progressiveClauseBuffer.reset()
    }
    synchronized(translationJobLock) {
      translationStateById.clear()
      activeTranslatingEntryId = null
      activeTranslatingRevision = 0L
      activeTranslatingModel?.let { m -> runCatching { m.runtimeHelper.stopResponse(m) } }
      activeTranslatingModel = null
    }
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
