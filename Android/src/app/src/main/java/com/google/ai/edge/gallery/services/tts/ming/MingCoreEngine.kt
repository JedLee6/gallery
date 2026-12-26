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

package com.google.ai.edge.gallery.services.tts.ming

import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.Environment
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.Random
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.min

private const val TAG = "AGMingCoreEngine"

/**
 * Multi-graph Ming-3.0-tts-0.5B LiteRT runtime:
 * LM prefill/step + 10-step CFM flow matching + aggregator + streaming VAE decoder & ISTFT.
 */
internal class MingCoreEngine(
  dir: File,
  placement: MingPlacement,
  env: Environment,
  graphFactory: ((role: String, file: File, backend: MingBackend) -> MingGraphCall)? = null,
) : Closeable {
  private val cc = MingCharClasses.load(File(dir, "char_classes.bin"))
  private val tokenizer =
    MingQwenTokenizer(
      File(dir, "tokenizer_vocab.txt"),
      File(dir, "tokenizer_merges.txt"),
      File(dir, "tokenizer_added.txt"),
      cc,
    )
  val frontend = MingTextFrontend(cc)
  private val embedChannel = RandomAccessFile(File(dir, "embed_tokens_f16.bin"), "r").channel
  private val embed: MappedByteBuffer =
    embedChannel.map(FileChannel.MapMode.READ_ONLY, 0, embedChannel.size()).also {
      it.order(ByteOrder.LITTLE_ENDIAN)
    }
  private val temb = MingHostMath.readF32(File(dir, "temb_epss10.bin"))
  private val istft = MingIstft(MingHostMath.readF32(File(dir, "istft_window.bin")))
  private val stopHead = MingStopHead(File(dir, "stop_head.bin"))
  private val decExec: ExecutorService = Executors.newSingleThreadExecutor {
    Thread(it, "ming3tts-decoder")
  }
  private val graphs = LinkedHashMap<String, MingGraphCall>()
  private val decChunk = MingHostMath.DEC_CHUNK

  private val pk = FloatArray(MingHostMath.KV * MingHostMath.LM_PAST * MingHostMath.HEAD_DIM)
  private val pv = FloatArray(pk.size)
  private val cos64 = FloatArray(64 * 64)
  private val sin64 = FloatArray(64 * 64)
  private val cos1 = FloatArray(64)
  private val sin1 = FloatArray(64)
  private val mask1 = FloatArray(MingHostMath.LM_PAST + 1)

  init {
    require(temb.size == MingHostMath.FLOW_STEPS * MingHostMath.TEMB) {
      "temb_epss10.bin size ${temb.size} != expected ${MingHostMath.FLOW_STEPS * MingHostMath.TEMB}"
    }
    try {
      for ((role, spec) in placement.roles) {
        val file = File(dir, spec.file)
        graphs[role] =
          graphFactory?.invoke(role, file, spec.backend)
            ?: MingCompiledGraph(env, file, spec.backend, MingCompiledGraph.signaturesOf(role))
      }
    } catch (t: Throwable) {
      close()
      throw t
    }
  }

  private fun embedRow(id: Int, out: FloatArray, off: Int) {
    var b = id * MingHostMath.HIDDEN * 2
    for (j in 0 until MingHostMath.HIDDEN) {
      out[off + j] = MingHostMath.halfToFloat(embed.getShort(b).toInt() and 0xffff)
      b += 2
    }
  }

  private inner class Decoder(private val sink: (FloatArray) -> Unit) {
    val lats = ArrayList<FloatArray>()
    private val chunk = decChunk
    private val positions = MingHostMath.POS_PER_LATENT * chunk
    private var a = 0
    private var dpk = FloatArray(MingHostMath.KV * MingHostMath.DEC_PAST * MingHostMath.HEAD_DIM)
    private var dpv = FloatArray(dpk.size)
    private val stream = istft.Stream()
    private val cosC = FloatArray(positions * 64)
    private val sinC = FloatArray(positions * 64)
    private val window = FloatArray((chunk + 2) * MingHostMath.LATENT)
    private val frameBuf = FloatArray(3528)
    private val dec = graphs.getValue("dec")

    fun drain(last: Boolean) {
      while (lats.size >= a + chunk + 1 || (last && a < lats.size)) {
        MingHostMath.decLatentWindow(lats, a, chunk, window)
        MingHostMath.rope(4 * a, positions, cosC, sinC)
        val o =
          dec.call(
            "dec",
            arrayOf(window, cosC, sinC, MingHostMath.decMask(4 * a, positions), dpk, dpv),
          )
        dpk = o[1]!!
        dpv = o[2]!!
        val head = o[0]!!
        val real = if (last) min(chunk, lats.size - a) else chunk
        for (r in 0 until 4 * real) {
          istft.frame(head, r * MingHostMath.HEAD_WIDTH, frameBuf)
          stream.push(frameBuf)
        }
        stream.flush(sink)
        a += chunk
      }
    }

    fun finish() = stream.finish(sink)
  }

  private class DecoderFeed(private val decoder: Decoder) {
    private val queue = LinkedBlockingQueue<FloatArray>()
    @Volatile private var abort = false
    private lateinit var future: Future<*>

    fun start(exec: ExecutorService) {
      future =
        exec.submit {
          while (true) {
            val x = queue.take()
            if (abort) break
            if (x === END) {
              decoder.drain(true)
              decoder.finish()
              break
            }
            decoder.lats.add(x)
            decoder.drain(false)
          }
        }
    }

    fun add(latent: FloatArray) {
      if (future.isDone) await()
      queue.put(latent)
    }

    fun end() {
      queue.put(END)
    }

    fun abort() {
      abort = true
      queue.put(END)
      runCatching { future.get() }
    }

    fun await() {
      try {
        future.get()
      } catch (e: ExecutionException) {
        throw e.cause ?: e
      }
    }

    companion object {
      private val END = FloatArray(0)
    }
  }

  fun generate(
    text: String,
    languageId: String?,
    voiceId: String?,
    onPcm: (FloatArray) -> Unit,
    cancelled: () -> Boolean,
    maxDecodeSteps: Int = 1000,
    seed: Long = System.nanoTime(),
  ) {
    val built =
      MingPromptContract.buildInputIds(
        tokenizer,
        MingPromptContract.ttsPrompt(languageId),
        text,
        voiceId?.takeIf { it.isNotBlank() }?.let { MingPromptContract.ipInstruction(it) },
      )
    val ids = built.ids
    val promptLen = ids.size
    require(promptLen < MingHostMath.MAX_CACHE_LEN - 1) {
      "Prompt of $promptLen tokens exceeds Ming cache window"
    }
    val hidden = MingHostMath.HIDDEN
    val rows = FloatArray(promptLen * hidden)
    for (i in 0 until promptLen) embedRow(ids[i], rows, i * hidden)
    for (p in built.speakerPositions) {
      rows.fill(0f, p * hidden, (p + 1) * hidden)
    }

    pk.fill(0f)
    pv.fill(0f)
    val lm = graphs.getValue("lm")
    val x64 = FloatArray(64 * hidden)
    val slot = MingHostMath.LM_PAST * MingHostMath.HEAD_DIM
    var start = 0
    while (start < promptLen - 1) {
      val n = min(64, promptLen - 1 - start)
      x64.fill(0f)
      System.arraycopy(rows, start * hidden, x64, 0, n * hidden)
      MingHostMath.rope(start, 64, cos64, sin64)
      val out =
        lm.call(
          "prefill",
          arrayOf(x64, cos64, sin64, MingHostMath.lmMask(start, 64), pk, pv),
          intArrayOf(1, 2),
        )
      val k = out[1]!!
      val vv = out[2]!!
      for (g in 0 until MingHostMath.KV) {
        System.arraycopy(k, g * 64 * 64, pk, g * slot + start * 64, n * 64)
        System.arraycopy(vv, g * 64 * 64, pv, g * slot + start * 64, n * 64)
      }
      start += 64
      if (cancelled()) throw CancellationException("Ming TTS cancelled during prefill")
    }

    var hist = FloatArray(64)
    var x = rows.copyOfRange((promptLen - 1) * hidden, promptLen * hidden)
    val budget = MingHostMath.MAX_CACHE_LEN - promptLen
    val maxSteps = min(maxDecodeSteps, budget)
    val rng = Random(seed)
    val decoder = Decoder(onPcm)
    val feed = DecoderFeed(decoder).also { it.start(decExec) }
    val tStart = System.nanoTime()
    var stepsRun = 0
    var stopped = false
    val flow = graphs.getValue("flow")
    val agg = graphs.getValue("agg")
    try {
      for (step in 0 until maxSteps) {
        if (cancelled()) throw CancellationException("Ming TTS cancelled")
        val pos = promptLen - 1 + step
        MingHostMath.rope(pos, 1, cos1, sin1)
        MingHostMath.lmMask(pos, 1, mask1)
        val noise = FloatArray(64) { rng.nextGaussian().toFloat() }
        val o = lm.call("step", arrayOf(x, cos1, sin1, mask1, pk, pv))
        val z = o[0]!!
        val k = o[1]!!
        val vv = o[2]!!
        for (gi in 0 until MingHostMath.KV) {
          System.arraycopy(k, gi * 64, pk, gi * slot + pos * 64, 64)
          System.arraycopy(vv, gi * 64, pv, gi * slot + pos * 64, 64)
        }
        val logits = stopHead.logits(z)
        check(!logits[0].isNaN() && !logits[1].isNaN()) {
          "Ming LM produced non-finite stop logits at step $step"
        }
        val latent = flow.call("flow", arrayOf(z, hist, noise, temb))[0]!!
        val (stop, _) = MingHostMath.stopDecision(logits[0], logits[1], step)
        val last = stop || step == maxSteps - 1
        stepsRun = step + 1
        if (stop) stopped = true
        feed.add(latent)
        if (last) feed.end()
        if (stop) break
        if (!last) {
          x = agg.call("agg", arrayOf(latent))[0]!!
          hist = latent
        }
      }
      feed.await()
      val elapsedMs = (System.nanoTime() - tStart) / 1e6
      Log.i(
        TAG,
        "Ming fragment synthesized: promptLen=$promptLen, steps=$stepsRun, stop=$stopped, " +
          "elapsed=${"%.0f".format(elapsedMs)} ms",
      )
    } catch (t: Throwable) {
      feed.abort()
      throw t
    }
  }

  override fun close() {
    decExec.shutdownNow()
    graphs.values.forEach { runCatching { it.close() } }
    graphs.clear()
    runCatching { embedChannel.close() }
  }

  companion object {
    fun openWithFallback(dir: File): Pair<Environment, MingCoreEngine> {
      val env = Environment.create()
      val available = runCatching { env.getAvailableAccelerators() }.getOrDefault(emptySet())
      val placement =
        if (Accelerator.GPU in available) {
          MingPlacement.GPU_PLACEMENT
        } else {
          MingPlacement.CPU_PLACEMENT
        }
      return try {
        env to MingCoreEngine(dir, placement, env)
      } catch (e: Throwable) {
        if (placement != MingPlacement.CPU_PLACEMENT) {
          Log.w(TAG, "GPU Ming compilation failed (${e.message}); falling back to CPU", e)
          env to MingCoreEngine(dir, MingPlacement.CPU_PLACEMENT, env)
        } else {
          runCatching { env.close() }
          throw e
        }
      }
    }
  }
}
