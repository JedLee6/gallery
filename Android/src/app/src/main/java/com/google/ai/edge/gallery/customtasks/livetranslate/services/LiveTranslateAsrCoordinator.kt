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

package com.google.ai.edge.gallery.customtasks.livetranslate.services

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatAsrEvaluation
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatBargeInEvaluator
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.livetranslate.models.DispatchedStripResult
import com.google.ai.edge.gallery.customtasks.livetranslate.models.ExtractedLiveClause
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveClauseCommitTrigger
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateMode
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslatePhase
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSentenceStreamer
import com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels.LiveTranslateViewModel
import com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels.TAG
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.asrRecordingErrorCause
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toLocale
import com.google.ai.edge.gallery.data.SpeechEngineErrorCause
import com.google.ai.edge.gallery.data.supplementary.SpeechModality
import com.google.ai.edge.gallery.data.supplementary.toSpeechEngineErrorCause
import com.google.ai.edge.gallery.proto.Language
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

private const val ASR_FINALIZE_TIMEOUT_MS = 3_000L
private const val SILENCE_AMPLITUDE_POLL_INTERVAL_MS = 50L

internal fun LiveTranslateViewModel.prepareAsrEngine() {
  updateUiState {
    it.copy(
      asrReadiness = SpeechEngineReadiness.WARMING,
      asrErrorCause = null,
      isSpeechEngineErrorDismissed = false,
      isSingleLocaleAsr = isSingleLocaleAsrEngine(),
    )
  }
  val previousJob = prepareAsrJob
  prepareAsrJob = viewModelScope.launch {
    previousJob?.cancelAndJoin()
    val (service, errorCause) = prepareSelectedAsrEngine()
    if (service != null) {
      activeAsrService = service
      updateUiState {
        it.copy(
          asrReadiness = SpeechEngineReadiness.READY,
          asrErrorCause = null,
          isSingleLocaleAsr = isSingleLocaleAsrEngine(),
        )
      }
      onSubsystemReadinessChanged()
    } else {
      reportAsrEngineFailure(errorCause ?: SpeechEngineErrorCause.OTHER)
    }
  }
}

internal data class LiveTranslateAsrLanguageConfig(
  val languageCode: String,
  val candidateLanguageCodes: List<String>,
  val availabilityCheckLanguageTag: String,
)

internal fun resolveLiveTranslateAsrLanguageConfig(
  controlMode: AsrLanguageControlMode,
  isSingleLocaleEngine: Boolean,
  mode: LiveTranslateMode,
  theirLanguage: Language,
  yourLanguage: Language,
  activeListeningLanguage: Language,
): LiveTranslateAsrLanguageConfig {
  val theirTag = theirLanguage.toLocale().toLanguageTag().ifBlank { AsrDefaults.LANGUAGE_CODE }
  val yourTag = yourLanguage.toLocale().toLanguageTag().ifBlank { AsrDefaults.LANGUAGE_CODE }
  val activeTag =
    activeListeningLanguage.toLocale().toLanguageTag().ifBlank { AsrDefaults.LANGUAGE_CODE }
  return when {
    !isSingleLocaleEngine && mode.isTwoWay && controlMode != AsrLanguageControlMode.FORCED_SINGLE ->
      LiveTranslateAsrLanguageConfig(
        languageCode = AsrDefaults.AUTO_DETECT_LANGUAGE_CODE,
        candidateLanguageCodes = listOf(theirTag, yourTag).distinct(),
        availabilityCheckLanguageTag = theirTag,
      )
    !isSingleLocaleEngine && !mode.isTwoWay && controlMode == AsrLanguageControlMode.AUTO_DETECT_ONLY ->
      LiveTranslateAsrLanguageConfig(
        languageCode = AsrDefaults.AUTO_DETECT_LANGUAGE_CODE,
        candidateLanguageCodes = listOf(theirTag),
        availabilityCheckLanguageTag = theirTag,
      )
    else ->
      LiveTranslateAsrLanguageConfig(
        languageCode = activeTag,
        candidateLanguageCodes = emptyList(),
        availabilityCheckLanguageTag = activeTag,
      )
  }
}

internal fun LiveTranslateViewModel.isSingleLocaleAsrEngine(): Boolean {
  val engineType = selectedAsrEngineType ?: return true
  if (engineType != AsrEngineType.SPEECH_PROCESSOR) return true
  val modelId = selectedAsrModelID.value
  val model = speechSelectionUseCase.asrModelFor(engineType, modelId)
  val controlMode = AsrModelRegistry.languageControlMode(modelId, model)
  if (controlMode == AsrLanguageControlMode.FORCED_SINGLE) return true
  val langs = model?.let { AsrModelRegistry.supportedLanguages(it) }.orEmpty()
  return langs.size == 1 && !AsrDefaults.isAutoDetectLanguageCode(langs.first())
}

private suspend fun LiveTranslateViewModel.prepareSelectedAsrEngine():
  Pair<AsrService?, SpeechEngineErrorCause?> {
  val modelId = selectedAsrModelID.value
  val engineType = selectedAsrEngineType
  val service = engineType?.let { asrServiceProvider.serviceOrNull(it) }
  if (engineType == null || service == null) {
    Log.w(TAG, "No ASR engine for selected model '$modelId'")
    return null to SpeechEngineErrorCause.NOT_SUPPORTED
  }
  return try {
    val state = uiState.value
    val model = speechSelectionUseCase.asrModelFor(engineType, modelId)
    val controlMode = AsrModelRegistry.languageControlMode(modelId, model)
    val langConfig =
      resolveLiveTranslateAsrLanguageConfig(
        controlMode = controlMode,
        isSingleLocaleEngine = isSingleLocaleAsrEngine(),
        mode = state.mode,
        theirLanguage = state.theirLanguage,
        yourLanguage = state.yourLanguage,
        activeListeningLanguage = state.activeListeningLanguage,
      )
    val cause =
      selectedAsrEngineErrorCause(engineType, service, langConfig.availabilityCheckLanguageTag)
    if (cause != null) {
      return null to cause
    }
    val settings =
      AsrSessionSettings(
        modelId = modelId,
        languageCode = langConfig.languageCode,
        showInterimResults = true,
        candidateLanguageCodes = langConfig.candidateLanguageCodes,
      )
    runCatching {
      Log.i(
        TAG,
        "[LT-LID][AsrCoord] prepareASR model=$modelId controlMode=$controlMode mode=${state.mode} pair=${state.theirLanguage}<->${state.yourLanguage} -> asrLang=${langConfig.languageCode} candidates=${langConfig.candidateLanguageCodes}",
      )
    }
    val prepared =
      asrServiceProvider.prepareServiceOrNull(engineType, settings.preparationConfig())
        ?: return null to SpeechEngineErrorCause.NOT_SUPPORTED
    prepared to null
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Log.w(TAG, "Live Translate ASR preparation failed", e)
    null to SpeechEngineErrorCause.OTHER
  }
}

private suspend fun LiveTranslateViewModel.selectedAsrEngineErrorCause(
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

internal fun LiveTranslateViewModel.reportAsrEngineFailure(cause: SpeechEngineErrorCause) {
  Log.w(TAG, "Live Translate ASR failed: $cause")
  updateUiState {
    it.copy(
      asrReadiness = SpeechEngineReadiness.ERROR,
      asrErrorCause = cause,
      isSpeechEngineErrorDismissed = false,
    )
  }
  pauseForSpeechEngineFailure()
}

internal val LiveTranslateViewModel.isAsrRecordingOrPending: Boolean
  get() = uiState.value.isRecordingAsr || asrRecordingJob?.isActive == true

internal fun LiveTranslateViewModel.startContinuousAsrListening(clearTranscript: Boolean = true) {
  if (!uiState.value.isSessionListening) return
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
    latestFullTranscriptForPacing = ""
    latestConfirmedTranscriptForPacing = ""
    latestInterimTranscriptForPacing = ""
    dispatchedUtteranceWordCount = 0
    dispatchedUtterancePrefix = ""
    clausePacingTracker.reset()
    synchronized(progressiveClauseLock) { progressiveClauseBuffer.reset() }
    latestDetectedAsrLanguageCode = null
    latestDetectedAsrLanguageConfidence = 0f
    lastLiveTextLidSample = ""
    liveTextLidCache = emptyMap()
    dispatchedSentenceCountInSegment = 0
    lastDispatchedAsrLanguageState = null
    liveTextLidJob?.cancel()
    liveTextLidJob = null
    voiceClipRecorder.reset()
    silenceEndpointDetector.reset()
    silenceSubmitJob?.cancel()
    silenceSubmitJob = null
    updateUiState {
      it.copy(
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

  asrRecordingJob?.cancel()
  asrAmplitudeJob?.cancel()
  asrRecordingJob = viewModelScope.launch {
    try {
      prepareAsrJob?.join()
      if (
        asrSessionEpoch.get() != epoch ||
          isStoppingAsr ||
          !uiState.value.isSessionListening
      ) {
        return@launch
      }
      val (service, errorCause) = prepareSelectedAsrEngine()
      if (service == null) {
        reportAsrEngineFailure(errorCause ?: SpeechEngineErrorCause.OTHER)
        return@launch
      }
      activeAsrService = service
      if (
        asrSessionEpoch.get() != epoch ||
          isStoppingAsr ||
          !uiState.value.isSessionListening
      ) {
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
          isSingleLocaleAsr = isSingleLocaleAsrEngine(),
        )
      }

      asrAmplitudeJob = viewModelScope.launch {
        service.currentAmplitude.collect { level ->
          if (asrSessionEpoch.get() == epoch && uiState.value.isRecordingAsr) {
            updateUiState { it.copy(audioLevel = level) }
            val state = uiState.value
            val nowMs = SystemClock.elapsedRealtime()
            val hasPendingTranscript =
              state.phase == LiveTranslatePhase.LISTENING && state.liveTranscript.isNotBlank()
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
      Log.e(TAG, "Failed to start Live Translate ASR listening", e)
      updateUiState { it.copy(isRecordingAsr = false, audioLevel = 0f) }
    }
  }
}

private suspend fun LiveTranslateViewModel.startRecognitionSegment(
  epoch: Long,
  segmentBase: String,
) {
  if (
    asrSessionEpoch.get() != epoch ||
      !uiState.value.isRecordingAsr ||
      isStoppingAsr ||
      !uiState.value.isSessionListening
  ) {
    return
  }
  val service =
    activeAsrService ?: selectedAsrEngineType?.let { asrServiceProvider.serviceOrNull(it) } ?: return
  var latestSegmentText = ""
  var segmentFailed = false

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
        Log.w(TAG, "Live Translate ASR segment error: $error")
        val engineType = selectedAsrEngineType
        val installsLanguagePacks =
          engineType?.let { AsrModelRegistry.metadataFor(it).installsLanguagePacks } == true
        val engineCause =
          asrRecordingErrorCause(error = error, installsLanguagePacks = installsLanguagePacks)
        if (engineCause != null) {
          reportAsrEngineFailure(engineCause)
        } else if (!isStoppingAsr && uiState.value.isSessionListening) {
          delay(250L)
          scheduleNextRecognitionSegmentIfNeeded(epoch)
        }
      }
    }
    .collect { segmentText ->
      if (asrSessionEpoch.get() != epoch || !uiState.value.isRecordingAsr) return@collect
      latestSegmentText = segmentText
      val cumulative = joinTranscript(segmentBase, segmentText)
      val snapshot = service.currentTranscriptSnapshot.value
      val rawConfirmed = joinTranscript(segmentBase, snapshot.finalText)
      val rawInterim = snapshot.interimText.trim()
      latestRawAsrTranscript = cumulative
      handleAsrTranscriptUpdate(
        rawCumulativeText = cumulative,
        rawConfirmedText = rawConfirmed,
        rawInterimText = rawInterim,
        detectedLanguageCode = snapshot.detectedLanguageCode,
        languageConfidence = snapshot.languageConfidence,
      )
    }

  if (!segmentFailed && asrSessionEpoch.get() == epoch && uiState.value.isRecordingAsr) {
    if (latestSegmentText.isNotBlank()) {
      confirmedAsrTranscript = joinTranscript(segmentBase, latestSegmentText)
    }
    if (!isStoppingAsr && uiState.value.isSessionListening) {
      scheduleNextRecognitionSegmentIfNeeded(epoch)
    }
  }
}

private suspend fun LiveTranslateViewModel.handleAsrTranscriptUpdate(
  rawCumulativeText: String,
  rawConfirmedText: String,
  rawInterimText: String,
  detectedLanguageCode: String?,
  languageConfidence: Float,
) {
  latestDetectedAsrLanguageCode = detectedLanguageCode
  latestDetectedAsrLanguageConfidence = languageConfidence
  val isSpeakingOrTail = isTtsSpeakingOrInEchoTail()
  val recentTts = getRecentSpokenTtsText().trim()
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
    }
    is LiveChatAsrEvaluation.BargeIn -> {
      val (confirmed, interim) =
        splitConfirmedAndInterim(
          cleanUserText = evaluation.userText,
          rawConfirmedText = rawConfirmedText,
          rawInterimText = rawInterimText,
          ignoredPrefix = ignoredEchoPrefix,
        )
      val state = uiState.value
      val isMidUtteranceLiveTranslation =
        state.isRecordingAsr &&
          ttsGroupTracker.hasTurns(currentActiveUtteranceGroupId) &&
          !state.isSpeakingTts
      val isBusy =
        !isMidUtteranceLiveTranslation &&
          (state.phase == LiveTranslatePhase.SPEAKING ||
            state.phase == LiveTranslatePhase.TRANSLATING ||
            state.isRunningInference ||
            state.isSpeakingTts)
      if (isBusy) {
        onUserBargeInDetected(
          newlySpokenText = evaluation.userText,
          confirmedText = confirmed,
          interimText = interim,
          detectedLanguageCode = detectedLanguageCode,
          languageConfidence = languageConfidence,
        )
      } else {
        applyNewUserTranscript(
          userText = evaluation.userText,
          confirmedText = confirmed,
          interimText = interim,
          detectedLanguageCode = detectedLanguageCode,
          languageConfidence = languageConfidence,
        )
      }
    }
    is LiveChatAsrEvaluation.UserSpeech -> {
      val (confirmed, interim) =
        splitConfirmedAndInterim(
          cleanUserText = evaluation.userText,
          rawConfirmedText = rawConfirmedText,
          rawInterimText = rawInterimText,
          ignoredPrefix = ignoredEchoPrefix,
        )
      applyNewUserTranscript(
        userText = evaluation.userText,
        confirmedText = confirmed,
        interimText = interim,
        detectedLanguageCode = detectedLanguageCode,
        languageConfidence = languageConfidence,
      )
    }
  }
}

internal fun splitConfirmedAndInterim(
  cleanUserText: String,
  rawConfirmedText: String,
  rawInterimText: String,
  ignoredPrefix: String,
): Pair<String, String> {
  val trimmedUser = cleanUserText.trim()
  if (trimmedUser.isEmpty()) return "" to ""
  val strippedConfirmed =
    LiveChatBargeInEvaluator.stripIgnoredPrefix(rawConfirmedText.trim(), ignoredPrefix).trim()
  val trimmedInterim = rawInterimText.trim()
  return when {
    strippedConfirmed.isNotEmpty() && trimmedInterim.isNotEmpty() ->
      strippedConfirmed to trimmedInterim
    strippedConfirmed.isNotEmpty() ->
      if (trimmedUser.startsWith(strippedConfirmed)) {
        val remainder = trimmedUser.removePrefix(strippedConfirmed).trim()
        strippedConfirmed to remainder
      } else {
        trimmedUser to ""
      }
    trimmedInterim.isNotEmpty() -> "" to trimmedUser
    else -> "" to trimmedUser
  }
}

private suspend fun LiveTranslateViewModel.applyNewUserTranscript(
  userText: String,
  confirmedText: String,
  interimText: String,
  detectedLanguageCode: String?,
  languageConfidence: Float,
) {
  val nowMs = SystemClock.elapsedRealtime()
  latestFullTranscriptForPacing = userText
  latestConfirmedTranscriptForPacing = confirmedText
  latestInterimTranscriptForPacing = interimText

  var stripped =
    LiveTranslateSentenceStreamer.stripDispatchedPrefix(
      fullText = userText,
      confirmedText = confirmedText,
      interimText = interimText,
      dispatchedPrefixText = dispatchedUtterancePrefix,
      dispatchedWordCount = dispatchedUtteranceWordCount,
    )

  var dispatchedAnySentence = false
  if (uiState.value.isTranslationEnabled && latestKnownModel != null) {
    val priorOpenSource =
      synchronized(progressiveClauseLock) { progressiveClauseBuffer.currentOpenSourceText }
    val readyClauses =
      LiveTranslateSentenceStreamer.extractCompletedClauses(
        remainingConfirmedText = stripped.remainingConfirmedText,
        remainingFullText = stripped.remainingFullText,
        priorOpenClauseText = priorOpenSource,
      )
    if (readyClauses.isNotEmpty()) {
      dispatchedAnySentence = true
      stripped =
        dispatchStreamingClauses(
          clauses = readyClauses,
          userText = userText,
          confirmedText = confirmedText,
          interimText = interimText,
          detectedLanguageCode = detectedLanguageCode,
          languageConfidence = languageConfidence,
          nowMs = nowMs,
          triggerLabel = "punct/cap",
        )
    }
    clausePacingTracker.onPendingTranscriptChanged(
      remainingFullText = stripped.remainingFullText,
      nowMs = nowMs,
    )
  }

  val remainingUserText = stripped.remainingFullText
  if (remainingUserText.isBlank()) {
    liveTextLidJob?.cancel()
    liveTextLidJob = null
    lastLiveTextLidSample = ""
    liveTextLidCache = emptyMap()
  }
  val carriedOverForLive = isCarriedOverAsrLanguage(detectedLanguageCode, languageConfidence)
  val liveAsrConfidence =
    if (carriedOverForLive) {
      languageConfidence.coerceAtMost(
        LiveTranslateLanguageHelper.ACOUSTIC_HIGH_CONFIDENCE_THRESHOLD - 0.10f
      )
    } else {
      languageConfidence
    }

  // Keep the 1.25s silence endpoint timer alive even when completed sentences consumed the full
  // current emission, so multi-sentence utterances still wait 1.25s before closing and arming TTS.
  val transcriptChanged =
    when {
      remainingUserText.isNotBlank() ->
        silenceEndpointDetector.onUserTranscriptUpdated(remainingUserText, nowMs)
      dispatchedAnySentence ->
        silenceEndpointDetector.onUserTranscriptUpdated(userText, nowMs)
      else -> false
    }
  if (transcriptChanged && (remainingUserText.isNotBlank() || dispatchedAnySentence)) {
    voiceClipRecorder.markSpeechActivity()
  }
  val hasLiveRemainingOrStreaming =
    remainingUserText.isNotBlank() ||
      ttsGroupTracker.hasTurns(currentActiveUtteranceGroupId)
  val endpointStatus =
    silenceEndpointDetector.status(
      hasPendingTranscript = remainingUserText.isNotBlank(),
      isFinalizingAsr = isStoppingAsr,
      nowMs = nowMs,
    )
  updateUiState {
    it.copy(
      phase =
        if (it.phase == LiveTranslatePhase.SPEAKING) {
          it.phase
        } else {
          LiveTranslatePhase.LISTENING
        },
      liveTranscript = remainingUserText,
      liveConfirmedTranscript = stripped.remainingConfirmedText,
      liveInterimTranscript = stripped.remainingInterimText,
      liveDetectedAsrLanguageCode = detectedLanguageCode,
      liveDetectedAsrLanguageConfidence = liveAsrConfidence,
      liveDetectedTextLanguageConfidences =
        if (remainingUserText.isBlank()) emptyMap() else it.liveDetectedTextLanguageConfidences,
      silenceEndpointStatus = endpointStatus,
    )
  }
  if (remainingUserText.isNotBlank()) {
    scheduleLiveTextLanguageIdRefresh(
      utterance = remainingUserText,
      asrLanguageCode = detectedLanguageCode,
      asrConfidence = liveAsrConfidence,
    )
  }
  if ((transcriptChanged || silenceSubmitJob?.isActive != true) && hasLiveRemainingOrStreaming) {
    scheduleSilenceAutoSubmit()
  }
}

internal fun LiveTranslateViewModel.scheduleLiveTextLanguageIdRefresh(
  utterance: String,
  asrLanguageCode: String?,
  asrConfidence: Float,
) {
  val state = uiState.value
  if (state.isSingleLocaleAsr || !state.mode.isTwoWay) return
  if (
    LiveTranslateLanguageHelper.hasHighConfidenceAcousticDirection(
      theirLanguage = state.theirLanguage,
      yourLanguage = state.yourLanguage,
      mode = state.mode,
      singleLocaleActiveSide = null,
      asrDetectedLanguageCode = asrLanguageCode,
      asrDetectedConfidence = asrConfidence,
    )
  ) {
    return
  }
  val sample = utterance.trim().take(260)
  if (sample.length < 3 || sample == lastLiveTextLidSample) return
  lastLiveTextLidSample = sample
  val epoch = asrSessionEpoch.get()
  liveTextLidJob?.cancel()
  liveTextLidJob =
    viewModelScope.launch {
      val scores = identifyPossibleLanguageScores(sample)
      if (asrSessionEpoch.get() == epoch && uiState.value.liveTranscript.trim().take(260) == sample) {
        liveTextLidCache = scores
        runCatching {
          Log.i(
            TAG,
            "[LT-LID][AsrCoord] mlKitLiveTextLID sample=\"${sample.take(60)}\" asrLang=$asrLanguageCode asrConf=${String.format(java.util.Locale.US, "%.3f", asrConfidence)} -> mlKitScores=$scores",
          )
        }
        updateUiState { it.copy(liveDetectedTextLanguageConfidences = scores) }
      }
    }
}

internal fun LiveTranslateViewModel.scheduleSilenceAutoSubmit() {
  silenceSubmitJob?.cancel()
  silenceSubmitJob =
    viewModelScope.launch {
      while (true) {
        val nowMs = SystemClock.elapsedRealtime()
        val state = uiState.value
        val hasBatchWaiting = ttsGroupTracker.hasTurns(currentActiveUtteranceGroupId)
        val hasPendingWork = state.liveTranscript.isNotBlank() || hasBatchWaiting
        if (
          state.isSessionListening &&
            state.isRecordingAsr &&
            state.phase == LiveTranslatePhase.LISTENING &&
            hasPendingWork &&
            !isStoppingAsr
        ) {
          activeAsrService?.currentAmplitude?.value?.let { level ->
            silenceEndpointDetector.onAudioAmplitude(
              level = level,
              hasPendingTranscript = hasPendingWork,
              nowMs = nowMs,
            )
          }

          val rawFull = latestFullTranscriptForPacing.ifBlank { state.liveTranscript }
          if (
            state.liveTranscript.isNotBlank() &&
              state.isTranslationEnabled &&
              latestKnownModel != null &&
              rawFull.isNotBlank()
          ) {
            val rawConfirmed =
              if (latestFullTranscriptForPacing.isNotBlank()) latestConfirmedTranscriptForPacing
              else state.liveConfirmedTranscript
            val rawInterim =
              if (latestFullTranscriptForPacing.isNotBlank()) latestInterimTranscriptForPacing
              else state.liveInterimTranscript
            val currentStrip =
              LiveTranslateSentenceStreamer.stripDispatchedPrefix(
                fullText = rawFull,
                confirmedText = rawConfirmed,
                interimText = rawInterim,
                dispatchedPrefixText = dispatchedUtterancePrefix,
                dispatchedWordCount = dispatchedUtteranceWordCount,
              )
            val quietDurationMs = silenceEndpointDetector.quietDurationMs(nowMs)
            val priorOpenSource =
              synchronized(progressiveClauseLock) { progressiveClauseBuffer.currentOpenSourceText }
            val forcedCommit =
              clausePacingTracker.evaluateForcedClauses(
                remainingConfirmedText = currentStrip.remainingConfirmedText,
                remainingFullText = currentStrip.remainingFullText,
                quietDurationMs = quietDurationMs,
                lastSpeechActivityMs = nowMs - quietDurationMs,
                isFinalizingAsr = isStoppingAsr,
                nowMs = nowMs,
                priorOpenClauseText = priorOpenSource,
              )
            if (forcedCommit != null) {
              val (trigger, forcedClauses) = forcedCommit
              val triggerLabel =
                if (trigger == LiveClauseCommitTrigger.TIMEOUT_2S) "timeout_2s" else "pause"
              val updatedStrip =
                dispatchStreamingClauses(
                  clauses = forcedClauses,
                  userText = rawFull,
                  confirmedText = rawConfirmed,
                  interimText = rawInterim,
                  detectedLanguageCode = latestDetectedAsrLanguageCode,
                  languageConfidence = latestDetectedAsrLanguageConfidence,
                  nowMs = nowMs,
                  triggerLabel = triggerLabel,
                )
              val updatedRemaining = updatedStrip.remainingFullText
              if (updatedRemaining.isBlank()) {
                liveTextLidJob?.cancel()
                liveTextLidJob = null
                lastLiveTextLidSample = ""
                liveTextLidCache = emptyMap()
              }
              updateUiState {
                it.copy(
                  liveTranscript = updatedRemaining,
                  liveConfirmedTranscript = updatedStrip.remainingConfirmedText,
                  liveInterimTranscript = updatedStrip.remainingInterimText,
                  liveDetectedTextLanguageConfidences =
                    if (updatedRemaining.isBlank()) emptyMap()
                    else it.liveDetectedTextLanguageConfidences,
                )
              }
            }
          }
        }
        val currentState = uiState.value
        val hasPendingTranscript =
          currentState.isSessionListening &&
            currentState.phase == LiveTranslatePhase.LISTENING &&
            currentState.liveTranscript.isNotBlank()
        val endpointStatus =
          silenceEndpointDetector.status(
            hasPendingTranscript = hasPendingTranscript,
            isFinalizingAsr = isStoppingAsr,
            nowMs = nowMs,
          )
        if (uiState.value.silenceEndpointStatus != endpointStatus) {
          updateUiState { it.copy(silenceEndpointStatus = endpointStatus) }
        }
        val remainingMs = silenceEndpointDetector.remainingDelayMs(nowMs)
        if (remainingMs <= 0L) break
        val clauseWakeMs =
          if (hasPendingTranscript && currentState.isTranslationEnabled && latestKnownModel != null) {
            clausePacingTracker.nextWakeDelayMs(nowMs).let {
              if (it <= 0L) SILENCE_AMPLITUDE_POLL_INTERVAL_MS else it
            }
          } else {
            SILENCE_AMPLITUDE_POLL_INTERVAL_MS
          }
        delay(minOf(remainingMs, clauseWakeMs, SILENCE_AMPLITUDE_POLL_INTERVAL_MS))
      }
      val state = uiState.value
      val hasBatchWaiting = ttsGroupTracker.hasTurns(currentActiveUtteranceGroupId)
      if (
        state.isSessionListening &&
          state.isRecordingAsr &&
          (state.liveTranscript.isNotBlank() || hasBatchWaiting) &&
          !isStoppingAsr
      ) {
        submitCurrentSpokenUtterance()
      }
    }
}

internal fun LiveTranslateViewModel.stopAsrForTurnSubmission(
  onFinalized: suspend (String, ByteArray?, String?, Float, Boolean) -> Unit
) {
  if (isStoppingAsr) return
  isStoppingAsr = true
  val epoch = asrSessionEpoch.incrementAndGet()
  liveTextLidJob?.cancel()
  liveTextLidJob = null
  silenceSubmitJob?.cancel()
  silenceSubmitJob = null
  val service = activeAsrService
  val jobToCancel = asrRecordingJob
  asrAmplitudeJob?.cancel()
  asrAmplitudeJob = null
  val fallbackTranscript = computeCleanPendingTranscript()
  val finalizingStatus =
    silenceEndpointDetector.status(
      hasPendingTranscript = fallbackTranscript.isNotBlank(),
      isFinalizingAsr = true,
      nowMs = SystemClock.elapsedRealtime(),
    )
  updateUiState {
    it.copy(
      isRecordingAsr = false,
      audioLevel = 0f,
      isEchoCancellationActive = false,
      silenceEndpointStatus = finalizingStatus,
    )
  }

  viewModelScope.launch {
    try {
      withTimeoutOrNull(ASR_FINALIZE_TIMEOUT_MS) { service?.stopRecording() }
      jobToCancel?.cancel()
      withTimeoutOrNull(300L) { jobToCancel?.join() }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Error stopping Live Translate ASR for turn submission", e)
    } finally {
      LiveChatEchoCancellationBridge.setProcessedPcm16Listener(null)
      val spokenAudio = voiceClipRecorder.consumeUtterance()
      val finalizedSnapshot = service?.currentTranscriptSnapshot?.value
      val resolvedLangCode =
        finalizedSnapshot?.detectedLanguageCode ?: latestDetectedAsrLanguageCode
      val resolvedLangConf =
        if (finalizedSnapshot?.detectedLanguageCode != null) {
          finalizedSnapshot.languageConfidence
        } else {
          latestDetectedAsrLanguageConfidence
        }
      val carriedOver = isCarriedOverAsrLanguage(resolvedLangCode, resolvedLangConf)
      isStoppingAsr = false
      if (asrSessionEpoch.get() == epoch) {
        val finalClean =
          resolveFinalizedPendingTranscript(
            confirmedBase = confirmedAsrTranscript,
            latestRaw = latestRawAsrTranscript,
            snapshotFinalText = finalizedSnapshot?.finalText.orEmpty(),
            snapshotInterimText = finalizedSnapshot?.interimText.orEmpty(),
            ignoredEchoPrefix = ignoredEchoPrefix,
            fallbackLiveTranscript = fallbackTranscript,
          )
        ignoredEchoPrefix = ""
        confirmedAsrTranscript = ""
        latestRawAsrTranscript = ""
        latestDetectedAsrLanguageCode = null
        latestDetectedAsrLanguageConfidence = 0f
        dispatchedSentenceCountInSegment = 0
        lastDispatchedAsrLanguageState = null
        silenceEndpointDetector.reset()
        updateUiState {
          it.copy(
            liveTranscript = "",
            liveConfirmedTranscript = "",
            liveInterimTranscript = "",
            liveDetectedAsrLanguageCode = null,
            liveDetectedAsrLanguageConfidence = 0f,
            liveDetectedTextLanguageConfidences = emptyMap(),
            silenceEndpointStatus = SilenceEndpointStatus(),
          )
        }
        onFinalized(finalClean, spokenAudio, resolvedLangCode, resolvedLangConf, carriedOver)
      }
    }
  }
}

internal fun LiveTranslateViewModel.cancelAsrListening() {
  asrSessionEpoch.incrementAndGet()
  isStoppingAsr = false
  liveTextLidJob?.cancel()
  liveTextLidJob = null
  LiveChatEchoCancellationBridge.setProcessedPcm16Listener(null)
  voiceClipRecorder.reset()
  silenceSubmitJob?.cancel()
  silenceSubmitJob = null
  postTtsEchoResetJob?.cancel()
  postTtsEchoResetJob = null
  asrAmplitudeJob?.cancel()
  asrAmplitudeJob = null
  asrRecordingJob?.cancel()
  asrRecordingJob = null
  val service = activeAsrService
  ignoredEchoPrefix = ""
  confirmedAsrTranscript = ""
  latestRawAsrTranscript = ""
  latestFullTranscriptForPacing = ""
  latestConfirmedTranscriptForPacing = ""
  latestInterimTranscriptForPacing = ""
  dispatchedUtteranceWordCount = 0
  dispatchedUtterancePrefix = ""
  latestDetectedAsrLanguageCode = null
  latestDetectedAsrLanguageConfidence = 0f
  lastLiveTextLidSample = ""
  liveTextLidCache = emptyMap()
  dispatchedSentenceCountInSegment = 0
  lastDispatchedAsrLanguageState = null
  clausePacingTracker.reset()
  synchronized(progressiveClauseLock) { progressiveClauseBuffer.reset() }
  silenceEndpointDetector.reset()
  updateUiState {
    it.copy(
      isRecordingAsr = false,
      isEchoCancellationActive = false,
      audioLevel = 0f,
      liveTranscript = "",
      liveConfirmedTranscript = "",
      liveInterimTranscript = "",
      liveDetectedAsrLanguageCode = null,
      liveDetectedAsrLanguageConfidence = 0f,
      liveDetectedTextLanguageConfidences = emptyMap(),
      silenceEndpointStatus = SilenceEndpointStatus(),
    )
  }
  applicationScope.launch {
    try {
      service?.cancelRecording()
    } catch (e: Exception) {
      Log.w(TAG, "Error cancelling Live Translate ASR", e)
    }
  }
}

private suspend fun LiveTranslateViewModel.dispatchStreamingClauses(
  clauses: List<ExtractedLiveClause>,
  userText: String,
  confirmedText: String,
  interimText: String,
  detectedLanguageCode: String?,
  languageConfidence: Float,
  nowMs: Long,
  triggerLabel: String,
): DispatchedStripResult {
  for (clause in clauses) {
    val step =
      synchronized(progressiveClauseLock) {
        progressiveClauseBuffer.advance(clause) { java.util.UUID.randomUUID().toString() }
      }
    val sentenceAudio = if (step.shouldCloseAfterCommit) voiceClipRecorder.consumeUtterance() else null
    val carriedOver = isCarriedOverAsrLanguage(detectedLanguageCode, languageConfidence)
    runCatching {
      Log.i(
        TAG,
        "[LT-LID][AsrCoord] dispatchClause($triggerLabel,${clause.kind},expand=${step.isExpandingExisting},close=${step.shouldCloseAfterCommit}) text=\"${step.fullSourceText.take(80)}\" asrLang=$detectedLanguageCode asrConf=${String.format(java.util.Locale.US, "%.3f", languageConfidence)} carriedOver=$carriedOver",
      )
    }
    dispatchedUtteranceWordCount += LiveTranslateSentenceStreamer.countWords(clause.text)
    dispatchedUtterancePrefix =
      LiveTranslateSentenceStreamer.joinClauses(listOf(dispatchedUtterancePrefix, clause.text))
    enqueueLiveSentenceClause(
      step = step,
      spokenAudioPcm16 = sentenceAudio,
      detectedLanguageCode = detectedLanguageCode,
      detectedLanguageConfidence = languageConfidence,
      isCarriedOverAsrLanguage = carriedOver,
    )
    dispatchedSentenceCountInSegment++
    lastDispatchedAsrLanguageState = detectedLanguageCode?.let { it to languageConfidence }
  }
  val updatedStrip =
    LiveTranslateSentenceStreamer.stripDispatchedPrefix(
      fullText = userText,
      confirmedText = confirmedText,
      interimText = interimText,
      dispatchedPrefixText = dispatchedUtterancePrefix,
      dispatchedWordCount = dispatchedUtteranceWordCount,
    )
  clausePacingTracker.onImmediateClausesCommitted(
    remainingAfterCommit = updatedStrip.remainingFullText,
    nowMs = nowMs,
  )
  return updatedStrip
}

internal fun LiveTranslateViewModel.resetAsrSegmentAfterEchoIfIdle() {
  val state = uiState.value
  if (
    !state.isSessionListening ||
      !state.isRecordingAsr ||
      isStoppingAsr ||
      state.isRunningInference ||
      state.isSpeakingTts ||
      state.liveTranscript.isNotBlank() ||
      ignoredEchoPrefix.isBlank()
  ) {
    return
  }
  restartAsrCleanly()
}

internal fun LiveTranslateViewModel.restartAsrCleanly() {
  cancelAsrListening()
  if (uiState.value.isSessionListening) {
    startContinuousAsrListening(clearTranscript = true)
  }
}

private fun LiveTranslateViewModel.scheduleNextRecognitionSegmentIfNeeded(epoch: Long) {
  asrRecordingJob =
    viewModelScope.launch {
      yield()
      startRecognitionSegment(epoch = epoch, segmentBase = confirmedAsrTranscript)
    }
}

private fun LiveTranslateViewModel.computeCleanPendingTranscript(): String {
  val raw = latestRawAsrTranscript.trim().ifBlank { confirmedAsrTranscript.trim() }
  val stripped = LiveChatBargeInEvaluator.stripIgnoredPrefix(raw, ignoredEchoPrefix).trim()
  return stripped.ifBlank { uiState.value.liveTranscript.trim() }
}

internal fun resolveFinalizedPendingTranscript(
  confirmedBase: String,
  latestRaw: String,
  snapshotFinalText: String,
  snapshotInterimText: String,
  ignoredEchoPrefix: String,
  fallbackLiveTranscript: String,
): String {
  val snapshotSegment = joinTranscript(snapshotFinalText, snapshotInterimText)
  val snapshotCumulative =
    if (snapshotSegment.isNotBlank()) {
      joinTranscript(confirmedBase, snapshotSegment)
    } else {
      ""
    }
  val snapshotClean =
    LiveChatBargeInEvaluator.stripIgnoredPrefix(snapshotCumulative, ignoredEchoPrefix).trim()
  if (snapshotClean.isNotBlank()) {
    return snapshotClean
  }
  val cachedRaw = latestRaw.trim().ifBlank { confirmedBase.trim() }
  val cachedClean = LiveChatBargeInEvaluator.stripIgnoredPrefix(cachedRaw, ignoredEchoPrefix).trim()
  return cachedClean.ifBlank { fallbackLiveTranscript.trim() }
}

private fun joinTranscript(base: String, segment: String): String {
  val trimmedBase = base.trim()
  val trimmedSegment = segment.trim()
  return when {
    trimmedBase.isEmpty() -> trimmedSegment
    trimmedSegment.isEmpty() -> trimmedBase
    else -> "$trimmedBase $trimmedSegment"
  }
}
