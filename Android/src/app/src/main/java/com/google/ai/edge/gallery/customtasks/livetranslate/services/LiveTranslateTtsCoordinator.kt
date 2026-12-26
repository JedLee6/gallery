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
import com.google.ai.edge.gallery.customtasks.livechat.services.LIVE_TTS_SAMPLE_RATE_HZ
import com.google.ai.edge.gallery.customtasks.livechat.services.POST_TTS_ECHO_TAIL_MS
import com.google.ai.edge.gallery.customtasks.livechat.services.resolveSegmentLanguageAndVoice
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistoryEntry
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslatePhase
import com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels.LiveTranslateViewModel
import com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels.TAG
import com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels.persistTurnTranslatedAudioAndSave
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.resolveEngineLocaleTag
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toLocale
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.services.SegmentRetries
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.services.TtsServiceReconnects
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.services.collectDirectPlayback
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.services.isTtsServiceConnectionFailure
import com.google.ai.edge.gallery.data.SpeechEngineErrorCause
import com.google.ai.edge.gallery.data.supplementary.SpeechModality
import com.google.ai.edge.gallery.data.supplementary.toSpeechEngineErrorCause
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.services.asr.LiveChatEchoCancellationBridge
import com.google.ai.edge.gallery.services.tts.DEFAULT_TTS_LANGUAGE_CODE
import com.google.ai.edge.gallery.services.tts.TtsConfig
import com.google.ai.edge.gallery.services.tts.TtsModelIdentifier
import com.google.ai.edge.gallery.services.tts.TtsOutput
import com.google.ai.edge.gallery.services.tts.TtsQueueMode
import com.google.ai.edge.gallery.services.tts.TtsService
import com.google.ai.edge.gallery.services.tts.TtsServiceError
import com.google.ai.edge.gallery.services.tts.TtsServiceStatus
import com.google.ai.edge.gallery.services.tts.TtsSettingsRepository
import com.google.ai.edge.gallery.services.tts.TtsTextNormalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val DIRECT_PLAYBACK_MIN_TIMEOUT_MS = 15_000L
private const val DIRECT_PLAYBACK_PER_CHAR_MS = 180L
private const val MAX_RECENT_TTS_CHARS = 700

internal data class LiveTranslateTtsSegment(
  val text: String,
  val languageCode: String? = null,
  val turnId: String? = null,
)

internal fun LiveTranslateViewModel.prepareTtsEngine(keepReadyState: Boolean = false) {
  if (!keepReadyState || uiState.value.ttsReadiness != SpeechEngineReadiness.READY) {
    updateUiState {
      it.copy(
        ttsReadiness = SpeechEngineReadiness.WARMING,
        ttsErrorCause = null,
        isSpeechEngineErrorDismissed = false,
      )
    }
  }
  val previousJob = prepareTtsJob
  prepareTtsJob = viewModelScope.launch {
    previousJob?.cancelAndJoin()
    preparedTtsKeys.clear()
    val modelId = selectedTtsModelID.value
    try {
      reconnectTtsEngineIfServiceConnectionLost()
      val errorCause = prepareSelectedTtsEngine()
      if (errorCause == null) {
        updateUiState { it.copy(ttsReadiness = SpeechEngineReadiness.READY, ttsErrorCause = null) }
        onSubsystemReadinessChanged()
      } else {
        reportTtsEngineFailure(errorCause)
      }
    } catch (e: CancellationException) {
      ensureActive()
      Log.w(TAG, "Preparing Live Translate TTS engine '$modelId' cancelled", e)
    }
  }
}

internal fun LiveTranslateViewModel.prepareTtsEngineIfEvicted() {
  val ttsModelId = selectedTtsModelID.value
  if (
    uiState.value.ttsReadiness == SpeechEngineReadiness.ERROR &&
      ttsServiceConnectionLostModelId.get() == ttsModelId
  ) {
    prepareTtsEngine()
    return
  }
  if (TtsModelIdentifier.isSystemEngine(ttsModelId)) return
  val service = ttsServiceProvider.serviceOrNull(forModelId = ttsModelId) ?: return
  val serviceStatus = service.status.value
  val readiness = uiState.value.ttsReadiness
  val isPrepareActive = prepareTtsJob?.isActive == true
  val wasEvicted =
    readiness == SpeechEngineReadiness.READY &&
      !serviceStatus.isEngineLoaded &&
      serviceStatus !is TtsServiceStatus.Initializing
  val wasInterrupted = readiness == SpeechEngineReadiness.WARMING && !isPrepareActive
  if (wasEvicted || wasInterrupted) {
    prepareTtsEngine(keepReadyState = true)
  }
}

internal suspend fun LiveTranslateViewModel.prepareSelectedTtsEngine(): SpeechEngineErrorCause? {
  val modelId = selectedTtsModelID.value
  val service = ttsServiceProvider.serviceOrNull(forModelId = modelId)
  if (service == null) {
    Log.w(TAG, "No TTS engine serves '$modelId'")
    return SpeechEngineErrorCause.NOT_SUPPORTED
  }
  return try {
    val isSystemEngine = TtsModelIdentifier.isSystemEngine(modelId)
    val model = if (isSystemEngine) null else speechSelectionUseCase.ttsModelFor(modelId)
    val modelCause =
      when {
        isSystemEngine -> null
        model != null -> speechSelectionUseCase.resolveState(model).toSpeechEngineErrorCause()
        speechSelectionUseCase.hasRegisteredModels(SpeechModality.TTS) ->
          SpeechEngineErrorCause.NOT_SUPPORTED
        else -> null
      }
    if (modelCause != null) return modelCause

    val preferredLang = uiState.value.yourLanguage.toLocale().toLanguageTag()
    val config =
      resolveLiveTranslateTtsConfig(
        queueMode = TtsQueueMode.FLUSH,
        requestedLanguageCode = preferredLang,
      )
    val langTag = config.languageCode
    if (
      model != null &&
        langTag != null &&
        speechSelectionUseCase.installsLanguagePacksSeparately(model)
    ) {
      val langCause =
        speechSelectionUseCase.resolveLanguageState(model, langTag).toSpeechEngineErrorCause()
      if (langCause != null) return langCause
    }
    withContext(ioDispatcher) { ttsServiceProvider.prepareService(config) }
    preparedTtsKeys.markPrepared(config)
    null
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Log.w(TAG, "Live Translate TTS preparation failed for '$modelId'", e)
    SpeechEngineErrorCause.OTHER
  }
}

internal fun LiveTranslateViewModel.resolveLiveTranslateTtsConfig(
  queueMode: TtsQueueMode,
  requestedLanguageCode: String? = null,
): TtsConfig {
  val modelId = selectedTtsModelID.value
  val isSystemEngine = TtsModelIdentifier.isSystemEngine(modelId)
  val savedVoice = ttsSettingsRepository.selectedTtsVoice.value
  val defaultVoiceId =
    savedVoice.takeIf { it.isNotBlank() && it != TtsSettingsRepository.DEFAULT_SYSTEM_VOICE }
  val savedLang = ttsSettingsRepository.selectedLanguageCode.value.trim()
  val service = ttsServiceProvider.serviceOrNull(forModelId = modelId)
  val supportedTags =
    speechSelectionUseCase.ttsModelFor(modelId)?.let {
      speechSelectionUseCase.supportedLanguageCodes(it)
    } ?: service?.availableModels?.find { it.modelId == modelId }?.supportedLanguages.orEmpty()
  val defaultLang =
    when {
      savedLang.isNotEmpty() -> savedLang
      isSystemEngine -> Locale.getDefault().toLanguageTag().ifBlank { DEFAULT_TTS_LANGUAGE_CODE }
      supportedTags.isNotEmpty() ->
        supportedTags.firstOrNull { it.equals(DEFAULT_TTS_LANGUAGE_CODE, ignoreCase = true) }
          ?: supportedTags.first()
      else -> DEFAULT_TTS_LANGUAGE_CODE
    }
  val (resolvedLang, resolvedVoiceId) =
    resolveSegmentLanguageAndVoice(
      requestedLanguageCode = requestedLanguageCode,
      defaultLanguageCode = defaultLang,
      defaultVoiceId = defaultVoiceId,
      isSystemEngine = isSystemEngine,
      supportedLanguages = supportedTags,
    )
  return TtsConfig(
    modelId = modelId,
    languageCode = resolvedLang,
    voiceId = resolvedVoiceId,
    queueMode = queueMode,
    useVoiceCommunication = modelId != TtsModelIdentifier.ML_KIT,
  )
}

internal fun LiveTranslateViewModel.startStreamingTts(
  replayingTurnId: String? = null,
  captureSessionId: String? = null,
  captureTurnId: String? = null,
) {
  postTtsEchoResetJob?.cancel()
  postTtsEchoResetJob = null
  if (!isTtsSpeakingOrInEchoTail()) {
    synchronized(recentSpokenTtsLock) { recentSpokenTtsBuilder.clear() }
  }
  val channel = Channel<LiveTranslateTtsSegment>(capacity = Channel.UNLIMITED)
  val previousPlaybackJob = ttsPlaybackJob
  val previousStopJob = ttsStopJob
  pcmAudioPlayer.setAudioWrittenListener(null)
  ttsPcmClipBuffer.clear()
  if (captureSessionId != null) {
    activeTtsCaptureSessionId = captureSessionId
    activeTtsCaptureTurnId = captureTurnId
    pcmAudioPlayer.setAudioWrittenListener { bytes, len -> ttsPcmClipBuffer.append(bytes, len) }
  } else {
    activeTtsCaptureSessionId = null
    activeTtsCaptureTurnId = null
  }
  pcmAudioPlayer.requestStopAndFlushImmediately()
  runCatching { ttsServiceProvider.stopAll() }
  val playbackEpoch = ttsPlaybackEpoch.incrementAndGet()
  ttsChannel = channel
  updateUiState { it.copy(replayingTurnId = replayingTurnId) }

  ttsPlaybackJob =
    viewModelScope.launch(ioDispatcher) {
      previousPlaybackJob?.cancelAndJoin()
      previousStopJob?.join()
      stopTtsEnginesAndFlushAudio()
      audioSessionController.updateAudioRoute()
      try {
        prepareTtsJob?.join()
        if (uiState.value.ttsReadiness == SpeechEngineReadiness.ERROR) return@launch
        playQueuedSegments(channel, playbackEpoch)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Live Translate TTS playback failed", e)
        if (ttsPlaybackEpoch.get() == playbackEpoch) {
          reportTtsEngineFailure(
            SpeechEngineErrorCause.OTHER,
            isServiceConnectionLost = e.isTtsServiceConnectionFailure(),
          )
        }
      } finally {
        if (ttsPlaybackEpoch.get() == playbackEpoch) {
          pcmAudioPlayer.setAudioWrittenListener(null)
          val capturedPcm = ttsPcmClipBuffer.consume()
          val sessionIdForCapture = activeTtsCaptureSessionId
          val turnIdForCapture = activeTtsCaptureTurnId
          activeTtsCaptureSessionId = null
          activeTtsCaptureTurnId = null
          if (capturedPcm != null && sessionIdForCapture != null && turnIdForCapture != null) {
            persistTurnTranslatedAudioAndSave(
              sessionId = sessionIdForCapture,
              turnId = turnIdForCapture,
              pcmBytes = capturedPcm,
              sampleRateHz = LIVE_TTS_SAMPLE_RATE_HZ,
            )
          }
          withContext(NonCancellable) {
            LiveChatEchoCancellationBridge.onTtsPlaybackStopped()
            pcmAudioPlayer.stopAndFlush()
            lastTtsEndedAtMs = SystemClock.elapsedRealtime()
            updateUiState { it.copy(isSpeakingTts = false, replayingTurnId = null) }
            onTtsPlaybackFinished(playbackEpoch)
          }
        }
      }
    }
}

internal fun LiveTranslateViewModel.enqueueTranslatedTts(
  text: String,
  targetLanguage: Language,
  turnId: String? = null,
) {
  val clean = TtsTextNormalizer.cleanMarkdownForSpeech(text, stripEmojis = true)
  if (clean.isBlank() || !TtsTextNormalizer.hasSpeakableContent(clean)) return
  val langTag = targetLanguage.toLocale().toLanguageTag()
  ttsChannel?.trySend(LiveTranslateTtsSegment(text = clean, languageCode = langTag, turnId = turnId))
}

internal fun LiveTranslateViewModel.finishStreamingTts() {
  ttsChannel?.close()
}

internal fun LiveTranslateViewModel.speakSingleTurnOutLoud(
  turnId: String,
  text: String,
  targetLanguage: Language,
  shouldCaptureAudio: Boolean = false,
) {
  audioSessionController.activate()
  startStreamingTts(
    replayingTurnId = turnId,
    captureSessionId = if (shouldCaptureAudio) currentSessionIdInternal else null,
    captureTurnId = if (shouldCaptureAudio) turnId else null,
  )
  enqueueTranslatedTts(text = text, targetLanguage = targetLanguage, turnId = turnId)
  finishStreamingTts()
}

internal fun LiveTranslateViewModel.toggleHistoryEntryTtsReplay(entry: LiveTranslateHistoryEntry) {
  val text = entry.translatedText.trim()
  if (text.isEmpty()) return
  val current = uiState.value
  if (current.replayingTurnId == entry.id && current.isSpeakingTts) {
    stopTtsPlayback()
    if (!current.isSessionListening && !current.isRunningInference) {
      audioSessionController.deactivate()
    }
    return
  }
  audioSessionController.activate()
  startStreamingTts(replayingTurnId = entry.id)
  enqueueTranslatedTts(text = text, targetLanguage = entry.targetLanguage)
  finishStreamingTts()
}

internal fun LiveTranslateViewModel.stopTtsPlayback() {
  pcmAudioPlayer.setAudioWrittenListener(null)
  activeTtsCaptureSessionId = null
  activeTtsCaptureTurnId = null
  ttsPcmClipBuffer.clear()
  ttsPlaybackEpoch.incrementAndGet()
  ttsChannel?.close()
  ttsChannel = null
  val activeJob = ttsPlaybackJob
  ttsPlaybackJob = null
  pcmAudioPlayer.requestStopAndFlushImmediately()
  LiveChatEchoCancellationBridge.onTtsPlaybackStopped()
  if (uiState.value.isSpeakingTts || uiState.value.replayingTurnId != null) {
    lastTtsEndedAtMs = SystemClock.elapsedRealtime()
  }
  updateUiState { it.copy(isSpeakingTts = false, replayingTurnId = null) }
  ttsStopJob =
    applicationScope.launch {
      try {
        activeJob?.cancel()
        stopTtsEnginesAndFlushAudio()
      } catch (e: Exception) {
        Log.w(TAG, "Error stopping Live Translate TTS playback", e)
      }
    }
}

internal fun LiveTranslateViewModel.releaseTtsAudioAfterStop() {
  applicationScope.launch {
    stopTtsEnginesAndFlushAudio()
    pcmAudioPlayer.release()
  }
}

private suspend fun LiveTranslateViewModel.stopTtsEnginesAndFlushAudio() {
  withContext(ioDispatcher) {
    try {
      ttsServiceProvider.stopAll()
    } catch (e: Exception) {
      Log.w(TAG, "Error calling ttsServiceProvider.stopAll()", e)
    }
    pcmAudioPlayer.stopAndFlush()
  }
}

private suspend fun LiveTranslateViewModel.playQueuedSegments(
  segmentChannel: ReceiveChannel<LiveTranslateTtsSegment>,
  playbackEpoch: Long,
) = coroutineScope {
  val reconnects = TtsServiceReconnects()
  var playedAudio = false
  var usedPcmStream = false
  var firstError: Exception? = null

  while (true) {
    val segment = segmentChannel.receiveCatching().getOrNull() ?: break
    if (ttsPlaybackEpoch.get() != playbackEpoch) break
    val segmentTurnId = segment.turnId
    if (segmentTurnId != null && activeTtsCaptureSessionId != null) {
      val prevTurnId = activeTtsCaptureTurnId
      if (prevTurnId != null && prevTurnId != segmentTurnId) {
        val completedClip = ttsPcmClipBuffer.consume()
        val sessionIdSnap = activeTtsCaptureSessionId
        if (completedClip != null && sessionIdSnap != null) {
          persistTurnTranslatedAudioAndSave(
            sessionId = sessionIdSnap,
            turnId = prevTurnId,
            pcmBytes = completedClip,
            sampleRateHz = LIVE_TTS_SAMPLE_RATE_HZ,
          )
        }
      }
      activeTtsCaptureTurnId = segmentTurnId
    }
    val sentence = segment.text.trim()
    if (sentence.isBlank() || !TtsTextNormalizer.hasSpeakableContent(sentence)) continue

    val requestedLang = segment.languageCode
    val initialConfig =
      resolveLiveTranslateTtsConfig(
        queueMode = TtsQueueMode.FLUSH,
        requestedLanguageCode = requestedLang,
      )
    val preparedPair =
      try {
        prepareServiceOrFallbackForLanguage(initialConfig, requestedLang)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (firstError == null) firstError = e
        continue
      }
    var service = preparedPair.first
    var config = preparedPair.second

    val retries = SegmentRetries()
    var output =
      try {
        service.synthesize(sentence, config)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        val retry = retries.takeRetryOfFirstAttempt(service, e)
        if (retry != null) {
          retryTtsSynthesis(service, config, sentence, e, retry.delayMs, retry.isEnginePolicy, reconnects)
        } else {
          if (firstError == null) firstError = e
          null
        }
      } ?: continue

    appendRecentSpokenTtsText(sentence)
    updateUiState { state ->
      state.copy(
        isSpeakingTts = true,
        replayingTurnId = segmentTurnId ?: state.replayingTurnId,
        phase = if (state.phase != LiveTranslatePhase.ERROR) LiveTranslatePhase.SPEAKING else state.phase,
      )
    }

    if (output is TtsOutput.DirectPlayback && usedPcmStream) {
      pcmAudioPlayer.finishStream()
      usedPcmStream = false
    }

    when (output) {
      is TtsOutput.AudioStream -> {
        usedPcmStream = true
        val wrote =
          pcmAudioPlayer.playStream(
            pcmFlow = output.flow,
            shouldFlushOnEnd = { ttsPlaybackEpoch.get() == playbackEpoch },
          )
        if (wrote) playedAudio = true
      }
      is TtsOutput.DirectPlayback -> {
        val directPlayed = playDirectWithFallback(output, sentence, config, requestedLang)
        if (directPlayed) playedAudio = true
      }
    }
  }

  if (usedPcmStream && ttsPlaybackEpoch.get() == playbackEpoch) {
    pcmAudioPlayer.finishStream()
  }

  val error = firstError
  if (!playedAudio && error != null && ttsPlaybackEpoch.get() == playbackEpoch) {
    throw error
  }
}

private suspend fun LiveTranslateViewModel.playDirectWithFallback(
  output: TtsOutput.DirectPlayback,
  sentence: String,
  config: TtsConfig,
  requestedLang: String?,
): Boolean {
  val timeoutMs =
    (sentence.length.toLong() * DIRECT_PLAYBACK_PER_CHAR_MS)
      .coerceAtLeast(DIRECT_PLAYBACK_MIN_TIMEOUT_MS)
  var started = false
  try {
    withTimeoutOrNull(timeoutMs) {
      collectDirectPlayback(
        output = output,
        onStarted = {
          started = true
          LiveChatEchoCancellationBridge.setDirectPlaybackActive(true)
        },
      )
    }
    return started
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    if (!started && !TtsModelIdentifier.isSystemEngine(config.modelId)) {
      val fallbackService =
        tryPrepareAndroidSystemForLanguage(requestedLang ?: config.languageCode, config.queueMode)
      if (fallbackService != null) {
        val (sysService, sysConfig) = fallbackService
        val sysOutput = runCatching { sysService.synthesize(sentence, sysConfig) }.getOrNull()
        if (sysOutput is TtsOutput.DirectPlayback) {
          return playDirectWithFallback(sysOutput, sentence, sysConfig, requestedLang)
        }
      }
    }
    throw e
  } finally {
    LiveChatEchoCancellationBridge.setDirectPlaybackActive(false)
  }
}

private suspend fun LiveTranslateViewModel.prepareServiceOrFallbackForLanguage(
  initialConfig: TtsConfig,
  requestedLang: String?,
): Pair<TtsService, TtsConfig> {
  val modelId = initialConfig.modelId.orEmpty()
  if (
    requestedLang != null &&
      !TtsModelIdentifier.isSystemEngine(modelId) &&
      !isLanguageSupportedByService(modelId, requestedLang)
  ) {
    tryPrepareAndroidSystemForLanguage(requestedLang, initialConfig.queueMode)?.let { return it }
  }
  return try {
    prepareTtsServiceForConfig(initialConfig) to initialConfig
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    if (!TtsModelIdentifier.isSystemEngine(modelId)) {
      tryPrepareAndroidSystemForLanguage(requestedLang ?: initialConfig.languageCode, initialConfig.queueMode)
        ?.let { return it }
    }
    throw e
  }
}

private fun LiveTranslateViewModel.isLanguageSupportedByService(
  modelId: String,
  requestedLang: String,
): Boolean {
  val service = ttsServiceProvider.serviceOrNull(forModelId = modelId) ?: return false
  val supportedTags =
    speechSelectionUseCase.ttsModelFor(modelId)?.let { speechSelectionUseCase.supportedLanguageCodes(it) }
      ?: service.availableModels.find { it.modelId == modelId }?.supportedLanguages.orEmpty()
  if (supportedTags.isEmpty()) return true
  return resolveEngineLocaleTag(requestedLang, supportedTags) != null
}

private suspend fun LiveTranslateViewModel.tryPrepareAndroidSystemForLanguage(
  languageCode: String?,
  queueMode: TtsQueueMode,
): Pair<TtsService, TtsConfig>? {
  val sysConfig =
    TtsConfig(
      modelId = TtsModelIdentifier.ANDROID_SYSTEM,
      languageCode = languageCode?.takeIf { it.isNotBlank() } ?: DEFAULT_TTS_LANGUAGE_CODE,
      voiceId = null,
      queueMode = queueMode,
      useVoiceCommunication = true,
    )
  return runCatching { prepareTtsServiceForConfig(sysConfig) to sysConfig }.getOrNull()
}

private suspend fun LiveTranslateViewModel.retryTtsSynthesis(
  service: TtsService,
  config: TtsConfig,
  sentence: String,
  originalError: Exception,
  delayMs: Long,
  isEnginePolicy: Boolean,
  reconnects: TtsServiceReconnects,
): TtsOutput? {
  val modelId = config.modelId.orEmpty()
  if (!isEnginePolicy && reconnects.take(originalError)) {
    reconnectTtsEngine(service, modelId)
  }
  if (delayMs > 0L) delay(delayMs)
  return runCatching {
    if (!isEnginePolicy) {
      preparedTtsKeys.invalidateModel(modelId)
      prepareTtsServiceForConfig(config, forceReprepare = true)
    }
    service.synthesize(sentence, config)
  }.getOrNull()
}

internal suspend fun LiveTranslateViewModel.prepareTtsServiceForConfig(
  config: TtsConfig,
  forceReprepare: Boolean = false,
): TtsService {
  val modelId = config.modelId.orEmpty()
  val service =
    ttsServiceProvider.serviceOrNull(forModelId = modelId)
      ?: throw TtsServiceError.ModelNotFound(modelId)
  val effectiveConfig =
    config.languageCode?.let { req ->
      val supported = service.availableModels.find { it.modelId == modelId }?.supportedLanguages.orEmpty()
      val matched = resolveEngineLocaleTag(req, supported)
      if (matched != null) config.copy(languageCode = matched) else config
    } ?: config
  when {
    forceReprepare -> preparedTtsKeys.invalidateModel(modelId)
    preparedTtsKeys.isPrepared(effectiveConfig, service.isModelLoaded(modelId)) -> return service
  }
  val prepared = ttsServiceProvider.prepareService(effectiveConfig)
  preparedTtsKeys.markPrepared(effectiveConfig)
  return prepared
}

internal fun LiveTranslateViewModel.reportTtsEngineFailure(
  cause: SpeechEngineErrorCause,
  isServiceConnectionLost: Boolean = false,
) {
  Log.w(TAG, "Live Translate TTS failed: $cause (lost=$isServiceConnectionLost)")
  ttsServiceConnectionLostModelId.set(if (isServiceConnectionLost) selectedTtsModelID.value else null)
  updateUiState {
    it.copy(
      ttsReadiness = SpeechEngineReadiness.ERROR,
      ttsErrorCause = cause,
      isSpeechEngineErrorDismissed = false,
    )
  }
  pauseForSpeechEngineFailure()
}

private suspend fun LiveTranslateViewModel.reconnectTtsEngineIfServiceConnectionLost() {
  val modelId = ttsServiceConnectionLostModelId.getAndSet(null) ?: return
  val service = ttsServiceProvider.serviceOrNull(forModelId = modelId) ?: return
  reconnectTtsEngine(service, modelId)
}

internal suspend fun LiveTranslateViewModel.reconnectTtsEngine(
  service: TtsService,
  modelId: String?,
) {
  modelId?.let(preparedTtsKeys::invalidateModel)
  runCatching { withContext(ioDispatcher) { service.destroy() } }
  speechSelectionUseCase.onTtsServiceReconnected(modelId)
}

internal fun LiveTranslateViewModel.appendRecentSpokenTtsText(text: String) {
  synchronized(recentSpokenTtsLock) {
    if (recentSpokenTtsBuilder.isNotEmpty()) recentSpokenTtsBuilder.append(' ')
    recentSpokenTtsBuilder.append(text)
    if (recentSpokenTtsBuilder.length > MAX_RECENT_TTS_CHARS) {
      recentSpokenTtsBuilder.delete(0, recentSpokenTtsBuilder.length - MAX_RECENT_TTS_CHARS)
    }
  }
}

internal fun LiveTranslateViewModel.getRecentSpokenTtsText(): String =
  synchronized(recentSpokenTtsLock) { recentSpokenTtsBuilder.toString() }

internal fun LiveTranslateViewModel.isTtsSpeakingOrInEchoTail(): Boolean {
  if (uiState.value.isSpeakingTts) return true
  val endedAt = lastTtsEndedAtMs
  return endedAt > 0L && (SystemClock.elapsedRealtime() - endedAt) < POST_TTS_ECHO_TAIL_MS
}
