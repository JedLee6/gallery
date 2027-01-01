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

package com.google.ai.edge.gallery.customtasks.skydive.services

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.projection.MediaProjection
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatSilenceEndpointDetector
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.skydive.models.AppLaunchTarget
import com.google.ai.edge.gallery.customtasks.skydive.models.InstalledAppMatcher
import com.google.ai.edge.gallery.customtasks.skydive.models.SKYDIVE_MAX_STEPS_PER_COMMAND
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDiveAction
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDiveActionParser
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDiveCommandRun
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDivePermissionState
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDivePhase
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDivePromptBuilder
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDiveStepLog
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDiveUiState
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.asrRecordingErrorCause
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
import com.google.ai.edge.gallery.runtime.EXTRA_CONTEXT_MAX_OUTPUT_TOKENS
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrEngineType
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import com.google.ai.edge.gallery.services.asr.AsrModelRegistry
import com.google.ai.edge.gallery.services.asr.AsrPreparationConfig
import com.google.ai.edge.gallery.services.asr.AsrRecordingOptions
import com.google.ai.edge.gallery.services.asr.AsrService
import com.google.ai.edge.gallery.services.asr.AsrServiceError
import com.google.ai.edge.gallery.services.asr.AsrServiceProvider
import com.google.ai.edge.gallery.services.asr.AsrServiceStatus
import com.google.ai.edge.gallery.services.asr.AsrSessionSettings
import com.google.ai.edge.gallery.services.asr.AsrSettingsRepository
import com.google.ai.edge.gallery.services.asr.AsrUnavailabilityReason
import com.google.ai.edge.litertlm.Contents
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "AGSkyDiveMgr"
private const val HISTORY_FILE_NAME = "skydive_history.json"
private const val MAX_HISTORY_RUNS = 30
private const val SILENCE_TICK_MS = 60L
private const val ASR_STOP_FINALIZE_TIMEOUT_MS = 2_200L

typealias OverlayGestureGuard = suspend (Rect?, suspend () -> Boolean) -> Boolean

/**
 * Process-scoped coordinator managing SkyDive voice transcription, on-device AI reasoning loop,
 * Accessibility UI inspection/execution, floating window state, and persisted command traces.
 */
@Singleton
class SkyDiveSessionManager
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  private val asrServiceProvider: AsrServiceProvider,
  private val asrSettingsRepository: AsrSettingsRepository,
  private val speechSelectionUseCase: SpeechSelectionUseCase,
  private val screenCaptureController: SkyDiveScreenCaptureController,
  @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
  @param:DefaultDispatcher private val inferenceDispatcher: CoroutineDispatcher,
) {
  private val sessionScope = CoroutineScope(SupervisorJob() + ioDispatcher)
  private val gson = Gson()
  private val silenceEndpointDetector = LiveChatSilenceEndpointDetector()
  private val voiceEpoch = AtomicLong(0L)
  private val executionEpoch = AtomicLong(0L)

  private val _uiState =
    MutableStateFlow(
      SkyDiveUiState(
        asrLanguageCode = asrSettingsRepository.selectedLanguageCode.value.ifBlank { "en-US" },
      )
    )
  val uiState: StateFlow<SkyDiveUiState> = _uiState.asStateFlow()

  val isOverlayEnabled: Boolean
    get() = _uiState.value.isOverlayEnabled

  private var onInitializeAiModelCallback: (Model) -> Unit = {}
  private var hasInitializedHostSelection = false
  @Volatile private var overlayGestureGuard: OverlayGestureGuard? = null
  @Volatile private var installedAppsCache: List<AppLaunchTarget> = emptyList()

  private var activeAsrService: AsrService? = null
  private var prepareAsrJob: Job? = null
  private var voiceJob: Job? = null
  private var amplitudeJob: Job? = null
  private var silenceFlushJob: Job? = null
  private var executionJob: Job? = null

  init {
    refreshPermissions()
    syncAsrEngineMetadata()
    loadHistory()
    sessionScope.launch { refreshInstalledApps() }
    sessionScope.launch {
      SkyDiveAccessibilityService.isConnected.collect { connected ->
        _uiState.update { state ->
          state.copy(permissions = state.permissions.copy(hasAccessibility = connected || SkyDiveAccessibilityService.isServiceEnabled(context)))
        }
      }
    }
    sessionScope.launch {
      combine(
          asrSettingsRepository.selectedModelId,
          AsrModelRegistry.allowlistModelsFlow,
          speechSelectionUseCase.hasRegisteredModelsFlow(SpeechModality.ASR),
        ) { modelId, _, hasAsr ->
          modelId to hasAsr
        }
        .distinctUntilChanged()
        .collect {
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
    sessionScope.launch {
      screenCaptureController.isScreenShareActive.collect { active ->
        _uiState.update { it.copy(isScreenShareActive = active) }
      }
    }
    sessionScope.launch {
      screenCaptureController.latestPreviewBitmap.collect { preview ->
        _uiState.update { it.copy(latestScreenPreview = preview) }
      }
    }
  }

  fun attachOverlayGestureGuard(guard: OverlayGestureGuard?) {
    overlayGestureGuard = guard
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
          selectedModel.isLlm && current.selectedAiModel?.name == selectedModel.name -> selectedModel
          current.selectedAiModel != null ->
            availableAiModels.firstOrNull { it.name == current.selectedAiModel.name }
              ?: current.selectedAiModel
          selectedModel.isLlm -> selectedModel
          else -> availableAiModels.firstOrNull { it.isLlm }
        }
      hasInitializedHostSelection = true
      val isInit = nextAiModel?.initStatusFlow?.value is Model.InitializationStatus.Initializing
      current.copy(
        availableAiModels = availableAiModels.filter { it.isLlm },
        selectedAiModel = nextAiModel,
        isInitializingAiModel = isInit,
      )
    }
  }

  fun syncSelectedAiModelStatus(model: Model) {
    val cur = _uiState.value.selectedAiModel ?: return
    if (cur.name != model.name) return
    val status = model.initStatusFlow.value
    _uiState.update {
      it.copy(
        selectedAiModel = model,
        isInitializingAiModel = status is Model.InitializationStatus.Initializing,
      )
    }
  }

  fun selectAiModel(model: Model) {
    _uiState.update {
      it.copy(
        selectedAiModel = model,
        isInitializingAiModel =
          model.initStatusFlow.value is Model.InitializationStatus.Initializing,
        errorMessage = null,
      )
    }
    if (
      model.initStatusFlow.value is Model.InitializationStatus.Idle ||
        model.initStatusFlow.value is Model.InitializationStatus.Failed
    ) {
      onInitializeAiModelCallback(model)
    }
  }

  fun onAsrLanguageCodeSelected(languageCode: String) {
    asrSettingsRepository.setSelectedLanguageCode(languageCode)
    syncAsrEngineMetadata()
    prepareAsrEngine()
  }

  fun dismissSpeechEngineError() {
    _uiState.update { it.copy(speechEngineError = null) }
  }

  fun refreshPermissions() {
    val perms =
      SkyDivePermissionState(
        hasAccessibility = SkyDiveAccessibilityService.isServiceEnabled(context),
        hasOverlay = Settings.canDrawOverlays(context),
        hasRecordAudio =
          ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED,
      )
    _uiState.update { it.copy(permissions = perms) }
  }

  fun onFloatingServiceStarted() {
    refreshPermissions()
    _uiState.update { it.copy(isOverlayEnabled = true, isOverlayCollapsed = false, errorMessage = null) }
    sessionScope.launch { refreshInstalledApps() }
  }

  fun disableFloatingOverlay() {
    stopVoiceRecording(discard = true)
    stopExecution()
    stopScreenShare()
    _uiState.update { it.copy(isOverlayEnabled = false) }
  }

  fun startWithMediaProjection(projection: MediaProjection): Boolean =
    screenCaptureController.startWithProjection(projection)

  fun stopScreenShare() {
    screenCaptureController.stopScreenShare()
  }

  fun toggleVisualVision(enabled: Boolean) {
    _uiState.update { it.copy(isVisualVisionEnabled = enabled) }
  }

  fun toggleOverlayCollapsed() {
    _uiState.update { it.copy(isOverlayCollapsed = !it.isOverlayCollapsed) }
  }

  fun updateCommandDraft(text: String) {
    _uiState.update { it.copy(commandDraft = text) }
  }

  fun toggleAutoSendOnPause(enabled: Boolean) {
    _uiState.update { it.copy(autoSendOnPause = enabled) }
  }

  fun clearHistory() {
    _uiState.update { it.copy(historyRuns = emptyList()) }
    sessionScope.launch { saveHistory(emptyList()) }
  }

  fun prepareAsrEngine() {
    val prev = prepareAsrJob
    _uiState.update { it.copy(asrReadiness = SpeechEngineReadiness.WARMING) }
    prepareAsrJob =
      sessionScope.launch {
        prev?.cancelAndJoin()
        val (service, cause) = prepareSelectedAsrService()
        if (service != null) {
          activeAsrService = service
          _uiState.update {
            it.copy(asrReadiness = SpeechEngineReadiness.READY, speechEngineError = null)
          }
        } else {
          _uiState.update {
            it.copy(
              asrReadiness = SpeechEngineReadiness.ERROR,
              speechEngineError =
                cause?.let { c -> SpeechEngineError(SpeechEngineKind.SPEECH_RECOGNITION, c) },
            )
          }
        }
      }
  }

  fun toggleVoiceCommand() {
    if (_uiState.value.isListening) {
      finalizeVoiceAndSubmit()
    } else {
      startVoiceCommand()
    }
  }

  fun startVoiceCommand() {
    refreshPermissions()
    if (!_uiState.value.permissions.hasRecordAudio) {
      _uiState.update {
        it.copy(
          phase = SkyDivePhase.ERROR,
          errorMessage = "Microphone permission is required for voice commands.",
        )
      }
      return
    }
    if (_uiState.value.isExecuting) {
      stopExecution()
    }
    val epoch = voiceEpoch.incrementAndGet()
    stopVoiceJobsOnly()
    silenceEndpointDetector.reset()
    _uiState.update {
      it.copy(
        phase = SkyDivePhase.LISTENING,
        isOverlayCollapsed = false,
        commandDraft = "",
        liveTranscriptConfirmed = "",
        liveTranscriptInterim = "",
        audioLevel = 0f,
        silenceEndpointStatus = SilenceEndpointStatus(),
        statusMessage = context.getString(R.string.skydive_status_listening),
        errorMessage = null,
      )
    }

    voiceJob =
      sessionScope.launch {
        try {
          prepareAsrJob?.join()
          if (voiceEpoch.get() != epoch || !_uiState.value.isListening) return@launch
          val service = activeAsrService ?: prepareSelectedAsrService().first
          if (service == null) {
            _uiState.update {
              it.copy(
                phase = SkyDivePhase.ERROR,
                errorMessage = "Speech recognition engine is not ready.",
              )
            }
            return@launch
          }
          activeAsrService = service

          amplitudeJob =
            launch {
              service.currentAmplitude.collect { level ->
                if (voiceEpoch.get() != epoch || !_uiState.value.isListening) return@collect
                val nowMs = SystemClock.elapsedRealtime()
                val hasText = _uiState.value.commandDraft.isNotBlank()
                val extended =
                  if (_uiState.value.autoSendOnPause) {
                    silenceEndpointDetector.onAudioAmplitude(
                      level = level,
                      hasPendingTranscript = hasText,
                      nowMs = nowMs,
                    )
                  } else {
                    false
                  }
                val endpointStatus =
                  if (_uiState.value.autoSendOnPause) {
                    silenceEndpointDetector.status(
                      hasPendingTranscript = hasText,
                      isFinalizingAsr = false,
                      nowMs = nowMs,
                    )
                  } else {
                    SilenceEndpointStatus()
                  }
                _uiState.update { cur ->
                  cur.copy(audioLevel = level, silenceEndpointStatus = endpointStatus)
                }
                if (extended && hasText && silenceFlushJob?.isActive != true) {
                  scheduleSilenceAutoSend(epoch)
                }
              }
            }

          var lastCumulative = ""
          service
            .startRecording(AsrRecordingOptions(showInterimResults = true, enableEchoCancellation = false))
            .catch { err ->
              if (voiceEpoch.get() != epoch) return@catch
              val asrErr = err as? AsrServiceError ?: AsrServiceError.Unknown(err.message ?: "ASR error", err)
              if (asrErr is AsrServiceError.NoSpeechDetected) {
                val cmd = lastCumulative.ifBlank { _uiState.value.commandDraft }.trim()
                if (cmd.isNotEmpty()) {
                  onVoiceFinalized(epoch, cmd)
                } else {
                  _uiState.update {
                    it.copy(phase = SkyDivePhase.IDLE, audioLevel = 0f, statusMessage = "")
                  }
                }
              } else {
                val cause =
                  asrRecordingErrorCause(
                    asrErr,
                    AsrModelRegistry.metadataFor(_uiState.value.asrEngineType).installsLanguagePacks,
                  )
                _uiState.update {
                  it.copy(
                    phase = SkyDivePhase.ERROR,
                    audioLevel = 0f,
                    speechEngineError =
                      cause?.let { c -> SpeechEngineError(SpeechEngineKind.SPEECH_RECOGNITION, c) },
                    errorMessage = err.message ?: "Voice recognition failed",
                  )
                }
              }
            }
            .collect { cumulative ->
              if (voiceEpoch.get() != epoch || !_uiState.value.isListening) return@collect
              lastCumulative = cumulative
              val snapshot = service.currentTranscriptSnapshot.value
              val confirmed = snapshot.finalText.trim()
              val interim = snapshot.interimText.trim()
              val combined = cumulative.trim()
              if (combined.isNotEmpty() && _uiState.value.autoSendOnPause) {
                val nowMs = SystemClock.elapsedRealtime()
                val textAdvanced = silenceEndpointDetector.onUserTranscriptUpdated(combined, nowMs)
                if (textAdvanced && silenceFlushJob?.isActive != true) {
                  scheduleSilenceAutoSend(epoch)
                }
              }
              _uiState.update {
                it.copy(
                  commandDraft = combined,
                  liveTranscriptConfirmed = confirmed,
                  liveTranscriptInterim = interim,
                )
              }
            }

          if (voiceEpoch.get() == epoch && _uiState.value.isListening) {
            val finalCmd = lastCumulative.ifBlank { _uiState.value.commandDraft }.trim()
            if (finalCmd.isNotEmpty()) {
              onVoiceFinalized(epoch, finalCmd)
            } else {
              _uiState.update { it.copy(phase = SkyDivePhase.IDLE, audioLevel = 0f) }
            }
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Voice capture failed", e)
          _uiState.update {
            it.copy(
              phase = SkyDivePhase.ERROR,
              audioLevel = 0f,
              errorMessage = e.message ?: "Voice capture error",
            )
          }
        } finally {
          amplitudeJob?.cancel()
        }
      }
  }

  private fun scheduleSilenceAutoSend(epoch: Long) {
    silenceFlushJob?.cancel()
    silenceFlushJob =
      sessionScope.launch {
        while (isActive && voiceEpoch.get() == epoch && _uiState.value.isListening) {
          val nowMs = SystemClock.elapsedRealtime()
          val hasText = _uiState.value.commandDraft.isNotBlank()
          val status =
            silenceEndpointDetector.status(
              hasPendingTranscript = hasText,
              isFinalizingAsr = false,
              nowMs = nowMs,
            )
          _uiState.update { it.copy(silenceEndpointStatus = status) }
          if (hasText && silenceEndpointDetector.remainingDelayMs(nowMs) <= 0L) {
            finalizeVoiceAndSubmit()
            break
          }
          delay(SILENCE_TICK_MS)
        }
      }
  }

  fun finalizeVoiceAndSubmit() {
    val curEpoch = voiceEpoch.get()
    if (!_uiState.value.isListening) {
      val cmd = _uiState.value.commandDraft.trim()
      if (cmd.isNotEmpty()) submitCommand(cmd)
      return
    }
    silenceFlushJob?.cancel()
    sessionScope.launch {
      withTimeoutOrNull(ASR_STOP_FINALIZE_TIMEOUT_MS) {
        runCatching { activeAsrService?.stopRecording() }
      }
      if (voiceEpoch.get() == curEpoch) {
        val cmd = _uiState.value.commandDraft.trim()
        stopVoiceRecording(discard = false)
        if (cmd.isNotEmpty()) {
          executeCommandInternal(cmd)
        } else {
          _uiState.update { it.copy(phase = SkyDivePhase.IDLE, statusMessage = "") }
        }
      }
    }
  }

  private fun onVoiceFinalized(epoch: Long, finalCmd: String) {
    if (voiceEpoch.get() != epoch) return
    voiceEpoch.incrementAndGet()
    stopVoiceJobsOnly()
    _uiState.update {
      it.copy(
        commandDraft = finalCmd,
        audioLevel = 0f,
        silenceEndpointStatus = SilenceEndpointStatus(),
      )
    }
    executeCommandInternal(finalCmd)
  }

  private fun stopVoiceRecording(discard: Boolean) {
    voiceEpoch.incrementAndGet()
    stopVoiceJobsOnly()
    sessionScope.launch { runCatching { activeAsrService?.cancelRecording() } }
    if (discard) {
      _uiState.update {
        it.copy(
          phase = if (it.isListening) SkyDivePhase.IDLE else it.phase,
          audioLevel = 0f,
          silenceEndpointStatus = SilenceEndpointStatus(),
        )
      }
    } else {
      _uiState.update {
        it.copy(audioLevel = 0f, silenceEndpointStatus = SilenceEndpointStatus())
      }
    }
  }

  private fun stopVoiceJobsOnly() {
    silenceFlushJob?.cancel()
    silenceFlushJob = null
    amplitudeJob?.cancel()
    amplitudeJob = null
    voiceJob?.cancel()
    voiceJob = null
  }

  fun submitCommand(rawCommand: String) {
    val cmd = rawCommand.trim()
    if (cmd.isEmpty()) return
    if (_uiState.value.isListening) {
      stopVoiceRecording(discard = false)
    }
    _uiState.update { it.copy(commandDraft = cmd) }
    executeCommandInternal(cmd)
  }

  fun stopExecution() {
    executionEpoch.incrementAndGet()
    executionJob?.cancel()
    executionJob = null
    _uiState.value.selectedAiModel?.let { model ->
      runCatching { model.runtimeHelper.stopResponse(model) }
    }
    _uiState.update {
      if (it.isExecuting) {
        it.copy(phase = SkyDivePhase.CANCELLED, statusMessage = "Cancelled", errorMessage = null)
      } else {
        it
      }
    }
  }

  private fun executeCommandInternal(command: String) {
    val epoch = executionEpoch.incrementAndGet()
    executionJob?.cancel()
    refreshPermissions()

    val a11yService = SkyDiveAccessibilityService.instance
    if (a11yService == null) {
      _uiState.update {
        it.copy(
          phase = SkyDivePhase.ERROR,
          statusMessage = context.getString(R.string.skydive_status_need_accessibility),
          errorMessage = "Please turn on SkyDive Accessibility Service first.",
        )
      }
      return
    }

    val aiModel = _uiState.value.selectedAiModel
    if (aiModel == null) {
      _uiState.update {
        it.copy(
          phase = SkyDivePhase.ERROR,
          statusMessage = "Select an AI model",
          errorMessage = "Please select an AI model to execute commands.",
        )
      }
      return
    }

    executionJob =
      sessionScope.launch {
        val runId = UUID.randomUUID().toString()
        val stepsList = ArrayList<SkyDiveStepLog>()
        val historyLines = ArrayList<String>()
        var finalSummary = ""
        var succeeded = false

        _uiState.update {
          it.copy(
            phase = SkyDivePhase.EXECUTING,
            currentStepNumber = 0,
            statusMessage = "Preparing AI…",
            liveStepLogs = emptyList(),
            errorMessage = null,
          )
        }

        try {
          ensureAiModelInitialized(aiModel)
          refreshInstalledApps()
          val relatedApps = InstalledAppMatcher.findRelatedAppsForGoal(command, installedAppsCache)
          var previousActionSignature: String? = null
          var sameActionRepeatCount = 0
          var parseFailureRetryCount = 0
          var step = 1

          while (step <= SKYDIVE_MAX_STEPS_PER_COMMAND && currentCoroutineContext().isActive && executionEpoch.get() == epoch) {
            val activeService =
              SkyDiveAccessibilityService.instance
                ?: throw IllegalStateException("Accessibility service disconnected")

            _uiState.update {
              it.copy(currentStepNumber = step, statusMessage = "Step $step/${SKYDIVE_MAX_STEPS_PER_COMMAND}: Reading screen")
            }

            val snapshot =
              activeService.captureScreenSnapshot(
                ownPackageName = context.packageName,
                overlayWindowTitle = SKYDIVE_OVERLAY_WINDOW_TITLE,
              )
            _uiState.update {
              it.copy(activeAppName = snapshot.appName.ifBlank { snapshot.packageName })
            }

            val wantsVisionForLlm = aiModel.supportImage && _uiState.value.isVisualVisionEnabled
            val capturedScreenBitmap =
              if (wantsVisionForLlm || screenCaptureController.isScreenShareActive.value) {
                captureVisualScreenBitmap(activeService)
              } else {
                null
              }
            val llmImageBitmap = capturedScreenBitmap.takeIf { wantsVisionForLlm }

            val nudge =
              when {
                sameActionRepeatCount >= 1 ->
                  "Previous action did not advance the goal. Pick a DIFFERENT action, tap visual icons with tap_xy, use swipe/swipe_sequence for games, open_app, or back."
                parseFailureRetryCount > 0 ->
                  "Reply ONLY with one valid JSON object matching the schema. Example: {\"action\":\"open_app\",\"app\":\"YouTube\",\"reason\":\"open app\"}"
                else -> null
              }

            val prompt =
              SkyDivePromptBuilder.buildStepPrompt(
                goal = command,
                snapshot = snapshot,
                stepNumber = step,
                maxSteps = SKYDIVE_MAX_STEPS_PER_COMMAND,
                actionHistory = historyLines,
                matchingApps = relatedApps,
                hasVisualScreenshot = llmImageBitmap != null,
                nudge = nudge,
              )

            _uiState.update {
              it.copy(
                statusMessage =
                  if (llmImageBitmap != null) {
                    "Step $step/${SKYDIVE_MAX_STEPS_PER_COMMAND}: AI seeing screen"
                  } else {
                    "Step $step/${SKYDIVE_MAX_STEPS_PER_COMMAND}: AI thinking"
                  }
              )
            }

            val rawResponse =
              runSingleLlmDecisionStep(
                model = aiModel,
                prompt = prompt,
                screenshotBitmap = llmImageBitmap,
              )
            currentCoroutineContext().ensureActive()

            val action =
              SkyDiveActionParser.parse(
                rawResponse = rawResponse,
                screenWidthPx = snapshot.screenWidthPx,
                screenHeightPx = snapshot.screenHeightPx,
              )
            if (action == null) {
              Log.w(TAG, "Step $step unparseable LLM reply: $rawResponse")
              parseFailureRetryCount++
              if (parseFailureRetryCount >= 2) {
                finalSummary = "AI response could not be parsed as an action."
                stepsList +=
                  SkyDiveStepLog(
                    stepNumber = step,
                    actionLabel = "Invalid reply",
                    detail = rawResponse.take(80),
                    success = false,
                  )
                break
              }
              continue
            }
            parseFailureRetryCount = 0

            val sig = action.toString()
            if (sig == previousActionSignature) {
              sameActionRepeatCount++
            } else {
              sameActionRepeatCount = 0
              previousActionSignature = sig
            }

            if (action is SkyDiveAction.Done) {
              succeeded = true
              finalSummary = action.summary
              stepsList += SkyDiveStepLog(step, "Done", action.summary, success = true)
              _uiState.update { it.copy(liveStepLogs = stepsList.toList()) }
              break
            }
            if (action is SkyDiveAction.Fail) {
              succeeded = false
              finalSummary = action.summary
              stepsList += SkyDiveStepLog(step, "Stopped", action.summary, success = false)
              _uiState.update { it.copy(liveStepLogs = stepsList.toList()) }
              break
            }

            _uiState.update {
              it.copy(statusMessage = "Step $step: ${action.humanSummary}")
            }

            val outcome =
              activeService.executeAction(
                action = action,
                runWithoutOverlayOverlap = { rect, op ->
                  val guard = overlayGestureGuard
                  if (guard != null) guard(rect, op) else op()
                },
                resolveLaunchIntent = { query ->
                  val target = InstalledAppMatcher.findBestApp(query, installedAppsCache)
                  if (target == null) {
                    query to null
                  } else {
                    val launchIntent = context.packageManager.getLaunchIntentForPackage(target.packageName)
                    target.label to launchIntent
                  }
                },
              )

            stepsList +=
              SkyDiveStepLog(
                stepNumber = step,
                actionLabel = action.humanSummary,
                detail = outcome.message,
                success = outcome.success,
              )
            historyLines += "Step $step: ${action.humanSummary} -> ${outcome.message}"
            _uiState.update { it.copy(liveStepLogs = stepsList.toList()) }

            val settleMs =
              when (action) {
                is SkyDiveAction.OpenApp -> 1_300L
                is SkyDiveAction.TypeText -> 850L
                is SkyDiveAction.SwipeSequence -> 400L
                is SkyDiveAction.SwipeDirection,
                is SkyDiveAction.SwipeCoordinates -> 420L
                is SkyDiveAction.TapCoordinates -> 700L
                is SkyDiveAction.Scroll -> 650L
                is SkyDiveAction.Wait -> 250L
                else -> 750L
              }
            delay(settleMs)
            step++
          }

          if (finalSummary.isBlank()) {
            finalSummary = "Reached max $SKYDIVE_MAX_STEPS_PER_COMMAND steps"
          }

          val completedRun =
            SkyDiveCommandRun(
              id = runId,
              command = command,
              statusSummary = finalSummary,
              isSuccess = succeeded,
              timestampMs = System.currentTimeMillis(),
              steps = stepsList.toList(),
            )
          val updatedHistory = (listOf(completedRun) + _uiState.value.historyRuns).take(MAX_HISTORY_RUNS)
          saveHistory(updatedHistory)
          _uiState.update {
            it.copy(
              phase = if (succeeded) SkyDivePhase.COMPLETED else SkyDivePhase.ERROR,
              statusMessage = finalSummary,
              historyRuns = updatedHistory,
              errorMessage = if (succeeded) null else finalSummary,
            )
          }
        } catch (e: CancellationException) {
          _uiState.update {
            if (it.phase == SkyDivePhase.CANCELLED) it
            else it.copy(phase = SkyDivePhase.CANCELLED, statusMessage = "Cancelled")
          }
          throw e
        } catch (e: Exception) {
          Log.e(TAG, "SkyDive command execution error", e)
          val errText = e.message ?: "Execution error"
          _uiState.update {
            it.copy(
              phase = SkyDivePhase.ERROR,
              statusMessage = errText,
              errorMessage = errText,
            )
          }
        }
      }
  }

  private suspend fun ensureAiModelInitialized(model: Model) {
    val curStatus = model.initStatusFlow.value
    if (curStatus is Model.InitializationStatus.Initialized && model.instance != null) return
    _uiState.update { it.copy(isInitializingAiModel = true) }
    try {
      if (curStatus !is Model.InitializationStatus.Initializing) {
        withContext(Dispatchers.Main) { onInitializeAiModelCallback(model) }
      }
      val finalStatus =
        model.initStatusFlow.first {
          it is Model.InitializationStatus.Initialized || it is Model.InitializationStatus.Failed
        }
      if (finalStatus is Model.InitializationStatus.Failed) {
        throw finalStatus.error
      }
    } finally {
      _uiState.update { it.copy(isInitializingAiModel = false) }
    }
  }

  private suspend fun captureVisualScreenBitmap(
    activeService: SkyDiveAccessibilityService,
  ): Bitmap? {
    var captured: Bitmap? = null
    val captureOp: suspend () -> Boolean = {
      captured =
        if (screenCaptureController.isScreenShareActive.value) {
          screenCaptureController.awaitScreenshot()
            ?: activeService.takeVisualScreenshot(maxLongestSide = 768)
        } else {
          activeService.takeVisualScreenshot(maxLongestSide = 768)
        }
      captured != null
    }
    val guard = overlayGestureGuard
    if (guard != null) {
      guard(Rect(0, 0, 100_000, 100_000), captureOp)
    } else {
      captureOp()
    }
    val bitmap = captured
    if (bitmap != null && !screenCaptureController.isScreenShareActive.value) {
      screenCaptureController.updatePreviewFromExternalBitmap(bitmap)
    }
    return bitmap
  }

  private suspend fun runSingleLlmDecisionStep(
    model: Model,
    prompt: String,
    screenshotBitmap: Bitmap? = null,
  ): String =
    withContext(inferenceDispatcher) {
      currentCoroutineContext().ensureActive()
      if (screenshotBitmap != null) {
        try {
          return@withContext invokeSingleTurn(model, prompt, screenshotBitmap)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.w(
            TAG,
            "Vision inference failed for '${model.name}'; retrying step in text mode",
            e,
          )
        }
      }
      invokeSingleTurn(model, prompt, screenshotBitmap = null)
    }

  private suspend fun invokeSingleTurn(
    model: Model,
    prompt: String,
    screenshotBitmap: Bitmap?,
  ): String {
    model.runtimeHelper.resetConversation(
      model = model,
      supportImage = screenshotBitmap != null,
      supportAudio = false,
      systemInstruction = Contents.of(SkyDivePromptBuilder.SYSTEM_INSTRUCTION),
    )
    currentCoroutineContext().ensureActive()

    val completion = CompletableDeferred<String>()
    val rawBuilder = StringBuilder()

    model.runtimeHelper.runInference(
      model = model,
      input = prompt,
      images = if (screenshotBitmap != null) listOf(screenshotBitmap) else emptyList(),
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
      onError = { errorMsg ->
        if (!completion.isCompleted) {
          completion.completeExceptionally(IllegalStateException(errorMsg))
        }
      },
      coroutineScope = sessionScope,
      extraContext =
        mapOf(
          "enable_thinking" to "false",
          EXTRA_CONTEXT_MAX_OUTPUT_TOKENS to "220",
        ),
    )

    return try {
      withTimeoutOrNull(35_000L) { completion.await() }
        ?: run {
          runCatching { model.runtimeHelper.stopResponse(model) }
          rawBuilder.toString()
        }
    } catch (e: CancellationException) {
      runCatching { model.runtimeHelper.stopResponse(model) }
      throw e
    }
  }

  private suspend fun refreshInstalledApps() =
    withContext(ioDispatcher) {
      val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      val resolveInfos = runCatching { context.packageManager.queryIntentActivities(launcherIntent, 0) }.getOrNull().orEmpty()
      val seenPkgs = HashSet<String>()
      val targets =
        resolveInfos.mapNotNull { info ->
          val activityInfo = info.activityInfo ?: return@mapNotNull null
          val pkg = activityInfo.packageName ?: return@mapNotNull null
          if (!seenPkgs.add(pkg)) return@mapNotNull null
          val label = info.loadLabel(context.packageManager)?.toString()?.trim().orEmpty()
          if (label.isEmpty()) return@mapNotNull null
          AppLaunchTarget(label = label, packageName = pkg, activityName = activityInfo.name.orEmpty())
        }.sortedBy { it.label.lowercase() }
      installedAppsCache = targets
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
    val languages =
      if (controlMode == AsrLanguageControlMode.AUTO_DETECT_ONLY || localeTags.isEmpty()) {
        emptyList()
      } else {
        mapEngineLocalesToLanguages(localeTags)
      }
    val rawCode = asrSettingsRepository.selectedLanguageCode.value
    val resolvedCode =
      when {
        controlMode == AsrLanguageControlMode.AUTO_OR_FORCED -> {
          if (AsrDefaults.isAutoDetectLanguageCode(rawCode)) AsrDefaults.AUTO_DETECT_LANGUAGE_CODE
          else if (languages.any { it.toLocale().toLanguageTag().equals(rawCode, true) }) rawCode
          else AsrDefaults.AUTO_DETECT_LANGUAGE_CODE
        }
        controlMode == AsrLanguageControlMode.FORCED_SINGLE -> {
          if (
            AsrDefaults.isAutoDetectLanguageCode(rawCode) ||
              (languages.isNotEmpty() &&
                languages.none { it.toLocale().toLanguageTag().equals(rawCode, true) })
          ) {
            languages.firstOrNull()?.toLocale()?.toLanguageTag() ?: AsrDefaults.LANGUAGE_CODE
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
        availableAsrLanguages = languages,
        asrLanguageCode = resolvedCode,
      )
    }
  }

  private suspend fun prepareSelectedAsrService(): Pair<AsrService?, SpeechEngineErrorCause?> {
    val modelId = asrSettingsRepository.selectedModelId.value
    val engineType = AsrModelRegistry.resolveEngineType(modelId) ?: AsrEngineType.SYSTEM_DEFAULT
    val service = asrServiceProvider.serviceOrNull(engineType)
      ?: return null to SpeechEngineErrorCause.NOT_SUPPORTED
    val model = speechSelectionUseCase.asrModelFor(engineType, modelId)
    val languageCode = _uiState.value.asrLanguageCode.ifBlank { AsrDefaults.LANGUAGE_CODE }
    val installsPacks = AsrModelRegistry.metadataFor(engineType).installsLanguagePacks
    val engineCause =
      when {
        model != null -> speechSelectionUseCase.resolveState(model).toSpeechEngineErrorCause()
        !AsrModelRegistry.isSystemEngine(engineType) -> SpeechEngineErrorCause.NOT_SUPPORTED
        else -> null
      }
    if (engineCause != null) return null to engineCause
    if (installsPacks) {
      val langCause =
        if (model != null) {
          speechSelectionUseCase.resolveLanguageState(model, languageCode).toSpeechEngineErrorCause()
        } else {
          when (service.checkLanguageStatus(languageCode)) {
            AsrServiceStatus.Ready -> null
            AsrServiceStatus.NotDownloaded -> SpeechEngineErrorCause.LANGUAGE_NOT_INSTALLED
            AsrServiceStatus.Unavailable ->
              if (service.unavailabilityReason == AsrUnavailabilityReason.SPEECH_SERVICES_OUTDATED_OR_MISSING) {
                SpeechEngineErrorCause.SPEECH_SERVICES_OUTDATED
              } else {
                SpeechEngineErrorCause.NOT_SUPPORTED
              }
            else -> SpeechEngineErrorCause.OTHER
          }
        }
      if (langCause != null) return null to langCause
    }
    return try {
      val prepConfig =
        AsrSessionSettings(
          modelId = modelId,
          languageCode = languageCode,
          showInterimResults = true,
        ).preparationConfig()
      val prepared =
        asrServiceProvider.prepareServiceOrNull(engineType, prepConfig)
          ?: return null to SpeechEngineErrorCause.NOT_SUPPORTED
      prepared to null
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "SkyDive ASR prep failed", e)
      null to SpeechEngineErrorCause.OTHER
    }
  }

  private fun loadHistory() {
    sessionScope.launch(ioDispatcher) {
      runCatching {
        val file = File(context.filesDir, HISTORY_FILE_NAME)
        if (!file.exists()) return@launch
        val type = object : TypeToken<List<SkyDiveCommandRun>>() {}.type
        val runs: List<SkyDiveCommandRun> = gson.fromJson(file.readText(), type) ?: emptyList()
        _uiState.update { it.copy(historyRuns = runs.take(MAX_HISTORY_RUNS)) }
      }
    }
  }

  private suspend fun saveHistory(runs: List<SkyDiveCommandRun>) =
    withContext(ioDispatcher) {
      runCatching {
        val file = File(context.filesDir, HISTORY_FILE_NAME)
        file.writeText(gson.toJson(runs.take(MAX_HISTORY_RUNS)))
      }
    }
}
