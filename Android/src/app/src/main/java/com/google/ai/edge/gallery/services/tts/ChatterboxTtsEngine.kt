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
import com.google.ai.edge.gallery.services.tts.chatterbox.ChatterboxCoreEngine
import com.google.ai.edge.gallery.services.tts.chatterbox.ChatterboxTextTokenizer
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

private const val TAG = "AGChatterboxTtsEngine"

private val CHATTERBOX_DEFAULT_VOICES = listOf("default")

/**
 * On-device neural [TtsService] running `onnx-community/chatterbox-multilingual-ONNX` on
 * `onnxruntime-android` across 23 languages, resampling 24 kHz float samples to
 * [TtsAudioStreamFormat.STANDARD_24KHZ_MONO].
 */
class ChatterboxTtsEngine(
  private val context: Context,
  private val ioDispatcher: CoroutineDispatcher = DEFAULT_ENGINE_DISPATCHER,
) : TtsService {

  private class PreparedChatterbox(
    val dirPath: String,
    val stamp: Long,
    val core: ChatterboxCoreEngine,
    @Volatile var defaultLanguageCode: String = DEFAULT_TTS_LANGUAGE_CODE,
  )

  private val prepareMutex = Mutex()
  private val stateLock = Any()
  private val inFlightJobs = mutableSetOf<Job>()
  private val activeSynthesisJobs = mutableSetOf<Job>()
  private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

  @Volatile private var prepared: PreparedChatterbox? = null
  @Volatile private var activeCancelFlag: AtomicBoolean? = null

  private val _status = MutableStateFlow<TtsServiceStatus>(TtsServiceStatus.NotDownloaded)
  override val status: StateFlow<TtsServiceStatus> = _status.asStateFlow()

  override val servedModelIds: Set<String> = setOf(TtsModelIdentifier.CHATTERBOX_MULTILINGUAL_ONNX)

  override val holdsNativeWeights: Boolean = true

  override val availableModels: List<TtsModelMetadata>
    get() {
      val model = TtsModelRegistry.model(TtsModelIdentifier.CHATTERBOX_MULTILINGUAL_ONNX)
      val profile = model?.ttsProfile
      val voices = profile?.voices?.map { it.id }.orEmpty().ifEmpty { CHATTERBOX_DEFAULT_VOICES }
      val profileVoices = profile?.voices.orEmpty().associateBy { it.id }
      val descriptions =
        voices.associateWith { id ->
          profileVoices[id]?.displayName?.takeIf { it.isNotBlank() } ?: "Default Expressive Voice"
        }
      return listOf(
        TtsModelMetadata(
          modelId = TtsModelIdentifier.CHATTERBOX_MULTILINGUAL_ONNX,
          displayName = model?.displayName?.ifEmpty { model.name } ?: "Chatterbox Multilingual (ONNX)",
          engineType = TtsEngineType.CHATTERBOX_ONNX,
          supportedLanguages =
            profile?.languages.orEmpty().ifEmpty { ChatterboxTextTokenizer.SUPPORTED_BCP47_LANGUAGES },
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
    if (_status.value is TtsServiceStatus.NotDownloaded) _status.value = TtsServiceStatus.Downloaded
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
    if (modelId.isEmpty() || modelId == TtsModelIdentifier.CHATTERBOX_MULTILINGUAL_ONNX) {
      release()
    }
  }

  override fun isModelLoaded(modelId: String?): Boolean {
    if (!status.value.isEngineLoaded) return false
    if (!modelId.isNullOrEmpty() && modelId != TtsModelIdentifier.CHATTERBOX_MULTILINGUAL_ONNX) {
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
          config.modelId?.takeIf { it.isNotEmpty() } ?: TtsModelIdentifier.CHATTERBOX_MULTILINGUAL_ONNX
        if (modelId != TtsModelIdentifier.CHATTERBOX_MULTILINGUAL_ONNX) {
          val err = TtsServiceError.ModelNotFound(modelId)
          _status.value = TtsServiceStatus.Failed(err)
          throw err
        }
        val dir = withContext(ioDispatcher) { resolveVerifiedDir() }
        if (dir == null) {
          releasePreparedLocked()
          _status.value = TtsServiceStatus.NotDownloaded
          throw TtsServiceError.ModelNotFound(TtsModelIdentifier.CHATTERBOX_MULTILINGUAL_ONNX)
        }
        val lmDataFile = File(dir, "language_model_q4.onnx_data")
        val stamp = lmDataFile.lastModified() xor lmDataFile.length()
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
              PreparedChatterbox(
                dirPath = dir.absolutePath,
                stamp = stamp,
                core = ChatterboxCoreEngine(dir),
                defaultLanguageCode = resolvedLang ?: DEFAULT_TTS_LANGUAGE_CODE,
              ).also { synchronized(stateLock) { prepared = it } }
            }
          Log.i(TAG, "Prepared Chatterbox Multilingual ONNX from ${loaded.dirPath}")
          _status.value = TtsServiceStatus.Ready
        } catch (e: CancellationException) {
          withContext(NonCancellable) { releasePreparedLocked() }
          _status.value = TtsServiceStatus.Downloaded
          throw e
        } catch (t: Throwable) {
          Log.e(TAG, "Failed to initialize Chatterbox Multilingual ONNX", t)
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
            "ChatterboxTtsEngine is not prepared; call prepare() before synthesize()."
          )
        }
      )
    val languageCode = config?.languageCode?.takeIf { it.isNotBlank() } ?: loaded.defaultLanguageCode

    val pcmFlow =
      flow {
          val collectorJob = currentCoroutineContext()[Job]
          val cancelledFlag = AtomicBoolean(false)
          synchronized(stateLock) {
            if (prepared !== loaded) {
              throw TtsServiceError.EngineUnavailable("ChatterboxTtsEngine was released.")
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
                throw TtsServiceError.EngineUnavailable("ChatterboxTtsEngine was released.")
              }
              _status.value = TtsServiceStatus.Synthesizing
              val resampler = StreamingAudioResampler(ChatterboxCoreEngine.SAMPLE_RATE_HZ, 24_000)
              val clauses = splitTextIntoBoundedClauses(clean, maxChars = 200)
              for (clause in clauses) {
                currentCoroutineContext().ensureActive()
                if (cancelledFlag.get()) throw CancellationException("Chatterbox TTS stopped")
                val wav =
                  loaded.core.synthesize(
                    text = clause,
                    languageCode = languageCode,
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
    withContext(ioDispatcher + NonCancellable) { runCatching { current.core.close() } }
  }

  private fun resolveVerifiedDir(): File? =
    resolveVerifiedTtsModelDir(
      context = context,
      modelId = TtsModelIdentifier.CHATTERBOX_MULTILINGUAL_ONNX,
      requiredFiles = ChatterboxCoreEngine.REQUIRED_FILES,
    )

  companion object {
    private val DEFAULT_ENGINE_DISPATCHER =
      Executors.newSingleThreadExecutor { r ->
        Thread(r, "chatterbox-tts-engine").apply { priority = Thread.NORM_PRIORITY }
      }.asCoroutineDispatcher()
  }
}
