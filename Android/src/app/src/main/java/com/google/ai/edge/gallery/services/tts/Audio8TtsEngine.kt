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

package com.google.ai.edge.gallery.services.tts

import android.content.Context
import android.util.Log
import com.google.ai.edge.gallery.services.tts.audio8.Audio8CoreEngine
import com.google.ai.edge.gallery.services.tts.audio8.Audio8PromptConstants
import com.google.ai.edge.litert.Environment
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "AGAudio8TtsEngine"

private val AUDIO8_DEFAULT_VOICES =
  listOf("default", "en_librispeech_1272", "ja_funasr_example")

private val AUDIO8_VOICE_DESCRIPTIONS =
  mapOf(
    "default" to "Default (Neutral)",
    "en_librispeech_1272" to "LibriSpeech 1272 (English)",
    "ja_funasr_example" to "FunASR Sample (Japanese)",
  )

/**
 * On-device neural [TtsService] running `litert-community/Audio8-TTS-Realistic-0.6b` via LiteRT
 * `CompiledModel` across 23 languages and streaming 24 kHz 16-bit mono PCM.
 */
class Audio8TtsEngine(
  private val context: Context,
  private val ioDispatcher: CoroutineDispatcher = DEFAULT_ENGINE_DISPATCHER,
) : TtsService {

  private class PreparedAudio8(
    val dirPath: String,
    val stamp: Long,
    val env: Environment,
    val core: Audio8CoreEngine,
    @Volatile var defaultVoiceId: String = "default",
  )

  private val prepareMutex = Mutex()
  private val stateLock = Any()
  private val inFlightJobs = mutableSetOf<Job>()
  private val activeSynthesisJobs = mutableSetOf<Job>()
  private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

  @Volatile private var prepared: PreparedAudio8? = null
  @Volatile private var activeCancelFlag: AtomicBoolean? = null

  private val _status = MutableStateFlow<TtsServiceStatus>(TtsServiceStatus.NotDownloaded)
  override val status: StateFlow<TtsServiceStatus> = _status.asStateFlow()

  override val servedModelIds: Set<String> = setOf(TtsModelIdentifier.AUDIO8_TTS_REALISTIC_0_6B)

  override val holdsNativeWeights: Boolean = true

  override val availableModels: List<TtsModelMetadata>
    get() {
      val model = TtsModelRegistry.model(TtsModelIdentifier.AUDIO8_TTS_REALISTIC_0_6B)
      val profile = model?.ttsProfile
      val voices = profile?.voices?.map { it.id }.orEmpty().ifEmpty { AUDIO8_DEFAULT_VOICES }
      val profileVoices = profile?.voices.orEmpty().associateBy { it.id }
      val descriptions =
        voices.associateWith { id ->
          profileVoices[id]?.displayName?.takeIf { it.isNotBlank() }
            ?: AUDIO8_VOICE_DESCRIPTIONS[id]
            ?: id
        }
      return listOf(
        TtsModelMetadata(
          modelId = TtsModelIdentifier.AUDIO8_TTS_REALISTIC_0_6B,
          displayName = model?.displayName?.ifEmpty { model.name } ?: "Audio8 TTS 0.6B (LiteRT)",
          engineType = TtsEngineType.AUDIO8_LITERT,
          supportedLanguages =
            profile?.languages.orEmpty().ifEmpty { Audio8PromptConstants.SUPPORTED_BCP47_LANGUAGES },
          availableVoices = voices,
          voiceDescriptions = descriptions,
          voiceLocales = emptyMap(),
        )
      )
    }

  override suspend fun checkModelAvailability(modelId: String): TtsModelAvailability {
    val dir = withContext(ioDispatcher) { resolveVerifiedDir() }
    if (dir == null) {
      _status.value = TtsServiceStatus.NotDownloaded
      return TtsModelAvailability.NotDownloaded
    }
    if (_status.value is TtsServiceStatus.NotDownloaded) {
      _status.value = TtsServiceStatus.Downloaded
    }
    return TtsModelAvailability.Downloaded
  }

  override fun downloadModel(modelId: String, expectedTotalBytes: Long): Flow<TtsDownloadProgress> =
    flow {
      if (resolveVerifiedDir() == null) {
        throw TtsServiceError.UnsupportedOperation(
          "$modelId is downloaded from the model allowlist by Model Manager."
        )
      }
      emit(TtsDownloadProgress(downloadedBytes = expectedTotalBytes, totalBytes = expectedTotalBytes))
    }

  override suspend fun deleteModel(modelId: String) {
    if (modelId.isEmpty() || modelId == TtsModelIdentifier.AUDIO8_TTS_REALISTIC_0_6B) {
      release()
    }
  }

  override fun isModelLoaded(modelId: String?): Boolean {
    if (!status.value.isEngineLoaded) return false
    if (!modelId.isNullOrEmpty() && modelId != TtsModelIdentifier.AUDIO8_TTS_REALISTIC_0_6B) {
      return false
    }
    return synchronized(stateLock) { prepared != null }
  }

  override suspend fun prepare(config: TtsConfig) {
    val callerJob = currentCoroutineContext()[Job]
    callerJob?.let { synchronized(stateLock) { inFlightJobs.add(it) } }
    try {
      prepareMutex.withLock {
        val modelId =
          config.modelId?.takeIf { it.isNotEmpty() } ?: TtsModelIdentifier.AUDIO8_TTS_REALISTIC_0_6B
        if (modelId != TtsModelIdentifier.AUDIO8_TTS_REALISTIC_0_6B) {
          val err = TtsServiceError.ModelNotFound(modelId)
          _status.value = TtsServiceStatus.Failed(err)
          throw err
        }
        val dir = withContext(ioDispatcher) { resolveVerifiedDir() }
        if (dir == null) {
          releasePreparedLocked()
          _status.value = TtsServiceStatus.NotDownloaded
          throw TtsServiceError.ModelNotFound(TtsModelIdentifier.AUDIO8_TTS_REALISTIC_0_6B)
        }
        val slowFile = File(dir, Audio8CoreEngine.SLOW)
        val stamp = slowFile.lastModified() xor slowFile.length()
        val resolvedVoice = config.voiceId?.takeIf { it in AUDIO8_DEFAULT_VOICES }
        val current = prepared
        if (current != null && current.dirPath == dir.absolutePath && current.stamp == stamp) {
          if (resolvedVoice != null) current.defaultVoiceId = resolvedVoice
          if (_status.value !is TtsServiceStatus.Synthesizing) _status.value = TtsServiceStatus.Ready
          return
        }

        releasePreparedLocked()
        _status.value = TtsServiceStatus.Initializing
        try {
          val loaded =
            withContext(ioDispatcher) {
              val env = Environment.create()
              try {
                val core = Audio8CoreEngine(dir = dir, env = env)
                PreparedAudio8(
                  dirPath = dir.absolutePath,
                  stamp = stamp,
                  env = env,
                  core = core,
                  defaultVoiceId = resolvedVoice ?: "default",
                )
              } catch (t: Throwable) {
                runCatching { env.close() }
                throw t
              }
            }.also { synchronized(stateLock) { prepared = it } }
          Log.i(TAG, "Prepared Audio8-TTS from ${loaded.dirPath}")
          _status.value = TtsServiceStatus.Ready
        } catch (e: CancellationException) {
          withContext(NonCancellable) { releasePreparedLocked() }
          _status.value = TtsServiceStatus.Downloaded
          throw e
        } catch (t: Throwable) {
          Log.e(TAG, "Failed to initialize Audio8-TTS", t)
          withContext(NonCancellable) { releasePreparedLocked() }
          _status.value = TtsServiceStatus.Failed(t)
          throw TtsServiceError.EngineUnavailable(t.message ?: t.javaClass.simpleName)
        }
      }
    } finally {
      callerJob?.let { synchronized(stateLock) { inFlightJobs.remove(it) } }
    }
  }

  override fun synthesize(text: String, config: TtsConfig?): TtsOutput {
    val clean = text.trim()
    if (clean.isEmpty()) return TtsOutput.AudioStream(emptyFlow())
    val loaded = prepared
      ?: return TtsOutput.AudioStream(
        flow {
          throw TtsServiceError.EngineUnavailable(
            "Audio8TtsEngine is not prepared; call prepare() before synthesize()."
          )
        }
      )
    val requestedVoice = config?.voiceId?.takeIf { it in AUDIO8_DEFAULT_VOICES } ?: loaded.defaultVoiceId
    val engineVoice = if (requestedVoice == "default") null else requestedVoice

    val pcmFlow =
      flow {
          val collectorJob = currentCoroutineContext()[Job]
          val cancelledFlag = AtomicBoolean(false)
          synchronized(stateLock) {
            if (prepared !== loaded) {
              throw TtsServiceError.EngineUnavailable("Audio8TtsEngine was released.")
            }
            activeCancelFlag = cancelledFlag
            collectorJob?.let {
              inFlightJobs.add(it)
              activeSynthesisJobs.add(it)
            }
          }
          try {
            prepareMutex.withLock {
              if (prepared !== loaded) {
                throw TtsServiceError.EngineUnavailable("Audio8TtsEngine was released.")
              }
              _status.value = TtsServiceStatus.Synthesizing
              val resampler = StreamingAudioResampler(Audio8CoreEngine.SR, 24_000)
              val rawClauses = splitTextIntoBoundedClauses(clean, maxChars = 140)
              val clauses = splitByTokenBudget(loaded.core, rawClauses)
              for (clause in clauses) {
                currentCoroutineContext().ensureActive()
                if (cancelledFlag.get()) throw CancellationException("Audio8 TTS stopped")
                val wav =
                  loaded.core.synthesize(
                    text = clause,
                    voiceId = engineVoice,
                    cancelled = { cancelledFlag.get() },
                  )
                if (wav.isNotEmpty()) {
                  val bytes = resampler.processChunk(wav)
                  if (bytes.isNotEmpty()) emit(bytes)
                }
              }
              val tail = resampler.flush()
              if (tail.isNotEmpty()) emit(tail)
            }
          } finally {
            synchronized(stateLock) {
              if (activeCancelFlag === cancelledFlag) activeCancelFlag = null
              collectorJob?.let {
                inFlightJobs.remove(it)
                activeSynthesisJobs.remove(it)
              }
            }
            if (_status.value is TtsServiceStatus.Synthesizing) {
              _status.value = if (prepared != null) TtsServiceStatus.Ready else TtsServiceStatus.Downloaded
            }
          }
        }
        .flowOn(ioDispatcher)

    return TtsOutput.AudioStream(flow = pcmFlow)
  }

  private fun splitByTokenBudget(core: Audio8CoreEngine, clauses: List<String>): List<String> {
    val out = ArrayList<String>(clauses.size)
    for (clause in clauses) {
      if (core.countTokens(clause) <= Audio8PromptConstants.MAX_TEXT_TOKENS) {
        out.add(clause)
        continue
      }
      val words = clause.split(Regex("\\s+")).filter { it.isNotEmpty() }
      if (words.size <= 1) {
        // Long CJK / spaceless string: split by characters safely under token budget.
        var start = 0
        while (start < clause.length) {
          var end = minOf(clause.length, start + 24)
          while (end > start + 4 && core.countTokens(clause.substring(start, end)) > Audio8PromptConstants.MAX_TEXT_TOKENS) {
            end -= 4
          }
          out.add(clause.substring(start, end))
          start = end
        }
      } else {
        val sb = StringBuilder()
        for (w in words) {
          val candidate = if (sb.isEmpty()) w else "$sb $w"
          if (core.countTokens(candidate) > Audio8PromptConstants.MAX_TEXT_TOKENS && sb.isNotEmpty()) {
            out.add(sb.toString())
            sb.setLength(0)
            sb.append(w)
          } else {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(w)
          }
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
      }
    }
    return out
  }

  override fun pause() {}

  override fun resume() {}

  override fun stop() {
    cancel()
  }

  override fun cancel() {
    activeCancelFlag?.set(true)
    val jobs = synchronized(stateLock) { activeSynthesisJobs.toList() }
    jobs.forEach { it.cancel() }
    if (_status.value is TtsServiceStatus.Synthesizing) {
      _status.value = TtsServiceStatus.Ready
    }
  }

  override suspend fun release() {
    cancel()
    val jobs = synchronized(stateLock) { inFlightJobs.toList() }
    jobs.forEach { it.cancel() }
    prepareMutex.withLock {
      releasePreparedLocked()
      val available = withContext(ioDispatcher) { resolveVerifiedDir() != null }
      _status.value = if (available) TtsServiceStatus.Downloaded else TtsServiceStatus.NotDownloaded
    }
  }

  override fun destroy() {
    cancel()
    val jobs = synchronized(stateLock) { inFlightJobs.toList() }
    jobs.forEach { it.cancel() }
    teardownScope.launch(start = CoroutineStart.UNDISPATCHED) { release() }
  }

  private suspend fun releasePreparedLocked() {
    val current = synchronized(stateLock) { prepared.also { prepared = null } } ?: return
    withContext(ioDispatcher + NonCancellable) {
      runCatching { current.core.close() }
      runCatching { current.env.close() }
    }
  }

  private fun resolveVerifiedDir(): File? =
    resolveVerifiedTtsModelDir(
      context = context,
      modelId = TtsModelIdentifier.AUDIO8_TTS_REALISTIC_0_6B,
      requiredFiles = Audio8CoreEngine.REQUIRED_FILES,
    )

  companion object {
    private val DEFAULT_ENGINE_DISPATCHER =
      Executors.newSingleThreadExecutor { r ->
        Thread(r, "audio8-tts-engine").apply { priority = Thread.NORM_PRIORITY }
      }.asCoroutineDispatcher()
  }
}
