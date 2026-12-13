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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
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

internal fun LiveChatViewModel.resolveLiveChatTtsConfig(queueMode: TtsQueueMode): TtsConfig {
  val modelId = selectedTtsModelID.value
  val savedVoice = ttsSettingsRepository.selectedTtsVoice.value
  val voiceId =
    savedVoice.takeIf {
      it.isNotBlank() && it != TtsSettingsRepository.DEFAULT_SYSTEM_VOICE
    }
  val savedLang = ttsSettingsRepository.selectedLanguageCode.value.trim()
  val service = ttsServiceProvider.serviceOrNull(forModelId = modelId)
  val supportedTags =
    speechSelectionUseCase.ttsModelFor(modelId)?.let { speechSelectionUseCase.supportedLanguageCodes(it) }
      ?: service?.availableModels?.find { it.modelId == modelId }?.supportedLanguages.orEmpty()
  val resolvedLang =
    when {
      savedLang.isNotEmpty() -> savedLang
      TtsModelIdentifier.isSystemEngine(modelId) -> null
      supportedTags.isNotEmpty() ->
        supportedTags.firstOrNull { it.equals(DEFAULT_TTS_LANGUAGE_CODE, ignoreCase = true) }
          ?: supportedTags.first()
      else -> DEFAULT_TTS_LANGUAGE_CODE
    }
  return TtsConfig(
    modelId = modelId,
    languageCode = resolvedLang,
    voiceId = voiceId,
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
  val channel = Channel<String>(capacity = 64)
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
              )
            }
            onTtsPlaybackFinished(playbackEpoch)
          }
        }
      }
    }
}

internal fun LiveChatViewModel.enqueueTtsSentence(sentenceText: String) {
  val clean = TtsTextNormalizer.cleanMarkdownForSpeech(sentenceText, stripEmojis = true)
  if (clean.isBlank() || !TtsTextNormalizer.hasSpeakableContent(clean)) return
  ttsChannel?.trySend(clean)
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

  data class Stream(
    override val text: String,
    val pcmChannel: Channel<ByteArray>,
    val playbackDone: CompletableDeferred<Unit> = CompletableDeferred(),
  ) : LivePreparedTtsSegment

  data class Direct(
    override val text: String,
    val completionJob: Job,
  ) : LivePreparedTtsSegment
}

private fun shouldCoalesceAudioStream(modelId: String?, service: TtsService): Boolean =
  service is MediaPipeTtsEngine ||
    modelId == TtsModelIdentifier.MEDIAPIPE_POCKET_TTS_100M ||
    modelId == TtsModelIdentifier.MEDIAPIPE_KOKORO_82M ||
    modelId == TtsModelIdentifier.MEDIAPIPE_PHONON_31M

/**
 * Combines [firstSentence] with any already-queued speakable items waiting in [sentenceChannel] up
 * to [maxChars] without suspending. Returns `(coalescedText, overflowSentenceOrNull)`.
 */
internal fun coalesceReadyAudioStreamSentences(
  firstSentence: String,
  sentenceChannel: ReceiveChannel<String>,
  maxChars: Int = MAX_COALESCED_AUDIO_STREAM_CHARS,
): Pair<String, String?> {
  val builder = StringBuilder(firstSentence.trim())
  while (true) {
    val queued = sentenceChannel.tryReceive().getOrNull() ?: return builder.toString() to null
    val trimmed = queued.trim()
    if (trimmed.isBlank() || !TtsTextNormalizer.hasSpeakableContent(trimmed)) continue
    if (builder.isEmpty()) {
      builder.append(trimmed)
    } else if (builder.length + 1 + trimmed.length <= maxChars) {
      builder.append(' ').append(trimmed)
    } else {
      return builder.toString() to trimmed
    }
  }
}

private suspend fun LiveChatViewModel.streamLiveChatTtsSentences(
  sentenceChannel: ReceiveChannel<String>,
  playbackEpoch: Long,
) = coroutineScope {
  val preparedQueue = Channel<LivePreparedTtsSegment>(capacity = Channel.UNLIMITED)
  val replyPlayedAudio = AtomicBoolean(false)
  val firstReplyFailure = AtomicReference<Exception?>(null)
  val reconnects = TtsServiceReconnects()
  val markedSpeaking = AtomicBoolean(false)

  fun markSpeakingStarted(sentenceText: String) {
    if (ttsPlaybackEpoch.get() != playbackEpoch) return
    appendRecentSpokenTtsText(sentenceText)
    val firstStart = markedSpeaking.compareAndSet(false, true)
    updateUiState { state ->
      state.copy(
        isSpeakingTts = true,
        activeSpokenText = sentenceText,
        phase =
          if (firstStart && state.isLiveSessionActive && state.phase != LiveChatPhase.PAUSED) {
            LiveChatPhase.SPEAKING
          } else {
            state.phase
          },
      )
    }
  }

  val producerJob =
    launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        var previousSegmentModelId: String? = null
        var previousDirectModelId: String? = null
        var previousDirectStarted: Deferred<Unit>? = null
        val activeEngineJobs = CopyOnWriteArrayList<Job>()
        var pendingOverflowSentence: String? = null
        while (true) {
          val rawNext =
            pendingOverflowSentence?.also { pendingOverflowSentence = null }
              ?: sentenceChannel.receiveCatching().getOrNull()
              ?: break
          if (rawNext.isBlank() || !TtsTextNormalizer.hasSpeakableContent(rawNext)) continue
          val baseConfig = resolveLiveChatTtsConfig(TtsQueueMode.FLUSH)
          val canPipelineDirect =
            previousDirectModelId != null && previousDirectModelId == baseConfig.modelId
          val config =
            if (canPipelineDirect) {
              baseConfig.copy(queueMode = TtsQueueMode.ADD)
            } else {
              baseConfig
            }
          val switchedModel =
            previousSegmentModelId != null && previousSegmentModelId != config.modelId
          val service =
            try {
              try {
                prepareTtsServiceForConfig(baseConfig)
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                if (e is TtsServiceError.ModelNotFound) throw e
                prepareTtsServiceForConfig(baseConfig, forceReprepare = true)
              }
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              firstReplyFailure.compareAndSet(null, e)
              continue
            }
          val sentence =
            if (shouldCoalesceAudioStream(baseConfig.modelId, service)) {
              val (coalesced, overflow) =
                coalesceReadyAudioStreamSentences(
                  firstSentence = rawNext,
                  sentenceChannel = sentenceChannel,
                  maxChars = MAX_COALESCED_AUDIO_STREAM_CHARS,
                )
              pendingOverflowSentence = overflow
              coalesced
            } else {
              rawNext
            }
          when {
            switchedModel && activeEngineJobs.isNotEmpty() -> {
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
              preparedQueue.trySend(
                LivePreparedTtsSegment.Stream(
                  text = sentence,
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
                            collectDirectPlayback(
                              output = direct,
                              onStarted = {
                                playbackStarted = true
                                LiveChatEchoCancellationBridge.setDirectPlaybackActive(true)
                                started.complete(Unit)
                                markSpeakingStarted(sentence)
                              },
                            )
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
                LivePreparedTtsSegment.Direct(text = sentence, completionJob = completionJob)
              )
            }
          }
        }
      } finally {
        preparedQueue.close()
      }
    }

  var usedStreamingTrack = false
  var peekedPrepared: LivePreparedTtsSegment? = null
  while (true) {
    val prepared =
      peekedPrepared?.also { peekedPrepared = null }
        ?: preparedQueue.receiveCatching().getOrNull()
        ?: break
    when (prepared) {
      is LivePreparedTtsSegment.Stream -> {
        markSpeakingStarted(prepared.text)
        try {
          val wroteAudio =
            pcmAudioPlayer.playStream(
              pcmFlow = prepared.pcmChannel.receiveAsFlow(),
              shouldFlushOnEnd = {
                val next = peekedPrepared ?: preparedQueue.tryReceive().getOrNull().also { peekedPrepared = it }
                next !is LivePreparedTtsSegment.Stream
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
