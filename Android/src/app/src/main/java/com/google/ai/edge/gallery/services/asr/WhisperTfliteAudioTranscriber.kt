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

package com.google.ai.edge.gallery.services.asr

import android.content.Context
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import com.google.ai.edge.litert.TensorType
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriberResult
import com.google.mediapipe.tasks.core.Delegate
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.PushbackInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

private const val TAG = "AGWhisperTfliteAsr"

private fun logInfo(message: String) {
  runCatching { Log.i(TAG, message) }
}

private fun logWarn(message: String, cause: Throwable? = null) {
  runCatching {
    if (cause != null) Log.w(TAG, message, cause) else Log.w(TAG, message)
  }
}

/** Backend interface for running 30 s Whisper TFLite encode + decode passes on 16 kHz PCM. */
internal interface WhisperTfliteBackend : AutoCloseable {
  val nMels: Int
  val nFrames: Int
  val seqLen: Int
  val vocabSize: Int

  fun encode(melSpectrogram: ByteBuffer): ByteBuffer

  fun decodeStep(audioEmbed: ByteBuffer, tokenIds: IntArray, maskBuffer: ByteBuffer): FloatArray

  override fun close() {}
}

internal data class TfliteSignatureNames(
  val signatureKey: String,
  val inputs: List<String>,
  val outputs: List<String>,
)

internal data class TfliteTensorDetails(
  val name: String,
  val shape: IntArray,
  val dtype: Int,
) {
  companion object {
    const val DTYPE_FLOAT32 = 0
    const val DTYPE_FLOAT16 = 1
    const val DTYPE_INT32 = 2
    const val DTYPE_INT64 = 4
    const val DTYPE_INT8 = 9
  }
}

internal data class TfliteSignatureDetails(
  val signatureKey: String,
  val subgraphIndex: Int,
  val inputs: List<TfliteTensorDetails>,
  val outputs: List<TfliteTensorDetails>,
)

/**
 * Lightweight TFLite FlatBuffer reader extracting `Model.signature_defs` (`inputs`/`outputs`
 * tensor names, shapes, and dtypes) directly from the `.tflite` file without loading weights or
 * allocating native interpreter buffers.
 */
internal object TfliteSignatureReader {
  private const val MODEL_FIELD_SUBGRAPHS = 2
  private const val MODEL_FIELD_SIGNATURE_DEFS = 7
  private const val SUBGRAPH_FIELD_TENSORS = 0
  private const val TENSOR_FIELD_SHAPE = 0
  private const val TENSOR_FIELD_TYPE = 1
  private const val SIG_FIELD_INPUTS = 0
  private const val SIG_FIELD_OUTPUTS = 1
  private const val SIG_FIELD_KEY = 2
  private const val SIG_FIELD_SUBGRAPH_INDEX = 4
  private const val TENSOR_MAP_FIELD_NAME = 0
  private const val TENSOR_MAP_FIELD_TENSOR_INDEX = 1
  private const val MAX_COUNT = 65_536L

  fun readSignatures(modelFile: File): Map<String, TfliteSignatureNames>? =
    readSignatureDetails(modelFile)?.mapValues { (_, details) ->
      TfliteSignatureNames(
        signatureKey = details.signatureKey,
        inputs = details.inputs.map { it.name },
        outputs = details.outputs.map { it.name },
      )
    }

  fun readSignatureDetails(modelFile: File): Map<String, TfliteSignatureDetails>? =
    runCatching {
      RandomAccessFile(modelFile, "r").use { raf ->
        val fileLen = raf.length()
        if (fileLen < 12L) return@use null
        val rootPos = readUInt32LE(raf, 0L, fileLen) ?: return@use null
        val sgVecField = fieldAbsPos(raf, rootPos, MODEL_FIELD_SUBGRAPHS, fileLen)
        val subgraphTables =
          if (sgVecField >= 0L) readTableVector(raf, sgVecField, fileLen).orEmpty() else emptyList()
        val sigVecField = fieldAbsPos(raf, rootPos, MODEL_FIELD_SIGNATURE_DEFS, fileLen)
        if (sigVecField < 0L) return@use emptyMap()
        val sigTables = readTableVector(raf, sigVecField, fileLen) ?: return@use null
        val cachedSubgraphTensors = HashMap<Int, List<Long>>()
        val result = LinkedHashMap<String, TfliteSignatureDetails>(sigTables.size)
        for (sigPos in sigTables) {
          val keyField = fieldAbsPos(raf, sigPos, SIG_FIELD_KEY, fileLen)
          if (keyField < 0L) continue
          val key = readString(raf, keyField, fileLen) ?: continue
          val sgIdxField = fieldAbsPos(raf, sigPos, SIG_FIELD_SUBGRAPH_INDEX, fileLen)
          val sgIdx =
            if (sgIdxField >= 0L) (readUInt32LE(raf, sgIdxField, fileLen)?.toInt() ?: 0) else 0
          val tensors =
            cachedSubgraphTensors.getOrPut(sgIdx) {
              val sgPos = subgraphTables.getOrNull(sgIdx) ?: return@getOrPut emptyList()
              val tensorsField = fieldAbsPos(raf, sgPos, SUBGRAPH_FIELD_TENSORS, fileLen)
              if (tensorsField < 0L) emptyList()
              else readTableVector(raf, tensorsField, fileLen).orEmpty()
            }
          val inputSpecs = readTensorMapDetails(raf, sigPos, SIG_FIELD_INPUTS, tensors, fileLen)
          val outputSpecs = readTensorMapDetails(raf, sigPos, SIG_FIELD_OUTPUTS, tensors, fileLen)
          result[key] =
            TfliteSignatureDetails(
              signatureKey = key,
              subgraphIndex = sgIdx,
              inputs = inputSpecs,
              outputs = outputSpecs,
            )
        }
        result
      }
    }
      .getOrNull()

  private fun readTensorMapDetails(
    raf: RandomAccessFile,
    sigPos: Long,
    fieldIndex: Int,
    subgraphTensors: List<Long>,
    fileLen: Long,
  ): List<TfliteTensorDetails> {
    val vecField = fieldAbsPos(raf, sigPos, fieldIndex, fileLen)
    if (vecField < 0L) return emptyList()
    val entries = readTableVector(raf, vecField, fileLen) ?: return emptyList()
    val specs = ArrayList<TfliteTensorDetails>(entries.size)
    for (tmPos in entries) {
      val nameField = fieldAbsPos(raf, tmPos, TENSOR_MAP_FIELD_NAME, fileLen)
      val name = if (nameField >= 0L) readString(raf, nameField, fileLen) else null
      if (name == null) continue
      val idxField = fieldAbsPos(raf, tmPos, TENSOR_MAP_FIELD_TENSOR_INDEX, fileLen)
      val tensorIdx =
        if (idxField >= 0L) (readUInt32LE(raf, idxField, fileLen)?.toInt() ?: 0) else 0
      val tensorPos = subgraphTensors.getOrNull(tensorIdx)
      val shape =
        if (tensorPos != null) {
          val shapeField = fieldAbsPos(raf, tensorPos, TENSOR_FIELD_SHAPE, fileLen)
          if (shapeField >= 0L) readInt32Vector(raf, shapeField, fileLen) ?: intArrayOf()
          else intArrayOf()
        } else {
          intArrayOf()
        }
      val dtype =
        if (tensorPos != null) {
          val typeField = fieldAbsPos(raf, tensorPos, TENSOR_FIELD_TYPE, fileLen)
          if (typeField >= 0L) (readUInt8(raf, typeField, fileLen) ?: 0) else 0
        } else {
          0
        }
      specs.add(TfliteTensorDetails(name = name, shape = shape, dtype = dtype))
    }
    return specs
  }

  private fun readInt32Vector(raf: RandomAccessFile, vecFieldPos: Long, fileLen: Long): IntArray? {
    val rel = readUInt32LE(raf, vecFieldPos, fileLen) ?: return null
    val vecStart = vecFieldPos + rel
    val count = readUInt32LE(raf, vecStart, fileLen) ?: return null
    if (count !in 0L..1024L) return null
    val result = IntArray(count.toInt())
    for (i in 0 until result.size) {
      result[i] = readInt32LE(raf, vecStart + 4L + i * 4L, fileLen) ?: return null
    }
    return result
  }

  private fun readUInt8(raf: RandomAccessFile, pos: Long, fileLen: Long): Int? {
    if (pos < 0L || pos + 1L > fileLen) return null
    raf.seek(pos)
    val b = raf.read()
    return if (b < 0) null else (b and 0xFF)
  }

  private fun fieldAbsPos(
    raf: RandomAccessFile,
    tablePos: Long,
    fieldIndex: Int,
    fileLen: Long,
  ): Long {
    val vtableRel = readInt32LE(raf, tablePos, fileLen) ?: return -1L
    val vtablePos = tablePos - vtableRel.toLong()
    val vtableSize = readUInt16LE(raf, vtablePos, fileLen) ?: return -1L
    val slotOffset = 4 + fieldIndex * 2
    if (slotOffset + 2 > vtableSize) return -1L
    val fieldRel = readUInt16LE(raf, vtablePos + slotOffset, fileLen) ?: return -1L
    return if (fieldRel == 0) -1L else tablePos + fieldRel.toLong()
  }

  private fun readTableVector(
    raf: RandomAccessFile,
    vecFieldPos: Long,
    fileLen: Long,
  ): List<Long>? {
    val rel = readUInt32LE(raf, vecFieldPos, fileLen) ?: return null
    val vecStart = vecFieldPos + rel
    val count = readUInt32LE(raf, vecStart, fileLen) ?: return null
    if (count !in 0L..MAX_COUNT) return null
    val list = ArrayList<Long>(count.toInt())
    for (i in 0 until count.toInt()) {
      val elemSlot = vecStart + 4L + i * 4L
      val elemRel = readUInt32LE(raf, elemSlot, fileLen) ?: return null
      list.add(elemSlot + elemRel)
    }
    return list
  }

  private fun readString(raf: RandomAccessFile, strFieldPos: Long, fileLen: Long): String? {
    val rel = readUInt32LE(raf, strFieldPos, fileLen) ?: return null
    val strPos = strFieldPos + rel
    val len = readUInt32LE(raf, strPos, fileLen) ?: return null
    if (len !in 0L..MAX_COUNT) return null
    val dataStart = strPos + 4L
    if (dataStart + len > fileLen) return null
    val bytes = ByteArray(len.toInt())
    raf.seek(dataStart)
    raf.readFully(bytes)
    return String(bytes, Charsets.UTF_8)
  }

  private fun readUInt16LE(raf: RandomAccessFile, pos: Long, fileLen: Long): Int? {
    if (pos < 0L || pos + 2L > fileLen) return null
    val buf = ByteArray(2)
    raf.seek(pos)
    raf.readFully(buf)
    return (buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8)
  }

  private fun readInt32LE(raf: RandomAccessFile, pos: Long, fileLen: Long): Int? {
    if (pos < 0L || pos + 4L > fileLen) return null
    val buf = ByteArray(4)
    raf.seek(pos)
    raf.readFully(buf)
    return (buf[0].toInt() and 0xFF) or
      ((buf[1].toInt() and 0xFF) shl 8) or
      ((buf[2].toInt() and 0xFF) shl 16) or
      ((buf[3].toInt() and 0xFF) shl 24)
  }

  private fun readUInt32LE(raf: RandomAccessFile, pos: Long, fileLen: Long): Long? {
    val v = readInt32LE(raf, pos, fileLen) ?: return null
    return v.toLong() and 0xFFFF_FFFFL
  }
}

/**
 * LiteRT [CompiledModel]-backed implementation of [WhisperTfliteBackend] targeting GPU acceleration
 * (with automatic CPU partitioning for unsupported integer ops).
 */
private class CompiledModelWhisperBackend(
  private val env: Environment,
  private val model: CompiledModel,
  override val nMels: Int,
  override val nFrames: Int,
  override val seqLen: Int,
  override val vocabSize: Int,
  private val encodeInputName: String,
  private val encodeOutputName: String,
  private val decodeAudioName: String,
  private val decodeTokensName: String,
  private val decodeMaskName: String,
  private val decodeOutputName: String,
  private val decodeTokenElementCount: Int,
  encodeOutputBytes: Int,
) : WhisperTfliteBackend {

  private val encodeInputBuffer: TensorBuffer =
    model.createInputBuffer(encodeInputName, SIGNATURE_ENCODE)
  private val encodeOutputBuffer: TensorBuffer =
    model.createOutputBuffer(encodeOutputName, SIGNATURE_ENCODE)
  private val decodeAudioBuffer: TensorBuffer =
    model.createInputBuffer(decodeAudioName, SIGNATURE_DECODE)
  private val decodeTokensBuffer: TensorBuffer =
    model.createInputBuffer(decodeTokensName, SIGNATURE_DECODE)
  private val decodeMaskBuffer: TensorBuffer =
    model.createInputBuffer(decodeMaskName, SIGNATURE_DECODE)
  private val decodeOutputBuffer: TensorBuffer =
    model.createOutputBuffer(decodeOutputName, SIGNATURE_DECODE)

  private val encodeInputs = mapOf(encodeInputName to encodeInputBuffer)
  private val encodeOutputs = mapOf(encodeOutputName to encodeOutputBuffer)
  private val decodeInputs =
    mapOf(
      decodeAudioName to decodeAudioBuffer,
      decodeTokensName to decodeTokensBuffer,
      decodeMaskName to decodeMaskBuffer,
    )
  private val decodeOutputs = mapOf(decodeOutputName to decodeOutputBuffer)

  private val encodeOutputByteBuffer: ByteBuffer =
    ByteBuffer.allocateDirect(encodeOutputBytes).order(ByteOrder.nativeOrder())

  override fun encode(melSpectrogram: ByteBuffer): ByteBuffer {
    melSpectrogram.rewind()
    encodeInputBuffer.write(melSpectrogram)
    model.run(encodeInputs, encodeOutputs, SIGNATURE_ENCODE)
    encodeOutputByteBuffer.clear()
    encodeOutputBuffer.read(encodeOutputByteBuffer)
    encodeOutputByteBuffer.rewind()
    checkFloatBufferFinite(encodeOutputByteBuffer, "encode output")
    return encodeOutputByteBuffer
  }

  override fun decodeStep(
    audioEmbed: ByteBuffer,
    tokenIds: IntArray,
    maskBuffer: ByteBuffer,
  ): FloatArray {
    audioEmbed.rewind()
    maskBuffer.rewind()
    val tokensForTensor =
      if (tokenIds.size == decodeTokenElementCount) {
        tokenIds
      } else {
        tokenIds.copyOf(decodeTokenElementCount)
      }
    decodeAudioBuffer.write(audioEmbed)
    decodeTokensBuffer.writeInt(tokensForTensor)
    decodeMaskBuffer.write(maskBuffer)
    model.run(decodeInputs, decodeOutputs, SIGNATURE_DECODE)
    val logits = decodeOutputBuffer.readFloat()
    val expected = seqLen * vocabSize
    check(logits.size == expected) {
      "Whisper CompiledModel decode logits size mismatch: expected=$expected actual=${logits.size}"
    }
    checkFloatArrayFinite(logits, "decode logits")
    return logits
  }

  override fun close() {
    runCatching { encodeInputBuffer.close() }
    runCatching { encodeOutputBuffer.close() }
    runCatching { decodeAudioBuffer.close() }
    runCatching { decodeTokensBuffer.close() }
    runCatching { decodeMaskBuffer.close() }
    runCatching { decodeOutputBuffer.close() }
    runCatching { model.close() }
    runCatching { env.close() }
  }

  companion object {
    const val SIGNATURE_ENCODE = InterpreterWhisperBackend.SIGNATURE_ENCODE
    const val SIGNATURE_DECODE = InterpreterWhisperBackend.SIGNATURE_DECODE

    fun create(modelFile: File): CompiledModelWhisperBackend {
      val signatures =
        TfliteSignatureReader.readSignatures(modelFile)
          ?: throw IllegalStateException("Unable to inspect .tflite signature definitions")
      val encodeSig =
        signatures[SIGNATURE_ENCODE]
          ?: throw IllegalStateException("Missing '$SIGNATURE_ENCODE' signature in ${modelFile.name}")
      val decodeSig =
        signatures[SIGNATURE_DECODE]
          ?: throw IllegalStateException("Missing '$SIGNATURE_DECODE' signature in ${modelFile.name}")

      val env = Environment.create()
      var model: CompiledModel? = null
      var createdBackend: CompiledModelWhisperBackend? = null
      try {
        check(Accelerator.GPU in env.getAvailableAccelerators()) {
          "LiteRT GPU accelerator is unavailable on this device"
        }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val options =
          CompiledModel.Options(Accelerator.GPU, Accelerator.CPU).apply {
            cpuOptions = CompiledModel.CpuOptions(threads, null, null)
          }
        model = CompiledModel.create(modelFile.absolutePath, options, env)

        val encInTypes =
          encodeSig.inputs.map { name -> name to model.getInputTensorType(name, SIGNATURE_ENCODE) }
        val encOutTypes =
          encodeSig.outputs.map { name -> name to model.getOutputTensorType(name, SIGNATURE_ENCODE) }
        val (encodeInputName, encodeInputType) =
          encInTypes.firstOrNull { (it.second.layout?.dimensions?.size ?: 0) == 3 } ?: encInTypes.first()
        val (encodeOutputName, encodeOutputType) = encOutTypes.first()
        val encodeInputShape = encodeInputType.layout?.dimensions.orEmpty()
        val encodeOutputShape = encodeOutputType.layout?.dimensions.orEmpty()
        require(encodeInputShape.size >= 3 && encodeOutputShape.isNotEmpty()) {
          "Unexpected Whisper encode shapes: in=$encodeInputShape out=$encodeOutputShape"
        }
        val nMels = encodeInputShape[1]
        val nFrames = encodeInputShape[2]
        val encodeOutputBytes =
          encodeOutputShape.fold(elementByteSize(encodeOutputType.elementType)) { acc, d -> acc * d }

        val decInTypes =
          decodeSig.inputs.map { name -> name to model.getInputTensorType(name, SIGNATURE_DECODE) }
        val decOutTypes =
          decodeSig.outputs.map { name -> name to model.getOutputTensorType(name, SIGNATURE_DECODE) }
        var decodeAudioName: String? = null
        var decodeMaskName: String? = null
        var decodeTokensEntry: Pair<String, TensorType>? = null
        for ((name, type) in decInTypes) {
          val dims = type.layout?.dimensions.orEmpty()
          when {
            dims.size == 3 -> decodeAudioName = name
            dims.size == 4 -> decodeMaskName = name
            type.elementType == TensorType.ElementType.INT -> decodeTokensEntry = name to type
          }
        }
        val (decodeOutputName, decodeOutputType) = decOutTypes.first()
        val decodeOutputShape = decodeOutputType.layout?.dimensions.orEmpty()
        require(decodeOutputShape.size >= 3) {
          "Unexpected Whisper decode output rank: $decodeOutputShape"
        }
        val seqLen = decodeOutputShape[1]
        val vocabSize = decodeOutputShape[2]
        val resolvedTokensEntry =
          requireNotNull(decodeTokensEntry) { "Missing decode INT32 token tensor" }
        val tokenDims = resolvedTokensEntry.second.layout?.dimensions.orEmpty()
        val decodeTokenElementCount =
          if (tokenDims.isEmpty()) seqLen else tokenDims.fold(1) { acc, d -> acc * d }.coerceAtLeast(1)

        createdBackend =
          CompiledModelWhisperBackend(
            env = env,
            model = model,
            nMels = nMels,
            nFrames = nFrames,
            seqLen = seqLen,
            vocabSize = vocabSize,
            encodeInputName = encodeInputName,
            encodeOutputName = encodeOutputName,
            decodeAudioName = requireNotNull(decodeAudioName) { "Missing decode 3D encoder tensor" },
            decodeTokensName = resolvedTokensEntry.first,
            decodeMaskName = requireNotNull(decodeMaskName) { "Missing decode 4D mask tensor" },
            decodeOutputName = decodeOutputName,
            decodeTokenElementCount = decodeTokenElementCount,
            encodeOutputBytes = encodeOutputBytes,
          )
        return createdBackend
      } catch (t: Throwable) {
        if (createdBackend != null) {
          runCatching { createdBackend.close() }
        } else {
          runCatching { model?.close() }
          runCatching { env.close() }
        }
        throw t
      }
    }

    private fun elementByteSize(elementType: TensorType.ElementType): Int =
      when (elementType) {
        TensorType.ElementType.FLOAT,
        TensorType.ElementType.INT -> 4
        TensorType.ElementType.INT16 -> 2
        TensorType.ElementType.INT8,
        TensorType.ElementType.BOOLEAN -> 1
        TensorType.ElementType.INT64 -> 8
      }
  }
}

/**
 * Decorator wrapping a GPU [WhisperTfliteBackend] that transparently transitions to a lazily
 * constructed CPU [WhisperTfliteBackend] if GPU execution fails or produces non-finite outputs at
 * runtime.
 */
internal class FallbackWhisperTfliteBackend(
  primary: WhisperTfliteBackend,
  private val fallbackFactory: () -> WhisperTfliteBackend,
) : WhisperTfliteBackend {
  private val lock = Any()
  @Volatile private var activeBackend: WhisperTfliteBackend = primary
  @Volatile private var fallenBack = false

  val isUsingFallback: Boolean
    get() = fallenBack

  override val nMels: Int
    get() = activeBackend.nMels

  override val nFrames: Int
    get() = activeBackend.nFrames

  override val seqLen: Int
    get() = activeBackend.seqLen

  override val vocabSize: Int
    get() = activeBackend.vocabSize

  override fun encode(melSpectrogram: ByteBuffer): ByteBuffer =
    synchronized(lock) {
      val current = activeBackend
      try {
        val encoded = current.encode(melSpectrogram)
        checkFloatBufferFinite(encoded, "encode output")
        encoded
      } catch (t: Throwable) {
        if (fallenBack) throw t
        val fallback = switchToFallbackLocked(current, t)
        melSpectrogram.rewind()
        fallback.encode(melSpectrogram)
      }
    }

  override fun decodeStep(
    audioEmbed: ByteBuffer,
    tokenIds: IntArray,
    maskBuffer: ByteBuffer,
  ): FloatArray =
    synchronized(lock) {
      val current = activeBackend
      try {
        val logits = current.decodeStep(audioEmbed, tokenIds, maskBuffer)
        checkFloatArrayFinite(logits, "decode logits")
        logits
      } catch (t: Throwable) {
        if (fallenBack) throw t
        val fallback = switchToFallbackLocked(current, t)
        audioEmbed.rewind()
        maskBuffer.rewind()
        fallback.decodeStep(audioEmbed, tokenIds, maskBuffer)
      }
    }

  override fun close() {
    synchronized(lock) {
      runCatching { activeBackend.close() }
    }
  }

  private fun switchToFallbackLocked(
    failedBackend: WhisperTfliteBackend,
    cause: Throwable,
  ): WhisperTfliteBackend {
    logWarn("Whisper TFLite GPU backend failed at runtime; falling back to CPU", cause)
    val fallback = fallbackFactory()
    activeBackend = fallback
    fallenBack = true
    runCatching { failedBackend.close() }
    return fallback
  }
}

internal fun checkFloatBufferFinite(buffer: ByteBuffer, label: String) {
  val fb = buffer.duplicate().order(ByteOrder.nativeOrder()).apply { rewind() }.asFloatBuffer()
  for (i in 0 until fb.remaining()) {
    val v = fb.get(i)
    if (!v.isFinite()) {
      throw IllegalStateException("Non-finite float at index $i in $label: $v")
    }
  }
}

internal fun checkFloatArrayFinite(values: FloatArray, label: String) {
  for (i in values.indices) {
    val v = values[i]
    if (!v.isFinite()) {
      throw IllegalStateException("Non-finite float at index $i in $label: $v")
    }
  }
}

/**
 * [Interpreter]-backed implementation of [WhisperTfliteBackend] binding `encode` and `decode`
 * signatures dynamically by tensor shape and data type.
 */
private class InterpreterWhisperBackend(
  private val interpreter: Interpreter,
  override val nMels: Int,
  override val nFrames: Int,
  override val seqLen: Int,
  override val vocabSize: Int,
  private val encodeInputName: String,
  private val encodeOutputName: String,
  private val decodeAudioName: String,
  private val decodeTokensName: String,
  private val decodeMaskName: String,
  private val decodeOutputName: String,
  private val encodeOutputShape: IntArray,
) : WhisperTfliteBackend {

  private val encodeOutputBuffer: ByteBuffer =
    ByteBuffer.allocateDirect(encodeOutputShape.fold(4) { acc, dim -> acc * dim })
      .order(ByteOrder.nativeOrder())
  private val decodeTokenBuffer: ByteBuffer =
    ByteBuffer.allocateDirect(seqLen * 4).order(ByteOrder.nativeOrder())
  private val decodeOutputBuffer: ByteBuffer =
    ByteBuffer.allocateDirect(seqLen * vocabSize * 4).order(ByteOrder.nativeOrder())
  private val logitsArray = FloatArray(seqLen * vocabSize)

  override fun encode(melSpectrogram: ByteBuffer): ByteBuffer {
    melSpectrogram.rewind()
    encodeOutputBuffer.clear()
    interpreter.runSignature(
      mapOf(encodeInputName to melSpectrogram),
      mapOf(encodeOutputName to encodeOutputBuffer),
      SIGNATURE_ENCODE,
    )
    encodeOutputBuffer.rewind()
    return encodeOutputBuffer
  }

  override fun decodeStep(
    audioEmbed: ByteBuffer,
    tokenIds: IntArray,
    maskBuffer: ByteBuffer,
  ): FloatArray {
    audioEmbed.rewind()
    maskBuffer.rewind()
    decodeTokenBuffer.clear()
    decodeTokenBuffer.asIntBuffer().put(tokenIds, 0, seqLen)
    decodeTokenBuffer.rewind()
    decodeOutputBuffer.clear()

    interpreter.runSignature(
      mapOf(
        decodeAudioName to audioEmbed,
        decodeTokensName to decodeTokenBuffer,
        decodeMaskName to maskBuffer,
      ),
      mapOf(decodeOutputName to decodeOutputBuffer),
      SIGNATURE_DECODE,
    )
    decodeOutputBuffer.rewind()
    decodeOutputBuffer.asFloatBuffer().get(logitsArray)
    return logitsArray
  }

  override fun close() {
    interpreter.close()
  }

  companion object {
    const val SIGNATURE_ENCODE = "encode"
    const val SIGNATURE_DECODE = "decode"

    fun create(modelFile: File): InterpreterWhisperBackend {
      val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
      val options =
        Interpreter.Options().apply {
          numThreads = threads
          useXNNPACK = true
        }
      val interpreter = Interpreter(modelFile, options)
      try {
        val signatures = interpreter.signatureKeys.toSet()
        require(SIGNATURE_ENCODE in signatures && SIGNATURE_DECODE in signatures) {
          "Expected '$SIGNATURE_ENCODE' and '$SIGNATURE_DECODE' signatures, found: $signatures"
        }

        val encInNames = interpreter.getSignatureInputs(SIGNATURE_ENCODE)
        val encOutNames = interpreter.getSignatureOutputs(SIGNATURE_ENCODE)
        val encodeInputName =
          encInNames.firstOrNull {
            interpreter.getInputTensorFromSignature(it, SIGNATURE_ENCODE).shape().size == 3
          } ?: encInNames.first()
        val encodeOutputName = encOutNames.first()
        val encodeInputShape =
          interpreter.getInputTensorFromSignature(encodeInputName, SIGNATURE_ENCODE).shape()
        val encodeOutputShape =
          interpreter.getOutputTensorFromSignature(encodeOutputName, SIGNATURE_ENCODE).shape()
        val nMels = encodeInputShape[1]
        val nFrames = encodeInputShape[2]

        val decInNames = interpreter.getSignatureInputs(SIGNATURE_DECODE)
        val decOutNames = interpreter.getSignatureOutputs(SIGNATURE_DECODE)
        var decodeAudioName: String? = null
        var decodeTokensName: String? = null
        var decodeMaskName: String? = null
        for (name in decInNames) {
          val tensor = interpreter.getInputTensorFromSignature(name, SIGNATURE_DECODE)
          val shape = tensor.shape()
          when {
            shape.size == 3 -> decodeAudioName = name
            shape.size == 4 -> decodeMaskName = name
            tensor.dataType() == DataType.INT32 -> decodeTokensName = name
          }
        }
        val decodeOutputName = decOutNames.first()
        val decodeOutputShape =
          interpreter.getOutputTensorFromSignature(decodeOutputName, SIGNATURE_DECODE).shape()
        val seqLen = decodeOutputShape[1]
        val vocabSize = decodeOutputShape[2]

        return InterpreterWhisperBackend(
          interpreter = interpreter,
          nMels = nMels,
          nFrames = nFrames,
          seqLen = seqLen,
          vocabSize = vocabSize,
          encodeInputName = encodeInputName,
          encodeOutputName = encodeOutputName,
          decodeAudioName = requireNotNull(decodeAudioName) { "Missing decode 3D encoder tensor" },
          decodeTokensName = requireNotNull(decodeTokensName) { "Missing decode INT32 token tensor" },
          decodeMaskName = requireNotNull(decodeMaskName) { "Missing decode 4D mask tensor" },
          decodeOutputName = decodeOutputName,
          encodeOutputShape = encodeOutputShape,
        )
      } catch (t: Throwable) {
        runCatching { interpreter.close() }
        throw t
      }
    }
  }
}

/**
 * [AudioTranscribing] adapter for standalone two-signature Whisper `.tflite` bundles (such as
 * `whisper_large_v3_turbo_30s_i4.tflite`, 128-mel / vocab 51866).
 */
internal class WhisperTfliteAudioTranscriber(
  internal val backend: WhisperTfliteBackend,
  private val tokenizer: WhisperTokenizer,
  private val sampleRateHz: Int = SpeechProcessorAsrService.SAMPLE_RATE_HZ,
  private val maxSegmentSamples: Int = MAX_SEGMENT_SAMPLES,
  initialLanguageCode: String = AsrDefaults.AUTO_DETECT_LANGUAGE_CODE,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AudioTranscribing {

  @Volatile private var forcedLanguageCode: String = initialLanguageCode
  private var bufferedSamples = FloatArray(INITIAL_BUFFER_CAPACITY)
  private var bufferedCount = 0
  private var closed = false

  private val melExtractor = WhisperMelExtractor(nMels = backend.nMels, nFrames = backend.nFrames)
  private val causalMaskBuffer: ByteBuffer = buildCausalMaskBuffer(backend.seqLen)

  override fun setLanguageCode(languageCode: String) {
    forcedLanguageCode = languageCode
  }

  override fun transcribe(audioSamples: FloatArray, endOfStream: Boolean): AudioTranscriberResult {
    if (closed) return emptyResult()
    if (audioSamples.isNotEmpty()) {
      appendSamples(audioSamples)
    }
    if (endOfStream || bufferedCount >= maxSegmentSamples) {
      return finishStream()
    }
    return emptyResult()
  }

  override fun finishStream(): AudioTranscriberResult {
    if (closed || bufferedCount == 0) {
      bufferedCount = 0
      return emptyResult()
    }
    val segmentSamples = bufferedSamples.copyOf(bufferedCount)
    bufferedCount = 0

    if (!LiteRtLmAudioTranscriber.hasVoiceEnergy(segmentSamples)) {
      return emptyResult()
    }

    val melBuffer = melExtractor.extractDirectBuffer(segmentSamples)
    val audioEmbed = backend.encode(melBuffer)
    val outIds = decodeGreedy(audioEmbed)
    val transcript = tokenizer.decode(outIds).trim()
    if (transcript.isEmpty()) {
      return emptyResult()
    }

    val durationMs = (segmentSamples.size.toLong() * 1000L) / sampleRateHz.toLong()
    val segment = AudioTranscriberResult.Segment.create(transcript, true, 0L, durationMs)
    return AudioTranscriberResult.create(listOf(segment), clockMs())
  }

  override fun discardStream(): AudioTranscriberResult? {
    bufferedCount = 0
    return null
  }

  override fun prewarm() {
    bufferedCount = 0
  }

  override fun close() {
    if (closed) return
    closed = true
    bufferedCount = 0
    backend.close()
  }

  private fun decodeGreedy(audioEmbed: ByteBuffer): List<Int> {
    val seqLen = backend.seqLen
    val vocabSize = backend.vocabSize
    val eot = eotTokenId(vocabSize)
    val sot = sotTokenId(vocabSize)
    val (transcribeId, noTimestampsId) =
      if (vocabSize >= LARGE_V3_VOCAB_SIZE) TRANSCRIBE_V3 to NO_TIMESTAMPS_V3
      else TRANSCRIBE_LEGACY to NO_TIMESTAMPS_LEGACY

    val tokens = IntArray(seqLen) { eot }
    val forcedLangId = resolveLanguageTokenId(forcedLanguageCode, vocabSize)
    val langId =
      if (forcedLangId != null) {
        forcedLangId
      } else if (vocabSize > ENGLISH_ONLY_VOCAB_SIZE) {
        tokens[0] = sot
        val langLogits = backend.decodeStep(audioEmbed, tokens, causalMaskBuffer)
        detectBestLanguageToken(langLogits, vocabSize)
      } else {
        null
      }

    val prefix =
      if (langId == null) {
        intArrayOf(sot, noTimestampsId)
      } else {
        intArrayOf(sot, langId, transcribeId, noTimestampsId)
      }
    for (i in prefix.indices) {
      tokens[i] = prefix[i]
    }

    val outIds = ArrayList<Int>(seqLen - prefix.size)
    var pos = prefix.size
    while (pos < seqLen) {
      val logits = backend.decodeStep(audioEmbed, tokens, causalMaskBuffer)
      val rowOffset = (pos - 1) * vocabSize
      val nextId = argmaxSlice(logits, rowOffset, vocabSize)
      if (nextId == eot) break
      tokens[pos] = nextId
      if (nextId < BASE_VOCAB_SIZE) {
        outIds.add(nextId)
      }
      pos++
    }
    return outIds
  }

  private fun appendSamples(chunk: FloatArray) {
    val needed = bufferedCount + chunk.size
    if (needed > bufferedSamples.size) {
      val newCapacity = maxOf(needed, bufferedSamples.size * 2)
      bufferedSamples = bufferedSamples.copyOf(newCapacity)
    }
    chunk.copyInto(bufferedSamples, destinationOffset = bufferedCount)
    bufferedCount = needed
  }

  private fun emptyResult(): AudioTranscriberResult =
    AudioTranscriberResult.create(emptyList(), clockMs())

  companion object {
    internal const val VOCAB_ASSET_PATH = "whisper_vocab_50257.bin.gz"
    internal const val MAX_SEGMENT_SAMPLES = 28 * 16_000
    private const val INITIAL_BUFFER_CAPACITY = 16_000 * 5

    private const val BASE_VOCAB_SIZE = 50_257
    private const val ENGLISH_ONLY_VOCAB_SIZE = 51_864
    private const val LARGE_V3_VOCAB_SIZE = 51_866

    private const val EOT_LEGACY = 50_256
    private const val SOT_LEGACY = 50_257
    private const val EOT_MULTILINGUAL = 50_257
    private const val SOT_MULTILINGUAL = 50_258
    private const val LANG_TOKEN_START = 50_259
    private const val LANG_TOKEN_END_EXCLUSIVE = 50_359 // 100 languages (50259..50358)
    private const val TRANSCRIBE_LEGACY = 50_359
    private const val NO_TIMESTAMPS_LEGACY = 50_363
    private const val TRANSCRIBE_V3 = 50_360
    private const val NO_TIMESTAMPS_V3 = 50_364

    fun open(
      context: Context,
      modelFile: File,
      candidateBackends: List<Delegate> = listOf(Delegate.GPU, Delegate.CPU),
    ): WhisperTfliteAudioTranscriber {
      val tokenizer = WhisperTokenizer.fromAsset(context, VOCAB_ASSET_PATH)
      return openWithBackendFactories(
        modelLabel = modelFile.name,
        tokenizer = tokenizer,
        candidateBackends = candidateBackends,
        gpuFactory = { CompiledModelWhisperBackend.create(modelFile) },
        cpuFactory = { InterpreterWhisperBackend.create(modelFile) },
      )
    }

    internal fun openWithBackendFactories(
      modelLabel: String,
      tokenizer: WhisperTokenizer,
      candidateBackends: List<Delegate>,
      gpuFactory: () -> WhisperTfliteBackend,
      cpuFactory: () -> WhisperTfliteBackend,
    ): WhisperTfliteAudioTranscriber {
      val preferGpu = Delegate.GPU in candidateBackends
      val allowCpuFallback = Delegate.CPU in candidateBackends || candidateBackends.isEmpty()
      val backend: WhisperTfliteBackend
      val activeLabel: String
      if (preferGpu) {
        val gpuBackend =
          runCatching {
            val candidate = gpuFactory()
            try {
              verifyBackendWarmUp(candidate)
              candidate
            } catch (t: Throwable) {
              runCatching { candidate.close() }
              throw t
            }
          }
        if (gpuBackend.isSuccess) {
          val primary = gpuBackend.getOrThrow()
          backend =
            if (allowCpuFallback) {
              FallbackWhisperTfliteBackend(primary = primary, fallbackFactory = cpuFactory)
            } else {
              primary
            }
          activeLabel = if (allowCpuFallback) "GPU (CPU fallback enabled)" else "GPU"
        } else {
          val gpuError = gpuBackend.exceptionOrNull()
          if (!allowCpuFallback) {
            throw gpuError ?: IllegalStateException("Whisper GPU initialization failed")
          }
          logWarn(
            "Whisper TFLite GPU unavailable or failed warm-up for $modelLabel; falling back to CPU",
            gpuError,
          )
          backend = cpuFactory()
          activeLabel = "CPU (XNNPACK fallback)"
        }
      } else {
        backend = cpuFactory()
        activeLabel = "CPU (XNNPACK)"
      }
      logInfo(
        "Loaded Whisper TFLite model=$modelLabel backend=$activeLabel mels=${backend.nMels} frames=${backend.nFrames} vocab=${backend.vocabSize}"
      )
      return WhisperTfliteAudioTranscriber(backend = backend, tokenizer = tokenizer)
    }

    internal fun verifyBackendWarmUp(backend: WhisperTfliteBackend) {
      val melBuffer =
        ByteBuffer.allocateDirect(backend.nMels * backend.nFrames * 4)
          .order(ByteOrder.nativeOrder())
      val audioEmbed = backend.encode(melBuffer)
      check(audioEmbed.capacity() > 0) { "Whisper warm-up encode returned empty buffer" }
      checkFloatBufferFinite(audioEmbed, "warm-up encode output")

      val maskBuffer = buildCausalMaskBuffer(backend.seqLen)
      val tokens = IntArray(backend.seqLen) { eotTokenId(backend.vocabSize) }
      tokens[0] = sotTokenId(backend.vocabSize)
      val logits = backend.decodeStep(audioEmbed, tokens, maskBuffer)
      val expected = backend.seqLen * backend.vocabSize
      check(logits.size == expected) {
        "Whisper warm-up decode logits size mismatch: expected=$expected actual=${logits.size}"
      }
      checkFloatArrayFinite(logits, "warm-up decode logits")
    }

    internal fun eotTokenId(vocabSize: Int): Int =
      if (vocabSize == ENGLISH_ONLY_VOCAB_SIZE) EOT_LEGACY else EOT_MULTILINGUAL

    internal fun sotTokenId(vocabSize: Int): Int =
      if (vocabSize == ENGLISH_ONLY_VOCAB_SIZE) SOT_LEGACY else SOT_MULTILINGUAL

    internal fun detectBestLanguageToken(logits: FloatArray, vocabSize: Int): Int {
      val end = minOf(vocabSize, LANG_TOKEN_END_EXCLUSIVE)
      var bestId = LANG_TOKEN_START
      var bestScore = Float.NEGATIVE_INFINITY
      for (id in LANG_TOKEN_START until end) {
        val score = logits[id]
        if (score > bestScore) {
          bestScore = score
          bestId = id
        }
      }
      return bestId
    }

    internal fun resolveLanguageTokenId(languageCode: String?, vocabSize: Int): Int? {
      if (vocabSize == ENGLISH_ONLY_VOCAB_SIZE) return null
      if (AsrDefaults.isAutoDetectLanguageCode(languageCode)) return null
      val trimmed = languageCode!!.trim()
      val tag = Locale.forLanguageTag(trimmed).language.lowercase(Locale.ROOT)
      val normalized =
        when (tag) {
          "cmn" -> "zh"
          "nb", "nn" -> if (tag == "nn") "nn" else "no"
          "fil" -> "tl"
          "jv" -> "jw"
          "iw" -> "he"
          "in" -> "id"
          else -> tag
        }
      return WHISPER_LANG_TOKENS[normalized]
    }

    internal fun buildCausalMaskBuffer(seqLen: Int): ByteBuffer {
      val buf = ByteBuffer.allocateDirect(seqLen * seqLen * 4).order(ByteOrder.nativeOrder())
      val fb = buf.asFloatBuffer()
      for (row in 0 until seqLen) {
        for (col in 0 until seqLen) {
          fb.put(if (col > row) -1e9f else 0.0f)
        }
      }
      buf.rewind()
      return buf
    }

    private fun argmaxSlice(values: FloatArray, offset: Int, count: Int): Int {
      var bestIdx = 0
      var bestVal = Float.NEGATIVE_INFINITY
      for (i in 0 until count) {
        val v = values[offset + i]
        if (v > bestVal) {
          bestVal = v
          bestIdx = i
        }
      }
      return bestIdx
    }

    internal val WHISPER_LANG_TOKENS: Map<String, Int> =
      mapOf(
        "en" to 50259,
        "zh" to 50260,
        "de" to 50261,
        "es" to 50262,
        "ru" to 50263,
        "ko" to 50264,
        "fr" to 50265,
        "ja" to 50266,
        "pt" to 50267,
        "tr" to 50268,
        "pl" to 50269,
        "ca" to 50270,
        "nl" to 50271,
        "ar" to 50272,
        "sv" to 50273,
        "it" to 50274,
        "id" to 50275,
        "hi" to 50276,
        "fi" to 50277,
        "vi" to 50278,
        "he" to 50279,
        "uk" to 50280,
        "el" to 50281,
        "ms" to 50282,
        "cs" to 50283,
        "ro" to 50284,
        "da" to 50285,
        "hu" to 50286,
        "ta" to 50287,
        "no" to 50288,
        "th" to 50289,
        "ur" to 50290,
        "hr" to 50291,
        "bg" to 50292,
        "lt" to 50293,
        "la" to 50294,
        "mi" to 50295,
        "ml" to 50296,
        "cy" to 50297,
        "sk" to 50298,
        "te" to 50299,
        "fa" to 50300,
        "lv" to 50301,
        "bn" to 50302,
        "sr" to 50303,
        "az" to 50304,
        "sl" to 50305,
        "kn" to 50306,
        "et" to 50307,
        "mk" to 50308,
        "br" to 50309,
        "eu" to 50310,
        "is" to 50311,
        "hy" to 50312,
        "ne" to 50313,
        "mn" to 50314,
        "bs" to 50315,
        "kk" to 50316,
        "sq" to 50317,
        "sw" to 50318,
        "gl" to 50319,
        "mr" to 50320,
        "pa" to 50321,
        "si" to 50322,
        "km" to 50323,
        "sn" to 50324,
        "yo" to 50325,
        "so" to 50326,
        "af" to 50327,
        "oc" to 50328,
        "ka" to 50329,
        "be" to 50330,
        "tg" to 50331,
        "sd" to 50332,
        "gu" to 50333,
        "am" to 50334,
        "yi" to 50335,
        "lo" to 50336,
        "uz" to 50337,
        "fo" to 50338,
        "ht" to 50339,
        "ps" to 50340,
        "tk" to 50341,
        "nn" to 50342,
        "mt" to 50343,
        "sa" to 50344,
        "lb" to 50345,
        "my" to 50346,
        "bo" to 50347,
        "tl" to 50348,
        "mg" to 50349,
        "as" to 50350,
        "tt" to 50351,
        "haw" to 50352,
        "ln" to 50353,
        "ha" to 50354,
        "ba" to 50355,
        "jw" to 50356,
        "su" to 50357,
        "yue" to 50358,
      )
  }
}

/**
 * Decodes Whisper GPT-2 byte-level BPE token IDs (`0..50256`) back into UTF-8 text using the
 * compressed vocabulary asset.
 */
internal class WhisperTokenizer(private val vocabTokens: Array<String>) {
  fun decode(tokenIds: List<Int>): String {
    if (tokenIds.isEmpty()) return ""
    val byteList = ArrayList<Byte>(tokenIds.size * 4)
    for (id in tokenIds) {
      if (id !in vocabTokens.indices) continue
      val piece = vocabTokens[id]
      for (i in piece.indices) {
        val b = UNICODE_TO_BYTE[piece[i]]
        if (b != null) {
          byteList.add(b)
        } else {
          for (ub in piece[i].toString().toByteArray(Charsets.UTF_8)) {
            byteList.add(ub)
          }
        }
      }
    }
    return ByteArray(byteList.size) { byteList[it] }.toString(Charsets.UTF_8)
  }

  companion object {
    private const val EXPECTED_BASE_VOCAB_SIZE = 50_257

    private val UNICODE_TO_BYTE: Map<Char, Byte> = buildMap {
      val directBytes = buildList {
        for (b in '!'.code..'~'.code) add(b)
        for (b in 0xA1..0xAC) add(b)
        for (b in 0xAE..0xFF) add(b)
      }
      val directSet = directBytes.toHashSet()
      for (b in directBytes) {
        put(b.toChar(), b.toByte())
      }
      var extraCode = 256
      for (b in 0..255) {
        if (b !in directSet) {
          put(extraCode.toChar(), b.toByte())
          extraCode++
        }
      }
    }

    fun fromAsset(context: Context, assetPath: String): WhisperTokenizer {
      // Android's AAPT2 unpacks .gz assets and strips the ".gz" suffix inside the APK.
      val candidates =
        listOfNotNull(
          assetPath.removeSuffix(".gz").takeIf { it != assetPath },
          assetPath,
        )
      var lastNotFound: FileNotFoundException? = null
      for (candidate in candidates) {
        try {
          context.assets.open(candidate).use { stream ->
            return fromGzipStream(stream)
          }
        } catch (e: FileNotFoundException) {
          lastNotFound = e
        }
      }
      throw lastNotFound ?: FileNotFoundException(assetPath)
    }

    fun fromGzipStream(inputStream: InputStream): WhisperTokenizer {
      val pb = PushbackInputStream(inputStream, 2)
      val header = ByteArray(2)
      val read = pb.read(header)
      if (read > 0) {
        pb.unread(header, 0, read)
      }
      val isGzip = read == 2 && (header[0].toInt() and 0xFF) == 0x1F && (header[1].toInt() and 0xFF) == 0x8B
      val payloadStream: InputStream = if (isGzip) GZIPInputStream(pb) else pb
      payloadStream.use { stream ->
        val dis = DataInputStream(stream)
        val tokens = ArrayList<String>(EXPECTED_BASE_VOCAB_SIZE)
        for (i in 0 until EXPECTED_BASE_VOCAB_SIZE) {
          val b0 = dis.readUnsignedByte()
          val b1 = dis.readUnsignedByte()
          val len = b0 or (b1 shl 8)
          val bytes = ByteArray(len)
          dis.readFully(bytes)
          tokens.add(bytes.toString(Charsets.UTF_8))
        }
        return WhisperTokenizer(tokens.toTypedArray())
      }
    }
  }
}

/** Computes Whisper Slaney log-mel spectrograms (`[1, nMels, nFrames]`) matching HF / TFLite exports. */
internal class WhisperMelExtractor(val nMels: Int = 128, val nFrames: Int = 3_000) {
  private val nFreqs = N_FFT / 2 + 1 // 201
  private val filterbank = buildSlaneyMelFilterbank(nMels)
  private val hannWindow =
    DoubleArray(N_FFT) { n -> 0.5 * (1.0 - cos(2.0 * PI * n.toDouble() / N_FFT.toDouble())) }
  private val cosTable =
    Array(nFreqs) { k ->
      DoubleArray(N_FFT) { n -> cos(2.0 * PI * k.toDouble() * n.toDouble() / N_FFT.toDouble()) }
    }
  private val sinTable =
    Array(nFreqs) { k ->
      DoubleArray(N_FFT) { n -> -sin(2.0 * PI * k.toDouble() * n.toDouble() / N_FFT.toDouble()) }
    }

  private val directBuffer: ByteBuffer =
    ByteBuffer.allocateDirect(nMels * nFrames * 4).order(ByteOrder.nativeOrder())
  private val melScratch = FloatArray(nMels * nFrames)
  private val powerFrame = FloatArray(nFreqs)
  private val windowedFrame = DoubleArray(N_FFT)

  fun extractDirectBuffer(pcm: FloatArray): ByteBuffer {
    val floats = extractFloatArray(pcm)
    directBuffer.clear()
    directBuffer.asFloatBuffer().put(floats)
    directBuffer.rewind()
    return directBuffer
  }

  fun extractFloatArray(pcm: FloatArray): FloatArray {
    val targetSamples = nFrames * HOP_LENGTH
    val clippedCount = minOf(pcm.size, targetSamples)
    val padRadius = N_FFT / 2 // 200
    val paddedLen = targetSamples + N_FFT

    // Sample helper implementing np.pad(pcm_padded_to_target, (200, 200), mode="reflect").
    fun paddedSample(idx: Int): Double {
      val reflected =
        when {
          idx < padRadius -> padRadius - idx
          idx >= padRadius + targetSamples -> {
            val over = idx - (padRadius + targetSamples - 1)
            targetSamples - 1 - over
          }
          else -> idx - padRadius
        }
      return if (reflected in 0 until clippedCount) pcm[reflected].toDouble() else 0.0
    }

    // Active frames stop once every sample in [frameStart .. frameStart + N_FFT) is beyond active signal.
    val activeFrameLimit =
      if (clippedCount == 0) 0
      else minOf(nFrames, ((padRadius + clippedCount + N_FFT) / HOP_LENGTH) + 1)

    var maxLog = -10.0f
    val silenceLog = -10.0f

    for (frameIdx in 0 until activeFrameLimit) {
      val base = frameIdx * HOP_LENGTH
      if (base + N_FFT > paddedLen) break
      for (n in 0 until N_FFT) {
        windowedFrame[n] = paddedSample(base + n) * hannWindow[n]
      }
      for (k in 0 until nFreqs) {
        val cRow = cosTable[k]
        val sRow = sinTable[k]
        var re = 0.0
        var im = 0.0
        for (n in 0 until N_FFT) {
          val x = windowedFrame[n]
          re += x * cRow[n]
          im += x * sRow[n]
        }
        powerFrame[k] = (re * re + im * im).toFloat()
      }
      for (m in 0 until nMels) {
        val fbRow = filterbank[m]
        var sum = 0.0f
        for (k in 0 until nFreqs) {
          sum += fbRow[k] * powerFrame[k]
        }
        val clamped = if (sum > 1e-10f) sum else 1e-10f
        val logVal = log10(clamped.toDouble()).toFloat()
        melScratch[m * nFrames + frameIdx] = logVal
        if (logVal > maxLog) maxLog = logVal
      }
    }

    for (m in 0 until nMels) {
      val rowOffset = m * nFrames
      for (frameIdx in activeFrameLimit until nFrames) {
        melScratch[rowOffset + frameIdx] = silenceLog
      }
    }

    val minFloor = maxLog - 8.0f
    for (i in melScratch.indices) {
      val v = maxOf(melScratch[i], minFloor)
      melScratch[i] = (v + 4.0f) / 4.0f
    }
    return melScratch
  }

  companion object {
    private const val SAMPLE_RATE_HZ = 16_000
    private const val N_FFT = 400
    private const val HOP_LENGTH = 160

    internal fun hzToMelSlaney(freqHz: Double): Double {
      val fSp = 200.0 / 3.0
      val minLogHz = 1000.0
      val minLogMel = minLogHz / fSp
      val logStep = ln(6.4) / 27.0
      return if (freqHz >= minLogHz) {
        minLogMel + ln(maxOf(freqHz, 1e-10) / minLogHz) / logStep
      } else {
        freqHz / fSp
      }
    }

    internal fun melToHzSlaney(mel: Double): Double {
      val fSp = 200.0 / 3.0
      val minLogHz = 1000.0
      val minLogMel = minLogHz / fSp
      val logStep = ln(6.4) / 27.0
      return if (mel >= minLogMel) {
        minLogHz * exp(logStep * (mel - minLogMel))
      } else {
        mel * fSp
      }
    }

    internal fun buildSlaneyMelFilterbank(nMels: Int): Array<FloatArray> {
      val nFreqs = N_FFT / 2 + 1
      val fftFreqs = DoubleArray(nFreqs) { i -> (SAMPLE_RATE_HZ / 2.0) * i / (nFreqs - 1) }
      val melMin = hzToMelSlaney(0.0)
      val melMax = hzToMelSlaney(SAMPLE_RATE_HZ / 2.0)
      val hzPts =
        DoubleArray(nMels + 2) { i ->
          val m = melMin + (melMax - melMin) * i / (nMels + 1)
          melToHzSlaney(m)
        }
      return Array(nMels) { m ->
        val lower = hzPts[m]
        val center = hzPts[m + 1]
        val upper = hzPts[m + 2]
        val enorm = 2.0 / (upper - lower)
        val cMinusL = maxOf(center - lower, 1e-10)
        val uMinusC = maxOf(upper - center, 1e-10)
        FloatArray(nFreqs) { k ->
          val f = fftFreqs[k]
          val left = (f - lower) / cMinusL
          val right = (upper - f) / uMinusC
          val tri = maxOf(0.0, minOf(left, right))
          (tri * enorm).toFloat()
        }
      }
    }
  }
}
