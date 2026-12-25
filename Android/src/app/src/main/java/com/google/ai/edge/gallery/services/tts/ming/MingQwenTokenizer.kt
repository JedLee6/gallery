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
import java.text.Normalizer

/** Qwen2 byte-level BPE tokenizer for Ming-3.0-tts-0.5B. */
internal class MingQwenTokenizer(
  vocabFile: File,
  mergesFile: File,
  addedFile: File,
  private val cc: MingCharClasses,
) {
  private val vocab = HashMap<String, Int>(200_000)
  private val merges = HashMap<Long, Long>(200_000)
  private val added = ArrayList<Pair<String, Int>>()
  private val byteChar = IntArray(256)
  private val singleByteId = IntArray(256)
  private val cache = HashMap<String, IntArray>()

  init {
    vocabFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
      var id = 0
      for (line in lines) {
        if (line.isEmpty()) continue
        vocab[line] = id++
      }
    }
    mergesFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
      var rank = 0
      for (line in lines) {
        if (line.isEmpty()) continue
        val sp = line.indexOf(' ')
        val a = line.substring(0, sp)
        val b = line.substring(sp + 1)
        val ia = requireNotNull(vocab[a]) { "merge left not in vocab: $a" }
        val ib = requireNotNull(vocab[b]) { "merge right not in vocab: $b" }
        val im = requireNotNull(vocab[a + b]) { "merge result not in vocab: $a$b" }
        val key = (ia.toLong() shl 32) or (ib.toLong() and 0xffffffffL)
        merges[key] = (rank.toLong() shl 32) or (im.toLong() and 0xffffffffL)
        rank++
      }
    }
    addedFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
      for (line in lines) {
        if (line.isEmpty()) continue
        val tab = line.indexOf('\t')
        added.add(line.substring(tab + 1) to line.substring(0, tab).toInt())
      }
    }
    added.sortByDescending { it.first.length }

    val bs = ArrayList<Int>()
    for (b in '!'.code..'~'.code) bs.add(b)
    for (b in 0xA1..0xAC) bs.add(b)
    for (b in 0xAE..0xFF) bs.add(b)
    val cs = ArrayList(bs)
    var n = 0
    for (b in 0 until 256) {
      if (b !in bs) {
        bs.add(b)
        cs.add(256 + n)
        n++
      }
    }
    for (i in bs.indices) byteChar[bs[i]] = cs[i]
    for (b in 0 until 256) {
      singleByteId[b] =
        requireNotNull(vocab[String(Character.toChars(byteChar[b]))]) {
          "byte $b has no vocab entry"
        }
    }
  }

  fun tokenId(token: String): Int =
    added.firstOrNull { it.first == token }?.second
      ?: requireNotNull(vocab[token]) { "unknown token $token" }

  fun encode(text: String): IntArray {
    val out = MingIntList()
    var pos = 0
    var i = 0
    while (i < text.length) {
      val hit = added.firstOrNull { text.startsWith(it.first, i) }
      if (hit == null) {
        i++
        continue
      }
      if (i > pos) encodePlain(text.substring(pos, i), out)
      out.add(hit.second)
      i += hit.first.length
      pos = i
    }
    if (pos < text.length) encodePlain(text.substring(pos), out)
    return out.toArray()
  }

  private fun encodePlain(raw: String, out: MingIntList) {
    val text = Normalizer.normalize(raw, Normalizer.Form.NFC)
    val cps = text.codePoints().toArray()
    var p = 0
    while (p < cps.size) {
      val e = matchAt(cps, p)
      val piece = String(cps, p, e - p)
      out.addAll(bpe(piece))
      p = e
    }
  }

  private fun isCr(c: Int) = c == 0x0D || c == 0x0A

  private fun isOther(c: Int) = !cc.isRegexSpace(c) && !cc.isLetter(c) && !cc.isNumber(c)

  private fun ci(c: Int, lower: Char): Boolean =
    c == lower.code || c == lower.uppercaseChar().code || (lower == 's' && c == 0x017F)

  internal fun matchAt(cps: IntArray, p: Int): Int {
    val n = cps.size
    val c = cps[p]
    if (c == '\''.code && p + 1 < n) {
      val c1 = cps[p + 1]
      val c2 = if (p + 2 < n) cps[p + 2] else -1
      when {
        ci(c1, 's') || ci(c1, 't') || ci(c1, 'm') || ci(c1, 'd') -> return p + 2
        ci(c1, 'r') && ci(c2, 'e') -> return p + 3
        ci(c1, 'v') && ci(c2, 'e') -> return p + 3
        ci(c1, 'l') && ci(c2, 'l') -> return p + 3
      }
    }
    if (!isCr(c) && !cc.isLetter(c) && !cc.isNumber(c) && p + 1 < n && cc.isLetter(cps[p + 1])) {
      var e = p + 2
      while (e < n && cc.isLetter(cps[e])) e++
      return e
    }
    if (cc.isLetter(c)) {
      var e = p + 1
      while (e < n && cc.isLetter(cps[e])) e++
      return e
    }
    if (cc.isNumber(c)) return p + 1
    val otherStart =
      when {
        c == ' '.code && p + 1 < n && isOther(cps[p + 1]) -> p + 1
        isOther(c) -> p
        else -> -1
      }
    if (otherStart >= 0) {
      var e = otherStart + 1
      while (e < n && isOther(cps[e])) e++
      while (e < n && isCr(cps[e])) e++
      return e
    }
    var q = p
    while (q < n && cc.isRegexSpace(cps[q])) q++
    if (q == p) {
      // Defensive fallback so an unexpected non-class code point still makes progress.
      return p + 1
    }
    for (k in q - 1 downTo p) {
      if (isCr(cps[k])) return k + 1
    }
    if (q == n) return q
    if (q - p >= 2) return q - 1
    return q
  }

  private fun bpe(piece: String): IntArray {
    cache[piece]?.let { return it }
    val bytes = piece.toByteArray(Charsets.UTF_8)
    var ids = IntArray(bytes.size) { singleByteId[bytes[it].toInt() and 0xFF] }
    var len = ids.size
    while (len > 1) {
      var bestRank = Long.MAX_VALUE
      var bestIdx = -1
      var bestMerged = 0
      for (i in 0 until len - 1) {
        val v = merges[(ids[i].toLong() shl 32) or (ids[i + 1].toLong() and 0xffffffffL)] ?: continue
        val rank = v ushr 32
        if (rank < bestRank) {
          bestRank = rank
          bestIdx = i
          bestMerged = (v and 0xffffffffL).toInt()
        }
      }
      if (bestIdx < 0) break
      ids[bestIdx] = bestMerged
      System.arraycopy(ids, bestIdx + 2, ids, bestIdx + 1, len - bestIdx - 2)
      len--
    }
    ids = ids.copyOf(len)
    if (cache.size > 50_000) cache.clear()
    cache[piece] = ids
    return ids
  }
}

internal class MingIntList(capacity: Int = 64) {
  private var a = IntArray(capacity)
  var size = 0
    private set

  fun add(v: Int) {
    if (size == a.size) a = a.copyOf(a.size * 2)
    a[size++] = v
  }

  fun addAll(v: IntArray) {
    for (x in v) add(x)
  }

  operator fun get(i: Int) = a[i]

  fun toArray(): IntArray = a.copyOf(size)
}
