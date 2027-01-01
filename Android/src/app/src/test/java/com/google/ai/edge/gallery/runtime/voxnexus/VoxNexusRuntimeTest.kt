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

import ai.onnxruntime.OrtProvider
import android.content.Context
import android.content.ContextWrapper
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranslationPromptHelper
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.ALL_SUPPORTED_LANGUAGES
import com.google.ai.edge.gallery.data.Accelerator
import com.google.ai.edge.gallery.data.BackendSpec
import com.google.ai.edge.gallery.data.Config
import com.google.ai.edge.gallery.data.ConfigKeys
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelDownloadInfo
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.data.SegmentedButtonConfig
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.runtime.LlmModelHelper
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.gallery.ui.llmchat.LlmChatModelHelper
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VoxNexusRuntimeTest {

  private val tempDirs = mutableListOf<File>()

  @After
  fun tearDown() {
    VoxNexusMtModelHelper.sessionFactory = DefaultOrtVoxNexusSessionFactory
    VoxNexusMtModelHelper.ioDispatcher = Dispatchers.IO
    for (dir in tempDirs) {
      dir.deleteRecursively()
    }
    tempDirs.clear()
  }

  private fun syntheticTokenizerJson(): String =
    """
    {
      "added_tokens": [
        {"id": 0, "content": "<pad>", "special": true, "normalized": false},
        {"id": 1, "content": "<eos>", "special": true, "normalized": false},
        {"id": 2, "content": "<bos>", "special": true, "normalized": false},
        {"id": 3, "content": "<unk>", "special": true, "normalized": false},
        {"id": 30, "content": "<src=eng_Latn>", "special": true, "normalized": false},
        {"id": 31, "content": "<tgt=fra_Latn>", "special": true, "normalized": false},
        {"id": 32, "content": "<src=zho_Hans>", "special": true, "normalized": false},
        {"id": 33, "content": "<tgt=zho_Hans>", "special": true, "normalized": false},
        {"id": 34, "content": "<tgt=eng_Latn>", "special": true, "normalized": false},
        {"id": 35, "content": "<src=fra_Latn>", "special": true, "normalized": false}
      ],
      "model": {
        "unk_token": "<unk>",
        "vocab": {
          "<pad>": 0,
          "<eos>": 1,
          "<bos>": 2,
          "<unk>": 3,
          "h": 4,
          "i": 5,
          "hi": 6,
          "\u2581": 7,
          "a": 8,
          "\u2581a": 9,
          "B": 10,
          "o": 11,
          "n": 12,
          "j": 13,
          "u": 14,
          "r": 15,
          "Bonjour": 16,
          "\u2581monde": 17,
          "<0xE4>": 20,
          "<0xB8>": 21,
          "<0xAD>": 22
        },
        "merges": [
          ["h", "i"],
          ["\u2581", "a"]
        ]
      }
    }
    """.trimIndent()

  private fun createFakeModelDir(withAllFiles: Boolean = true): File {
    val dir = Files.createTempDirectory("voxnexus_test_").toFile()
    tempDirs.add(dir)
    File(dir, "encoder.onnx").writeBytes(byteArrayOf(1, 2, 3))
    if (withAllFiles) {
      File(dir, "decoder.onnx").writeBytes(byteArrayOf(4, 5, 6))
      File(dir, "shared_weights.data").writeBytes(byteArrayOf(7, 8, 9))
      File(dir, "tokenizer.json").writeText(syntheticTokenizerJson(), Charsets.UTF_8)
      File(dir, "tokenizer_config.json").writeText("""{"bos_token":"<bos>","eos_token":"<eos>"}""")
    }
    return dir
  }

  private fun dummyContext(): Context = ContextWrapper(null)

  private fun makeVoxNexusModel(
    name: String,
    modelId: String,
    modelDir: File,
    accelerators: List<Accelerator>,
  ): Model {
    val config: List<Config> =
      listOf(
        SegmentedButtonConfig(
          key = ConfigKeys.ACCELERATOR,
          defaultValue = accelerators.first().label,
          options = accelerators.map { it.label },
        )
      )
    return Model(
        name = name,
        modelId = modelId,
        declaredModelType = ModelType.TASK,
        downloadInfo =
          ModelDownloadInfo(
            downloadFileName = "encoder.onnx",
            localModelFilePathOverride = File(modelDir, "encoder.onnx").absolutePath,
          ),
        backendSpec = BackendSpec(accelerators = accelerators),
        configs = config,
      )
      .apply { preProcess() }
  }

  @Test
  fun tokenizer_bpeByteFallbackAndStreamingDecodeWork() {
    val tok = VoxNexusTokenizer.loadFromJson(syntheticTokenizerJson())
    assertTrue(tok.supportsFloresLanguage("eng_Latn"))
    assertTrue(tok.supportsFloresLanguage("fra_Latn"))
    assertFalse(tok.supportsFloresLanguage("ces_Latn"))

    // "hi a中" -> "hi"(6) + "\u2581a"(9) + UTF-8 bytes of '中' (20, 21, 22)
    val encoded = tok.buildTranslationInputIds("hi a中", "eng_Latn", "fra_Latn")
    assertArrayEquals(longArrayOf(2L, 30L, 31L, 6L, 9L, 20L, 21L, 22L, 1L), encoded)

    // Streaming UTF-8 decode across splits of <0xE4><0xB8><0xAD> plus metaspace.
    val stream = tok.createStreamingDecoder()
    assertEquals("", stream.accept(2)) // <bos> skipped
    assertEquals("", stream.accept(30)) // <src=...> skipped
    assertEquals("", stream.accept(20)) // partial UTF-8 lead byte
    assertEquals("", stream.accept(21)) // second UTF-8 byte
    assertEquals("中", stream.accept(22)) // third byte completes '中'
    assertEquals("Bonjour", stream.accept(16))
    assertEquals(" monde", stream.accept(17))
    assertEquals("", stream.accept(1)) // <eos> skipped
    assertEquals("", stream.flush())
  }

  @Test
  fun languageMapper_mapsAllUiAndFloresCodesAndChunksLongText() = runBlocking {
    assertEquals(33, VoxNexusLanguageMapper.SUPPORTED_FLORES_CODES.size)
    for (lang in ALL_SUPPORTED_LANGUAGES) {
      val code = VoxNexusLanguageMapper.toFloresCode(lang)
      assertNotNull("Missing FLORES mapping for $lang", code)
      assertTrue(code in VoxNexusLanguageMapper.SUPPORTED_FLORES_CODES)
    }

    assertEquals("zho_Hant", VoxNexusLanguageMapper.toFloresCode("zh-TW"))
    assertEquals("zho_Hant", VoxNexusLanguageMapper.toFloresCode("zh-Hant-HK"))
    assertEquals("zho_Hans", VoxNexusLanguageMapper.toFloresCode("cmn-CN"))
    assertEquals("tgl_Latn", VoxNexusLanguageMapper.toFloresCode("fil-PH"))
    assertEquals("zsm_Latn", VoxNexusLanguageMapper.toFloresCode("ms-MY"))
    assertEquals("heb_Hebr", VoxNexusLanguageMapper.toFloresCode("iw"))
    assertEquals("pes_Arab", VoxNexusLanguageMapper.toFloresCode("fa"))

    // Extra context takes precedence over prompt wrapper.
    val extraCtx =
      VoxNexusTranslationContext.create(
        sourceText = "Good morning",
        targetLanguage = Language.LANGUAGE_FRENCH,
        sourceLanguage = Language.LANGUAGE_ENGLISH,
      )
    val extractedFromCtx = VoxNexusLanguageMapper.extractRequest("ignored prompt", extraCtx)
    assertEquals("Good morning", extractedFromCtx.sourceText)
    assertEquals("eng_Latn", extractedFromCtx.explicitSourceFloresCode)
    assertEquals("fra_Latn", extractedFromCtx.targetFloresCode)

    // Fallback parsing from AudioTranslationPromptHelper and LiveTranslateLanguageHelper.
    val audioPrompt =
      AudioTranslationPromptHelper.buildSegmentTranslationPrompt(
        text = "Guten Tag",
        targetLanguage = Language.LANGUAGE_ENGLISH,
      )
    val extractedAudio = VoxNexusLanguageMapper.extractRequest(audioPrompt, emptyMap())
    assertEquals("Guten Tag", extractedAudio.sourceText)
    assertEquals("eng_Latn", extractedAudio.targetFloresCode)

    val livePrompt =
      LiveTranslateLanguageHelper.buildTranslationPrompt(
        sourceText = "Hola amigo",
        sourceLanguage = Language.LANGUAGE_SPANISH,
        targetLanguage = Language.LANGUAGE_JAPANESE,
      )
    val extractedLive = VoxNexusLanguageMapper.extractRequest(livePrompt, emptyMap())
    assertEquals("Hola amigo", extractedLive.sourceText)
    assertEquals("spa_Latn", extractedLive.explicitSourceFloresCode)
    assertEquals("jpn_Jpan", extractedLive.targetFloresCode)

    // Script detection & ML Kit delegation.
    assertEquals(
      "jpn_Jpan",
      VoxNexusLanguageMapper.resolveSourceFloresCode("こんにちは世界", null, "eng_Latn") { null },
    )
    assertEquals(
      "kor_Hang",
      VoxNexusLanguageMapper.resolveSourceFloresCode("안녕하세요", null, "eng_Latn") { null },
    )
    assertEquals(
      "ukr_Cyrl",
      VoxNexusLanguageMapper.resolveSourceFloresCode("Привіт світ", null, "eng_Latn") { null },
    )
    assertEquals(
      "nld_Latn",
      VoxNexusLanguageMapper.resolveSourceFloresCode("Goedemorgen", null, "eng_Latn") { "nl" },
    )

    // Chunk splitter respects budget cleanly.
    val chunks =
      VoxNexusLanguageMapper.splitTextForTokenBudget(
        text = "First sentence. Second sentence. Third sentence.",
        tokenCounter = { it.length },
        maxBodyTokens = 20,
      )
    assertTrue(chunks.size >= 2)
    assertTrue(chunks.all { it.length <= 20 })
  }

  @Test
  fun backendResolution_modelRoutingAndGpuToCpuFallbackWork() {
    val int4WebGpu =
      resolveVoxNexusCandidateBackends(
        preferredAccelerator = Accelerator.GPU,
        supportedAccelerators = listOf(Accelerator.GPU, Accelerator.CPU),
        availableProviders = setOf(OrtProvider.WEBGPU, OrtProvider.CPU),
      )
    assertEquals(listOf(VoxNexusExecutionBackend.GPU_WEBGPU, VoxNexusExecutionBackend.CPU), int4WebGpu)

    val int8CpuOnly =
      resolveVoxNexusCandidateBackends(
        preferredAccelerator = Accelerator.CPU,
        supportedAccelerators = listOf(Accelerator.CPU),
        availableProviders = setOf(OrtProvider.WEBGPU, OrtProvider.CPU),
      )
    assertEquals(listOf(VoxNexusExecutionBackend.CPU), int8CpuOnly)

    val dir = createFakeModelDir()
    val int4Model =
      makeVoxNexusModel(
        name = "VoxNexus-MT-0.6B (INT4)",
        modelId = "csukuangfj/sherpa-onnx-voxnexus-mt-0.6b-int4",
        modelDir = dir,
        accelerators = listOf(Accelerator.GPU, Accelerator.CPU),
      )
    val int8Model =
      makeVoxNexusModel(
        name = "VoxNexus-MT-0.6B (INT8)",
        modelId = "csukuangfj/sherpa-onnx-voxnexus-mt-0.6b-int8",
        modelDir = dir,
        accelerators = listOf(Accelerator.CPU),
      )
    val hyMt3 =
      Model(name = "Hy-MT3-1.8B", modelId = "litert-community/Hy-MT3-1.8B", declaredModelType = ModelType.TASK)

    assertSame(VoxNexusMtModelHelper, int4Model.runtimeHelper)
    assertSame(VoxNexusMtModelHelper, int8Model.runtimeHelper)
    assertSame(LlmChatModelHelper, hyMt3.runtimeHelper)

    var gpuAttempts = 0
    var cpuAttempts = 0
    VoxNexusMtModelHelper.ioDispatcher = Dispatchers.Unconfined
    VoxNexusMtModelHelper.sessionFactory =
      object : VoxNexusSessionFactory {
        override fun availableProviders(): Set<OrtProvider> =
          setOf(OrtProvider.WEBGPU, OrtProvider.CPU)

        override fun open(
          modelDir: File,
          encoderFileName: String,
          backend: VoxNexusExecutionBackend,
        ): VoxNexusSessionBundle {
          return object : VoxNexusSessionBundle {
            override val backend = backend
            override val metadata = VoxNexusMetadata()

            override fun translateChunk(
              inputIds: LongArray,
              maxNewTokens: Int,
              cancelled: AtomicBoolean,
              onTokenId: (Int) -> Unit,
            ) {
              if (backend == VoxNexusExecutionBackend.GPU_WEBGPU) {
                gpuAttempts++
                throw IllegalStateException("Simulated WebGPU dynamic shape error")
              }
              cpuAttempts++
              onTokenId(16) // "Bonjour"
              onTokenId(17) // " monde"
            }

            override fun close() = Unit
          }
        }
      }

    var initError = "unset"
    VoxNexusMtModelHelper.initialize(
      context = dummyContext(),
      model = int4Model,
      taskId = "llm_live_translate",
      supportImage = false,
      supportAudio = false,
      onDone = { initError = it },
    )
    assertEquals("", initError)

    val future = CompletableFuture<String>()
    val result = StringBuilder()
    VoxNexusMtModelHelper.runInference(
      model = int4Model,
      input = "ignored",
      extraContext =
        VoxNexusTranslationContext.create(
          sourceText = "hi a",
          targetLanguage = Language.LANGUAGE_FRENCH,
          sourceLanguage = Language.LANGUAGE_ENGLISH,
        ),
      resultListener = { delta, done, _ ->
        result.append(delta)
        if (done) future.complete(result.toString())
      },
      cleanUpListener = {},
      onError = { err -> future.completeExceptionally(AssertionError(err)) },
    )

    assertEquals("Bonjour monde", future.get(5, TimeUnit.SECONDS))
    assertEquals(1, gpuAttempts)
    assertEquals(1, cpuAttempts)

    // Subsequent request reuses already fallen-back CPU bundle directly.
    val secondFuture = CompletableFuture<String>()
    val secondResult = StringBuilder()
    VoxNexusMtModelHelper.runInference(
      model = int4Model,
      input = "ignored",
      extraContext =
        VoxNexusTranslationContext.create(
          sourceText = "hi a",
          targetLanguage = Language.LANGUAGE_FRENCH,
          sourceLanguage = Language.LANGUAGE_ENGLISH,
        ),
      resultListener = { delta, done, _ ->
        secondResult.append(delta)
        if (done) secondFuture.complete(secondResult.toString())
      },
      cleanUpListener = {},
    )
    assertEquals("Bonjour monde", secondFuture.get(5, TimeUnit.SECONDS))
    assertEquals(1, gpuAttempts)
    assertEquals(2, cpuAttempts)

    var cleaned = false
    VoxNexusMtModelHelper.cleanUp(int4Model) { cleaned = true }
    assertTrue(cleaned)

    // Missing companion weights fail initialization cleanly with descriptive error.
    val brokenDir = createFakeModelDir(withAllFiles = false)
    val brokenModel =
      makeVoxNexusModel(
        name = "VoxNexus-MT-0.6B (INT8)",
        modelId = "csukuangfj/sherpa-onnx-voxnexus-mt-0.6b-int8",
        modelDir = brokenDir,
        accelerators = listOf(Accelerator.CPU),
      )
    var missingErr = ""
    VoxNexusMtModelHelper.initialize(
      context = dummyContext(),
      model = brokenModel,
      taskId = "llm_live_translate",
      supportImage = false,
      supportAudio = false,
      onDone = { missingErr = it },
    )
    assertTrue("Expected missing file error, got: $missingErr", missingErr.contains("decoder.onnx"))
  }

  @Test
  fun helperUnsupportedLanguageReportsError() {
    val dir = createFakeModelDir()
    val model =
      makeVoxNexusModel(
        name = "VoxNexus-MT-0.6B (INT8)",
        modelId = "csukuangfj/sherpa-onnx-voxnexus-mt-0.6b-int8",
        modelDir = dir,
        accelerators = listOf(Accelerator.CPU),
      )
    VoxNexusMtModelHelper.ioDispatcher = Dispatchers.Unconfined
    VoxNexusMtModelHelper.sessionFactory =
      object : VoxNexusSessionFactory {
        override fun availableProviders(): Set<OrtProvider> = setOf(OrtProvider.CPU)

        override fun open(
          modelDir: File,
          encoderFileName: String,
          backend: VoxNexusExecutionBackend,
        ): VoxNexusSessionBundle =
          object : VoxNexusSessionBundle {
            override val backend = backend
            override val metadata = VoxNexusMetadata()
            override fun translateChunk(
              inputIds: LongArray,
              maxNewTokens: Int,
              cancelled: AtomicBoolean,
              onTokenId: (Int) -> Unit,
            ) = Unit
            override fun close() = Unit
          }
      }
    var initErr = "unset"
    VoxNexusMtModelHelper.initialize(
      context = dummyContext(),
      model = model,
      taskId = "llm_live_translate",
      supportImage = false,
      supportAudio = false,
      onDone = { initErr = it },
    )
    assertEquals("", initErr)

    val future = CompletableFuture<String>()
    VoxNexusMtModelHelper.runInference(
      model = model,
      input = "ignored",
      extraContext =
        mapOf(
          VoxNexusTranslationContext.KEY_SOURCE_TEXT to "hello",
          VoxNexusTranslationContext.KEY_SOURCE_LANGUAGE to "en",
          VoxNexusTranslationContext.KEY_TARGET_LANGUAGE to "sv",
        ),
      resultListener = { _, done, _ -> if (done) fail("Expected onError for unsupported language") },
      cleanUpListener = {},
      onError = { err -> future.complete(err) },
    )
    assertTrue(future.get(5, TimeUnit.SECONDS).contains("does not support target language"))
    VoxNexusMtModelHelper.cleanUp(model) {}
  }
}
