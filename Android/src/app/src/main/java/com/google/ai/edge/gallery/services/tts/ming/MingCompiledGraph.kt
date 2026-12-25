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
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.Closeable
import java.io.File

private const val TAG = "AGMingCompiledGraph"

internal enum class MingBackend(val label: String) {
  CPU("CPU"),
  GPU("GPU"),
  GPU32("GPU FP32"),
}

internal data class MingRoleSpec(val backend: MingBackend, val file: String)

internal class MingPlacement(val name: String, val roles: Map<String, MingRoleSpec>) {
  companion object {
    val GPU_PLACEMENT =
      MingPlacement(
        name = "Q1",
        roles =
          linkedMapOf(
            "lm" to MingRoleSpec(MingBackend.GPU32, "lm2_wfp16.tflite"),
            "flow" to MingRoleSpec(MingBackend.GPU, "flow_r4b_s10_wfp16.tflite"),
            "agg" to MingRoleSpec(MingBackend.GPU32, "agg_r4b_wfp16.tflite"),
            "dec" to MingRoleSpec(MingBackend.GPU, "dec_c16_wfp16.tflite"),
          ),
      )

    val CPU_PLACEMENT =
      MingPlacement(
        name = "Q5",
        roles =
          linkedMapOf(
            "lm" to MingRoleSpec(MingBackend.CPU, "lm2_wfp16.tflite"),
            "flow" to MingRoleSpec(MingBackend.CPU, "flow_r4b_s10_wfp16.tflite"),
            "agg" to MingRoleSpec(MingBackend.CPU, "agg_r4b_wfp16.tflite"),
            "dec" to MingRoleSpec(MingBackend.CPU, "dec_c16_wfp16.tflite"),
          ),
      )

    val REQUIRED_FILES: List<String> =
      listOf(
        "dec_c16_wfp16.tflite",
        "flow_r4b_s10_wfp16.tflite",
        "agg_r4b_wfp16.tflite",
        "embed_tokens_f16.bin",
        "temb_epss10.bin",
        "istft_window.bin",
        "stop_head.bin",
        "char_classes.bin",
        "tokenizer_vocab.txt",
        "tokenizer_merges.txt",
        "tokenizer_added.txt",
      )
  }
}

internal interface MingGraphCall : Closeable {
  fun call(sig: String, inputs: Array<FloatArray>, read: IntArray? = null): Array<FloatArray?>
}

/** Wraps one LiteRT [CompiledModel] `.tflite` graph with pre-allocated I/O [TensorBuffer]s. */
internal class MingCompiledGraph(
  env: Environment,
  val file: File,
  val backend: MingBackend,
  signatures: Map<String, Pair<Int, Int>>,
  shareConstants: Boolean = true,
) : MingGraphCall {
  private val model: CompiledModel
  private val ins = HashMap<String, Array<TensorBuffer>>()
  private val outs = HashMap<String, Array<TensorBuffer>>()
  private val inMaps = HashMap<String, Map<String, TensorBuffer>>()
  private val outMaps = HashMap<String, Map<String, TensorBuffer>>()

  init {
    val opts =
      when (backend) {
        MingBackend.CPU ->
          CompiledModel.Options(Accelerator.CPU).apply {
            cpuOptions = CompiledModel.CpuOptions(numThreads = 4)
          }
        MingBackend.GPU,
        MingBackend.GPU32 ->
          CompiledModel.Options(Accelerator.GPU).apply {
            val precision =
              if (backend == MingBackend.GPU32) {
                CompiledModel.GpuOptions.Precision.FP32
              } else {
                null
              }
            if (precision != null || shareConstants) {
              gpuOptions =
                CompiledModel.GpuOptions(
                  precision = precision,
                  constantTensorSharing = if (shareConstants) true else null,
                )
            }
          }
      }
    val t0 = System.nanoTime()
    model = CompiledModel.create(file.absolutePath, opts, env)
    for ((sig, io) in signatures) {
      val i = Array(io.first) { model.createInputBuffer("args_$it", sig) }
      val o = Array(io.second) { model.createOutputBuffer("output_$it", sig) }
      ins[sig] = i
      outs[sig] = o
      inMaps[sig] = i.withIndex().associate { "args_${it.index}" to it.value }
      outMaps[sig] = o.withIndex().associate { "output_${it.index}" to it.value }
    }
    val elapsedMs = (System.nanoTime() - t0) / 1e6
    Log.i(TAG, "Compiled ${file.name} on ${backend.label} in ${"%.0f".format(elapsedMs)} ms")
  }

  override fun call(
    sig: String,
    inputs: Array<FloatArray>,
    read: IntArray?,
  ): Array<FloatArray?> {
    val i = ins.getValue(sig)
    require(inputs.size == i.size) { "$sig takes ${i.size} inputs, got ${inputs.size}" }
    for (k in i.indices) i[k].writeFloat(inputs[k])
    model.run(inMaps.getValue(sig), outMaps.getValue(sig), sig)
    val o = outs.getValue(sig)
    val res = arrayOfNulls<FloatArray>(o.size)
    for (k in read ?: IntArray(o.size) { it }) res[k] = o[k].readFloat()
    return res
  }

  override fun close() {
    ins.values.forEach { a -> a.forEach { it.close() } }
    outs.values.forEach { a -> a.forEach { it.close() } }
    ins.clear()
    outs.clear()
    model.close()
  }

  companion object {
    private val LM = mapOf("prefill" to (6 to 3), "step" to (6 to 3))
    private val FLOW = mapOf("flow" to (4 to 1))
    private val AGG = mapOf("agg" to (1 to 1))
    private val DEC = mapOf("dec" to (6 to 3))

    fun signaturesOf(role: String): Map<String, Pair<Int, Int>> =
      when (role) {
        "lm" -> LM
        "flow" -> FLOW
        "agg" -> AGG
        else -> DEC
      }
  }
}
