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
import com.google.ai.edge.gallery.services.tts.sopro.SoproCoreEngine
import com.google.ai.edge.gallery.services.tts.sopro.SoproSpTokenizer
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "AGSoproTtsEngine"

private val SOPRO_DEFAULT_VOICES = listOf("demo_voice")

/**
 * On-device neural [TtsService] running `litert-community/sopro-v2-turbo` via LiteRT
 * `CompiledModel` across English, European Portuguese, French, and German, streaming 24 kHz
 * 16-bit mono PCM.
 */
class SoproTtsEngine(
  private val context: Context,
  private val ioDispatcher: CoroutineDispatcher = DEFAULT_ENGINE_DISPATCHER,
) : TtsService {

  private class PreparedSopro(
    val dirPath: String,
    val stamp: Long,
    val env: Environment,
    val core: SoproCoreEngine,
    @Volatile var defaultLanguageCode: String = DEFAULT_TTS_LANGUAGE_CODE,
  )

  private val prepareMutex = Mutex()
  private val stateLock = Any()
  private val inFlightJobs = mutableSetOf<Job>()
  private val activeSynthesisJobs = mutableSetOf<Job>()
  private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

  @Volatile private var prepared: PreparedSopro? = null
  @Volatile private var activeCancelFlag: AtomicBoolean? = null

  private val _status = MutableStateFlow<TtsServiceStatus>(TtsServiceStatus.NotDownloaded)
  override val status: StateFlow<TtsServiceStatus> = _status.asStateFlow()

  override val servedModelIds: Set<String> = setOf(TtsModelIdentifier.SOPRO_V2_TURBO)

  override val holdsNativeWeights: Boolean = true

  override val availableModels: List<TtsModelMetadata>
    get() {
      val model = TtsModelRegistry.model(TtsModelIdentifier.SOPRO_V2_TURBO)
      val profile = model?.ttsProfile
      val voices = profile?.voices?.map { it.id }.orEmpty().ifEmpty { SOPRO_DEFAULT_VOICES }
      val profileVoices = profile?.voices.orEmpty().associateBy { it.id }
      val descriptions =
        voices.associateWith { id ->
          profileVoices[id]?.displayName?.takeIf { it.isNotBlank() } ?: "Demo Voice (CC0)"
        }
      return listOf(
        TtsModelMetadata(
          modelId = TtsModelIdentifier.SOPRO_V2_TURBO,
          displayName = model?.displayName?.ifEmpty { model.name } ?: "Sopro v2 Turbo (LiteRT)",
          engineType = TtsEngineType.SOPRO_LITERT,
          supportedLanguages =
            profile?.languages.orEmpty().ifEmpty { SoproSpTokenizer.SUPPORTED_BCP47_LANGUAGES },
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
    if (modelId.isEmpty() || modelId == TtsModelIdentifier.SOPRO_V2_TURBO) {
      release()
    }
  }

  override fun isModelLoaded(modelId: String?): Boolean {
    if (!status.value.isEngineLoaded) return false
    if (!modelId.isNullOrEmpty() && modelId != TtsModelIdentifier.SOPRO_V2_TURBO) return false
    return synchronized(stateLock) { prepared != null }
  }

  override suspend fun prepare(config: TtsConfig) {
    val callerJob = currentCoroutineContext()[Job]
    callerJob?.let { synchronized(stateLock) { inFlightJobs.add(it) } }
    try {
      prepareMutex.withLock {
        val modelId = config.modelId?.takeIf { it.isNotEmpty() } ?: TtsModelIdentifier.SOPRO_V2_TURBO
        if (modelId != TtsModelIdentifier.SOPRO_V2_TURBO) {
          val err = TtsServiceError.ModelNotFound(modelId)
          _status.value = TtsServiceStatus.Failed(err)
          throw err
        }
        val dir = withContext(ioDispatcher) { resolveVerifiedDir() }
        if (dir == null) {
          releasePreparedLocked()
          _status.value = TtsServiceStatus.NotDownloaded
          throw TtsServiceError.ModelNotFound(TtsModelIdentifier.SOPRO_V2_TURBO)
        }
        val arFile = File(dir, "sopro_ar_merged_r6_int8.tflite")
        val stamp = arFile.lastModified() xor arFile.length()
        val resolvedLang = config.languageCode?.takeIf { it.isNotBlank() }
        val current = prepared
        if (current != null && current.dirPath == dir.absolutePath && current.stamp == stamp) {
          if (resolvedLang != null) current.defaultLanguageCode = resolvedLang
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
                val core = SoproCoreEngine(dir = dir, env = env)
                PreparedSopro(
                  dirPath = dir.absolutePath,
                  stamp = stamp,
                  env = env,
                  core = core,
                  defaultLanguageCode = resolvedLang ?: DEFAULT_TTS_LANGUAGE_CODE,
                )
              } catch (t: Throwable) {
                runCatching { env.close() }
                throw t
              }
            }.also { synchronized(stateLock) { prepared = it } }
          Log.i(TAG, "Prepared Sopro v2 Turbo from ${loaded.dirPath}")
          _status.value = TtsServiceStatus.Ready
        } catch (e: CancellationException) {
          withContext(NonCancellable) { releasePreparedLocked() }
          _status.value = TtsServiceStatus.Downloaded
          throw e
        } catch (t: Throwable) {
          Log.e(TAG, "Failed to initialize Sopro v2 Turbo", t)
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
            "SoproTtsEngine is not prepared; call prepare() before synthesize()."
          )
        }
      )
    val languageCode = config?.languageCode?.takeIf { it.isNotBlank() } ?: loaded.defaultLanguageCode

    val pcmFlow =
      channelFlow {
          val collectorJob = currentCoroutineContext()[Job]
          val cancelledFlag = AtomicBoolean(false)
          synchronized(stateLock) {
            if (prepared !== loaded) {
              throw TtsServiceError.EngineUnavailable("SoproTtsEngine was released.")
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
                throw TtsServiceError.EngineUnavailable("SoproTtsEngine was released.")
              }
              _status.value = TtsServiceStatus.Synthesizing
              val resampler = StreamingAudioResampler(24_000, 24_000)
              val clauses = splitTextIntoBoundedClauses(clean, maxChars = 180)
              for (clause in clauses) {
                currentCoroutineContext().ensureActive()
                if (cancelledFlag.get()) throw CancellationException("Sopro TTS stopped")
                loaded.core.synthesize(
                  text = clause,
                  languageCode = languageCode,
                  onPcm = { floatChunk ->
                    val bytes = resampler.processChunk(floatChunk)
                    if (bytes.isNotEmpty()) trySend(bytes)
                  },
                  cancelled = { cancelledFlag.get() },
                )
              }
              val tail = resampler.flush()
              if (tail.isNotEmpty()) trySend(tail)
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
        .buffer(Channel.UNLIMITED)
        .flowOn(ioDispatcher)

    return TtsOutput.AudioStream(flow = pcmFlow)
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
      modelId = TtsModelIdentifier.SOPRO_V2_TURBO,
      requiredFiles = SoproCoreEngine.REQUIRED_FILES,
    )

  companion object {
    private val DEFAULT_ENGINE_DISPATCHER =
      Executors.newSingleThreadExecutor { r ->
        Thread(r, "sopro-tts-engine").apply { priority = Thread.NORM_PRIORITY }
      }.asCoroutineDispatcher()
  }
}
