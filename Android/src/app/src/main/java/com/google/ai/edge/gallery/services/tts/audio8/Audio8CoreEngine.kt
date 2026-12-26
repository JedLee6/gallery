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

package com.google.ai.edge.gallery.services.tts.audio8

import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.Closeable
import java.io.File
import java.util.SplittableRandom
import java.util.concurrent.CancellationException
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private const val TAG = "AGAudio8CoreEngine"

/**
 * DualAR LiteRT runtime for `litert-community/Audio8-TTS-Realistic-0.6b`
 * (`slow_ar_int8.tflite` + `fast_ar_int8.tflite` + `codec_decoder_fp16_T128/T192.tflite`),
 * synthesizing 44.1 kHz mono float samples.
 */
internal class Audio8CoreEngine(
  private val dir: File,
  private val env: Environment,
  private val threads: Int = 4,
) : Closeable {

  val tokenizer: Audio8QwenBpeTokenizer = Audio8QwenBpeTokenizer(File(dir, "tokenizer.json"))
  val bundledVoices: Map<String, Audio8Voice>

  private val slow: CompiledModel
  private val cache: Int
  private val kvA: Map<String, TensorBuffer>
  private val decCodes: TensorBuffer
  private val decPos: TensorBuffer
  private val decMaskBuf: TensorBuffer
  private val decLogits: TensorBuffer
  private val decHidden: TensorBuffer
  private val preCodes: TensorBuffer
  private val prePos: TensorBuffer
  private val preMaskBuf: TensorBuffer
  private val preLogits: TensorBuffer
  private val preHidden: TensorBuffer
  private val decMask: FloatArray
  private val preMask: FloatArray
  private val shortPrefill: ShortPrefill?
  private val zeroKv: FloatArray
  private val decInA: Map<String, TensorBuffer>
  private val decOutA: Map<String, TensorBuffer>

  private val fast: CompiledModel
  private val fHidden: TensorBuffer
  private val fToken: TensorBuffer
  private val fLogits: TensorBuffer
  private val fIns: Array<Map<String, TensorBuffer>>
  private val fOuts: Array<Map<String, TensorBuffer>>
  private val fOwned = ArrayList<TensorBuffer>()
  private val tokenArr = IntArray(1)

  private var codec128: Codec
  private var codec192: Codec? = null
  private var codec192Failed = false
  private var codecBackend = "CPU"

  private inner class Codec(
    val fileName: String,
    val model: CompiledModel,
    val t: Int,
    val backend: String,
  ) : Closeable {
    val input: TensorBuffer = model.createInputBuffer("codes", "decode")
    val output: TensorBuffer = model.createOutputBuffer("wav", "decode")
    private val ins = mapOf("codes" to input)
    private val outs = mapOf("wav" to output)

    fun run(codes: IntArray): FloatArray {
      input.writeInt(codes)
      model.run(ins, outs, "decode")
      return output.readFloat()
    }

    override fun close() {
      runCatching { input.close() }
      runCatching { output.close() }
      runCatching { model.close() }
    }
  }

  private inner class ShortPrefill(val t: Int) : Closeable {
    private val sig = "prefill_$t"
    private val codesBuf: TensorBuffer = slow.createInputBuffer("codes", sig)
    private val posBuf: TensorBuffer = slow.createInputBuffer("input_pos", sig)
    private val maskBuf: TensorBuffer = slow.createInputBuffer("mask", sig)
    private val logits: TensorBuffer = slow.createOutputBuffer("logits", sig)
    private val hidden: TensorBuffer = slow.createOutputBuffer("hidden", sig)
    private val codes = IntArray(ROWS * t)
    private val pos = IntArray(t)
    private val mask = FloatArray(t * cache)
    private val ins =
      HashMap<String, TensorBuffer>(64).apply {
        put("codes", codesBuf)
        put("input_pos", posBuf)
        put("mask", maskBuf)
        putAll(kvA)
      }
    private val outs =
      HashMap<String, TensorBuffer>(64).apply {
        put("logits", logits)
        put("hidden", hidden)
        putAll(kvA)
      }

    fun run(prompt: Array<IntArray>, s: Int, n: Int) {
      codes.fill(0)
      for (r in 0 until ROWS) System.arraycopy(prompt[r], s, codes, r * t, n)
      for (i in 0 until t) pos[i] = s + i
      mask.fill(NEG)
      for (i in 0 until t) {
        val allowed = min(s + i + 1, cache)
        java.util.Arrays.fill(mask, i * cache, i * cache + allowed, 0f)
      }
      codesBuf.writeInt(codes)
      posBuf.writeInt(pos)
      maskBuf.writeFloat(mask)
      slow.run(ins, outs, sig)
    }

    override fun close() {
      runCatching { codesBuf.close() }
      runCatching { posBuf.close() }
      runCatching { maskBuf.close() }
      runCatching { logits.close() }
      runCatching { hidden.close() }
    }
  }

  init {
    bundledVoices = buildMap {
      val enMeta = File(dir, "en_meta.json")
      val enCodes = File(dir, "en_codes.npy")
      if (enMeta.isFile && enCodes.isFile) {
        put("en_librispeech_1272", Audio8Voice.load(enMeta, enCodes, "en_librispeech_1272"))
      }
      val jaMeta = File(dir, "ja_meta.json")
      val jaCodes = File(dir, "ja_codes.npy")
      if (jaMeta.isFile && jaCodes.isFile) {
        put("ja_funasr_example", Audio8Voice.load(jaMeta, jaCodes, "ja_funasr_example"))
      }
    }

    slow = cpuModel(SLOW)
    cache = kvLength(slow)
    decMask = FloatArray(cache)
    preMask = FloatArray(PREFILL_T * cache)
    zeroKv = FloatArray(2 * cache * 64)
    kvA = KV_NAMES.associateWith { slow.createOutputBuffer(it, "decode") }
    decCodes = slow.createInputBuffer("codes", "decode")
    decPos = slow.createInputBuffer("input_pos", "decode")
    decMaskBuf = slow.createInputBuffer("mask", "decode")
    decLogits = slow.createOutputBuffer("logits", "decode")
    decHidden = slow.createOutputBuffer("hidden", "decode")
    preCodes = slow.createInputBuffer("codes", "prefill_256")
    prePos = slow.createInputBuffer("input_pos", "prefill_256")
    preMaskBuf = slow.createInputBuffer("mask", "prefill_256")
    preLogits = slow.createOutputBuffer("logits", "prefill_256")
    preHidden = slow.createOutputBuffer("hidden", "prefill_256")
    shortPrefill = shortPrefillOrNull()
    decInA =
      HashMap<String, TensorBuffer>(64).apply {
        put("codes", decCodes)
        put("input_pos", decPos)
        put("mask", decMaskBuf)
        putAll(kvA)
      }
    decOutA =
      HashMap<String, TensorBuffer>(64).apply {
        put("logits", decLogits)
        put("hidden", decHidden)
        putAll(kvA)
      }

    fast = cpuModel(FAST)
    fHidden = fast.createInputBuffer("hidden", "step")
    fToken = fast.createInputBuffer("token", "step")
    fLogits = fast.createOutputBuffer("logits", "step")
    val use1 = fast.createInputBuffer("use_hidden", "step").also { it.writeFloat(floatArrayOf(1f)) }
    val use0 = fast.createInputBuffer("use_hidden", "step").also { it.writeFloat(floatArrayOf(0f)) }
    val posBufs = Array(NUM_CB) { p -> fast.createInputBuffer("pos", "step").also { it.writeInt(intArrayOf(p)) } }
    val maskBufs =
      Array(NUM_CB) { p ->
        fast.createInputBuffer("mask", "step").also { b ->
          b.writeFloat(FloatArray(NUM_CB) { j -> if (j <= p) 0f else NEG })
        }
      }
    val zero = FloatArray(FAST_KV_FLOATS)
    val kZ = fast.createInputBuffer("k_all", "step").also { it.writeFloat(zero) }
    val vZ = fast.createInputBuffer("v_all", "step").also { it.writeFloat(zero) }
    val kA = fast.createOutputBuffer("k_all", "step")
    val vA = fast.createOutputBuffer("v_all", "step")
    val kB = fast.createOutputBuffer("k_all", "step")
    val vB = fast.createOutputBuffer("v_all", "step")
    fOwned.addAll(listOf(use1, use0, kZ, vZ, kA, vA, kB, vB) + posBufs + maskBufs)
    fIns =
      Array(NUM_CB) { p ->
        val (k, v) =
          when {
            p == 0 -> kZ to vZ
            p % 2 == 1 -> kA to vA
            else -> kB to vB
          }
        mapOf(
          "hidden" to fHidden,
          "token" to fToken,
          "use_hidden" to (if (p == 0) use1 else use0),
          "pos" to posBufs[p],
          "mask" to maskBufs[p],
          "k_all" to k,
          "v_all" to v,
        )
      }
    fOuts =
      Array(NUM_CB) { p ->
        val (k, v) = if (p % 2 == 0) kA to vA else kB to vB
        mapOf("logits" to fLogits, "k_all" to k, "v_all" to v)
      }

    codec128 = selectCodec()
    zeroCache()
    decode(IntArray(ROWS), 0)
    fHidden.writeFloat(FloatArray(DIM))
    fToken.writeInt(intArrayOf(0))
    fast.run(fIns[0], fOuts[0], "step")
    Log.i(TAG, "Audio8 initialized (cache=$cache, codecBackend=$codecBackend)")
  }

  private fun cpuModel(name: String): CompiledModel {
    val file = File(dir, name)
    require(file.isFile) { "Missing Audio8 model file: ${file.absolutePath}" }
    val opts =
      CompiledModel.Options(Accelerator.CPU).apply {
        cpuOptions = CompiledModel.CpuOptions(threads, null, null)
      }
    return CompiledModel.create(file.absolutePath, opts, env)
  }

  private fun gpuModel(name: String): CompiledModel {
    val file = File(dir, name)
    require(file.isFile) { "Missing Audio8 model file: ${file.absolutePath}" }
    val opts =
      CompiledModel.Options(Accelerator.GPU, Accelerator.CPU).apply {
        cpuOptions = CompiledModel.CpuOptions(threads, null, null)
      }
    return CompiledModel.create(file.absolutePath, opts, env)
  }

  private fun selectCodec(): Codec {
    val available = runCatching { env.getAvailableAccelerators() }.getOrDefault(emptySet())
    val sampleVoice = bundledVoices.values.firstOrNull()
    if (Accelerator.GPU in available && sampleVoice != null) {
      var gpu: Codec? = null
      try {
        val m = gpuModel(CODEC_128)
        gpu = Codec(CODEC_128, m, 128, "GPU")
        gpu.run(IntArray(NUM_CB * 128))
        val n = min(sampleVoice.codes[0].size, 128)
        val buf = IntArray(NUM_CB * 128)
        for (q in 0 until NUM_CB) System.arraycopy(sampleVoice.codes[q], 0, buf, q * 128, n)
        val outGpu = gpu.run(buf).copyOf(n * FRAME)
        val outZeros = gpu.run(IntArray(NUM_CB * 128)).copyOf(n * FRAME)
        val cpu = cpuCodec()
        val outCpu = cpu.run(buf).copyOf(n * FRAME)
        val corr = pearson(outGpu, outCpu)
        val dep = pearson(outGpu, outZeros)
        if (corr >= 0.99 && dep < 0.98) {
          cpu.close()
          codecBackend = "GPU"
          return gpu
        }
        Log.w(TAG, "Audio8 GPU codec self-check failed (corr=$corr, dep=$dep); using CPU")
        gpu.close()
        codecBackend = "CPU"
        return cpu
      } catch (t: Throwable) {
        Log.w(TAG, "Audio8 GPU codec failed (${t.message}); using CPU", t)
        gpu?.close()
      }
    }
    return cpuCodec()
  }

  private fun cpuCodec(): Codec {
    codecBackend = "CPU"
    return Codec(CODEC_128, cpuModel(CODEC_128), 128, "CPU").also {
      it.run(IntArray(NUM_CB * 128))
    }
  }

  private fun codec192OrNull(): Codec? {
    if (codec192 != null || codec192Failed) return codec192
    val f = File(dir, CODEC_192)
    if (!f.isFile) {
      codec192Failed = true
      return null
    }
    codec192 =
      try {
        val m = if (codecBackend == "GPU") gpuModel(CODEC_192) else cpuModel(CODEC_192)
        Codec(CODEC_192, m, 192, codecBackend)
      } catch (t: Throwable) {
        Log.w(TAG, "Audio8 T192 codec creation failed: ${t.message}")
        codec192Failed = true
        null
      }
    return codec192
  }

  private fun kvLength(m: CompiledModel): Int {
    val dims =
      m.getInputTensorType("k_0", "decode").layout?.dimensions
        ?: error("slow graph decode/k_0 has no shape")
    check(dims.size == 4 && dims[0] == 1 && dims[1] == 2 && dims[2] > 0 && dims[3] == 64) {
      "Unexpected slow graph k_0 shape: $dims"
    }
    return dims[2]
  }

  private fun shortPrefillOrNull(): ShortPrefill? {
    val sig = "prefill_$PREFILL_SHORT"
    val probe = runCatching { slow.getInputBufferRequirements("mask", sig) }
    return if (probe.isSuccess) ShortPrefill(PREFILL_SHORT) else null
  }

  private fun zeroCache() {
    for (n in KV_NAMES) kvA.getValue(n).writeFloat(zeroKv)
  }

  private class Step(val logits: FloatArray, val hidden: FloatArray)

  private fun prefill(prompt: Array<IntArray>): Step {
    val p = prompt[0].size
    zeroCache()
    val codes = IntArray(ROWS * PREFILL_T)
    val pos = IntArray(PREFILL_T)
    var s = 0
    while (s < p - 1) {
      val rem = p - 1 - s
      val sp = shortPrefill
      if (sp != null && rem <= sp.t) {
        sp.run(prompt, s, rem)
        s += rem
        continue
      }
      val n = min(rem, PREFILL_T)
      codes.fill(0)
      for (r in 0 until ROWS) System.arraycopy(prompt[r], s, codes, r * PREFILL_T, n)
      for (i in 0 until PREFILL_T) pos[i] = s + i
      preMask.fill(NEG)
      for (i in 0 until PREFILL_T) {
        val allowed = min(s + i + 1, cache)
        java.util.Arrays.fill(preMask, i * cache, i * cache + allowed, 0f)
      }
      preCodes.writeInt(codes)
      prePos.writeInt(pos)
      preMaskBuf.writeFloat(preMask)
      val ins =
        HashMap<String, TensorBuffer>(64).apply {
          put("codes", preCodes)
          put("input_pos", prePos)
          put("mask", preMaskBuf)
          putAll(kvA)
        }
      val outs =
        HashMap<String, TensorBuffer>(64).apply {
          put("logits", preLogits)
          put("hidden", preHidden)
          putAll(kvA)
        }
      slow.run(ins, outs, "prefill_256")
      s += n
    }
    return decode(IntArray(ROWS) { prompt[it][p - 1] }, p - 1)
  }

  private fun decode(column: IntArray, pos: Int): Step {
    require(pos in 0 until cache) { "Position $pos out of KV cache bounds ($cache)" }
    decCodes.writeInt(column)
    decPos.writeInt(intArrayOf(pos))
    decMask.fill(NEG)
    java.util.Arrays.fill(decMask, 0, pos + 1, 0f)
    decMaskBuf.writeFloat(decMask)
    slow.run(decInA, decOutA, "decode")
    return Step(decLogits.readFloat(), decHidden.readFloat())
  }

  private fun fastFrame(hidden: FloatArray, semantic: Int, sampler: Audio8Sampler): IntArray {
    fHidden.writeFloat(hidden)
    tokenArr[0] = 0
    fToken.writeInt(tokenArr)
    fast.run(fIns[0], fOuts[0], "step")
    var c = (semantic - Audio8PromptConstants.SEM_BEGIN).coerceIn(0, CB_SIZE - 1)
    val codes = IntArray(NUM_CB)
    codes[0] = c
    for (p in 1 until NUM_CB) {
      tokenArr[0] = c
      fToken.writeInt(tokenArr)
      fast.run(fIns[p], fOuts[p], "step")
      c = sampler.code(fLogits.readFloat())
      codes[p] = c
    }
    return codes
  }

  fun countTokens(text: String): Int = tokenizer.encode(clean(text)).size

  fun synthesize(
    text: String,
    voiceId: String?,
    cancelled: () -> Boolean,
    seed: Long = System.nanoTime(),
    maxNew: Int = MAX_NEW,
  ): FloatArray {
    val cleanText = clean(text)
    if (cleanText.isEmpty()) return FloatArray(0)
    val voice = voiceId?.let { bundledVoices[it] }
    val prompt = buildPrompt(cleanText, voice?.transcript, voice?.codes)
    val p = prompt[0].size
    val limit = min(maxNew, cache - p).coerceAtLeast(1)
    var step = prefill(prompt)
    val sampler = Audio8Sampler(seed)
    val previous = ArrayDeque<Int>()
    val frames = ArrayList<IntArray>()

    for (i in 0 until limit) {
      if (cancelled()) throw CancellationException("Audio8 TTS cancelled")
      val sem = sampler.semantic(step.logits, previous)
      if (sem == Audio8PromptConstants.EOS) break
      val cb = fastFrame(step.hidden, sem, sampler)
      frames.add(cb)
      previous.addLast(sem)
      if (previous.size > 10) previous.removeFirst()
      val col = IntArray(ROWS)
      col[0] = sem
      System.arraycopy(cb, 0, col, 1, NUM_CB)
      step = decode(col, p + i)
    }
    if (frames.isEmpty()) return FloatArray(0)

    val n = frames.size
    val c = if (n <= 128) codec128 else (codec192OrNull() ?: codec128)
    val t = c.t
    val ctx = if (t > CODEC_CTX) CODEC_CTX else t / 2
    val wav = FloatArray(n * FRAME)
    var done = 0
    val buf = IntArray(NUM_CB * t)
    while (done < n) {
      if (cancelled()) throw CancellationException("Audio8 TTS cancelled during codec")
      val s = if (done == 0) 0 else max(0, done - ctx)
      val k = min(t, n - s)
      buf.fill(0)
      for (q in 0 until NUM_CB) for (j in 0 until k) buf[q * t + j] = frames[s + j][q]
      val out = c.run(buf)
      System.arraycopy(out, (done - s) * FRAME, wav, done * FRAME, (s + k - done) * FRAME)
      done = s + k
    }
    return wav
  }

  private fun buildPrompt(
    cleanTarget: String,
    refText: String?,
    refCodes: Array<IntArray>?,
  ): Array<IntArray> {
    val f = Audio8PromptConstants.FRAGMENTS
    if (refCodes == null) {
      val row0 =
        f.getValue("sys_open") +
          f.getValue("sys_noref") +
          f.getValue("im_end_nl") +
          f.getValue("user_open") +
          tokenizer.encode(cleanTarget) +
          f.getValue("im_end_nl") +
          f.getValue("asst_voice")
      return Array(ROWS) { r -> if (r == 0) row0 else IntArray(row0.size) }
    }
    var rt = clean(refText ?: "")
    if (!rt.contains("<|speaker:")) rt = "<|speaker:0|>$rt"
    val prefix =
      f.getValue("sys_open") +
        f.getValue("sys_ref") +
        tokenizer.encode(rt) +
        f.getValue("speech")
    val suffix =
      f.getValue("im_end_nl") +
        f.getValue("user_open") +
        tokenizer.encode(cleanTarget) +
        f.getValue("im_end_nl") +
        f.getValue("asst_voice")
    val l = refCodes[0].size
    val row0 = prefix + IntArray(l) { refCodes[0][it] + Audio8PromptConstants.SEM_BEGIN } + suffix
    val prompt = Array(ROWS) { IntArray(row0.size) }
    prompt[0] = row0
    for (r in 1 until ROWS) System.arraycopy(refCodes[r - 1], 0, prompt[r], prefix.size, l)
    return prompt
  }

  private fun pearson(a: FloatArray, b: FloatArray): Double {
    val n = min(a.size, b.size)
    if (n <= 1) return 0.0
    var ma = 0.0
    var mb = 0.0
    for (i in 0 until n) {
      ma += a[i]
      mb += b[i]
    }
    ma /= n
    mb /= n
    var sab = 0.0
    var saa = 0.0
    var sbb = 0.0
    for (i in 0 until n) {
      val x = a[i] - ma
      val y = b[i] - mb
      sab += x * y
      saa += x * x
      sbb += y * y
    }
    val denom = sqrt(saa * sbb)
    return if (denom > 0.0) sab / denom else 0.0
  }

  override fun close() {
    runCatching { codec128.close() }
    codec192?.close()
    codec192 = null
    kvA.values.forEach { runCatching { it.close() } }
    listOf(decCodes, decPos, decMaskBuf, decLogits, decHidden, preCodes, prePos, preMaskBuf, preLogits, preHidden)
      .forEach { runCatching { it.close() } }
    shortPrefill?.close()
    runCatching { slow.close() }
    fOwned.forEach { runCatching { it.close() } }
    runCatching { fHidden.close() }
    runCatching { fToken.close() }
    runCatching { fLogits.close() }
    runCatching { fast.close() }
  }

  companion object {
    const val NUM_CB = 10
    const val ROWS = NUM_CB + 1
    const val CB_SIZE = 4096
    const val DIM = 896
    const val FAST_KV_FLOATS = 4 * 1 * 2 * NUM_CB * 64
    const val PREFILL_T = 256
    const val PREFILL_SHORT = 64
    const val SR = 44100
    const val FRAME = 2048
    const val NEG = -1e9f
    const val MAX_NEW = 512
    const val CODEC_CTX = 128

    const val SLOW = "slow_ar_int8.tflite"
    const val FAST = "fast_ar_int8.tflite"
    const val CODEC_128 = "codec_decoder_fp16_T128.tflite"
    const val CODEC_192 = "codec_decoder_fp16_T192.tflite"

    val KV_NAMES: List<String> = (0 until 24).flatMap { listOf("k_$it", "v_$it") }

    val REQUIRED_FILES: List<String> =
      listOf(
        FAST,
        CODEC_128,
        CODEC_192,
        "tokenizer.json",
        "en_codes.npy",
        "en_meta.json",
        "ja_codes.npy",
        "ja_meta.json",
      )

    fun clean(t: String): String {
      val words = ArrayList<String>()
      val sb = StringBuilder()
      for (c in t) {
        if (Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085') {
          if (sb.isNotEmpty()) {
            words.add(sb.toString())
            sb.setLength(0)
          }
        } else {
          sb.append(c)
        }
      }
      if (sb.isNotEmpty()) words.add(sb.toString())
      return words.joinToString(" ")
    }
  }
}

internal class Audio8Sampler(
  seed: Long,
  private val temperature: Double = 0.7,
  private val topP: Double = 0.9,
  private val topK: Int = 50,
) {
  private val rng = SplittableRandom(seed)
  private val idx = IntArray(64)
  private val kept = IntArray(64)
  private val vals = DoubleArray(64)

  private fun u(): Double = (1.0 - rng.nextDouble()).coerceAtLeast(Double.MIN_VALUE)

  fun draw(scores: FloatArray, k: Int, pTop: Double, t: Double): Int {
    val kk = min(k, scores.size)
    var cnt = 0
    for (i in scores.indices) {
      val v = scores[i]
      if (cnt == kk && v <= scores[idx[cnt - 1]]) continue
      var j = if (cnt < kk) cnt++ else kk - 1
      while (j > 0 && scores[idx[j - 1]] < v) {
        idx[j] = idx[j - 1]
        j--
      }
      idx[j] = i
    }
    val mx = scores[idx[0]].toDouble()
    var sum = 0.0
    for (v in scores) sum += exp(v - mx)
    var cum = 0.0
    var nk = 0
    for (j in 0 until cnt) {
      cum += exp(scores[idx[j]] - mx) / sum
      if (j == 0 || cum <= pTop) kept[nk++] = idx[j]
    }
    java.util.Arrays.sort(kept, 0, nk)
    val tt = max(t, 1e-5)
    var m2 = Double.NEGATIVE_INFINITY
    for (j in 0 until nk) {
      vals[j] = scores[kept[j]] / tt
      if (vals[j] > m2) m2 = vals[j]
    }
    var s2 = 0.0
    for (j in 0 until nk) {
      vals[j] = exp(vals[j] - m2)
      s2 += vals[j]
    }
    var best = kept[0]
    var bestV = Double.NEGATIVE_INFINITY
    for (j in 0 until nk) {
      val r = (vals[j] / s2) / (-ln(u()))
      if (r > bestV) {
        bestV = r
        best = kept[j]
      }
    }
    return best
  }

  fun semantic(logits: FloatArray, previous: Collection<Int>): Int {
    val normal = draw(logits, topK, topP, temperature)
    val high = draw(logits, topK, 0.9, 1.0)
    val normalId =
      if (normal < Audio8CoreEngine.CB_SIZE) Audio8PromptConstants.SEM_BEGIN + normal
      else Audio8PromptConstants.EOS
    val highId =
      if (high < Audio8CoreEngine.CB_SIZE) Audio8PromptConstants.SEM_BEGIN + high
      else Audio8PromptConstants.EOS
    return if (
      previous.isNotEmpty() &&
        normalId in previous &&
        normalId in Audio8PromptConstants.SEM_BEGIN..Audio8PromptConstants.SEM_END
    ) {
      highId
    } else {
      normalId
    }
  }

  fun code(logits: FloatArray): Int = draw(logits, topK, topP, temperature)
}
