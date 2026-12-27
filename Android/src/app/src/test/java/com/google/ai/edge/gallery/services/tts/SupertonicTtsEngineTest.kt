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

import ai.onnxruntime.OrtProvider
import android.content.ContextWrapper
import com.google.ai.edge.gallery.data.Accelerator
import com.google.ai.edge.gallery.data.BackendSpec
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelDownloadInfo
import com.google.ai.edge.gallery.data.RuntimeType
import com.google.ai.edge.gallery.data.TtsProfile
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SupertonicTtsEngineTest {

  @get:Rule val tempFolder = TemporaryFolder()

  @After
  fun tearDown() {
    TtsModelRegistry.registerAllowlistModels(emptyList())
  }

  @Test
  fun resolveSupertonicCandidateBackends_ordersWebGpuThenNnapiThenCpu() {
    assertEquals(
      listOf(
        SupertonicExecutionBackend.GPU_WEBGPU,
        SupertonicExecutionBackend.GPU_NNAPI,
        SupertonicExecutionBackend.CPU,
      ),
      resolveSupertonicCandidateBackends(
        setOf(OrtProvider.CPU, OrtProvider.NNAPI, OrtProvider.WEBGPU)
      ),
    )
    assertEquals(
      listOf(SupertonicExecutionBackend.GPU_NNAPI, SupertonicExecutionBackend.CPU),
      resolveSupertonicCandidateBackends(setOf(OrtProvider.CPU, OrtProvider.NNAPI)),
    )
    assertEquals(
      listOf(SupertonicExecutionBackend.CPU),
      resolveSupertonicCandidateBackends(setOf(OrtProvider.CPU)),
    )
    assertEquals(
      listOf(SupertonicExecutionBackend.CPU),
      resolveSupertonicCandidateBackends(
        setOf(OrtProvider.CPU, OrtProvider.NNAPI, OrtProvider.WEBGPU),
        allowGpu = false,
      ),
    )
  }

  @Test
  fun prepare_prefersVerifiedWebGpuBackendAndSynthesizesOnGpu() = runBlocking {
    val modelDir = createFakeSupertonicModelDir()
    val cpuOpened = mutableListOf<SupertonicExecutionBackend>()
    val bundles = mutableListOf<FakeSupertonicBundle>()

    val factory =
      object : SupertonicSessionFactory {
        override fun candidateBackends(): List<SupertonicExecutionBackend> =
          listOf(
            SupertonicExecutionBackend.GPU_WEBGPU,
            SupertonicExecutionBackend.GPU_NNAPI,
            SupertonicExecutionBackend.CPU,
          )

        override fun open(
          dir: File,
          backend: SupertonicExecutionBackend,
        ): SupertonicSessionBundle {
          if (backend == SupertonicExecutionBackend.CPU) cpuOpened.add(backend)
          return FakeSupertonicBundle(backend = backend).also(bundles::add)
        }
      }

    val engine =
      SupertonicTtsEngine(
        context = object : ContextWrapper(null) {},
        ioDispatcher = Dispatchers.Unconfined,
        sessionFactory = factory,
      )
    engine.prepare(TtsConfig(modelId = TtsModelIdentifier.SUPERTONIC_TTS_ONNX))

    assertEquals(SupertonicExecutionBackend.GPU_WEBGPU, engine.activeExecutionBackend)
    assertTrue(cpuOpened.isEmpty())
    assertTrue(engine.isModelLoaded(TtsModelIdentifier.SUPERTONIC_TTS_ONNX))

    val audioOutput = engine.synthesize("Hello world.") as TtsOutput.AudioStream
    val pcmChunks = audioOutput.flow.toList()
    assertTrue("Expected synthesized PCM audio", pcmChunks.sumOf { it.size } > 0)
    assertEquals(SupertonicExecutionBackend.GPU_WEBGPU, engine.activeExecutionBackend)
    // 1 warm-up call + 1 synthesis call = 2 duration predictions on WebGPU bundle.
    assertEquals(2, bundles.single().predictDurationCalls)

    engine.release()
    assertTrue(bundles.single().closed)
  }

  @Test
  fun prepare_fallsBackFromWebGpuAndNnapiToCpuOnInitOrWarmUpFailure() = runBlocking {
    val modelDir = createFakeSupertonicModelDir()
    val createdBundles = mutableListOf<FakeSupertonicBundle>()
    val factory =
      object : SupertonicSessionFactory {
        override fun candidateBackends(): List<SupertonicExecutionBackend> =
          listOf(
            SupertonicExecutionBackend.GPU_WEBGPU,
            SupertonicExecutionBackend.GPU_NNAPI,
            SupertonicExecutionBackend.CPU,
          )

        override fun open(
          dir: File,
          backend: SupertonicExecutionBackend,
        ): SupertonicSessionBundle =
          when (backend) {
            SupertonicExecutionBackend.GPU_WEBGPU ->
              throw IllegalStateException("WebGPU Vulkan adapter unavailable")
            SupertonicExecutionBackend.GPU_NNAPI ->
              FakeSupertonicBundle(
                backend = backend,
                durationProvider = { Float.NaN }, // fails GPU warm-up sanity check
              ).also(createdBundles::add)
            SupertonicExecutionBackend.CPU ->
              FakeSupertonicBundle(backend = backend).also(createdBundles::add)
          }
      }

    val engine =
      SupertonicTtsEngine(
        context = object : ContextWrapper(null) {},
        ioDispatcher = Dispatchers.Unconfined,
        sessionFactory = factory,
      )
    engine.prepare(TtsConfig(modelId = TtsModelIdentifier.SUPERTONIC_TTS_ONNX))

    assertEquals(SupertonicExecutionBackend.CPU, engine.activeExecutionBackend)
    val nnapiBundle = createdBundles.first { it.backend == SupertonicExecutionBackend.GPU_NNAPI }
    val cpuBundle = createdBundles.first { it.backend == SupertonicExecutionBackend.CPU }
    assertTrue("Failed NNAPI bundle must be closed before CPU fallback", nnapiBundle.closed)
    assertFalse(cpuBundle.closed)

    engine.release()
    assertTrue(cpuBundle.closed)
    assertTrue(modelDir.exists())
  }

  @Test
  fun prepare_fallsBackWhenGpuWarmUpProducesNonFiniteWaveform() = runBlocking {
    createFakeSupertonicModelDir()
    val createdBundles = mutableListOf<FakeSupertonicBundle>()
    val factory =
      object : SupertonicSessionFactory {
        override fun candidateBackends(): List<SupertonicExecutionBackend> =
          listOf(SupertonicExecutionBackend.GPU_WEBGPU, SupertonicExecutionBackend.CPU)

        override fun open(
          dir: File,
          backend: SupertonicExecutionBackend,
        ): SupertonicSessionBundle =
          FakeSupertonicBundle(
            backend = backend,
            wavProvider = { len ->
              if (backend.isGpu) FloatArray(len) { Float.NaN } else FloatArray(len) { 0.1f }
            },
          ).also(createdBundles::add)
      }

    val engine =
      SupertonicTtsEngine(
        context = object : ContextWrapper(null) {},
        ioDispatcher = Dispatchers.Unconfined,
        sessionFactory = factory,
      )
    engine.prepare(TtsConfig(modelId = TtsModelIdentifier.SUPERTONIC_TTS_ONNX))

    assertEquals(SupertonicExecutionBackend.CPU, engine.activeExecutionBackend)
    assertTrue(createdBundles.first { it.backend.isGpu }.closed)
    engine.release()
  }

  @Test
  fun synthesize_fallsBackAutomaticallyToCpuOnRuntimeGpuErrorAndRemembersFallback() = runBlocking {
    createFakeSupertonicModelDir()
    val openedBackends = mutableListOf<SupertonicExecutionBackend>()
    val bundles = mutableListOf<FakeSupertonicBundle>()
    var gpuSynthesizeCount = 0

    val factory =
      object : SupertonicSessionFactory {
        override fun candidateBackends(): List<SupertonicExecutionBackend> =
          listOf(SupertonicExecutionBackend.GPU_WEBGPU, SupertonicExecutionBackend.CPU)

        override fun open(
          dir: File,
          backend: SupertonicExecutionBackend,
        ): SupertonicSessionBundle {
          openedBackends.add(backend)
          return FakeSupertonicBundle(
            backend = backend,
            wavProvider = { len ->
              if (backend.isGpu) {
                gpuSynthesizeCount++
                // Warm-up (count == 1) succeeds; real chunk synthesis (count >= 2) fails on GPU.
                if (gpuSynthesizeCount >= 2) {
                  throw RuntimeException("WebGPU dispatch failed for sequence shape")
                }
              }
              FloatArray(len) { 0.15f }
            },
          ).also(bundles::add)
        }
      }

    val engine =
      SupertonicTtsEngine(
        context = object : ContextWrapper(null) {},
        ioDispatcher = Dispatchers.Unconfined,
        sessionFactory = factory,
      )
    engine.prepare(TtsConfig(modelId = TtsModelIdentifier.SUPERTONIC_TTS_ONNX))
    assertEquals(SupertonicExecutionBackend.GPU_WEBGPU, engine.activeExecutionBackend)

    val stream =
      engine.synthesize("First sentence. Second sentence.") as TtsOutput.AudioStream
    val chunks = stream.flow.toList()
    assertTrue("Expected recovered CPU audio bytes", chunks.sumOf { it.size } > 0)
    assertEquals(SupertonicExecutionBackend.CPU, engine.activeExecutionBackend)
    val gpuBundle = bundles.first { it.backend == SupertonicExecutionBackend.GPU_WEBGPU }
    assertTrue("Runtime-failed GPU bundle must be closed after CPU switch", gpuBundle.closed)

    // Subsequent release() + prepare() directly uses remembered CPU fallback without retrying GPU.
    engine.release()
    val openedBeforeReprepare = openedBackends.size
    engine.prepare(TtsConfig(modelId = TtsModelIdentifier.SUPERTONIC_TTS_ONNX))
    assertEquals(SupertonicExecutionBackend.CPU, engine.activeExecutionBackend)
    assertEquals(listOf(SupertonicExecutionBackend.CPU), openedBackends.drop(openedBeforeReprepare))
    engine.release()
  }

  private fun createFakeSupertonicModelDir(): File {
    val dir = tempFolder.newFolder("supertonic_onnx")
    File(dir, "duration_predictor.onnx").writeBytes(byteArrayOf(1))
    File(dir, "text_encoder.onnx").writeBytes(byteArrayOf(1))
    File(dir, "vector_estimator.onnx").writeBytes(byteArrayOf(1))
    File(dir, "vocoder.onnx").writeBytes(byteArrayOf(1))
    File(dir, "tts.json")
      .writeText(
        """{"ae":{"sample_rate":44100,"base_chunk_size":512},"ttl":{"chunk_compress_factor":6,"latent_dim":24}}""",
        Charsets.UTF_8,
      )
    val indexerJson = IntArray(128) { it }.joinToString(prefix = "[", postfix = "]")
    File(dir, "unicode_indexer.json").writeText(indexerJson, Charsets.UTF_8)
    val styleJson =
      """{"style_ttl":{"dims":[1,1,1],"type":"float32","data":[[[0.1]]]},"style_dp":{"dims":[1,1,1],"type":"float32","data":[[[0.1]]]}}"""
    for (voice in SUPERTONIC_VOICES) {
      File(dir, "$voice.json").writeText(styleJson, Charsets.UTF_8)
    }

    val model =
      Model(
        name = "Supertonic 3 TTS (ONNX)",
        modelId = "Supertone/supertonic-3",
        downloadInfo =
          ModelDownloadInfo(
            downloadFileName = "duration_predictor.onnx",
            localModelFilePathOverride = File(dir, "duration_predictor.onnx").absolutePath,
          ),
        backendSpec =
          BackendSpec(
            runtimeType = RuntimeType.LITERT_LM,
            accelerators = listOf(Accelerator.GPU, Accelerator.CPU),
          ),
        ttsProfile = TtsProfile(engineModelId = TtsModelIdentifier.SUPERTONIC_TTS_ONNX),
      )
    TtsModelRegistry.registerAllowlistModels(listOf(model))
    return dir
  }

  private class FakeSupertonicBundle(
    override val backend: SupertonicExecutionBackend,
    private val durationProvider: () -> Float = { 0.25f },
    private val wavProvider: (Int) -> FloatArray = { len -> FloatArray(len) { 0.2f } },
  ) : SupertonicSessionBundle {
    var predictDurationCalls = 0
    var closed = false

    override fun predictDuration(
      textIds: LongArray,
      textMask: FloatArray,
      style: SupertonicVoiceStyle,
    ): Float {
      predictDurationCalls++
      return durationProvider()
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
      val sampleCount = maxOf(1, latentLen * audioConfig.chunkSize)
      return wavProvider(sampleCount)
    }

    override fun close() {
      closed = true
    }
  }
}
