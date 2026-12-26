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

import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.SplittableRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** SentencePiece UNIGRAM protobuf + NFKC charsmap tokenizer for `litert-community/sopro-v2-turbo`. */
internal class SoproSpTokenizer(modelFile: File, private val maxLength: Int = 512) {
  private data class Piece(val id: Int, val text: String, val score: Float, val type: Int)

  private class Trie {
    val next = HashMap<Int, Trie>()
    var piece: Piece? = null
  }

  private val trie = Trie()
  private val byteIds = IntArray(256) { -1 }
  private val pieces: List<Piece>
  private val userSymbols: List<ByteArray>
  private val charsMap: IntArray
  private val normalizedBytes: ByteArray
  private val unknownScore: Float
  private val maxScore: Float
  private val bosId: Int
  private val eosId: Int
  private val unkId: Int
  private val dummyPrefix: Boolean
  private val removeSpaces: Boolean
  private val escapeSpaces: Boolean

  init {
    val proto = Proto(modelFile.readBytes())
    val trainer = Proto(proto.bytes(2))
    require(trainer.number(3, 1) == 1) { "Sopro tokenizer requires a SentencePiece UNIGRAM model." }
    bosId = trainer.number(41, 1)
    eosId = trainer.number(42, 2)
    unkId = trainer.number(40, 0)
    pieces =
      proto.allBytes(1).mapIndexed { id, bytes ->
        val p = Proto(bytes)
        Piece(id, String(p.bytes(1), Charsets.UTF_8), Float.fromBits(p.fixed32(2)), p.number(3, 1))
      }
    for (piece in pieces) {
      if (piece.type == 6 && piece.text.length >= 5) {
        byteIds[piece.text.substring(3, 5).toInt(16)] = piece.id
      }
      if (piece.type == 1 || piece.type == 4) {
        var node = trie
        for (b in piece.text.toByteArray(Charsets.UTF_8)) {
          node = node.next.getOrPut(b.toInt() and 255) { Trie() }
        }
        node.piece = piece
      }
    }
    require(byteIds.all { it >= 0 }) { "SentencePiece model missing byte fallback tokens." }
    unknownScore = pieces.filter { it.type == 1 }.minOf { it.score } - 10f
    maxScore = pieces.filter { it.type == 1 }.maxOf { it.score }
    userSymbols =
      pieces
        .filter { it.type == 4 }
        .map { it.text.toByteArray(Charsets.UTF_8) }
        .sortedByDescending { it.size }
    val normalizer = Proto(proto.bytes(3))
    dummyPrefix = normalizer.number(3, 1) != 0
    removeSpaces = normalizer.number(4, 1) != 0
    escapeSpaces = normalizer.number(5, 1) != 0
    val map = ByteBuffer.wrap(normalizer.bytes(2)).order(ByteOrder.LITTLE_ENDIAN)
    val trieBytes = map.int
    require(trieBytes >= 1024 && trieBytes % 1024 == 0 && trieBytes < map.remaining())
    charsMap = IntArray(trieBytes / 4) { map.int }
    normalizedBytes = ByteArray(map.remaining()).also { map.get(it) }
  }

  fun encode(text: String, lang: String? = null): IntArray {
    val tag = languageTag(lang)
    val prepared = normalizeText(if (tag.isEmpty()) text else "$tag $text")
    val normalized = normalizeSentencePiece(prepared)
    val size = normalized.size
    val best = FloatArray(size + 1) { Float.NEGATIVE_INFINITY }.also { it[0] = 0f }
    val back = IntArray(size + 1) { -1 }
    val ids = IntArray(size + 1)
    var start = 0
    while (start < size) {
      val width = utf8Width(normalized[start]).coerceAtMost(size - start)
      var node = trie
      var end = start
      var hasSingle = false
      while (end < size) {
        node = node.next[normalized[end].toInt() and 255] ?: break
        end++
        val piece = node.piece ?: continue
        val score = if (piece.type == 4) (end - start) * maxScore - .1f else piece.score
        val candidate = score + best[start]
        if (back[end] == -1 || candidate > best[end]) {
          best[end] = candidate
          back[end] = start
          ids[end] = piece.id
        }
        if (end - start == width) hasSingle = true
      }
      if (!hasSingle) {
        end = start + width
        val candidate = unknownScore + best[start]
        if (back[end] == -1 || candidate > best[end]) {
          best[end] = candidate
          back[end] = start
          ids[end] = unkId
        }
      }
      start += width
    }
    val spans = ArrayList<Triple<Int, Int, Int>>()
    var end = size
    while (end > 0) {
      val begin = back[end]
      check(begin >= 0)
      spans += Triple(begin, end, ids[end])
      end = begin
    }
    spans.reverse()
    val out = ArrayList<Int>()
    out += bosId
    for ((begin, limit, id) in spans) {
      if (id == unkId) {
        for (i in begin until limit) out += byteIds[normalized[i].toInt() and 255]
      } else {
        out += id
      }
    }
    out += eosId
    return out.take(maxLength).toIntArray()
  }

  private fun normalizeSentencePiece(text: String): ByteArray {
    val input = text.toByteArray(Charsets.UTF_8)
    val decoded = ByteArrayOutputStream()
    var start = 0
    var previousSpace = removeSpaces
    while (start < input.size) {
      val (replacement, consumed) = normalizePrefix(input, start)
      var offset = 0
      if (previousSpace) {
        while (offset < replacement.size && replacement[offset] == 32.toByte()) offset++
      }
      if (offset < replacement.size) {
        decoded.write(replacement, offset, replacement.size - offset)
        previousSpace = removeSpaces && replacement.last() == 32.toByte()
      }
      start += consumed
    }
    var normalized = decoded.toByteArray()
    if (removeSpaces) {
      var end = normalized.size
      while (end > 0 && normalized[end - 1] == 32.toByte()) end--
      normalized = normalized.copyOf(end)
    }
    if (normalized.isEmpty()) return normalized
    val out = ByteArrayOutputStream()
    val space = if (escapeSpaces) "▁".toByteArray(Charsets.UTF_8) else byteArrayOf(32)
    if (dummyPrefix) out.write(space)
    for (byte in normalized) {
      if (byte == 32.toByte()) out.write(space) else out.write(byte.toInt())
    }
    return out.toByteArray()
  }

  private fun normalizePrefix(input: ByteArray, start: Int): Pair<ByteArray, Int> {
    for (symbol in userSymbols) {
      if (
        start + symbol.size <= input.size &&
          symbol.indices.all { input[start + it] == symbol[it] }
      ) {
        return symbol to symbol.size
      }
    }
    fun offset(unit: Int) = (unit ushr 10) shl ((unit and 512) ushr 6)
    var node = offset(charsMap[0])
    var longest = 0
    var value = 0
    for (i in start until input.size) {
      node = node xor (input[i].toInt() and 255)
      if (node !in charsMap.indices) break
      val unit = charsMap[node]
      if ((unit and -2147483393) != (input[i].toInt() and 255)) break
      node = node xor offset(unit)
      if ((unit and 256) != 0) {
        longest = i - start + 1
        value = charsMap[node] and Int.MAX_VALUE
      }
    }
    if (longest > 0) {
      var end = value
      while (end < normalizedBytes.size && normalizedBytes[end] != 0.toByte()) end++
      return normalizedBytes.copyOfRange(value, end) to longest
    }
    val width = utf8Width(input[start]).coerceAtMost(input.size - start)
    return input.copyOfRange(start, start + width) to width
  }

  private class Proto(bytes: ByteArray) {
    private val fields = HashMap<Int, MutableList<Pair<Int, ByteArray>>>()

    init {
      var pos = 0
      fun varint(): Int {
        var result = 0
        var shift = 0
        while (true) {
          val b = bytes[pos++].toInt() and 255
          if (shift < 32) result = result or ((b and 127) shl shift)
          if (b < 128) return result
          shift += 7
          require(shift < 70)
        }
      }
      while (pos < bytes.size) {
        val tag = varint()
        val wire = tag and 7
        val data =
          when (wire) {
            0 -> ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(varint()).array()
            1 -> bytes.copyOfRange(pos, pos + 8).also { pos += 8 }
            2 -> {
              val length = varint()
              bytes.copyOfRange(pos, pos + length).also { pos += length }
            }
            5 -> bytes.copyOfRange(pos, pos + 4).also { pos += 4 }
            else -> error("Unsupported protobuf wire type $wire")
          }
        fields.getOrPut(tag ushr 3) { ArrayList() } += wire to data
      }
    }

    fun bytes(id: Int) = fields[id]?.first()?.second ?: byteArrayOf()

    fun allBytes(id: Int) = fields[id]?.map { it.second } ?: emptyList()

    fun number(id: Int, default: Int): Int =
      fields[id]?.first()?.second?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).int }
        ?: default

    fun fixed32(id: Int) = number(id, 0)
  }

  companion object {
    val SUPPORTED_BCP47_LANGUAGES: List<String> = listOf("en-US", "pt-PT", "fr-FR", "de-DE")
    private val SUPPORTED_CODES = setOf("en", "pt", "fr", "de")

    private fun utf8Width(byte: Byte): Int {
      val b = byte.toInt() and 255
      return when {
        b < 128 -> 1
        b < 224 -> 2
        b < 240 -> 3
        else -> 4
      }
    }

    fun languageTag(lang: String?): String {
      if (lang.isNullOrBlank()) return "<|lang_en|>"
      val primary = strip(lang).replace('_', '-').lowercase(Locale.ROOT).substringBefore('-')
      val resolved = if (primary in SUPPORTED_CODES) primary else "en"
      return "<|lang_${resolved}|>"
    }

    private fun whitespace(c: Char): Boolean =
      Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085'

    private fun strip(s: String) = s.trim { whitespace(it) }

    private fun joinWhitespace(s: String): String {
      val out = StringBuilder()
      var pending = false
      for (c in s) {
        if (whitespace(c)) {
          pending = out.isNotEmpty()
        } else {
          if (pending) out.append(' ')
          out.append(c)
          pending = false
        }
      }
      return out.toString()
    }

    fun normalizeText(input: String): String {
      var text = strip(input)
      if (text.isEmpty()) return "You need to add some text for me to talk."
      var end = 0
      while (text.startsWith("<|", end)) {
        val close = text.indexOf("|>", end + 2)
        if (close <= end + 2 || text.substring(end + 2, close).any { it == '|' || whitespace(it) }) {
          break
        }
        end = close + 2
        while (end < text.length && whitespace(text[end])) end++
      }
      if (end > 0 && '\n' !in text.substring(end)) {
        val prefix = strip(joinWhitespace(text.substring(0, end)))
        val body = strip(text.substring(end))
        return if (body.isEmpty()) prefix else "$prefix ${normalizeText(body)}"
      }
      val first = text.codePointAt(0)
      if (Character.isLowerCase(first)) {
        val width = Character.charCount(first)
        text = text.substring(0, width).uppercase(Locale.ROOT) + text.substring(width)
      }
      text = joinWhitespace(text).replace("…", "...")
      for (punct in listOf(",", ".", "!", "?", ";", ":")) text = text.replace(" $punct", punct)
      text = text.replace('“', '"').replace('”', '"').replace('‘', '\'').replace('’', '\'')
      text = strip(joinWhitespace(text))
      if (text.last() !in ".!?-,;:") text += "."
      return text
    }
  }
}

internal class SoproFft(val size: Int) {
  data class Spectrum(val real: FloatArray, val imag: FloatArray)

  private val twiddleReal = FloatArray(size) { cos(-2.0 * PI * it / size).toFloat() }
  private val twiddleImag = FloatArray(size) { sin(-2.0 * PI * it / size).toFloat() }

  init {
    require(size == 1024 || size == 400) { "Supported FFT lengths are 1024 and 400" }
  }

  fun realForward(input: FloatArray): Spectrum {
    require(input.size == size)
    val real = input.copyOf()
    val imag = FloatArray(size)
    if (size == 1024) radix2(real, imag)
    else {
      val out = mixed(real, imag, 0, 1, size)
      out.real.copyInto(real)
      out.imag.copyInto(imag)
    }
    return Spectrum(real.copyOf(size / 2 + 1), imag.copyOf(size / 2 + 1))
  }

  fun inverseReal(real: FloatArray, imag: FloatArray): FloatArray {
    require(real.size == size / 2 + 1 && imag.size == real.size)
    val r = FloatArray(size)
    val i = FloatArray(size)
    for (k in real.indices) {
      r[k] = real[k]
      i[k] = -imag[k]
    }
    for (k in 1 until size / 2) {
      r[size - k] = real[k]
      i[size - k] = imag[k]
    }
    i[0] = 0f
    i[size / 2] = 0f
    if (size == 1024) radix2(r, i)
    else {
      val out = mixed(r, i, 0, 1, size)
      out.real.copyInto(r)
      out.imag.copyInto(i)
    }
    return FloatArray(size) { r[it] / size.toFloat() }
  }

  private fun radix2(real: FloatArray, imag: FloatArray) {
    var reversed = 0
    for (n in 1 until size) {
      var bit = size shr 1
      while ((reversed and bit) != 0) {
        reversed = reversed xor bit
        bit = bit shr 1
      }
      reversed = reversed xor bit
      if (n < reversed) {
        val r = real[n]
        real[n] = real[reversed]
        real[reversed] = r
        val i = imag[n]
        imag[n] = imag[reversed]
        imag[reversed] = i
      }
    }
    var width = 2
    while (width <= size) {
      val half = width / 2
      val stride = size / width
      for (start in 0 until size step width) {
        for (j in 0 until half) {
          val a = start + j
          val b = a + half
          val t = j * stride
          val rr = real[b] * twiddleReal[t] - imag[b] * twiddleImag[t]
          val ii = real[b] * twiddleImag[t] + imag[b] * twiddleReal[t]
          val ar = real[a]
          val ai = imag[a]
          real[a] = ar + rr
          imag[a] = ai + ii
          real[b] = ar - rr
          imag[b] = ai - ii
        }
      }
      width *= 2
    }
  }

  private fun mixed(
    real: FloatArray,
    imag: FloatArray,
    offset: Int,
    stride: Int,
    n: Int,
  ): Spectrum {
    if (n == 1) return Spectrum(floatArrayOf(real[offset]), floatArrayOf(imag[offset]))
    val radix = if (n % 2 == 0) 2 else 5
    val subSize = n / radix
    val parts = Array(radix) { mixed(real, imag, offset + it * stride, stride * radix, subSize) }
    val r = FloatArray(n)
    val i = FloatArray(n)
    for (k in 0 until n) {
      val q = k % subSize
      var re = parts[0].real[q]
      var im = parts[0].imag[q]
      for (j in 1 until radix) {
        val t = ((j * k) % n) * (size / n)
        re += parts[j].real[q] * twiddleReal[t] - parts[j].imag[q] * twiddleImag[t]
        im += parts[j].real[q] * twiddleImag[t] + parts[j].imag[q] * twiddleReal[t]
      }
      r[k] = re
      i[k] = im
    }
    return Spectrum(r, i)
  }
}

internal object SoproPostProcess {
  fun outputGain(referenceLevelDb: Double = -19.8): Double =
    10.0.pow((-23.0 - referenceLevelDb) / 20.0)

  fun pairwiseSum(x: FloatArray, start: Int = 0, size: Int = x.size): Float {
    if (size < 8) {
      var sum = -0.0f
      for (i in 0 until size) sum += x[start + i]
      return sum
    }
    if (size <= 128) {
      val r = FloatArray(8) { x[start + it] }
      var i = 8
      while (i < size - size % 8) {
        for (j in 0..7) r[j] += x[start + i + j]
        i += 8
      }
      var sum = ((r[0] + r[1]) + (r[2] + r[3])) + ((r[4] + r[5]) + (r[6] + r[7]))
      while (i < size) {
        sum += x[start + i]
        i++
      }
      return sum
    }
    var half = size / 2
    half -= half % 8
    return pairwiseSum(x, start, half) + pairwiseSum(x, start + half, size - half)
  }

  fun softLimit(wav: FloatArray, knee: Double = .9): FloatArray {
    val k = knee.toFloat()
    val remaining = (1 - knee).toFloat()
    return FloatArray(wav.size) { i ->
      val value = wav[i]
      val magnitude = abs(value)
      if (magnitude > k) {
        val over = k + remaining * tanh((magnitude - k) / remaining)
        if (value < 0f) -over else over
      } else {
        value
      }
    }
  }
}

internal class SoproHostDsp(val c: Map<String, FloatArray>, val resampleWidth: Int) {
  data class NormalizedReference(val wav: FloatArray, val levelDb: Double)

  private val fft1024 = SoproFft(1024)
  private val fft400 = SoproFft(400)

  companion object {
    fun fromFlatDir(directory: File): SoproHostDsp {
      val descriptor =
        JsonParser.parseString(File(directory, "host_assets.json").readText(Charsets.UTF_8))
          .asJsonObject
      val tensors = descriptor.getAsJsonArray("tensors")
      val constants = mutableMapOf<String, FloatArray>()
      val files = mutableMapOf<String, ByteArray>()
      var width = -1
      for (elem in tensors) {
        val tensor = elem.asJsonObject
        val rawFile = tensor.get("file").asString
        if (rawFile != "dsp_constants_fp32.bin") continue
        val all = files.getOrPut(rawFile) { File(directory, rawFile).readBytes() }
        val offset = tensor.get("offset_bytes").asInt
        val bytes = all.copyOfRange(offset, offset + tensor.get("size_bytes").asInt)
        val digest =
          MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val name = tensor.get("name").asString
        require(digest == tensor.get("sha256").asString) { "Invalid DSP tensor SHA-256: $name" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (name == "resample_24_16_width") {
          width = buffer.int
        } else {
          constants[name] = FloatArray(bytes.size / 4) { buffer.float }
        }
      }
      require(width >= 0) { "Missing resample_24_16_width in host_assets.json" }
      return SoproHostDsp(constants, width)
    }
  }

  fun normalizeReference(wav: FloatArray, sampleRate: Int = 24000): NormalizedReference {
    require(wav.isNotEmpty())
    val win = (sampleRate * .025).toInt()
    val hop = (sampleRate * .010).toInt()
    val levelDb: Double =
      if (wav.size < win) {
        val squares = FloatArray(wav.size) { wav[it] * wav[it] }
        val rms = sqrt(SoproPostProcess.pairwiseSum(squares) / wav.size.toFloat())
        20.0 * log10(maxOf(rms.toDouble(), 1e-6))
      } else {
        val rms =
          FloatArray((wav.size - win) / hop + 1) { frame ->
            val squares = FloatArray(win) { wav[frame * hop + it] * wav[frame * hop + it] }
            maxOf(sqrt(SoproPostProcess.pairwiseSum(squares) / win.toFloat()), 1e-6f)
          }
        val sorted = rms.sortedArray()
        val position = (sorted.size - 1).toFloat() * .2f
        val lo = position.toInt()
        val fraction = position - lo.toFloat()
        val a = sorted[lo]
        val b = sorted[minOf(lo + 1, sorted.lastIndex)]
        val quantile = if (fraction < .5f) a + (b - a) * fraction else b - (b - a) * (1f - fraction)
        val threshold = quantile * 1.5f
        val active = rms.filter { it > threshold }.sorted()
        val median =
          if (active.isEmpty()) sorted[(sorted.size - 1) / 2] else active[(active.size - 1) / 2]
        (20f * log10(median)).toDouble()
      }
    var gainDb = (-19.8 - levelDb).coerceIn(0.0, 30.0)
    var peak = 0f
    for (v in wav) peak = maxOf(peak, abs(v))
    if (peak > 0f) gainDb = minOf(gainDb, maxOf(0.0, 20.0 * log10(.95 / peak)))
    val gain = 10.0.pow(gainDb / 20.0).toFloat()
    return NormalizedReference(FloatArray(wav.size) { wav[it] * gain }, levelDb + gainDb)
  }

  fun fixedReference(wav: FloatArray): NormalizedReference {
    val normalized = normalizeReference(wav)
    return normalized.copy(wav = normalized.wav.copyOf(240_000))
  }

  fun resample24to16(wav: FloatArray): FloatArray {
    val kernel = c.getValue("resample_24_16_kernel")
    val kernelWidth = kernel.size / 2
    val out = FloatArray((2 * wav.size + 2) / 3)
    for (j in out.indices) {
      val inputStart = (j / 2) * 3 - resampleWidth
      val kernelStart = (j % 2) * kernelWidth
      var sum = 0f
      for (k in 0 until kernelWidth) {
        val p = inputStart + k
        if (p >= 0 && p < wav.size) sum += wav[p] * kernel[kernelStart + k]
      }
      out[j] = sum
    }
    return out
  }

  fun speakerMel(wav16: FloatArray): FloatArray = mel(wav16, "speaker")

  fun semanticMel(wav16: FloatArray): FloatArray = mel(wav16, "semantic")

  fun acousticMelNormalized(wav24: FloatArray): FloatArray {
    val mel = mel(wav24, "acoustic")
    val frames = mel.size / 100
    val mean = c.getValue("mel_mean")
    val std = c.getValue("mel_std")
    for (channel in 0 until 100) {
      for (t in 0 until frames) {
        val p = channel * frames + t
        mel[p] = (mel[p] - mean[channel]) / std[channel]
      }
    }
    return mel
  }

  private fun mel(wav: FloatArray, kind: String): FloatArray {
    val semantic = kind == "semantic"
    val speaker = kind == "speaker"
    val nfft = if (semantic) 400 else 1024
    val hop = if (kind == "acoustic") 256 else 160
    val channels = if (kind == "acoustic") 100 else 80
    val bins = nfft / 2 + 1
    val originalFrames = (wav.size + hop - 1) / hop
    val paddedLength = wav.size + if (semantic) nfft else 0
    val frameCount =
      minOf(paddedLength / hop + 1, if (semantic) originalFrames + 2 else Int.MAX_VALUE)
    val shortWindow = c.getValue(kind + "_window")
    val window = FloatArray(nfft)
    shortWindow.copyInto(window, (nfft - shortWindow.size) / 2)
    val bank = c.getValue(kind + "_melbank")
    val output = FloatArray(channels * frameCount)
    val block = FloatArray(nfft)
    val fft = if (nfft == 400) fft400 else fft1024
    fun sample(index: Int): Float {
      var p = index
      while (p < 0 || p >= paddedLength) {
        p = if (p < 0) -p else 2 * paddedLength - 2 - p
      }
      return if (p < wav.size) wav[p] else 0f
    }
    for (t in 0 until frameCount) {
      for (j in 0 until nfft) block[j] = sample(t * hop + j - nfft / 2) * window[j]
      val spec = fft.realForward(block)
      val power =
        FloatArray(bins) { k ->
          val magnitude = sqrt(spec.real[k] * spec.real[k] + spec.imag[k] * spec.imag[k])
          if (kind == "acoustic") magnitude else magnitude * magnitude
        }
      for (channel in 0 until channels) {
        var value = 0f
        for (k in 0 until bins) value += power[k] * bank[k * channels + channel]
        val floor = if (speaker) 1e-5f else if (semantic) 1e-10f else 1e-7f
        output[channel * frameCount + t] =
          if (semantic) log10(maxOf(value, floor)) else ln(maxOf(value, floor))
      }
    }
    if (speaker) {
      for (t in 0 until frameCount) {
        var mean = 0f
        for (channel in 0 until channels) mean += output[channel * frameCount + t]
        mean /= channels.toFloat()
        var variance = 0f
        for (channel in 0 until channels) {
          val p = channel * frameCount + t
          val delta = output[p] - mean
          output[p] = delta
          variance += delta * delta
        }
        val scale = sqrt(variance / channels.toFloat() + 1e-5f)
        for (channel in 0 until channels) output[channel * frameCount + t] /= scale
      }
    } else if (semantic) {
      val floor = output.maxOrNull()!! - 8f
      for (i in output.indices) output[i] = (maxOf(output[i], floor) + 4f) / 4f
    }
    return output
  }
}

internal object SoproSemanticTokens {
  const val FRAME_COUNT = 235
  const val LOGITS_PER_FRAME = 27
  private val levels = intArrayOf(7, 5, 5, 5, 5)
  private val bases = intArrayOf(1, 7, 35, 175, 875)

  fun decode(logits: FloatArray): IntArray {
    require(logits.size == FRAME_COUNT * LOGITS_PER_FRAME)
    return IntArray(FRAME_COUNT) { frame ->
      var start = frame * LOGITS_PER_FRAME
      var token = 0
      for (digit in levels.indices) {
        var best = 0
        for (index in 1 until levels[digit]) {
          if (logits[start + index] > logits[start + best]) best = index
        }
        token += best * bases[digit]
        start += levels[digit]
      }
      token
    }
  }
}

internal object SoproSampler {
  const val BOS = 4375
  const val EOS = 4376
  const val MAX_STEPS = 704

  private fun sum(a: FloatArray, start: Int = 0, length: Int = a.size): Float {
    if (length < 8) {
      var value = -0.0f
      for (i in start until start + length) value += a[i]
      return value
    }
    if (length <= 128) {
      val partial = FloatArray(8) { a[start + it] }
      var i = 8
      while (i < length - length % 8) {
        for (j in 0..7) partial[j] += a[start + i + j]
        i += 8
      }
      var value =
        ((partial[0] + partial[1]) + (partial[2] + partial[3])) +
          ((partial[4] + partial[5]) + (partial[6] + partial[7]))
      while (i < length) value += a[start + i++]
      return value
    }
    var half = length / 2
    half -= half % 8
    return sum(a, start, half) + sum(a, start + half, length - half)
  }

  fun probabilities(
    logits: FloatArray,
    allowEos: Boolean = false,
    temperature: Float = .8f,
    topP: Float = .9f,
    topK: Int = 25,
  ): FloatArray {
    val x = logits.copyOf()
    x[BOS] = -1e9f
    if (!allowEos) x[EOS] = -1e9f
    if (temperature <= 0f) {
      val index = x.indices.maxBy { x[it] }
      return FloatArray(x.size).also { it[index] = 1f }
    }
    for (i in x.indices) x[i] /= maxOf(1e-5f, temperature)
    val maximum = x.max()
    val p = FloatArray(x.size) { exp((x[it] - maximum).toDouble()).toFloat() }
    var total = sum(p)
    for (i in p.indices) p[i] /= total
    if (topK in 1 until p.size) {
      val sorted = p.copyOf().also { it.sort() }
      val kth = sorted[p.size - topK]
      for (i in p.indices) if (p[i] < kth) p[i] = 0f
      total = maxOf(sum(p), 1e-8f)
      for (i in p.indices) p[i] /= total
    }
    if (topP < 1f) {
      val order = p.indices.sortedWith(compareByDescending<Int> { p[it] }.thenBy { it })
      var cumulative = 0f
      var remove = false
      val threshold = topP.coerceIn(0f, 1f)
      for (index in order) {
        val previousRemove = remove
        cumulative += p[index]
        remove = cumulative > threshold
        if (previousRemove) p[index] = 0f
      }
      total = maxOf(sum(p), 1e-8f)
      for (i in p.indices) p[i] /= total
    }
    return p
  }

  fun inverseCdf(probabilities: FloatArray, uniform: Double): Int {
    val cdf = DoubleArray(probabilities.size)
    var total = 0.0
    for (i in probabilities.indices) {
      total += probabilities[i].toDouble()
      cdf[i] = total
    }
    for (i in cdf.indices) cdf[i] /= total
    var low = 0
    var high = cdf.size
    while (low < high) {
      val middle = (low + high) ushr 1
      if (uniform < cdf[middle]) high = middle else low = middle + 1
    }
    return minOf(low, cdf.lastIndex)
  }

  fun generate(
    initialLogits: FloatArray,
    advance: (Int) -> FloatArray,
    random: SplittableRandom,
    maxSteps: Int = MAX_STEPS,
    minSteps: Int = 10,
  ): IntArray {
    var logits = initialLogits
    val tokens = ArrayList<Int>()
    for (step in 0 until maxSteps) {
      val allowEos = step + 1 >= maxOf(1, minSteps)
      val picked = inverseCdf(probabilities(logits, allowEos), random.nextDouble())
      if (allowEos && picked == EOS) return tokens.toIntArray()
      val token = picked.coerceIn(0, 4374)
      tokens += token
      if (step + 1 < maxSteps) logits = advance(token)
    }
    return tokens.toIntArray()
  }
}

internal class SoproStreamingIstft(private val window: FloatArray) {
  private val fft = SoproFft(1024)
  private var processedFrames = 0
  private var emittedSamples = 0
  private var tailStart = 0
  private var ola = FloatArray(0)
  private var env = FloatArray(0)

  fun reset() {
    processedFrames = 0
    emittedSamples = 0
    tailStart = 0
    ola = FloatArray(0)
    env = FloatArray(0)
  }

  fun process(features: FloatArray, flush: Boolean = false): FloatArray {
    val frames = features.size / 1026
    val chunk = if (frames == 0) FloatArray(0) else FloatArray((frames - 1) * 256 + 1024)
    val chunkEnv = FloatArray(chunk.size)
    if (frames > 0) {
      val real = FloatArray(513)
      val imag = FloatArray(513)
      val clamp = ln(100.0).toFloat()
      for (frame in 0 until frames) {
        val base = frame * 1026
        for (bin in 0..512) {
          val magnitude = exp(minOf(features[base + bin], clamp))
          val phase = features[base + 513 + bin]
          real[bin] = magnitude * cos(phase)
          imag[bin] = magnitude * sin(phase)
        }
        val samples = fft.inverseReal(real, imag)
        val start = frame * 256
        for (j in samples.indices) {
          chunk[start + j] += samples[j] * window[j]
          chunkEnv[start + j] += window[j] * window[j]
        }
      }
    }
    val offset = processedFrames * 256 - tailStart
    val required = offset + chunk.size
    val length = max(ola.size, required)
    val nextOla = ola.copyOf(length)
    val nextEnv = env.copyOf(length)
    for (j in chunk.indices) {
      nextOla[offset + j] += chunk[j]
      nextEnv[offset + j] += chunkEnv[j]
    }
    processedFrames += frames
    var target = max(0, processedFrames * 256 - 512)
    if (flush && processedFrames > 0) target = max(target, (processedFrames - 1) * 256)
    val count = max(0, target - emittedSamples)
    val start = emittedSamples + 512 - tailStart
    val out = FloatArray(count) { nextOla[start + it] / max(nextEnv[start + it], 1e-8f) }
    emittedSamples = target
    val trim = emittedSamples + 512 - tailStart
    ola = nextOla.copyOfRange(trim, nextOla.size)
    env = nextEnv.copyOfRange(trim, nextEnv.size)
    tailStart += trim
    if (flush) reset()
    return out
  }
}
