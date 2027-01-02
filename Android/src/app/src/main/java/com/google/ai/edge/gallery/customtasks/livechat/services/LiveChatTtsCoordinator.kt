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
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatLanguageFormatter
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatSpokenHighlightMatcher
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTtsSegment
import com.google.ai.edge.gallery.customtasks.livechat.models.normalizeLiveChatTtsSpeed
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.LiveChatViewModel
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.TAG
import com.google.ai.edge.gallery.customtasks.livechat.viewmodels.persistTurnAudioAndSave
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
import com.google.ai.edge.gallery.services.tts.MlKitTtsEngine
import com.google.ai.edge.gallery.services.tts.PlatformTtsEngine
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
import com.google.mlkit.nl.languageid.LanguageIdentifier
import java.util.Locale
import kotlin.coroutines.resume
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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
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
private const val LANGUAGE_ID_TIMEOUT_MS = 500L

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
private fun canonicalPrimaryLanguage(tag: String): String =
  when (val p = tag.trim().replace('_', '-').substringBefore('-').lowercase(Locale.ROOT)) {
    "cmn" -> "zh"
    "in" -> "id"
    "iw" -> "he"
    "ji" -> "yi"
    else -> p
  }

internal fun resolveSegmentLanguageAndVoice(
  requestedLanguageCode: String?,
  defaultLanguageCode: String?,
  defaultVoiceId: String?,
  isSystemEngine: Boolean,
  supportedLanguages: List<String>,
): Pair<String?, String?> {
  val requested =
    LiveChatLanguageFormatter.normalizeLanguageCode(requestedLanguageCode)
      ?: return defaultLanguageCode to defaultVoiceId

  val reqPrimary = canonicalPrimaryLanguage(requested)
  val resolvedLanguage =
    if (supportedLanguages.isEmpty()) {
      requested
    } else {
      val exactMatch = supportedLanguages.firstOrNull { it.equals(requested, ignoreCase = true) }
      if (exactMatch != null) {
        exactMatch
      } else {
        val primaryMatch =
          supportedLanguages.firstOrNull { canonicalPrimaryLanguage(it) == reqPrimary }
        when {
          primaryMatch != null -> primaryMatch
          isSystemEngine -> requested
          else -> return defaultLanguageCode to defaultVoiceId
        }
      }
    }

  val defaultPrimary = defaultLanguageCode?.let(::canonicalPrimaryLanguage)
  val resolvedPrimary = canonicalPrimaryLanguage(resolvedLanguage)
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
  val requestedSpeed = normalizeLiveChatTtsSpeed(uiState.value.ttsSpeed)
  val usesDirectPlayback =
    service is PlatformTtsEngine ||
      service is MlKitTtsEngine ||
      isSystemEngine ||
      modelId == TtsModelIdentifier.ML_KIT
  return TtsConfig(
    modelId = modelId,
    languageCode = resolvedLang,
    voiceId = resolvedVoiceId,
    // AudioStream engines synthesize at 1.0x and let LiveChatPcmAudioPlayer retime uniformly
    // across 0.2x..3.0x without double-scaling (e.g. Supertonic's 0.6x..1.8x flow multiplier).
    speed = if (usesDirectPlayback) requestedSpeed else 1.0f,
    queueMode = queueMode,
    // ML Kit GenAI SpeechSynthesizer warms and runs reliably with standard speech media
    // attributes; AudioManager MODE_IN_COMMUNICATION still handles the communication route.
    useVoiceCommunication = modelId != TtsModelIdentifier.ML_KIT,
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
internal fun LiveChatViewModel.startStreamingTts(
  captureSessionId: String? = null,
  captureTurnId: String? = null,
  turnAsrLanguageHint: String? = null,
) {
  postTtsEchoResetJob?.cancel()
  postTtsEchoResetJob = null
  restoreTtsVolumeFromDuck()
  pcmAudioPlayer.setPlaybackSpeed(uiState.value.ttsSpeed)
  if (!isTtsSpeakingOrInEchoTail()) {
    synchronized(recentSpokenTtsLock) { recentSpokenTtsBuilder.clear() }
  }
  val channel = Channel<LiveChatTtsSegment>(capacity = 64)
  val previousPlaybackJob = ttsPlaybackJob
  val previousStopJob = ttsStopJob
  acousticBargeInDetector.reset()
  resetTtsPlaybackState()
  if (captureSessionId != null && captureTurnId != null) {
    activeTtsCaptureSessionId = captureSessionId
    activeTtsCaptureTurnId = captureTurnId
    ttsPcmClipBuffer.clear()
    pcmAudioPlayer.setAudioWrittenListener { bytes, len -> ttsPcmClipBuffer.append(bytes, len) }
  } else {
    pcmAudioPlayer.setAudioWrittenListener(null)
  }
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
        streamLiveChatTtsSentences(channel, playbackEpoch, turnAsrLanguageHint)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "Live Chat TTS playback failed", e)
        if (ttsPlaybackEpoch.get() == playbackEpoch) {
          val cause =
            when (e) {
              is TtsServiceError.VoiceNotInstalledYet ->
                SpeechEngineErrorCause.LANGUAGE_NOT_INSTALLED
              else -> SpeechEngineErrorCause.OTHER
            }
          reportTtsEngineFailure(
            cause,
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
            persistTurnAudioAndSave(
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
            restoreTtsVolumeFromDuck()
            updateUiState {
              it.copy(
                isSpeakingTts = false,
                isTtsDucked = false,
                activeSpokenText = "",
                activeSpokenWordIndex = null,
                activeSpokenWordCharRange = null,
                activeSpokenOffsetHint = 0,
                replayingTurnId = null,
                replayingHistoryTurnId = null,
              )
            }
            onTtsPlaybackFinished(playbackEpoch)
          }
        }
      }
    }
}

internal fun LiveChatViewModel.enqueueTtsSegment(segment: LiveChatTtsSegment) {
  val pieces = LiveChatLanguageFormatter.splitSentenceByCommonSymbols(segment.text)
  for (piece in pieces) {
    val clean = TtsTextNormalizer.cleanMarkdownForSpeech(piece, stripEmojis = true)
    if (clean.isBlank() || !TtsTextNormalizer.hasSpeakableContent(clean)) continue
    ttsChannel?.trySend(LiveChatTtsSegment(text = clean, languageCode = segment.languageCode))
  }
}

internal data class TtsLanguageCandidate(
  val languageTag: String,
  val confidence: Float,
)

/**
 * Turn-level TTS language smoother that anchors the conversation turn using the user's detected
 * ASR language and ML Kit multi-candidate scores (`identifyPossibleLanguages`), preventing voice
 * and accent flickering on short clauses, loanwords, or brand names.
 */
internal class LiveChatTtsLanguageSmoother(
  asrLanguageHint: String? = null,
  fallbackLanguageTag: String? = null,
) {
  private val asrAnchorTag: String? = LiveChatLanguageFormatter.normalizeLanguageCode(asrLanguageHint)
  private val defaultTag: String? =
    LiveChatLanguageFormatter.normalizeLanguageCode(fallbackLanguageTag)

  private var currentTurnTag: String? = null
  private var pendingCandidatePrimary: String? = null
  private var pendingCandidateTag: String? = null
  private var pendingCandidateCount: Int = 0

  fun resolveNextSegmentLanguage(
    text: String,
    candidates: List<TtsLanguageCandidate>,
  ): String? {
    val clean = text.trim()
    val nonSpaceChars = clean.count { !it.isWhitespace() }
    val wordCount = clean.split(WHITESPACE_REGEX).count { it.isNotEmpty() }
    val validCandidates =
      candidates.mapNotNull { candidate ->
        val normalized = LiveChatLanguageFormatter.normalizeLanguageCode(candidate.languageTag)
          ?: return@mapNotNull null
        TtsLanguageCandidate(normalized, candidate.confidence.coerceIn(0f, 1f))
      }

    val anchor = currentTurnTag ?: asrAnchorTag
    if (validCandidates.isEmpty()) {
      pendingCandidateCount = 0
      return anchor ?: defaultTag
    }

    val top = validCandidates.first()
    val topPrimary = canonicalPrimaryLanguage(top.languageTag)
    val anchorPrimary = anchor?.let(::canonicalPrimaryLanguage)
    val anchorCand =
      anchorPrimary?.let { primary ->
        validCandidates.firstOrNull { canonicalPrimaryLanguage(it.languageTag) == primary }
      }

    if (anchor == null || anchorPrimary == null) {
      pendingCandidateCount = 0
      return if (top.confidence >= FIRST_TURN_SWITCH_MIN_CONFIDENCE || validCandidates.size == 1) {
        currentTurnTag = top.languageTag
        top.languageTag
      } else {
        defaultTag ?: top.languageTag
      }
    }

    if (topPrimary == anchorPrimary) {
      pendingCandidateCount = 0
      pendingCandidatePrimary = null
      pendingCandidateTag = null
      if (currentTurnTag == null) {
        currentTurnTag = top.languageTag
      }
      return currentTurnTag
    }

    val hasScriptShift = hasDistinctNonLatinScript(clean, anchorPrimary)
    if (hasScriptShift && top.confidence >= SCRIPT_SHIFT_MIN_CONFIDENCE) {
      pendingCandidateCount = 0
      currentTurnTag = top.languageTag
      return top.languageTag
    }

    // First assistant segment with an ASR anchor from the user's spoken language.
    if (currentTurnTag == null) {
      val anchorStillPlausible =
        anchorCand != null &&
          anchorCand.confidence >= ANCHOR_RUNNER_UP_MIN_CONFIDENCE &&
          (top.confidence < FIRST_SEGMENT_OVERRIDE_CONFIDENCE || nonSpaceChars < MIN_SWITCH_CLAUSE_CHARS)
      val clearForeignAnswer =
        !anchorStillPlausible &&
          top.confidence >= FIRST_TURN_SWITCH_CONFIDENCE &&
          (nonSpaceChars >= 14 || (anchorCand?.confidence ?: 0f) < ANCHOR_WEAK_CONFIDENCE)
      currentTurnTag = if (clearForeignAnswer) top.languageTag else asrAnchorTag
      return currentTurnTag
    }

    // Mid-turn clause after language was already established: protect short clauses, brand names,
    // and loanwords from causing jarring accent switches.
    val isShortClause = nonSpaceChars < MIN_SWITCH_CLAUSE_CHARS || wordCount <= SHORT_CLAUSE_MAX_WORDS
    if (isShortClause) {
      pendingCandidateCount = 0
      return currentTurnTag
    }

    val currentStillPresent =
      anchorCand != null &&
        anchorCand.confidence >= ANCHOR_RUNNER_UP_MIN_CONFIDENCE &&
        top.confidence < MID_TURN_HIGH_CONFIDENCE
    if (currentStillPresent) {
      pendingCandidateCount = 0
      return currentTurnTag
    }

    if (
      top.confidence >= IMMEDIATE_SWITCH_CONFIDENCE &&
        nonSpaceChars >= IMMEDIATE_SWITCH_MIN_CHARS &&
        (anchorCand == null || anchorCand.confidence < ANCHOR_WEAK_CONFIDENCE)
    ) {
      pendingCandidateCount = 0
      pendingCandidatePrimary = null
      pendingCandidateTag = null
      currentTurnTag = top.languageTag
      return currentTurnTag
    }

    if (top.confidence >= HYSTERESIS_CANDIDATE_CONFIDENCE) {
      if (pendingCandidatePrimary == topPrimary) {
        pendingCandidateCount++
        pendingCandidateTag = top.languageTag
      } else {
        pendingCandidatePrimary = topPrimary
        pendingCandidateTag = top.languageTag
        pendingCandidateCount = 1
      }
      if (pendingCandidateCount >= 2) {
        currentTurnTag = pendingCandidateTag ?: top.languageTag
        pendingCandidateCount = 0
        pendingCandidatePrimary = null
        pendingCandidateTag = null
      }
    } else {
      pendingCandidateCount = 0
    }
    return currentTurnTag
  }

  private fun hasDistinctNonLatinScript(text: String, anchorPrimary: String): Boolean {
    if (anchorPrimary in NON_LATIN_PRIMARIES) return false
    return text.any { ch ->
      val block = Character.UnicodeBlock.of(ch)
      block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
        block == Character.UnicodeBlock.HIRAGANA ||
        block == Character.UnicodeBlock.KATAKANA ||
        block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
        block == Character.UnicodeBlock.ARABIC ||
        block == Character.UnicodeBlock.CYRILLIC ||
        block == Character.UnicodeBlock.DEVANAGARI ||
        block == Character.UnicodeBlock.THAI ||
        block == Character.UnicodeBlock.HEBREW
    }
  }

  companion object {
    private const val FIRST_TURN_SWITCH_MIN_CONFIDENCE = 0.55f
    private const val FIRST_TURN_SWITCH_CONFIDENCE = 0.72f
    private const val FIRST_SEGMENT_OVERRIDE_CONFIDENCE = 0.80f
    private const val SCRIPT_SHIFT_MIN_CONFIDENCE = 0.50f
    private const val ANCHOR_RUNNER_UP_MIN_CONFIDENCE = 0.18f
    private const val ANCHOR_WEAK_CONFIDENCE = 0.12f
    private const val MID_TURN_HIGH_CONFIDENCE = 0.85f
    private const val HYSTERESIS_CANDIDATE_CONFIDENCE = 0.75f
    private const val IMMEDIATE_SWITCH_CONFIDENCE = 0.90f
    private const val MIN_SWITCH_CLAUSE_CHARS = 24
    private const val SHORT_CLAUSE_MAX_WORDS = 3
    private const val IMMEDIATE_SWITCH_MIN_CHARS = 36
    private val NON_LATIN_PRIMARIES = setOf("zh", "ja", "ko", "ar", "ru", "uk", "hi", "th", "he")
    private val WHITESPACE_REGEX = Regex("""\s+""")
  }
}

/**
 * Runs on-device ML Kit [LanguageIdentifier.identifyPossibleLanguages] on [text] and returns
 * normalized candidate tags ranked by confidence.
 */
internal suspend fun LiveChatViewModel.identifyPossibleLanguagesForSegment(
  text: String
): List<TtsLanguageCandidate> {
  if (text.isBlank() || !TtsTextNormalizer.hasSpeakableContent(text)) return emptyList()
  val identifier = runCatching { languageIdentifierLazy.value }.getOrNull() ?: return emptyList()
  val candidates =
    withTimeoutOrNull(LANGUAGE_ID_TIMEOUT_MS) {
      suspendCancellableCoroutine { cont ->
        identifier
          .identifyPossibleLanguages(text)
          .addOnSuccessListener { identifiedList ->
            if (cont.isActive) {
              cont.resume(
                identifiedList.mapNotNull { item ->
                  val normalized =
                    LiveChatLanguageFormatter.normalizeLanguageCode(item.languageTag)
                      ?: return@mapNotNull null
                  TtsLanguageCandidate(languageTag = normalized, confidence = item.confidence)
                }
              )
            }
          }
          .addOnFailureListener { error ->
            Log.w(TAG, "ML Kit multi-language identification failed", error)
            if (cont.isActive) cont.resume(emptyList())
          }
          .addOnCanceledListener {
            if (cont.isActive) cont.resume(emptyList())
          }
      }
    }
  return candidates.orEmpty()
}

/**
 * Runs on-device ML Kit Language Identification on [text] and returns a normalized BCP-47 tag
 * (e.g., `"de-DE"`, `"en-US"`), or `null` if undetermined/unsupported/timed out.
 */
internal suspend fun LiveChatViewModel.identifyLanguageTagForSegment(text: String): String? {
  if (text.isBlank() || !TtsTextNormalizer.hasSpeakableContent(text)) return null
  val identifier = runCatching { languageIdentifierLazy.value }.getOrNull() ?: return null
  val rawTag =
    withTimeoutOrNull(LANGUAGE_ID_TIMEOUT_MS) {
      suspendCancellableCoroutine { cont ->
        identifier
          .identifyLanguage(text)
          .addOnSuccessListener { langTag ->
            if (cont.isActive) cont.resume(langTag)
          }
          .addOnFailureListener { error ->
            Log.w(TAG, "ML Kit language identification failed", error)
            if (cont.isActive) cont.resume(LanguageIdentifier.UNDETERMINED_LANGUAGE_TAG)
          }
          .addOnCanceledListener {
            if (cont.isActive) cont.resume(LanguageIdentifier.UNDETERMINED_LANGUAGE_TAG)
          }
      }
    }
  return LiveChatLanguageFormatter.normalizeLanguageCode(rawTag)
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
  data class Stream(
    val text: String,
    val displayOffsetHint: Int,
    val wordTimestampsRef: AtomicReference<List<TtsWordTimestamp>>,
    val pcmChannel: Channel<ByteArray>,
    val playbackDone: CompletableDeferred<Unit> = CompletableDeferred(),
  ) : LivePreparedTtsSegment

  data class Direct(
    val text: String,
    val displayOffsetHint: Int,
    val completionJob: Job,
  ) : LivePreparedTtsSegment

  /**
   * Synchronization barrier queued before switching TTS engines or languages so the consumer
   * drains all buffered PCM frames on [LiveChatPcmAudioPlayer] before the next engine speaks.
   */
  data class Drain(
    val done: CompletableDeferred<Unit> = CompletableDeferred(),
  ) : LivePreparedTtsSegment
}

/**
 * Whether the producer must wait for any in-flight playback (and drain buffered PCM audio) before
 * synthesizing and playing the next segment.
 */
internal fun shouldWaitForPriorPlaybackBeforeSegment(
  previousModelId: String?,
  nextModelId: String?,
  previousLanguageCode: String?,
  nextLanguageCode: String?,
): Boolean {
  val switchedModel = previousModelId != null && previousModelId != nextModelId
  val switchedLanguage =
    previousLanguageCode != null &&
      !previousLanguageCode.equals(nextLanguageCode, ignoreCase = true)
  return switchedModel || switchedLanguage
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
    modelId == TtsModelIdentifier.MEDIAPIPE_PHONON_31M ||
    modelId == TtsModelIdentifier.MEDIAPIPE_QWEN3_TTS_0_6B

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
          canonicalPrimaryLanguage(activeLang) == canonicalPrimaryLanguage(queued.languageCode)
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

/**
 * Suspending variant of [coalesceReadyAudioStreamSegments] that resolves the effective language of
 * each peeked segment via [resolveEffectiveLanguage] (e.g., ML Kit Language Identification +
 * [resolveLiveChatTtsConfig]) so adjacent chunks of the same language coalesce while language
 * boundaries remain intact and carry their already-identified [LiveChatTtsSegment.languageCode].
 */
internal suspend fun coalesceReadyAudioStreamSegmentsAsync(
  firstSegment: LiveChatTtsSegment,
  segmentChannel: ReceiveChannel<LiveChatTtsSegment>,
  maxChars: Int = MAX_COALESCED_AUDIO_STREAM_CHARS,
  resolveEffectiveLanguage: suspend (LiveChatTtsSegment) -> String?,
): Pair<String, LiveChatTtsSegment?> {
  val builder = StringBuilder(firstSegment.text.trim())
  val activeLang = firstSegment.languageCode
  while (true) {
    val queued = segmentChannel.tryReceive().getOrNull() ?: return builder.toString() to null
    val trimmed = queued.text.trim()
    if (trimmed.isBlank() || !TtsTextNormalizer.hasSpeakableContent(trimmed)) continue
    val queuedLang = queued.languageCode ?: resolveEffectiveLanguage(queued.copy(text = trimmed))
    val resolvedQueued = queued.copy(text = trimmed, languageCode = queuedLang)
    val sameLanguage =
      when {
        activeLang == null && queuedLang == null -> true
        activeLang != null && queuedLang != null ->
          canonicalPrimaryLanguage(activeLang) == canonicalPrimaryLanguage(queuedLang)
        else -> false
      }
    if (!sameLanguage) {
      return builder.toString() to resolvedQueued
    }
    if (builder.isEmpty()) {
      builder.append(trimmed)
    } else if (builder.length + 1 + trimmed.length <= maxChars) {
      builder.append(' ').append(trimmed)
    } else {
      return builder.toString() to resolvedQueued
    }
  }
}

private suspend fun LiveChatViewModel.tryPrepareAndroidNativeForLanguage(
  requestedLang: String,
  queueMode: TtsQueueMode,
): Pair<TtsService, TtsConfig>? {
  val systemService = ttsServiceProvider.serviceOrNull(forModelId = TtsModelIdentifier.ANDROID_NATIVE)
    ?: return null
  val systemSupported = systemService.availableModels.firstOrNull()?.supportedLanguages.orEmpty()
  val reqPrimary = canonicalPrimaryLanguage(requestedLang)
  val matchedTag =
    systemSupported.firstOrNull { it.equals(requestedLang, ignoreCase = true) }
      ?: systemSupported.firstOrNull { canonicalPrimaryLanguage(it) == reqPrimary }
      ?: if (systemSupported.isEmpty()) requestedLang else return null
  val systemLangConfig =
    TtsConfig(
      modelId = TtsModelIdentifier.ANDROID_NATIVE,
      languageCode = matchedTag,
      voiceId = null,
      queueMode = queueMode,
      useVoiceCommunication = true,
    )
  return try {
    val preparedSystem = prepareTtsServiceForConfig(systemLangConfig)
    Log.d(TAG, "Routing segment lang '$matchedTag' via Android Native TTS")
    preparedSystem to systemLangConfig
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Log.w(TAG, "Android Native TTS unavailable for '$matchedTag', falling back to default", e)
    null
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
        canonicalPrimaryLanguage(initialConfig.languageCode) ==
          canonicalPrimaryLanguage(requestedLang))

  // If the user's selected on-device engine (e.g., Kokoro or Phonon) doesn't support the target
  // language such as German (de-DE), try Android Native TTS for that foreign segment first.
  if (requestedLang != null && !selectedModelSupportsRequested) {
    tryPrepareAndroidNativeForLanguage(requestedLang, initialConfig.queueMode)?.let { return it }
  }

  // For engines that install language packs separately (such as ML Kit GenAI TTS), verify that
  // the resolved language pack is installed before attempting to warm/prepare it. If missing,
  // route via Android Native TTS or fall back cleanly to the default TTS language.
  val modelId = initialConfig.modelId
  val resolvedLangTag = initialConfig.languageCode
  if (modelId != null && !TtsModelIdentifier.isSystemEngine(modelId) && resolvedLangTag != null) {
    val model = speechSelectionUseCase.ttsModelFor(modelId)
    if (model != null && speechSelectionUseCase.installsLanguagePacksSeparately(model)) {
      val langCause =
        speechSelectionUseCase.resolveLanguageState(model, resolvedLangTag).toSpeechEngineErrorCause()
      if (langCause != null) {
        Log.w(
          TAG,
          "TTS language pack '$resolvedLangTag' not ready on '$modelId' ($langCause); falling back",
        )
        if (requestedLang != null) {
          tryPrepareAndroidNativeForLanguage(requestedLang, initialConfig.queueMode)?.let {
            return it
          }
        }
        val fallbackConfig =
          resolveLiveChatTtsConfig(TtsQueueMode.FLUSH, requestedLanguageCode = null)
        return prepareTtsServiceForConfig(fallbackConfig) to fallbackConfig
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
      tryPrepareAndroidNativeForLanguage(requestedLang, initialConfig.queueMode)?.let { return it }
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
  turnAsrLanguageHint: String? = null,
) = coroutineScope {
  val defaultTurnLang = resolveLiveChatTtsConfig(queueMode = TtsQueueMode.FLUSH).languageCode
  val languageSmoother =
    LiveChatTtsLanguageSmoother(
      asrLanguageHint = turnAsrLanguageHint,
      fallbackLanguageTag = defaultTurnLang,
    )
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
        var hasUnfinishedAudioStream = false
        val activeEngineJobs = CopyOnWriteArrayList<Job>()
        var pendingOverflowSegment: LiveChatTtsSegment? = null
        var cumulativeSpokenDisplayChars = 0

        suspend fun awaitActiveStreamDrain() {
          if (!hasUnfinishedAudioStream) return
          val drainDone = CompletableDeferred<Unit>()
          preparedQueue.send(LivePreparedTtsSegment.Drain(drainDone))
          drainDone.await()
          hasUnfinishedAudioStream = false
        }
        while (true) {
          val dequeuedSegment =
            pendingOverflowSegment?.also { pendingOverflowSegment = null }
              ?: sentenceChannel.receiveCatching().getOrNull()
              ?: break
          if (
            dequeuedSegment.text.isBlank() ||
              !TtsTextNormalizer.hasSpeakableContent(dequeuedSegment.text)
          ) {
            continue
          }
          val identifiedLang =
            dequeuedSegment.languageCode
              ?: languageSmoother.resolveNextSegmentLanguage(
                text = dequeuedSegment.text,
                candidates = identifyPossibleLanguagesForSegment(dequeuedSegment.text),
              )
          val rawSegment = dequeuedSegment.copy(languageCode = identifiedLang)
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
          val mustWaitForPriorPlayback =
            shouldWaitForPriorPlaybackBeforeSegment(
              previousModelId = previousSegmentModelId,
              nextModelId = baseConfig.modelId,
              previousLanguageCode = previousSegmentLanguageCode,
              nextLanguageCode = baseConfig.languageCode,
            )
          val canPipelineDirect =
            !mustWaitForPriorPlayback &&
              previousDirectModelId != null &&
              previousDirectModelId == baseConfig.modelId
          val config =
            if (canPipelineDirect) {
              baseConfig.copy(queueMode = TtsQueueMode.ADD)
            } else {
              baseConfig
            }
          val effectiveSegment =
            rawSegment.copy(languageCode = rawSegment.languageCode ?: baseConfig.languageCode)
          val sentence =
            if (shouldCoalesceAudioStream(baseConfig.modelId, service)) {
              val (coalesced, overflow) =
                coalesceReadyAudioStreamSegmentsAsync(
                  firstSegment = effectiveSegment,
                  segmentChannel = sentenceChannel,
                  maxChars = MAX_COALESCED_AUDIO_STREAM_CHARS,
                  resolveEffectiveLanguage = { queued ->
                    languageSmoother.resolveNextSegmentLanguage(
                      text = queued.text,
                      candidates = identifyPossibleLanguagesForSegment(queued.text),
                    )
                  },
                )
              pendingOverflowSegment = overflow
              coalesced
            } else {
              rawSegment.text
            }
          when {
            mustWaitForPriorPlayback -> {
              if (activeEngineJobs.isNotEmpty()) {
                for (priorJob in activeEngineJobs.toList()) {
                  priorJob.join()
                }
                activeEngineJobs.clear()
              }
              awaitActiveStreamDrain()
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
              hasUnfinishedAudioStream = true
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
              // Ensure any buffered PCM AudioTrack stream finishes playing before DirectPlayback
              // starts speaking on a separate engine.
              awaitActiveStreamDrain()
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
                          if (!playbackStarted && !TtsModelIdentifier.isSystemEngine(config.modelId)) {
                            val fallbackPair =
                              tryPrepareAndroidNativeForLanguage(
                                requestedLang = config.languageCode ?: DEFAULT_TTS_LANGUAGE_CODE,
                                queueMode = config.queueMode,
                              )
                            if (fallbackPair != null) {
                              val (fallbackService, fallbackConfig) = fallbackPair
                              val fallbackDirect =
                                runCatching { fallbackService.synthesize(sentence, fallbackConfig) }
                                  .getOrNull() as? TtsOutput.DirectPlayback
                              if (fallbackDirect != null) {
                                output = fallbackDirect
                                continue
                              }
                            }
                          }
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
        is LivePreparedTtsSegment.Drain -> {
          try {
            if (usedStreamingTrack) {
              pcmAudioPlayer.finishStream()
              usedStreamingTrack = false
            }
            scheduledStreamEntries.clear()
            activeStreamTrackGeneration.set(-1L)
            pcmAudioPlayer.stopAndFlush()
          } finally {
            prepared.done.complete(Unit)
          }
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
  pcmAudioPlayer.setAudioWrittenListener(null)
  activeTtsCaptureSessionId = null
  activeTtsCaptureTurnId = null
  ttsPcmClipBuffer.clear()
  ttsPlaybackEpoch.incrementAndGet()
  ttsChannel?.close()
  ttsChannel = null
  ttsPlaybackJob?.cancel()
  ttsPlaybackJob = null
  restoreTtsVolumeFromDuck()
  updateUiState {
    it.copy(
      isSpeakingTts = false,
      isTtsDucked = false,
      activeSpokenText = "",
      activeSpokenWordIndex = null,
      activeSpokenWordCharRange = null,
      activeSpokenOffsetHint = 0,
      replayingTurnId = null,
      replayingHistoryTurnId = null,
    )
  }
}

/**
 * Replays an active transcript turn aloud on the main Live Chat screen, preferring any recorded
 * 24 kHz PCM clip before falling back to live TTS synthesis so users can re-hear a turn cleanly.
 */
internal fun LiveChatViewModel.replayActiveTurnAudioOrSpeech(turnId: String) {
  val turn = uiState.value.turns.firstOrNull { it.id == turnId } ?: return
  if (uiState.value.replayingTurnId == turnId) {
    stopActiveTurnReplay()
    return
  }
  val text = turn.text.trim()
  val audioPath = turn.audioFilePath
  val sampleRateHz = turn.audioSampleRateHz

  postTtsEchoResetJob?.cancel()
  postTtsEchoResetJob = null
  restoreTtsVolumeFromDuck()
  ttsPlaybackEpoch.incrementAndGet()
  val previousJob = ttsPlaybackJob
  val previousStopJob = ttsStopJob
  acousticBargeInDetector.reset()

  if (!audioPath.isNullOrBlank() && sampleRateHz == LIVE_TTS_SAMPLE_RATE_HZ) {
    val replayEpoch = ttsPlaybackEpoch.get()
    val wasLiveActive = uiState.value.isLiveSessionActive
    if (!wasLiveActive) {
      audioSessionController.activate()
    }
    pcmAudioPlayer.setAudioWrittenListener(null)
    pcmAudioPlayer.setPlaybackSpeed(uiState.value.ttsSpeed)
    pcmAudioPlayer.requestStopAndFlushImmediately()
    updateUiState {
      it.copy(
        replayingTurnId = turnId,
        replayingHistoryTurnId = null,
        isSpeakingTts = true,
        activeSpokenText = text,
        activeSpokenWordIndex = null,
        activeSpokenWordCharRange = null,
        activeSpokenOffsetHint = 0,
      )
    }
    ttsPlaybackJob =
      viewModelScope.launch(ioDispatcher) {
        previousJob?.cancelAndJoin()
        previousStopJob?.join()
        stopTtsEnginesAndFlushAudio()
        val pcmBytes = loadHistoryAudio(audioPath)
        if (pcmBytes == null || pcmBytes.size < 2) {
          if (ttsPlaybackEpoch.get() == replayEpoch && text.isNotEmpty()) {
            replayTurnViaTts(turnId = turnId, rawText = text, isHistoryReplay = false)
          }
          return@launch
        }
        try {
          audioSessionController.updateAudioRoute()
          val chunkSize = 4096
          val pcmFlow = flow {
            var offset = 0
            while (offset < pcmBytes.size) {
              val end = minOf(offset + chunkSize, pcmBytes.size)
              emit(pcmBytes.copyOfRange(offset, end))
              offset = end
            }
          }
          val wroteAny = pcmAudioPlayer.playStream(pcmFlow = pcmFlow, shouldFlushOnEnd = { true })
          if (wroteAny) {
            pcmAudioPlayer.finishStream()
          }
        } catch (e: CancellationException) {
          throw e
        } finally {
          if (ttsPlaybackEpoch.get() == replayEpoch) {
            withContext(NonCancellable) {
              LiveChatEchoCancellationBridge.onTtsPlaybackStopped()
              pcmAudioPlayer.stopAndFlush()
              lastTtsEndedAtMs = SystemClock.elapsedRealtime()
              restoreTtsVolumeFromDuck()
              updateUiState {
                it.copy(
                  isSpeakingTts = false,
                  isTtsDucked = false,
                  activeSpokenText = "",
                  activeSpokenWordIndex = null,
                  activeSpokenWordCharRange = null,
                  activeSpokenOffsetHint = 0,
                  replayingTurnId = null,
                )
              }
              onTtsPlaybackFinished(replayEpoch)
            }
          }
        }
      }
    return
  }

  if (text.isEmpty()) return
  replayTurnViaTts(turnId = turnId, rawText = text, isHistoryReplay = false)
}

private fun LiveChatViewModel.replayTurnViaTts(
  turnId: String,
  rawText: String,
  isHistoryReplay: Boolean,
) {
  val consumed =
    LiveChatLanguageFormatter.consumeStreamingSegments(
      unconsumedRaw = rawText,
      maxUnpunctuatedChars = Int.MAX_VALUE,
      isFinal = true,
    )
  if (consumed.segments.isEmpty()) return
  audioSessionController.activate()
  startStreamingTts(captureSessionId = null, captureTurnId = null)
  updateUiState {
    it.copy(
      replayingTurnId = if (isHistoryReplay) null else turnId,
      replayingHistoryTurnId = if (isHistoryReplay) turnId else null,
    )
  }
  for (segment in consumed.segments) {
    enqueueTtsSegment(segment)
  }
  finishStreamingTts()
}

internal fun LiveChatViewModel.stopActiveTurnReplay() {
  if (uiState.value.replayingTurnId == null) return
  stopTtsPlayback()
  if (!uiState.value.isLiveSessionActive && !uiState.value.isRunningInference) {
    audioSessionController.deactivate()
  }
}

/**
 * Replays a saved history message's spoken audio via the configured TTS engine (used when a
 * message has no pre-recorded PCM file, e.g., Android System TTS / ML Kit TTS replies).
 */
internal fun LiveChatViewModel.replayHistoryTurnSpeech(turnId: String, rawText: String) {
  val text = rawText.trim()
  if (text.isEmpty()) return
  if (uiState.value.replayingHistoryTurnId == turnId) {
    stopHistorySpeechReplay()
    return
  }
  val state = uiState.value
  if (state.isLiveSessionActive) {
    pauseLiveSession()
  } else if (state.isRunningInference || state.isSpeakingTts) {
    stopTtsPlayback()
  }
  replayTurnViaTts(turnId = turnId, rawText = text, isHistoryReplay = true)
}

internal fun LiveChatViewModel.stopHistorySpeechReplay() {
  if (uiState.value.replayingHistoryTurnId == null) return
  stopTtsPlayback()
  if (!uiState.value.isLiveSessionActive) {
    audioSessionController.deactivate()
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
