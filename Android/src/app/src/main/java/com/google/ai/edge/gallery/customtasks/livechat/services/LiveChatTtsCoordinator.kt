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
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatSpokenHighlightMatcher
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTtsSegment
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.LiveChatViewModel
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.TAG
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.services.SegmentRetries
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.services.TtsServiceReconnects
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.services.collectDirectPlayback
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.services.isTtsServiceConnectionFailure
import com.google.ai.edge.gallery.data.SpeechEngineErrorCause
import com.google.ai.edge.gallery.data.supplementary.SpeechModality
import com.google.ai.edge.gallery.data.supplementary.toSpeechEngineErrorCause
import com.google.ai.edge.gallery.services.asr.LiveChatEchoCancellationBridge
import com.google.ai.edge.gallery.services.tts.DEFAULT_TTS_LANGUAGE_CODE
import com.google.ai.edge.gallery.services.tts.MediaPipeTtsEngine
import com.google.ai.edge.gallery.services.tts.TtsConfig
import com.google.ai.edge.gallery.services.tts.TtsModelIdentifier
import com.google.ai.edge.gallery.services.tts.TtsOutput
import com.google.ai.edge.gallery.services.tts.TtsQueueMode
import com.google.ai.edge.gallery.services.tts.TtsService
import com.google.ai.edge.gallery.services.tts.TtsServiceError
import com.google.ai.edge.gallery.services.tts.TtsServiceStatus
import com.google.ai.edge.gallery.services.tts.TtsSettingsRepository
import com.google.ai.edge.gallery.services.tts.TtsTextNormalizer
import com.google.ai.edge.gallery.services.tts.TtsWordTimestamp
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps an echo tail window after TTS finishes to guard against acoustic reverb/pipeline lag. */
internal const val POST_TTS_ECHO_TAIL_MS = 1_100L

private const val MAX_RECENT_TTS_CHARS = 700
private const val MAX_DIRECT_PLAYBACK_START_WAIT_MS = 12_000L
private const val DIRECT_PLAYBACK_MIN_TIMEOUT_MS = 15_000L
private const val DIRECT_PLAYBACK_PER_CHAR_MS = 180L
internal const val MAX_COALESCED_AUDIO_STREAM_CHARS = 320
private const val SPOKEN_WORD_POLL_INTERVAL_MS = 20L

internal fun LiveChatViewModel.prepareTtsEngine(keepReadyState: Boolean = false) {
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
      Log.w(TAG, "Preparing TTS engine '$modelId' was cancelled by the engine", e)
    }
  }
}

internal fun LiveChatViewModel.prepareTtsEngineIfEvicted() {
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
  val wasEvictedAfterReady =
    readiness == SpeechEngineReadiness.READY &&
      !serviceStatus.isEngineLoaded &&
      serviceStatus !is TtsServiceStatus.Initializing
  val wasInterruptedWhileWarming = readiness == SpeechEngineReadiness.WARMING && !isPrepareActive
  if (wasEvictedAfterReady || wasInterruptedWhileWarming) {
    prepareTtsEngine(keepReadyState = true)
  }
}

internal suspend fun LiveChatViewModel.prepareSelectedTtsEngine(): SpeechEngineErrorCause? {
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
    if (modelCause != null) {
      return modelCause
    }
    val config = resolveLiveChatTtsConfig(queueMode = TtsQueueMode.FLUSH)
    val langTag = config.languageCode
    if (
      model != null &&
        langTag != null &&
        speechSelectionUseCase.installsLanguagePacksSeparately(model)
    ) {
      val langCause =
        speechSelectionUseCase.resolveLanguageState(model, langTag).toSpeechEngineErrorCause()
      if (langCause != null) {
        return langCause
      }
    }
    withContext(ioDispatcher) { ttsServiceProvider.prepareService(config) }
    preparedTtsKeys.markPrepared(config)
    null
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Log.w(TAG, "TTS preparation failed for '$modelId'", e)
    SpeechEngineErrorCause.OTHER
  }
}

/**
 * Resolves the effective `(languageCode, voiceId)` pair for a spoken Live Chat segment.
 *
 * When [requestedLanguageCode] overrides [defaultLanguageCode] with a different primary language,
 * [defaultVoiceId] is cleared to `null` so multi-language TTS engines select a voice matching the
 * target locale instead of locking to an incompatible default voice. If [supportedLanguages] is
 * non-empty and does not cover [requestedLanguageCode], falls back cleanly to
 * `(defaultLanguageCode, defaultVoiceId)`.
 */
internal fun resolveSegmentLanguageAndVoice(
  requestedLanguageCode: String?,
  defaultLanguageCode: String?,
  defaultVoiceId: String?,
  isSystemEngine: Boolean,
  supportedLanguages: List<String>,
): Pair<String?, String?> {
  val requested = requestedLanguageCode?.trim()?.replace('_', '-')?.takeIf { it.isNotEmpty() }
    ?: return defaultLanguageCode to defaultVoiceId

  val resolvedLanguage =
    if (isSystemEngine || supportedLanguages.isEmpty()) {
      requested
    } else {
      val exactMatch = supportedLanguages.firstOrNull { it.equals(requested, ignoreCase = true) }
      if (exactMatch != null) {
        exactMatch
      } else {
        val reqPrimary = requested.substringBefore('-').lowercase(Locale.ROOT)
        val primaryMatch =
          supportedLanguages.firstOrNull {
            it.substringBefore('-').lowercase(Locale.ROOT) == reqPrimary
          }
        primaryMatch ?: return defaultLanguageCode to defaultVoiceId
      }
    }

  val defaultPrimary =
    defaultLanguageCode?.trim()?.replace('_', '-')?.substringBefore('-')?.lowercase(Locale.ROOT)
  val resolvedPrimary =
    resolvedLanguage.trim().replace('_', '-').substringBefore('-').lowercase(Locale.ROOT)
  val effectiveVoice =
    if (defaultPrimary != null && defaultPrimary == resolvedPrimary) {
      defaultVoiceId
    } else {
      null
    }
  return resolvedLanguage to effectiveVoice
}

internal fun LiveChatViewModel.resolveLiveChatTtsConfig(
  queueMode: TtsQueueMode,
  requestedLanguageCode: String? = null,
): TtsConfig {
  val modelId = selectedTtsModelID.value
  val isSystemEngine = TtsModelIdentifier.isSystemEngine(modelId)
  val savedVoice = ttsSettingsRepository.selectedTtsVoice.value
  val defaultVoiceId =
    savedVoice.takeIf {
      it.isNotBlank() && it != TtsSettingsRepository.DEFAULT_SYSTEM_VOICE
    }
  val savedLang = ttsSettingsRepository.selectedLanguageCode.value.trim()
  val service = ttsServiceProvider.serviceOrNull(forModelId = modelId)
  val supportedTags =
    speechSelectionUseCase.ttsModelFor(modelId)?.let { speechSelectionUseCase.supportedLanguageCodes(it) }
      ?: service?.availableModels?.find { it.modelId == modelId }?.supportedLanguages.orEmpty()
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
    useVoiceCommunication = true,
  )
}

internal fun LiveChatViewModel.reportTtsEngineFailure(
  cause: SpeechEngineErrorCause,
  isServiceConnectionLost: Boolean = false,
) {
  Log.w(TAG, "TTS engine failed: $cause (serviceConnectionLost=$isServiceConnectionLost)")
  ttsServiceConnectionLostModelId.set(
    if (isServiceConnectionLost) selectedTtsModelID.value else null
  )
  updateUiState {
    it.copy(
      ttsReadiness = SpeechEngineReadiness.ERROR,
      ttsErrorCause = cause,
      isSpeechEngineErrorDismissed = false,
    )
  }
  pauseForSpeechEngineFailure()
}

private suspend fun LiveChatViewModel.reconnectTtsEngineIfServiceConnectionLost() {
  val modelId = ttsServiceConnectionLostModelId.getAndSet(null) ?: return
  val service = ttsServiceProvider.serviceOrNull(forModelId = modelId) ?: return
  reconnectTtsEngine(service, modelId)
}

internal suspend fun LiveChatViewModel.reconnectTtsEngine(
  service: TtsService,
  modelId: String?,
) {
  modelId?.let(preparedTtsKeys::invalidateModel)
  try {
    withContext(ioDispatcher) { service.destroy() }
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Log.w(TAG, "Failed to release TTS engine '$modelId' before reconnecting", e)
  }
  speechSelectionUseCase.onTtsServiceReconnected(modelId)
}

internal suspend fun LiveChatViewModel.prepareTtsServiceForConfig(
  config: TtsConfig,
  forceReprepare: Boolean = false,
): TtsService {
  val modelId = config.modelId.orEmpty()
  val service =
    ttsServiceProvider.serviceOrNull(forModelId = modelId)
      ?: throw TtsServiceError.ModelNotFound(modelId)
  when {
    forceReprepare -> preparedTtsKeys.invalidateModel(modelId)
    preparedTtsKeys.isPrepared(config, service.isModelLoaded(config.modelId)) -> return service
  }
  val prepared = ttsServiceProvider.prepareService(config)
  preparedTtsKeys.markPrepared(config)
  return prepared
}

/** Starts a streaming TTS session for the current Live Chat AI turn. */
internal fun LiveChatViewModel.startStreamingTts() {
  postTtsEchoResetJob?.cancel()
  postTtsEchoResetJob = null
  if (!isTtsSpeakingOrInEchoTail()) {
    synchronized(recentSpokenTtsLock) { recentSpokenTtsBuilder.clear() }
  }
  val channel = Channel<LiveChatTtsSegment>(capacity = 64)
  val previousPlaybackJob = ttsPlaybackJob
  val previousStopJob = ttsStopJob
  resetTtsPlaybackState()
  pcmAudioPlayer.requestStopAndFlushImmediately()
  try {
    ttsServiceProvider.stopAll()
  } catch (e: Exception) {
    Log.w(TAG, "Error stopping TtsService before new Live Chat stream", e)
  }
  val playbackEpoch = ttsPlaybackEpoch.incrementAndGet()
  ttsChannel = channel
  ttsPlaybackJob =
    viewModelScope.launch(ioDispatcher) {
      previousPlaybackJob?.cancelAndJoin()
      previousStopJob?.join()
      stopTtsEnginesAndFlushAudio()
      audioSessionController.updateAudioRoute()
      try {
        prepareTtsJob?.join()
        if (uiState.value.ttsReadiness == SpeechEngineReadiness.ERROR) {
          Log.d(TAG, "Skipping Live Chat TTS playback because TTS engine failed")
          return@launch
        }
        streamLiveChatTtsSentences(channel, playbackEpoch)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Live Chat TTS playback failed", e)
        if (ttsPlaybackEpoch.get() == playbackEpoch) {
          reportTtsEngineFailure(
            SpeechEngineErrorCause.OTHER,
            isServiceConnectionLost = e.isTtsServiceConnectionFailure(),
          )
        }
      } finally {
        if (ttsPlaybackEpoch.get() == playbackEpoch) {
          withContext(NonCancellable) {
            LiveChatEchoCancellationBridge.onTtsPlaybackStopped()
            pcmAudioPlayer.stopAndFlush()
            lastTtsEndedAtMs = SystemClock.elapsedRealtime()
            updateUiState {
              it.copy(
                isSpeakingTts = false,
                activeSpokenText = "",
                activeSpokenWordIndex = null,
                activeSpokenWordCharRange = null,
                activeSpokenOffsetHint = 0,
              )
            }
            onTtsPlaybackFinished(playbackEpoch)
          }
        }
      }
    }
}

internal fun LiveChatViewModel.enqueueTtsSegment(segment: LiveChatTtsSegment) {
  val clean = TtsTextNormalizer.cleanMarkdownForSpeech(segment.text, stripEmojis = true)
  if (clean.isBlank() || !TtsTextNormalizer.hasSpeakableContent(clean)) return
  ttsChannel?.trySend(LiveChatTtsSegment(text = clean, languageCode = segment.languageCode))
}

internal fun LiveChatViewModel.finishStreamingTts() {
  ttsChannel?.close()
}

internal fun LiveChatViewModel.appendRecentSpokenTtsText(text: String) {
  synchronized(recentSpokenTtsLock) {
    if (recentSpokenTtsBuilder.isNotEmpty()) {
      recentSpokenTtsBuilder.append(' ')
    }
    recentSpokenTtsBuilder.append(text)
    if (recentSpokenTtsBuilder.length > MAX_RECENT_TTS_CHARS) {
      val excess = recentSpokenTtsBuilder.length - MAX_RECENT_TTS_CHARS
      recentSpokenTtsBuilder.delete(0, excess)
    }
  }
}

internal fun LiveChatViewModel.getRecentSpokenTtsText(): String =
  synchronized(recentSpokenTtsLock) { recentSpokenTtsBuilder.toString() }

internal fun LiveChatViewModel.isTtsSpeakingOrInEchoTail(): Boolean {
  if (uiState.value.isSpeakingTts) return true
  val endedAt = lastTtsEndedAtMs
  return endedAt > 0L && (SystemClock.elapsedRealtime() - endedAt) < POST_TTS_ECHO_TAIL_MS
}

private sealed interface LivePreparedTtsSegment {
  val text: String
  val displayOffsetHint: Int

  data class Stream(
    override val text: String,
    override val displayOffsetHint: Int,
    val wordTimestampsRef: AtomicReference<List<TtsWordTimestamp>>,
    val pcmChannel: Channel<ByteArray>,
    val playbackDone: CompletableDeferred<Unit> = CompletableDeferred(),
  ) : LivePreparedTtsSegment

  data class Direct(
    override val text: String,
    override val displayOffsetHint: Int,
    val completionJob: Job,
  ) : LivePreparedTtsSegment
}

private class SpokenStreamEntry(
  val text: String,
  val displayOffsetHint: Int,
  val wordTimestampsRef: AtomicReference<List<TtsWordTimestamp>>,
  val startTrackFrame: Long,
  @Volatile var endTrackFrame: Long,
  @Volatile var trimmedLeadingFrames: Long = 0L,
  @Volatile var highWaterWordIndex: Int = -1,
)

private fun shouldCoalesceAudioStream(modelId: String?, service: TtsService): Boolean =
  service is MediaPipeTtsEngine ||
    modelId == TtsModelIdentifier.MEDIAPIPE_POCKET_TTS_100M ||
    modelId == TtsModelIdentifier.MEDIAPIPE_KOKORO_82M ||
    modelId == TtsModelIdentifier.MEDIAPIPE_PHONON_31M

/**
 * Combines [firstSegment] with any already-queued speakable items of the same [languageCode] waiting
 * in [segmentChannel] up to [maxChars] without suspending. Returns `(coalescedText, overflowSegmentOrNull)`.
 */
internal fun coalesceReadyAudioStreamSegments(
  firstSegment: LiveChatTtsSegment,
  segmentChannel: ReceiveChannel<LiveChatTtsSegment>,
  maxChars: Int = MAX_COALESCED_AUDIO_STREAM_CHARS,
): Pair<String, LiveChatTtsSegment?> {
  val builder = StringBuilder(firstSegment.text.trim())
  val activeLang = firstSegment.languageCode
  while (true) {
    val queued = segmentChannel.tryReceive().getOrNull() ?: return builder.toString() to null
    val trimmed = queued.text.trim()
    if (trimmed.isBlank() || !TtsTextNormalizer.hasSpeakableContent(trimmed)) continue
    val sameLanguage =
      when {
        activeLang == null && queued.languageCode == null -> true
        activeLang != null && queued.languageCode != null ->
          activeLang.equals(queued.languageCode, ignoreCase = true)
        else -> false
      }
    if (!sameLanguage) {
      return builder.toString() to queued.copy(text = trimmed)
    }
    if (builder.isEmpty()) {
      builder.append(trimmed)
    } else if (builder.length + 1 + trimmed.length <= maxChars) {
      builder.append(' ').append(trimmed)
    } else {
      return builder.toString() to queued.copy(text = trimmed)
    }
  }
}

private suspend fun LiveChatViewModel.prepareSegmentServiceOrFallback(
  segment: LiveChatTtsSegment,
  initialConfig: TtsConfig,
): Pair<TtsService, TtsConfig> {
  val requestedLang = segment.languageCode?.trim()?.takeIf { it.isNotEmpty() }
  val selectedModelSupportsRequested =
    requestedLang == null ||
      (initialConfig.languageCode != null &&
        initialConfig.languageCode
          .substringBefore('-')
          .equals(requestedLang.substringBefore('-'), ignoreCase = true))

  // If the user's selected on-device engine (e.g., Kokoro or Phonon) doesn't support the target
  // language such as German (de-DE), try Android Native TTS for that foreign segment first.
  if (requestedLang != null && !selectedModelSupportsRequested) {
    val systemService = ttsServiceProvider.serviceOrNull(forModelId = TtsModelIdentifier.ANDROID_NATIVE)
    val systemSupported = systemService?.availableModels?.firstOrNull()?.supportedLanguages.orEmpty()
    val systemHasRequestedLang =
      systemSupported.isEmpty() ||
        systemSupported.any {
          it.substringBefore('-').equals(requestedLang.substringBefore('-'), ignoreCase = true)
        }
    if (systemService != null && systemHasRequestedLang) {
      val systemLangConfig =
        TtsConfig(
          modelId = TtsModelIdentifier.ANDROID_NATIVE,
          languageCode = requestedLang,
          voiceId = null,
          queueMode = initialConfig.queueMode,
          useVoiceCommunication = true,
        )
      try {
        val preparedSystem = prepareTtsServiceForConfig(systemLangConfig)
        Log.d(TAG, "Routing unsupported segment lang '$requestedLang' via Android Native TTS")
        return preparedSystem to systemLangConfig
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Android Native TTS unavailable for '$requestedLang', falling back to default", e)
      }
    }
  }

  return try {
    prepareTtsServiceForConfig(initialConfig) to initialConfig
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    if (e is TtsServiceError.ModelNotFound) throw e
    if (requestedLang != null && !TtsModelIdentifier.isSystemEngine(initialConfig.modelId)) {
      val systemService = ttsServiceProvider.serviceOrNull(forModelId = TtsModelIdentifier.ANDROID_NATIVE)
      if (systemService != null) {
        val systemLangConfig =
          TtsConfig(
            modelId = TtsModelIdentifier.ANDROID_NATIVE,
            languageCode = requestedLang,
            voiceId = null,
            queueMode = initialConfig.queueMode,
            useVoiceCommunication = true,
          )
        runCatching { prepareTtsServiceForConfig(systemLangConfig) }
          .onSuccess { return it to systemLangConfig }
      }
    }
    if (requestedLang == null) {
      prepareTtsServiceForConfig(initialConfig, forceReprepare = true) to initialConfig
    } else {
      Log.w(
        TAG,
        "Failed preparing TTS for language '${initialConfig.languageCode}'; falling back to default TTS language",
        e,
      )
      val fallbackConfig = resolveLiveChatTtsConfig(TtsQueueMode.FLUSH, requestedLanguageCode = null)
      prepareTtsServiceForConfig(fallbackConfig) to fallbackConfig
    }
  }
}

private suspend fun LiveChatViewModel.streamLiveChatTtsSentences(
  sentenceChannel: ReceiveChannel<LiveChatTtsSegment>,
  playbackEpoch: Long,
) = coroutineScope {
  val preparedQueue = Channel<LivePreparedTtsSegment>(capacity = Channel.UNLIMITED)
  val replyPlayedAudio = AtomicBoolean(false)
  val firstReplyFailure = AtomicReference<Exception?>(null)
  val reconnects = TtsServiceReconnects()
  val markedSpeaking = AtomicBoolean(false)
  val scheduledStreamEntries = CopyOnWriteArrayList<SpokenStreamEntry>()
  val activeStreamTrackGeneration = AtomicLong(-1L)

  fun markSpeakingStarted(
    sentenceText: String,
    offsetHint: Int = 0,
    wordIndex: Int? = null,
    wordCharRange: IntRange? = null,
  ) {
    if (ttsPlaybackEpoch.get() != playbackEpoch) return
    appendRecentSpokenTtsText(sentenceText)
    val firstStart = markedSpeaking.compareAndSet(false, true)
    updateUiState { state ->
      state.copy(
        isSpeakingTts = true,
        activeSpokenText = sentenceText,
        activeSpokenWordIndex = wordIndex,
        activeSpokenWordCharRange = wordCharRange,
        activeSpokenOffsetHint = offsetHint,
        phase =
          if (firstStart && state.phase != LiveChatPhase.ERROR) {
            LiveChatPhase.SPEAKING
          } else {
            state.phase
          },
      )
    }
  }

  val streamHighlightJob =
    launch {
      while (ttsPlaybackEpoch.get() == playbackEpoch) {
        val entries = scheduledStreamEntries.toList()
        val trackGen = activeStreamTrackGeneration.get()
        if (entries.isNotEmpty() && trackGen >= 0L) {
          val head = pcmAudioPlayer.currentPlaybackHeadFrames(trackGen)
          val activeEntry = entries.lastOrNull { head >= it.startTrackFrame } ?: entries.first()
          val elapsedFrames =
            (head - activeEntry.startTrackFrame).coerceAtLeast(0L) +
              activeEntry.trimmedLeadingFrames
          val (wordIndex, nextHighWater) =
            LiveChatSpokenHighlightMatcher.findActiveWordIndexForFrame(
              wordTimestamps = activeEntry.wordTimestampsRef.get(),
              elapsedSentenceFrames = elapsedFrames,
              previousHighWaterIndex = activeEntry.highWaterWordIndex,
            )
          activeEntry.highWaterWordIndex = nextHighWater
          if (ttsPlaybackEpoch.get() == playbackEpoch) {
            updateUiState { state ->
              if (!state.isSpeakingTts) {
                state
              } else if (
                state.activeSpokenText == activeEntry.text &&
                  state.activeSpokenWordIndex == wordIndex &&
                  state.activeSpokenWordCharRange == null &&
                  state.activeSpokenOffsetHint == activeEntry.displayOffsetHint
              ) {
                state
              } else {
                state.copy(
                  activeSpokenText = activeEntry.text,
                  activeSpokenWordIndex = wordIndex,
                  activeSpokenWordCharRange = null,
                  activeSpokenOffsetHint = activeEntry.displayOffsetHint,
                )
              }
            }
          }
        }
        delay(SPOKEN_WORD_POLL_INTERVAL_MS)
      }
    }

  val producerJob =
    launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        var previousSegmentModelId: String? = null
        var previousSegmentLanguageCode: String? = null
        var previousDirectModelId: String? = null
        var previousDirectStarted: Deferred<Unit>? = null
        val activeEngineJobs = CopyOnWriteArrayList<Job>()
        var pendingOverflowSegment: LiveChatTtsSegment? = null
        var cumulativeSpokenDisplayChars = 0
        while (true) {
          val rawSegment =
            pendingOverflowSegment?.also { pendingOverflowSegment = null }
              ?: sentenceChannel.receiveCatching().getOrNull()
              ?: break
          if (rawSegment.text.isBlank() || !TtsTextNormalizer.hasSpeakableContent(rawSegment.text)) {
            continue
          }
          val initialConfig =
            resolveLiveChatTtsConfig(
              queueMode = TtsQueueMode.FLUSH,
              requestedLanguageCode = rawSegment.languageCode,
            )
          val (service, baseConfig) =
            try {
              prepareSegmentServiceOrFallback(rawSegment, initialConfig)
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              firstReplyFailure.compareAndSet(null, e)
              continue
            }
          val switchedModel =
            previousSegmentModelId != null && previousSegmentModelId != baseConfig.modelId
          val switchedLanguage =
            previousSegmentLanguageCode != null &&
              !previousSegmentLanguageCode.equals(baseConfig.languageCode, ignoreCase = true)
          val canPipelineDirect =
            !switchedLanguage &&
              previousDirectModelId != null &&
              previousDirectModelId == baseConfig.modelId
          val config =
            if (canPipelineDirect) {
              baseConfig.copy(queueMode = TtsQueueMode.ADD)
            } else {
              baseConfig
            }
          val effectiveSegment = rawSegment.copy(languageCode = baseConfig.languageCode)
          val sentence =
            if (shouldCoalesceAudioStream(baseConfig.modelId, service)) {
              val (coalesced, overflow) =
                coalesceReadyAudioStreamSegments(
                  firstSegment = effectiveSegment,
                  segmentChannel = sentenceChannel,
                  maxChars = MAX_COALESCED_AUDIO_STREAM_CHARS,
                )
              pendingOverflowSegment = overflow
              coalesced
            } else {
              rawSegment.text
            }
          when {
            (switchedModel || switchedLanguage) && activeEngineJobs.isNotEmpty() -> {
              for (priorJob in activeEngineJobs.toList()) {
                priorJob.join()
              }
              activeEngineJobs.clear()
            }
            canPipelineDirect -> {
              withTimeoutOrNull(MAX_DIRECT_PLAYBACK_START_WAIT_MS) {
                previousDirectStarted?.await()
              }
            }
          }
          previousSegmentModelId = config.modelId
          previousSegmentLanguageCode = config.languageCode
          val segmentOffsetHint = cumulativeSpokenDisplayChars
          cumulativeSpokenDisplayChars += sentence.length + 1
          Log.d(
            TAG,
            "Synthesizing Live Chat segment model=${config.modelId} lang=${config.languageCode} voice=${config.voiceId} chars=${sentence.length}",
          )
          val retries = SegmentRetries()
          val initialOutput =
            try {
              service.synthesize(sentence, config)
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              val retry = retries.takeRetryOfFirstAttempt(service, e)
              val retried =
                if (retry != null) {
                  retryLiveChatTtsSynthesis(
                    service,
                    baseConfig,
                    config,
                    sentence,
                    e,
                    retry.delayMs,
                    retry.isEnginePolicy,
                    reconnects,
                  )
                } else {
                  null
                }
              if (retried == null) firstReplyFailure.compareAndSet(null, e)
              retried
            } ?: continue

          when (initialOutput) {
            is TtsOutput.AudioStream -> {
              previousDirectModelId = null
              previousDirectStarted = null
              val pcmChannel = Channel<ByteArray>(capacity = Channel.UNLIMITED)
              val playbackDone = CompletableDeferred<Unit>()
              val wordTimestampsRef = AtomicReference(initialOutput.wordTimestamps)
              preparedQueue.trySend(
                LivePreparedTtsSegment.Stream(
                  text = sentence,
                  displayOffsetHint = segmentOffsetHint,
                  wordTimestampsRef = wordTimestampsRef,
                  pcmChannel = pcmChannel,
                  playbackDone = playbackDone,
                )
              )
              val streamJob =
                launch(start = CoroutineStart.UNDISPATCHED) {
                  var output: TtsOutput = initialOutput
                  try {
                    while (true) {
                      val stream = output as? TtsOutput.AudioStream ?: break
                      wordTimestampsRef.set(stream.wordTimestamps)
                      var emittedAudio = false
                      try {
                        stream.flow.collect { chunk ->
                          if (chunk.isNotEmpty()) {
                            emittedAudio = true
                            pcmChannel.trySend(chunk)
                          }
                        }
                        break
                      } catch (e: CancellationException) {
                        throw e
                      } catch (e: Exception) {
                        val retry = if (emittedAudio) null else retries.takeRetry(service, e)
                        if (retry == null) {
                          firstReplyFailure.compareAndSet(null, e)
                          break
                        }
                        output =
                          retryLiveChatTtsSynthesis(
                            service,
                            baseConfig,
                            config,
                            sentence,
                            e,
                            retry.delayMs,
                            retry.isEnginePolicy,
                            reconnects,
                          ) ?: break
                      }
                    }
                    pcmChannel.close()
                  } catch (e: CancellationException) {
                    pcmChannel.close(e)
                    throw e
                  }
                }
              activeEngineJobs.add(streamJob)
              activeEngineJobs.add(playbackDone)
              streamJob.invokeOnCompletion { activeEngineJobs.remove(streamJob) }
              playbackDone.invokeOnCompletion { activeEngineJobs.remove(playbackDone) }
              // Serialize synthesis batches so pending follow-up sentences accumulate and coalesce
              // into one continuous Flow-LM / neural synthesis pass while current audio plays.
              streamJob.join()
            }
            is TtsOutput.DirectPlayback -> {
              previousDirectModelId = config.modelId
              val started = CompletableDeferred<Unit>()
              previousDirectStarted = started
              val completionJob =
                launch(start = CoroutineStart.UNDISPATCHED) {
                  var output: TtsOutput = initialOutput
                  try {
                    while (true) {
                      val direct = output as? TtsOutput.DirectPlayback ?: break
                      var playbackStarted = false
                      try {
                        val utteranceTimeoutMs =
                          (sentence.length.toLong() * DIRECT_PLAYBACK_PER_CHAR_MS)
                            .coerceAtLeast(DIRECT_PLAYBACK_MIN_TIMEOUT_MS)
                        val completed =
                          withTimeoutOrNull(utteranceTimeoutMs) {
                            coroutineScope {
                              val rangeMonitorJob =
                                launch {
                                  direct.wordRangeFlow.collect { wordRange ->
                                    if (playbackStarted && ttsPlaybackEpoch.get() == playbackEpoch) {
                                      updateUiState { state ->
                                        if (!state.isSpeakingTts) {
                                          state
                                        } else {
                                          state.copy(
                                            activeSpokenText = sentence,
                                            activeSpokenWordIndex = null,
                                            activeSpokenWordCharRange = wordRange,
                                            activeSpokenOffsetHint = segmentOffsetHint,
                                          )
                                        }
                                      }
                                    }
                                  }
                                }
                              try {
                                collectDirectPlayback(
                                  output = direct,
                                  onStarted = {
                                    playbackStarted = true
                                    LiveChatEchoCancellationBridge.setDirectPlaybackActive(true)
                                    started.complete(Unit)
                                    markSpeakingStarted(sentence, offsetHint = segmentOffsetHint)
                                  },
                                )
                              } finally {
                                rangeMonitorJob.cancel()
                              }
                            }
                            true
                          } != null
                        if (!completed) {
                          Log.w(
                            TAG,
                            "DirectPlayback timed out after ${utteranceTimeoutMs}ms for ${sentence.length} chars; advancing",
                          )
                          runCatching { service.stop() }
                        }
                        if (completed || playbackStarted) {
                          replyPlayedAudio.set(true)
                        }
                        break
                      } catch (e: CancellationException) {
                        throw e
                      } catch (e: Exception) {
                        val retry = if (playbackStarted) null else retries.takeRetry(service, e)
                        if (retry == null) {
                          if (playbackStarted) replyPlayedAudio.set(true)
                          firstReplyFailure.compareAndSet(null, e)
                          break
                        }
                        output =
                          retryLiveChatTtsSynthesis(
                            service,
                            baseConfig,
                            config,
                            sentence,
                            e,
                            retry.delayMs,
                            retry.isEnginePolicy,
                            reconnects,
                          ) ?: break
                      }
                    }
                  } finally {
                    started.complete(Unit)
                  }
                }
              activeEngineJobs.add(completionJob)
              completionJob.invokeOnCompletion { activeEngineJobs.remove(completionJob) }
              preparedQueue.trySend(
                LivePreparedTtsSegment.Direct(
                  text = sentence,
                  displayOffsetHint = segmentOffsetHint,
                  completionJob = completionJob,
                )
              )
            }
          }
        }
      } finally {
        preparedQueue.close()
      }
    }

  try {
    var usedStreamingTrack = false
    var peekedPrepared: LivePreparedTtsSegment? = null
    while (true) {
      val prepared =
        peekedPrepared?.also { peekedPrepared = null }
          ?: preparedQueue.receiveCatching().getOrNull()
          ?: break
      when (prepared) {
        is LivePreparedTtsSegment.Stream -> {
          val initialStart = scheduledStreamEntries.isEmpty()
          if (initialStart) {
            markSpeakingStarted(
              sentenceText = prepared.text,
              offsetHint = prepared.displayOffsetHint,
              wordIndex = null,
            )
          } else {
            appendRecentSpokenTtsText(prepared.text)
          }
          var entryRef: SpokenStreamEntry? = null
          try {
            val wroteAudio =
              pcmAudioPlayer.playStream(
                pcmFlow = prepared.pcmChannel.receiveAsFlow(),
                shouldFlushOnEnd = {
                  val next =
                    peekedPrepared
                      ?: preparedQueue.tryReceive().getOrNull().also { peekedPrepared = it }
                  next !is LivePreparedTtsSegment.Stream
                },
                onSegmentAnchor = { generation, startTrackFrame ->
                  if (activeStreamTrackGeneration.getAndSet(generation) != generation) {
                    scheduledStreamEntries.clear()
                  }
                  val entry =
                    SpokenStreamEntry(
                      text = prepared.text,
                      displayOffsetHint = prepared.displayOffsetHint,
                      wordTimestampsRef = prepared.wordTimestampsRef,
                      startTrackFrame = startTrackFrame,
                      endTrackFrame = startTrackFrame,
                    )
                  entryRef = entry
                  scheduledStreamEntries.add(entry)
                },
                onSegmentUpdated = { generation, endTrackFrame, trimmedLeadingFrames ->
                  val entry = entryRef
                  if (entry != null && activeStreamTrackGeneration.get() == generation) {
                    entry.trimmedLeadingFrames = trimmedLeadingFrames
                    entry.endTrackFrame = maxOf(entry.startTrackFrame, endTrackFrame)
                  }
                },
              )
            if (wroteAudio) {
              usedStreamingTrack = true
              replyPlayedAudio.set(true)
            }
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Log.w(TAG, "Live Chat PCM playback segment failed", e)
            prepared.pcmChannel.cancel()
            firstReplyFailure.compareAndSet(null, e)
          } finally {
            prepared.playbackDone.complete(Unit)
          }
        }
        is LivePreparedTtsSegment.Direct -> {
          if (usedStreamingTrack) {
            pcmAudioPlayer.finishStream()
            usedStreamingTrack = false
          }
          scheduledStreamEntries.clear()
          activeStreamTrackGeneration.set(-1L)
          pcmAudioPlayer.stopAndFlush()
          prepared.completionJob.join()
          LiveChatEchoCancellationBridge.setDirectPlaybackActive(false)
        }
      }
    }
    producerJob.join()
    if (usedStreamingTrack) {
      pcmAudioPlayer.finishStream()
    }
    scheduledStreamEntries.clear()
    activeStreamTrackGeneration.set(-1L)
  } finally {
    streamHighlightJob.cancel()
    scheduledStreamEntries.clear()
    activeStreamTrackGeneration.set(-1L)
  }
  if (!replyPlayedAudio.get()) {
    firstReplyFailure.get()?.let { throw it }
  }
}

private suspend fun LiveChatViewModel.retryLiveChatTtsSynthesis(
  service: TtsService,
  prepareConfig: TtsConfig,
  synthesizeConfig: TtsConfig,
  text: String,
  failure: Exception,
  delayMs: Long,
  isEnginePolicy: Boolean,
  reconnects: TtsServiceReconnects,
): TtsOutput? {
  val reconnect = !isEnginePolicy && reconnects.take(failure)
  val needsReprepare =
    reconnect ||
      (!isEnginePolicy &&
        (failure is TtsServiceError.EngineUnavailable ||
          !service.isModelLoaded(synthesizeConfig.modelId)))
  return try {
    delay(delayMs)
    if (reconnect) {
      reconnectTtsEngine(service, synthesizeConfig.modelId)
    }
    val retryService =
      if (needsReprepare) {
        prepareTtsServiceForConfig(prepareConfig, forceReprepare = true)
      } else {
        service
      }
    retryService.synthesize(text, synthesizeConfig)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Log.w(TAG, "Live Chat TTS retry failed", e)
    null
  }
}

/** Immediately halts TTS playback and flushes buffered audio (e.g. on user barge-in). */
fun LiveChatViewModel.stopTtsPlayback() {
  postTtsEchoResetJob?.cancel()
  postTtsEchoResetJob = null
  LiveChatEchoCancellationBridge.onTtsPlaybackStopped()
  val previousPlaybackJob = ttsPlaybackJob
  val previousStopJob = ttsStopJob
  val wasPlaying = uiState.value.isSpeakingTts || previousPlaybackJob?.isActive == true
  resetTtsPlaybackState()
  if (wasPlaying) {
    lastTtsEndedAtMs = SystemClock.elapsedRealtime()
  }
  pcmAudioPlayer.requestStopAndFlushImmediately()
  try {
    ttsServiceProvider.stopAll()
  } catch (e: Exception) {
    Log.w(TAG, "Error stopping TtsService", e)
  }
  ttsStopJob =
    applicationScope.launch(ioDispatcher) {
      previousPlaybackJob?.cancelAndJoin()
      previousStopJob?.join()
      stopTtsEnginesAndFlushAudio()
    }
}

internal fun LiveChatViewModel.releaseTtsAudioAfterStop() {
  val pendingStopJob = ttsStopJob
  applicationScope.launch(ioDispatcher) {
    pendingStopJob?.join()
    pcmAudioPlayer.release()
  }
}

internal fun LiveChatViewModel.resetTtsPlaybackState() {
  ttsPlaybackEpoch.incrementAndGet()
  ttsChannel?.close()
  ttsChannel = null
  ttsPlaybackJob?.cancel()
  ttsPlaybackJob = null
  updateUiState {
    it.copy(
      isSpeakingTts = false,
      activeSpokenText = "",
      activeSpokenWordIndex = null,
      activeSpokenWordCharRange = null,
      activeSpokenOffsetHint = 0,
    )
  }
}

internal suspend fun LiveChatViewModel.stopTtsEnginesAndFlushAudio(
  exceptEngine: TtsService? = null
) {
  try {
    ttsServiceProvider.stopAllExcept(exceptEngine)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Log.w(TAG, "Error stopping TtsService", e)
  }
  pcmAudioPlayer.stopAndFlush()
}
