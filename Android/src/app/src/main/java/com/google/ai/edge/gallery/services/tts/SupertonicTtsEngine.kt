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

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Collections
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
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
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

private const val TAG = "AGSupertonicTtsEngine"

private fun logInfo(message: String) {
  runCatching { Log.i(TAG, message) }
}

private fun logWarn(message: String, cause: Throwable? = null) {
  runCatching {
    if (cause != null) Log.w(TAG, message, cause) else Log.w(TAG, message)
  }
}

private fun logError(message: String, cause: Throwable? = null) {
  runCatching {
    if (cause != null) Log.e(TAG, message, cause) else Log.e(TAG, message)
  }
}

internal val SUPERTONIC_VOICES = listOf("F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5")

private val SUPERTONIC_VOICE_DESCRIPTIONS =
  mapOf(
    "F1" to "Female 1",
    "F2" to "Female 2",
    "F3" to "Female 3",
    "F4" to "Female 4",
    "F5" to "Female 5",
    "M1" to "Male 1",
    "M2" to "Male 2",
    "M3" to "Male 3",
    "M4" to "Male 4",
    "M5" to "Male 5",
  )

internal data class SupertonicAudioConfig(
  val sampleRate: Int = 44_100,
  val baseChunkSize: Int = 512,
  val chunkCompressFactor: Int = 6,
  val latentDim: Int = 24,
) {
  val chunkSize: Int
    get() = baseChunkSize * chunkCompressFactor

  val fullLatentDim: Int
    get() = latentDim * chunkCompressFactor

  companion object {
    fun parse(jsonText: String): SupertonicAudioConfig {
      val root = JsonParser.parseString(jsonText).asJsonObject
      val ae = root.getAsJsonObject("ae")
      val ttl = root.getAsJsonObject("ttl")
      return SupertonicAudioConfig(
        sampleRate = ae?.get("sample_rate")?.asInt ?: 44_100,
        baseChunkSize = ae?.get("base_chunk_size")?.asInt ?: 512,
        chunkCompressFactor = ttl?.get("chunk_compress_factor")?.asInt ?: 6,
        latentDim = ttl?.get("latent_dim")?.asInt ?: 24,
      )
    }
  }
}

internal class SupertonicVoiceStyle(
  val ttlData: FloatArray,
  val ttlShape: LongArray,
  val dpData: FloatArray,
  val dpShape: LongArray,
) {
  companion object {
    fun parse(jsonText: String): SupertonicVoiceStyle {
      val root = JsonParser.parseString(jsonText).asJsonObject
      val (ttlData, ttlShape) = parseTensorNode(root.getAsJsonObject("style_ttl"))
      val (dpData, dpShape) = parseTensorNode(root.getAsJsonObject("style_dp"))
      return SupertonicVoiceStyle(
        ttlData = ttlData,
        ttlShape = ttlShape,
        dpData = dpData,
        dpShape = dpShape,
      )
    }

    private fun parseTensorNode(node: JsonObject): Pair<FloatArray, LongArray> {
      val dimsArr = node.getAsJsonArray("dims")
      val shape = LongArray(dimsArr.size()) { i -> dimsArr[i].asLong }
      val total = shape.fold(1L) { acc, d -> acc * d }.toInt()
      val flat = FloatArray(total)
      val dataArr = node.getAsJsonArray("data")
      val written = flattenInto(dataArr, flat, 0)
      require(written == total) { "Voice style size mismatch: expected $total, got $written" }
      return flat to shape
    }

    private fun flattenInto(arr: JsonArray, out: FloatArray, startIdx: Int): Int {
      var idx = startIdx
      if (arr.size() == 0) return idx
      val first = arr[0]
      if (first.isJsonArray) {
        for (i in 0 until arr.size()) {
          idx = flattenInto(arr[i].asJsonArray, out, idx)
        }
      } else {
        for (i in 0 until arr.size()) {
          out[idx++] = arr[i].asFloat
        }
      }
      return idx
    }
  }
}

/** Execution backend selected for Supertonic 3 ONNX inference. */
internal enum class SupertonicExecutionBackend(val label: String, val isGpu: Boolean) {
  GPU_WEBGPU("GPU (WebGPU)", isGpu = true),
  GPU_NNAPI("GPU (NNAPI)", isGpu = true),
  CPU("CPU", isGpu = false),
}

internal fun resolveSupertonicCandidateBackends(
  availableProviders: Set<OrtProvider>,
  allowGpu: Boolean = true,
): List<SupertonicExecutionBackend> = buildList {
  if (allowGpu) {
    if (OrtProvider.WEBGPU in availableProviders) add(SupertonicExecutionBackend.GPU_WEBGPU)
    if (OrtProvider.NNAPI in availableProviders) add(SupertonicExecutionBackend.GPU_NNAPI)
  }
  add(SupertonicExecutionBackend.CPU)
}

/** Loaded 4-session execution bundle for a specific [SupertonicExecutionBackend]. */
internal interface SupertonicSessionBundle : AutoCloseable {
  val backend: SupertonicExecutionBackend

  fun predictDuration(
    textIds: LongArray,
    textMask: FloatArray,
    style: SupertonicVoiceStyle,
  ): Float

  fun runAudioGeneration(
    textIds: LongArray,
    textMask: FloatArray,
    style: SupertonicVoiceStyle,
    latentLen: Int,
    audioConfig: SupertonicAudioConfig,
    denoiseSteps: Int,
    initialLatents: FloatArray,
    cancelled: AtomicBoolean,
  ): FloatArray
}

internal interface SupertonicSessionFactory {
  fun candidateBackends(): List<SupertonicExecutionBackend>

  fun open(dir: File, backend: SupertonicExecutionBackend): SupertonicSessionBundle
}

internal object DefaultOrtSupertonicSessionFactory : SupertonicSessionFactory {
  override fun candidateBackends(): List<SupertonicExecutionBackend> {
    val available =
      runCatching { OrtEnvironment.getAvailableProviders() }.getOrDefault(emptySet())
    return resolveSupertonicCandidateBackends(available)
  }

  override fun open(dir: File, backend: SupertonicExecutionBackend): SupertonicSessionBundle {
    val env = OrtEnvironment.getEnvironment()
    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    val opts =
      OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(threads)
        when (backend) {
          SupertonicExecutionBackend.GPU_WEBGPU -> addWebGPU(emptyMap())
          SupertonicExecutionBackend.GPU_NNAPI -> addNnapi()
          SupertonicExecutionBackend.CPU -> Unit
        }
      }
    var dpSession: OrtSession? = null
    var textEnc: OrtSession? = null
    var vectorEst: OrtSession? = null
    var vocoder: OrtSession? = null
    try {
      dpSession = env.createSession(File(dir, "duration_predictor.onnx").absolutePath, opts)
      textEnc = env.createSession(File(dir, "text_encoder.onnx").absolutePath, opts)
      vectorEst = env.createSession(File(dir, "vector_estimator.onnx").absolutePath, opts)
      vocoder = env.createSession(File(dir, "vocoder.onnx").absolutePath, opts)
      return OrtSupertonicSessionBundle(
        backend = backend,
        env = env,
        durationPredictor = dpSession,
        textEncoder = textEnc,
        vectorEstimator = vectorEst,
        vocoder = vocoder,
      )
    } catch (t: Throwable) {
      runCatching { dpSession?.close() }
      runCatching { textEnc?.close() }
      runCatching { vectorEst?.close() }
      runCatching { vocoder?.close() }
      throw t
    } finally {
      runCatching { opts.close() }
    }
  }
}

private class OrtSupertonicSessionBundle(
  override val backend: SupertonicExecutionBackend,
  private val env: OrtEnvironment,
  private val durationPredictor: OrtSession,
  private val textEncoder: OrtSession,
  private val vectorEstimator: OrtSession,
  private val vocoder: OrtSession,
) : SupertonicSessionBundle {

  override fun predictDuration(
    textIds: LongArray,
    textMask: FloatArray,
    style: SupertonicVoiceStyle,
  ): Float {
    val seqLen = textIds.size
    val textIdsShape = longArrayOf(1L, seqLen.toLong())
    val textMaskShape = longArrayOf(1L, 1L, seqLen.toLong())
    OnnxTensor.createTensor(env, LongBuffer.wrap(textIds), textIdsShape).use { idsTensor ->
      OnnxTensor.createTensor(env, FloatBuffer.wrap(textMask), textMaskShape).use { textMaskTensor ->
        OnnxTensor.createTensor(env, FloatBuffer.wrap(style.dpData), style.dpShape).use { dpStyleTensor ->
          return durationPredictor
            .run(
              mapOf(
                "text_ids" to idsTensor,
                "style_dp" to dpStyleTensor,
                "text_mask" to textMaskTensor,
              )
            )
            .use { dpOut ->
              (dpOut.get(0) as OnnxTensor).floatBuffer.get(0)
            }
        }
      }
    }
  }

  override fun runAudioGeneration(
    textIds: LongArray,
    textMask: FloatArray,
    style: SupertonicVoiceStyle,
    latentLen: Int,
    audioConfig: SupertonicAudioConfig,
    denoiseSteps: Int,
    initialLatents: FloatArray,
    cancelled: AtomicBoolean,
  ): FloatArray {
    val seqLen = textIds.size
    val textIdsShape = longArrayOf(1L, seqLen.toLong())
    val textMaskShape = longArrayOf(1L, 1L, seqLen.toLong())
    val latentChannels = audioConfig.fullLatentDim
    val latentShape = longArrayOf(1L, latentChannels.toLong(), latentLen.toLong())
    val latentMask = FloatArray(latentLen) { 1.0f }
    val latentMaskShape = longArrayOf(1L, 1L, latentLen.toLong())
    val scalarShape = longArrayOf(1L)
    val totalStepArr = floatArrayOf(denoiseSteps.toFloat())

    OnnxTensor.createTensor(env, LongBuffer.wrap(textIds), textIdsShape).use { idsTensor ->
      OnnxTensor.createTensor(env, FloatBuffer.wrap(textMask), textMaskShape).use { textMaskTensor ->
        OnnxTensor.createTensor(env, FloatBuffer.wrap(style.ttlData), style.ttlShape).use { ttlStyleTensor ->
          textEncoder
            .run(
              mapOf(
                "text_ids" to idsTensor,
                "style_ttl" to ttlStyleTensor,
                "text_mask" to textMaskTensor,
              )
            )
            .use { textEncOut ->
              val textEmbTensor = textEncOut.get(0) as OnnxTensor
              var xt = initialLatents
              OnnxTensor.createTensor(env, FloatBuffer.wrap(latentMask), latentMaskShape).use { latMaskTensor ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(totalStepArr), scalarShape).use { totalStepTensor ->
                  for (step in 0 until denoiseSteps) {
                    if (cancelled.get()) throw CancellationException("Supertonic TTS stopped")
                    val curStepArr = floatArrayOf(step.toFloat())
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(xt), latentShape).use { noisyLatentTensor ->
                      OnnxTensor.createTensor(env, FloatBuffer.wrap(curStepArr), scalarShape).use { curStepTensor ->
                        vectorEstimator
                          .run(
                            mapOf(
                              "noisy_latent" to noisyLatentTensor,
                              "text_emb" to textEmbTensor,
                              "style_ttl" to ttlStyleTensor,
                              "latent_mask" to latMaskTensor,
                              "text_mask" to textMaskTensor,
                              "current_step" to curStepTensor,
                              "total_step" to totalStepTensor,
                            )
                          )
                          .use { estOut ->
                            xt = (estOut.get(0) as OnnxTensor).floatBuffer.toFloatArray()
                          }
                      }
                    }
                  }
                }
              }

              if (cancelled.get()) throw CancellationException("Supertonic TTS stopped")
              OnnxTensor.createTensor(env, FloatBuffer.wrap(xt), latentShape).use { finalLatentTensor ->
                vocoder.run(mapOf("latent" to finalLatentTensor)).use { vocOut ->
                  return (vocOut.get(0) as OnnxTensor).floatBuffer.toFloatArray()
                }
              }
            }
        }
      }
    }
  }

  override fun close() {
    runCatching { durationPredictor.close() }
    runCatching { textEncoder.close() }
    runCatching { vectorEstimator.close() }
    runCatching { vocoder.close() }
  }

  private fun FloatBuffer.toFloatArray(): FloatArray {
    val dup = duplicate()
    dup.rewind()
    val arr = FloatArray(dup.remaining())
    dup.get(arr)
    return arr
  }
}

/**
 * On-device neural [TtsService] running `Supertone/supertonic-3` on `onnxruntime-android`
 * (`duration_predictor.onnx` + `text_encoder.onnx` + `vector_estimator.onnx` + `vocoder.onnx`),
 * supporting 31 languages and 10 preset voice styles, resampling 44.1 kHz output cleanly to
 * [TtsAudioStreamFormat.STANDARD_24KHZ_MONO].
 */
class SupertonicTtsEngine
internal constructor(
  private val context: Context,
  private val ioDispatcher: CoroutineDispatcher,
  private val sessionFactory: SupertonicSessionFactory,
) : TtsService {

  constructor(
    context: Context,
    ioDispatcher: CoroutineDispatcher = DEFAULT_ENGINE_DISPATCHER,
  ) : this(context, ioDispatcher, DefaultOrtSupertonicSessionFactory)

  private class PreparedSupertonic(
    val dir: File,
    val signatureStamp: Long,
    val audioConfig: SupertonicAudioConfig,
    val tokenizer: SupertonicTextTokenizer,
    val voiceStyles: Map<String, SupertonicVoiceStyle>,
    val bundle: SupertonicSessionBundle,
    @Volatile var defaultLanguageCode: String = DEFAULT_TTS_LANGUAGE_CODE,
    @Volatile var defaultVoiceId: String = "F1",
    @Volatile var defaultSpeed: Float = 1.0f,
  ) {
    fun close() {
      runCatching { bundle.close() }
    }
  }

  private val prepareMutex = Mutex()
  private val stateLock = Any()
  private val inFlightJobs = mutableSetOf<Job>()
  private val activeSynthesisJobs = mutableSetOf<Job>()
  private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
  private val cpuFallbackDirs: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

  @Volatile private var prepared: PreparedSupertonic? = null
  @Volatile private var activeCancelFlag: AtomicBoolean? = null

  internal val activeExecutionBackend: SupertonicExecutionBackend?
    get() = prepared?.bundle?.backend

  private val _status = MutableStateFlow<TtsServiceStatus>(TtsServiceStatus.NotDownloaded)
  override val status: StateFlow<TtsServiceStatus> = _status.asStateFlow()

  override val servedModelIds: Set<String> = setOf(TtsModelIdentifier.SUPERTONIC_TTS_ONNX)

  override val holdsNativeWeights: Boolean = true

  override val availableModels: List<TtsModelMetadata>
    get() {
      val model = TtsModelRegistry.model(TtsModelIdentifier.SUPERTONIC_TTS_ONNX)
      val profile = model?.ttsProfile
      val voices = profile?.voices?.map { it.id }.orEmpty().ifEmpty { SUPERTONIC_VOICES }
      val profileVoices = profile?.voices.orEmpty().associateBy { it.id }
      val descriptions =
        voices.associateWith { id ->
          profileVoices[id]?.displayName?.takeIf { it.isNotBlank() }
            ?: SUPERTONIC_VOICE_DESCRIPTIONS[id]
            ?: id
        }
      val locales =
        voices.mapNotNull { id ->
          val loc = profileVoices[id]?.locale?.takeIf { it.isNotBlank() }
          loc?.let { id to it }
        }.toMap()
      return listOf(
        TtsModelMetadata(
          modelId = TtsModelIdentifier.SUPERTONIC_TTS_ONNX,
          displayName = model?.displayName?.ifEmpty { model.name } ?: "Supertonic 3 TTS (ONNX)",
          engineType = TtsEngineType.SUPERTONIC_ONNX,
          supportedLanguages =
            profile?.languages.orEmpty().ifEmpty { SupertonicTextTokenizer.SUPPORTED_BCP47_LANGUAGES },
          availableVoices = voices,
          voiceDescriptions = descriptions,
          voiceLocales = locales,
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
    if (modelId.isEmpty() || modelId == TtsModelIdentifier.SUPERTONIC_TTS_ONNX) {
      release()
    }
  }

  override fun isModelLoaded(modelId: String?): Boolean {
    if (!status.value.isEngineLoaded) return false
    if (!modelId.isNullOrEmpty() && modelId != TtsModelIdentifier.SUPERTONIC_TTS_ONNX) return false
    return synchronized(stateLock) { prepared != null }
  }

  override suspend fun prepare(config: TtsConfig) {
    val callerJob = currentCoroutineContext()[Job]
    callerJob?.let { synchronized(stateLock) { inFlightJobs.add(it) } }
    try {
      prepareMutex.withLock {
        val modelId =
          config.modelId?.takeIf { it.isNotEmpty() } ?: TtsModelIdentifier.SUPERTONIC_TTS_ONNX
        if (modelId != TtsModelIdentifier.SUPERTONIC_TTS_ONNX) {
          val err = TtsServiceError.ModelNotFound(modelId)
          _status.value = TtsServiceStatus.Failed(err)
          throw err
        }
        val dir = withContext(ioDispatcher) { resolveVerifiedDir() }
        if (dir == null) {
          releasePreparedLocked()
          _status.value = TtsServiceStatus.NotDownloaded
          throw TtsServiceError.ModelNotFound(TtsModelIdentifier.SUPERTONIC_TTS_ONNX)
        }
        val estimatorFile = File(dir, "vector_estimator.onnx")
        val stamp = estimatorFile.lastModified() xor estimatorFile.length()
        val resolvedLang = config.languageCode?.takeIf { it.isNotBlank() }
        val resolvedVoice = config.voiceId?.takeIf { it in SUPERTONIC_VOICES }
        val resolvedSpeed = config.speed?.coerceIn(0.6f, 1.8f)
        val current = prepared
        if (
          current != null &&
            current.dir.absolutePath == dir.absolutePath &&
            current.signatureStamp == stamp
        ) {
          if (resolvedLang != null) current.defaultLanguageCode = resolvedLang
          if (resolvedVoice != null) current.defaultVoiceId = resolvedVoice
          if (resolvedSpeed != null) current.defaultSpeed = resolvedSpeed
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
              loadSessions(dir, stamp).apply {
                if (resolvedLang != null) defaultLanguageCode = resolvedLang
                if (resolvedVoice != null) defaultVoiceId = resolvedVoice
                if (resolvedSpeed != null) defaultSpeed = resolvedSpeed
              }.also { synchronized(stateLock) { prepared = it } }
            }
          logInfo(
            "Prepared Supertonic 3 TTS ONNX on ${loaded.bundle.backend.label} from ${loaded.dir.absolutePath}"
          )
          _status.value = TtsServiceStatus.Ready
        } catch (e: CancellationException) {
          withContext(NonCancellable) { releasePreparedLocked() }
          _status.value = TtsServiceStatus.Downloaded
          throw e
        } catch (t: Throwable) {
          logError("Failed to initialize Supertonic 3 TTS ONNX", t)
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
            "SupertonicTtsEngine is not prepared; call prepare() before synthesize()."
          )
        }
      )
    }
    val requestedLang = config?.languageCode?.takeIf { it.isNotBlank() } ?: loaded.defaultLanguageCode
    val requestedVoice = config?.voiceId?.takeIf { it in loaded.voiceStyles } ?: loaded.defaultVoiceId
    val speed = (config?.speed ?: loaded.defaultSpeed).coerceIn(0.6f, 1.8f)

    val chunks = SupertonicTextTokenizer.chunkText(clean, requestedLang)
    if (chunks.isEmpty()) {
      return TtsOutput.AudioStream(emptyFlow())
    }

    val pcmFlow =
      flow {
          val collectorJob = currentCoroutineContext()[Job]
          val cancelledFlag = AtomicBoolean(false)
          synchronized(stateLock) {
            if (prepared !== loaded) {
              throw TtsServiceError.EngineUnavailable(
                "SupertonicTtsEngine was released before synthesis started."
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
              val currentPrepared =
                synchronized(stateLock) { prepared }?.takeIf {
                  it.dir.absolutePath == loaded.dir.absolutePath &&
                    it.signatureStamp == loaded.signatureStamp
                }
                  ?: throw TtsServiceError.EngineUnavailable(
                    "SupertonicTtsEngine was released before synthesis started."
                  )
              var activeLoaded = currentPrepared
              _status.value = TtsServiceStatus.Synthesizing
              val audioConfig = activeLoaded.audioConfig
              val resampler = StreamingAudioResampler(audioConfig.sampleRate, 24_000)
              val style = activeLoaded.voiceStyles.getValue(requestedVoice)
              val rng = Random()
              val silenceBetweenChunks =
                FloatArray((SILENCE_BETWEEN_CHUNKS_SEC * audioConfig.sampleRate).toInt())
              var emittedAny = false

              for (chunk in chunks) {
                currentCoroutineContext().ensureActive()
                if (cancelledFlag.get()) throw CancellationException("Supertonic TTS stopped")
                val textIds = activeLoaded.tokenizer.encode(chunk, requestedLang)
                if (textIds.isEmpty()) continue
                val (samples, updatedLoaded) =
                  synthesizeChunkWithFallback(
                    currentLoaded = activeLoaded,
                    textIds = textIds,
                    style = style,
                    speed = speed,
                    rng = rng,
                    cancelled = cancelledFlag,
                  )
                activeLoaded = updatedLoaded
                if (samples.isNotEmpty()) {
                  if (emittedAny && silenceBetweenChunks.isNotEmpty()) {
                    val gapBytes = resampler.processChunk(silenceBetweenChunks)
                    if (gapBytes.isNotEmpty()) emit(gapBytes)
                  }
                  val pcmBytes = resampler.processChunk(samples)
                  if (pcmBytes.isNotEmpty()) emit(pcmBytes)
                  emittedAny = true
                }
              }
              val tailBytes = resampler.flush()
              if (tailBytes.isNotEmpty()) emit(tailBytes)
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
              _status.value =
                if (prepared != null) TtsServiceStatus.Ready else TtsServiceStatus.Downloaded
            }
          }
        }
        .flowOn(ioDispatcher)

    return TtsOutput.AudioStream(flow = pcmFlow)
  }

  private suspend fun synthesizeChunkWithFallback(
    currentLoaded: PreparedSupertonic,
    textIds: LongArray,
    style: SupertonicVoiceStyle,
    speed: Float,
    rng: Random,
    cancelled: AtomicBoolean,
  ): Pair<FloatArray, PreparedSupertonic> {
    try {
      val wav =
        synthesizeChunkCore(
          bundle = currentLoaded.bundle,
          audioConfig = currentLoaded.audioConfig,
          textIds = textIds,
          style = style,
          speed = speed,
          denoiseSteps = DEFAULT_DENOISE_STEPS,
          rng = rng,
          cancelled = cancelled,
        )
      return wav to currentLoaded
    } catch (e: CancellationException) {
      throw e
    } catch (t: Throwable) {
      if (cancelled.get() || !currentLoaded.bundle.backend.isGpu) {
        throw t
      }
      logWarn(
        "Supertonic ${currentLoaded.bundle.backend.label} runtime inference failed; falling back to CPU",
        t,
      )
      cpuFallbackDirs.add(currentLoaded.dir.absolutePath)
      val cpuLoaded = reloadOnCpu(currentLoaded, cancelled)
      val wav =
        synthesizeChunkCore(
          bundle = cpuLoaded.bundle,
          audioConfig = cpuLoaded.audioConfig,
          textIds = textIds,
          style = style,
          speed = speed,
          denoiseSteps = DEFAULT_DENOISE_STEPS,
          rng = rng,
          cancelled = cancelled,
        )
      return wav to cpuLoaded
    }
  }

  private suspend fun reloadOnCpu(
    currentLoaded: PreparedSupertonic,
    cancelled: AtomicBoolean,
  ): PreparedSupertonic {
    val cpuBundle = sessionFactory.open(currentLoaded.dir, SupertonicExecutionBackend.CPU)
    val cpuLoaded =
      PreparedSupertonic(
        dir = currentLoaded.dir,
        signatureStamp = currentLoaded.signatureStamp,
        audioConfig = currentLoaded.audioConfig,
        tokenizer = currentLoaded.tokenizer,
        voiceStyles = currentLoaded.voiceStyles,
        bundle = cpuBundle,
        defaultLanguageCode = currentLoaded.defaultLanguageCode,
        defaultVoiceId = currentLoaded.defaultVoiceId,
        defaultSpeed = currentLoaded.defaultSpeed,
      )
    try {
      currentCoroutineContext().ensureActive()
      if (cancelled.get()) throw CancellationException("Supertonic TTS stopped")
      synchronized(stateLock) {
        check(prepared === currentLoaded) {
          "SupertonicTtsEngine was released during GPU-to-CPU fallback."
        }
        prepared = cpuLoaded
      }
    } catch (t: Throwable) {
      if (prepared !== cpuLoaded) {
        runCatching { cpuBundle.close() }
      }
      throw t
    }
    runCatching { currentLoaded.bundle.close() }
    logInfo("Switched Supertonic 3 TTS ONNX to ${cpuBundle.backend.label}")
    return cpuLoaded
  }

  private fun synthesizeChunkCore(
    bundle: SupertonicSessionBundle,
    audioConfig: SupertonicAudioConfig,
    textIds: LongArray,
    style: SupertonicVoiceStyle,
    speed: Float,
    denoiseSteps: Int,
    rng: Random,
    cancelled: AtomicBoolean,
  ): FloatArray {
    val textMask = FloatArray(textIds.size) { 1.0f }
    val rawDuration = bundle.predictDuration(textIds = textIds, textMask = textMask, style = style)
    if (!rawDuration.isFinite() || rawDuration <= 0f) {
      throw IllegalStateException(
        "Supertonic ${bundle.backend.label} duration predictor produced invalid duration: $rawDuration"
      )
    }
    val durationSeconds = (rawDuration / speed).coerceAtLeast(0.05f)
    if (cancelled.get()) throw CancellationException("Supertonic TTS stopped")

    val chunkSize = audioConfig.chunkSize
    val wavLenLong =
      (durationSeconds * audioConfig.sampleRate).toLong().coerceAtLeast(chunkSize.toLong())
    val latentLen = ((wavLenLong + chunkSize - 1L) / chunkSize.toLong()).toInt().coerceAtLeast(1)
    val latentChannels = audioConfig.fullLatentDim
    val initialLatents = FloatArray(latentChannels * latentLen) { rng.nextGaussian().toFloat() }

    val rawWav =
      bundle.runAudioGeneration(
        textIds = textIds,
        textMask = textMask,
        style = style,
        latentLen = latentLen,
        audioConfig = audioConfig,
        denoiseSteps = denoiseSteps,
        initialLatents = initialLatents,
        cancelled = cancelled,
      )
    if (rawWav.isEmpty() || !allFinite(rawWav)) {
      throw IllegalStateException(
        "Supertonic ${bundle.backend.label} vocoder produced invalid/non-finite output (size=${rawWav.size})"
      )
    }
    val targetSamples = (durationSeconds * audioConfig.sampleRate).toInt().coerceIn(0, rawWav.size)
    return if (targetSamples == rawWav.size) rawWav else rawWav.copyOf(targetSamples)
  }

  private fun allFinite(values: FloatArray): Boolean {
    for (v in values) {
      if (!v.isFinite()) return false
    }
    return true
  }

  private suspend fun loadSessions(dir: File, stamp: Long): PreparedSupertonic {
    val audioConfig = SupertonicAudioConfig.parse(File(dir, "tts.json").readText(Charsets.UTF_8))
    val tokenizer = SupertonicTextTokenizer.load(File(dir, "unicode_indexer.json"))
    val voiceStyles =
      SUPERTONIC_VOICES.associateWith { voiceId ->
        SupertonicVoiceStyle.parse(File(dir, "$voiceId.json").readText(Charsets.UTF_8))
      }
    val forceCpu = dir.absolutePath in cpuFallbackDirs
    val candidates =
      if (forceCpu) {
        listOf(SupertonicExecutionBackend.CPU)
      } else {
        sessionFactory.candidateBackends()
      }

    var lastGpuError: Throwable? = null
    for (candidate in candidates) {
      currentCoroutineContext().ensureActive()
      var bundle: SupertonicSessionBundle? = null
      try {
        bundle = sessionFactory.open(dir, candidate)
        if (candidate.isGpu) {
          verifyGpuWarmUp(bundle, audioConfig, tokenizer, voiceStyles)
        }
        logInfo("Loaded Supertonic 3 TTS ONNX backend=${bundle.backend.label}")
        return PreparedSupertonic(
          dir = dir,
          signatureStamp = stamp,
          audioConfig = audioConfig,
          tokenizer = tokenizer,
          voiceStyles = voiceStyles,
          bundle = bundle,
        )
      } catch (e: CancellationException) {
        runCatching { bundle?.close() }
        throw e
      } catch (t: Throwable) {
        runCatching { bundle?.close() }
        if (!candidate.isGpu) {
          if (lastGpuError != null) {
            t.addSuppressed(lastGpuError)
          }
          throw t
        }
        lastGpuError = t
        logWarn(
          "Supertonic ${candidate.label} unavailable or failed verification; falling back",
          t,
        )
      }
    }
    throw IllegalStateException("No execution backend available for Supertonic 3 TTS ONNX", lastGpuError)
  }

  private fun verifyGpuWarmUp(
    bundle: SupertonicSessionBundle,
    audioConfig: SupertonicAudioConfig,
    tokenizer: SupertonicTextTokenizer,
    voiceStyles: Map<String, SupertonicVoiceStyle>,
  ) {
    val probeStyle = voiceStyles["F1"] ?: voiceStyles.values.first()
    val encodedProbe = tokenizer.encode("Hi.", DEFAULT_TTS_LANGUAGE_CODE)
    val probeIds = if (encodedProbe.isEmpty()) longArrayOf(0L) else encodedProbe
    val probeWav =
      synthesizeChunkCore(
        bundle = bundle,
        audioConfig = audioConfig,
        textIds = probeIds,
        style = probeStyle,
        speed = 1.0f,
        denoiseSteps = WARMUP_DENOISE_STEPS,
        rng = Random(0L),
        cancelled = AtomicBoolean(false),
      )
    check(probeWav.isNotEmpty()) {
      "Supertonic ${bundle.backend.label} warm-up produced empty waveform."
    }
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
    withContext(ioDispatcher + NonCancellable) { current.close() }
  }

  private fun resolveVerifiedDir(): File? =
    resolveVerifiedTtsModelDir(
      context = context,
      modelId = TtsModelIdentifier.SUPERTONIC_TTS_ONNX,
      requiredFiles = REQUIRED_FILES,
    )

  companion object {
    private const val DEFAULT_DENOISE_STEPS = 5
    private const val WARMUP_DENOISE_STEPS = 1
    private const val SILENCE_BETWEEN_CHUNKS_SEC = 0.25f

    internal val REQUIRED_FILES: List<String> =
      listOf(
        "text_encoder.onnx",
        "vector_estimator.onnx",
        "vocoder.onnx",
        "tts.json",
        "unicode_indexer.json",
      ) + SUPERTONIC_VOICES.map { "$it.json" }

    private val DEFAULT_ENGINE_DISPATCHER =
      Executors.newSingleThreadExecutor { r ->
        Thread(r, "supertonic-tts-engine").apply { priority = Thread.NORM_PRIORITY }
      }.asCoroutineDispatcher()
  }
}
