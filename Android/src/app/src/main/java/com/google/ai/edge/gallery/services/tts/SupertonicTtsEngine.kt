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
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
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

private const val TAG = "AGSupertonicTtsEngine"

private val SUPERTONIC_VOICES = listOf("F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5")

private val SUPERTONIC_VOICE_DESCRIPTIONS =
  mapOf(
    "F1" to "Female 1 (English)",
    "F2" to "Female 2 (English)",
    "F3" to "Female 3 (English)",
    "F4" to "Female 4 (English)",
    "F5" to "Female 5 (English)",
    "M1" to "Male 1 (English)",
    "M2" to "Male 2 (English)",
    "M3" to "Male 3 (English)",
    "M4" to "Male 4 (English)",
    "M5" to "Male 5 (English)",
  )

/**
 * On-device neural [TtsService] running `onnx-community/Supertonic-TTS-ONNX` on `onnxruntime-android`
 * (`text_encoder.onnx` + `latent_denoiser.onnx` + `voice_decoder.onnx`), resampling 44.1 kHz
 * output cleanly to [TtsAudioStreamFormat.STANDARD_24KHZ_MONO].
 */
class SupertonicTtsEngine(
  private val context: Context,
  private val ioDispatcher: CoroutineDispatcher = DEFAULT_ENGINE_DISPATCHER,
) : TtsService {

  private class PreparedSupertonic(
    val dir: File,
    val signatureStamp: Long,
    val env: OrtEnvironment,
    val textEncoder: OrtSession,
    val latentDenoiser: OrtSession,
    val voiceDecoder: OrtSession,
    val tokenizer: SupertonicTextTokenizer,
    val voiceStyles: Map<String, FloatArray>,
    @Volatile var defaultVoiceId: String = "F1",
    @Volatile var defaultSpeed: Float = 1.0f,
  ) {
    fun close() {
      runCatching { textEncoder.close() }
      runCatching { latentDenoiser.close() }
      runCatching { voiceDecoder.close() }
    }
  }

  private val prepareMutex = Mutex()
  private val stateLock = Any()
  private val inFlightJobs = mutableSetOf<Job>()
  private val activeSynthesisJobs = mutableSetOf<Job>()
  private val teardownScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

  @Volatile private var prepared: PreparedSupertonic? = null
  @Volatile private var activeCancelFlag: AtomicBoolean? = null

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
      val locales = voices.associateWith { id -> profileVoices[id]?.locale?.ifEmpty { "en-US" } ?: "en-US" }
      return listOf(
        TtsModelMetadata(
          modelId = TtsModelIdentifier.SUPERTONIC_TTS_ONNX,
          displayName = model?.displayName?.ifEmpty { model.name } ?: "Supertonic TTS (ONNX)",
          engineType = TtsEngineType.SUPERTONIC_ONNX,
          supportedLanguages = profile?.languages.orEmpty().ifEmpty { listOf("en-US") },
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
        val decoderWeights = File(dir, "voice_decoder.onnx_data")
        val stamp = decoderWeights.lastModified() xor decoderWeights.length()
        val resolvedVoice = config.voiceId?.takeIf { it in SUPERTONIC_VOICES }
        val resolvedSpeed = config.speed?.coerceIn(0.6f, 1.8f)
        val current = prepared
        if (
          current != null &&
            current.dir.absolutePath == dir.absolutePath &&
            current.signatureStamp == stamp
        ) {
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
                if (resolvedVoice != null) defaultVoiceId = resolvedVoice
                if (resolvedSpeed != null) defaultSpeed = resolvedSpeed
              }.also { synchronized(stateLock) { prepared = it } }
            }
          Log.i(TAG, "Prepared Supertonic TTS ONNX from ${loaded.dir.absolutePath}")
          _status.value = TtsServiceStatus.Ready
        } catch (e: CancellationException) {
          withContext(NonCancellable) { releasePreparedLocked() }
          _status.value = TtsServiceStatus.Downloaded
          throw e
        } catch (t: Throwable) {
          Log.e(TAG, "Failed to initialize Supertonic TTS ONNX", t)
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
    val requestedVoice = config?.voiceId?.takeIf { it in loaded.voiceStyles } ?: loaded.defaultVoiceId
    val speed = (config?.speed ?: loaded.defaultSpeed).coerceIn(0.6f, 1.8f)

    val clauses = groupClauses(clean)
    if (clauses.isEmpty()) {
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
              if (prepared !== loaded) {
                throw TtsServiceError.EngineUnavailable(
                  "SupertonicTtsEngine was released before synthesis started."
                )
              }
              _status.value = TtsServiceStatus.Synthesizing
              val resampler = StreamingAudioResampler(SOURCE_SAMPLE_RATE_HZ, 24_000)
              val style = loaded.voiceStyles.getValue(requestedVoice)
              val rng = Random()
              for (clause in clauses) {
                currentCoroutineContext().ensureActive()
                if (cancelledFlag.get()) throw CancellationException("Supertonic TTS stopped")
                val inputIds = loaded.tokenizer.encode(clause)
                if (inputIds.isEmpty()) continue
                val floatSamples =
                  synthesizeClause(
                    loaded = loaded,
                    inputIds = inputIds,
                    style = style,
                    speed = speed,
                    rng = rng,
                    cancelled = cancelledFlag,
                  )
                if (floatSamples.isNotEmpty()) {
                  val pcmBytes = resampler.processChunk(floatSamples)
                  if (pcmBytes.isNotEmpty()) emit(pcmBytes)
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

  private fun synthesizeClause(
    loaded: PreparedSupertonic,
    inputIds: LongArray,
    style: FloatArray,
    speed: Float,
    rng: Random,
    cancelled: AtomicBoolean,
  ): FloatArray {
    val env = loaded.env
    val seqLen = inputIds.size
    val attnMask = LongArray(seqLen) { 1L }
    val styleFrames = (style.size / STYLE_DIM).toLong()
    val inputShape = longArrayOf(1L, seqLen.toLong())
    val styleShape = longArrayOf(1L, styleFrames, STYLE_DIM.toLong())

    var hiddenData = FloatArray(0)
    var hiddenShape = longArrayOf(1L, seqLen.toLong(), 128L)
    var durationSeconds = 0f

    OnnxTensor.createTensor(env, LongBuffer.wrap(inputIds), inputShape).use { idsTensor ->
      OnnxTensor.createTensor(env, LongBuffer.wrap(attnMask), inputShape).use { maskTensor ->
        OnnxTensor.createTensor(env, FloatBuffer.wrap(style), styleShape).use { styleTensor ->
          val encInputs =
            mapOf(
              "input_ids" to idsTensor,
              "attention_mask" to maskTensor,
              "style" to styleTensor,
            )
          loaded.textEncoder.run(encInputs).use { encOut ->
            val hiddenTensor = encOut.get(0) as OnnxTensor
            hiddenShape = hiddenTensor.info.shape
            hiddenData = hiddenTensor.floatBuffer.toFloatArray()
            val durTensor = encOut.get(1) as OnnxTensor
            durationSeconds = durTensor.floatBuffer.get(0)
          }

          val durationSamples = ceil((durationSeconds / speed) * SOURCE_SAMPLE_RATE_HZ).toLong().coerceAtLeast(LATENT_SIZE.toLong())
          val maxLen = ((durationSamples + LATENT_SIZE - 1L) / LATENT_SIZE.toLong()).toInt().coerceAtLeast(1)
          val latentChannels = LATENT_DIM * CHUNK_COMPRESS_FACTOR
          val latentMask = LongArray(maxLen) { 1L }
          var latents = FloatArray(latentChannels * maxLen) { rng.nextGaussian().toFloat() }

          val latentShape = longArrayOf(1L, latentChannels.toLong(), maxLen.toLong())
          val latentMaskShape = longArrayOf(1L, maxLen.toLong())
          val scalarShape = longArrayOf(1L)
          val stepsArray = floatArrayOf(DEFAULT_DENOISE_STEPS.toFloat())

          OnnxTensor.createTensor(env, FloatBuffer.wrap(hiddenData), hiddenShape).use { encHiddenTensor ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(latentMask), latentMaskShape).use { latMaskTensor ->
              OnnxTensor.createTensor(env, FloatBuffer.wrap(stepsArray), scalarShape).use { stepsTensor ->
                for (step in 0 until DEFAULT_DENOISE_STEPS) {
                  if (cancelled.get()) throw CancellationException("Supertonic TTS stopped")
                  val timestepArray = floatArrayOf(step.toFloat())
                  OnnxTensor.createTensor(env, FloatBuffer.wrap(latents), latentShape).use { latTensor ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(timestepArray), scalarShape).use { tsTensor ->
                      val denoiseInputs =
                        mapOf(
                          "noisy_latents" to latTensor,
                          "latent_mask" to latMaskTensor,
                          "style" to styleTensor,
                          "encoder_outputs" to encHiddenTensor,
                          "attention_mask" to maskTensor,
                          "timestep" to tsTensor,
                          "num_inference_steps" to stepsTensor,
                        )
                      loaded.latentDenoiser.run(denoiseInputs).use { denoiseOut ->
                        val outTensor = denoiseOut.get(0) as OnnxTensor
                        latents = outTensor.floatBuffer.toFloatArray()
                      }
                    }
                  }
                }
              }
            }
          }

          if (cancelled.get()) throw CancellationException("Supertonic TTS stopped")
          OnnxTensor.createTensor(env, FloatBuffer.wrap(latents), latentShape).use { finalLatentsTensor ->
            loaded.voiceDecoder.run(mapOf("latents" to finalLatentsTensor)).use { decOut ->
              val wavTensor = decOut.get(0) as OnnxTensor
              val rawWav = wavTensor.floatBuffer.toFloatArray()
              val expectedLen = (maxLen * LATENT_SIZE).coerceAtMost(rawWav.size)
              return rawWav.copyOf(expectedLen)
            }
          }
        }
      }
    }
  }

  private fun FloatBuffer.toFloatArray(): FloatArray {
    val dup = duplicate()
    dup.rewind()
    val arr = FloatArray(dup.remaining())
    dup.get(arr)
    return arr
  }

  private fun groupClauses(text: String, maxChars: Int = 180): List<String> {
    val clauses = TtsTextNormalizer.splitIntoClauses(text)
    if (clauses.isEmpty()) return listOf(text)
    val grouped = mutableListOf<String>()
    val current = StringBuilder()
    for (clause in clauses) {
      if (current.isEmpty()) {
        current.append(clause)
      } else if (current.length + 1 + clause.length <= maxChars) {
        current.append(' ').append(clause)
      } else {
        grouped.add(current.toString())
        current.clear()
        current.append(clause)
      }
    }
    if (current.isNotEmpty()) grouped.add(current.toString())
    return grouped
  }

  private fun loadSessions(dir: File, stamp: Long): PreparedSupertonic {
    val env = OrtEnvironment.getEnvironment()
    val opts =
      OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
      }
    var textEnc: OrtSession? = null
    var denoiser: OrtSession? = null
    var decoder: OrtSession? = null
    try {
      textEnc = env.createSession(File(dir, "text_encoder.onnx").absolutePath, opts)
      denoiser = env.createSession(File(dir, "latent_denoiser.onnx").absolutePath, opts)
      decoder = env.createSession(File(dir, "voice_decoder.onnx").absolutePath, opts)
      val tokenizer = SupertonicTextTokenizer.load(File(dir, "tokenizer.json"))
      val voiceStyles =
        SUPERTONIC_VOICES.associateWith { voiceId ->
          readFloat32LittleEndian(File(dir, "$voiceId.bin"))
        }
      return PreparedSupertonic(
        dir = dir,
        signatureStamp = stamp,
        env = env,
        textEncoder = textEnc,
        latentDenoiser = denoiser,
        voiceDecoder = decoder,
        tokenizer = tokenizer,
        voiceStyles = voiceStyles,
      )
    } catch (t: Throwable) {
      runCatching { textEnc?.close() }
      runCatching { denoiser?.close() }
      runCatching { decoder?.close() }
      throw t
    } finally {
      runCatching { opts.close() }
    }
  }

  private fun readFloat32LittleEndian(file: File): FloatArray {
    val bytes = file.readBytes()
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    val floats = FloatArray(bytes.size / 4)
    buf.get(floats)
    return floats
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
    private const val SOURCE_SAMPLE_RATE_HZ = 44_100
    private const val BASE_CHUNK_SIZE = 512
    private const val CHUNK_COMPRESS_FACTOR = 6
    private const val LATENT_DIM = 24
    private const val STYLE_DIM = 128
    private const val LATENT_SIZE = BASE_CHUNK_SIZE * CHUNK_COMPRESS_FACTOR
    private const val DEFAULT_DENOISE_STEPS = 5

    internal val REQUIRED_FILES: List<String> =
      listOf(
        "text_encoder.onnx_data",
        "latent_denoiser.onnx",
        "latent_denoiser.onnx_data",
        "voice_decoder.onnx",
        "voice_decoder.onnx_data",
        "tokenizer.json",
      ) + SUPERTONIC_VOICES.map { "$it.bin" }

    private val DEFAULT_ENGINE_DISPATCHER =
      Executors.newSingleThreadExecutor { r ->
        Thread(r, "supertonic-tts-engine").apply { priority = Thread.NORM_PRIORITY }
      }.asCoroutineDispatcher()
  }
}
