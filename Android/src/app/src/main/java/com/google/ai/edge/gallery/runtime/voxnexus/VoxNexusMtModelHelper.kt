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

package com.google.ai.edge.gallery.runtime.voxnexus

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.ai.edge.gallery.data.Accelerator
import com.google.ai.edge.gallery.data.ConfigKeys
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.markInitializationFailed
import com.google.ai.edge.gallery.data.markInitializationStarted
import com.google.ai.edge.gallery.data.markInitialized
import com.google.ai.edge.gallery.runtime.CleanUpListener
import com.google.ai.edge.gallery.runtime.EXTRA_CONTEXT_MAX_OUTPUT_TOKENS
import com.google.ai.edge.gallery.runtime.LlmModelHelper
import com.google.ai.edge.gallery.runtime.ResultListener
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ToolProvider
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "AGVoxNexusMtHelper"

private fun safeLogD(message: String) {
  runCatching { Log.d(TAG, message) }
}

private fun safeLogI(message: String) {
  runCatching { Log.i(TAG, message) }
}

private fun safeLogW(message: String) {
  runCatching { Log.w(TAG, message) }
}

private fun safeLogE(message: String, error: Throwable) {
  runCatching { Log.e(TAG, message, error) }
}

/** Execution backend chosen for VoxNexus-MT ONNX Runtime sessions. */
internal enum class VoxNexusExecutionBackend(val label: String, val isGpu: Boolean) {
  GPU_WEBGPU("GPU (WebGPU)", isGpu = true),
  CPU("CPU", isGpu = false),
}

internal fun resolveVoxNexusCandidateBackends(
  preferredAccelerator: Accelerator?,
  supportedAccelerators: List<Accelerator>,
  availableProviders: Set<OrtProvider>,
): List<VoxNexusExecutionBackend> = buildList {
  val gpuRequested =
    preferredAccelerator == Accelerator.GPU && Accelerator.GPU in supportedAccelerators
  if (gpuRequested && OrtProvider.WEBGPU in availableProviders) {
    add(VoxNexusExecutionBackend.GPU_WEBGPU)
  }
  add(VoxNexusExecutionBackend.CPU)
}

/** Graph dimensions and special token IDs read cleanly from ONNX metadata (with verified defaults). */
internal data class VoxNexusMetadata(
  val bosTokenId: Long = 2L,
  val eosTokenId: Long = 1L,
  val padTokenId: Long = 0L,
  val decoderStartTokenId: Long = 2L,
  val numDecoderLayers: Int = 6,
  val numKeyValueHeads: Int = 1,
  val headDim: Int = 256,
  val cacheCapacity: Int = DEFAULT_CACHE_CAPACITY,
  val vocabSize: Int = DEFAULT_VOCAB_SIZE,
) {
  val selfCacheElementCount: Int
    get() = numDecoderLayers * numKeyValueHeads * cacheCapacity * headDim

  val selfCacheShape: LongArray
    get() =
      longArrayOf(
        numDecoderLayers.toLong(),
        1L,
        numKeyValueHeads.toLong(),
        cacheCapacity.toLong(),
        headDim.toLong(),
      )

  companion object {
    const val DEFAULT_CACHE_CAPACITY = 512
    const val DEFAULT_VOCAB_SIZE = 128219
  }
}

/** Loaded encoder/decoder ONNX Runtime pair for a single VoxNexus translation model. */
internal interface VoxNexusSessionBundle : AutoCloseable {
  val backend: VoxNexusExecutionBackend
  val metadata: VoxNexusMetadata

  fun translateChunk(
    inputIds: LongArray,
    maxNewTokens: Int,
    cancelled: AtomicBoolean,
    onTokenId: (Int) -> Unit,
  )
}

internal interface VoxNexusSessionFactory {
  fun availableProviders(): Set<OrtProvider>

  fun open(
    modelDir: File,
    encoderFileName: String,
    backend: VoxNexusExecutionBackend,
  ): VoxNexusSessionBundle
}

internal class OrtVoxNexusSessionBundle(
  override val backend: VoxNexusExecutionBackend,
  override val metadata: VoxNexusMetadata,
  private val env: OrtEnvironment,
  private val encoderSession: OrtSession,
  private val decoderSession: OrtSession,
) : VoxNexusSessionBundle {

  override fun translateChunk(
    inputIds: LongArray,
    maxNewTokens: Int,
    cancelled: AtomicBoolean,
    onTokenId: (Int) -> Unit,
  ) {
    val seqLen = inputIds.size
    if (seqLen <= 0) return

    val maskArr = LongArray(seqLen) { 1L }
    val encShape = longArrayOf(1L, seqLen.toLong())
    var encTokensTensor: OnnxTensor? = null
    var encMaskTensor: OnnxTensor? = null
    var encoderResult: OrtSession.Result? = null
    var prevDecoderResult: OrtSession.Result? = null
    var initKCacheTensor: OnnxTensor? = null
    var initVCacheTensor: OnnxTensor? = null
    var stepTokensTensor: OnnxTensor? = null
    var stepOffsetTensor: OnnxTensor? = null

    try {
      encTokensTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(inputIds), encShape)
      encMaskTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(maskArr), encShape)

      encoderResult =
        encoderSession.run(mapOf("tokens" to encTokensTensor, "attention_mask" to encMaskTensor))
      val crossKTensor = findOutputTensor(encoderResult, "n_layer_cross_k", fallbackIndex = 0)
      val crossVTensor = findOutputTensor(encoderResult, "n_layer_cross_v", fallbackIndex = 1)

      val maxSteps = maxNewTokens.coerceIn(1, metadata.cacheCapacity)
      val logitsBuffer = FloatArray(metadata.vocabSize)
      val zeroCache = FloatArray(metadata.selfCacheElementCount)
      val cacheShape = metadata.selfCacheShape
      val stepTokenShape = longArrayOf(1L, 1L)
      val offsetShape = longArrayOf(1L)

      var nextTokenId = metadata.decoderStartTokenId
      var lastEmittedTokenId = -1L
      var repeatedTokenRun = 0

      for (step in 0 until maxSteps) {
        if (cancelled.get()) {
          throw CancellationException("VoxNexus translation cancelled")
        }

        stepTokensTensor?.close()
        stepTokensTensor = null
        stepOffsetTensor?.close()
        stepOffsetTensor = null

        stepTokensTensor =
          OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(nextTokenId)), stepTokenShape)
        stepOffsetTensor =
          OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(step.toLong())), offsetShape)

        val inKCache: OnnxTensor
        val inVCache: OnnxTensor
        if (prevDecoderResult == null) {
          initKCacheTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(zeroCache), cacheShape)
          initVCacheTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(zeroCache), cacheShape)
          inKCache = initKCacheTensor
          inVCache = initVCacheTensor
        } else {
          inKCache =
            findOutputTensor(prevDecoderResult, "out_n_layer_self_k_cache", fallbackIndex = 1)
          inVCache =
            findOutputTensor(prevDecoderResult, "out_n_layer_self_v_cache", fallbackIndex = 2)
        }

        val inputs =
          mapOf(
            "tokens" to stepTokensTensor,
            "in_n_layer_self_k_cache" to inKCache,
            "in_n_layer_self_v_cache" to inVCache,
            "n_layer_cross_k" to crossKTensor,
            "n_layer_cross_v" to crossVTensor,
            "attention_mask" to encMaskTensor,
            "offset" to stepOffsetTensor,
          )
        val stepResult = decoderSession.run(inputs)

        initKCacheTensor?.close()
        initKCacheTensor = null
        initVCacheTensor?.close()
        initVCacheTensor = null
        prevDecoderResult?.close()
        prevDecoderResult = stepResult

        val logitsTensor = findOutputTensor(stepResult, "logits", fallbackIndex = 0)
        val predicted = argmaxVocab(logitsTensor.floatBuffer, logitsBuffer)
        if (predicted.toLong() == metadata.eosTokenId || predicted.toLong() == metadata.padTokenId) {
          break
        }

        if (predicted.toLong() == lastEmittedTokenId) {
          repeatedTokenRun++
          if (repeatedTokenRun >= MAX_CONSECUTIVE_REPEAT_TOKENS) {
            safeLogW("Stopping VoxNexus decoding after $repeatedTokenRun repeated token $predicted")
            break
          }
        } else {
          lastEmittedTokenId = predicted.toLong()
          repeatedTokenRun = 0
        }

        onTokenId(predicted)
        nextTokenId = predicted.toLong()
      }
    } finally {
      runCatching { stepTokensTensor?.close() }
      runCatching { stepOffsetTensor?.close() }
      runCatching { initKCacheTensor?.close() }
      runCatching { initVCacheTensor?.close() }
      runCatching { prevDecoderResult?.close() }
      runCatching { encoderResult?.close() }
      runCatching { encMaskTensor?.close() }
      runCatching { encTokensTensor?.close() }
    }
  }

  private fun findOutputTensor(
    result: OrtSession.Result,
    name: String,
    fallbackIndex: Int,
  ): OnnxTensor {
    val byName = result.get(name)
    val value = if (byName.isPresent) byName.get() else result.get(fallbackIndex)
    return value as OnnxTensor
  }

  private fun argmaxVocab(fb: FloatBuffer, scratch: FloatArray): Int {
    val dup = fb.duplicate()
    val count = minOf(dup.remaining(), scratch.size)
    if (count <= 0) return metadata.eosTokenId.toInt()
    dup.get(scratch, 0, count)
    var bestIdx = 0
    var bestVal = Float.NEGATIVE_INFINITY
    for (i in 0 until count) {
      val v = scratch[i]
      if (v > bestVal) {
        bestVal = v
        bestIdx = i
      }
    }
    return bestIdx
  }

  override fun close() {
    runCatching { decoderSession.close() }
    runCatching { encoderSession.close() }
  }

  companion object {
    private const val MAX_CONSECUTIVE_REPEAT_TOKENS = 20
  }
}

internal object DefaultOrtVoxNexusSessionFactory : VoxNexusSessionFactory {
  override fun availableProviders(): Set<OrtProvider> =
    runCatching { OrtEnvironment.getAvailableProviders() }.getOrDefault(emptySet())

  override fun open(
    modelDir: File,
    encoderFileName: String,
    backend: VoxNexusExecutionBackend,
  ): VoxNexusSessionBundle {
    val env = OrtEnvironment.getEnvironment()
    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    val opts =
      OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(threads)
        when (backend) {
          VoxNexusExecutionBackend.GPU_WEBGPU -> addWebGPU(emptyMap())
          VoxNexusExecutionBackend.CPU -> Unit
        }
      }
    var encoderSession: OrtSession? = null
    var decoderSession: OrtSession? = null
    try {
      encoderSession = env.createSession(File(modelDir, encoderFileName).absolutePath, opts)
      decoderSession = env.createSession(File(modelDir, "decoder.onnx").absolutePath, opts)
      val meta = readMetadata(encoderSession, decoderSession)
      return OrtVoxNexusSessionBundle(
        backend = backend,
        metadata = meta,
        env = env,
        encoderSession = encoderSession,
        decoderSession = decoderSession,
      )
    } catch (t: Throwable) {
      runCatching { decoderSession?.close() }
      runCatching { encoderSession?.close() }
      throw t
    } finally {
      runCatching { opts.close() }
    }
  }

  private fun readMetadata(encoder: OrtSession, decoder: OrtSession): VoxNexusMetadata {
    val props =
      buildMap<String, String> {
        runCatching { encoder.metadata.customMetadata }.getOrNull()?.let(::putAll)
        runCatching { decoder.metadata.customMetadata }.getOrNull()?.let(::putAll)
      }
    fun intProp(key: String, defaultValue: Int): Int =
      props[key]?.toIntOrNull()?.takeIf { it > 0 } ?: defaultValue
    fun longProp(key: String, defaultValue: Long): Long =
      props[key]?.toLongOrNull()?.takeIf { it >= 0L } ?: defaultValue

    return VoxNexusMetadata(
      bosTokenId = longProp("bos_token_id", 2L),
      eosTokenId = longProp("eos_token_id", 1L),
      padTokenId = longProp("pad_token_id", 0L),
      decoderStartTokenId = longProp("decoder_start_token_id", longProp("bos_token_id", 2L)),
      numDecoderLayers = intProp("num_decoder_layers", 6),
      numKeyValueHeads = intProp("num_key_value_heads", 1),
      headDim = intProp("head_dim", 256),
      cacheCapacity = intProp("cache_capacity", VoxNexusMetadata.DEFAULT_CACHE_CAPACITY),
      vocabSize = intProp("vocab_size", VoxNexusMetadata.DEFAULT_VOCAB_SIZE),
    )
  }
}

internal class VoxNexusModelInstance(
  val modelDir: File,
  val encoderFileName: String,
  val tokenizer: VoxNexusTokenizer,
  @Volatile var bundle: VoxNexusSessionBundle,
) {
  val mutex = Mutex()
  val fallbackScope: CoroutineScope =
    CoroutineScope(SupervisorJob() + VoxNexusMtModelHelper.ioDispatcher)
  @Volatile var activeCancelFlag: AtomicBoolean? = null

  fun close() {
    activeCancelFlag?.set(true)
    fallbackScope.cancel()
    bundle.close()
  }
}

/**
 * [LlmModelHelper] implementation for ONNX `VoxNexus-MT-0.6B` seq2seq translation models (`-int4`
 * and `-int8`).
 */
object VoxNexusMtModelHelper : LlmModelHelper {

  internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO
  internal var sessionFactory: VoxNexusSessionFactory = DefaultOrtVoxNexusSessionFactory

  private val cleanUpListeners = ConcurrentHashMap<String, CleanUpListener>()

  override fun initialize(
    context: Context,
    model: Model,
    taskId: String,
    supportImage: Boolean,
    supportAudio: Boolean,
    onDone: (String) -> Unit,
    systemInstruction: Contents?,
    tools: List<ToolProvider>,
    enableConversationConstrainedDecoding: Boolean,
    initialMessages: List<Message>,
    coroutineScope: CoroutineScope?,
    enableResponseFormat: Boolean,
  ) {
    if (model.instance is VoxNexusModelInstance) {
      safeLogD("Model '${model.name}' already initialized in VoxNexusMtModelHelper. Skipping.")
      model.markInitialized()
      onDone("")
      return
    }
    val error = loadInternal(context = context, model = model)
    onDone(error ?: "")
  }

  override suspend fun loadModel(
    context: Context,
    model: Model,
    taskId: String,
    supportImage: Boolean,
    supportAudio: Boolean,
    onProgress: (String) -> Unit,
  ): String? =
    withContext(ioDispatcher) {
      if (model.instance is VoxNexusModelInstance) {
        model.markInitialized()
        return@withContext null
      }
      onProgress("Loading VoxNexus translation engine…")
      loadInternal(context = context, model = model)
    }

  private fun loadInternal(context: Context, model: Model): String? {
    model.markInitializationStarted()
    return try {
      val encoderFile = File(model.getPath(context))
      val modelDir =
        encoderFile.parentFile
          ?: throw IllegalStateException("Invalid storage path for ${model.name}")
      ensureRequiredFilesPresent(modelDir = modelDir, encoderFileName = encoderFile.name)

      val tokenizer = VoxNexusTokenizer.load(modelDir)
      val candidates =
        resolveVoxNexusCandidateBackends(
          preferredAccelerator = model.currentAccelerator,
          supportedAccelerators = model.backendSpec.accelerators,
          availableProviders = sessionFactory.availableProviders(),
        )
      var loadedBundle: VoxNexusSessionBundle? = null
      var lastError: Throwable? = null
      for (backend in candidates) {
        try {
          loadedBundle = sessionFactory.open(modelDir, encoderFile.name, backend)
          safeLogI("Loaded '${model.name}' on ${backend.label}")
          break
        } catch (t: Throwable) {
          safeLogW("Failed to open '${model.name}' with ${backend.label}: ${t.message}")
          lastError = t
        }
      }
      val bundle =
        loadedBundle
          ?: throw (lastError
            ?: IllegalStateException("Unable to initialize ONNX sessions for ${model.name}"))

      model.instance =
        VoxNexusModelInstance(
          modelDir = modelDir,
          encoderFileName = encoderFile.name,
          tokenizer = tokenizer,
          bundle = bundle,
        )
      null
    } catch (t: Throwable) {
      safeLogE("Initialization failed for '${model.name}'", t)
      model.markInitializationFailed(t)
      t.message?.takeIf { it.isNotBlank() } ?: "Failed to initialize ${model.name}."
    }
  }

  private fun ensureRequiredFilesPresent(modelDir: File, encoderFileName: String) {
    val requiredFiles =
      listOf(encoderFileName, "decoder.onnx", "shared_weights.data", "tokenizer.json")
    for (name in requiredFiles) {
      val file = File(modelDir, name)
      if (!file.isFile || file.length() <= 0L) {
        throw IllegalStateException(
          "Missing or empty VoxNexus model file '$name' in ${modelDir.absolutePath}."
        )
      }
    }
  }

  override fun resetConversation(
    model: Model,
    supportImage: Boolean,
    supportAudio: Boolean,
    systemInstruction: Contents?,
    tools: List<ToolProvider>,
    enableConversationConstrainedDecoding: Boolean,
    initialMessages: List<Message>,
    enableResponseFormat: Boolean,
  ) {
    val instance = model.instance as? VoxNexusModelInstance ?: return
    instance.activeCancelFlag?.set(false)
  }

  override fun resetConversationOrThrow(
    model: Model,
    supportImage: Boolean,
    supportAudio: Boolean,
    systemInstruction: Contents?,
    tools: List<ToolProvider>,
    enableConversationConstrainedDecoding: Boolean,
    initialMessages: List<Message>,
    enableResponseFormat: Boolean,
  ) {
    val instance =
      model.instance as? VoxNexusModelInstance
        ?: throw IllegalStateException("VoxNexus model '${model.name}' is not loaded.")
    instance.activeCancelFlag?.set(false)
  }

  override fun cleanUp(model: Model, onDone: () -> Unit) {
    val instance = model.instance as? VoxNexusModelInstance
    if (instance == null) {
      onDone()
      return
    }
    cleanUpListeners.remove(model.name)?.invoke()
    runCatching { instance.close() }
    model.instance = null
    onDone()
  }

  override fun runInference(
    model: Model,
    input: String,
    resultListener: ResultListener,
    cleanUpListener: CleanUpListener,
    onError: (message: String) -> Unit,
    images: List<Bitmap>,
    audioClips: List<ByteArray>,
    coroutineScope: CoroutineScope?,
    extraContext: Map<String, String>,
    responseJsonSchema: String?,
  ) {
    val instance = model.instance as? VoxNexusModelInstance
    if (instance == null) {
      onError("VoxNexus translation model '${model.name}' is not initialized.")
      return
    }

    cleanUpListeners[model.name] = cleanUpListener
    val localCancel = AtomicBoolean(false)
    val scope = coroutineScope ?: instance.fallbackScope

    scope.launch(ioDispatcher) {
      var callbackDelivered = false
      try {
        instance.mutex.withLock {
          instance.activeCancelFlag = localCancel
          try {
            val request = VoxNexusLanguageMapper.extractRequest(input, extraContext)
            if (request.sourceText.isBlank()) {
              resultListener("", true, null)
              callbackDelivered = true
              return@withLock
            }

            val srcFlores =
              VoxNexusLanguageMapper.resolveSourceFloresCode(
                text = request.sourceText,
                explicitSourceFlores = request.explicitSourceFloresCode,
                targetFloresCode = request.targetFloresCode,
              )
            val tgtFlores = request.targetFloresCode

            if (!instance.tokenizer.supportsFloresLanguage(srcFlores)) {
              throw IllegalArgumentException(
                "VoxNexus-MT-0.6B does not support source language '${VoxNexusLanguageMapper.displayNameForFlores(srcFlores)}'."
              )
            }
            if (!instance.tokenizer.supportsFloresLanguage(tgtFlores)) {
              throw IllegalArgumentException(
                "VoxNexus-MT-0.6B does not support target language '${request.targetLabel}'."
              )
            }

            if (srcFlores == tgtFlores) {
              resultListener(request.sourceText, true, null)
              callbackDelivered = true
              return@withLock
            }

            val requestedMaxTokens =
              extraContext[EXTRA_CONTEXT_MAX_OUTPUT_TOKENS]?.toIntOrNull()
                ?: model.getIntConfigValue(
                  key = ConfigKeys.MAX_TOKENS,
                  defaultValue = instance.bundle.metadata.cacheCapacity,
                )
            val maxNewTokens =
              requestedMaxTokens.coerceIn(1, instance.bundle.metadata.cacheCapacity)

            val chunks =
              VoxNexusLanguageMapper.splitTextForTokenBudget(
                text = request.sourceText,
                tokenCounter = { piece -> instance.tokenizer.encodeText(piece).size },
              )

            var hasEmittedAnyText = false
            var lastEmittedChar: Char? = null

            for ((chunkIndex, chunk) in chunks.withIndex()) {
              if (localCancel.get() || !currentCoroutineContext().isActive) {
                throw CancellationException("VoxNexus translation cancelled")
              }
              val inputIds =
                instance.tokenizer.buildTranslationInputIds(
                  text = chunk,
                  srcFloresCode = srcFlores,
                  tgtFloresCode = tgtFlores,
                )

              var pendingSeparator = chunkIndex > 0 && hasEmittedAnyText
              var trimmedFirstToken = chunkIndex == 0 && !hasEmittedAnyText

              val chunkOutput =
                translateChunkWithCpuFallback(
                  instance = instance,
                  inputIds = inputIds,
                  maxNewTokens = maxNewTokens,
                  cancelled = localCancel,
                  canFallbackToCpu = !hasEmittedAnyText,
                  onDelta = { rawPiece ->
                    if (rawPiece.isEmpty()) return@translateChunkWithCpuFallback
                    var piece = rawPiece
                    if (trimmedFirstToken) {
                      piece = piece.trimStart()
                      if (piece.isEmpty()) return@translateChunkWithCpuFallback
                      trimmedFirstToken = false
                    }
                    if (pendingSeparator) {
                      pendingSeparator = false
                      if (needsInterChunkSpace(lastEmittedChar, piece.first())) {
                        resultListener(" ", false, null)
                      }
                    }
                    lastEmittedChar = piece.last()
                    hasEmittedAnyText = true
                    resultListener(piece, false, null)
                  },
                )
              if (chunkOutput.isEmpty() && pendingSeparator) {
                pendingSeparator = false
              }
            }

            if (localCancel.get() || !currentCoroutineContext().isActive) {
              cleanUpListener()
              callbackDelivered = true
            } else {
              resultListener("", true, null)
              callbackDelivered = true
            }
          } finally {
            if (instance.activeCancelFlag === localCancel) {
              instance.activeCancelFlag = null
            }
          }
        }
      } catch (_: CancellationException) {
        if (!callbackDelivered) {
          cleanUpListener()
        }
      } catch (t: Throwable) {
        safeLogE("VoxNexus inference failed for '${model.name}'", t)
        if (!callbackDelivered) {
          onError(t.message?.takeIf { it.isNotBlank() } ?: "VoxNexus translation failed.")
        }
      } finally {
        cleanUpListeners.remove(model.name, cleanUpListener)
      }
    }
  }

  private fun translateChunkWithCpuFallback(
    instance: VoxNexusModelInstance,
    inputIds: LongArray,
    maxNewTokens: Int,
    cancelled: AtomicBoolean,
    canFallbackToCpu: Boolean,
    onDelta: (String) -> Unit,
  ): String {
    val activeBundle = instance.bundle
    try {
      return runSingleChunkDecode(
        bundle = activeBundle,
        tokenizer = instance.tokenizer,
        inputIds = inputIds,
        maxNewTokens = maxNewTokens,
        cancelled = cancelled,
        onDelta = onDelta,
      )
    } catch (t: Throwable) {
      if (t is CancellationException) throw t
      if (!activeBundle.backend.isGpu || !canFallbackToCpu) {
        throw t
      }
      safeLogW(
        "WebGPU execution failed (${t.message}); falling back permanently to CPU for VoxNexus.",
      )
      val cpuBundle =
        sessionFactory.open(
          modelDir = instance.modelDir,
          encoderFileName = instance.encoderFileName,
          backend = VoxNexusExecutionBackend.CPU,
        )
      instance.bundle = cpuBundle
      runCatching { activeBundle.close() }
      return runSingleChunkDecode(
        bundle = cpuBundle,
        tokenizer = instance.tokenizer,
        inputIds = inputIds,
        maxNewTokens = maxNewTokens,
        cancelled = cancelled,
        onDelta = onDelta,
      )
    }
  }

  private fun runSingleChunkDecode(
    bundle: VoxNexusSessionBundle,
    tokenizer: VoxNexusTokenizer,
    inputIds: LongArray,
    maxNewTokens: Int,
    cancelled: AtomicBoolean,
    onDelta: (String) -> Unit,
  ): String {
    val decoder = tokenizer.createStreamingDecoder()
    val full = StringBuilder()
    bundle.translateChunk(
      inputIds = inputIds,
      maxNewTokens = maxNewTokens,
      cancelled = cancelled,
    ) { tokenId ->
      val delta = decoder.accept(tokenId)
      if (delta.isNotEmpty()) {
        full.append(delta)
        onDelta(delta)
      }
    }
    val tail = decoder.flush()
    if (tail.isNotEmpty()) {
      full.append(tail)
      onDelta(tail)
    }
    return full.toString()
  }

  private fun needsInterChunkSpace(prevChar: Char?, nextChar: Char): Boolean {
    if (prevChar == null || prevChar.isWhitespace() || nextChar.isWhitespace()) return false
    return prevChar.isLetterOrDigit() && nextChar.isLetterOrDigit()
  }

  override fun stopResponse(model: Model) {
    val instance = model.instance as? VoxNexusModelInstance ?: return
    instance.activeCancelFlag?.set(true)
  }

  override suspend fun countTokens(model: Model, text: String): Int? =
    withContext(ioDispatcher) {
      val instance = model.instance as? VoxNexusModelInstance ?: return@withContext null
      runCatching { instance.tokenizer.encodeText(text).size }.getOrNull()
    }

  override suspend fun countInputTokens(model: Model, input: String): Int? =
    withContext(ioDispatcher) {
      val instance = model.instance as? VoxNexusModelInstance ?: return@withContext null
      runBlockingSafeCount(instance, input)
    }

  private fun runBlockingSafeCount(instance: VoxNexusModelInstance, input: String): Int? =
    runCatching {
      val req = VoxNexusLanguageMapper.extractRequest(input, emptyMap())
      val src =
        runCatching {
          runBlocking {
            VoxNexusLanguageMapper.resolveSourceFloresCode(
              text = req.sourceText,
              explicitSourceFlores = req.explicitSourceFloresCode,
              targetFloresCode = req.targetFloresCode,
            )
          }
        }.getOrDefault("eng_Latn")
      instance.tokenizer.buildTranslationInputIds(req.sourceText, src, req.targetFloresCode).size
    }.getOrNull()
}
