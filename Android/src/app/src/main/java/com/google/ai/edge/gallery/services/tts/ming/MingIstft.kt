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

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Streaming 3528-point inverse real FFT + overlap-add ISTFT synthesis head for Ming-3.0-tts-0.5B
 * outputting 44.1 kHz mono float samples.
 */
internal class MingIstft(private val window: FloatArray) {
  val n = window.size // 3528
  val hop = 882
  val pad = (n - hop) / 2 // 1323
  private val half = n / 2 + 1 // 1765
  private val fft = MixedRadixFft(n)
  private val re = DoubleArray(n)
  private val im = DoubleArray(n)
  private val w2 = FloatArray(n) { window[it] * window[it] }

  init {
    require(n == 3528) { "Expected ISTFT window length 3528, got $n" }
  }

  fun frame(head: FloatArray, off: Int, out: FloatArray) {
    for (k in 0 until half) {
      val mag = min(exp(head[off + k].toDouble()).toFloat(), 100f)
      val p = head[off + half + k].toDouble()
      val r = mag * cos(p).toFloat()
      val i = mag * sin(p).toFloat()
      re[k] = r.toDouble()
      im[k] = i.toDouble()
    }
    im[0] = 0.0
    im[half - 1] = 0.0
    for (k in 1 until half - 1) {
      re[n - k] = re[k]
      im[n - k] = -im[k]
    }
    fft.inverse(re, im)
    for (t in 0 until n) out[t] = (re[t] / n).toFloat() * window[t]
  }

  inner class Stream {
    private var y = FloatArray(4 * n)
    private var env = FloatArray(4 * n)
    private var used = 0
    private var frames = 0
    private var done = 0

    fun push(frame: FloatArray) {
      val need = frames * hop + n - done
      if (y.size < need) {
        y = y.copyOf(need * 2)
        env = env.copyOf(need * 2)
      }
      if (used < need) used = need
      val o = frames * hop - done
      for (t in 0 until n) {
        y[o + t] += frame[t]
        env[o + t] += w2[t]
      }
      frames++
    }

    fun flush(sink: (FloatArray) -> Unit) = emit(frames * hop, sink)

    fun finish(sink: (FloatArray) -> Unit) {
      if (frames == 0) return
      emit((frames - 1) * hop + n - pad, sink)
    }

    private fun emit(upto: Int, sink: (FloatArray) -> Unit) {
      val k = upto - done
      if (k <= 0) return
      val lo = maxOf(0, pad - done)
      if (lo < k) sink(FloatArray(k - lo) { y[lo + it] / env[lo + it] })
      System.arraycopy(y, k, y, 0, used - k)
      System.arraycopy(env, k, env, 0, used - k)
      java.util.Arrays.fill(y, used - k, used, 0f)
      java.util.Arrays.fill(env, used - k, used, 0f)
      used -= k
      done = upto
    }
  }
}

internal class MixedRadixFft(private val n: Int) {
  private val factors = MingIntList()
  private val cosT = DoubleArray(n) { cos(2.0 * PI * it / n) }
  private val sinT = DoubleArray(n) { sin(2.0 * PI * it / n) }
  private val tr = DoubleArray(n)
  private val ti = DoubleArray(n)
  private val sr = DoubleArray(64)
  private val si = DoubleArray(64)

  init {
    var m = n
    var p = 2
    while (m > 1) {
      while (m % p == 0) {
        factors.add(p)
        m /= p
      }
      p++
      require(p <= 64 || m == 1) { "n=$n has an unsupported prime factor" }
    }
  }

  fun inverse(re: DoubleArray, im: DoubleArray) {
    System.arraycopy(re, 0, tr, 0, n)
    System.arraycopy(im, 0, ti, 0, n)
    rec(tr, ti, 0, 1, re, im, 0, n, 0)
  }

  private fun rec(
    inR: DoubleArray,
    inI: DoubleArray,
    inOff: Int,
    stride: Int,
    outR: DoubleArray,
    outI: DoubleArray,
    outOff: Int,
    len: Int,
    fi: Int,
  ) {
    if (len == 1) {
      outR[outOff] = inR[inOff]
      outI[outOff] = inI[inOff]
      return
    }
    val p = factors[fi]
    val m = len / p
    for (r in 0 until p) {
      rec(inR, inI, inOff + r * stride, stride * p, outR, outI, outOff + r * m, m, fi + 1)
    }
    val tw = n / len
    for (k in 0 until m) {
      for (r in 0 until p) {
        sr[r] = outR[outOff + r * m + k]
        si[r] = outI[outOff + r * m + k]
      }
      for (q in 0 until p) {
        val idx = k + q * m
        var accR = 0.0
        var accI = 0.0
        for (r in 0 until p) {
          val e = (r.toLong() * idx % len).toInt() * tw
          val c = cosT[e]
          val s = sinT[e]
          accR += sr[r] * c - si[r] * s
          accI += sr[r] * s + si[r] * c
        }
        outR[outOff + idx] = accR
        outI[outOff + idx] = accI
      }
    }
  }
}
