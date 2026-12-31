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

import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import com.google.gson.JsonParser
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriberResult
import com.google.mediapipe.tasks.core.Delegate
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

private const val TAG = "AGNemotronTfliteAsr"

/**
 * Companion files resolved in the same model directory for split LiteRT
 * `nvidia/nemotron-3.5-asr-streaming-0.6b` exports.
 */
internal data class NemotronModelFiles(
  val conformerFile: File,
  val melFile: File,
  val preFile: File,
  val decoderFile: File,
  val tokenizerFile: File,
  val processorConfigFile: File?,
) {
  companion object {
    const val FILE_MEL = "nemotron_asr_mel.tflite"
    const val FILE_PRE = "nemotron_asr_pre.tflite"
    val DECODER_CANDIDATES =
      listOf("nemotron_asr_decoder_i8.tflite", "nemotron_asr_decoder_f32.tflite")
    const val FILE_TOKENIZER = "tokenizer.json"
    const val FILE_PROCESSOR_CONFIG = "processor_config.json"

    fun resolveFromConformer(conformerFile: File): NemotronModelFiles {
      val dir =
        requireNotNull(conformerFile.parentFile) {
          "Missing parent directory for ${conformerFile.absolutePath}"
        }
      val mel = File(dir, FILE_MEL)
      require(mel.isFile && mel.length() > 0L) { "Missing ${mel.name} in ${dir.absolutePath}" }
      val pre = File(dir, FILE_PRE)
      require(pre.isFile && pre.length() > 0L) { "Missing ${pre.name} in ${dir.absolutePath}" }
      val decoder =
        DECODER_CANDIDATES.map { File(dir, it) }.firstOrNull { it.isFile && it.length() > 0L }
          ?: throw IllegalStateException(
            "Missing Nemotron decoder file (${DECODER_CANDIDATES.joinToString()}) in ${dir.absolutePath}"
          )
      val tokenizer = File(dir, FILE_TOKENIZER)
      require(tokenizer.isFile && tokenizer.length() > 0L) {
        "Missing ${tokenizer.name} in ${dir.absolutePath}"
      }
      val procConfig = File(dir, FILE_PROCESSOR_CONFIG).takeIf { it.isFile && it.length() > 0L }
      return NemotronModelFiles(
        conformerFile = conformerFile,
        melFile = mel,
        preFile = pre,
        decoderFile = decoder,
        tokenizerFile = tokenizer,
        processorConfigFile = procConfig,
      )
    }
  }
}

/**
 * Decodes Nemotron RNN-T token IDs using HuggingFace `tokenizer.json` BPE vocab + special tokens +
 * Metaspace (`▁`) reconstruction matching `rnnt_text.py`.
 */
internal class NemotronTokenizer(
  private val idToPiece: Map<Int, String>,
  private val specialIds: Set<Int>,
  val blankTokenId: Int = DEFAULT_BLANK_ID,
) {
  /** Maps language special token IDs (e.g. `518 -> "de-DE"`) present in `tokenizer.json`. */
  val languageTagByTokenId: Map<Int, String>

  /** Maps language special token IDs to normalized ISO 639-1 base codes (e.g. `518 -> "de"`). */
  val languageBaseByTokenId: Map<Int, String>

  init {
    val tags = HashMap<Int, String>(48)
    val bases = HashMap<Int, String>(48)
    for ((id, piece) in idToPiece) {
      if (id == blankTokenId) continue
      val match = LANGUAGE_TOKEN_REGEX.matchEntire(piece) ?: continue
      val inner = match.groupValues[1]
      if (inner.lowercase(Locale.ROOT) in NON_LANGUAGE_SPECIAL_TOKENS) continue
      if (id !in specialIds && '-' !in inner) continue
      val normalizedTag = normalizeTag(inner)
      val base = normalizeLanguageBase(normalizedTag)
      if (base.isNotEmpty()) {
        tags[id] = normalizedTag
        bases[id] = base
      }
    }
    languageTagByTokenId = tags
    languageBaseByTokenId = bases
  }

  /**
   * Partitions this tokenizer's `<lang>` special tokens into `(allowedIds, disallowedIds)` matching
   * [candidateLanguageCodes] by base ISO 639-1 code. Returns empty sets when none of the
   * candidates map to a `<lang>` token in this tokenizer so callers never mask everything out.
   */
  fun resolveCandidateLanguageTokens(candidateLanguageCodes: List<String>): Pair<Set<Int>, Set<Int>> {
    if (candidateLanguageCodes.isEmpty() || languageBaseByTokenId.isEmpty()) {
      return emptySet<Int>() to emptySet<Int>()
    }
    val allowedBases =
      candidateLanguageCodes.map(::normalizeLanguageBase).filter { it.isNotEmpty() }.toSet()
    if (allowedBases.isEmpty()) return emptySet<Int>() to emptySet<Int>()
    val allowed = HashSet<Int>(8)
    val disallowed = HashSet<Int>(languageBaseByTokenId.size)
    for ((tokenId, base) in languageBaseByTokenId) {
      if (base in allowedBases) {
        allowed.add(tokenId)
      } else {
        disallowed.add(tokenId)
      }
    }
    if (allowed.isEmpty()) return emptySet<Int>() to emptySet<Int>()
    return allowed to disallowed
  }

  fun isSpecialToken(tokenId: Int): Boolean = tokenId == blankTokenId || tokenId in specialIds

  fun pieceOrNull(tokenId: Int): String? = idToPiece[tokenId]

  fun decode(tokenIds: List<Int>): String {
    if (tokenIds.isEmpty()) return ""
    val out = StringBuilder()
    val pendingBytes = ByteArrayOutputStream()

    fun flushBytes() {
      if (pendingBytes.size() > 0) {
        out.append(String(pendingBytes.toByteArray(), Charsets.UTF_8))
        pendingBytes.reset()
      }
    }

    for (id in tokenIds) {
      if (id == blankTokenId || id in specialIds) continue
      val piece = idToPiece[id] ?: continue
      val byteVal = parseByteFallbackToken(piece)
      if (byteVal != null) {
        pendingBytes.write(byteVal)
        continue
      }
      flushBytes()
      out.append(piece.replace('\u2581', ' '))
    }
    flushBytes()
    return MULTISPACE_REGEX.replace(out.toString().trim(), " ")
  }

  companion object {
    const val DEFAULT_BLANK_ID = 13_087
    private val MULTISPACE_REGEX = Regex("\\s{2,}")
    private val LANGUAGE_TOKEN_REGEX = Regex("^<([A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,4})?)>$")
    private val NON_LANGUAGE_SPECIAL_TOKENS =
      setOf("unk", "pad", "blank", "blk", "bos", "eos", "s")

    fun normalizeLanguageBase(code: String?): String {
      if (code.isNullOrBlank()) return ""
      val trimmed = code.trim().removePrefix("<").removeSuffix(">").trim().replace('_', '-')
      if (trimmed.isEmpty() || AsrDefaults.isAutoDetectLanguageCode(trimmed)) return ""
      val rawPrimary =
        Locale.forLanguageTag(trimmed).language.lowercase(Locale.ROOT).ifEmpty {
          trimmed.substringBefore('-').lowercase(Locale.ROOT)
        }
      return when (rawPrimary) {
        "cmn" -> "zh"
        "iw" -> "he"
        "in" -> "id"
        "ji" -> "yi"
        else -> rawPrimary
      }
    }

    private fun normalizeTag(inner: String): String {
      val parts = inner.trim().replace('_', '-').split('-')
      if (parts.isEmpty()) return inner
      val lang = parts[0].lowercase(Locale.ROOT)
      return if (parts.size >= 2 && parts[1].isNotEmpty()) {
        "$lang-${parts[1].uppercase(Locale.ROOT)}"
      } else {
        lang
      }
    }

    private fun parseByteFallbackToken(piece: String): Int? {
      if (piece.length != 6 || !piece.startsWith("<0x") || !piece.endsWith(">")) return null
      return piece.substring(3, 5).toIntOrNull(16)
    }

    fun fromFile(tokenizerFile: File): NemotronTokenizer =
      fromJson(tokenizerFile.readText(Charsets.UTF_8))

    fun fromJson(jsonText: String): NemotronTokenizer {
      val root = JsonParser.parseString(jsonText).asJsonObject
      val idToPiece = HashMap<Int, String>(16_384)
      val specialIds = HashSet<Int>()

      val vocabObj = root.getAsJsonObject("model")?.getAsJsonObject("vocab")
      var blankId = DEFAULT_BLANK_ID
      if (vocabObj != null) {
        for ((piece, idElem) in vocabObj.entrySet()) {
          val id = idElem.asInt
          idToPiece[id] = piece
          if (piece == "<blank>" || piece == "<blk>") {
            blankId = id
          }
        }
      }

      root.getAsJsonArray("added_tokens")?.forEach { elem ->
        if (!elem.isJsonObject) return@forEach
        val obj = elem.asJsonObject
        val id = obj.get("id")?.asInt ?: return@forEach
        val content = obj.get("content")?.asString ?: return@forEach
        val isSpecial = obj.get("special")?.asBoolean == true
        if (!idToPiece.containsKey(id)) {
          idToPiece[id] = content
        }
        if (isSpecial) {
          specialIds.add(id)
        }
        if (content == "<blank>") {
          blankId = id
        }
      }

      // The 13,088-logit joint head treats index V - 1 (13,087) as RNN-T blank in the LiteRT export.
      if (idToPiece[DEFAULT_BLANK_ID] == "<pad>" && !vocabObj.hasKey("<blank>")) {
        blankId = DEFAULT_BLANK_ID
      }
      return NemotronTokenizer(
        idToPiece = idToPiece,
        specialIds = specialIds,
        blankTokenId = blankId,
      )
    }

    private fun com.google.gson.JsonObject?.hasKey(key: String): Boolean =
      this != null && has(key)
  }
}

/**
 * Resolves `processor_config.json` `prompt_dictionary` IDs into Nemotron `one_hot[1, numPrompts]`
 * indices for auto-detect (`101`) and forced language decoding (`de-DE=9`, `en-US=0`, etc.).
 */
internal class NemotronPromptConfig(
  promptDictionary: Map<String, Int>,
  val numPrompts: Int = DEFAULT_NUM_PROMPTS,
  val autoPromptId: Int = DEFAULT_AUTO_PROMPT_ID,
) {
  private val normalizedPrompts: Map<String, Int> =
    HashMap<String, Int>(promptDictionary.size * 2).apply {
      for ((key, value) in promptDictionary) {
        if (value in 0 until numPrompts) {
          put(key.trim().replace('_', '-').lowercase(Locale.ROOT), value)
        }
      }
    }

  fun resolvePromptId(languageCode: String?): Int {
    if (AsrDefaults.isAutoDetectLanguageCode(languageCode)) {
      return normalizedPrompts["auto"] ?: autoPromptId
    }
    val raw = languageCode!!.trim().replace('_', '-')
    val lower = raw.lowercase(Locale.ROOT)
    normalizedPrompts[lower]?.let { return it }

    // Try condensed form (`enGB`, `esES`) and normalized BCP-47 tags.
    val condensed = lower.replace("-", "")
    normalizedPrompts[condensed]?.let { return it }

    val locale = Locale.forLanguageTag(raw)
    val base =
      when (val lang = locale.language.lowercase(Locale.ROOT)) {
        "cmn" -> "zh"
        "iw" -> "he"
        "in" -> "id"
        "ji" -> "yi"
        else -> lang
      }
    val country = locale.country.uppercase(Locale.ROOT)
    val candidates = buildList {
      if (country.isNotEmpty()) {
        add("$base-${country.lowercase(Locale.ROOT)}")
        add("$base-${country.lowercase(Locale.ROOT)}" + country.lowercase(Locale.ROOT))
      }
      when (base) {
        "zh" -> {
          val script = locale.script.lowercase(Locale.ROOT)
          if (script == "hant" || country in setOf("TW", "HK", "MO")) {
            add("zh-tw")
          } else {
            add("zh-cn")
          }
        }
        "he" -> add("he-il")
        "ja" -> add("ja-jp")
        "vi" -> add("vi-vn")
        "th" -> add("th-th")
        "id" -> add("id-id")
        "ms" -> add("ms-my")
        "tr" -> add("tr-tr")
        "uk" -> add("uk-ua")
        "ar" -> add("ar-ar")
        "en" -> add("en-us")
        "pt" -> add("pt-pt")
      }
      add(base)
    }
    for (candidate in candidates) {
      normalizedPrompts[candidate]?.let { return it }
    }
    return normalizedPrompts["auto"] ?: autoPromptId
  }

  fun buildOneHot(languageCode: String?): FloatArray {
    val oneHot = FloatArray(numPrompts)
    val promptId = resolvePromptId(languageCode).coerceIn(0, numPrompts - 1)
    oneHot[promptId] = 1.0f
    return oneHot
  }

  companion object {
    const val DEFAULT_NUM_PROMPTS = 128
    const val DEFAULT_AUTO_PROMPT_ID = 101

    private val BUILT_IN_PROMPTS: Map<String, Int> =
      mapOf(
        "en" to 0,
        "en-US" to 0,
        "en-GB" to 1,
        "es-ES" to 2,
        "es" to 3,
        "es-US" to 3,
        "zh-CN" to 4,
        "zh-TW" to 5,
        "hi" to 6,
        "hi-IN" to 6,
        "ar" to 7,
        "ar-AR" to 7,
        "fr" to 8,
        "fr-FR" to 8,
        "de" to 9,
        "de-DE" to 9,
        "ja-JP" to 10,
        "ru" to 11,
        "ru-RU" to 11,
        "pt-BR" to 12,
        "pt" to 13,
        "pt-PT" to 13,
        "ko" to 14,
        "ko-KR" to 14,
        "it" to 15,
        "it-IT" to 15,
        "nl" to 16,
        "nl-NL" to 16,
        "pl" to 17,
        "pl-PL" to 17,
        "tr" to 18,
        "tr-TR" to 18,
        "uk" to 19,
        "uk-UA" to 19,
        "ro" to 20,
        "ro-RO" to 20,
        "el" to 21,
        "el-GR" to 21,
        "cs" to 22,
        "cs-CZ" to 22,
        "hu" to 23,
        "hu-HU" to 23,
        "sv" to 24,
        "sv-SE" to 24,
        "da" to 25,
        "da-DK" to 25,
        "fi" to 26,
        "fi-FI" to 26,
        "no" to 27,
        "no-NO" to 27,
        "sk" to 28,
        "sk-SK" to 28,
        "hr" to 29,
        "hr-HR" to 29,
        "bg" to 30,
        "bg-BG" to 30,
        "lt" to 31,
        "lt-LT" to 31,
        "th-TH" to 32,
        "vi-VN" to 33,
        "et" to 60,
        "et-EE" to 60,
        "lv" to 61,
        "lv-LV" to 61,
        "sl" to 62,
        "sl-SI" to 62,
        "he-IL" to 64,
        "fr-CA" to 100,
        "auto" to DEFAULT_AUTO_PROMPT_ID,
        "mt-MT" to 102,
        "nb" to 103,
        "nb-NO" to 103,
        "nn" to 104,
        "nn-NO" to 104,
      )

    fun default(): NemotronPromptConfig = NemotronPromptConfig(BUILT_IN_PROMPTS)

    fun fromFile(configFile: File?): NemotronPromptConfig {
      if (configFile == null || !configFile.isFile) return default()
      return fromJson(configFile.readText(Charsets.UTF_8))
    }

    fun fromJson(jsonText: String): NemotronPromptConfig {
      val root = JsonParser.parseString(jsonText).asJsonObject
      val numPrompts = root.get("num_prompts")?.asInt ?: DEFAULT_NUM_PROMPTS
      val dictObj = root.getAsJsonObject("prompt_dictionary") ?: return default()
      val parsed = HashMap<String, Int>(dictObj.size())
      for ((key, value) in dictObj.entrySet()) {
        parsed[key] = value.asInt
      }
      val autoId = parsed["auto"] ?: DEFAULT_AUTO_PROMPT_ID
      return NemotronPromptConfig(
        promptDictionary = parsed,
        numPrompts = numPrompts,
        autoPromptId = autoId,
      )
    }
  }
}

/** Outputs of one subsampling (`pre_first` or `pre`) step for a single streaming chunk. */
internal data class NemotronPreResult(
  val embeds: FloatArray,
  val cache0: FloatArray,
  val cache1: FloatArray,
  val cache2: FloatArray,
)

/** Outputs of one decoder prediction network (`predict`) step. */
internal data class NemotronPredictResult(
  val decOut: FloatArray,
  val hOut: FloatArray,
  val cOut: FloatArray,
)

/**
 * Abstraction over the split Nemotron streaming graphs (`mel`, `pre`, `conformer`, `decoder`),
 * enabling pure-JVM unit tests without native LiteRT JNI libraries.
 */
internal interface NemotronStreamingBackend : AutoCloseable {
  val firstChunkSamples: Int
  val nextChunkSamples: Int
  val firstMelFrames: Int
  val nextMelFrames: Int
  val chunkFrames: Int
  val kvSlots: Int
  val kvWindow: Int
  val numPrompts: Int
  val vocabSize: Int
  val encDim: Int
  val decStateSize: Int
  val kCacheElems: Int
  val vCacheElems: Int
  val convCacheElems: Int
  val preCache0Elems: Int
  val preCache1Elems: Int
  val preCache2Elems: Int

  fun runMelFirst(pcm: FloatArray): FloatArray

  fun runMelNext(pcm: FloatArray): FloatArray

  fun runPreFirst(mel: FloatArray): NemotronPreResult

  fun runPreNext(
    mel: FloatArray,
    cache0: FloatArray,
    cache1: FloatArray,
    cache2: FloatArray,
  ): NemotronPreResult

  fun resetConformerCaches()

  fun supportsConformerCacheSnapshotting(): Boolean = false

  fun snapshotConformerCaches(): NemotronConformerCacheSnapshot? = null

  fun restoreConformerCaches(snapshot: NemotronConformerCacheSnapshot) {}

  fun runConformerChunk(embeds: FloatArray, negMask: FloatArray, oneHot: FloatArray): FloatArray

  fun runPredict(tokenId: Int, h: FloatArray, c: FloatArray): NemotronPredictResult

  fun runJoint(decOut: FloatArray, encFrame: FloatArray): FloatArray

  override fun close() {}
}


/** Stateful conformer execution contract allowing GPU -> CPU fallback with cache continuity. */
internal interface NemotronConformerRunner : AutoCloseable {
  val chunkFrames: Int
  val kvWindow: Int
  val numPrompts: Int
  val encDim: Int
  val kCacheElems: Int
  val vCacheElems: Int
  val convCacheElems: Int

  fun resetCaches()

  fun restoreCaches(kCache: FloatArray, vCache: FloatArray, convCache: FloatArray)

  /** Returns the caches holding pre-chunk inputs in case a GPU step must be retried on CPU. */
  fun snapshotInputCaches(): Triple<FloatArray, FloatArray, FloatArray>?

  fun runChunk(embeds: FloatArray, negMask: FloatArray, oneHot: FloatArray): FloatArray

  override fun close() {}
}

internal data class NemotronConformerCacheSnapshot(
  val kCache: FloatArray,
  val vCache: FloatArray,
  val convCache: FloatArray,
)

/**
 * Wraps a GPU [NemotronConformerRunner] and automatically transitions to a CPU
 * [NemotronConformerRunner] if GPU initialization, warm-up, or runtime execution fails or emits
 * non-finite encoder values.
 */
internal class FallbackNemotronConformerRunner(
  primary: NemotronConformerRunner,
  private val fallbackFactory: () -> NemotronConformerRunner,
) : NemotronConformerRunner {
  private val lock = Any()
  @Volatile private var activeRunner: NemotronConformerRunner = primary
  @Volatile private var fallenBack = false

  val isUsingFallback: Boolean
    get() = fallenBack

  override val chunkFrames: Int
    get() = activeRunner.chunkFrames

  override val kvWindow: Int
    get() = activeRunner.kvWindow

  override val numPrompts: Int
    get() = activeRunner.numPrompts

  override val encDim: Int
    get() = activeRunner.encDim

  override val kCacheElems: Int
    get() = activeRunner.kCacheElems

  override val vCacheElems: Int
    get() = activeRunner.vCacheElems

  override val convCacheElems: Int
    get() = activeRunner.convCacheElems

  override fun resetCaches() {
    synchronized(lock) { activeRunner.resetCaches() }
  }

  override fun restoreCaches(kCache: FloatArray, vCache: FloatArray, convCache: FloatArray) {
    synchronized(lock) { activeRunner.restoreCaches(kCache, vCache, convCache) }
  }

  override fun snapshotInputCaches(): Triple<FloatArray, FloatArray, FloatArray>? =
    synchronized(lock) { activeRunner.snapshotInputCaches() }

  override fun runChunk(embeds: FloatArray, negMask: FloatArray, oneHot: FloatArray): FloatArray =
    synchronized(lock) {
      val current = activeRunner
      val preStepCaches =
        if (!fallenBack) runCatching { current.snapshotInputCaches() }.getOrNull() else null
      try {
        val enc = current.runChunk(embeds, negMask, oneHot)
        checkFloatArrayFinite(enc, "conformer enc_proj")
        enc
      } catch (t: Throwable) {
        if (fallenBack) throw t
        val fallback = switchToFallbackLocked(current, t, preStepCaches)
        val fallbackEnc = fallback.runChunk(embeds, negMask, oneHot)
        checkFloatArrayFinite(fallbackEnc, "CPU fallback conformer enc_proj")
        fallbackEnc
      }
    }

  override fun close() {
    synchronized(lock) { runCatching { activeRunner.close() } }
  }

  private fun switchToFallbackLocked(
    failedRunner: NemotronConformerRunner,
    cause: Throwable,
    preStepCaches: Triple<FloatArray, FloatArray, FloatArray>?,
  ): NemotronConformerRunner {
    runCatching { Log.w(TAG, "Nemotron GPU conformer failed; falling back to CPU", cause) }
    val fallback = fallbackFactory()
    if (preStepCaches != null) {
      fallback.restoreCaches(preStepCaches.first, preStepCaches.second, preStepCaches.third)
    } else {
      fallback.resetCaches()
    }
    activeRunner = fallback
    fallenBack = true
    runCatching { failedRunner.close() }
    return fallback
  }
}

private data class ConformerBinding(
  val signatureKey: String,
  val inX: String,
  val inMask: String,
  val inK: String,
  val inV: String,
  val inConv: String,
  val inOneHot: String,
  val outEnc: String,
  val outK: String,
  val outV: String,
  val outConv: String,
  val xDtype: Int,
  val maskDtype: Int,
  val kDtype: Int,
  val vDtype: Int,
  val convDtype: Int,
  val oneHotDtype: Int,
  val encDtype: Int,
  val kOutDtype: Int,
  val vOutDtype: Int,
  val convOutDtype: Int,
  val chunkFrames: Int,
  val kvWindow: Int,
  val numPrompts: Int,
  val encDim: Int,
  val kCacheElems: Int,
  val vCacheElems: Int,
  val convCacheElems: Int,
) {
  companion object {
    private const val CONFORMER_HIDDEN = 1_024
    private const val CONFORMER_ENC_DIM = 640
    private const val DEFAULT_Q_FRAMES = 4

    fun resolve(conformerFile: File): ConformerBinding {
      val detailsMap =
        TfliteSignatureReader.readSignatureDetails(conformerFile)
          ?: throw IllegalStateException("Unable to inspect ${conformerFile.name} signatures")
      val sig =
        detailsMap.entries
          .firstOrNull { it.key.equals("conformer", ignoreCase = true) }
          ?.value
          ?: detailsMap.values.firstOrNull()
          ?: throw IllegalStateException("Missing conformer signature in ${conformerFile.name}")

      fun elemCount(spec: TfliteTensorDetails): Int =
        if (spec.shape.isEmpty()) 0 else spec.shape.fold(1) { acc, d -> acc * d }

      fun pickInput(names: List<String>, targetElems: Int?, fallbackPredicate: ((TfliteTensorDetails, Set<String>) -> Boolean)? = null, exclude: Set<String> = emptySet()): TfliteTensorDetails {
        for (candidateName in names) {
          sig.inputs.firstOrNull {
            it.name == candidateName &&
              it.name !in exclude &&
              (targetElems == null || elemCount(it) == targetElems)
          }?.let { return it }
        }
        if (targetElems != null) {
          val matches = sig.inputs.filter { it.name !in exclude && elemCount(it) == targetElems }
          if (matches.size == 1) return matches.first()
        }
        if (fallbackPredicate != null) {
          sig.inputs.firstOrNull { it.name !in exclude && fallbackPredicate(it, exclude) }?.let {
            return it
          }
        }
        throw IllegalStateException(
          "Unable to resolve Nemotron conformer input (${names.firstOrNull()}) in ${sig.inputs.map { it.name }}"
        )
      }

      val xSpec = pickInput(listOf("x", "embeds", "args_0"), DEFAULT_Q_FRAMES * CONFORMER_HIDDEN)
      val qFrames = (elemCount(xSpec) / CONFORMER_HIDDEN).coerceAtLeast(1)

      val maxElems = sig.inputs.maxOfOrNull { elemCount(it) } ?: 0
      val largestInputs = sig.inputs.filter { elemCount(it) == maxElems }.sortedBy { positionalIndex(it.name) }
      val kSpec =
        sig.inputs.firstOrNull { it.name in setOf("k_cache", "key_cache", "k_cache_in") && elemCount(it) == maxElems }
          ?: largestInputs.getOrNull(0)
          ?: error("Missing k_cache input in ${conformerFile.name}")
      val vSpec =
        sig.inputs.firstOrNull { it.name != kSpec.name && it.name in setOf("v_cache", "value_cache", "v_cache_in") && elemCount(it) == maxElems }
          ?: largestInputs.firstOrNull { it.name != kSpec.name }
          ?: error("Missing v_cache input in ${conformerFile.name}")

      val taken = mutableSetOf(xSpec.name, kSpec.name, vSpec.name)
      val convSpec =
        pickInput(
          names = listOf("conv_cache", "conv_cache_in"),
          targetElems = null,
          fallbackPredicate = { spec, excl -> spec.name !in excl && elemCount(spec) % CONFORMER_HIDDEN == 0 },
          exclude = taken,
        )
      taken.add(convSpec.name)
      val oneHotSpec =
        pickInput(
          names = listOf("one_hot", "prompt_one_hot", "lang_one_hot"),
          targetElems = null,
          fallbackPredicate = { spec, excl -> spec.name !in excl && elemCount(spec) == 128 },
          exclude = taken,
        )
      taken.add(oneHotSpec.name)
      val maskSpec =
        pickInput(
          names = listOf("neg_mask", "mask", "attn_mask"),
          targetElems = null,
          fallbackPredicate = { spec, excl -> spec.name !in excl },
          exclude = taken,
        )

      val encSpec =
        sig.outputs.firstOrNull {
          it.name in setOf("enc_proj", "enc", "output_0") && elemCount(it) == qFrames * CONFORMER_ENC_DIM
        }
          ?: sig.outputs.firstOrNull { elemCount(it) == qFrames * CONFORMER_ENC_DIM }
          ?: error("Missing enc_proj output in ${conformerFile.name}")
      val kvOutElems = elemCount(kSpec)
      val largestOutputs = sig.outputs.filter { elemCount(it) == kvOutElems }.sortedBy { positionalIndex(it.name) }
      val kOutSpec =
        sig.outputs.firstOrNull { it.name in setOf("k_out", "k_cache_out", "new_k_cache") && elemCount(it) == kvOutElems }
          ?: largestOutputs.getOrNull(0)
          ?: error("Missing k_out output in ${conformerFile.name}")
      val vOutSpec =
        sig.outputs.firstOrNull { it.name != kOutSpec.name && it.name in setOf("v_out", "v_cache_out", "new_v_cache") && elemCount(it) == kvOutElems }
          ?: largestOutputs.firstOrNull { it.name != kOutSpec.name }
          ?: error("Missing v_out output in ${conformerFile.name}")
      val convOutElems = elemCount(convSpec)
      val convOutSpec =
        sig.outputs.firstOrNull { it.name in setOf("conv_out", "conv_cache_out", "new_conv_cache") && elemCount(it) == convOutElems }
          ?: sig.outputs.firstOrNull { it.name != encSpec.name && it.name != kOutSpec.name && it.name != vOutSpec.name && elemCount(it) == convOutElems }
          ?: error("Missing conv_out output in ${conformerFile.name}")

      return ConformerBinding(
        signatureKey = sig.signatureKey,
        inX = xSpec.name,
        inMask = maskSpec.name,
        inK = kSpec.name,
        inV = vSpec.name,
        inConv = convSpec.name,
        inOneHot = oneHotSpec.name,
        outEnc = encSpec.name,
        outK = kOutSpec.name,
        outV = vOutSpec.name,
        outConv = convOutSpec.name,
        xDtype = xSpec.dtype,
        maskDtype = maskSpec.dtype,
        kDtype = kSpec.dtype,
        vDtype = vSpec.dtype,
        convDtype = convSpec.dtype,
        oneHotDtype = oneHotSpec.dtype,
        encDtype = encSpec.dtype,
        kOutDtype = kOutSpec.dtype,
        vOutDtype = vOutSpec.dtype,
        convOutDtype = convOutSpec.dtype,
        chunkFrames = qFrames,
        kvWindow = (elemCount(maskSpec) / qFrames).coerceAtLeast(qFrames),
        numPrompts = elemCount(oneHotSpec),
        encDim = CONFORMER_ENC_DIM,
        kCacheElems = elemCount(kSpec),
        vCacheElems = elemCount(vSpec),
        convCacheElems = convOutElems,
      )
    }

    private fun positionalIndex(name: String): Int {
      val idx =
        when {
          name.startsWith("args_") -> name.removePrefix("args_").toIntOrNull()
          name.startsWith("output_") -> name.removePrefix("output_").toIntOrNull()
          else -> null
        }
      return idx ?: Int.MAX_VALUE
    }
  }
}

private class GpuCompiledNemotronConformerRunner private constructor(
  private val env: Environment,
  private val model: CompiledModel,
  private val binding: ConformerBinding,
) : NemotronConformerRunner {
  override val chunkFrames: Int = binding.chunkFrames
  override val kvWindow: Int = binding.kvWindow
  override val numPrompts: Int = binding.numPrompts
  override val encDim: Int = binding.encDim
  override val kCacheElems: Int = binding.kCacheElems
  override val vCacheElems: Int = binding.vCacheElems
  override val convCacheElems: Int = binding.convCacheElems

  private val sig = binding.signatureKey
  private val xBuf = model.createInputBuffer(binding.inX, sig)
  private val maskBuf = model.createInputBuffer(binding.inMask, sig)
  private val kInBuf = model.createInputBuffer(binding.inK, sig)
  private val vInBuf = model.createInputBuffer(binding.inV, sig)
  private val convInBuf = model.createInputBuffer(binding.inConv, sig)
  private val oneHotBuf = model.createInputBuffer(binding.inOneHot, sig)

  private val encOutBuf = model.createOutputBuffer(binding.outEnc, sig)
  private val kOutBuf = model.createOutputBuffer(binding.outK, sig)
  private val vOutBuf = model.createOutputBuffer(binding.outV, sig)
  private val convOutBuf = model.createOutputBuffer(binding.outConv, sig)

  private val inputsMap =
    mapOf(
      binding.inX to xBuf,
      binding.inMask to maskBuf,
      binding.inK to kInBuf,
      binding.inV to vInBuf,
      binding.inConv to convInBuf,
      binding.inOneHot to oneHotBuf,
    )
  private val outputsMap =
    mapOf(
      binding.outEnc to encOutBuf,
      binding.outK to kOutBuf,
      binding.outV to vOutBuf,
      binding.outConv to convOutBuf,
    )

  private val kByteBuf = allocateNativeBuffer(binding.kCacheElems, binding.kDtype)
  private val vByteBuf = allocateNativeBuffer(binding.vCacheElems, binding.vDtype)
  private val convByteBuf = allocateNativeBuffer(binding.convCacheElems, binding.convDtype)
  private val xHalfBuf =
    if (binding.xDtype == TfliteTensorDetails.DTYPE_FLOAT16)
      allocateNativeBuffer(binding.chunkFrames * 1024, TfliteTensorDetails.DTYPE_FLOAT16)
    else null
  private val maskHalfBuf =
    if (binding.maskDtype == TfliteTensorDetails.DTYPE_FLOAT16)
      allocateNativeBuffer(binding.chunkFrames * binding.kvWindow, TfliteTensorDetails.DTYPE_FLOAT16)
    else null
  private val oneHotHalfBuf =
    if (binding.oneHotDtype == TfliteTensorDetails.DTYPE_FLOAT16)
      allocateNativeBuffer(binding.numPrompts, TfliteTensorDetails.DTYPE_FLOAT16)
    else null
  private val encHalfBuf =
    if (binding.encDtype == TfliteTensorDetails.DTYPE_FLOAT16)
      allocateNativeBuffer(binding.chunkFrames * binding.encDim, TfliteTensorDetails.DTYPE_FLOAT16)
    else null

  init {
    resetCaches()
  }

  override fun resetCaches() {
    zeroBuffer(kInBuf, kByteBuf)
    zeroBuffer(vInBuf, vByteBuf)
    zeroBuffer(convInBuf, convByteBuf)
  }

  override fun restoreCaches(kCache: FloatArray, vCache: FloatArray, convCache: FloatArray) {
    writeFloatTensor(kInBuf, binding.kDtype, kCache, kByteBuf)
    writeFloatTensor(vInBuf, binding.vDtype, vCache, vByteBuf)
    writeFloatTensor(convInBuf, binding.convDtype, convCache, convByteBuf)
  }

  override fun snapshotInputCaches(): Triple<FloatArray, FloatArray, FloatArray> {
    return Triple(
      readFloatTensor(kInBuf, binding.kDtype, binding.kCacheElems, kByteBuf),
      readFloatTensor(vInBuf, binding.vDtype, binding.vCacheElems, vByteBuf),
      readFloatTensor(convInBuf, binding.convDtype, binding.convCacheElems, convByteBuf),
    )
  }

  override fun runChunk(embeds: FloatArray, negMask: FloatArray, oneHot: FloatArray): FloatArray {
    writeFloatTensor(xBuf, binding.xDtype, embeds, xHalfBuf)
    writeFloatTensor(maskBuf, binding.maskDtype, negMask, maskHalfBuf)
    writeFloatTensor(oneHotBuf, binding.oneHotDtype, oneHot, oneHotHalfBuf)
    model.run(inputsMap, outputsMap, sig)

    val encOut = readFloatTensor(encOutBuf, binding.encDtype, binding.chunkFrames * binding.encDim, encHalfBuf)
    copyCache(kOutBuf, kInBuf, binding.kOutDtype, binding.kDtype, binding.kCacheElems, kByteBuf)
    copyCache(vOutBuf, vInBuf, binding.vOutDtype, binding.vDtype, binding.vCacheElems, vByteBuf)
    copyCache(convOutBuf, convInBuf, binding.convOutDtype, binding.convDtype, binding.convCacheElems, convByteBuf)
    return encOut
  }

  private fun copyCache(
    src: TensorBuffer,
    dst: TensorBuffer,
    srcDtype: Int,
    dstDtype: Int,
    elems: Int,
    scratch: ByteBuffer,
  ) {
    if (srcDtype == dstDtype) {
      scratch.clear()
      src.read(scratch)
      scratch.rewind()
      dst.write(scratch)
    } else {
      val floats = readFloatTensor(src, srcDtype, elems, null)
      writeFloatTensor(dst, dstDtype, floats, scratch)
    }
  }

  override fun close() {
    runCatching { xBuf.close() }
    runCatching { maskBuf.close() }
    runCatching { kInBuf.close() }
    runCatching { vInBuf.close() }
    runCatching { convInBuf.close() }
    runCatching { oneHotBuf.close() }
    runCatching { encOutBuf.close() }
    runCatching { kOutBuf.close() }
    runCatching { vOutBuf.close() }
    runCatching { convOutBuf.close() }
    runCatching { model.close() }
    runCatching { env.close() }
  }

  companion object {
    fun create(conformerFile: File): GpuCompiledNemotronConformerRunner {
      val binding = ConformerBinding.resolve(conformerFile)
      val env = Environment.create()
      var model: CompiledModel? = null
      var runner: GpuCompiledNemotronConformerRunner? = null
      try {
        check(Accelerator.GPU in env.getAvailableAccelerators()) {
          "LiteRT GPU accelerator is unavailable on this device"
        }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val options =
          CompiledModel.Options(Accelerator.GPU, Accelerator.CPU).apply {
            gpuOptions =
              CompiledModel.GpuOptions(
                precision = CompiledModel.GpuOptions.Precision.FP16,
              )
            cpuOptions = CompiledModel.CpuOptions(threads, null, null)
          }
        model = CompiledModel.create(conformerFile.absolutePath, options, env)
        runner = GpuCompiledNemotronConformerRunner(env = env, model = model, binding = binding)
        // Warm up GPU conformer on zeros + verify finite outputs so faulty GPU delegates fail early.
        val enc =
          runner.runChunk(
            embeds = FloatArray(binding.chunkFrames * 1024),
            negMask = FloatArray(binding.chunkFrames * binding.kvWindow),
            oneHot = FloatArray(binding.numPrompts).apply { this[NemotronPromptConfig.DEFAULT_AUTO_PROMPT_ID] = 1f },
          )
        checkFloatArrayFinite(enc, "GPU warm-up enc_proj")
        runner.resetCaches()
        return runner
      } catch (t: Throwable) {
        if (runner != null) {
          runCatching { runner.close() }
        } else {
          runCatching { model?.close() }
          runCatching { env.close() }
        }
        throw t
      }
    }

    private fun allocateNativeBuffer(elems: Int, dtype: Int): ByteBuffer {
      val elemBytes = if (dtype == TfliteTensorDetails.DTYPE_FLOAT16) 2 else 4
      return ByteBuffer.allocateDirect(elems * elemBytes).order(ByteOrder.nativeOrder())
    }

    private fun zeroBuffer(tensorBuffer: TensorBuffer, scratch: ByteBuffer) {
      scratch.clear()
      for (i in 0 until scratch.capacity()) {
        scratch.put(0)
      }
      scratch.rewind()
      tensorBuffer.write(scratch)
    }

    private fun writeFloatTensor(
      tensorBuffer: TensorBuffer,
      dtype: Int,
      values: FloatArray,
      halfBuf: ByteBuffer?,
    ) {
      if (dtype == TfliteTensorDetails.DTYPE_FLOAT16) {
        val buf =
          (halfBuf ?: ByteBuffer.allocateDirect(values.size * 2).order(ByteOrder.nativeOrder()))
            .apply { clear() }
        val sb = buf.asShortBuffer()
        for (v in values) {
          sb.put(NemotronStreamingTfliteAudioTranscriber.floatToHalfBits(v))
        }
        buf.limit(values.size * 2)
        buf.rewind()
        tensorBuffer.write(buf)
      } else {
        tensorBuffer.writeFloat(values)
      }
    }

    private fun readFloatTensor(
      tensorBuffer: TensorBuffer,
      dtype: Int,
      elems: Int,
      halfBuf: ByteBuffer?,
    ): FloatArray {
      if (dtype == TfliteTensorDetails.DTYPE_FLOAT16) {
        val buf =
          (halfBuf ?: ByteBuffer.allocateDirect(elems * 2).order(ByteOrder.nativeOrder()))
            .apply { clear() }
        tensorBuffer.read(buf)
        buf.rewind()
        val sb = buf.asShortBuffer()
        return FloatArray(elems) { NemotronStreamingTfliteAudioTranscriber.halfBitsToFloat(sb.get()) }
      }
      return tensorBuffer.readFloat()
    }
  }
}

private class CpuInterpreterNemotronConformerRunner private constructor(
  private val interpreter: Interpreter,
  private val binding: ConformerBinding,
) : NemotronConformerRunner {
  override val chunkFrames: Int = binding.chunkFrames
  override val kvWindow: Int = binding.kvWindow
  override val numPrompts: Int = binding.numPrompts
  override val encDim: Int = binding.encDim
  override val kCacheElems: Int = binding.kCacheElems
  override val vCacheElems: Int = binding.vCacheElems
  override val convCacheElems: Int = binding.convCacheElems

  private val sig = binding.signatureKey
  private val xBuf = allocateTensorBuf(binding.chunkFrames * 1024, binding.xDtype)
  private val maskBuf = allocateTensorBuf(binding.chunkFrames * binding.kvWindow, binding.maskDtype)
  private val oneHotBuf = allocateTensorBuf(binding.numPrompts, binding.oneHotDtype)
  private val encBuf = allocateTensorBuf(binding.chunkFrames * binding.encDim, binding.encDtype)
  private var kA = allocateTensorBuf(binding.kCacheElems, binding.kDtype)
  private var kB = allocateTensorBuf(binding.kCacheElems, binding.kDtype)
  private var vA = allocateTensorBuf(binding.vCacheElems, binding.vDtype)
  private var vB = allocateTensorBuf(binding.vCacheElems, binding.vDtype)
  private var convA = allocateTensorBuf(binding.convCacheElems, binding.convDtype)
  private var convB = allocateTensorBuf(binding.convCacheElems, binding.convDtype)
  private var useEvenBuffers = true

  init {
    resetCaches()
  }

  override fun resetCaches() {
    useEvenBuffers = true
    zeroDirectBuffer(kA)
    zeroDirectBuffer(vA)
    zeroDirectBuffer(convA)
  }

  override fun restoreCaches(kCache: FloatArray, vCache: FloatArray, convCache: FloatArray) {
    useEvenBuffers = true
    writeFloatsDirect(kA, binding.kDtype, kCache)
    writeFloatsDirect(vA, binding.vDtype, vCache)
    writeFloatsDirect(convA, binding.convDtype, convCache)
  }

  override fun snapshotInputCaches(): Triple<FloatArray, FloatArray, FloatArray> {
    val curK = if (useEvenBuffers) kA else kB
    val curV = if (useEvenBuffers) vA else vB
    val curConv = if (useEvenBuffers) convA else convB
    return Triple(
      readFloatsDirect(curK, binding.kDtype, binding.kCacheElems),
      readFloatsDirect(curV, binding.vDtype, binding.vCacheElems),
      readFloatsDirect(curConv, binding.convDtype, binding.convCacheElems),
    )
  }

  override fun runChunk(embeds: FloatArray, negMask: FloatArray, oneHot: FloatArray): FloatArray {
    writeFloatsDirect(xBuf, binding.xDtype, embeds)
    writeFloatsDirect(maskBuf, binding.maskDtype, negMask)
    writeFloatsDirect(oneHotBuf, binding.oneHotDtype, oneHot)
    encBuf.clear()

    val kIn = if (useEvenBuffers) kA else kB
    val kOut = if (useEvenBuffers) kB else kA
    val vIn = if (useEvenBuffers) vA else vB
    val vOut = if (useEvenBuffers) vB else vA
    val convIn = if (useEvenBuffers) convA else convB
    val convOut = if (useEvenBuffers) convB else convA
    kOut.clear()
    vOut.clear()
    convOut.clear()

    interpreter.runSignature(
      mapOf(
        binding.inX to xBuf,
        binding.inMask to maskBuf,
        binding.inK to kIn,
        binding.inV to vIn,
        binding.inConv to convIn,
        binding.inOneHot to oneHotBuf,
      ),
      mapOf(
        binding.outEnc to encBuf,
        binding.outK to kOut,
        binding.outV to vOut,
        binding.outConv to convOut,
      ),
      sig,
    )

    if (binding.kDtype != binding.kOutDtype) {
      val tmp = readFloatsDirect(kOut, binding.kOutDtype, binding.kCacheElems)
      writeFloatsDirect(kIn, binding.kDtype, tmp)
    } else if (binding.vDtype != binding.vOutDtype) {
      val tmp = readFloatsDirect(vOut, binding.vOutDtype, binding.vCacheElems)
      writeFloatsDirect(vIn, binding.vDtype, tmp)
    } else if (binding.convDtype != binding.convOutDtype) {
      val tmp = readFloatsDirect(convOut, binding.convOutDtype, binding.convCacheElems)
      writeFloatsDirect(convIn, binding.convDtype, tmp)
    } else {
      useEvenBuffers = !useEvenBuffers
    }

    return readFloatsDirect(encBuf, binding.encDtype, binding.chunkFrames * binding.encDim)
  }

  override fun close() {
    runCatching { interpreter.close() }
  }

  companion object {
    fun create(conformerFile: File): CpuInterpreterNemotronConformerRunner {
      val binding = ConformerBinding.resolve(conformerFile)
      val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
      val options = Interpreter.Options().setNumThreads(threads).setUseXNNPACK(true)
      val interpreter = Interpreter(conformerFile, options)
      try {
        return CpuInterpreterNemotronConformerRunner(interpreter = interpreter, binding = binding)
      } catch (t: Throwable) {
        runCatching { interpreter.close() }
        throw t
      }
    }

    private fun allocateTensorBuf(elems: Int, dtype: Int): ByteBuffer {
      val elemBytes = if (dtype == TfliteTensorDetails.DTYPE_FLOAT16) 2 else 4
      return ByteBuffer.allocateDirect(elems * elemBytes).order(ByteOrder.nativeOrder())
    }

    private fun zeroDirectBuffer(buf: ByteBuffer) {
      buf.clear()
      for (i in 0 until buf.capacity()) {
        buf.put(0)
      }
      buf.rewind()
    }

    private fun writeFloatsDirect(buf: ByteBuffer, dtype: Int, values: FloatArray) {
      buf.clear()
      if (dtype == TfliteTensorDetails.DTYPE_FLOAT16) {
        val sb = buf.asShortBuffer()
        for (v in values) {
          sb.put(NemotronStreamingTfliteAudioTranscriber.floatToHalfBits(v))
        }
      } else {
        buf.asFloatBuffer().put(values)
      }
      buf.rewind()
    }

    private fun readFloatsDirect(buf: ByteBuffer, dtype: Int, elems: Int): FloatArray {
      buf.rewind()
      if (dtype == TfliteTensorDetails.DTYPE_FLOAT16) {
        val sb = buf.asShortBuffer()
        return FloatArray(elems) { NemotronStreamingTfliteAudioTranscriber.halfBitsToFloat(sb.get()) }
      }
      val out = FloatArray(elems)
      buf.asFloatBuffer().get(out)
      return out
    }
  }
}

private class TfliteNemotronStreamingBackend private constructor(
  private val melInterpreter: Interpreter,
  private val preInterpreter: Interpreter,
  private val decoderInterpreter: Interpreter,
  private val conformerRunner: NemotronConformerRunner,
  private val sigMelFirst: String,
  private val inMelFirstPcm: String,
  private val outMelFirstMel: String,
  private val sigMel: String,
  private val inMelPcm: String,
  private val outMelMel: String,
  private val sigPreFirst: String,
  private val inPreFirstMel: String,
  private val outPreFirstEmbeds: String,
  private val outPreFirstCaches: List<String>,
  private val sigPre: String,
  private val inPreMel: String,
  private val inPreCaches: List<String>,
  private val outPreEmbeds: String,
  private val outPreCaches: List<String>,
  private val sigPredict: String,
  private val inPredToken: String,
  private val inPredTokenIsInt64: Boolean,
  private val inPredH: String,
  private val inPredC: String,
  private val outPredDec: String,
  private val outPredH: String,
  private val outPredC: String,
  private val sigJoint: String,
  private val inJointDec: String,
  private val inJointEnc: String,
  private val outJointLogits: String,
  override val firstChunkSamples: Int,
  override val nextChunkSamples: Int,
  override val firstMelFrames: Int,
  override val nextMelFrames: Int,
  override val vocabSize: Int,
  override val decStateSize: Int,
  override val preCache0Elems: Int,
  override val preCache1Elems: Int,
  override val preCache2Elems: Int,
) : NemotronStreamingBackend {

  override val chunkFrames: Int
    get() = conformerRunner.chunkFrames

  override val kvWindow: Int
    get() = conformerRunner.kvWindow

  override val kvSlots: Int
    get() = kvWindow - chunkFrames

  override val numPrompts: Int
    get() = conformerRunner.numPrompts

  override val encDim: Int
    get() = conformerRunner.encDim

  override val kCacheElems: Int
    get() = conformerRunner.kCacheElems

  override val vCacheElems: Int
    get() = conformerRunner.vCacheElems

  override val convCacheElems: Int
    get() = conformerRunner.convCacheElems

  private val melFirstInBuf = directFloatBuffer(firstChunkSamples)
  private val melFirstOutBuf = directFloatBuffer(firstMelFrames * N_MELS)
  private val melNextInBuf = directFloatBuffer(nextChunkSamples)
  private val melNextOutBuf = directFloatBuffer(nextMelFrames * N_MELS)

  private val preFirstInBuf = directFloatBuffer(firstMelFrames * N_MELS)
  private val preFirstEmbOutBuf = directFloatBuffer(chunkFrames * CONFORMER_HIDDEN)
  private val preNextInBuf = directFloatBuffer(nextMelFrames * N_MELS)
  private val preNextEmbOutBuf = directFloatBuffer(chunkFrames * CONFORMER_HIDDEN)
  private val preCache0Buf = directFloatBuffer(preCache0Elems)
  private val preCache1Buf = directFloatBuffer(preCache1Elems)
  private val preCache2Buf = directFloatBuffer(preCache2Elems)
  private val preCache0OutBuf = directFloatBuffer(preCache0Elems)
  private val preCache1OutBuf = directFloatBuffer(preCache1Elems)
  private val preCache2OutBuf = directFloatBuffer(preCache2Elems)

  private val predTokenBuf =
    ByteBuffer.allocateDirect(if (inPredTokenIsInt64) 8 else 4).order(ByteOrder.nativeOrder())
  private val predHBuf = directFloatBuffer(decStateSize)
  private val predCBuf = directFloatBuffer(decStateSize)
  private val predDecOutBuf = directFloatBuffer(encDim)
  private val predHOutBuf = directFloatBuffer(decStateSize)
  private val predCOutBuf = directFloatBuffer(decStateSize)

  private val jointDecBuf = directFloatBuffer(encDim)
  private val jointEncBuf = directFloatBuffer(encDim)
  private val jointLogitsOutBuf = directFloatBuffer(vocabSize)

  override fun runMelFirst(pcm: FloatArray): FloatArray {
    melFirstInBuf.clear()
    melFirstInBuf.asFloatBuffer().put(pcm, 0, firstChunkSamples)
    melFirstInBuf.rewind()
    melFirstOutBuf.clear()
    melInterpreter.runSignature(
      mapOf(inMelFirstPcm to melFirstInBuf),
      mapOf(outMelFirstMel to melFirstOutBuf),
      sigMelFirst,
    )
    return readFloatArray(melFirstOutBuf, firstMelFrames * N_MELS)
  }

  override fun runMelNext(pcm: FloatArray): FloatArray {
    melNextInBuf.clear()
    melNextInBuf.asFloatBuffer().put(pcm, 0, nextChunkSamples)
    melNextInBuf.rewind()
    melNextOutBuf.clear()
    melInterpreter.runSignature(
      mapOf(inMelPcm to melNextInBuf),
      mapOf(outMelMel to melNextOutBuf),
      sigMel,
    )
    return readFloatArray(melNextOutBuf, nextMelFrames * N_MELS)
  }

  override fun runPreFirst(mel: FloatArray): NemotronPreResult {
    preFirstInBuf.clear()
    preFirstInBuf.asFloatBuffer().put(mel, 0, firstMelFrames * N_MELS)
    preFirstInBuf.rewind()
    preFirstEmbOutBuf.clear()
    preCache0OutBuf.clear()
    preCache1OutBuf.clear()
    preCache2OutBuf.clear()
    preInterpreter.runSignature(
      mapOf(inPreFirstMel to preFirstInBuf),
      mapOf(
        outPreFirstEmbeds to preFirstEmbOutBuf,
        outPreFirstCaches[0] to preCache0OutBuf,
        outPreFirstCaches[1] to preCache1OutBuf,
        outPreFirstCaches[2] to preCache2OutBuf,
      ),
      sigPreFirst,
    )
    return NemotronPreResult(
      embeds = readFloatArray(preFirstEmbOutBuf, chunkFrames * CONFORMER_HIDDEN),
      cache0 = readFloatArray(preCache0OutBuf, preCache0Elems),
      cache1 = readFloatArray(preCache1OutBuf, preCache1Elems),
      cache2 = readFloatArray(preCache2OutBuf, preCache2Elems),
    )
  }

  override fun runPreNext(
    mel: FloatArray,
    cache0: FloatArray,
    cache1: FloatArray,
    cache2: FloatArray,
  ): NemotronPreResult {
    preNextInBuf.clear()
    preNextInBuf.asFloatBuffer().put(mel, 0, nextMelFrames * N_MELS)
    preNextInBuf.rewind()
    writeFloatArray(preCache0Buf, cache0)
    writeFloatArray(preCache1Buf, cache1)
    writeFloatArray(preCache2Buf, cache2)
    preNextEmbOutBuf.clear()
    preCache0OutBuf.clear()
    preCache1OutBuf.clear()
    preCache2OutBuf.clear()
    preInterpreter.runSignature(
      mapOf(
        inPreMel to preNextInBuf,
        inPreCaches[0] to preCache0Buf,
        inPreCaches[1] to preCache1Buf,
        inPreCaches[2] to preCache2Buf,
      ),
      mapOf(
        outPreEmbeds to preNextEmbOutBuf,
        outPreCaches[0] to preCache0OutBuf,
        outPreCaches[1] to preCache1OutBuf,
        outPreCaches[2] to preCache2OutBuf,
      ),
      sigPre,
    )
    return NemotronPreResult(
      embeds = readFloatArray(preNextEmbOutBuf, chunkFrames * CONFORMER_HIDDEN),
      cache0 = readFloatArray(preCache0OutBuf, preCache0Elems),
      cache1 = readFloatArray(preCache1OutBuf, preCache1Elems),
      cache2 = readFloatArray(preCache2OutBuf, preCache2Elems),
    )
  }

  override fun resetConformerCaches() {
    conformerRunner.resetCaches()
  }

  override fun supportsConformerCacheSnapshotting(): Boolean = true

  override fun snapshotConformerCaches(): NemotronConformerCacheSnapshot? {
    val triple = conformerRunner.snapshotInputCaches() ?: return null
    return NemotronConformerCacheSnapshot(
      kCache = triple.first,
      vCache = triple.second,
      convCache = triple.third,
    )
  }

  override fun restoreConformerCaches(snapshot: NemotronConformerCacheSnapshot) {
    conformerRunner.restoreCaches(
      kCache = snapshot.kCache,
      vCache = snapshot.vCache,
      convCache = snapshot.convCache,
    )
  }

  override fun runConformerChunk(
    embeds: FloatArray,
    negMask: FloatArray,
    oneHot: FloatArray,
  ): FloatArray = conformerRunner.runChunk(embeds = embeds, negMask = negMask, oneHot = oneHot)

  override fun runPredict(tokenId: Int, h: FloatArray, c: FloatArray): NemotronPredictResult {
    predTokenBuf.clear()
    if (inPredTokenIsInt64) {
      predTokenBuf.putLong(tokenId.toLong())
    } else {
      predTokenBuf.putInt(tokenId)
    }
    predTokenBuf.rewind()
    writeFloatArray(predHBuf, h)
    writeFloatArray(predCBuf, c)
    predDecOutBuf.clear()
    predHOutBuf.clear()
    predCOutBuf.clear()
    decoderInterpreter.runSignature(
      mapOf(
        inPredToken to predTokenBuf,
        inPredH to predHBuf,
        inPredC to predCBuf,
      ),
      mapOf(
        outPredDec to predDecOutBuf,
        outPredH to predHOutBuf,
        outPredC to predCOutBuf,
      ),
      sigPredict,
    )
    return NemotronPredictResult(
      decOut = readFloatArray(predDecOutBuf, encDim),
      hOut = readFloatArray(predHOutBuf, decStateSize),
      cOut = readFloatArray(predCOutBuf, decStateSize),
    )
  }

  override fun runJoint(decOut: FloatArray, encFrame: FloatArray): FloatArray {
    writeFloatArray(jointDecBuf, decOut)
    writeFloatArray(jointEncBuf, encFrame)
    jointLogitsOutBuf.clear()
    decoderInterpreter.runSignature(
      mapOf(
        inJointDec to jointDecBuf,
        inJointEnc to jointEncBuf,
      ),
      mapOf(outJointLogits to jointLogitsOutBuf),
      sigJoint,
    )
    return readFloatArray(jointLogitsOutBuf, vocabSize)
  }

  override fun close() {
    runCatching { conformerRunner.close() }
    runCatching { melInterpreter.close() }
    runCatching { preInterpreter.close() }
    runCatching { decoderInterpreter.close() }
  }

  companion object {
    private const val N_MELS = 128
    private const val CONFORMER_HIDDEN = 1_024
    private const val ENC_DIM = 640
    private const val DEC_STATE_ELEMS = 1_280

    fun create(
      files: NemotronModelFiles,
      conformerRunner: NemotronConformerRunner,
    ): TfliteNemotronStreamingBackend {
      val mel = Interpreter(files.melFile, Interpreter.Options().setNumThreads(1).setUseXNNPACK(true))
      val pre =
        try {
          Interpreter(files.preFile, Interpreter.Options().setNumThreads(2).setUseXNNPACK(true))
        } catch (t: Throwable) {
          runCatching { mel.close() }
          throw t
        }
      val decoder =
        try {
          Interpreter(files.decoderFile, Interpreter.Options().setNumThreads(2).setUseXNNPACK(true))
        } catch (t: Throwable) {
          runCatching { pre.close() }
          runCatching { mel.close() }
          throw t
        }

      try {
        val sigMelFirst =
          mel.signatureKeys.firstOrNull { it == "mel_first" }
            ?: error("Missing 'mel_first' signature in ${files.melFile.name}")
        val sigMel =
          mel.signatureKeys.firstOrNull { it == "mel" }
            ?: error("Missing 'mel' signature in ${files.melFile.name}")
        val inMelFirstPcm = mel.getSignatureInputs(sigMelFirst).single()
        val outMelFirstMel = mel.getSignatureOutputs(sigMelFirst).single()
        val inMelPcm = mel.getSignatureInputs(sigMel).single()
        val outMelMel = mel.getSignatureOutputs(sigMel).single()
        val firstChunkSamples = mel.getInputTensorFromSignature(inMelFirstPcm, sigMelFirst).numElements()
        val nextChunkSamples = mel.getInputTensorFromSignature(inMelPcm, sigMel).numElements()
        val firstMelFrames =
          mel.getOutputTensorFromSignature(outMelFirstMel, sigMelFirst).numElements() / N_MELS
        val nextMelFrames = mel.getOutputTensorFromSignature(outMelMel, sigMel).numElements() / N_MELS

        val sigPreFirst =
          pre.signatureKeys.firstOrNull { it == "pre_first" }
            ?: error("Missing 'pre_first' signature in ${files.preFile.name}")
        val sigPre =
          pre.signatureKeys.firstOrNull { it == "pre" }
            ?: error("Missing 'pre' signature in ${files.preFile.name}")
        val inPreFirstMel =
          pre.getSignatureInputs(sigPreFirst).firstOrNull {
            it in setOf("mel", "features", "args_0") ||
              pre.getInputTensorFromSignature(it, sigPreFirst).numElements() == firstMelFrames * N_MELS
          } ?: error("Missing pre_first mel input")
        val p0Outs = pre.getSignatureOutputs(sigPreFirst).toList()
        val outPreFirstEmbeds =
          p0Outs.firstOrNull {
            it in setOf("embeds", "output_0") ||
              pre.getOutputTensorFromSignature(it, sigPreFirst).numElements() ==
                conformerRunner.chunkFrames * CONFORMER_HIDDEN
          } ?: error("Missing pre_first embeds output")
        val p0CacheNames =
          p0Outs
            .filter { it != outPreFirstEmbeds }
            .let { list ->
              val ordered = ArrayList<String>(3)
              for (c in 0 until 3) {
                val match =
                  list.firstOrNull { it == "cache$c" || it == "cache${c}_out" }
                    ?: list.getOrNull(c)
                    ?: error("Missing pre_first cache$c output")
                ordered.add(match)
              }
              ordered
            }
        val preCache0Elems =
          pre.getOutputTensorFromSignature(p0CacheNames[0], sigPreFirst).numElements()
        val preCache1Elems =
          pre.getOutputTensorFromSignature(p0CacheNames[1], sigPreFirst).numElements()
        val preCache2Elems =
          pre.getOutputTensorFromSignature(p0CacheNames[2], sigPreFirst).numElements()

        val pIns = pre.getSignatureInputs(sigPre).toList()
        val pOuts = pre.getSignatureOutputs(sigPre).toList()
        val inPreMel =
          pIns.firstOrNull {
            it in setOf("mel", "features", "args_0") ||
              pre.getInputTensorFromSignature(it, sigPre).numElements() == nextMelFrames * N_MELS
          } ?: error("Missing pre mel input")
        val outPreEmbeds =
          pOuts.firstOrNull {
            it in setOf("embeds", "output_0") ||
              pre.getOutputTensorFromSignature(it, sigPre).numElements() ==
                conformerRunner.chunkFrames * CONFORMER_HIDDEN
          } ?: error("Missing pre embeds output")
        val preElems = listOf(preCache0Elems, preCache1Elems, preCache2Elems)
        val inPreCaches =
          (0 until 3).map { c ->
            pIns.firstOrNull {
              (it == "cache$c" || it == "cache${c}_in" || it == "args_${c + 1}") &&
                pre.getInputTensorFromSignature(it, sigPre).numElements() == preElems[c]
            }
              ?: pIns.firstOrNull {
                it != inPreMel &&
                  pre.getInputTensorFromSignature(it, sigPre).numElements() == preElems[c]
              }
              ?: error("Missing pre cache$c input")
          }
        val outPreCaches =
          (0 until 3).map { c ->
            pOuts.firstOrNull {
              (it == "cache${c}_out" || it == "cache$c" || it == "output_${c + 1}") &&
                pre.getOutputTensorFromSignature(it, sigPre).numElements() == preElems[c]
            }
              ?: pOuts.firstOrNull {
                it != outPreEmbeds &&
                  pre.getOutputTensorFromSignature(it, sigPre).numElements() == preElems[c]
              }
              ?: error("Missing pre cache${c}_out output")
          }

        val sigPredict =
          decoder.signatureKeys.firstOrNull { it == "predict" }
            ?: error("Missing 'predict' signature in ${files.decoderFile.name}")
        val sigJoint =
          decoder.signatureKeys.firstOrNull { it == "joint" }
            ?: error("Missing 'joint' signature in ${files.decoderFile.name}")
        val predIns = decoder.getSignatureInputs(sigPredict).toList()
        val predOuts = decoder.getSignatureOutputs(sigPredict).toList()
        val inPredToken =
          predIns.firstOrNull {
            it in setOf("token", "args_0") ||
              decoder.getInputTensorFromSignature(it, sigPredict).numElements() == 1
          } ?: error("Missing predict token input")
        val inPredTokenIsInt64 =
          decoder.getInputTensorFromSignature(inPredToken, sigPredict).dataType() == DataType.INT64
        val hAndCIns =
          predIns.filter {
            it != inPredToken &&
              decoder.getInputTensorFromSignature(it, sigPredict).numElements() == DEC_STATE_ELEMS
          }
        val inPredH = predIns.firstOrNull { it in setOf("h", "h_in") } ?: hAndCIns[0]
        val inPredC =
          predIns.firstOrNull { it != inPredH && it in setOf("c", "c_in") }
            ?: hAndCIns.first { it != inPredH }
        val outPredDec =
          predOuts.firstOrNull {
            it in setOf("dec_out", "output_0") ||
              decoder.getOutputTensorFromSignature(it, sigPredict).numElements() == ENC_DIM
          } ?: error("Missing predict dec_out output")
        val hAndCOuts =
          predOuts.filter {
            it != outPredDec &&
              decoder.getOutputTensorFromSignature(it, sigPredict).numElements() == DEC_STATE_ELEMS
          }
        val outPredH = predOuts.firstOrNull { it in setOf("h_out", "h1", "new_h") } ?: hAndCOuts[0]
        val outPredC =
          predOuts.firstOrNull { it != outPredH && it in setOf("c_out", "c1", "new_c") }
            ?: hAndCOuts.first { it != outPredH }

        val jointIns = decoder.getSignatureInputs(sigJoint).toList()
        val inJointDec = jointIns.firstOrNull { it in setOf("dec_out", "args_0") } ?: jointIns[0]
        val inJointEnc =
          jointIns.firstOrNull { it != inJointDec && it in setOf("enc_frame", "args_1") }
            ?: jointIns.first { it != inJointDec }
        val outJointLogits = decoder.getSignatureOutputs(sigJoint).single()
        val vocabSize = decoder.getOutputTensorFromSignature(outJointLogits, sigJoint).numElements()

        return TfliteNemotronStreamingBackend(
          melInterpreter = mel,
          preInterpreter = pre,
          decoderInterpreter = decoder,
          conformerRunner = conformerRunner,
          sigMelFirst = sigMelFirst,
          inMelFirstPcm = inMelFirstPcm,
          outMelFirstMel = outMelFirstMel,
          sigMel = sigMel,
          inMelPcm = inMelPcm,
          outMelMel = outMelMel,
          sigPreFirst = sigPreFirst,
          inPreFirstMel = inPreFirstMel,
          outPreFirstEmbeds = outPreFirstEmbeds,
          outPreFirstCaches = p0CacheNames,
          sigPre = sigPre,
          inPreMel = inPreMel,
          inPreCaches = inPreCaches,
          outPreEmbeds = outPreEmbeds,
          outPreCaches = outPreCaches,
          sigPredict = sigPredict,
          inPredToken = inPredToken,
          inPredTokenIsInt64 = inPredTokenIsInt64,
          inPredH = inPredH,
          inPredC = inPredC,
          outPredDec = outPredDec,
          outPredH = outPredH,
          outPredC = outPredC,
          sigJoint = sigJoint,
          inJointDec = inJointDec,
          inJointEnc = inJointEnc,
          outJointLogits = outJointLogits,
          firstChunkSamples = firstChunkSamples,
          nextChunkSamples = nextChunkSamples,
          firstMelFrames = firstMelFrames,
          nextMelFrames = nextMelFrames,
          vocabSize = vocabSize,
          decStateSize = DEC_STATE_ELEMS,
          preCache0Elems = preCache0Elems,
          preCache1Elems = preCache1Elems,
          preCache2Elems = preCache2Elems,
        )
      } catch (t: Throwable) {
        runCatching { decoder.close() }
        runCatching { pre.close() }
        runCatching { mel.close() }
        throw t
      }
    }

    private fun directFloatBuffer(floatCount: Int): ByteBuffer =
      ByteBuffer.allocateDirect(floatCount * 4).order(ByteOrder.nativeOrder())

    private fun writeFloatArray(buf: ByteBuffer, values: FloatArray) {
      buf.clear()
      buf.asFloatBuffer().put(values)
      buf.rewind()
    }

    private fun readFloatArray(buf: ByteBuffer, floatCount: Int): FloatArray {
      buf.rewind()
      val out = FloatArray(floatCount)
      buf.asFloatBuffer().get(out)
      return out
    }
  }
}

/**
 * Streaming [AudioTranscribing] adapter for NVIDIA `nemotron-3.5-asr-streaming-0.6b` split LiteRT
 * `.tflite` exports (`mel` -> `pre` -> GPU/CPU-fallback `conformer` -> greedy RNN-T `decoder`).
 */
internal class NemotronStreamingTfliteAudioTranscriber(
  private val backend: NemotronStreamingBackend,
  private val tokenizer: NemotronTokenizer,
  private val promptConfig: NemotronPromptConfig,
  private val hopLength: Int = DEFAULT_HOP_LENGTH,
  private val nFft: Int = DEFAULT_N_FFT,
  private val maxSymbolsPerFrame: Int = DEFAULT_MAX_SYMBOLS_PER_FRAME,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val dualProbeMinChunks: Int = DEFAULT_DUAL_PROBE_MIN_CHUNKS,
  private val dualProbeMaxChunks: Int = DEFAULT_DUAL_PROBE_MAX_CHUNKS,
) : AudioTranscribing {

  private data class DualProbeCandidate(
    val languageTag: String,
    val baseLanguageCode: String,
    val promptId: Int,
    val oneHot: FloatArray,
  )

  private class DualProbeBranchState(
    val candidate: DualProbeCandidate,
    var conformerCache: NemotronConformerCacheSnapshot? = null,
    var hState: FloatArray,
    var cState: FloatArray,
    var decOut: FloatArray,
    val emittedTokens: ArrayList<Int> = ArrayList(32),
    val emittedTokenTimings: ArrayList<TimedSubwordToken> = ArrayList(32),
    var jointLogProbSum: Double = 0.0,
    var contentTokenCount: Int = 0,
    var lastDecodedText: String = "",
  ) {
    fun avgJointLogProb(): Double =
      if (contentTokenCount > 0) jointLogProbSum / contentTokenCount else EMPTY_BRANCH_AVG_LOG_PROB
  }

  private data class DualProbeBranchEvaluation(
    val branch: DualProbeBranchState,
    val avgLogProb: Double,
    val combinedScore: Double,
  )

  @Volatile private var forcedLanguageCode: String = AsrDefaults.AUTO_DETECT_LANGUAGE_CODE
  @Volatile private var candidateLanguageCodes: List<String> = emptyList()
  @Volatile private var activeDetectedLanguage: AsrDetectedLanguage? = null
  @Volatile private var lastCompletedDetectedLanguage: AsrDetectedLanguage? = null

  // Ring/growable sample window starting at sample offset [bufferStartSample] in current utterance.
  private var sampleBuffer = FloatArray(INITIAL_PCM_CAPACITY)
  private var bufferedCount = 0
  private var bufferStartSample = 0L
  private var totalUtteranceSamples = 0L
  private var hasObservedSpeech = false

  // Streaming pipeline state per utterance.
  private var chunksProcessed = 0
  private var preCache0 = FloatArray(0)
  private var preCache1 = FloatArray(0)
  private var preCache2 = FloatArray(0)
  private var hState = FloatArray(backend.decStateSize)
  private var cState = FloatArray(backend.decStateSize)
  private var decOut = FloatArray(backend.encDim)
  private var decoderPrimed = false
  private val emittedTokens = ArrayList<Int>(64)
  private val emittedTokenTimings = ArrayList<TimedSubwordToken>(64)
  private var lastEmittedInterimText = ""
  @Volatile private var lastWordTimestamps: List<AsrWordTimestamp> = emptyList()
  private var dualProbeBranches: Array<DualProbeBranchState>? = null
  private var dualProbeSpeechChunks = 0
  private var lockedForcedCandidate: DualProbeCandidate? = null
  private var closed = false

  override fun setLanguageCode(languageCode: String) {
    val changed = forcedLanguageCode != languageCode
    forcedLanguageCode = languageCode
    if (changed) {
      val promptId = promptConfig.resolvePromptId(languageCode)
      val isAuto = AsrDefaults.isAutoDetectLanguageCode(languageCode)
      logTrace {
        "[LT-LID][Nemotron] setLanguageCode=$languageCode -> promptId=$promptId (isAuto=$isAuto)"
      }
    }
  }

  override fun setCandidateLanguageCodes(languageCodes: List<String>) {
    val next = languageCodes.toList()
    val changed = candidateLanguageCodes != next
    candidateLanguageCodes = next
    if (changed) {
      val (allowed, disallowed) = tokenizer.resolveCandidateLanguageTokens(next)
      val allowedDesc =
        allowed.sorted().joinToString(", ") { id ->
          "$id:<${tokenizer.languageTagByTokenId[id] ?: "?"}>"
        }
      logTrace {
        "[LT-LID][Nemotron] setCandidateLanguageCodes=$next -> allowedTokens=[$allowedDesc] maskedOtherLangTokens=${disallowed.size}"
      }
    }
  }

  override fun latestDetectedLanguage(): AsrDetectedLanguage? =
    activeDetectedLanguage ?: lastCompletedDetectedLanguage

  override fun latestWordTimestamps(): List<AsrWordTimestamp> = lastWordTimestamps

  override fun prewarm() {
    resetUtteranceState(clearWordTimestamps = true)
    lastCompletedDetectedLanguage = null
  }

  override fun discardStream(): AudioTranscriberResult? {
    resetUtteranceState(clearWordTimestamps = true)
    lastCompletedDetectedLanguage = null
    return null
  }

  override fun transcribe(audioSamples: FloatArray, endOfStream: Boolean): AudioTranscriberResult {
    if (closed) return emptyResult()
    if (chunksProcessed == 0 && audioSamples.isNotEmpty()) {
      lastCompletedDetectedLanguage = null
      lastWordTimestamps = emptyList()
    }
    if (audioSamples.isNotEmpty()) {
      appendSamples(audioSamples)
      if (!hasObservedSpeech && hasSpeechEnergy(audioSamples)) {
        hasObservedSpeech = true
      }
    }
    if (endOfStream) {
      return finishStream()
    }
    // Wait until real speech is present before spinning conformer/RNN-T passes on leading silence.
    if (chunksProcessed == 0 && !hasObservedSpeech) {
      return emptyResult()
    }
    val emittedAnyNewToken = drainReadyStreamingChunks()
    if (!emittedAnyNewToken && lastEmittedInterimText.isEmpty()) {
      return emptyResult()
    }
    val durationMs = (totalUtteranceSamples * 1000L) / SAMPLE_RATE_HZ
    val activeBranches = dualProbeBranches
    val text =
      if (activeBranches != null) {
        val leading = selectLeadingProbeBranch(activeBranches)
        lastWordTimestamps = buildClampedWordTimestamps(leading.emittedTokenTimings, durationMs)
        leading.lastDecodedText
      } else {
        lastWordTimestamps = buildClampedWordTimestamps(emittedTokenTimings, durationMs)
        tokenizer.decode(emittedTokens)
      }
    if (text.isEmpty() || text == lastEmittedInterimText) {
      return emptyResult()
    }
    lastEmittedInterimText = text
    val activeLang = activeDetectedLanguage
    val modeLabel =
      when {
        activeBranches != null -> "dualProbe"
        lockedForcedCandidate != null -> "lockedForced(${lockedForcedCandidate!!.languageTag})"
        else -> "single"
      }
    logTrace {
      "[LT-LID][Nemotron] interim mode=$modeLabel chunks=$chunksProcessed durMs=$durationMs detectedLang=${activeLang?.languageCode}(${formatConf(activeLang?.confidence)}) text=\"${text.take(80)}\""
    }
    val segment = AudioTranscriberResult.Segment.create(text, false, 0L, durationMs)
    return AudioTranscriberResult.create(listOf(segment), clockMs())
  }

  override fun finishStream(): AudioTranscriberResult {
    if (closed) return emptyResult()
    if (totalUtteranceSamples == 0L || (chunksProcessed == 0 && !hasObservedSpeech)) {
      resetUtteranceState()
      return emptyResult()
    }
    val utteranceDurationMs = (totalUtteranceSamples * 1000L) / SAMPLE_RATE_HZ
    // Pad trailing zeros as required by Nemotron streaming so the final frames flush cleanly.
    val paddedTotalSamples = totalUtteranceSamples + backend.nextChunkSamples.toLong()
    val tailZeros = FloatArray(backend.nextChunkSamples)
    appendSamples(tailZeros)

    while (true) {
      val chunkIndex = chunksProcessed
      val s0 = chunkStartSample(chunkIndex)
      val len = if (chunkIndex == 0) backend.firstChunkSamples else backend.nextChunkSamples
      if (chunkIndex > 0 && s0 + len >= paddedTotalSamples) {
        break
      }
      runSingleChunk(chunkIndex = chunkIndex, startSample = s0, chunkLen = len)
      chunksProcessed = chunkIndex + 1
      compactProcessedSamples(nextStartSample = chunkStartSample(chunksProcessed))
    }

    dualProbeBranches?.let { pendingBranches ->
      val hasAnyContent =
        pendingBranches[0].contentTokenCount > 0 || pendingBranches[1].contentTokenCount > 0
      if (hasAnyContent) {
        commitDualProbeWinner(
          branches = pendingBranches,
          chunksSoFar = chunksProcessed,
          reason = "END_OF_STREAM",
        )
      } else {
        dualProbeBranches = null
      }
    }

    val finalText = tokenizer.decode(emittedTokens)
    val finalWordTimings = buildClampedWordTimestamps(emittedTokenTimings, utteranceDurationMs)
    val finalChunks = chunksProcessed
    val finalLang = activeDetectedLanguage ?: lastCompletedDetectedLanguage
    val lockedTag = lockedForcedCandidate?.languageTag
    lastWordTimestamps = finalWordTimings
    resetUtteranceState(clearWordTimestamps = false)
    if (finalText.isEmpty()) {
      lastWordTimestamps = emptyList()
      logTrace {
        "[LT-LID][Nemotron] final(empty) chunks=$finalChunks durMs=$utteranceDurationMs lockedForced=$lockedTag detectedLang=${finalLang?.languageCode}(${formatConf(finalLang?.confidence)})"
      }
      return emptyResult()
    }
    logTrace {
      "[LT-LID][Nemotron] final chunks=$finalChunks durMs=$utteranceDurationMs lockedForced=$lockedTag detectedLang=${finalLang?.languageCode}(${formatConf(finalLang?.confidence)}) text=\"${finalText.take(100)}\""
    }
    val segment = AudioTranscriberResult.Segment.create(finalText, true, 0L, utteranceDurationMs)
    return AudioTranscriberResult.create(listOf(segment), clockMs())
  }

  override fun close() {
    if (closed) return
    closed = true
    resetUtteranceState()
    backend.close()
  }

  private fun drainReadyStreamingChunks(): Boolean {
    var tokenEmitted = false
    while (true) {
      val chunkIndex = chunksProcessed
      val s0 = chunkStartSample(chunkIndex)
      val len = if (chunkIndex == 0) backend.firstChunkSamples else backend.nextChunkSamples
      if (s0 + len > totalUtteranceSamples) {
        break
      }
      if (runSingleChunk(chunkIndex = chunkIndex, startSample = s0, chunkLen = len)) {
        tokenEmitted = true
      }
      chunksProcessed = chunkIndex + 1
      compactProcessedSamples(nextStartSample = chunkStartSample(chunksProcessed))
    }
    return tokenEmitted
  }

  private fun runSingleChunk(chunkIndex: Int, startSample: Long, chunkLen: Int): Boolean {
    if (!decoderPrimed) {
      ensureStreamPrimed()
    }
    val pcm = FloatArray(chunkLen)
    val localOffset = (startSample - bufferStartSample).toInt()
    if (localOffset >= 0 && localOffset < bufferedCount) {
      val copyLen = min(chunkLen, bufferedCount - localOffset)
      sampleBuffer.copyInto(pcm, destinationOffset = 0, startIndex = localOffset, endIndex = localOffset + copyLen)
    }

    val preResult =
      if (chunkIndex == 0) {
        val mel = backend.runMelFirst(pcm)
        backend.runPreFirst(mel)
      } else {
        val mel = backend.runMelNext(pcm)
        backend.runPreNext(mel, preCache0, preCache1, preCache2)
      }
    preCache0 = preResult.cache0
    preCache1 = preResult.cache1
    preCache2 = preResult.cache2

    val q = backend.chunkFrames
    val kv = backend.kvWindow
    val s = backend.kvSlots
    val validSlots = min(s.toLong(), q.toLong() * chunkIndex).toInt()
    val negCount = s - validSlots
    val mask = FloatArray(q * kv)
    for (row in 0 until q) {
      val rowOff = row * kv
      for (col in 0 until negCount) {
        mask[rowOff + col] = MASK_NEG_VALUE
      }
    }

    val activeBranches = dualProbeBranches
    if (activeBranches != null) {
      return runDualProbeChunk(
        chunkIndex = chunkIndex,
        embeds = preResult.embeds,
        mask = mask,
        q = q,
        branches = activeBranches,
      )
    }

    val locked = lockedForcedCandidate
    if (locked != null) {
      return runSingleForcedLockedChunk(
        chunkIndex = chunkIndex,
        embeds = preResult.embeds,
        mask = mask,
        q = q,
        candidate = locked,
      )
    }

    return runSingleDefaultChunk(
      chunkIndex = chunkIndex,
      embeds = preResult.embeds,
      mask = mask,
      q = q,
    )
  }

  private fun runDualProbeChunk(
    chunkIndex: Int,
    embeds: FloatArray,
    mask: FloatArray,
    q: Int,
    branches: Array<DualProbeBranchState>,
  ): Boolean {
    val encDim = backend.encDim
    val blankId = tokenizer.blankTokenId
    val encFrame = FloatArray(encDim)
    var emittedAny = false

    for (branch in branches) {
      val savedCache = branch.conformerCache
      if (savedCache == null) {
        backend.resetConformerCaches()
      } else {
        backend.restoreConformerCaches(savedCache)
      }
      val encProj = backend.runConformerChunk(embeds, mask, branch.candidate.oneHot)
      branch.conformerCache = backend.snapshotConformerCaches()

      for (frame in 0 until q) {
        encProj.copyInto(
          encFrame,
          destinationOffset = 0,
          startIndex = frame * encDim,
          endIndex = (frame + 1) * encDim,
        )
        val (fStartMs, fEndMs) = frameWindowMs(chunkIndex = chunkIndex, frameIndex = frame)
        var symsThisFrame = 0
        while (symsThisFrame < maxSymbolsPerFrame) {
          val logits = backend.runJoint(decOut = branch.decOut, encFrame = encFrame)
          val token = argmaxFirst(logits)
          if (token == blankId || token < 0) {
            break
          }
          if (!tokenizer.isSpecialToken(token)) {
            branch.jointLogProbSum += computeTokenLogProb(logits, token)
            branch.contentTokenCount++
          }
          branch.emittedTokens.add(token)
          branch.emittedTokenTimings.add(TimedSubwordToken(token, fStartMs, fEndMs))
          emittedAny = true
          val pred = backend.runPredict(tokenId = token, h = branch.hState, c = branch.cState)
          branch.decOut = pred.decOut
          branch.hState = pred.hOut
          branch.cState = pred.cOut
          symsThisFrame++
        }
      }
      branch.lastDecodedText = tokenizer.decode(branch.emittedTokens)
    }

    val chunksSoFar = chunkIndex + 1
    maybeDecideDualProbeWinner(branches = branches, chunksSoFar = chunksSoFar)
    return emittedAny
  }

  private fun runSingleForcedLockedChunk(
    chunkIndex: Int,
    embeds: FloatArray,
    mask: FloatArray,
    q: Int,
    candidate: DualProbeCandidate,
  ): Boolean {
    val encProj = backend.runConformerChunk(embeds, mask, candidate.oneHot)
    val encDim = backend.encDim
    val blankId = tokenizer.blankTokenId
    val encFrame = FloatArray(encDim)
    var emittedHere = false

    for (frame in 0 until q) {
      encProj.copyInto(
        encFrame,
        destinationOffset = 0,
        startIndex = frame * encDim,
        endIndex = (frame + 1) * encDim,
      )
      val (fStartMs, fEndMs) = frameWindowMs(chunkIndex = chunkIndex, frameIndex = frame)
      var symsThisFrame = 0
      while (symsThisFrame < maxSymbolsPerFrame) {
        val logits = backend.runJoint(decOut = decOut, encFrame = encFrame)
        val token = argmaxFirst(logits)
        if (token == blankId || token < 0) {
          break
        }
        emittedTokens.add(token)
        emittedTokenTimings.add(TimedSubwordToken(token, fStartMs, fEndMs))
        emittedHere = true
        val pred = backend.runPredict(tokenId = token, h = hState, c = cState)
        decOut = pred.decOut
        hState = pred.hOut
        cState = pred.cOut
        symsThisFrame++
      }
    }
    return emittedHere
  }

  private fun runSingleDefaultChunk(
    chunkIndex: Int,
    embeds: FloatArray,
    mask: FloatArray,
    q: Int,
  ): Boolean {
    val oneHot = promptConfig.buildOneHot(forcedLanguageCode)
    val encProj = backend.runConformerChunk(embeds, mask, oneHot)
    val encDim = backend.encDim
    var emittedHere = false
    val blankId = tokenizer.blankTokenId
    val encFrame = FloatArray(encDim)

    val isAutoMode = AsrDefaults.isAutoDetectLanguageCode(forcedLanguageCode)
    val candidates = candidateLanguageCodes
    val (allowedLangIds, disallowedLangIds) =
      if (isAutoMode && candidates.isNotEmpty()) {
        tokenizer.resolveCandidateLanguageTokens(candidates)
      } else {
        emptySet<Int>() to emptySet<Int>()
      }
    val restrictCandidates = isAutoMode && allowedLangIds.isNotEmpty()
    val scoreScopeIds =
      if (restrictCandidates) allowedLangIds else tokenizer.languageBaseByTokenId.keys

    if (chunkIndex == 0) {
      val promptId = promptConfig.resolvePromptId(forcedLanguageCode)
      val allowedDesc =
        allowedLangIds.sorted().joinToString(", ") { id ->
          "$id:<${tokenizer.languageTagByTokenId[id] ?: "?"}>"
        }
      logTrace {
        "[LT-LID][Nemotron] utteranceStart chunk=0 forcedLang=$forcedLanguageCode promptId=$promptId isAuto=$isAutoMode candidates=$candidates restrictCandidates=$restrictCandidates allowedLangTokens=[$allowedDesc] maskedOtherLangTokens=${disallowedLangIds.size}"
      }
    }

    for (frame in 0 until q) {
      encProj.copyInto(encFrame, destinationOffset = 0, startIndex = frame * encDim, endIndex = (frame + 1) * encDim)
      val (fStartMs, fEndMs) = frameWindowMs(chunkIndex = chunkIndex, frameIndex = frame)
      var symsThisFrame = 0
      while (symsThisFrame < maxSymbolsPerFrame) {
        val logits = backend.runJoint(decOut = decOut, encFrame = encFrame)
        val token =
          if (restrictCandidates && disallowedLangIds.isNotEmpty()) {
            argmaxFirstExcluding(logits, disallowedLangIds)
          } else {
            argmaxFirst(logits)
          }
        if (token == blankId || token < 0) {
          break
        }
        if (token in scoreScopeIds) {
          computeDetectedLanguageConfidence(
            logits = logits,
            candidateTokenIds = scoreScopeIds,
            tokenizer = tokenizer,
          )?.let { detected ->
            activeDetectedLanguage = detected
            lastCompletedDetectedLanguage = detected
            val emittedTag = tokenizer.languageTagByTokenId[token] ?: "?"
            logTrace {
              val breakdown =
                formatLanguageTokenDebugSummary(
                  logits = logits,
                  candidateTokenIds = scoreScopeIds,
                  tokenizer = tokenizer,
                )
              "[LT-LID][Nemotron] EMIT_LANG_TOKEN chunk=$chunkIndex frame=$frame token=$token(<$emittedTag>) -> detected=${detected.languageCode} conf=${formatConf(detected.confidence)} | $breakdown"
            }
          }
        }
        emittedTokens.add(token)
        emittedTokenTimings.add(TimedSubwordToken(token, fStartMs, fEndMs))
        emittedHere = true
        val pred = backend.runPredict(tokenId = token, h = hState, c = cState)
        decOut = pred.decOut
        hState = pred.hOut
        cState = pred.cOut
        symsThisFrame++
      }
    }
    return emittedHere
  }

  private fun maybeDecideDualProbeWinner(
    branches: Array<DualProbeBranchState>,
    chunksSoFar: Int,
  ) {
    val b0 = branches[0]
    val b1 = branches[1]
    val hasAnyContent = b0.contentTokenCount > 0 || b1.contentTokenCount > 0
    if (!hasAnyContent) {
      logTrace {
        "[LT-LID][Nemotron] DUAL_PROBE_CHUNK chunks=$chunksSoFar speechChunks=0 (leading silence, waiting) | " +
          "b0(${b0.candidate.languageTag}, tok=0) vs b1(${b1.candidate.languageTag}, tok=0)"
      }
      return
    }

    dualProbeSpeechChunks++
    val speechChunks = dualProbeSpeechChunks
    if (speechChunks < dualProbeMinChunks) {
      logTrace {
        "[LT-LID][Nemotron] DUAL_PROBE_CHUNK chunks=$chunksSoFar speechChunks=$speechChunks " +
          "b0(${b0.candidate.languageTag}, tok=${b0.contentTokenCount}, avgLp=${formatScore(b0.avgJointLogProb())}, text=\"${b0.lastDecodedText.take(40)}\") vs " +
          "b1(${b1.candidate.languageTag}, tok=${b1.contentTokenCount}, avgLp=${formatScore(b1.avgJointLogProb())}, text=\"${b1.lastDecodedText.take(40)}\")"
      }
      return
    }

    val (eval0, eval1) = evaluateDualProbeBranches(branches, allowEmptyPenalty = true)
    val best = if (eval0.combinedScore >= eval1.combinedScore) eval0 else eval1
    val other = if (best === eval0) eval1 else eval0
    val margin = best.combinedScore - other.combinedScore

    val bothActive =
      b0.contentTokenCount >= DUAL_PROBE_MIN_TOKENS_OTHER_BRANCH &&
        b1.contentTokenCount >= DUAL_PROBE_MIN_TOKENS_OTHER_BRANCH
    val norm0 = normalizeProbeText(b0.lastDecodedText)
    val norm1 = normalizeProbeText(b1.lastDecodedText)
    val textsIdentical = norm0.isNotEmpty() && norm0 == norm1
    val winnerNonWsChars = nonWhitespaceLength(best.branch.lastDecodedText)

    val canEarlyStop =
      bothActive &&
        !textsIdentical &&
        best.branch.contentTokenCount >= DUAL_PROBE_MIN_TOKENS_FOR_EARLY_STOP &&
        winnerNonWsChars >= DUAL_PROBE_MIN_CHARS_FOR_EARLY_STOP &&
        margin >= DUAL_PROBE_EARLY_STOP_MARGIN

    val reachedTargetDeadline = speechChunks >= dualProbeMaxChunks
    val isAmbiguousAtDeadline = margin < DUAL_PROBE_AMBIGUOUS_MARGIN || textsIdentical || !bothActive
    val softMaxSpeechChunks = dualProbeMaxChunks + DUAL_PROBE_SOFT_EXTENSION_CHUNKS
    val reachedHardDeadline = speechChunks >= softMaxSpeechChunks
    val shouldCommitDeadline =
      (reachedTargetDeadline && !isAmbiguousAtDeadline) || reachedHardDeadline

    if (canEarlyStop || shouldCommitDeadline) {
      val reason =
        when {
          canEarlyStop && !reachedTargetDeadline -> "EARLY_STOP"
          speechChunks > dualProbeMaxChunks -> "DEADLINE_EXTENDED"
          else -> "DEADLINE_2S"
        }
      commitDualProbeWinner(
        branches = branches,
        chunksSoFar = chunksSoFar,
        reason = reason,
        precomputedEvals = eval0 to eval1,
      )
    } else {
      logTrace {
        "[LT-LID][Nemotron] DUAL_PROBE_CHUNK chunks=$chunksSoFar speechChunks=$speechChunks margin=${formatScore(margin)} " +
          "bothActive=$bothActive identical=$textsIdentical (continuing) | " +
          "${formatBranchEval(eval0)} vs ${formatBranchEval(eval1)}"
      }
    }
  }

  private fun commitDualProbeWinner(
    branches: Array<DualProbeBranchState>,
    chunksSoFar: Int,
    reason: String,
    precomputedEvals: Pair<DualProbeBranchEvaluation, DualProbeBranchEvaluation>? = null,
  ) {
    val (eval0, eval1) = precomputedEvals ?: evaluateDualProbeBranches(branches, allowEmptyPenalty = true)
    val winnerEval = if (eval0.combinedScore >= eval1.combinedScore) eval0 else eval1
    val loserEval = if (winnerEval === eval0) eval1 else eval0
    val winner = winnerEval.branch
    val rawMargin = (winnerEval.combinedScore - loserEval.combinedScore).coerceAtLeast(0.0)
    val bothHaveTokens = branches[0].contentTokenCount > 0 && branches[1].contentTokenCount > 0
    // Avoid inflated confidence when one branch never emitted tokens.
    val effectiveMargin = if (bothHaveTokens) rawMargin else rawMargin.coerceAtMost(0.55)
    val calibratedConfidence =
      (1.0 / (1.0 + exp(-effectiveMargin * 3.5))).toFloat().coerceIn(0.55f, 0.99f)

    // Restore winner KV cache into the single shared conformer runner and release loser immediately.
    winner.conformerCache?.let { backend.restoreConformerCaches(it) }
    hState = winner.hState
    cState = winner.cState
    decOut = winner.decOut
    emittedTokens.clear()
    emittedTokens.addAll(winner.emittedTokens)
    emittedTokenTimings.clear()
    emittedTokenTimings.addAll(winner.emittedTokenTimings)
    lockedForcedCandidate = winner.candidate
    dualProbeBranches = null

    val detected =
      AsrDetectedLanguage(
        languageCode = winner.candidate.baseLanguageCode,
        confidence = calibratedConfidence,
      )
    activeDetectedLanguage = detected
    lastCompletedDetectedLanguage = detected

    logTrace {
      "[LT-LID][Nemotron] DUAL_PROBE_DECIDED reason=$reason chunks=$chunksSoFar speechChunks=$dualProbeSpeechChunks " +
        "winner=${winner.candidate.languageTag}(prompt=${winner.candidate.promptId}, conf=${formatConf(calibratedConfidence)}, margin=${formatScore(rawMargin)}) " +
        "terminatedLoser=${loserEval.branch.candidate.languageTag} | " +
        "${formatBranchEval(eval0)} vs ${formatBranchEval(eval1)}"
    }
  }

  private fun evaluateDualProbeBranches(
    branches: Array<DualProbeBranchState>,
    allowEmptyPenalty: Boolean,
  ): Pair<DualProbeBranchEvaluation, DualProbeBranchEvaluation> {
    val b0 = branches[0]
    val b1 = branches[1]
    return evaluateSingleBranch(b0, b1, allowEmptyPenalty) to
      evaluateSingleBranch(b1, b0, allowEmptyPenalty)
  }

  private fun evaluateSingleBranch(
    branch: DualProbeBranchState,
    other: DualProbeBranchState,
    allowEmptyPenalty: Boolean,
  ): DualProbeBranchEvaluation {
    val avgLp = branch.avgJointLogProb()
    val emptyPenalty =
      if (allowEmptyPenalty && branch.contentTokenCount == 0 && other.contentTokenCount >= 3) {
        -1.0
      } else {
        0.0
      }
    val combined = avgLp + emptyPenalty
    return DualProbeBranchEvaluation(
      branch = branch,
      avgLogProb = avgLp,
      combinedScore = combined,
    )
  }

  private fun selectLeadingProbeBranch(branches: Array<DualProbeBranchState>): DualProbeBranchState {
    val b0 = branches[0]
    val b1 = branches[1]
    if (b0.contentTokenCount > 0 && b1.contentTokenCount == 0) return b0
    if (b1.contentTokenCount > 0 && b0.contentTokenCount == 0) return b1
    return if (b0.avgJointLogProb() >= b1.avgJointLogProb()) b0 else b1
  }

  private fun normalizeProbeText(text: String): String =
    text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

  private fun nonWhitespaceLength(text: String): Int {
    var count = 0
    for (ch in text) {
      if (!ch.isWhitespace()) count++
    }
    return count
  }

  private fun resolveDualProbeCandidates(): Pair<DualProbeCandidate, DualProbeCandidate>? {
    if (!AsrDefaults.isAutoDetectLanguageCode(forcedLanguageCode)) return null
    if (!backend.supportsConformerCacheSnapshotting()) return null
    val rawCandidates = candidateLanguageCodes
    if (rawCandidates.size < 2) return null

    val resolved = ArrayList<DualProbeCandidate>(2)
    val seenBases = HashSet<String>(4)
    val seenPrompts = HashSet<Int>(4)
    for (raw in rawCandidates) {
      val base = NemotronTokenizer.normalizeLanguageBase(raw)
      if (base.isEmpty() || base in seenBases) continue
      val promptId = promptConfig.resolvePromptId(raw)
      if (promptId == promptConfig.autoPromptId || promptId in seenPrompts) continue
      seenBases.add(base)
      seenPrompts.add(promptId)
      resolved.add(
        DualProbeCandidate(
          languageTag = raw,
          baseLanguageCode = base,
          promptId = promptId,
          oneHot = promptConfig.buildOneHot(raw),
        )
      )
      if (resolved.size == 2) break
    }
    return if (resolved.size == 2) resolved[0] to resolved[1] else null
  }

  private fun ensureStreamPrimed() {
    backend.resetConformerCaches()
    val initH = FloatArray(backend.decStateSize)
    val initC = FloatArray(backend.decStateSize)
    val initPred = backend.runPredict(tokenId = tokenizer.blankTokenId, h = initH, c = initC)

    val dualCandidates = resolveDualProbeCandidates()
    if (dualCandidates != null) {
      val (c0, c1) = dualCandidates
      val b0 =
        DualProbeBranchState(
          candidate = c0,
          hState = initPred.hOut.copyOf(),
          cState = initPred.cOut.copyOf(),
          decOut = initPred.decOut.copyOf(),
        )
      val b1 =
        DualProbeBranchState(
          candidate = c1,
          hState = initPred.hOut.copyOf(),
          cState = initPred.cOut.copyOf(),
          decOut = initPred.decOut.copyOf(),
        )
      dualProbeBranches = arrayOf(b0, b1)
      dualProbeSpeechChunks = 0
      lockedForcedCandidate = null
      logTrace {
        "[LT-LID][Nemotron] DUAL_PROBE_START branch0=${c0.languageTag}(prompt=${c0.promptId}) branch1=${c1.languageTag}(prompt=${c1.promptId}) minSpeechChunks=$dualProbeMinChunks maxSpeechChunks=$dualProbeMaxChunks"
      }
    } else {
      dualProbeBranches = null
      lockedForcedCandidate = null
      decOut = initPred.decOut
      hState = initPred.hOut
      cState = initPred.cOut
    }
    decoderPrimed = true
  }

  private fun chunkStartSample(chunkIndex: Int): Long {
    if (chunkIndex == 0) return 0L
    return (backend.firstMelFrames.toLong() + backend.nextMelFrames.toLong() * (chunkIndex - 1)) *
      hopLength.toLong() - (nFft / 2).toLong()
  }

  private fun appendSamples(chunk: FloatArray) {
    val needed = bufferedCount + chunk.size
    if (needed > sampleBuffer.size) {
      sampleBuffer = sampleBuffer.copyOf(maxOf(needed, sampleBuffer.size * 2))
    }
    chunk.copyInto(sampleBuffer, destinationOffset = bufferedCount)
    bufferedCount = needed
    totalUtteranceSamples += chunk.size.toLong()
  }

  private fun compactProcessedSamples(nextStartSample: Long) {
    val drop = (nextStartSample - bufferStartSample).toInt()
    if (drop <= 0) return
    if (drop >= bufferedCount) {
      bufferedCount = 0
      bufferStartSample = nextStartSample
    } else {
      sampleBuffer.copyInto(sampleBuffer, destinationOffset = 0, startIndex = drop, endIndex = bufferedCount)
      bufferedCount -= drop
      bufferStartSample += drop.toLong()
    }
  }

  private fun frameWindowMs(chunkIndex: Int, frameIndex: Int): Pair<Long, Long> {
    val q = backend.chunkFrames.coerceAtLeast(1)
    val endSample =
      ((backend.firstMelFrames.toLong() + backend.nextMelFrames.toLong() * chunkIndex.toLong()) *
        hopLength.toLong() - (nFft / 2).toLong())
        .coerceAtLeast(1L)
    val startSample =
      if (chunkIndex == 0) {
        0L
      } else {
        ((backend.firstMelFrames.toLong() + backend.nextMelFrames.toLong() * (chunkIndex - 1).toLong()) *
          hopLength.toLong() - (nFft / 2).toLong())
          .coerceIn(0L, endSample - 1L)
      }
    val span = (endSample - startSample).coerceAtLeast(q.toLong())
    val fStart = startSample + (span * frameIndex.toLong()) / q.toLong()
    val fEnd = startSample + (span * (frameIndex.toLong() + 1L)) / q.toLong()
    val startMs = ((fStart * 1000L) / SAMPLE_RATE_HZ.toLong()).coerceAtLeast(0L)
    val endMs = maxOf(startMs + 1L, (fEnd * 1000L) / SAMPLE_RATE_HZ.toLong())
    return startMs to endMs
  }

  private fun buildClampedWordTimestamps(
    rawTokens: List<TimedSubwordToken>,
    utteranceDurationMs: Long,
  ): List<AsrWordTimestamp> {
    if (rawTokens.isEmpty()) return emptyList()
    val safeDur = utteranceDurationMs.coerceAtLeast(1L)
    return TokenWordTimestampBuilder.buildWordTimestamps(
        tokens = rawTokens,
        isSpecialToken = tokenizer::isSpecialToken,
        pieceForToken = tokenizer::pieceOrNull,
      )
      .map { wt ->
        val start = wt.startMs.coerceIn(0L, safeDur)
        val end = wt.endMs.coerceIn(start + 1L, maxOf(start + 1L, safeDur))
        wt.copy(startMs = start, endMs = end)
      }
  }

  private fun resetUtteranceState(clearWordTimestamps: Boolean = true) {
    bufferedCount = 0
    bufferStartSample = 0L
    totalUtteranceSamples = 0L
    hasObservedSpeech = false
    chunksProcessed = 0
    preCache0 = FloatArray(0)
    preCache1 = FloatArray(0)
    preCache2 = FloatArray(0)
    hState = FloatArray(backend.decStateSize)
    cState = FloatArray(backend.decStateSize)
    decOut = FloatArray(backend.encDim)
    decoderPrimed = false
    emittedTokens.clear()
    emittedTokenTimings.clear()
    lastEmittedInterimText = ""
    if (clearWordTimestamps) {
      lastWordTimestamps = emptyList()
    }
    activeDetectedLanguage = null
    dualProbeBranches = null
    dualProbeSpeechChunks = 0
    lockedForcedCandidate = null
  }

  private fun emptyResult(): AudioTranscriberResult =
    AudioTranscriberResult.create(emptyList(), clockMs())

  private inline fun logTrace(message: () -> String) {
    runCatching { Log.i(TAG, message()) }
  }

  private fun formatConf(confidence: Float?): String =
    if (confidence == null) "null" else String.format(Locale.US, "%.3f", confidence)

  private fun formatScore(value: Double): String = String.format(Locale.US, "%.3f", value)

  private fun formatBranchEval(eval: DualProbeBranchEvaluation): String {
    val b = eval.branch
    return "${b.candidate.languageTag}(tok=${b.contentTokenCount}, avgLp=${formatScore(eval.avgLogProb)}, " +
      "score=${formatScore(eval.combinedScore)}, text=\"${b.lastDecodedText.take(40)}\")"
  }

  private fun formatLanguageTokenDebugSummary(
    logits: FloatArray,
    candidateTokenIds: Collection<Int>,
    tokenizer: NemotronTokenizer,
  ): String {
    if (logits.isEmpty() || candidateTokenIds.isEmpty()) return "empty"
    var maxLogit = Float.NEGATIVE_INFINITY
    for (id in candidateTokenIds) {
      if (id in logits.indices && logits[id].isFinite() && logits[id] > maxLogit) {
        maxLogit = logits[id]
      }
    }
    if (!maxLogit.isFinite()) return "non-finite"
    var sumExp = 0.0
    val baseExpSums = LinkedHashMap<String, Double>(4)
    val tokenLogits = ArrayList<Pair<Int, Float>>(candidateTokenIds.size)
    for (id in candidateTokenIds) {
      if (id !in logits.indices) continue
      val v = logits[id]
      if (!v.isFinite()) continue
      val base = tokenizer.languageBaseByTokenId[id] ?: continue
      val w = exp((v - maxLogit).toDouble())
      sumExp += w
      baseExpSums[base] = (baseExpSums[base] ?: 0.0) + w
      tokenLogits.add(id to v)
    }
    val baseProbs =
      baseExpSums.entries
        .sortedByDescending { it.value }
        .take(5)
        .joinToString(", ") { (base, w) ->
          val prob = if (sumExp > 0.0) w / sumExp else 0.0
          "$base=${String.format(Locale.US, "%.3f", prob)}"
        }
    val topLogits =
      tokenLogits
        .sortedByDescending { it.second }
        .take(5)
        .joinToString(", ") { (id, v) ->
          "<${tokenizer.languageTagByTokenId[id] ?: id}>=${String.format(Locale.US, "%.2f", v)}"
        }
    return "baseProbs={$baseProbs} topTokenLogits=[$topLogits]"
  }

  companion object {
    const val SAMPLE_RATE_HZ = 16_000
    const val DEFAULT_HOP_LENGTH = 160
    const val DEFAULT_N_FFT = 512
    const val DEFAULT_MAX_SYMBOLS_PER_FRAME = 10
    const val MASK_NEG_VALUE = -30_000.0f
    const val DEFAULT_DUAL_PROBE_MIN_CHUNKS = 3
    const val DEFAULT_DUAL_PROBE_MAX_CHUNKS = 6
    private const val DUAL_PROBE_MIN_TOKENS_FOR_EARLY_STOP = 5
    private const val DUAL_PROBE_MIN_TOKENS_OTHER_BRANCH = 2
    private const val DUAL_PROBE_MIN_CHARS_FOR_EARLY_STOP = 8
    private const val DUAL_PROBE_EARLY_STOP_MARGIN = 0.25
    private const val DUAL_PROBE_AMBIGUOUS_MARGIN = 0.15
    private const val DUAL_PROBE_SOFT_EXTENSION_CHUNKS = 2
    private const val EMPTY_BRANCH_AVG_LOG_PROB = -10.0
    private const val INITIAL_PCM_CAPACITY = 16_000 * 2
    private const val SPEECH_MIN_ABS = 1e-3f
    private const val SPEECH_MIN_RMS = 3e-4f

    fun open(
      conformerFile: File,
      candidateBackends: List<Delegate> = listOf(Delegate.GPU, Delegate.CPU),
    ): NemotronStreamingTfliteAudioTranscriber {
      val files = NemotronModelFiles.resolveFromConformer(conformerFile)
      val tokenizer = NemotronTokenizer.fromFile(files.tokenizerFile)
      val promptConfig = NemotronPromptConfig.fromFile(files.processorConfigFile)
      val preferGpu = Delegate.GPU in candidateBackends
      val allowCpuFallback = Delegate.CPU in candidateBackends || candidateBackends.isEmpty()

      val conformerRunner: NemotronConformerRunner
      val activeLabel: String
      if (preferGpu) {
        val gpuResult = runCatching { GpuCompiledNemotronConformerRunner.create(files.conformerFile) }
        if (gpuResult.isSuccess) {
          val primary = gpuResult.getOrThrow()
          conformerRunner =
            if (allowCpuFallback) {
              FallbackNemotronConformerRunner(primary = primary) {
                CpuInterpreterNemotronConformerRunner.create(files.conformerFile)
              }
            } else {
              primary
            }
          activeLabel = if (allowCpuFallback) "GPU FP16 (CPU fallback enabled)" else "GPU FP16"
        } else {
          val err = gpuResult.exceptionOrNull()
          if (!allowCpuFallback) {
            throw err ?: IllegalStateException("Nemotron GPU initialization failed")
          }
          Log.w(
            TAG,
            "Nemotron GPU unavailable or failed warm-up for ${files.conformerFile.name}; falling back to CPU",
            err,
          )
          conformerRunner = CpuInterpreterNemotronConformerRunner.create(files.conformerFile)
          activeLabel = "CPU (XNNPACK fallback)"
        }
      } else {
        conformerRunner = CpuInterpreterNemotronConformerRunner.create(files.conformerFile)
        activeLabel = "CPU (XNNPACK)"
      }

      val backend =
        try {
          TfliteNemotronStreamingBackend.create(files = files, conformerRunner = conformerRunner)
        } catch (t: Throwable) {
          runCatching { conformerRunner.close() }
          throw t
        }

      Log.i(
        TAG,
        "Loaded Nemotron Streaming TFLite conformer=${files.conformerFile.name} decoder=${files.decoderFile.name} backend=$activeLabel vocab=${backend.vocabSize}",
      )
      return NemotronStreamingTfliteAudioTranscriber(
        backend = backend,
        tokenizer = tokenizer,
        promptConfig = promptConfig,
      )
    }

    internal fun computeTokenLogProb(logits: FloatArray, tokenId: Int): Double {
      if (tokenId !in logits.indices) return EMPTY_BRANCH_AVG_LOG_PROB
      val target = logits[tokenId]
      if (!target.isFinite()) return EMPTY_BRANCH_AVG_LOG_PROB
      var maxLogit = Float.NEGATIVE_INFINITY
      for (v in logits) {
        if (v.isFinite() && v > maxLogit) maxLogit = v
      }
      if (!maxLogit.isFinite()) return EMPTY_BRANCH_AVG_LOG_PROB
      var sumExp = 0.0
      for (v in logits) {
        if (v.isFinite()) {
          sumExp += exp((v - maxLogit).toDouble())
        }
      }
      if (sumExp <= 0.0) return EMPTY_BRANCH_AVG_LOG_PROB
      return (target - maxLogit).toDouble() - ln(sumExp)
    }

    internal fun hasSpeechEnergy(samples: FloatArray): Boolean {
      var peak = 0f
      var sumSq = 0.0
      for (s in samples) {
        val a = kotlin.math.abs(s)
        if (a > peak) peak = a
        sumSq += s.toDouble() * s.toDouble()
      }
      if (peak < SPEECH_MIN_ABS) return false
      val rms = sqrt(sumSq / samples.size.coerceAtLeast(1)).toFloat()
      return rms >= SPEECH_MIN_RMS
    }

    internal fun argmaxFirst(logits: FloatArray): Int =
      argmaxFirstExcluding(logits = logits, excludedTokenIds = emptySet())

    internal fun argmaxFirstExcluding(logits: FloatArray, excludedTokenIds: Set<Int>): Int {
      if (logits.isEmpty()) return -1
      var bestIdx = -1
      var bestVal = Float.NEGATIVE_INFINITY
      for (i in 0 until logits.size) {
        if (i in excludedTokenIds) continue
        val v = logits[i]
        if (v.isNaN()) return i
        if (bestIdx < 0 || v > bestVal) {
          bestVal = v
          bestIdx = i
        }
      }
      return bestIdx
    }

    /**
     * Computes candidate-restricted softmax probabilities over [candidateTokenIds], summing regional
     * variants sharing the same normalized ISO 639-1 base language (e.g. `<en-US>` + `<en-GB>`), and
     * returns the winning base language and confidence in `[0f, 1f]`.
     */
    internal fun computeDetectedLanguageConfidence(
      logits: FloatArray,
      candidateTokenIds: Collection<Int>,
      tokenizer: NemotronTokenizer,
    ): AsrDetectedLanguage? {
      if (logits.isEmpty() || candidateTokenIds.isEmpty()) return null
      var maxLogit = Float.NEGATIVE_INFINITY
      for (id in candidateTokenIds) {
        if (id !in logits.indices) continue
        val v = logits[id]
        if (!v.isFinite()) continue
        if (v > maxLogit) maxLogit = v
      }
      if (!maxLogit.isFinite()) return null

      var sumExp = 0.0
      val baseExpSums = LinkedHashMap<String, Double>(4)
      for (id in candidateTokenIds) {
        if (id !in logits.indices) continue
        val v = logits[id]
        if (!v.isFinite()) continue
        val base = tokenizer.languageBaseByTokenId[id] ?: continue
        val w = exp((v - maxLogit).toDouble())
        sumExp += w
        baseExpSums[base] = (baseExpSums[base] ?: 0.0) + w
      }
      if (sumExp <= 0.0 || baseExpSums.isEmpty()) return null

      var bestBase: String? = null
      var bestSum = -1.0
      for ((base, expSum) in baseExpSums) {
        if (expSum > bestSum) {
          bestSum = expSum
          bestBase = base
        }
      }
      val resolvedBase = bestBase ?: return null
      val confidence = (bestSum / sumExp).toFloat().coerceIn(0f, 1f)
      return AsrDetectedLanguage(languageCode = resolvedBase, confidence = confidence)
    }

    internal fun floatToHalfBits(value: Float): Short {
      val x = java.lang.Float.floatToRawIntBits(value)
      val sign = (x ushr 16) and 0x8000
      val exp = ((x ushr 23) and 0xFF) - 127 + 15
      val man = x and 0x7FFFFF
      if (((x ushr 23) and 0xFF) == 0xFF) {
        return (sign or 0x7C00 or (if (man != 0) 0x200 else 0)).toShort()
      }
      if (exp >= 31) {
        return (sign or 0x7C00).toShort()
      }
      if (exp <= 0) {
        if (exp < -10) return sign.toShort()
        val m = man or 0x800000
        val shift = 14 - exp
        var h = m ushr shift
        val rem = m and ((1 shl shift) - 1)
        val half = 1 shl (shift - 1)
        if (rem > half || (rem == half && (h and 1) != 0)) {
          h++
        }
        return (sign or h).toShort()
      }
      var h = (exp shl 10) or (man ushr 13)
      val rem = man and 0x1FFF
      if (rem > 0x1000 || (rem == 0x1000 && (h and 1) != 0)) {
        h++
      }
      return (sign or h).toShort()
    }

    internal fun halfBitsToFloat(bits: Short): Float {
      val h = bits.toInt() and 0xFFFF
      val sign = (h and 0x8000) shl 16
      var exp = (h ushr 10) and 0x1F
      var man = h and 0x3FF
      val rawInt =
        when {
          exp == 0 -> {
            if (man == 0) {
              sign
            } else {
              var e = -1
              do {
                e++
                man = man shl 1
              } while ((man and 0x400) == 0)
              sign or ((127 - 15 - e) shl 23) or ((man and 0x3FF) shl 13)
            }
          }
          exp == 31 -> sign or 0x7F800000 or (man shl 13)
          else -> sign or ((exp - 15 + 127) shl 23) or (man shl 13)
        }
      return java.lang.Float.intBitsToFloat(rawInt)
    }
  }
}
