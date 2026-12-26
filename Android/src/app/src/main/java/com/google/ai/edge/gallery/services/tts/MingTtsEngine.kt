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
import com.google.ai.edge.gallery.services.tts.ming.MingCoreEngine
import com.google.ai.edge.gallery.services.tts.ming.MingHostMath
import com.google.ai.edge.gallery.services.tts.ming.MingPlacement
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

private const val TAG = "AGMingTtsEngine"

private val MING_DEFAULT_VOICES =
  listOf(
    "US_Emma",
    "US_James",
    "US_Stella",
    "UK_George",
    "UK_Charlotte",
    "灵小萌",
    "灵岩",
    "灵小雅",
  )

private val MING_DEFAULT_VOICE_DESCRIPTIONS =
  mapOf(
    "US_Emma" to "Emma (English)",
    "US_James" to "James (English)",
    "US_Stella" to "Stella (English)",
    "UK_George" to "George (British English)",
    "UK_Charlotte" to "Charlotte (British English)",
    "灵小萌" to "Ling Xiaomeng (Chinese)",
    "灵岩" to "Ling Yan (Chinese)",
    "灵小雅" to "Ling Xiaoya (Chinese)",
  )

private val MING_DEFAULT_VOICE_LOCALES =
  mapOf(
    "US_Emma" to "en-US",
    "US_James" to "en-US",
    "US_Stella" to "en-US",
    "UK_George" to "en-GB",
    "UK_Charlotte" to "en-GB",
    "灵小萌" to "zh-CN",
    "灵岩" to "zh-CN",
    "灵小雅" to "zh-CN",
  )

private val MING_DEFAULT_LANGUAGES =
  listOf("en-US", "zh-CN", "ja-JP", "ko-KR", "de-DE", "fr-FR", "es-ES")

/**
 * On-device neural [TtsService] running `litert-community/Ming-3.0-tts-0.5B` via LiteRT
 * `CompiledModel` graphs and streaming 24 kHz 16-bit mono PCM.
 */
class MingTtsEngine(
  private val context: Context,
  private val ioDispatcher: CoroutineDispatcher = DEFAULT_ENGINE_DISPATCHER,
) : TtsService {

  private class PreparedMing(
    val modelDirPath: String,
    val signatureStamp: Long,
    val env: com.google.ai.edge.litert.Environment,
    val core: MingCoreEngine,
    @Volatile var defaultLanguageCode: String = DEFAULT_TTS_LANGUAGE_CODE,
    @Volatile var defaultVoiceId: String = "US_Emma",
  )

  private val prepareMutex = Mutex()
  private val stateLock = Any()
  private val inFlightJobs = mutableSetOf<Job>()
  private val activeSynthesisJobs = mutableSetOf<Job>()
  private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

  @Volatile private var prepared: PreparedMing? = null
  @Volatile private var activeCancelFlag: AtomicBoolean? = null

  private val _status = MutableStateFlow<TtsServiceStatus>(TtsServiceStatus.NotDownloaded)
  override val status: StateFlow<TtsServiceStatus> = _status.asStateFlow()

  override val servedModelIds: Set<String> = setOf(TtsModelIdentifier.MING_3_0_TTS_0_5B)

  override val holdsNativeWeights: Boolean = true

  override val availableModels: List<TtsModelMetadata>
    get() {
      val model = TtsModelRegistry.model(TtsModelIdentifier.MING_3_0_TTS_0_5B)
      val profile = model?.ttsProfile
      val voices = profile?.voices?.map { it.id }.orEmpty().ifEmpty { MING_DEFAULT_VOICES }
      val profileVoices = profile?.voices.orEmpty().associateBy { it.id }
      val voiceDescriptions =
        voices.associateWith { id ->
          profileVoices[id]?.displayName?.takeIf { it.isNotBlank() }
            ?: MING_DEFAULT_VOICE_DESCRIPTIONS[id]
            ?: id
        }
      val voiceLocales =
        voices.mapNotNull { id ->
          val loc = profileVoices[id]?.locale?.takeIf { it.isNotBlank() } ?: MING_DEFAULT_VOICE_LOCALES[id]
          loc?.let { id to it }
        }.toMap()
      return listOf(
        TtsModelMetadata(
          modelId = TtsModelIdentifier.MING_3_0_TTS_0_5B,
          displayName = model?.displayName?.ifEmpty { model.name } ?: "Ming-3.0-tts-0.5B (TTS)",
          engineType = TtsEngineType.MING_LITERT,
          supportedLanguages = profile?.languages.orEmpty().ifEmpty { MING_DEFAULT_LANGUAGES },
          availableVoices = voices,
          voiceDescriptions = voiceDescriptions,
          voiceLocales = voiceLocales,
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
    if (modelId.isEmpty() || modelId == TtsModelIdentifier.MING_3_0_TTS_0_5B) {
      release()
    }
  }

  override fun isModelLoaded(modelId: String?): Boolean {
    if (!status.value.isEngineLoaded) return false
    if (!modelId.isNullOrEmpty() && modelId != TtsModelIdentifier.MING_3_0_TTS_0_5B) return false
    return synchronized(stateLock) { prepared != null }
  }

  override suspend fun prepare(config: TtsConfig) {
    val callerJob = currentCoroutineContext()[Job]
    callerJob?.let { synchronized(stateLock) { inFlightJobs.add(it) } }
    try {
      prepareMutex.withLock {
        val modelId = config.modelId?.takeIf { it.isNotEmpty() } ?: TtsModelIdentifier.MING_3_0_TTS_0_5B
        if (modelId != TtsModelIdentifier.MING_3_0_TTS_0_5B) {
          val err = TtsServiceError.ModelNotFound(modelId)
          _status.value = TtsServiceStatus.Failed(err)
          throw err
        }
        val dir = withContext(ioDispatcher) { resolveVerifiedDir() }
        if (dir == null) {
          releasePreparedLocked()
          _status.value = TtsServiceStatus.NotDownloaded
          throw TtsServiceError.ModelNotFound(TtsModelIdentifier.MING_3_0_TTS_0_5B)
        }
        val lmFile = File(dir, "lm2_wfp16.tflite")
        val stamp = lmFile.lastModified() xor lmFile.length()
        val resolvedLang = config.languageCode?.takeIf { it.isNotBlank() }
        val resolvedVoice =
          config.voiceId?.takeIf { it in MING_DEFAULT_VOICE_LOCALES || it in MING_DEFAULT_VOICES }
        val current = prepared
        if (
          current != null &&
            current.modelDirPath == dir.absolutePath &&
            current.signatureStamp == stamp
        ) {
          if (resolvedLang != null) current.defaultLanguageCode = resolvedLang
          if (resolvedVoice != null) current.defaultVoiceId = resolvedVoice
          if (_status.value !is TtsServiceStatus.Synthesizing) {
            _status.value = TtsServiceStatus.Ready
          }
          return
        }

        releasePreparedLocked()
        _status.value = TtsServiceStatus.Initializing
        try {
          val loaded =
            withContext(ioDispatcher) {
              val (env, core) = MingCoreEngine.openWithFallback(dir)
              PreparedMing(
                  modelDirPath = dir.absolutePath,
                  signatureStamp = stamp,
                  env = env,
                  core = core,
                  defaultLanguageCode = resolvedLang ?: DEFAULT_TTS_LANGUAGE_CODE,
                  defaultVoiceId = resolvedVoice ?: "US_Emma",
                )
                .also { synchronized(stateLock) { prepared = it } }
            }
          Log.i(TAG, "Prepared Ming-3.0-tts-0.5B from ${loaded.modelDirPath}")
          _status.value = TtsServiceStatus.Ready
        } catch (e: CancellationException) {
          withContext(NonCancellable) { releasePreparedLocked() }
          _status.value = TtsServiceStatus.Downloaded
          throw e
        } catch (t: Throwable) {
          Log.e(TAG, "Failed to initialize Ming-3.0-tts-0.5B", t)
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
    if (clean.isEmpty()) {
      return TtsOutput.AudioStream(emptyFlow())
    }
    val loaded = prepared
    if (loaded == null) {
      return TtsOutput.AudioStream(
        flow {
          throw TtsServiceError.EngineUnavailable(
            "MingTtsEngine is not prepared; call prepare() before synthesize()."
          )
        }
      )
    }
    val languageId =
      config?.languageCode?.takeIf { it.isNotBlank() } ?: loaded.defaultLanguageCode
    val voiceId =
      config?.voiceId?.takeIf { it in MING_DEFAULT_VOICE_LOCALES || it in MING_DEFAULT_VOICES }
        ?: loaded.defaultVoiceId

    val pcmFlow =
      channelFlow {
          val collectorJob = currentCoroutineContext()[Job]
          val cancelledFlag = AtomicBoolean(false)
          synchronized(stateLock) {
            if (prepared !== loaded) {
              throw TtsServiceError.EngineUnavailable(
                "MingTtsEngine was released before synthesis started."
              )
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
                throw TtsServiceError.EngineUnavailable(
                  "MingTtsEngine was released before synthesis started."
                )
              }
              _status.value = TtsServiceStatus.Synthesizing
              val fragments = loaded.core.frontend.prepare(clean, languageId)
              if (fragments.isNotEmpty()) {
                val resampler = StreamingAudioResampler(MingHostMath.SAMPLE_RATE, 24_000)
                for (fragment in fragments) {
                  currentCoroutineContext().ensureActive()
                  if (cancelledFlag.get()) throw CancellationException("Ming TTS stopped")
                  loaded.core.generate(
                    text = fragment,
                    languageId = languageId,
                    voiceId = voiceId,
                    onPcm = { floatChunk ->
                      val pcmBytes = resampler.processChunk(floatChunk)
                      if (pcmBytes.isNotEmpty()) {
                        trySend(pcmBytes)
                      }
                    },
                    cancelled = { cancelledFlag.get() },
                  )
                }
                val tailBytes = resampler.flush()
                if (tailBytes.isNotEmpty()) {
                  trySend(tailBytes)
                }
              }
            }
          } finally {
            synchronized(stateLock) {
              if (activeCancelFlag === cancelledFlag) {
                activeCancelFlag = null
              }
              collectorJob?.let {
                inFlightJobs.remove(it)
                activeSynthesisJobs.remove(it)
              }
            }
            if (_status.value is TtsServiceStatus.Synthesizing) {
              _status.value =
                if (prepared != null) TtsServiceStatus.Ready else TtsServiceStatus.Downloaded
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
      modelId = TtsModelIdentifier.MING_3_0_TTS_0_5B,
      requiredFiles = MingPlacement.REQUIRED_FILES,
    )

  companion object {
    private val DEFAULT_ENGINE_DISPATCHER =
      Executors.newSingleThreadExecutor { r ->
        Thread(r, "ming-tts-engine").apply { priority = Thread.NORM_PRIORITY }
      }.asCoroutineDispatcher()
  }
}
