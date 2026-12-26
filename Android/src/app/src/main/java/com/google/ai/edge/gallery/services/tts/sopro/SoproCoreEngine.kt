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

package com.google.ai.edge.gallery.services.tts.sopro

import android.os.Build
import android.util.Log
import com.google.ai.edge.gallery.services.tts.TtsWavReader
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.SplittableRandom
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAG = "AGSoproCoreEngine"

internal object SoproAcousticHost {
  data class Bucket(val frames: Int, val tokens: Int)

  data class Prepared(
    val tokens: IntArray,
    val tokenMask: FloatArray,
    val frameToToken: IntArray,
    val x: FloatArray,
    val condVec: FloatArray,
    val condMel: FloatArray,
    val condMask: FloatArray,
    val keyBias: FloatArray,
    val validFrames: Int,
    val validTokens: Int,
    val promptFrames: Int,
    val frames: Int,
    val tokensCapacity: Int,
  )

  fun semanticOneHot(tokens: IntArray, vocab: Int = 4375): FloatArray {
    return FloatArray(tokens.size * vocab).also { values ->
      for (row in tokens.indices) values[row * vocab + tokens[row]] = 1f
    }
  }

  fun frameOneHot(frameToToken: IntArray, tokensCapacity: Int): FloatArray {
    return FloatArray(frameToToken.size * tokensCapacity).also { values ->
      for (frame in frameToToken.indices) values[frame * tokensCapacity + frameToToken[frame]] = 1f
    }
  }

  fun bucket(validFrames: Int, validTokens: Int): Bucket {
    if (validFrames <= 2048 && validTokens <= 512) return Bucket(2048, 512)
    require(validFrames <= 4096 && validTokens <= 1024) {
      "Sopro acoustic input exceeds 4096 frames / 1024 tokens."
    }
    return Bucket(4096, 1024)
  }

  fun prepareInputs(
    refTokens: IntArray,
    generatedTokens: IntArray,
    x0: FloatArray,
    condVec: FloatArray,
    refMel: FloatArray,
    promptFrames: Int = 938,
  ): Prepared {
    val valid = x0.size / 100
    val n = refTokens.size + generatedTokens.size
    val bucket = bucket(valid, n)
    val tokens = IntArray(bucket.tokens)
    refTokens.copyInto(tokens)
    generatedTokens.copyInto(tokens, refTokens.size)
    val x = FloatArray(100 * bucket.frames)
    val condMel = FloatArray(x.size)
    for (band in 0 until 100) {
      x0.copyInto(x, band * bucket.frames, band * valid, (band + 1) * valid)
      refMel.copyInto(condMel, band * bucket.frames, band * promptFrames, (band + 1) * promptFrames)
    }
    return Prepared(
      tokens = tokens,
      tokenMask = FloatArray(bucket.tokens) { if (it < n) 1f else 0f },
      frameToToken = IntArray(bucket.frames) { minOf(it.toLong() * n / valid, (n - 1).toLong()).toInt() },
      x = x,
      condVec = condVec.copyOf(),
      condMel = condMel,
      condMask = FloatArray(bucket.frames) { if (it < promptFrames) 1f else 0f },
      keyBias = FloatArray(bucket.frames) { if (it < valid) 0f else -10000f },
      validFrames = valid,
      validTokens = n,
      promptFrames = promptFrames,
      frames = bucket.frames,
      tokensCapacity = bucket.tokens,
    )
  }

  fun timeGrid(): FloatArray =
    FloatArray(3) { i ->
      val t = i.toFloat() / 2f
      val angle = (0.5 * PI).toFloat() * t
      t + -1f * (cos(angle.toDouble()).toFloat() - 1f + t)
    }

  fun eulerUpdate(
    x: FloatArray,
    velocity: FloatArray,
    x0: FloatArray,
    condMel: FloatArray,
    condMask: FloatArray,
    t0: Float,
    t1: Float,
  ): FloatArray {
    val delta = t1 - t0
    val sigmaWeight = 1f - (1.0 - 1e-6).toFloat() * t1
    return FloatArray(x.size) { i ->
      val mask = condMask[i % condMask.size]
      val next = x[i] + delta * velocity[i]
      val prompt = sigmaWeight * x0[i] + t1 * condMel[i]
      mask * prompt + (1f - mask) * next
    }
  }

  fun zeroBeyondValid(array: FloatArray, valid: Int, frames: Int) {
    for (band in 0 until 100) array.fill(0f, band * frames + valid, (band + 1) * frames)
  }

  fun decodeMel(
    solved: FloatArray,
    validFrames: Int,
    promptFrames: Int,
    mean: FloatArray,
    std: FloatArray,
  ): FloatArray {
    val start = promptFrames - minOf(32, promptFrames)
    val frames = validFrames - start
    return FloatArray(100 * frames) { i ->
      val band = i / frames
      solved[band * validFrames + start + i % frames] * std[if (std.size == 1) 0 else band] +
        mean[if (mean.size == 1) 0 else band]
    }
  }
}

internal class SoproArHost(tablesBin: File, tableJson: File) : Closeable {
  private val file = RandomAccessFile(tablesBin, "r")
  private val mapped =
    file.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length()).order(ByteOrder.LITTLE_ENDIAN)
  private val metadata = JsonParser.parseString(tableJson.readText(Charsets.UTF_8)).asJsonObject
  private val tensors = metadata.getAsJsonObject("tensors")
  private val textOffset = tensors.getAsJsonObject("text_tok_emb").get("offset_bytes").asLong.toInt()
  private val semanticOffset = tensors.getAsJsonObject("sem_emb512").get("offset_bytes").asLong.toInt()
  val bosId = metadata.get("bos_id").asInt
  val maxTextLen = minOf(127, metadata.get("max_text_len").asInt)

  data class Prefix(val values: FloatArray, val length: Int)

  private fun rows(ids: IntArray, offset: Int, count: Int): FloatArray {
    return FloatArray(ids.size * 512) { index ->
      val id = ids[index / 512]
      require(id in 0 until count) { "Sopro token $id outside vocabulary $count" }
      mapped.getFloat(offset + (id * 512 + index % 512) * 4)
    }
  }

  fun textEmbedding(ids: IntArray) = rows(ids, textOffset, 8192)

  fun semanticEmbedding(ids: IntArray) = rows(ids, semanticOffset, 4377)

  fun assemblePrefix(style: FloatArray, textIds: IntArray, refTokens: IntArray): Prefix {
    val clippedText = if (textIds.size > maxTextLen) textIds.copyOf(maxTextLen) else textIds
    val length = 8 + clippedText.size + 120 + 1
    val values = FloatArray(length * 512)
    style.copyInto(values)
    textEmbedding(clippedText).copyInto(values, style.size)
    semanticEmbedding(refTokens.copyOfRange(0, 120)).copyInto(values, (8 + clippedText.size) * 512)
    semanticEmbedding(intArrayOf(bosId)).copyInto(values, (length - 1) * 512)
    return Prefix(values, length)
  }

  override fun close() = file.close()

  class PackedKv {
    val keys = FloatArray(96 * CAP * 64)
    val values = FloatArray(keys.size)
    var position = 0
      private set

    fun initialize(k: FloatArray, v: FloatArray, length: Int) {
      keys.fill(0f)
      values.fill(0f)
      for (head in 0 until 96) {
        k.copyInto(keys, head * CAP * 64, head * P_MAX * 64, (head * P_MAX + length) * 64)
        v.copyInto(values, head * CAP * 64, head * P_MAX * 64, (head * P_MAX + length) * 64)
      }
      position = length
    }

    fun writeRow(k: FloatArray, v: FloatArray, p: Int = position) {
      for (head in 0 until 96) {
        k.copyInto(keys, (head * CAP + p) * 64, head * 64, (head + 1) * 64)
        v.copyInto(values, (head * CAP + p) * 64, head * 64, (head + 1) * 64)
      }
      position = p + 1
    }
  }

  companion object {
    const val P_MAX = 256
    const val CAP = 1024

    fun lastOneHot(validLength: Int): FloatArray = FloatArray(P_MAX).also { it[validLength - 1] = 1f }

    fun prefillBias(validLength: Int): FloatArray =
      FloatArray(P_MAX * P_MAX) {
        val q = it / P_MAX
        val k = it % P_MAX
        if (k <= q && k < validLength) 0f else -10000f
      }

    fun stepBias(position: Int): FloatArray =
      FloatArray(CAP) { if (it <= position) 0f else -10000f }

    fun rotaryCosSin(): Pair<FloatArray, FloatArray> {
      val inv = FloatArray(32) { 1f / 10000.0.pow((it * 2f / 64f).toDouble()).toFloat() }
      val cosine = FloatArray(CAP * 64)
      val sine = FloatArray(cosine.size)
      for (p in 0 until CAP) {
        for (d in 0 until 64) {
          val angle = p.toFloat() * inv[d % 32]
          cosine[p * 64 + d] = cos(angle.toDouble()).toFloat()
          sine[p * 64 + d] = sin(angle.toDouble()).toFloat()
        }
      }
      return cosine to sine
    }
  }
}

/**
 * On-device LiteRT runtime for `litert-community/sopro-v2-turbo` reading flattened assets from
 * [dir] and synthesizing 24 kHz mono speech.
 */
internal class SoproCoreEngine(private val dir: File, private val env: Environment) : Closeable {

  private enum class Backend {
    CPU,
    GPU,
    GPU32,
  }

  data class Reference(
    val wav24: FloatArray,
    val levelDb: Double,
    val idEmbedding: FloatArray,
    val conditioning: FloatArray,
    val tokens: IntArray,
    val mel: FloatArray,
  )

  private val contracts: List<JsonObject> =
    listOf("contract_r9.json", "contract_r6.json", "contract.json").map { name ->
      JsonParser.parseString(File(dir, name).readText(Charsets.UTF_8)).asJsonObject
    }

  private val dsp = SoproHostDsp.fromFlatDir(dir)
  private val tokenizer = SoproSpTokenizer(File(dir, "tokenizer.model"))
  private val ar = SoproArHost(File(dir, "ar_tables_fp32.bin"), File(dir, "ar_tables_fp32.json"))
  private val rotary = SoproArHost.rotaryCosSin()
  private val graphs = LinkedHashMap<String, Graph>()
  private val defaultReference: Reference
  private val placement: Map<String, Backend>

  init {
    val isS26 =
      Build.SOC_MODEL.trim().equals("SM8850", ignoreCase = true) ||
        Build.HARDWARE.trim().equals("SM8850", ignoreCase = true)
    val available = runCatching { env.getAvailableAccelerators() }.getOrDefault(emptySet())
    placement =
      if (isS26 && Accelerator.GPU in available) {
        mapOf(
          "speaker_encoder" to Backend.GPU32,
          "semantic_encoder" to Backend.GPU32,
          "acoustic_condition" to Backend.GPU,
          "acoustic_velocity" to Backend.GPU,
          "acoustic_condition_t4096" to Backend.GPU,
          "acoustic_velocity_t4096" to Backend.GPU,
        )
      } else {
        emptyMap()
      }

    val wav24 = TtsWavReader.readMonoFloat(File(dir, "demo_voice.wav"), targetSampleRateHz = 24_000)
    defaultReference = prepareReference(wav24)
    Log.i(TAG, "Sopro v2 Turbo ready (placement=${if (placement.isEmpty()) "cpu" else "s26-hybrid"})")
  }

  private fun modelSpec(name: String): JsonObject {
    val storage =
      when {
        name == "style_prefix" -> "fp32"
        name == "ar_merged" -> "int8"
        else -> "wfp16"
      }
    for (contract in contracts) {
      val models = contract.getAsJsonArray("models")
      for (elem in models) {
        val obj = elem.asJsonObject
        val g = obj.get("graph").asString
        val path = obj.get("path").asString
        val st = if (obj.has("storage")) obj.get("storage").asString else path.substringBefore('/')
        if (g == name && st == storage) return obj
      }
    }
    error("Sopro model contract missing $name/$storage")
  }

  private fun adaptInputs(name: String, signature: String, args: List<Any>): List<Any> {
    val spec = modelSpec(name)
    val hc = if (spec.has("host_contract")) spec.get("host_contract").asString else "unchanged"
    return when {
      hc == "ar_last_onehot" && signature == "prefill" && args[2] is IntArray -> {
        val last = args[2] as IntArray
        listOf(args[0], args[1], SoproArHost.lastOneHot(last[0] + 1))
      }
      hc == "acoustic_onehot" && args[0] is IntArray -> {
        val tokens = args[0] as IntArray
        listOf(
          SoproAcousticHost.semanticOneHot(tokens),
          args[1],
          SoproAcousticHost.frameOneHot(args[2] as IntArray, tokens.size),
        )
      }
      else -> args
    }
  }

  private fun invokeGraph(
    name: String,
    args: List<Any>,
    signature: String = "serving_default",
    cancelled: () -> Boolean = { false },
  ): List<Any> {
    if (cancelled()) throw CancellationException("Sopro TTS cancelled")
    val g =
      graphs.getOrPut(name) {
        val spec = modelSpec(name)
        val backend = placement[name] ?: Backend.CPU
        try {
          Graph(spec, backend)
        } catch (t: Throwable) {
          if (backend != Backend.CPU) {
            Log.w(TAG, "Sopro GPU compile failed for $name; falling back to CPU", t)
            Graph(spec, Backend.CPU)
          } else {
            throw t
          }
        }
      }
    val out = g.call(signature, args)
    if (cancelled()) throw CancellationException("Sopro TTS cancelled")
    return out
  }

  private fun prepareReference(wav24: FloatArray): Reference {
    val normalized = dsp.fixedReference(wav24)
    val wav16 = dsp.resample24to16(normalized.wav)
    val speaker = invokeGraph("speaker_encoder", listOf(dsp.speakerMel(wav16)))
    val semanticOut = invokeGraph("semantic_encoder", listOf(dsp.semanticMel(wav16)))[0]
    val tokens =
      when (semanticOut) {
        is FloatArray -> SoproSemanticTokens.decode(semanticOut)
        is IntArray -> semanticOut
        else -> error("Unsupported semantic encoder output")
      }
    return Reference(
      wav24 = normalized.wav,
      levelDb = normalized.levelDb,
      idEmbedding = speaker[0] as FloatArray,
      conditioning = speaker[3] as FloatArray,
      tokens = tokens,
      mel = dsp.acousticMelNormalized(normalized.wav),
    )
  }

  fun synthesize(
    text: String,
    languageCode: String?,
    onPcm: (FloatArray) -> Unit,
    cancelled: () -> Boolean,
    seed: Long = System.nanoTime(),
  ) {
    val reference = defaultReference
    val textIds = tokenizer.encode(text, languageCode)
    val random = SplittableRandom(seed)

    // AR session
    val style =
      invokeGraph(
        "style_prefix",
        listOf(ar.semanticEmbedding(reference.tokens.copyOfRange(0, 160))),
        cancelled = cancelled,
      )[0] as FloatArray
    val prefix = ar.assemblePrefix(style, textIds, reference.tokens)
    val prefillInputs =
      adaptInputs(
        "ar_merged",
        "prefill",
        listOf(
          prefix.values.copyOf(SoproArHost.P_MAX * 512),
          SoproArHost.prefillBias(prefix.length),
          intArrayOf(prefix.length - 1),
        ),
      )
    val prefillOut = invokeGraph("ar_merged", prefillInputs, "prefill", cancelled)
    val cache = SoproArHost.PackedKv()
    cache.initialize(prefillOut[1] as FloatArray, prefillOut[2] as FloatArray, prefix.length)

    val tokens =
      SoproSampler.generate(
        initialLogits = prefillOut[0] as FloatArray,
        advance = { token ->
          val p = cache.position
          if (p >= SoproArHost.CAP) throw CancellationException("Sopro AR cache exhausted")
          val stepOut =
            invokeGraph(
              "ar_merged",
              listOf(
                ar.semanticEmbedding(intArrayOf(token)),
                rotary.first.copyOfRange(p * 64, (p + 1) * 64),
                rotary.second.copyOfRange(p * 64, (p + 1) * 64),
                SoproArHost.stepBias(p),
                cache.keys,
                cache.values,
              ),
              "step",
              cancelled,
            )
          cache.writeRow(stepOut[1] as FloatArray, stepOut[2] as FloatArray)
          stepOut[0] as FloatArray
        },
        random = random,
      )

    if (tokens.isEmpty()) return
    val valid = 938 + tokens.size * 4
    val x0 = gaussian(100 * valid, SplittableRandom(seed xor 0x5deece66dL))
    val p =
      SoproAcousticHost.prepareInputs(
        refTokens = reference.tokens,
        generatedTokens = tokens,
        x0 = x0,
        condVec = reference.conditioning,
        refMel = reference.mel,
      )
    val suffix = if (p.frames == 4096) "_t4096" else ""
    val condInputs =
      adaptInputs(
        "acoustic_condition$suffix",
        "serving_default",
        listOf(p.tokens, p.tokenMask, p.frameToToken),
      )
    val mu = invokeGraph("acoustic_condition$suffix", condInputs, cancelled = cancelled)[0] as FloatArray
    SoproAcousticHost.zeroBeyondValid(mu, p.validFrames, p.frames)

    val paddedNoise = p.x.copyOf()
    var x = p.x.copyOf()
    val grid = SoproAcousticHost.timeGrid()
    for (i in 0 until grid.lastIndex) {
      val vel =
        invokeGraph(
          "acoustic_velocity$suffix",
          listOf(x, floatArrayOf(grid[i]), mu, p.condVec, p.condMel, p.condMask, p.keyBias),
          cancelled = cancelled,
        )[0] as FloatArray
      x =
        SoproAcousticHost.eulerUpdate(
          x = x,
          velocity = vel,
          x0 = paddedNoise,
          condMel = p.condMel,
          condMask = p.condMask,
          t0 = grid[i],
          t1 = grid[i + 1],
        )
      SoproAcousticHost.zeroBeyondValid(x, p.validFrames, p.frames)
    }

    val solved = FloatArray(100 * p.validFrames)
    for (band in 0 until 100) {
      for (frame in 0 until p.validFrames) {
        solved[band * p.validFrames + frame] =
          if (frame < p.promptFrames) p.condMel[band * p.frames + frame]
          else x[band * p.frames + frame]
      }
    }
    val mel =
      SoproAcousticHost.decodeMel(
        solved = solved,
        validFrames = p.validFrames,
        promptFrames = p.promptFrames,
        mean = dsp.c.getValue("mel_mean"),
        std = dsp.c.getValue("mel_std"),
      )
    val melFrames = mel.size / 100
    if (melFrames < 128) return

    // Streaming vocoder + iSTFT
    val istft = SoproStreamingIstft(dsp.c.getValue("istft_window"))
    var skipRemaining = minOf(32, p.promptFrames) * 256
    val maximumSamples = tokens.size * 1024
    var emitted = 0
    val gain = SoproPostProcess.outputGain(reference.levelDb).toFloat()

    fun handleChunk(chunkFeatures: FloatArray, flush: Boolean) {
      if (cancelled()) throw CancellationException("Sopro TTS cancelled")
      val pcm = istft.process(chunkFeatures, flush)
      val skip = minOf(skipRemaining, pcm.size)
      skipRemaining -= skip
      val count = minOf(pcm.size - skip, maxOf(0, maximumSamples - emitted))
      if (count > 0) {
        val raw = pcm.copyOfRange(skip, skip + count)
        emitted += count
        val scaled = FloatArray(raw.size) { raw[it] * gain }
        onPcm(SoproPostProcess.softLimit(scaled))
      }
    }

    fun sliceMel(start: Int): FloatArray {
      val out = FloatArray(100 * 64)
      for (c in 0 until 100) {
        mel.copyInto(out, c * 64, c * melFrames + start, c * melFrames + start + 64)
      }
      return out
    }

    var outputs =
      invokeGraph("vocoder_stream_start", listOf(sliceMel(0)), cancelled = cancelled).map {
        it as FloatArray
      }
    handleChunk(outputs[0], false)
    var state = outputs.drop(1)
    for (i in 1 until melFrames / 64) {
      outputs =
        invokeGraph("vocoder_stream_step", listOf(sliceMel(i * 64)) + state, cancelled = cancelled)
          .map { it as FloatArray }
      handleChunk(outputs[0], false)
      state = outputs.drop(1)
    }
    val remainder = melFrames % 64
    if (remainder != 0) {
      val restart =
        invokeGraph("vocoder_stream_start", listOf(sliceMel(melFrames - 128)), cancelled = cancelled)
          .map { it as FloatArray }
      val tail =
        invokeGraph(
            "vocoder_stream_step",
            listOf(sliceMel(melFrames - 64)) + restart.drop(1),
            cancelled = cancelled,
          )
          .map { it as FloatArray }
      handleChunk(tail[0].copyOfRange(tail[0].size - remainder * 1026, tail[0].size), false)
      state = tail.drop(1)
    }
    val flushed =
      invokeGraph("vocoder_stream_flush", state, cancelled = cancelled).map { it as FloatArray }
    handleChunk(flushed[0], true)
  }

  private inner class Graph(spec: JsonObject, backend: Backend) : Closeable {
    private val model: CompiledModel
    private val signatures = linkedMapOf<String, SignatureBuffers>()

    init {
      val requestedName = File(spec.get("path").asString).name
      val resolvedName =
        if (requestedName == "sopro_ar_merged_i8native.tflite") {
          "sopro_ar_merged_r6_int8.tflite"
        } else {
          requestedName
        }
      val file =
        File(dir, resolvedName).takeIf { it.isFile }
          ?: File(dir, requestedName).takeIf { it.isFile }
          ?: error("Missing Sopro graph file: ${File(dir, resolvedName).absolutePath}")
      val options =
        CompiledModel.Options(if (backend == Backend.CPU) Accelerator.CPU else Accelerator.GPU).apply {
          cpuOptions = CompiledModel.CpuOptions(numThreads = 4)
          if (backend == Backend.GPU32) {
            gpuOptions = CompiledModel.GpuOptions(precision = CompiledModel.GpuOptions.Precision.FP32)
          }
        }
      model = CompiledModel.create(file.absolutePath, options, env)
      for (elem in spec.getAsJsonArray("signatures")) {
        val sig = elem.asJsonObject
        val key = sig.get("name").asString
        signatures[key] =
          SignatureBuffers(sig, model.createInputBuffers(key), model.createOutputBuffers(key))
      }
    }

    fun call(signatureName: String, arrays: List<Any>): List<Any> {
      val sig = signatures.getValue(signatureName)
      sig.inputSpec.forEachIndexed { bufferIndex, spec ->
        val argIdx = spec.get("name").asString.removePrefix("args_").toInt()
        val value = arrays[argIdx]
        when (spec.get("dtype").asString) {
          "float32" -> sig.inputs[bufferIndex].writeFloat(value as FloatArray)
          "int32" -> sig.inputs[bufferIndex].writeInt(value as IntArray)
          else -> error("Unsupported Sopro input dtype: ${spec.get("dtype").asString}")
        }
      }
      model.run(sig.inputs, sig.outputs, signatureName)
      val output = arrayOfNulls<Any>(sig.outputSpec.size)
      sig.outputSpec.forEachIndexed { bufferIndex, spec ->
        val outIdx = spec.get("name").asString.removePrefix("output_").toInt()
        output[outIdx] =
          when (spec.get("dtype").asString) {
            "float32" -> sig.outputs[bufferIndex].readFloat()
            "int32" -> sig.outputs[bufferIndex].readInt()
            else -> error("Unsupported Sopro output dtype")
          }
      }
      return output.map { requireNotNull(it) }
    }

    override fun close() {
      signatures.values.forEach { s ->
        s.inputs.forEach { runCatching { it.close() } }
        s.outputs.forEach { runCatching { it.close() } }
      }
      signatures.clear()
      runCatching { model.close() }
    }
  }

  private class SignatureBuffers(
    spec: JsonObject,
    val inputs: List<TensorBuffer>,
    val outputs: List<TensorBuffer>,
  ) {
    val inputSpec =
      spec.getAsJsonArray("inputs").map { it.asJsonObject }.sortedBy { it.get("buffer_index").asInt }
    val outputSpec =
      spec.getAsJsonArray("outputs").map { it.asJsonObject }.sortedBy { it.get("buffer_index").asInt }
  }

  override fun close() {
    graphs.values.forEach { runCatching { it.close() } }
    graphs.clear()
    runCatching { ar.close() }
  }

  companion object {
    val REQUIRED_FILES: List<String> =
      listOf(
        "sopro_ar_merged_r6_int8.tflite",
        "contract.json",
        "contract_r6.json",
        "contract_r9.json",
        "ar_tables_fp32.bin",
        "ar_tables_fp32.json",
        "demo_voice.wav",
        "dsp_constants_fp32.bin",
        "host_assets.json",
        "tokenizer.model",
        "sopro_acoustic_condition_t4096_wfp16.tflite",
        "sopro_acoustic_condition_wfp16.tflite",
        "sopro_acoustic_velocity_t4096_wfp16.tflite",
        "sopro_acoustic_velocity_wfp16.tflite",
        "sopro_semantic_encoder_wfp16.tflite",
        "sopro_style_prefix_fp32.tflite",
        "sopro_speaker_encoder_wfp16.tflite",
        "sopro_vocoder_stream_flush_wfp16.tflite",
        "sopro_vocoder_stream_start_wfp16.tflite",
        "sopro_vocoder_stream_step_wfp16.tflite",
      )

    private fun gaussian(size: Int, random: SplittableRandom): FloatArray =
      FloatArray(size) {
        (sqrt(-2.0 * ln(random.nextDouble().coerceAtLeast(Double.MIN_VALUE))) *
            cos(2.0 * PI * random.nextDouble()))
          .toFloat()
      }
  }
}
