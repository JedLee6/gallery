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
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriberResult
import com.google.mediapipe.tasks.core.Delegate
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val TAG = "AGLiteRtLmAsr"

/** Abstraction over a LiteRT-LM [Engine] instance for unit testing. */
internal fun interface AudioLlmTranscriberBackend : AutoCloseable {
  fun transcribeWav(wavBytes: ByteArray, prompt: String): String

  override fun close() {}
}

/** Prompt/output convention used by an audio-capable LiteRT-LM model bundle. */
internal enum class AudioLlmPromptStyle(val defaultMaxNumTokens: Int) {
  GRANITE(defaultMaxNumTokens = 2048),
  QWEN3_ASR(defaultMaxNumTokens = 1024),
  FUN_ASR_NANO(defaultMaxNumTokens = 2048),
}

/** LiteRT-LM [Engine]-backed implementation of [AudioLlmTranscriberBackend]. */
private class EngineAudioLlmBackend(
  private val engine: Engine,
  private val promptStyle: AudioLlmPromptStyle = AudioLlmPromptStyle.GRANITE,
) : AudioLlmTranscriberBackend {
  override fun transcribeWav(wavBytes: ByteArray, prompt: String): String {
    val config =
      ConversationConfig(samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0))
    val contentItems =
      when {
        prompt.isEmpty() -> listOf(Content.AudioBytes(wavBytes))
        promptStyle == AudioLlmPromptStyle.FUN_ASR_NANO ->
          listOf(Content.Text(prompt), Content.AudioBytes(wavBytes))
        else -> listOf(Content.AudioBytes(wavBytes), Content.Text(prompt))
      }
    return engine.createConversation(config).use { conversation ->
      val reply = conversation.sendMessage(Contents.of(contentItems))
      reply.toString()
    }
  }

  override fun close() {
    engine.close()
  }
}

/**
 * [AudioTranscribing] adapter for audio-capable LiteRT-LM `generic_model` bundles (such as
 * `granite-speech-5.0-2b.litertlm`, `Qwen3-ASR-1.7B.litertlm`, and `Fun-ASR-Nano-2512.litertlm`)
 * that do not package `Speech2TextMetadata` for MediaPipe's `AudioTranscriber` task.
 *
 * Buffers 16 kHz mono float PCM frames streamed by [SpeechProcessorAsrService] and encodes each
 * active speech segment (or pause boundary via [finishStream]) as a 16-bit PCM WAV clip passed via
 * [Content.AudioBytes] to LiteRT-LM's audio-enabled [Engine].
 */
internal class LiteRtLmAudioTranscriber(
  private val backend: AudioLlmTranscriberBackend,
  private val sampleRateHz: Int = SpeechProcessorAsrService.SAMPLE_RATE_HZ,
  private val maxSegmentSamples: Int = MAX_SEGMENT_SAMPLES,
  private val prompt: String? = null,
  private val promptStyle: AudioLlmPromptStyle = AudioLlmPromptStyle.GRANITE,
  initialLanguageCode: String = AsrDefaults.AUTO_DETECT_LANGUAGE_CODE,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AudioTranscribing {

  @Volatile private var forcedLanguageCode: String = initialLanguageCode
  private var bufferedSamples = FloatArray(INITIAL_BUFFER_CAPACITY)
  private var bufferedCount = 0
  private var closed = false

  override fun setLanguageCode(languageCode: String) {
    forcedLanguageCode = languageCode
  }

  override fun transcribe(audioSamples: FloatArray, endOfStream: Boolean): AudioTranscriberResult {
    if (closed) {
      return emptyResult()
    }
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

    if (!hasVoiceEnergy(segmentSamples)) {
      return emptyResult()
    }

    val wavBytes = encodePcm16Wav(segmentSamples, sampleRateHz)
    val effectivePrompt = prompt ?: buildTranscriptionPrompt(forcedLanguageCode, promptStyle)
    val rawTranscript = backend.transcribeWav(wavBytes, effectivePrompt)
    val cleaned = cleanTranscript(rawTranscript)
    if (cleaned.isEmpty()) {
      return emptyResult()
    }
    val durationMs = (segmentSamples.size.toLong() * 1000L) / sampleRateHz.toLong()
    val segment = AudioTranscriberResult.Segment.create(cleaned, true, 0L, durationMs)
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
    internal const val DEFAULT_TRANSCRIPTION_PROMPT =
      "transcribe the speech with proper punctuation and capitalization."

    /**
     * Resolves [AudioLlmPromptStyle] from the bundle filename or model display name.
     */
    internal fun resolvePromptStyle(vararg identifiers: String?): AudioLlmPromptStyle {
      for (id in identifiers) {
        val lower = id?.lowercase(Locale.ROOT).orEmpty()
        when {
          lower.contains("qwen3") -> return AudioLlmPromptStyle.QWEN3_ASR
          lower.contains("fun-asr") || lower.contains("fun_asr") || lower.contains("funasr") ->
            return AudioLlmPromptStyle.FUN_ASR_NANO
        }
      }
      return AudioLlmPromptStyle.GRANITE
    }

    /**
     * Builds the instruction prompt for [promptStyle]:
     * - Granite: sentence instruction (auto-detect or forced language).
     * - Qwen3-ASR 1.7B: empty (model template handles auto-detect) or `language <Name><asr_text>`.
     * - Fun-ASR-Nano: empty (default `语音转写：`) or `语音转写成中文：`/`英文：`/`日文：`.
     */
    internal fun buildTranscriptionPrompt(
      languageCode: String?,
      promptStyle: AudioLlmPromptStyle = AudioLlmPromptStyle.GRANITE,
    ): String {
      val isAuto = AsrDefaults.isAutoDetectLanguageCode(languageCode)
      val trimmed = languageCode?.trim().orEmpty()
      val locale = if (isAuto) null else Locale.forLanguageTag(trimmed)
      val langSubtag = locale?.language?.lowercase(Locale.ROOT).orEmpty()
      val englishLanguageName =
        when (langSubtag) {
          "zh", "cmn" -> "Chinese"
          "yue" -> "Cantonese"
          else -> locale?.getDisplayLanguage(Locale.ENGLISH)?.trim().orEmpty()
        }.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }

      return when (promptStyle) {
        AudioLlmPromptStyle.QWEN3_ASR ->
          if (englishLanguageName != null) "language $englishLanguageName<asr_text>" else ""
        AudioLlmPromptStyle.FUN_ASR_NANO ->
          when (langSubtag) {
            "zh", "cmn", "yue" -> "语音转写成中文："
            "en" -> "语音转写成英文："
            "ja" -> "语音转写成日文："
            else -> ""
          }
        AudioLlmPromptStyle.GRANITE ->
          if (englishLanguageName != null) {
            "The speech is in $englishLanguageName. Transcribe it exactly with proper punctuation and capitalization; do not translate."
          } else {
            DEFAULT_TRANSCRIPTION_PROMPT
          }
      }
    }
    internal const val MAX_NUM_TOKENS = 2048
    internal const val MAX_SEGMENT_SAMPLES = 20 * 16_000
    internal const val MIN_SPEECH_SAMPLES = 2_400 // 150 ms at 16 kHz
    internal const val MIN_SPEECH_RMS = 0.005f
    private const val INITIAL_BUFFER_CAPACITY = 16_000 * 5
    private const val ASR_TEXT_TAG = "<asr_text>"

    private val CONTROL_TOKEN_REGEX = Regex("""<\|[^|>]+?\|>""")
    private val LEADING_ROLE_REGEX = Regex("""(?is)^(?:assistant|transcript|语音转写)\s*[:：]\s*""")

    /**
     * Initializes a LiteRT-LM [Engine] for [modelFile] with the LM running on [delegate] (GPU or
     * CPU) and the audio encoder fixed on [Backend.CPU] for operator compatibility.
     */
    fun open(
      modelFile: File,
      cacheDir: File,
      delegate: Delegate,
      promptStyle: AudioLlmPromptStyle = resolvePromptStyle(modelFile.name),
    ): LiteRtLmAudioTranscriber {
      val lmBackend: Backend =
        when (delegate) {
          Delegate.GPU -> Backend.GPU()
          else -> Backend.CPU()
        }
      val resolvedCacheDir =
        if (modelFile.absolutePath.startsWith("/data/local/tmp")) {
          File(cacheDir, "litertlm_asr_engine").apply { mkdirs() }.absolutePath
        } else {
          null
        }
      val engineConfig =
        EngineConfig(
          modelPath = modelFile.absolutePath,
          backend = lmBackend,
          audioBackend = Backend.CPU(),
          maxNumTokens = promptStyle.defaultMaxNumTokens,
          cacheDir = resolvedCacheDir,
        )
      val engine = Engine(engineConfig)
      try {
        engine.initialize()
      } catch (t: Throwable) {
        runCatching { engine.close() }
        Log.w(TAG, "Failed to initialize LiteRT-LM audio engine on $delegate", t)
        throw t
      }
      return LiteRtLmAudioTranscriber(
        backend = EngineAudioLlmBackend(engine = engine, promptStyle = promptStyle),
        promptStyle = promptStyle,
      )
    }

    /** Returns whether [samples] contains enough speech duration and acoustic energy to decode. */
    internal fun hasVoiceEnergy(samples: FloatArray): Boolean {
      if (samples.size < MIN_SPEECH_SAMPLES) return false
      var sumSquares = 0.0
      for (sample in samples) {
        val clamped = sample.coerceIn(-1f, 1f)
        sumSquares += clamped * clamped
      }
      val rms = sqrt(sumSquares / samples.size).toFloat()
      return rms >= MIN_SPEECH_RMS
    }

    /**
     * Strips Qwen3-ASR `<asr_text>` language prefix, LiteRT-LM control tokens, and collapses
     * extraneous whitespace from [raw].
     */
    internal fun cleanTranscript(raw: String): String {
      val trimmedRaw = raw.trim()
      val afterAsrTag =
        trimmedRaw.indexOf(ASR_TEXT_TAG).let { tagIdx ->
          if (tagIdx >= 0) trimmedRaw.substring(tagIdx + ASR_TEXT_TAG.length) else trimmedRaw
        }
      var text = CONTROL_TOKEN_REGEX.replace(afterAsrTag, "").trim()
      text = LEADING_ROLE_REGEX.replace(text, "").trim()
      return text.replace(Regex("""\s+"""), " ").trim()
    }

    /** Encodes normalized `[-1f, 1f]` mono float PCM [samples] into a 16-bit RIFF/WAVE clip. */
    internal fun encodePcm16Wav(samples: FloatArray, sampleRateHz: Int): ByteArray {
      val pcmDataSize = samples.size * 2
      val riffPayloadSize = pcmDataSize + 36
      val wav = ByteArray(44 + pcmDataSize)
      val channels = 1
      val bitsPerSample = 16
      val byteRate = sampleRateHz * channels * bitsPerSample / 8
      val blockAlign = channels * bitsPerSample / 8

      wav[0] = 'R'.code.toByte()
      wav[1] = 'I'.code.toByte()
      wav[2] = 'F'.code.toByte()
      wav[3] = 'F'.code.toByte()
      writeIntLe(wav, 4, riffPayloadSize)
      wav[8] = 'W'.code.toByte()
      wav[9] = 'A'.code.toByte()
      wav[10] = 'V'.code.toByte()
      wav[11] = 'E'.code.toByte()
      wav[12] = 'f'.code.toByte()
      wav[13] = 'm'.code.toByte()
      wav[14] = 't'.code.toByte()
      wav[15] = ' '.code.toByte()
      writeIntLe(wav, 16, 16) // PCM fmt subchunk size
      writeShortLe(wav, 20, 1) // AudioFormat = 1 (PCM)
      writeShortLe(wav, 22, channels)
      writeIntLe(wav, 24, sampleRateHz)
      writeIntLe(wav, 28, byteRate)
      writeShortLe(wav, 32, blockAlign)
      writeShortLe(wav, 34, bitsPerSample)
      wav[36] = 'd'.code.toByte()
      wav[37] = 'a'.code.toByte()
      wav[38] = 't'.code.toByte()
      wav[39] = 'a'.code.toByte()
      writeIntLe(wav, 40, pcmDataSize)

      var offset = 44
      for (sample in samples) {
        val clamped = sample.coerceIn(-1f, 1f)
        val pcm = (clamped * 32767f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        wav[offset++] = (pcm and 0xff).toByte()
        wav[offset++] = ((pcm shr 8) and 0xff).toByte()
      }
      return wav
    }

    private fun writeIntLe(dst: ByteArray, offset: Int, value: Int) {
      dst[offset] = (value and 0xff).toByte()
      dst[offset + 1] = ((value ushr 8) and 0xff).toByte()
      dst[offset + 2] = ((value ushr 16) and 0xff).toByte()
      dst[offset + 3] = ((value ushr 24) and 0xff).toByte()
    }

    private fun writeShortLe(dst: ByteArray, offset: Int, value: Int) {
      dst[offset] = (value and 0xff).toByte()
      dst[offset + 1] = ((value ushr 8) and 0xff).toByte()
    }
  }
}
