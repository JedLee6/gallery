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

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Unicode character classes matching the Python `regex` and `str` rules bundled in Ming's
 * `char_classes.bin`.
 */
internal class MingCharClasses private constructor(
  private val starts: IntArray,
  private val bits: IntArray,
) {
  companion object {
    const val L = 1
    const val N = 2
    const val WS = 4
    const val PY_SPACE = 8
    const val PY_ALNUM = 16
    const val PY_DIGIT = 32

    fun load(file: File): MingCharClasses = parse(file.readBytes())

    fun parse(bytes: ByteArray): MingCharClasses {
      val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
      val n = bb.int
      val starts = IntArray(n)
      val bits = IntArray(n)
      for (i in 0 until n) {
        starts[i] = bb.int
        bits[i] = bb.int
      }
      require(n > 0 && starts[0] == 0) { "char_classes.bin: bad header" }
      return MingCharClasses(starts, bits)
    }
  }

  fun bitsOf(cp: Int): Int {
    var lo = 0
    var hi = starts.size - 1
    while (lo < hi) {
      val mid = (lo + hi + 1) ushr 1
      if (starts[mid] <= cp) lo = mid else hi = mid - 1
    }
    return bits[lo]
  }

  fun isLetter(cp: Int) = bitsOf(cp) and L != 0

  fun isNumber(cp: Int) = bitsOf(cp) and N != 0

  fun isRegexSpace(cp: Int) = bitsOf(cp) and WS != 0

  fun isPySpace(cp: Int) = bitsOf(cp) and PY_SPACE != 0

  fun isPyAlnum(cp: Int) = bitsOf(cp) and PY_ALNUM != 0

  fun isPyDigit(cp: Int) = bitsOf(cp) and PY_DIGIT != 0

  fun pyStrip(s: String): String = pyRstrip(pyLstrip(s))

  fun pyLstrip(s: String): String {
    var i = 0
    while (i < s.length) {
      val cp = s.codePointAt(i)
      if (!isPySpace(cp)) break
      i += Character.charCount(cp)
    }
    return s.substring(i)
  }

  fun pyRstrip(s: String): String {
    var j = s.length
    while (j > 0) {
      val cp = s.codePointBefore(j)
      if (!isPySpace(cp)) break
      j -= Character.charCount(cp)
    }
    return s.substring(0, j)
  }
}
