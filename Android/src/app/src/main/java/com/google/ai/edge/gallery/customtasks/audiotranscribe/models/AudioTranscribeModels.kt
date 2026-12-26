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

package com.google.ai.edge.gallery.customtasks.audiotranscribe.models

import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toEnglishName
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.SpeechEngineError
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrEngineType
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import com.google.gson.GsonBuilder
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Lifecycle phases for a long-audio Transcribe & Translation job. */
enum class AudioTranscribePhase {
  IDLE,
  PREPARING_ASR,
  TRANSCRIBING,
  TRANSLATING,
  COMPLETED,
  CANCELLED,
  ERROR,
}

/** How segments are displayed inside the Otter-style transcript list. */
enum class TranscriptViewMode {
  BILINGUAL,
  ORIGINAL_ONLY,
  TRANSLATED_ONLY,
}

/** Content included when exporting or copying the generated transcript file. */
enum class SrtExportMode {
  BILINGUAL,
  ORIGINAL_ONLY,
  TRANSLATED_ONLY,
}

/** Supported export file formats for Audio/Video Translate & Transcribe. */
enum class TranscriptExportFormat(
  val label: String,
  val extension: String,
  val mimeType: String,
) {
  TXT(label = "TXT", extension = "txt", mimeType = "text/plain"),
  SRT(label = "SRT", extension = "srt", mimeType = "application/x-subrip"),
  CSV(label = "CSV", extension = "csv", mimeType = "text/csv"),
  JSON(label = "JSON", extension = "json", mimeType = "application/json");

  /** Share-sheet MIME type compatible with Android `ACTION_SEND` handlers. */
  val shareMimeType: String
    get() = if (this == SRT) "text/plain" else mimeType
}

/** Persisted auto-saved Audio/Video Translate & Transcribe conversation record. */
data class AudioTranscribeHistorySession(
  val sessionId: String,
  val title: String,
  val startTimestampMs: Long,
  val audioUri: String?,
  val audioName: String,
  val fileDurationMs: Long,
  val isVideoFile: Boolean,
  val videoAspectRatio: Float,
  val asrModelName: String = "",
  val asrLanguageCode: String = "",
  val translationEnabled: Boolean = false,
  val targetLanguageName: String = Language.LANGUAGE_ENGLISH.name,
  val segments: List<TranscriptSegment> = emptyList(),
) {
  val segmentCount: Int
    get() = segments.size

  val transcribedCharCount: Int
    get() = segments.sumOf { it.originalText.trim().length }
}

/** One pause-delimited utterance block shown in the transcript view and exported to `.srt`. */
data class TranscriptSegment(
  val id: String,
  val index: Int,
  val startMs: Long,
  val endMs: Long,
  val originalText: String,
  val translatedText: String = "",
  val isTranslating: Boolean = false,
  val translationError: String? = null,
)

/** One PCM-16 segment split out from the streaming decoded audio along natural speaking pauses. */
data class AudioSpeechSegment(
  val index: Int,
  val startMs: Long,
  val endMs: Long,
  val pcm16Bytes: ByteArray,
)

/** UI state for the Transcribe & Translation screen. */
data class AudioTranscribeTranslationUiState(
  val selectedAudioUri: String? = null,
  val selectedAudioName: String = "",
  val fileDurationMs: Long = 0L,
  val processedDurationMs: Long = 0L,
  val progressFraction: Float = 0f,
  val playbackPositionMs: Long = 0L,
  val isPlayingAudio: Boolean = false,
  val activeSegmentId: String? = null,
  val phase: AudioTranscribePhase = AudioTranscribePhase.IDLE,
  val asrReadiness: SpeechEngineReadiness = SpeechEngineReadiness.WARMING,
  val asrModelName: String = "",
  val asrEngineType: AsrEngineType = AsrEngineType.SYSTEM_DEFAULT,
  val asrLanguageCode: String = AsrDefaults.LANGUAGE_CODE,
  val asrLanguageControlMode: AsrLanguageControlMode = AsrLanguageControlMode.FORCED_SINGLE,
  val availableAsrLanguages: List<Language> = emptyList(),
  val translationEnabled: Boolean = false,
  val selectedAiModel: Model? = null,
  val availableAiModels: List<Model> = emptyList(),
  val isInitializingAiModel: Boolean = false,
  val targetLanguage: Language = Language.LANGUAGE_ENGLISH,
  val segments: List<TranscriptSegment> = emptyList(),
  val searchQuery: String = "",
  val viewMode: TranscriptViewMode = TranscriptViewMode.BILINGUAL,
  val srtExportMode: SrtExportMode = SrtExportMode.BILINGUAL,
  val exportFormat: TranscriptExportFormat = TranscriptExportFormat.SRT,
  val showSrtPreview: Boolean = false,
  val isReaderMode: Boolean = false,
  val isUserScrolledUp: Boolean = false,
  val errorMessage: String? = null,
  val speechEngineError: SpeechEngineError? = null,
  val translatedSegmentCount: Int = 0,
  val totalSegmentsDiscovered: Int = 0,
  val isVideoFile: Boolean = false,
  val videoAspectRatio: Float = 16f / 9f,
  val quickSwitchForcingAsrModels: List<Model> = emptyList(),
  val historySessions: List<AudioTranscribeHistorySession> = emptyList(),
  val isHistorySheetOpen: Boolean = false,
  val activeSessionId: String? = null,
  val mediaPlaybackUnavailable: Boolean = false,
) {
  val isBusy: Boolean
    get() =
      phase == AudioTranscribePhase.PREPARING_ASR ||
        phase == AudioTranscribePhase.TRANSCRIBING ||
        phase == AudioTranscribePhase.TRANSLATING
}

/**
 * Pure-Kotlin streaming speech-pause segmenter for 16 kHz mono float audio.
 *
 * Accepts sequential ~100 ms frames without buffering the whole recording in memory, keeping peak
 * PCM allocation bounded to a single utterance window (at most ~18 seconds / ~576 KB) even when
 * processing 60+ minute recordings.
 */
class AudioPauseSegmenter(
  private val sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
  private val minSpeechRms: Float = DEFAULT_MIN_SPEECH_RMS,
  private val speechMultiplier: Float = DEFAULT_SPEECH_MULTIPLIER,
  private val preRollChunks: Int = DEFAULT_PRE_ROLL_CHUNKS,
  private val minSpeechChunks: Int = DEFAULT_MIN_SPEECH_CHUNKS,
  private val pauseHangoverChunks: Int = DEFAULT_PAUSE_HANGOVER_CHUNKS,
  private val softSplitChunks: Int = DEFAULT_SOFT_SPLIT_CHUNKS,
  private val microPauseChunks: Int = DEFAULT_MICRO_PAUSE_CHUNKS,
  private val maxSegmentChunks: Int = DEFAULT_MAX_SEGMENT_CHUNKS,
  private val trailingKeepChunks: Int = DEFAULT_TRAILING_KEEP_CHUNKS,
) {
  private data class ChunkFrame(
    val startMs: Long,
    val endMs: Long,
    val samples: FloatArray,
    val rms: Float,
    val isSpeech: Boolean,
  )

  private val preRoll = ArrayDeque<ChunkFrame>(preRollChunks + 1)
  private val activeChunks = mutableListOf<ChunkFrame>()
  private var totalSamplesProcessed = 0L
  private var noiseFloorRms = INITIAL_NOISE_FLOOR_RMS
  private var inSpeech = false
  private var silentRun = 0
  private var voicedCount = 0
  private var maxVoicedRms = 0f
  private var carriedFromSplit = false
  private var lastVoicedIdx = -1
  private var nextSegmentIndex = 0

  /** Feeds one sequential decoded mono float chunk and emits zero or more pause-split segments. */
  fun processChunk(samples: FloatArray): List<AudioSpeechSegment> {
    if (samples.isEmpty()) return emptyList()
    val startSample = totalSamplesProcessed
    val endSample = startSample + samples.size
    totalSamplesProcessed = endSample

    val startMs = startSample * 1000L / sampleRateHz
    val endMs = endSample * 1000L / sampleRateHz
    val rms = computeRms(samples)

    val onsetThreshold = maxOf(minSpeechRms, noiseFloorRms * speechMultiplier)
    val sustainThreshold = onsetThreshold * SUSTAIN_THRESHOLD_FACTOR
    val threshold = if (inSpeech) sustainThreshold else onsetThreshold
    val isSpeech = rms >= threshold

    // Adapt ambient noise floor only on idle quiet-to-moderate chunks so missed soft speech
    // or brief loud transients never push the threshold upward and swallow subsequent speech.
    if (!inSpeech && !isSpeech && rms in MIN_NOISE_SAMPLE_RMS..MAX_NOISE_SAMPLE_RMS) {
      val alpha = if (rms < noiseFloorRms) NOISE_FLOOR_DECAY_ALPHA else NOISE_FLOOR_RISE_ALPHA
      noiseFloorRms =
        (noiseFloorRms * (1f - alpha) + rms * alpha).coerceIn(
          MIN_NOISE_FLOOR_RMS,
          MAX_NOISE_FLOOR_RMS,
        )
    }

    val frame =
      ChunkFrame(startMs = startMs, endMs = endMs, samples = samples, rms = rms, isSpeech = isSpeech)

    if (!inSpeech) {
      if (isSpeech) {
        inSpeech = true
        activeChunks.clear()
        for (pre in preRoll) {
          activeChunks.add(pre)
        }
        preRoll.clear()
        activeChunks.add(frame)
        voicedCount = 1
        maxVoicedRms = rms
        carriedFromSplit = false
        silentRun = 0
        lastVoicedIdx = activeChunks.lastIndex
      } else {
        if (preRoll.size >= preRollChunks) {
          preRoll.removeFirst()
        }
        preRoll.addLast(frame)
      }
      return emptyList()
    }

    activeChunks.add(frame)
    if (isSpeech) {
      voicedCount++
      maxVoicedRms = maxOf(maxVoicedRms, rms)
      silentRun = 0
      lastVoicedIdx = activeChunks.lastIndex
    } else {
      silentRun++
    }

    val emitted = mutableListOf<AudioSpeechSegment>()
    if (silentRun >= pauseHangoverChunks) {
      finalizeActiveSegment(carryTail = false)?.let(emitted::add)
    } else if (activeChunks.size >= softSplitChunks && silentRun >= microPauseChunks) {
      finalizeActiveSegment(carryTail = false)?.let(emitted::add)
    } else if (activeChunks.size >= maxSegmentChunks) {
      finalizeAtLowestEnergySplit()?.let(emitted::add)
    }
    return emitted
  }

  /** Flushes any remaining active spoken audio at end-of-stream. */
  fun flush(): List<AudioSpeechSegment> {
    if (!inSpeech || activeChunks.isEmpty()) {
      resetActiveState()
      return emptyList()
    }
    val segment = finalizeActiveSegment(carryTail = false)
    return if (segment != null) listOf(segment) else emptyList()
  }

  private fun finalizeActiveSegment(carryTail: Boolean): AudioSpeechSegment? {
    val onsetThreshold = maxOf(minSpeechRms, noiseFloorRms * speechMultiplier)
    val hasEnoughSpeech =
      voicedCount >= minSpeechChunks ||
        carriedFromSplit ||
        (voicedCount >= 1 && maxVoicedRms >= onsetThreshold * STRONG_SHORT_WORD_MULTIPLIER)
    if (lastVoicedIdx < 0 || !hasEnoughSpeech) {
      if (!carryTail) resetActiveState()
      return null
    }
    val inclusiveEndIdx = minOf(activeChunks.lastIndex, lastVoicedIdx + trailingKeepChunks)
    val startIdx = 0
    val startMs = activeChunks[startIdx].startMs
    val endMs = activeChunks[inclusiveEndIdx].endMs
    val pcm16 = encodePcm16(activeChunks, inclusiveEndIdx)
    val trimmedTailChunks =
      if (inclusiveEndIdx < activeChunks.lastIndex) {
        activeChunks.subList(inclusiveEndIdx + 1, activeChunks.size).toList()
      } else {
        emptyList()
      }
    val segment =
      AudioSpeechSegment(
        index = nextSegmentIndex++,
        startMs = startMs,
        endMs = endMs,
        pcm16Bytes = pcm16,
      )
    resetActiveState()
    // Preserve trailing silent hangover frames in preRoll so rapid restarts keep leading context.
    for (chunk in trimmedTailChunks.takeLast(preRollChunks)) {
      preRoll.addLast(chunk)
    }
    return segment
  }

  private fun finalizeAtLowestEnergySplit(): AudioSpeechSegment? {
    if (activeChunks.isEmpty()) return null
    val searchStart = maxOf(minSpeechChunks + preRollChunks, (activeChunks.size * 3) / 4)
    var quietIdx = activeChunks.lastIndex
    var lowestRms = Float.MAX_VALUE
    for (i in searchStart..activeChunks.lastIndex) {
      if (activeChunks[i].rms < lowestRms) {
        lowestRms = activeChunks[i].rms
        quietIdx = i
      }
    }
    val splitEndIdx = maxOf(minSpeechChunks, quietIdx)
    val startMs = activeChunks.first().startMs
    val endMs = activeChunks[splitEndIdx].endMs
    val pcm16 = encodePcm16(activeChunks, splitEndIdx)
    val tail =
      if (splitEndIdx < activeChunks.lastIndex) {
        activeChunks.subList(splitEndIdx + 1, activeChunks.size).toList()
      } else {
        emptyList()
      }
    val segment =
      AudioSpeechSegment(
        index = nextSegmentIndex++,
        startMs = startMs,
        endMs = endMs,
        pcm16Bytes = pcm16,
      )
    resetActiveState()
    if (tail.isNotEmpty()) {
      inSpeech = true
      activeChunks.addAll(tail)
      carriedFromSplit = true
      voicedCount = tail.count { it.isSpeech }
      maxVoicedRms = tail.maxOf { it.rms }
      lastVoicedIdx = tail.indexOfLast { it.isSpeech }.let { if (it >= 0) it else tail.lastIndex }
      silentRun = if (tail.last().isSpeech) 0 else tail.size - 1 - lastVoicedIdx
    }
    return segment
  }

  private fun resetActiveState() {
    inSpeech = false
    activeChunks.clear()
    preRoll.clear()
    silentRun = 0
    voicedCount = 0
    maxVoicedRms = 0f
    carriedFromSplit = false
    lastVoicedIdx = -1
  }

  private fun encodePcm16(chunks: List<ChunkFrame>, endInclusiveIdx: Int): ByteArray {
    var totalSamples = 0
    for (i in 0..endInclusiveIdx) {
      totalSamples += chunks[i].samples.size
    }
    val bytes = ByteArray(totalSamples * 2)
    var byteIdx = 0
    for (i in 0..endInclusiveIdx) {
      val chunk = chunks[i].samples
      for (sample in chunk) {
        val pcm = (sample.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
        bytes[byteIdx++] = (pcm and 0xFF).toByte()
        bytes[byteIdx++] = ((pcm shr 8) and 0xFF).toByte()
      }
    }
    return bytes
  }

  companion object {
    const val DEFAULT_SAMPLE_RATE_HZ = 16_000
    const val CHUNK_SAMPLES = 1_600 // 100 ms at 16 kHz
    const val DEFAULT_MIN_SPEECH_RMS = 0.0045f // ~ -47 dBFS: captures quiet speech without clipping
    const val DEFAULT_SPEECH_MULTIPLIER = 2.0f
    const val DEFAULT_PRE_ROLL_CHUNKS = 3
    const val DEFAULT_MIN_SPEECH_CHUNKS = 2
    const val DEFAULT_PAUSE_HANGOVER_CHUNKS = 6 // 600 ms speaking pause triggers a segment split
    const val DEFAULT_SOFT_SPLIT_CHUNKS = 140 // 14 s soft threshold looks for brief 200 ms breaths
    const val DEFAULT_MICRO_PAUSE_CHUNKS = 2
    const val DEFAULT_MAX_SEGMENT_CHUNKS = 180 // 18 s hard cap keeps ASR/SRT blocks readable
    const val DEFAULT_TRAILING_KEEP_CHUNKS = 2

    private const val INITIAL_NOISE_FLOOR_RMS = 0.002f
    private const val MIN_NOISE_FLOOR_RMS = 0.001f
    private const val MAX_NOISE_FLOOR_RMS = 0.009f
    private const val MIN_NOISE_SAMPLE_RMS = 0.0002f
    private const val MAX_NOISE_SAMPLE_RMS = 0.012f
    private const val NOISE_FLOOR_RISE_ALPHA = 0.06f
    private const val NOISE_FLOOR_DECAY_ALPHA = 0.15f
    private const val SUSTAIN_THRESHOLD_FACTOR = 0.65f
    private const val STRONG_SHORT_WORD_MULTIPLIER = 1.35f

    fun computeRms(samples: FloatArray): Float {
      if (samples.isEmpty()) return 0f
      var sumSq = 0.0
      for (sample in samples) {
        sumSq += sample * sample
      }
      return sqrt(sumSq / samples.size).toFloat()
    }
  }
}

/** Pure-Kotlin `.srt` subtitle formatter and timestamp utility. */
object SrtFormatter {
  private const val MIN_CUE_DURATION_MS = 200L

  /** Formats milliseconds as `HH:MM:SS,mmm` (e.g. `01:02:03,045`). */
  fun formatSrtTimestamp(ms: Long): String {
    val safeMs = ms.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000L
    val millis = (safeMs % 1000L).toInt()
    val seconds = (totalSeconds % 60L).toInt()
    val totalMinutes = totalSeconds / 60L
    val minutes = (totalMinutes % 60L).toInt()
    val hours = (totalMinutes / 60L).toInt()
    return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
  }

  /** Formats milliseconds compactly for Otter-style transcript badges (`0:12` or `1:02:03`). */
  fun formatUiTimestamp(ms: Long): String {
    val safeMs = ms.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000L
    val seconds = (totalSeconds % 60L).toInt()
    val totalMinutes = totalSeconds / 60L
    val minutes = (totalMinutes % 60L).toInt()
    val hours = totalMinutes / 60L
    return if (hours > 0L) {
      String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
      String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
  }

  /** Resolves segment body text according to [mode]. */
  fun resolveSegmentBody(segment: TranscriptSegment, mode: SrtExportMode): String {
    val original = segment.originalText.trim()
    val translated = segment.translatedText.trim()
    return when (mode) {
      SrtExportMode.ORIGINAL_ONLY -> original
      SrtExportMode.TRANSLATED_ONLY -> translated.ifEmpty { original }
      SrtExportMode.BILINGUAL ->
        when {
          original.isNotEmpty() && translated.isNotEmpty() -> "$original\n$translated"
          translated.isNotEmpty() -> translated
          else -> original
        }
    }
  }

  /** Generates standard UTF-8 SubRip (`.srt`) content from [segments] according to [mode]. */
  fun formatSrt(segments: List<TranscriptSegment>, mode: SrtExportMode): String {
    val builder = StringBuilder()
    var cueNumber = 1
    for (segment in segments) {
      val body = resolveSegmentBody(segment, mode)
      if (body.isBlank()) continue
      val start = segment.startMs.coerceAtLeast(0L)
      val end = maxOf(segment.endMs, start + MIN_CUE_DURATION_MS)
      if (cueNumber > 1) {
        builder.append('\n')
      }
      builder.append(cueNumber).append('\n')
      builder.append(formatSrtTimestamp(start)).append(" --> ").append(formatSrtTimestamp(end))
      builder.append('\n').append(body).append("\n")
      cueNumber++
    }
    return builder.toString()
  }

  /** Generates plain readable `.txt` transcript blocks with timestamps. */
  fun formatTxt(segments: List<TranscriptSegment>, mode: SrtExportMode): String {
    val builder = StringBuilder()
    var blockIndex = 0
    for (segment in segments) {
      val body = resolveSegmentBody(segment, mode)
      if (body.isBlank()) continue
      if (blockIndex > 0) {
        builder.append("\n\n")
      }
      val start = segment.startMs.coerceAtLeast(0L)
      val end = maxOf(segment.endMs, start + MIN_CUE_DURATION_MS)
      builder
        .append('[')
        .append(formatUiTimestamp(start))
        .append(" - ")
        .append(formatUiTimestamp(end))
        .append("]\n")
        .append(body)
      blockIndex++
    }
    return if (builder.isEmpty()) "" else builder.append('\n').toString()
  }

  /** Generates RFC-4180 CSV content for [segments] according to [mode]. */
  fun formatCsv(segments: List<TranscriptSegment>, mode: SrtExportMode): String {
    val nonEmpty = segments.filter { resolveSegmentBody(it, mode).isNotBlank() }
    if (nonEmpty.isEmpty()) return ""
    val builder = StringBuilder()
    when (mode) {
      SrtExportMode.BILINGUAL -> builder.append("block,start_ms,end_ms,start_time,end_time,original,translation\n")
      SrtExportMode.ORIGINAL_ONLY -> builder.append("block,start_ms,end_ms,start_time,end_time,original\n")
      SrtExportMode.TRANSLATED_ONLY -> builder.append("block,start_ms,end_ms,start_time,end_time,translation\n")
    }
    nonEmpty.forEachIndexed { idx, segment ->
      val start = segment.startMs.coerceAtLeast(0L)
      val end = maxOf(segment.endMs, start + MIN_CUE_DURATION_MS)
      val original = segment.originalText.trim()
      val translated = segment.translatedText.trim().ifEmpty { original }
      builder
        .append(idx + 1)
        .append(',')
        .append(start)
        .append(',')
        .append(end)
        .append(',')
        .append(csvEscape(formatUiTimestamp(start)))
        .append(',')
        .append(csvEscape(formatUiTimestamp(end)))
      when (mode) {
        SrtExportMode.BILINGUAL ->
          builder.append(',').append(csvEscape(original)).append(',').append(csvEscape(segment.translatedText.trim()))
        SrtExportMode.ORIGINAL_ONLY ->
          builder.append(',').append(csvEscape(original))
        SrtExportMode.TRANSLATED_ONLY ->
          builder.append(',').append(csvEscape(translated))
      }
      builder.append('\n')
    }
    return builder.toString()
  }

  /** Generates formatted JSON export for [segments] according to [mode]. */
  fun formatJson(
    segments: List<TranscriptSegment>,
    mode: SrtExportMode,
    audioFileName: String = "",
  ): String {
    val nonEmpty = segments.filter { resolveSegmentBody(it, mode).isNotBlank() }
    if (nonEmpty.isEmpty()) return ""
    val items =
      nonEmpty.mapIndexed { idx, segment ->
        val start = segment.startMs.coerceAtLeast(0L)
        val end = maxOf(segment.endMs, start + MIN_CUE_DURATION_MS)
        val base =
          linkedMapOf<String, Any>(
            "block" to (idx + 1),
            "startMs" to start,
            "endMs" to end,
            "startTime" to formatUiTimestamp(start),
            "endTime" to formatUiTimestamp(end),
          )
        when (mode) {
          SrtExportMode.BILINGUAL -> {
            base["original"] = segment.originalText.trim()
            base["translation"] = segment.translatedText.trim()
          }
          SrtExportMode.ORIGINAL_ONLY -> base["original"] = segment.originalText.trim()
          SrtExportMode.TRANSLATED_ONLY ->
            base["translation"] = segment.translatedText.trim().ifEmpty { segment.originalText.trim() }
        }
        base
      }
    val root =
      linkedMapOf<String, Any>(
        "fileName" to audioFileName.trim(),
        "mode" to mode.name,
        "segments" to items,
      )
    return GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root) + "\n"
  }

  /** Formats [segments] in the requested [format] and [mode]. */
  fun formatTranscript(
    segments: List<TranscriptSegment>,
    mode: SrtExportMode,
    format: TranscriptExportFormat,
    audioFileName: String = "",
  ): String =
    when (format) {
      TranscriptExportFormat.TXT -> formatTxt(segments, mode)
      TranscriptExportFormat.SRT -> formatSrt(segments, mode)
      TranscriptExportFormat.CSV -> formatCsv(segments, mode)
      TranscriptExportFormat.JSON -> formatJson(segments, mode, audioFileName)
    }

  private fun csvEscape(value: String): String {
    val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
    if (!needsQuotes) return value
    return "\"" + value.replace("\"", "\"\"") + "\""
  }

  /** Builds a clean suggested `.srt` filename derived from the selected audio name. */
  fun buildSrtFileName(audioFileName: String): String =
    buildExportFileName(audioFileName = audioFileName, format = TranscriptExportFormat.SRT)

  /** Builds a clean suggested filename for [format] derived from the selected media name. */
  fun buildExportFileName(audioFileName: String, format: TranscriptExportFormat): String {
    val base =
      audioFileName.trim().substringAfterLast('/').substringBeforeLast('.').ifBlank {
        "transcript"
      }
    return "$base.${format.extension}"
  }
}

/** Prompt builder and response cleaner for segment-by-segment AI transcript translation. */
object AudioTranslationPromptHelper {
  const val SYSTEM_INSTRUCTION =
    "You are an accurate subtitle translator. Translate each spoken transcript segment " +
      "naturally and concisely into the requested target language. Return only the translated " +
      "text with no explanations, prefixes, or surrounding quotes."

  fun buildSegmentTranslationPrompt(text: String, targetLanguage: Language): String {
    val targetName = targetLanguage.toEnglishName()
    return buildString {
      append("Translate the following spoken transcript segment into natural ")
      append(targetName)
      append(". Preserve names and numbers accurately. Output ONLY the ")
      append(targetName)
      append(" translation:\n\n")
      append("<source_text>\n")
      append(text.trim())
      append("\n</source_text>")
    }
  }

  fun sanitizeOutput(rawOutput: String, sourceText: String): String =
    LiveTranslateLanguageHelper.sanitizeTranslationOutput(
      rawOutput = rawOutput,
      sourceText = sourceText,
    )
}
