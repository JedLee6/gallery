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

package com.google.ai.edge.gallery.customtasks.livechat.services

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatAsrEvaluation
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatBargeInEvaluator
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatLanguageFormatter
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.LiveChatViewModel
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.TAG
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.asrRecordingErrorCause
import com.google.ai.edge.gallery.data.SpeechEngineErrorCause
import com.google.ai.edge.gallery.data.supplementary.SpeechModality
import com.google.ai.edge.gallery.data.supplementary.toSpeechEngineErrorCause
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrEngineType
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import com.google.ai.edge.gallery.services.asr.AsrModelRegistry
import com.google.ai.edge.gallery.services.asr.AsrRecordingOptions
import com.google.ai.edge.gallery.services.asr.AsrService
import com.google.ai.edge.gallery.services.asr.AsrServiceError
import com.google.ai.edge.gallery.services.asr.AsrServiceStatus
import com.google.ai.edge.gallery.services.asr.AsrSessionSettings
import com.google.ai.edge.gallery.services.asr.AsrUnavailabilityReason
import com.google.ai.edge.gallery.services.asr.LiveChatEchoCancellationBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

private const val ASR_FINALIZE_TIMEOUT_MS = 12_000L
private const val SILENCE_AMPLITUDE_POLL_INTERVAL_MS = 50L

internal fun LiveChatViewModel.prepareAsrEngine() {
  updateUiState {
    it.copy(
      asrReadiness = SpeechEngineReadiness.WARMING,
      asrErrorCause = null,
      isSpeechEngineErrorDismissed = false,
    )
  }
  val previousJob = prepareAsrJob
  prepareAsrJob = viewModelScope.launch {
    previousJob?.cancelAndJoin()
    val result = prepareSelectedAsrEngine()
    val service = result.first
    val errorCause = result.second
    if (service != null) {
      activeAsrService = service
      updateUiState { it.copy(asrReadiness = SpeechEngineReadiness.READY, asrErrorCause = null) }
      onSubsystemReadinessChanged()
    } else {
      reportAsrEngineFailure(errorCause ?: SpeechEngineErrorCause.OTHER)
    }
  }
}

private suspend fun LiveChatViewModel.prepareSelectedAsrEngine():
  Pair<AsrService?, SpeechEngineErrorCause?> {
  val modelId = selectedAsrModelID.value
  val engineType = selectedAsrEngineType
  val service = engineType?.let { asrServiceProvider.serviceOrNull(it) }
  if (engineType == null || service == null) {
    Log.w(TAG, "No ASR engine for selected model '$modelId'")
    return null to SpeechEngineErrorCause.NOT_SUPPORTED
  }
  return try {
    val rawLanguageTag = asrSettingsRepository.selectedLanguageCode.value
    val controlMode = uiState.value.asrLanguageControlMode
    val languageTag =
      if (
        controlMode != AsrLanguageControlMode.AUTO_OR_FORCED &&
          AsrDefaults.isAutoDetectLanguageCode(rawLanguageTag)
      ) {
        AsrDefaults.LANGUAGE_CODE
      } else {
        rawLanguageTag.ifBlank { AsrDefaults.LANGUAGE_CODE }
      }
    val cause = selectedAsrEngineErrorCause(engineType, service, languageTag)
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
    Log.w(TAG, "ASR preparation failed", e)
    null to SpeechEngineErrorCause.OTHER
  }
}

private suspend fun LiveChatViewModel.selectedAsrEngineErrorCause(
  engineType: AsrEngineType,
  service: AsrService,
  languageTag: String,
): SpeechEngineErrorCause? {
  val installsLanguagePacks = AsrModelRegistry.metadataFor(engineType).installsLanguagePacks
  val model = speechSelectionUseCase.asrModelFor(engineType, selectedAsrModelID.value)
  val engineCause =
    when {
      model != null -> speechSelectionUseCase.resolveState(model).toSpeechEngineErrorCause()
      !AsrModelRegistry.isSystemEngine(engineType) &&
        speechSelectionUseCase.hasRegisteredModels(SpeechModality.ASR) ->
        SpeechEngineErrorCause.NOT_SUPPORTED
      else -> null
    }
  val languageCause =
    if (engineCause == null && installsLanguagePacks) {
      if (model != null) {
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
    } else {
      null
    }
  return engineCause ?: languageCause
}

internal fun LiveChatViewModel.reportAsrEngineFailure(cause: SpeechEngineErrorCause) {
  Log.w(TAG, "Selected ASR engine failed: $cause")
  updateUiState {
    it.copy(
      asrReadiness = SpeechEngineReadiness.ERROR,
      asrErrorCause = cause,
      isSpeechEngineErrorDismissed = false,
    )
  }
  pauseForSpeechEngineFailure()
}

internal val LiveChatViewModel.isAsrRecordingOrPending: Boolean
  get() = uiState.value.isRecordingAsr || asrRecordingJob?.isActive == true

/**
 * Starts continuous echo-cancelled ASR listening. Unlike push-to-talk, this does NOT stop TTS
 * playback — instead, TTS and ASR run full-duplex with echo cancellation enabled, and TTS is only
 * interrupted when genuine new user speech is detected by [LiveChatBargeInEvaluator].
 */
internal fun LiveChatViewModel.startContinuousAsrListening(clearTranscript: Boolean = true) {
  if (!uiState.value.isLiveSessionActive) return
  if (uiState.value.hasSpeechEngineError) {
    reshowSpeechEngineError()
    return
  }
  if (isAsrRecordingOrPending) return

  val epoch = asrSessionEpoch.incrementAndGet()
  isStoppingAsr = false
  if (clearTranscript) {
    ignoredEchoPrefix = ""
    confirmedAsrTranscript = ""
    latestRawAsrTranscript = ""
    voiceClipRecorder.reset()
    silenceEndpointDetector.reset()
    acousticBargeInDetector.reset()
    silenceSubmitJob?.cancel()
    silenceSubmitJob = null
    updateUiState {
      it.copy(
        liveTranscript = "",
        silenceEndpointStatus = SilenceEndpointStatus(),
        audioLevel = 0f,
      )
    }
  }

  asrRecordingJob?.cancel()
  asrAmplitudeJob?.cancel()
  asrRecordingJob = viewModelScope.launch {
    try {
      prepareAsrJob?.join()
      if (asrSessionEpoch.get() != epoch || isStoppingAsr || !uiState.value.isLiveSessionActive) {
        return@launch
      }
      if (uiState.value.asrReadiness == SpeechEngineReadiness.ERROR) {
        reportAsrEngineFailure(uiState.value.asrErrorCause ?: SpeechEngineErrorCause.OTHER)
        return@launch
      }
      val (service, errorCause) = prepareSelectedAsrEngine()
      if (service == null) {
        reportAsrEngineFailure(errorCause ?: SpeechEngineErrorCause.OTHER)
        return@launch
      }
      activeAsrService = service
      if (asrSessionEpoch.get() != epoch || isStoppingAsr || !uiState.value.isLiveSessionActive) {
        return@launch
      }
      LiveChatEchoCancellationBridge.setProcessedPcm16Listener { bytes, lengthBytes, amplitude ->
        voiceClipRecorder.onAudioChunk(bytes, lengthBytes, amplitude)
      }

      updateUiState {
        it.copy(
          isRecordingAsr = true,
          isEchoCancellationActive = true,
          asrReadiness = SpeechEngineReadiness.READY,
          asrErrorCause = null,
        )
      }

      asrAmplitudeJob = viewModelScope.launch {
        service.currentAmplitude.collect { level ->
          if (asrSessionEpoch.get() == epoch && uiState.value.isRecordingAsr) {
            updateUiState { it.copy(audioLevel = level) }
            val nowMs = SystemClock.elapsedRealtime()
            val state = uiState.value
            val acousticBargeIn =
              acousticBargeInDetector.onAudioAmplitude(
                level = level,
                isTtsSpeaking = state.isSpeakingTts,
                nowMs = nowMs,
              )
            if (acousticBargeIn) {
              Log.i(TAG, "Acoustic spike detected (level=$level); ducking TTS to confirm speech")
              onAcousticBargeInDetected()
              return@collect
            }
            val hasPendingTranscript =
              state.phase == LiveChatPhase.LISTENING && state.liveTranscript.isNotBlank()
            val extended =
              silenceEndpointDetector.onAudioAmplitude(
                level = level,
                hasPendingTranscript = hasPendingTranscript,
                nowMs = nowMs,
              )
            if (hasPendingTranscript && !isStoppingAsr) {
              val nextStatus =
                silenceEndpointDetector.status(
                  hasPendingTranscript = true,
                  isFinalizingAsr = false,
                  nowMs = nowMs,
                )
              if (uiState.value.silenceEndpointStatus != nextStatus) {
                updateUiState { it.copy(silenceEndpointStatus = nextStatus) }
              }
            }
            if (extended) {
              scheduleSilenceAutoSubmit()
            }
          }
        }
      }

      startRecognitionSegment(epoch = epoch, segmentBase = confirmedAsrTranscript)
    } catch (e: Exception) {
      if (e is CancellationException) throw e
      Log.e(TAG, "Failed to start Live Chat ASR listening", e)
      updateUiState { it.copy(isRecordingAsr = false, audioLevel = 0f) }
    }
  }
}

private suspend fun LiveChatViewModel.startRecognitionSegment(epoch: Long, segmentBase: String) {
  if (
    asrSessionEpoch.get() != epoch ||
      !uiState.value.isRecordingAsr ||
      isStoppingAsr ||
      !uiState.value.isLiveSessionActive
  ) {
    return
  }
  val service =
    activeAsrService ?: selectedAsrEngineType?.let { asrServiceProvider.serviceOrNull(it) } ?: return
  var latestSegmentText = ""
  var segmentFailed = false

  coroutineScope {
    val snapshotObserverJob =
      launch {
        service.currentTranscriptSnapshot.collect { snapshot ->
          if (asrSessionEpoch.get() == epoch && uiState.value.isRecordingAsr) {
            val normalizedDetected =
              LiveChatLanguageFormatter.normalizeLanguageCode(snapshot.detectedLanguageCode)
            if (normalizedDetected != null) {
              latestDetectedAsrLanguageCode = normalizedDetected
              if (uiState.value.asrDetectedLanguageCode != normalizedDetected) {
                updateUiState { it.copy(asrDetectedLanguageCode = normalizedDetected) }
              }
            }
          }
        }
      }
    try {
      service
        .startRecording(
          options = AsrRecordingOptions(showInterimResults = true, enableEchoCancellation = true)
        )
        .catch { e ->
          segmentFailed = true
          val error = e as? AsrServiceError ?: AsrServiceError.Unknown(e.message ?: "ASR error", e)
          if (asrSessionEpoch.get() != epoch || !uiState.value.isRecordingAsr) return@catch
          if (error is AsrServiceError.NoSpeechDetected && !isStoppingAsr) {
            if (latestSegmentText.isNotBlank()) {
              confirmedAsrTranscript = joinTranscript(segmentBase, latestSegmentText)
            }
            scheduleNextRecognitionSegmentIfNeeded(epoch)
          } else {
            Log.w(TAG, "Live Chat ASR segment error: $error")
            val engineType = selectedAsrEngineType
            val installsLanguagePacks =
              engineType?.let { AsrModelRegistry.metadataFor(it).installsLanguagePacks } == true
            val engineCause =
              asrRecordingErrorCause(error = error, installsLanguagePacks = installsLanguagePacks)
            if (engineCause != null) {
              reportAsrEngineFailure(engineCause)
            } else if (!isStoppingAsr && uiState.value.isLiveSessionActive) {
              // Transient error (e.g. RecognizerBusy): brief yield then restart segment.
              delay(250L)
              scheduleNextRecognitionSegmentIfNeeded(epoch)
            }
          }
        }
        .collect { segmentText ->
          if (asrSessionEpoch.get() != epoch || !uiState.value.isRecordingAsr) return@collect
          LiveChatLanguageFormatter.normalizeLanguageCode(
              service.currentTranscriptSnapshot.value.detectedLanguageCode
            )
            ?.let { detected ->
              latestDetectedAsrLanguageCode = detected
              if (uiState.value.asrDetectedLanguageCode != detected) {
                updateUiState { it.copy(asrDetectedLanguageCode = detected) }
              }
            }
          latestSegmentText = segmentText
          val cumulative = joinTranscript(segmentBase, segmentText)
          latestRawAsrTranscript = cumulative
          handleAsrTranscriptUpdate(cumulative)
        }
    } finally {
      snapshotObserverJob.cancel()
    }
  }

  if (!segmentFailed && asrSessionEpoch.get() == epoch && uiState.value.isRecordingAsr) {
    if (latestSegmentText.isNotBlank()) {
      confirmedAsrTranscript = joinTranscript(segmentBase, latestSegmentText)
    }
    if (!isStoppingAsr && uiState.value.isLiveSessionActive) {
      scheduleNextRecognitionSegmentIfNeeded(epoch)
    }
  }
}

private fun LiveChatViewModel.handleAsrTranscriptUpdate(rawCumulativeText: String) {
  val isSpeakingOrTail = isTtsSpeakingOrInEchoTail()
  val recentTts =
    buildString {
      val active = uiState.value.activeSpokenText.trim()
      val recent = getRecentSpokenTtsText().trim()
      if (recent.isNotEmpty()) append(recent)
      if (active.isNotEmpty() && !recent.contains(active)) {
        if (isNotEmpty()) append(' ')
        append(active)
      }
    }
  val evaluation =
    LiveChatBargeInEvaluator.evaluateAsrEmission(
      rawTranscript = rawCumulativeText,
      ignoredEchoPrefix = ignoredEchoPrefix,
      isTtsSpeakingOrTail = isSpeakingOrTail,
      recentSpokenTtsText = recentTts,
    )
  when (evaluation) {
    is LiveChatAsrEvaluation.Ignore -> {
      ignoredEchoPrefix = evaluation.ignoredEchoPrefix
    }
    is LiveChatAsrEvaluation.EchoSuppressed -> {
      ignoredEchoPrefix = evaluation.ignoredEchoPrefix
      Log.d(TAG, "Suppressed residual TTS echo in ASR: '${evaluation.ignoredEchoPrefix}'")
    }
    is LiveChatAsrEvaluation.BargeIn -> {
      val state = uiState.value
      val isAssistantActive =
        state.phase == LiveChatPhase.SPEAKING ||
          state.phase == LiveChatPhase.THINKING ||
          state.isSpeakingTts ||
          state.isRunningInference
      if (isAssistantActive) {
        if (evaluation.userText.isNotBlank()) {
          voiceClipRecorder.markSpeechActivity()
        }
        Log.i(TAG, "User barge-in detected: '${evaluation.userText}'")
        onUserBargeInDetected(evaluation.userText)
      } else if (state.phase == LiveChatPhase.LISTENING) {
        val nowMs = SystemClock.elapsedRealtime()
        val transcriptChanged =
          silenceEndpointDetector.onUserTranscriptUpdated(
            transcript = evaluation.userText,
            nowMs = nowMs,
          )
        if (transcriptChanged && evaluation.userText.isNotBlank()) {
          voiceClipRecorder.markSpeechActivity()
        }
        val endpointStatus =
          silenceEndpointDetector.status(
            hasPendingTranscript = evaluation.userText.isNotBlank(),
            isFinalizingAsr = isStoppingAsr,
            nowMs = nowMs,
          )
        updateUiState {
          it.copy(
            phase = LiveChatPhase.LISTENING,
            liveTranscript = evaluation.userText,
            silenceEndpointStatus = endpointStatus,
          )
        }
        if (transcriptChanged || silenceSubmitJob?.isActive != true) {
          scheduleSilenceAutoSubmit()
        }
      }
    }
    is LiveChatAsrEvaluation.UserSpeech -> {
      val currentState = uiState.value
      val currentPhase = currentState.phase
      if (currentPhase == LiveChatPhase.THINKING || currentState.isSpeakingTts || currentState.isTtsDucked) {
        if (evaluation.userText.isNotBlank()) {
          voiceClipRecorder.markSpeechActivity()
        }
        onUserBargeInDetected(evaluation.userText)
      } else if (currentPhase == LiveChatPhase.LISTENING) {
        val nowMs = SystemClock.elapsedRealtime()
        val transcriptChanged =
          silenceEndpointDetector.onUserTranscriptUpdated(
            transcript = evaluation.userText,
            nowMs = nowMs,
          )
        if (transcriptChanged && evaluation.userText.isNotBlank()) {
          voiceClipRecorder.markSpeechActivity()
        }
        val endpointStatus =
          silenceEndpointDetector.status(
            hasPendingTranscript = evaluation.userText.isNotBlank(),
            isFinalizingAsr = isStoppingAsr,
            nowMs = nowMs,
          )
        updateUiState {
          it.copy(
            phase = LiveChatPhase.LISTENING,
            liveTranscript = evaluation.userText,
            silenceEndpointStatus = endpointStatus,
          )
        }
        if (transcriptChanged || silenceSubmitJob?.isActive != true) {
          scheduleSilenceAutoSubmit()
        }
      }
    }
  }
}

internal fun LiveChatViewModel.scheduleSilenceAutoSubmit() {
  silenceSubmitJob?.cancel()
  silenceSubmitJob = viewModelScope.launch {
    while (true) {
      val nowMs = SystemClock.elapsedRealtime()
      val state = uiState.value
      // Sample currentAmplitude periodically as well because StateFlow conflates repeated identical
      // values (e.g., loud speech saturating at 1.0f), which would otherwise stop extending the turn.
      if (
        state.isLiveSessionActive &&
          state.isRecordingAsr &&
          state.phase == LiveChatPhase.LISTENING &&
          state.liveTranscript.isNotBlank() &&
          !isStoppingAsr
      ) {
        activeAsrService?.currentAmplitude?.value?.let { level ->
          silenceEndpointDetector.onAudioAmplitude(
            level = level,
            hasPendingTranscript = true,
            nowMs = nowMs,
          )
        }
      }
      val hasPendingTranscript =
        state.isLiveSessionActive &&
          state.phase == LiveChatPhase.LISTENING &&
          state.liveTranscript.isNotBlank()
      val endpointStatus =
        silenceEndpointDetector.status(
          hasPendingTranscript = hasPendingTranscript,
          isFinalizingAsr = isStoppingAsr,
          nowMs = nowMs,
        )
      if (uiState.value.silenceEndpointStatus != endpointStatus) {
        updateUiState { it.copy(silenceEndpointStatus = endpointStatus) }
      }
      val remaining = silenceEndpointDetector.remainingDelayMs(nowMs)
      if (remaining <= 0L) break
      delay(minOf(remaining, SILENCE_AMPLITUDE_POLL_INTERVAL_MS))
    }
    val state = uiState.value
    if (
      state.isLiveSessionActive &&
        state.phase == LiveChatPhase.LISTENING &&
        state.liveTranscript.isNotBlank() &&
        !isStoppingAsr
    ) {
      submitCurrentSpokenUtterance()
    }
  }
}

internal fun LiveChatViewModel.scheduleNextRecognitionSegmentIfNeeded(epoch: Long) {
  val service =
    activeAsrService ?: selectedAsrEngineType?.let { asrServiceProvider.serviceOrNull(it) } ?: return
  asrRecordingJob = viewModelScope.launch {
    yield()
    if (
      asrSessionEpoch.get() != epoch ||
        isStoppingAsr ||
        !uiState.value.isRecordingAsr ||
        !uiState.value.isLiveSessionActive ||
        service.status.value is AsrServiceStatus.Recognizing
    ) {
      return@launch
    }
    try {
      startRecognitionSegment(epoch = epoch, segmentBase = confirmedAsrTranscript)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Failed to restart Live Chat ASR segment", e)
    }
  }
}

internal fun LiveChatViewModel.stopAsrForTurnSubmission(
  onFinalTranscript: (String, ByteArray?) -> Unit
) {
  if (!isAsrRecordingOrPending) {
    LiveChatEchoCancellationBridge.setProcessedPcm16Listener(null)
    val fallback =
      LiveChatBargeInEvaluator.stripIgnoredPrefix(
          uiState.value.liveTranscript,
          ignoredEchoPrefix,
        )
        .trim()
    val audio = voiceClipRecorder.consumeUtterance()
    onFinalTranscript(fallback, audio)
    return
  }
  silenceSubmitJob?.cancel()
  silenceSubmitJob = null
  isStoppingAsr = true
  val fallbackTranscript = uiState.value.liveTranscript.trim()
  val prefixSnapshot = ignoredEchoPrefix
  val finalizingStatus =
    silenceEndpointDetector.status(
      hasPendingTranscript = fallbackTranscript.isNotBlank(),
      isFinalizingAsr = true,
      nowMs = SystemClock.elapsedRealtime(),
    )
  updateUiState { it.copy(silenceEndpointStatus = finalizingStatus) }
  viewModelScope.launch {
    try {
      activeAsrService?.stopRecording() ?: asrServiceProvider.stopAll()
      withTimeoutOrNull(ASR_FINALIZE_TIMEOUT_MS) { asrRecordingJob?.join() }
    } catch (e: Exception) {
      if (e is CancellationException) throw e
      Log.w(TAG, "Error stopping Live Chat ASR for turn submission", e)
    }
    LiveChatEchoCancellationBridge.setProcessedPcm16Listener(null)
    val spokenAudio = voiceClipRecorder.consumeUtterance()
    asrSessionEpoch.incrementAndGet()
    asrRecordingJob?.cancel()
    asrRecordingJob = null
    asrAmplitudeJob?.cancel()
    asrAmplitudeJob = null
    val rawFinal =
      latestRawAsrTranscript.ifBlank { confirmedAsrTranscript }.ifBlank { fallbackTranscript }.trim()
    val cleanFinal =
      LiveChatBargeInEvaluator.stripIgnoredPrefix(rawFinal, prefixSnapshot)
        .trim()
        .ifBlank { fallbackTranscript }
    confirmedAsrTranscript = ""
    latestRawAsrTranscript = ""
    ignoredEchoPrefix = ""
    lastSubmittedAsrDetectedLanguageCode =
      LiveChatLanguageFormatter.normalizeLanguageCode(
        activeAsrService?.currentTranscriptSnapshot?.value?.detectedLanguageCode
      ) ?: latestDetectedAsrLanguageCode
    latestDetectedAsrLanguageCode = null
    silenceEndpointDetector.reset()
    updateUiState {
      it.copy(
        isRecordingAsr = false,
        liveTranscript = "",
        silenceEndpointStatus = SilenceEndpointStatus(),
        audioLevel = 0f,
      )
    }
    onFinalTranscript(cleanFinal, spokenAudio)
  }
}

internal fun LiveChatViewModel.cancelAsrListening() {
  silenceSubmitJob?.cancel()
  silenceSubmitJob = null
  isStoppingAsr = true
  LiveChatEchoCancellationBridge.setProcessedPcm16Listener(null)
  voiceClipRecorder.reset()
  asrSessionEpoch.incrementAndGet()
  asrRecordingJob?.cancel()
  asrRecordingJob = null
  asrAmplitudeJob?.cancel()
  asrAmplitudeJob = null
  confirmedAsrTranscript = ""
  latestRawAsrTranscript = ""
  ignoredEchoPrefix = ""
  latestDetectedAsrLanguageCode = null
  silenceEndpointDetector.reset()
  updateUiState {
    it.copy(
      isRecordingAsr = false,
      liveTranscript = "",
      silenceEndpointStatus = SilenceEndpointStatus(),
      audioLevel = 0f,
    )
  }
  viewModelScope.launch {
    try {
      activeAsrService?.cancelRecording() ?: asrServiceProvider.cancelAll()
    } catch (e: Exception) {
      if (e is CancellationException) throw e
      Log.w(TAG, "Error cancelling Live Chat ASR", e)
    }
  }
}

/**
 * Resets the ASR segment cleanly after TTS finishes when residual echo had accumulated in the
 * recognizer buffer, so the user starts the next turn with an empty transcript.
 */
internal fun LiveChatViewModel.resetAsrSegmentAfterEchoIfIdle() {
  if (!uiState.value.isLiveSessionActive || uiState.value.phase != LiveChatPhase.LISTENING) return
  if (uiState.value.liveTranscript.isNotBlank()) return
  if (
    ignoredEchoPrefix.isBlank() &&
      confirmedAsrTranscript.isBlank() &&
      latestRawAsrTranscript.isBlank()
  ) {
    return
  }
  val epoch = asrSessionEpoch.incrementAndGet()
  isStoppingAsr = true
  LiveChatEchoCancellationBridge.setProcessedPcm16Listener(null)
  voiceClipRecorder.reset()
  asrRecordingJob?.cancel()
  asrRecordingJob = null
  asrAmplitudeJob?.cancel()
  asrAmplitudeJob = null
  confirmedAsrTranscript = ""
  latestRawAsrTranscript = ""
  ignoredEchoPrefix = ""
  latestDetectedAsrLanguageCode = null
  updateUiState { it.copy(isRecordingAsr = false, audioLevel = 0f) }
  viewModelScope.launch {
    try {
      activeAsrService?.cancelRecording() ?: asrServiceProvider.cancelAll()
    } catch (e: Exception) {
      if (e is CancellationException) throw e
    }
    if (asrSessionEpoch.get() == epoch && uiState.value.isLiveSessionActive) {
      startContinuousAsrListening(clearTranscript = true)
    }
  }
}

private fun joinTranscript(base: String, addition: String): String {
  val trimmedBase = base.trim()
  val trimmedAddition = addition.trim()
  return when {
    trimmedBase.isEmpty() -> trimmedAddition
    trimmedAddition.isEmpty() -> trimmedBase
    trimmedAddition.startsWith(trimmedBase) -> trimmedAddition
    else -> "$trimmedBase $trimmedAddition"
  }
}
