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

package com.google.ai.edge.gallery.services.asr.onnx

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.nio.ShortBuffer
import java.util.Locale

/** Shared ONNX Runtime session, tensor creation, and language-tag utilities for ONNX ASR engines. */
internal object OnnxAsrRuntime {

  fun defaultSessionOptions(): OrtSession.SessionOptions {
    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    return OrtSession.SessionOptions().apply {
      setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
      setIntraOpNumThreads(threads)
    }
  }

  fun createSession(env: OrtEnvironment, modelFile: File): OrtSession =
    defaultSessionOptions().use { opts -> env.createSession(modelFile.absolutePath, opts) }

  fun tensorInfo(session: OrtSession, inputName: String): TensorInfo? =
    session.inputInfo[inputName]?.info as? TensorInfo

  fun createIntTensor(
    env: OrtEnvironment,
    values: LongArray,
    shape: LongArray,
    javaType: OnnxJavaType,
  ): OnnxTensor =
    when (javaType) {
      OnnxJavaType.INT32 -> {
        val intValues = IntArray(values.size) { values[it].toInt() }
        OnnxTensor.createTensor(env, IntBuffer.wrap(intValues), shape)
      }
      else -> OnnxTensor.createTensor(env, LongBuffer.wrap(values), shape)
    }

  fun createScalarOr1DIntTensor(
    env: OrtEnvironment,
    value: Long,
    info: TensorInfo?,
  ): OnnxTensor {
    val shape =
      if (info != null && (info.isScalar || info.shape.isEmpty())) {
        longArrayOf()
      } else {
        longArrayOf(1L)
      }
    return createIntTensor(env, longArrayOf(value), shape, info?.type ?: OnnxJavaType.INT64)
  }

  fun createZeroTensor(
    env: OrtEnvironment,
    shape: LongArray,
    javaType: OnnxJavaType,
  ): OnnxTensor {
    val count = shape.fold(1L) { acc, dim -> acc * dim }.toInt().coerceAtLeast(0)
    return when (javaType) {
      OnnxJavaType.FLOAT16 -> {
        val buf =
          ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        OnnxTensor.createTensor(env, buf, shape, OnnxJavaType.FLOAT16)
      }
      else -> {
        val buf = FloatBuffer.allocate(count)
        OnnxTensor.createTensor(env, buf, shape)
      }
    }
  }

  fun readInt64Array(tensor: OnnxTensor): LongArray {
    val type = (tensor.info as? TensorInfo)?.type
    return if (type == OnnxJavaType.INT32) {
      val buf = tensor.intBuffer
      LongArray(buf.remaining()) { buf.get().toLong() }
    } else {
      val buf = tensor.longBuffer
      LongArray(buf.remaining()) { buf.get() }
    }
  }

  fun readFloatArray(tensor: OnnxTensor): FloatArray {
    val buf = tensor.floatBuffer
    val dup = buf.duplicate()
    dup.rewind()
    val out = FloatArray(dup.remaining())
    dup.get(out)
    return out
  }

  fun argmax(values: FloatArray, offset: Int, count: Int): Int {
    var bestIdx = 0
    var bestScore = Float.NEGATIVE_INFINITY
    for (i in 0 until count) {
      val v = values[offset + i]
      if (v > bestScore) {
        bestScore = v
        bestIdx = i
      }
    }
    return bestIdx
  }

  /**
   * Computes the flat start offset of the final sequence step inside [logitsSize] floats for an
   * ONNX decoder whose `logits` output may either include all prompt steps (`[1, N, V]`) or only
   * the final step (`[1, 1, V]`).
   */
  fun lastTokenLogitOffset(logitsSize: Int, vocabSize: Int, logitsShape: LongArray? = null): Int {
    if (vocabSize <= 0 || logitsSize <= vocabSize) return 0
    val seqOut =
      logitsShape
        ?.getOrNull(1)
        ?.toInt()
        ?.takeIf { it > 0 }
        ?: (logitsSize / vocabSize)
    return ((seqOut - 1) * vocabSize).coerceIn(0, (logitsSize - vocabSize).coerceAtLeast(0))
  }

  /** Converts a BCP-47 language tag (e.g. `"de-DE"`, `"cmn-Hans-CN"`) to a 2-letter ISO code. */
  fun normalizeIso639_1(languageCode: String?): String? {
    val trimmed = languageCode?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed.equals("auto", ignoreCase = true)) return null
    val subtag = Locale.forLanguageTag(trimmed).language.lowercase(Locale.ROOT)
    return when (subtag) {
      "cmn", "yue" -> "zh"
      "iw" -> "he"
      "in" -> "id"
      "", "und" -> null
      else -> subtag
    }
  }

  /** Logs safely on Android while remaining a no-op under unmocked JVM unit tests. */
  fun logD(tag: String, message: String) {
    runCatching { Log.d(tag, message) }
  }

  fun logI(tag: String, message: String) {
    runCatching { Log.i(tag, message) }
  }

  fun logE(tag: String, message: String, throwable: Throwable) {
    runCatching { Log.e(tag, message, throwable) }
  }
}
