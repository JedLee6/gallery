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

package com.google.ai.edge.gallery.services.tts.magpie

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CancellationException
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * NVIDIA Magpie-TTS Multilingual 357M ONNX runtime (`text_encoder_int8.onnx` +
 * `decoder_step_int8.onnx` + `local_step_int8.onnx` + `codec_decoder.onnx`), outputting 22,050 Hz
 * mono float samples.
 */
internal class MagpieCoreEngine(private val dir: File) : Closeable {
  private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
  private val textEncoder: OrtSession
  private val decoder: OrtSession
  private val localStep: OrtSession
  private val codec: OrtSession

  private val audioEmbChannel: FileChannel
  private val audioEmb: MappedByteBuffer
  private val speakerCtx: FloatArray

  val frontend: MagpieTextFrontend = MagpieTextFrontend.load(dir)

  private val decLayers: Int
  private val decHeads: Int
  private val decHeadDim: Int
  private val ltLayers: Int
  private val ltHeads: Int
  private val ltHeadDim: Int

  private class UncondPrefill(
    val k: FloatArray,
    val v: FloatArray,
    val logits: FloatArray,
    val decOut: FloatArray,
  )

  private var uncondPrefillCache: UncondPrefill? = null

  init {
    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    fun buildSession(fileName: String, capThreads: Int? = null): OrtSession {
      val opts =
        OrtSession.SessionOptions().apply {
          setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
          setIntraOpNumThreads(capThreads ?: threads)
          // Disable thread-pool busy spinning when four sessions coexist in one process.
          addConfigEntry("session.intra_op.allow_spinning", "0")
        }
      return try {
        env.createSession(File(dir, fileName).absolutePath, opts)
      } finally {
        runCatching { opts.close() }
      }
    }

    var te: OrtSession? = null
    var dec: OrtSession? = null
    var lt: OrtSession? = null
    var cd: OrtSession? = null
    try {
      te = buildSession(TEXT_ENCODER)
      dec = buildSession(DECODER_STEP)
      lt = buildSession(LOCAL_STEP, 4)
      cd = buildSession(CODEC_DECODER)
      textEncoder = te
      decoder = dec
      localStep = lt
      codec = cd

      val embFile = RandomAccessFile(File(dir, "audio_embeddings.bin"), "r")
      audioEmbChannel = embFile.channel
      val expectedEmbBytes = FS.toLong() * NCB * NTOK * D * 4L
      require(audioEmbChannel.size() == expectedEmbBytes) {
        "audio_embeddings.bin size ${audioEmbChannel.size()} != expected $expectedEmbBytes"
      }
      audioEmb =
        audioEmbChannel.map(FileChannel.MapMode.READ_ONLY, 0, expectedEmbBytes).also {
          it.order(ByteOrder.LITTLE_ENDIAN)
        }

      val spkBytes = File(dir, "speaker_context.bin").readBytes()
      val expectedSpkBytes = SPEAKERS.size * N_CTX * D * 4
      require(spkBytes.size == expectedSpkBytes) {
        "speaker_context.bin size ${spkBytes.size} != expected $expectedSpkBytes"
      }
      val bb = java.nio.ByteBuffer.wrap(spkBytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
      speakerCtx = FloatArray(expectedSpkBytes / 4)
      bb.get(speakerCtx)

      val dDims = kvDims(decoder)
      decLayers = dDims.first
      decHeads = dDims.second
      decHeadDim = dDims.third

      val lDims = kvDims(localStep)
      ltLayers = lDims.first
      ltHeads = lDims.second
      ltHeadDim = lDims.third
    } catch (t: Throwable) {
      runCatching { te?.close() }
      runCatching { dec?.close() }
      runCatching { lt?.close() }
      runCatching { cd?.close() }
      throw t
    }
  }

  private fun kvDims(session: OrtSession): Triple<Int, Int, Int> {
    val info = session.inputInfo["past_k"]?.info as? TensorInfo
      ?: error("Magpie graph missing past_k tensor info")
    val shape = info.shape
    require(shape.size == 5 && shape[0] > 0 && shape[2] > 0 && shape[4] > 0) {
      "Unexpected past_k shape: ${shape.contentToString()}"
    }
    return Triple(shape[0].toInt(), shape[2].toInt(), shape[4].toInt())
  }

  private fun addEmbeddingRow(flatCb: Int, tok: Long, dst: FloatArray, dstOff: Int, scale: Float = 1f) {
    val t = tok.coerceIn(0L, (NTOK - 1).toLong()).toInt()
    val baseIdx = (flatCb * NTOK + t) * D
    for (i in 0 until D) {
      dst[dstOff + i] += audioEmb.getFloat((baseIdx + i) * 4) * scale
    }
  }

  private fun frameEmbedding(frame: Array<LongArray>): FloatArray {
    val acc = FloatArray(D)
    val scale = 1f / (NCB * FS).toFloat()
    for (c in 0 until NCB) {
      for (i in 0 until FS) {
        addEmbeddingRow(c + i * NCB, frame[c][i], acc, 0, scale)
      }
    }
    return acc
  }

  private fun prefillRows(speakerIndex: Int?): FloatArray {
    val x = FloatArray((N_CTX + 1) * D)
    if (speakerIndex != null) {
      val spkOff = speakerIndex * N_CTX * D
      System.arraycopy(speakerCtx, spkOff, x, 0, N_CTX * D)
    }
    val bosFrame = Array(NCB) { LongArray(FS) { AUDIO_BOS } }
    val bosEmb = frameEmbedding(bosFrame)
    System.arraycopy(bosEmb, 0, x, N_CTX * D, D)
    return x
  }

  private fun ensureUncondPrefill(): UncondPrefill {
    uncondPrefillCache?.let { return it }
    OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(0L)), longArrayOf(1L, 1L)).use { textT ->
      textEncoder.run(mapOf("text" to textT)).use { teOut ->
        val ckAll = (teOut["cross_k"].get() as OnnxTensor).floatBuffer.toFloatArray()
        val cvAll = (teOut["cross_v"].get() as OnnxTensor).floatBuffer.toFloatArray()
        val xd = ckAll.size / (decLayers * 2)
        val uncondCk = FloatArray(decLayers * xd)
        val uncondCv = FloatArray(decLayers * xd)
        for (l in 0 until decLayers) {
          System.arraycopy(ckAll, (l * 2 + 1) * xd, uncondCk, l * xd, xd)
          System.arraycopy(cvAll, (l * 2 + 1) * xd, uncondCv, l * xd, xd)
        }
        val ckShape = longArrayOf(decLayers.toLong(), 1L, 1L, xd.toLong())
        val kvShape = longArrayOf(decLayers.toLong(), 1L, decHeads.toLong(), 0L, decHeadDim.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(uncondCk), ckShape).use { ckT ->
          OnnxTensor.createTensor(env, FloatBuffer.wrap(uncondCv), ckShape).use { cvT ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(0)), kvShape).use { pkT ->
              OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(0)), kvShape).use { pvT ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(1f)), longArrayOf(1L, 1L)).use { maskT ->
                  OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(1f)), longArrayOf(1L, 1L)).use { priorT ->
                    val x = prefillRows(null)
                    OnnxTensor.createTensor(
                      env,
                      FloatBuffer.wrap(x),
                      longArrayOf(1L, (N_CTX + 1).toLong(), D.toLong()),
                    ).use { xT ->
                      decoder.run(
                        mapOf(
                          "x" to xT,
                          "past_k" to pkT,
                          "past_v" to pvT,
                          "cross_k" to ckT,
                          "cross_v" to cvT,
                          "cond_mask" to maskT,
                          "prior" to priorT,
                        )
                      ).use { out ->
                        return UncondPrefill(
                          k = (out["new_k"].get() as OnnxTensor).floatBuffer.toFloatArray(),
                          v = (out["new_v"].get() as OnnxTensor).floatBuffer.toFloatArray(),
                          logits = (out["logits"].get() as OnnxTensor).floatBuffer.toFloatArray(),
                          decOut = (out["dec_out"].get() as OnnxTensor).floatBuffer.toFloatArray(),
                        ).also { uncondPrefillCache = it }
                      }
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  fun synthesize(
    text: String,
    voiceId: String?,
    languageCode: String?,
    cancelled: () -> Boolean,
  ): FloatArray {
    val spkIdx = speakerIndex(voiceId)
    val phrases = splitLongPhrase(text, MAX_WORDS_PER_PHRASE)
    if (phrases.isEmpty()) return FloatArray(0)
    val chunks = ArrayList<FloatArray>(phrases.size)
    var totalLen = 0
    for (phrase in phrases) {
      if (cancelled()) throw CancellationException("Magpie TTS cancelled")
      val ids = frontend.encode(phrase, languageCode)
      if (ids.size <= 1) continue
      val codes = generateCodes(ids, spkIdx, seedFor(ids, spkIdx), cancelled)
      if (codes.isEmpty()) continue
      val pcm = decodeAudio(codes)
      chunks.add(pcm)
      totalLen += pcm.size
    }
    if (totalLen == 0) return FloatArray(0)
    val out = FloatArray(totalLen)
    var off = 0
    for (c in chunks) {
      c.copyInto(out, off)
      off += c.size
    }
    return out
  }

  private fun generateCodes(
    ids: LongArray,
    speakerIndex: Int,
    seed: Long,
    cancelled: () -> Boolean,
  ): List<LongArray> {
    val tt = ids.size
    val uncond = ensureUncondPrefill()
    OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1L, tt.toLong())).use { textT ->
      textEncoder.run(mapOf("text" to textT)).use { teOut ->
        val crossKAll = (teOut["cross_k"].get() as OnnxTensor).floatBuffer.toFloatArray()
        val crossVAll = (teOut["cross_v"].get() as OnnxTensor).floatBuffer.toFloatArray()
        val xd = crossKAll.size / (decLayers * 2 * tt)
        val crossShape2 = longArrayOf(decLayers.toLong(), 2L, tt.toLong(), xd.toLong())
        val crossShape1 = longArrayOf(decLayers.toLong(), 1L, tt.toLong(), xd.toLong())
        val perLayerHalf = tt * xd
        val condCkArr = FloatArray(decLayers * perLayerHalf)
        val condCvArr = FloatArray(decLayers * perLayerHalf)
        for (l in 0 until decLayers) {
          System.arraycopy(crossKAll, l * 2 * perLayerHalf, condCkArr, l * perLayerHalf, perLayerHalf)
          System.arraycopy(crossVAll, l * 2 * perLayerHalf, condCvArr, l * perLayerHalf, perLayerHalf)
        }

        val mask2 = FloatArray(2 * tt)
        mask2.fill(1f, 0, tt)
        mask2[tt] = 1f
        val mask1 = FloatArray(tt) { 1f }

        val emptyDecShape = longArrayOf(decLayers.toLong(), 1L, decHeads.toLong(), 0L, decHeadDim.toLong())
        var preK: FloatArray
        var preV: FloatArray
        var preLogits: FloatArray
        var preDecOut: FloatArray
        var align: FloatArray

        OnnxTensor.createTensor(env, FloatBuffer.wrap(condCkArr), crossShape1).use { ck1 ->
          OnnxTensor.createTensor(env, FloatBuffer.wrap(condCvArr), crossShape1).use { cv1 ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(mask1), longArrayOf(1L, tt.toLong())).use { m1 ->
              OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(tt) { 1f }), longArrayOf(1L, tt.toLong())).use { p1 ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(0)), emptyDecShape).use { pk0 ->
                  OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(0)), emptyDecShape).use { pv0 ->
                    OnnxTensor.createTensor(
                      env,
                      FloatBuffer.wrap(prefillRows(speakerIndex)),
                      longArrayOf(1L, (N_CTX + 1).toLong(), D.toLong()),
                    ).use { x0 ->
                      decoder.run(
                        mapOf(
                          "x" to x0,
                          "past_k" to pk0,
                          "past_v" to pv0,
                          "cross_k" to ck1,
                          "cross_v" to cv1,
                          "cond_mask" to m1,
                          "prior" to p1,
                        )
                      ).use { out ->
                        preK = (out["new_k"].get() as OnnxTensor).floatBuffer.toFloatArray()
                        preV = (out["new_v"].get() as OnnxTensor).floatBuffer.toFloatArray()
                        preLogits = (out["logits"].get() as OnnxTensor).floatBuffer.toFloatArray()
                        preDecOut = (out["dec_out"].get() as OnnxTensor).floatBuffer.toFloatArray()
                        align = (out["align"].get() as OnnxTensor).floatBuffer.toFloatArray()
                      }
                    }
                  }
                }
              }
            }
          }
        }

        var pastK = catKv(preK, uncond.k, decLayers)
        var pastV = catKv(preV, uncond.v, decLayers)
        var logits = preLogits + uncond.logits
        var decOut = preDecOut + uncond.decOut
        var kvTp = N_CTX + 1

        OnnxTensor.createTensor(env, FloatBuffer.wrap(crossKAll), crossShape2).use { crossK2 ->
          OnnxTensor.createTensor(env, FloatBuffer.wrap(crossVAll), crossShape2).use { crossV2 ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(mask2), longArrayOf(2L, tt.toLong())).use { condMask2 ->
              var x = FloatArray(0)
              val prior = FloatArray(2 * tt) { 1f }
              var lastAttended = 1
              val counter = IntArray(tt)
              val rng = SplitMix64(seed)
              val frames = ArrayList<Array<LongArray>>()
              var endLen: Int? = null
              val width = NCB * FS * NTOK

              for (step in 0 until MAX_STEPS) {
                if (cancelled()) throw CancellationException("Magpie TTS cancelled")
                if (step > 0) {
                  val kvShape =
                    longArrayOf(decLayers.toLong(), 2L, decHeads.toLong(), kvTp.toLong(), decHeadDim.toLong())
                  OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(2L, 1L, D.toLong())).use { xT ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(pastK), kvShape).use { pkT ->
                      OnnxTensor.createTensor(env, FloatBuffer.wrap(pastV), kvShape).use { pvT ->
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(prior), longArrayOf(2L, tt.toLong())).use { pT ->
                          decoder.run(
                            mapOf(
                              "x" to xT,
                              "past_k" to pkT,
                              "past_v" to pvT,
                              "cross_k" to crossK2,
                              "cross_v" to crossV2,
                              "cond_mask" to condMask2,
                              "prior" to pT,
                            )
                          ).use { out ->
                            logits = (out["logits"].get() as OnnxTensor).floatBuffer.toFloatArray()
                            decOut = (out["dec_out"].get() as OnnxTensor).floatBuffer.toFloatArray()
                            align = (out["align"].get() as OnnxTensor).floatBuffer.toFloatArray()
                            pastK = (out["new_k"].get() as OnnxTensor).floatBuffer.toFloatArray()
                            pastV = (out["new_v"].get() as OnnxTensor).floatBuffer.toFloatArray()
                          }
                        }
                      }
                    }
                  }
                  kvTp += 1
                }

                // Aligner + attention prior
                var from = lastAttended
                if (from < counter.size && counter[from] >= 8) from += 1
                val windowEnd = min(from + LOOKAHEAD, max(0, tt - 3))
                val attended =
                  if (from >= windowEnd) {
                    tt - 1
                  } else {
                    var best = from
                    var bestVal = Float.NEGATIVE_INFINITY
                    for (idx in from until windowEnd) {
                      if (align[idx] > bestVal) {
                        bestVal = align[idx]
                        best = idx
                      }
                    }
                    best
                  }
                counter[attended]++
                lastAttended = attended
                prior.fill(1f)
                if (tt > 5) {
                  prior.fill(PRIOR_EPS, 0, tt)
                  prior[(attended - 1).coerceAtLeast(1)] = 1f
                  prior[attended] = 1f
                  for (k in 1..LOOKAHEAD) prior[min(attended + k, tt - 1)] = 1f
                }
                for (tIdx in 0 until tt) {
                  if (counter[tIdx] >= 10) {
                    prior.fill(PRIOR_EPS, 0, tIdx + 1)
                  }
                }
                val forbidEos = step * FS < MIN_FRAMES

                // Argmax EOS detection
                val argmaxFrame = Array(NCB) { LongArray(FS) }
                for (i in 0 until FS) {
                  for (c in 0 until NCB) {
                    val si = (c + NCB * i) * NTOK
                    var best = 0
                    var bestV = Float.NEGATIVE_INFINITY
                    for (t in 0 until NTOK) {
                      val allowed = t < CODEBOOK || (t.toLong() == AUDIO_EOS && !forbidEos)
                      if (!allowed) continue
                      val mixed = cfgMix(logits[si + t], logits[width + si + t])
                      if (mixed > bestV) {
                        bestV = mixed
                        best = t
                      }
                    }
                    argmaxFrame[c][i] = best.toLong()
                  }
                }

                // Local transformer 16 codebook steps
                var ltK = FloatArray(0)
                var ltV = FloatArray(0)
                var ltIn = decOut
                val toks = LongArray(NCB * FS)
                for (cb in 0 until NCB * FS) {
                  val lShape =
                    longArrayOf(ltLayers.toLong(), 2L, ltHeads.toLong(), cb.toLong(), ltHeadDim.toLong())
                  var lg: FloatArray
                  OnnxTensor.createTensor(env, FloatBuffer.wrap(ltIn), longArrayOf(2L, D.toLong())).use { lxT ->
                    OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(cb.toLong())), longArrayOf()).use { cbT ->
                      OnnxTensor.createTensor(env, FloatBuffer.wrap(ltK), lShape).use { lpkT ->
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(ltV), lShape).use { lpvT ->
                          localStep.run(
                            mapOf("x_in" to lxT, "cb" to cbT, "past_k" to lpkT, "past_v" to lpvT)
                          ).use { lOut ->
                            lg = (lOut["logits"].get() as OnnxTensor).floatBuffer.toFloatArray()
                            ltK = (lOut["new_k"].get() as OnnxTensor).floatBuffer.toFloatArray()
                            ltV = (lOut["new_v"].get() as OnnxTensor).floatBuffer.toFloatArray()
                          }
                        }
                      }
                    }
                  }
                  val mixed = DoubleArray(NTOK) { t ->
                    if (t >= CODEBOOK && (t.toLong() != AUDIO_EOS || forbidEos)) {
                      Double.NEGATIVE_INFINITY
                    } else {
                      cfgMix(lg[t], lg[NTOK + t]).toDouble()
                    }
                  }
                  val tok = sampleTopKTemp(mixed, TOP_K, TEMPERATURE, rng).toLong()
                  toks[cb] = tok
                  val nextLt = FloatArray(2 * D)
                  addEmbeddingRow(cb, tok, nextLt, 0, 1f)
                  System.arraycopy(nextLt, 0, nextLt, D, D)
                  ltIn = nextLt
                }

                val frame = Array(NCB) { LongArray(FS) }
                for (k in toks.indices) frame[k % NCB][k / NCB] = toks[k]

                fun eosAt(f: Array<LongArray>): Int? {
                  for (i in 0 until FS) {
                    for (c in 0 until NCB) if (f[c][i] == AUDIO_EOS) return i
                  }
                  return null
                }
                val idxA = eosAt(frame)
                val idxB = eosAt(argmaxFrame)
                val eosIdx =
                  when {
                    idxA != null && idxB != null -> min(idxA, idxB)
                    else -> idxA ?: idxB
                  }
                frames.add(frame)
                if (eosIdx != null) {
                  endLen = step * FS + eosIdx
                  break
                }

                val emb = frameEmbedding(frame)
                x = FloatArray(2 * D)
                System.arraycopy(emb, 0, x, 0, D)
                System.arraycopy(emb, 0, x, D, D)
              }

              val total = frames.size * FS
              val n = min(endLen ?: total, total)
              val codes = ArrayList<LongArray>(n)
              for (t in 0 until n) {
                val f = frames[t / FS]
                codes.add(LongArray(NCB) { c -> f[c][t % FS] })
              }
              return codes
            }
          }
        }
      }
    }
  }

  private fun decodeAudio(codes: List<LongArray>): FloatArray {
    if (codes.isEmpty()) return FloatArray(0)
    val t = codes.size
    val data = LongArray(NCB * t)
    for (ti in 0 until t) {
      val col = codes[ti]
      for (c in 0 until NCB) {
        data[c * t + ti] = col[c].coerceIn(0L, (CODEBOOK - 1).toLong())
      }
    }
    OnnxTensor.createTensor(env, LongBuffer.wrap(data), longArrayOf(1L, NCB.toLong(), t.toLong())).use { cT ->
      codec.run(mapOf("codes" to cT)).use { out ->
        return (out["audio"].get() as OnnxTensor).floatBuffer.toFloatArray()
      }
    }
  }

  private fun catKv(c: FloatArray, u: FloatArray, layers: Int): FloatArray {
    val per = c.size / layers
    val out = FloatArray(c.size + u.size)
    for (l in 0 until layers) {
      System.arraycopy(c, l * per, out, l * 2 * per, per)
      System.arraycopy(u, l * per, out, (l * 2 + 1) * per, per)
    }
    return out
  }

  private fun cfgMix(cond: Float, uncond: Float): Float =
    CFG_SCALE * cond + (1.0f - CFG_SCALE) * uncond

  private fun FloatBuffer.toFloatArray(): FloatArray {
    val dup = duplicate()
    dup.rewind()
    val arr = FloatArray(dup.remaining())
    dup.get(arr)
    return arr
  }

  override fun close() {
    runCatching { textEncoder.close() }
    runCatching { decoder.close() }
    runCatching { localStep.close() }
    runCatching { codec.close() }
    runCatching { audioEmbChannel.close() }
  }

  companion object {
    const val SAMPLE_RATE_HZ = 22_050
    private const val D = 768
    private const val NCB = 8
    private const val FS = 2
    private const val NTOK = 2024
    private const val CODEBOOK = 2016
    private const val AUDIO_BOS = 2016L
    private const val AUDIO_EOS = 2017L
    private const val N_CTX = 217
    private const val MAX_STEPS = 250
    private const val TEMPERATURE = 0.6
    private const val TOP_K = 80
    private const val CFG_SCALE = 2.5f
    private const val PRIOR_EPS = 0.1f
    private const val LOOKAHEAD = 6
    private const val MIN_FRAMES = 4
    private const val MAX_WORDS_PER_PHRASE = 35

    const val TEXT_ENCODER = "text_encoder_int8.onnx"
    const val DECODER_STEP = "decoder_step_int8.onnx"
    const val LOCAL_STEP = "local_step_int8.onnx"
    const val CODEC_DECODER = "codec_decoder.onnx"

    val SPEAKERS = listOf("aria", "jason", "john", "leo", "sofia")

    val REQUIRED_FILES =
      listOf(
        DECODER_STEP,
        LOCAL_STEP,
        CODEC_DECODER,
        "audio_embeddings.bin",
        "speaker_context.bin",
        "magpie_tokenizers.json",
        "en_ipa_cmudict-0.7b_nv23.01.txt",
        "en_heteronyms-052722.txt",
        "de_nv230119.dict",
        "de_nv230119.heteronym",
        "es_ES_nv230301.dict",
        "pt_br_prondict-v1.0.dict",
        "hi_phoneme_merged_phoneme_dict.dict",
      )

    fun speakerIndex(voiceId: String?): Int {
      val clean = voiceId?.trim()?.lowercase(java.util.Locale.ROOT) ?: return 4
      val idx = SPEAKERS.indexOf(clean)
      return if (idx >= 0) idx else 4
    }

    internal fun sampleTopKTemp(
      logits: DoubleArray,
      topK: Int,
      temperature: Double,
      rng: SplitMix64,
    ): Int {
      val work = DoubleArray(logits.size) { i ->
        val v = logits[i]
        if (v == Double.NEGATIVE_INFINITY) v else v / max(temperature, 1e-6)
      }
      if (topK in 1 until work.size) {
        val sorted = work.sortedArrayDescending()
        val kth = sorted[topK - 1]
        for (i in work.indices) if (work[i] < kth) work[i] = Double.NEGATIVE_INFINITY
      }
      var maxV = Double.NEGATIVE_INFINITY
      for (v in work) if (v > maxV) maxV = v
      if (maxV == Double.NEGATIVE_INFINITY) return 0
      val probs = DoubleArray(work.size)
      var sum = 0.0
      for (i in work.indices) {
        val d = work[i] - maxV
        val p = if (work[i] == Double.NEGATIVE_INFINITY) 0.0 else exp(d)
        probs[i] = p
        sum += p
      }
      if (sum <= 0.0) return 0
      val r = rng.nextDouble() * sum
      var acc = 0.0
      var lastNonZero = 0
      for (i in probs.indices) {
        if (probs[i] > 0.0) lastNonZero = i
        acc += probs[i]
        if (r < acc) return i
      }
      return lastNonZero
    }

    private fun seedFor(ids: LongArray, speaker: Int): Long {
      var h = -0x340d631b7bdddcdbL
      fun mix(v: Long) {
        var x = v
        repeat(8) {
          h = h xor (x and 0xFFL)
          h *= 0x100000001b3L
          x = x ushr 8
        }
      }
      for (id in ids) mix(id)
      mix(speaker.toLong())
      return h
    }

    private fun splitLongPhrase(text: String, maxWords: Int): List<String> {
      val trimmed = text.trim()
      if (trimmed.isEmpty()) return emptyList()
      fun countWords(s: String) = s.split(Regex("\\s+")).count { it.isNotEmpty() }
      if (countWords(trimmed) <= maxWords) return listOf(trimmed)
      val clauses = trimmed.split(Regex("(?<=,)")).map { it.trim() }.filter { it.isNotEmpty() }
      val phrases = ArrayList<String>()
      val cur = StringBuilder()
      for (clause in clauses) {
        val pieces =
          if (countWords(clause) > maxWords) {
            clause.split(Regex("\\s+")).filter { it.isNotEmpty() }.chunked(maxWords).map {
              it.joinToString(" ")
            }
          } else {
            listOf(clause)
          }
        for (piece in pieces) {
          if (cur.isEmpty()) {
            cur.append(piece)
          } else if (countWords(cur.toString()) + countWords(piece) <= maxWords) {
            cur.append(' ').append(piece)
          } else {
            phrases.add(cur.toString())
            cur.setLength(0)
            cur.append(piece)
          }
        }
      }
      if (cur.isNotEmpty()) phrases.add(cur.toString())
      return phrases
    }
  }
}

internal class SplitMix64(private var state: Long) {
  fun nextDouble(): Double {
    state += -0x61c8864680b583ebL
    var z = state
    z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
    z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
    z = z xor (z ushr 31)
    return ((z ushr 11) * (1.0 / (1L shl 53).toDouble()))
  }
}
