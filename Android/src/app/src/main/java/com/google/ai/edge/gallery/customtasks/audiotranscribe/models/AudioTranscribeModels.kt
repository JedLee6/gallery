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
import com.google.ai.edge.gallery.services.asr.AsrWordTimestamp
import com.google.gson.GsonBuilder
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

const val MIN_AUDIO_PLAYBACK_SPEED = 0.2f
const val MAX_AUDIO_PLAYBACK_SPEED = 3.0f
const val DEFAULT_AUDIO_PLAYBACK_SPEED = 1.0f
val AUDIO_PLAYBACK_SPEED_PRESETS = listOf(0.5f, 1.0f, 1.5f, 2.0f, 3.0f)

/** Clamps [speed] into [0.2f, 3.0f] and rounds cleanly to 0.05x increments. */
fun normalizePlaybackSpeed(speed: Float): Float {
  if (!speed.isFinite()) return DEFAULT_AUDIO_PLAYBACK_SPEED
  val clamped = speed.coerceIn(MIN_AUDIO_PLAYBACK_SPEED, MAX_AUDIO_PLAYBACK_SPEED)
  return ((clamped * 20f).roundToInt() / 20f).coerceIn(
    MIN_AUDIO_PLAYBACK_SPEED,
    MAX_AUDIO_PLAYBACK_SPEED,
  )
}

/** Formats playback speed compactly for button badges and slider readouts (e.g. `0.2x`, `1.25x`). */
fun formatPlaybackSpeed(speed: Float): String {
  val normalized = normalizePlaybackSpeed(speed)
  val hundredths = (normalized * 100f).roundToInt()
  return if (hundredths % 10 == 0) {
    String.format(Locale.US, "%.1fx", normalized)
  } else {
    String.format(Locale.US, "%.2fx", normalized)
  }
}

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

/** Speakable word or CJK character span inside [TranscriptSegment.originalText] with media timestamps. */
data class TranscriptWordTiming(
  val startChar: Int,
  val endCharExclusive: Int,
  val startMs: Long,
  val endMs: Long,
)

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
  val wordTimings: List<TranscriptWordTiming> = emptyList(),
  val isTranslationStale: Boolean = false,
) {
  /** Null-safe accessor for Gson-deserialized legacy history records missing [wordTimings]. */
  val safeWordTimings: List<TranscriptWordTiming>
    get() {
      val raw: List<TranscriptWordTiming>? = wordTimings
      return raw.orEmpty()
    }
}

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
  val playbackSpeed: Float = DEFAULT_AUDIO_PLAYBACK_SPEED,
  val activeSegmentId: String? = null,
  val phase: AudioTranscribePhase = AudioTranscribePhase.IDLE,
  val asrReadiness: SpeechEngineReadiness = SpeechEngineReadiness.WARMING,
  val asrModelName: String = "",
  val asrEngineType: AsrEngineType = AsrEngineType.SYSTEM_DEFAULT,
  val asrLanguageCode: String = AsrDefaults.LANGUAGE_CODE,
  val asrLanguageControlMode: AsrLanguageControlMode = AsrLanguageControlMode.FORCED_SINGLE,
  val availableAsrLanguages: List<Language> = emptyList(),
  val asrSupportsWordTimestamps: Boolean = false,
  val translationEnabled: Boolean = false,
  val streamingTranslationEnabled: Boolean = true,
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
  val fullscreenSubtitleSettings: FullscreenSubtitleSettings = FullscreenSubtitleSettings(),
  val isExportingSubtitledVideo: Boolean = false,
  val subtitledVideoExportProgress: Float = 0f,
  val exportedSubtitledVideoUri: String? = null,
  val exportedSubtitledVideoName: String? = null,
  val subtitledVideoExportError: String? = null,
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
 * PCM allocation bounded to a single utterance window (at most ~8 seconds / ~256 KB) even when
 * processing 60+ minute recordings, producing subtitle-paced audio segments.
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
  private var softSilentRun = 0
  private var voicedCount = 0
  private var maxVoicedRms = 0f
  private var activeSpeechEmaRms = 0f
  private var carriedFromSplit = false
  private var lastVoicedIdx = -1
  private var lastSoftVoicedIdx = -1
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
        activeSpeechEmaRms = rms
        carriedFromSplit = false
        silentRun = 0
        softSilentRun = 0
        lastVoicedIdx = activeChunks.lastIndex
        lastSoftVoicedIdx = activeChunks.lastIndex
      } else {
        if (preRoll.size >= preRollChunks) {
          preRoll.removeFirst()
        }
        preRoll.addLast(frame)
      }
      return emptyList()
    }

    activeChunks.add(frame)
    // Use an adaptive relative pause floor once speech is established so low-level background
    // music or room ambience in videos does not prevent silence pauses from splitting segments.
    val adaptivePauseThreshold =
      if (voicedCount >= minSpeechChunks) {
        maxOf(
          sustainThreshold,
          minOf(activeSpeechEmaRms * PAUSE_RELATIVE_RATIO, MAX_ADAPTIVE_PAUSE_RMS),
        )
      } else {
        sustainThreshold
      }
    val softPauseThreshold =
      if (voicedCount >= minSpeechChunks) {
        maxOf(
          adaptivePauseThreshold,
          minOf(activeSpeechEmaRms * SOFT_PAUSE_RELATIVE_RATIO, MAX_SOFT_PAUSE_RMS),
        )
      } else {
        adaptivePauseThreshold
      }

    val isPauseChunk = !isSpeech || rms < adaptivePauseThreshold
    if (!isPauseChunk) {
      voicedCount++
      maxVoicedRms = maxOf(maxVoicedRms, rms)
      if (rms >= onsetThreshold) {
        activeSpeechEmaRms =
          if (activeSpeechEmaRms <= 0f) rms
          else activeSpeechEmaRms * (1f - ACTIVE_SPEECH_EMA_ALPHA) + rms * ACTIVE_SPEECH_EMA_ALPHA
      }
      silentRun = 0
      lastVoicedIdx = activeChunks.lastIndex
    } else {
      silentRun++
    }

    if (rms >= softPauseThreshold) {
      softSilentRun = 0
      lastSoftVoicedIdx = activeChunks.lastIndex
    } else {
      softSilentRun++
    }

    val emitted = mutableListOf<AudioSpeechSegment>()
    if (silentRun >= pauseHangoverChunks) {
      finalizeActiveSegment(carryTail = false)?.let(emitted::add)
    } else if (activeChunks.size >= softSplitChunks && softSilentRun >= microPauseChunks) {
      finalizeActiveSegment(carryTail = false, preferredEndVoicedIdx = lastSoftVoicedIdx)
        ?.let(emitted::add)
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

  private fun finalizeActiveSegment(
    carryTail: Boolean,
    preferredEndVoicedIdx: Int = lastVoicedIdx,
  ): AudioSpeechSegment? {
    val onsetThreshold = maxOf(minSpeechRms, noiseFloorRms * speechMultiplier)
    val hasEnoughSpeech =
      voicedCount >= minSpeechChunks ||
        carriedFromSplit ||
        (voicedCount >= 1 && maxVoicedRms >= onsetThreshold * STRONG_SHORT_WORD_MULTIPLIER)
    val effectiveLastVoicedIdx =
      if (preferredEndVoicedIdx >= 0) preferredEndVoicedIdx else lastVoicedIdx
    if (effectiveLastVoicedIdx < 0 || !hasEnoughSpeech) {
      if (!carryTail) resetActiveState()
      return null
    }
    val inclusiveEndIdx = minOf(activeChunks.lastIndex, effectiveLastVoicedIdx + trailingKeepChunks)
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
      activeSpeechEmaRms = maxVoicedRms
      lastVoicedIdx = tail.indexOfLast { it.isSpeech }.let { if (it >= 0) it else tail.lastIndex }
      lastSoftVoicedIdx = lastVoicedIdx
      silentRun = if (tail.last().isSpeech) 0 else tail.size - 1 - lastVoicedIdx
      softSilentRun = silentRun
    }
    return segment
  }

  private fun resetActiveState() {
    inSpeech = false
    activeChunks.clear()
    preRoll.clear()
    silentRun = 0
    softSilentRun = 0
    voicedCount = 0
    maxVoicedRms = 0f
    activeSpeechEmaRms = 0f
    carriedFromSplit = false
    lastVoicedIdx = -1
    lastSoftVoicedIdx = -1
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
    const val DEFAULT_PAUSE_HANGOVER_CHUNKS = 4 // 400 ms speaking pause triggers a subtitle segment split
    const val DEFAULT_SOFT_SPLIT_CHUNKS = 45 // 4.5 s soft threshold looks for brief 200 ms breaths/dips
    const val DEFAULT_MICRO_PAUSE_CHUNKS = 2
    const val DEFAULT_MAX_SEGMENT_CHUNKS = 80 // 8.0 s hard cap keeps ASR/SRT blocks subtitle-sized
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
    private const val ACTIVE_SPEECH_EMA_ALPHA = 0.15f
    private const val PAUSE_RELATIVE_RATIO = 0.10f
    private const val MAX_ADAPTIVE_PAUSE_RMS = 0.015f
    private const val SOFT_PAUSE_RELATIVE_RATIO = 0.18f
    private const val MAX_SOFT_PAUSE_RMS = 0.024f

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

/**
 * Splits multi-sentence or overly long ASR transcripts into concise video-subtitle cues while
 * proportionally distributing the source segment's `[startMs, endMs]` time span.
 */
object SubtitleSegmentSplitter {
  const val DEFAULT_MAX_LATIN_CHARS = 72
  const val DEFAULT_MAX_CJK_CHARS = 28
  private const val MIN_SPLITTABLE_DURATION_MS = 1_600L
  private const val MIN_SUB_CUE_DURATION_MS = 350L
  private const val MIN_LONG_SPLIT_CUE_DURATION_MS = 800L
  private const val MIN_CLAUSE_LATIN_CHARS = 14
  private const val MIN_CLAUSE_CJK_CHARS = 6
  private const val MIN_CLAUSE_WORDS = 2

  private val ABBREVIATIONS =
    setOf(
      "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "etc", "fig", "no", "inc", "ltd",
      "e.g", "i.e", "u.s", "u.k", "a.m", "p.m",
    )

  private val CLOSING_WRAPPERS = setOf('"', '\'', '”', '’', '」', '』', '】', '）', ')', ']')
  private val CJK_SENTENCE_ENDERS = setOf('。', '！', '？')
  private val LATIN_SENTENCE_ENDERS = setOf('.', '!', '?')
  private val CLAUSE_PUNCTUATION = setOf(',', '，', '、', ';', '；', ':', '：', '—', '–')

  fun splitToSubtitleSegments(
    startMs: Long,
    endMs: Long,
    text: String,
    startingIndex: Int = 0,
    maxLatinChars: Int = DEFAULT_MAX_LATIN_CHARS,
    maxCjkChars: Int = DEFAULT_MAX_CJK_CHARS,
    asrWordTimings: List<AsrWordTimestamp> = emptyList(),
  ): List<TranscriptSegment> {
    val normalized = text.trim().replace(Regex("\\s+"), " ")
    if (normalized.isEmpty()) return emptyList()

    val safeStart = startMs.coerceAtLeast(0L)
    val safeEnd = maxOf(endMs, safeStart + 200L)
    val totalDurationMs = safeEnd - safeStart

    val sentenceCues = mergeTinySentenceCues(splitSentences(normalized), totalDurationMs)
    val weights = sentenceCues.map { cueWeight(it) }
    val totalWeight = weights.sum().coerceAtLeast(1L)

    val finalCues = mutableListOf<String>()
    for (i in sentenceCues.indices) {
      val cue = sentenceCues[i]
      val estDurationMs = (totalDurationMs * weights[i]) / totalWeight
      val limit = if (isCjkDominant(cue)) maxCjkChars else maxLatinChars
      if (cue.length > limit && estDurationMs >= MIN_SPLITTABLE_DURATION_MS) {
        val maxPartsByDuration =
          (estDurationMs / MIN_LONG_SPLIT_CUE_DURATION_MS).toInt().coerceAtLeast(1)
        finalCues += splitLongCue(cue, maxChars = limit, maxParts = maxPartsByDuration)
      } else {
        finalCues += cue
      }
    }

    val resolvedCues = finalCues.ifEmpty { listOf(normalized) }
    if (asrWordTimings.isEmpty()) {
      return distributeTimestamps(
        cues = resolvedCues,
        startMs = safeStart,
        endMs = safeEnd,
        startingIndex = startingIndex,
      )
    }
    val alignedFullWords =
      TranscriptWordAligner.alignWords(
        text = normalized,
        segmentStartMs = safeStart,
        segmentEndMs = safeEnd,
        asrWordTimings = asrWordTimings,
      )
    if (alignedFullWords.isEmpty()) {
      return distributeTimestamps(
        cues = resolvedCues,
        startMs = safeStart,
        endMs = safeEnd,
        startingIndex = startingIndex,
      )
    }
    return buildWordAlignedSubtitleSegments(
      fullText = normalized,
      cues = resolvedCues,
      fullTextWords = alignedFullWords,
      startMs = safeStart,
      endMs = safeEnd,
      startingIndex = startingIndex,
    )
  }

  private fun buildWordAlignedSubtitleSegments(
    fullText: String,
    cues: List<String>,
    fullTextWords: List<TranscriptWordTiming>,
    startMs: Long,
    endMs: Long,
    startingIndex: Int,
  ): List<TranscriptSegment> {
    if (cues.size == 1) {
      val trimmedCue = cues[0]
      val cueWords =
        if (trimmedCue == fullText) {
          fullTextWords
        } else {
          sliceWordTimingsForCue(
            cue = trimmedCue,
            cueStartInFull = fullText.indexOf(trimmedCue).coerceAtLeast(0),
            fullTextWords = fullTextWords,
          )
        }
      return listOf(
        TranscriptSegment(
          id = UUID.randomUUID().toString(),
          index = startingIndex,
          startMs = startMs,
          endMs = endMs,
          originalText = trimmedCue,
          wordTimings = cueWords,
        )
      )
    }

    val cueWordLists = ArrayList<List<TranscriptWordTiming>>(cues.size)
    var searchCursor = 0
    var fallbackWordCursor = 0
    for (cue in cues) {
      val foundAt = fullText.indexOf(cue, startIndex = searchCursor)
      val sliced =
        if (foundAt >= 0) {
          searchCursor = foundAt + cue.length
          val direct = sliceWordTimingsForCue(cue, foundAt, fullTextWords)
          val lastConsumed =
            fullTextWords.indexOfLast { w ->
              w.startChar >= foundAt && w.endCharExclusive <= foundAt + cue.length
            }
          if (lastConsumed >= fallbackWordCursor) {
            fallbackWordCursor = lastConsumed + 1
          }
          direct
        } else {
          // Rare fallback if mergeTinySentenceCues altered intervening spacing: consume next tokens
          val cueTokens = TranscriptWordAligner.tokenizeDisplayWords(cue)
          val mapped = ArrayList<TranscriptWordTiming>(cueTokens.size)
          for (tok in cueTokens) {
            if (fallbackWordCursor < fullTextWords.size) {
              val w = fullTextWords[fallbackWordCursor++]
              mapped.add(
                TranscriptWordTiming(
                  startChar = tok.startChar,
                  endCharExclusive = tok.endCharExclusive,
                  startMs = w.startMs,
                  endMs = w.endMs,
                )
              )
            }
          }
          mapped
        }
      cueWordLists.add(sliced)
    }

    val totalDuration = (endMs - startMs).coerceAtLeast(1L)
    val weights = cues.map { cueWeight(it) }
    val totalWeight = weights.sum().coerceAtLeast(1L)
    val minStepMs = if (totalDuration >= cues.size * 250L) 250L else 1L

    val result = ArrayList<TranscriptSegment>(cues.size)
    var curStart = startMs
    var cumWeight = 0L
    for (i in cues.indices) {
      cumWeight += weights[i]
      val remaining = cues.size - 1 - i
      val curEnd =
        if (i == cues.lastIndex) {
          endMs
        } else {
          val minAllowed = curStart + minStepMs
          val maxAllowed = maxOf(minAllowed, endMs - remaining * minStepMs)
          val nextFirstWordStart = cueWordLists[i + 1].firstOrNull()?.startMs
          val idealEnd =
            nextFirstWordStart ?: (startMs + (totalDuration * cumWeight) / totalWeight)
          idealEnd.coerceIn(minAllowed, maxAllowed)
        }
      result.add(
        TranscriptSegment(
          id = UUID.randomUUID().toString(),
          index = startingIndex + i,
          startMs = curStart,
          endMs = curEnd,
          originalText = cues[i],
          wordTimings = cueWordLists[i],
        )
      )
      curStart = curEnd
    }
    return result
  }

  private fun sliceWordTimingsForCue(
    cue: String,
    cueStartInFull: Int,
    fullTextWords: List<TranscriptWordTiming>,
  ): List<TranscriptWordTiming> {
    val cueEndInFull = cueStartInFull + cue.length
    val out = ArrayList<TranscriptWordTiming>()
    for (w in fullTextWords) {
      if (w.startChar >= cueStartInFull && w.endCharExclusive <= cueEndInFull) {
        val localStart = (w.startChar - cueStartInFull).coerceIn(0, cue.length)
        val localEnd = (w.endCharExclusive - cueStartInFull).coerceIn(localStart, cue.length)
        if (localEnd > localStart) {
          out.add(
            TranscriptWordTiming(
              startChar = localStart,
              endCharExclusive = localEnd,
              startMs = w.startMs,
              endMs = w.endMs,
            )
          )
        }
      }
    }
    return out
  }

  internal fun splitSentences(text: String): List<String> {
    val cues = mutableListOf<String>()
    var cueStart = 0
    var i = 0
    while (i < text.length) {
      val ch = text[i]
      if (ch in CJK_SENTENCE_ENDERS) {
        var end = i + 1
        while (end < text.length && text[end] in CJK_SENTENCE_ENDERS) {
          end++
        }
        while (end < text.length && text[end] in CLOSING_WRAPPERS) {
          end++
        }
        val slice = text.substring(cueStart, end).trim()
        if (slice.isNotEmpty()) cues += slice
        cueStart = end
        while (cueStart < text.length && text[cueStart].isWhitespace()) {
          cueStart++
        }
        i = cueStart
        continue
      }

      if (ch in LATIN_SENTENCE_ENDERS) {
        var end = i + 1
        val isEllipsis = ch == '.' && end < text.length && text[end] == '.'
        while (end < text.length && text[end] in LATIN_SENTENCE_ENDERS) {
          end++
        }
        val isAbbrev = ch == '.' && !isEllipsis && isAbbreviationOrDecimal(text, dotIndex = i)
        var afterWrappers = end
        while (afterWrappers < text.length && text[afterWrappers] in CLOSING_WRAPPERS) {
          afterWrappers++
        }
        val hasTrailingSpace =
          afterWrappers < text.length && text[afterWrappers].isWhitespace()
        val nextNonSpaceIdx =
          if (hasTrailingSpace) {
            var idx = afterWrappers
            while (idx < text.length && text[idx].isWhitespace()) idx++
            idx
          } else {
            -1
          }
        val startsNewSentence =
          nextNonSpaceIdx in text.indices && !text[nextNonSpaceIdx].isLowerCase()

        if (!isAbbrev && hasTrailingSpace && startsNewSentence) {
          val slice = text.substring(cueStart, afterWrappers).trim()
          if (slice.isNotEmpty()) cues += slice
          cueStart = nextNonSpaceIdx
          i = cueStart
          continue
        }
        i = end
        continue
      }
      i++
    }
    if (cueStart < text.length) {
      val tail = text.substring(cueStart).trim()
      if (tail.isNotEmpty()) cues += tail
    }
    return cues.ifEmpty { listOf(text) }
  }

  private fun isAbbreviationOrDecimal(text: String, dotIndex: Int): Boolean {
    val prev = if (dotIndex > 0) text[dotIndex - 1] else '\u0000'
    val next = if (dotIndex + 1 < text.length) text[dotIndex + 1] else '\u0000'
    if (prev.isDigit() && next.isDigit()) return true

    // Walk backward to the start of the token preceding the dot.
    var start = dotIndex - 1
    while (start >= 0 && !text[start].isWhitespace()) {
      start--
    }
    val token = text.substring(start + 1, dotIndex).trimStart('"', '\'', '(', '[')
    if (token.isEmpty()) return true
    val normalized = token.lowercase(Locale.US)
    if (normalized in ABBREVIATIONS) return true
    // Single initial letter (e.g., "J. Smith") or dotted acronym ("U.S.A.")
    if (token.length == 1 && token[0].isLetter()) return true
    if (token.contains('.') && token.all { it.isLetter() || it == '.' }) return true
    return false
  }

  private fun mergeTinySentenceCues(cues: List<String>, totalDurationMs: Long): List<String> {
    if (cues.size <= 1) return cues
    val maxCues = (totalDurationMs / MIN_SUB_CUE_DURATION_MS).toInt().coerceAtLeast(1)
    if (cues.size <= maxCues) return cues

    val merged = cues.toMutableList()
    while (merged.size > maxCues && merged.size > 1) {
      // Merge the shortest adjacent pair.
      var bestIdx = 0
      var bestLen = Int.MAX_VALUE
      for (i in 0 until merged.lastIndex) {
        val combinedLen = merged[i].length + merged[i + 1].length
        if (combinedLen < bestLen) {
          bestLen = combinedLen
          bestIdx = i
        }
      }
      val separator = if (isCjkDominant(merged[bestIdx]) && isCjkDominant(merged[bestIdx + 1])) "" else " "
      merged[bestIdx] = merged[bestIdx] + separator + merged[bestIdx + 1]
      merged.removeAt(bestIdx + 1)
    }
    return merged
  }

  private fun splitLongCue(cue: String, maxChars: Int, maxParts: Int): List<String> {
    if (cue.length <= maxChars || maxParts <= 1) return listOf(cue)
    val cjk = isCjkDominant(cue)
    val desiredParts =
      minOf(maxParts, ceil(cue.length.toDouble() / maxChars.toDouble()).toInt()).coerceAtLeast(2)
    return splitBalancedRecursive(
      text = cue,
      remainingParts = desiredParts,
      maxChars = maxChars,
      cjk = cjk,
    )
  }

  private fun splitBalancedRecursive(
    text: String,
    remainingParts: Int,
    maxChars: Int,
    cjk: Boolean,
  ): List<String> {
    val trimmed = text.trim()
    if (remainingParts <= 1 || trimmed.length <= (maxChars * 1.15f).toInt()) {
      return if (trimmed.isEmpty()) emptyList() else listOf(trimmed)
    }
    val targetSplit = trimmed.length / remainingParts
    val splitPos = findBestSplitPosition(trimmed, targetSplit = targetSplit, cjk = cjk)
    if (splitPos <= 0 || splitPos >= trimmed.length) {
      return listOf(trimmed)
    }
    val left = trimmed.substring(0, splitPos).trim()
    val right = trimmed.substring(splitPos).trim()
    if (left.isEmpty() || right.isEmpty()) {
      return listOf(trimmed)
    }
    return listOf(left) +
      splitBalancedRecursive(
        text = right,
        remainingParts = remainingParts - 1,
        maxChars = maxChars,
        cjk = cjk,
      )
  }

  private fun findBestSplitPosition(text: String, targetSplit: Int, cjk: Boolean): Int {
    val minSideChars = if (cjk) MIN_CLAUSE_CJK_CHARS else MIN_CLAUSE_LATIN_CHARS
    if (text.length < minSideChars * 2) return -1

    // 1. Prefer clause punctuation near the target split point.
    var bestPunctSplit = -1
    var bestPunctDist = Int.MAX_VALUE
    for (i in minSideChars until (text.length - minSideChars)) {
      if (text[i] in CLAUSE_PUNCTUATION) {
        val candidateEnd = i + 1
        if (candidateEnd < text.length && isValidSplitSides(text, candidateEnd, cjk)) {
          val dist = kotlin.math.abs(candidateEnd - targetSplit)
          if (dist < bestPunctDist) {
            bestPunctDist = dist
            bestPunctSplit = candidateEnd
          }
        }
      }
    }
    val maxPunctDeviation = (text.length * 0.30f).toInt().coerceAtLeast(minSideChars)
    if (bestPunctSplit > 0 && bestPunctDist <= maxPunctDeviation) {
      return bestPunctSplit
    }

    // 2. For space-separated languages, split at the whitespace closest to targetSplit.
    if (!cjk) {
      var bestSpace = -1
      var bestSpaceDist = Int.MAX_VALUE
      for (i in minSideChars until (text.length - minSideChars)) {
        if (text[i].isWhitespace() && isValidSplitSides(text, i, cjk = false)) {
          val dist = kotlin.math.abs(i - targetSplit)
          if (dist < bestSpaceDist) {
            bestSpaceDist = dist
            bestSpace = i
          }
        }
      }
      if (bestSpace > 0) return bestSpace
    }

    // 3. For CJK without punctuation, split cleanly on character boundary near targetSplit.
    return targetSplit.coerceIn(minSideChars, text.length - minSideChars)
  }

  private fun isValidSplitSides(text: String, splitPos: Int, cjk: Boolean): Boolean {
    val left = text.substring(0, splitPos).trim()
    val right = text.substring(splitPos).trim()
    val minChars = if (cjk) MIN_CLAUSE_CJK_CHARS else MIN_CLAUSE_LATIN_CHARS
    if (left.length < minChars || right.length < minChars) return false
    if (!cjk) {
      val leftWords = left.split(' ').count { it.isNotBlank() }
      val rightWords = right.split(' ').count { it.isNotBlank() }
      if (leftWords < MIN_CLAUSE_WORDS || rightWords < MIN_CLAUSE_WORDS) return false
    }
    return true
  }

  private fun distributeTimestamps(
    cues: List<String>,
    startMs: Long,
    endMs: Long,
    startingIndex: Int,
  ): List<TranscriptSegment> {
    if (cues.isEmpty()) return emptyList()
    if (cues.size == 1) {
      return listOf(
        TranscriptSegment(
          id = UUID.randomUUID().toString(),
          index = startingIndex,
          startMs = startMs,
          endMs = endMs,
          originalText = cues[0],
        )
      )
    }
    val totalDuration = endMs - startMs
    val weights = cues.map { cueWeight(it) }
    val totalWeight = weights.sum().coerceAtLeast(1L)
    val minStepMs = if (totalDuration >= cues.size * 250L) 250L else 1L

    val result = ArrayList<TranscriptSegment>(cues.size)
    var curStart = startMs
    var cumWeight = 0L
    for (i in cues.indices) {
      cumWeight += weights[i]
      val remaining = cues.size - 1 - i
      val curEnd =
        if (i == cues.lastIndex) {
          endMs
        } else {
          val idealEnd = startMs + (totalDuration * cumWeight) / totalWeight
          val minAllowed = curStart + minStepMs
          val maxAllowed = endMs - remaining * minStepMs
          idealEnd.coerceIn(minAllowed, maxOf(minAllowed, maxAllowed))
        }
      result.add(
        TranscriptSegment(
          id = UUID.randomUUID().toString(),
          index = startingIndex + i,
          startMs = curStart,
          endMs = curEnd,
          originalText = cues[i],
        )
      )
      curStart = curEnd
    }
    return result
  }

  private fun cueWeight(cue: String): Long =
    cue.count { !it.isWhitespace() }.coerceAtLeast(1).toLong()

  internal fun isCjkDominant(text: String): Boolean {
    var cjkCount = 0
    var nonSpaceCount = 0
    for (ch in text) {
      if (ch.isWhitespace()) continue
      nonSpaceCount++
      if (isCjkChar(ch)) cjkCount++
    }
    return nonSpaceCount > 0 && cjkCount * 3 >= nonSpaceCount
  }

  private fun isCjkChar(ch: Char): Boolean {
    val block = Character.UnicodeBlock.of(ch)
    return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
      block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
      block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
      block == Character.UnicodeBlock.HIRAGANA ||
      block == Character.UnicodeBlock.KATAKANA ||
      block == Character.UnicodeBlock.HANGUL_SYLLABLES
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

  /** Formats millisecond word timestamps compactly (e.g. `00:12.45` or `1:02:12.4`). */
  fun formatWordTimestampMs(ms: Long): String {
    val safeMs = ms.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    val centiseconds = ((safeMs % 1000L) / 10L).toInt()
    return if (hours > 0L) {
      val tenths = centiseconds / 10
      String.format(Locale.US, "%d:%02d:%02d.%d", hours, minutes, seconds, tenths)
    } else {
      String.format(Locale.US, "%02d:%02d.%02d", minutes, seconds, centiseconds)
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
  private const val MAX_NEIGHBOR_CONTEXT_CHARS = 180
  private val LEAKED_CONTEXT_BLOCK_REGEX =
    Regex("""(?is)<(?:prev_context|next_context)>.*?</(?:prev_context|next_context)>""")
  private val LEAKED_CONTEXT_TAG_REGEX =
    Regex("""(?is)</?(?:prev_context|next_context|source_text|translation|translated_text)(?:\s+[^>]*)?>""")

  const val SYSTEM_INSTRUCTION =
    "You are an accurate subtitle translator. Translate only the text inside <source_text> " +
      "into natural, concise subtitles in the requested target language. When optional " +
      "<prev_context> or <next_context> tags are provided, use them strictly as read-only " +
      "surrounding context for pronoun gender, tense, and domain continuity—never translate " +
      "or repeat context text. Return only the translated <source_text> with no explanations, " +
      "prefixes, tags, or surrounding quotes."

  fun buildSegmentTranslationPrompt(
    text: String,
    targetLanguage: Language,
    prevContext: String? = null,
    nextContext: String? = null,
  ): String {
    val targetName = targetLanguage.toEnglishName()
    val cleanPrev = clipPrevContext(prevContext)
    val cleanNext = clipNextContext(nextContext)
    val hasContext = cleanPrev.isNotEmpty() || cleanNext.isNotEmpty()

    return buildString {
      if (hasContext) {
        append("Translate ONLY the <source_text> subtitle segment below into natural ")
        append(targetName)
        append(
          ". Use <prev_context> and <next_context> strictly as read-only surrounding context to " +
            "preserve pronoun gender, tense, and phrasing continuity. Do NOT translate, repeat, " +
            "or include <prev_context> or <next_context>. Preserve names and numbers accurately. "
        )
        append("Output ONLY the ")
        append(targetName)
        append(" translation of <source_text>:\n\n")
      } else {
        append("Translate the following spoken transcript segment into natural ")
        append(targetName)
        append(". Preserve names and numbers accurately. Output ONLY the ")
        append(targetName)
        append(" translation:\n\n")
      }
      if (cleanPrev.isNotEmpty()) {
        append("<prev_context>\n")
        append(cleanPrev)
        append("\n</prev_context>\n\n")
      }
      append("<source_text>\n")
      append(text.trim())
      append("\n</source_text>")
      if (cleanNext.isNotEmpty()) {
        append("\n\n<next_context>\n")
        append(cleanNext)
        append("\n</next_context>")
      }
    }
  }

  /** Resolves compact read-only `<prev_context>` and `<next_context>` lines around [index]. */
  fun resolveNeighborContext(
    segments: List<TranscriptSegment>,
    index: Int,
  ): Pair<String?, String?> {
    if (index !in segments.indices) return null to null
    var prev: String? = null
    for (i in (index - 1) downTo 0) {
      val candidate = normalizeWhitespace(segments[i].originalText)
      if (candidate.isNotEmpty()) {
        prev = candidate
        break
      }
    }
    var next: String? = null
    for (i in (index + 1) until segments.size) {
      val candidate = normalizeWhitespace(segments[i].originalText)
      if (candidate.isNotEmpty()) {
        next = candidate
        break
      }
    }
    return prev to next
  }

  fun sanitizeOutput(rawOutput: String, sourceText: String): String {
    val withoutContextBlocks = LEAKED_CONTEXT_BLOCK_REGEX.replace(rawOutput, " ")
    val withoutTags = LEAKED_CONTEXT_TAG_REGEX.replace(withoutContextBlocks, "").trim()
    return LiveTranslateLanguageHelper.sanitizeTranslationOutput(
      rawOutput = withoutTags,
      sourceText = sourceText,
    )
  }

  private fun normalizeWhitespace(raw: String?): String =
    raw?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()

  private fun clipPrevContext(raw: String?): String {
    val normalized = normalizeWhitespace(raw)
    if (normalized.length <= MAX_NEIGHBOR_CONTEXT_CHARS) return normalized
    val tail = normalized.takeLast(MAX_NEIGHBOR_CONTEXT_CHARS)
    val firstSpace = tail.indexOfFirst { it.isWhitespace() }
    return if (firstSpace in 1 until (tail.length - 12)) {
      tail.substring(firstSpace + 1).trim()
    } else {
      tail.trim()
    }
  }

  private fun clipNextContext(raw: String?): String {
    val normalized = normalizeWhitespace(raw)
    if (normalized.length <= MAX_NEIGHBOR_CONTEXT_CHARS) return normalized
    val head = normalized.take(MAX_NEIGHBOR_CONTEXT_CHARS)
    val lastSpace = head.indexOfLast { it.isWhitespace() }
    return if (lastSpace > 12) {
      head.substring(0, lastSpace).trim()
    } else {
      head.trim()
    }
  }
}

/** Which subtitle tracks are overlaid in fullscreen video playback. */
enum class FullscreenSubtitleVisibility {
  BOTH,
  ORIGINAL_ONLY,
  TRANSLATED_ONLY,
  HIDDEN,
}

/** Subtitle text scale presets for fullscreen video playback. */
enum class FullscreenSubtitleTextSize(val originalSp: Float, val translatedSp: Float) {
  SMALL(originalSp = 14f, translatedSp = 12f),
  MEDIUM(originalSp = 17f, translatedSp = 15f),
  LARGE(originalSp = 21f, translatedSp = 18f),
  EXTRA_LARGE(originalSp = 25f, translatedSp = 21f),
}

/** Subtitle foreground text colors for fullscreen video playback. */
enum class FullscreenSubtitleColor(val argb: Long) {
  WHITE(0xFFFFFFFFL),
  YELLOW(0xFFFFEB3BL),
  CYAN(0xFF4DD0E1L),
  GREEN(0xFF81C784L),
}

/** Subtitle backdrop style rendered in fullscreen preview and burned-in video export. */
enum class FullscreenSubtitleBackdropStyle {
  DARK_PILL,
  HIGH_CONTRAST_BOX,
  NONE,
}

/** Target export resolution / speed profile for video export with burned-in subtitles. */
enum class SubtitledVideoExportResolution(val maxShortEdgePx: Int?) {
  ORIGINAL(maxShortEdgePx = null),
  FAST_720P(maxShortEdgePx = 720),
}

const val DEFAULT_SUBTITLE_CENTER_X = 0.5f
const val DEFAULT_SUBTITLE_CENTER_Y = 0.84f
const val DEFAULT_SUBTITLE_WIDTH_FRACTION = 0.82f
const val DEFAULT_SUBTITLE_TEXT_SCALE = 1.0f
const val MIN_SUBTITLE_WIDTH_FRACTION = 0.28f
const val MAX_SUBTITLE_WIDTH_FRACTION = 0.96f
const val MIN_SUBTITLE_TEXT_SCALE = 0.65f
const val MAX_SUBTITLE_TEXT_SCALE = 2.20f
const val SUBTITLE_REFERENCE_SHORT_DP = 390f

/** User-configurable appearance and layout settings for fullscreen video subtitles. */
data class FullscreenSubtitleSettings(
  val visibility: FullscreenSubtitleVisibility = FullscreenSubtitleVisibility.BOTH,
  val textSize: FullscreenSubtitleTextSize = FullscreenSubtitleTextSize.MEDIUM,
  val textColor: FullscreenSubtitleColor = FullscreenSubtitleColor.WHITE,
  val backdropStyle: FullscreenSubtitleBackdropStyle = FullscreenSubtitleBackdropStyle.DARK_PILL,
  val exportResolution: SubtitledVideoExportResolution = SubtitledVideoExportResolution.ORIGINAL,
  val normalizedCenterX: Float = DEFAULT_SUBTITLE_CENTER_X,
  val normalizedCenterY: Float = DEFAULT_SUBTITLE_CENTER_Y,
  val normalizedWidthFraction: Float = DEFAULT_SUBTITLE_WIDTH_FRACTION,
  val textScaleFactor: Float = DEFAULT_SUBTITLE_TEXT_SCALE,
) {
  val hasCustomLayout: Boolean
    get() =
      abs(normalizedCenterX - DEFAULT_SUBTITLE_CENTER_X) > 0.005f ||
        abs(normalizedCenterY - DEFAULT_SUBTITLE_CENTER_Y) > 0.005f ||
        abs(normalizedWidthFraction - DEFAULT_SUBTITLE_WIDTH_FRACTION) > 0.005f ||
        abs(textScaleFactor - DEFAULT_SUBTITLE_TEXT_SCALE) > 0.005f
}

/** Resolved original and translated subtitle lines to draw in fullscreen video playback. */
data class FullscreenSubtitleLines(
  val originalLine: String = "",
  val translatedLine: String = "",
  val activeOriginalWord: TranscriptWordTiming? = null,
) {
  val isEmpty: Boolean
    get() = originalLine.isEmpty() && translatedLine.isEmpty()
}

/** Resolves the transcript segment active at [posMs], allowing a brief post-segment hangover. */
fun resolveActiveSubtitleSegment(
  posMs: Long,
  segments: List<TranscriptSegment>,
): TranscriptSegment? =
  segments.firstOrNull { posMs in it.startMs..it.endMs }
    ?: segments.lastOrNull { posMs >= it.startMs && posMs <= it.endMs + 400L }

/** Resolves the currently spoken word span inside [segment] at [posMs], or `null` if unavailable. */
fun resolveActiveWordTiming(
  posMs: Long,
  segment: TranscriptSegment,
  lookaheadMs: Long = 45L,
): TranscriptWordTiming? {
  val words = segment.safeWordTimings
  if (words.isEmpty()) return null
  if (posMs < segment.startMs || posMs > segment.endMs + 400L) return null
  val effectivePos = posMs + lookaheadMs.coerceAtLeast(0L)
  if (effectivePos < words.first().startMs) return null
  for (i in words.indices.reversed()) {
    val w = words[i]
    if (effectivePos >= w.startMs) {
      return if (posMs <= w.endMs + 280L) w else null
    }
  }
  return null
}

/** Computes the fullscreen subtitle lines to render for [segment] under [settings]. */
fun resolveFullscreenSubtitleLines(
  segment: TranscriptSegment?,
  settings: FullscreenSubtitleSettings,
  posMs: Long? = null,
): FullscreenSubtitleLines {
  if (segment == null || settings.visibility == FullscreenSubtitleVisibility.HIDDEN) {
    return FullscreenSubtitleLines()
  }
  val orig = segment.originalText.trim()
  val trans = segment.translatedText.trim()
  val rawActiveWord =
    if (
      posMs != null &&
        orig.isNotEmpty() &&
        (settings.visibility == FullscreenSubtitleVisibility.BOTH ||
          settings.visibility == FullscreenSubtitleVisibility.ORIGINAL_ONLY)
    ) {
      resolveActiveWordTiming(posMs = posMs, segment = segment)
    } else {
      null
    }
  val activeWord =
    if (rawActiveWord != null) {
      val leadingTrim = segment.originalText.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
      val s = (rawActiveWord.startChar - leadingTrim).coerceIn(0, orig.length)
      val e = (rawActiveWord.endCharExclusive - leadingTrim).coerceIn(s, orig.length)
      if (e > s) rawActiveWord.copy(startChar = s, endCharExclusive = e) else null
    } else {
      null
    }
  return when (settings.visibility) {
    FullscreenSubtitleVisibility.BOTH ->
      FullscreenSubtitleLines(
        originalLine = orig,
        translatedLine = trans,
        activeOriginalWord = activeWord,
      )
    FullscreenSubtitleVisibility.ORIGINAL_ONLY ->
      FullscreenSubtitleLines(
        originalLine = orig,
        translatedLine = "",
        activeOriginalWord = activeWord,
      )
    FullscreenSubtitleVisibility.TRANSLATED_ONLY ->
      FullscreenSubtitleLines(originalLine = "", translatedLine = trans)
    FullscreenSubtitleVisibility.HIDDEN -> FullscreenSubtitleLines()
  }
}

/**
 * Aligns segment-relative [AsrWordTimestamp] lists emitted by transducer ASR models onto
 * displayed character ranges of [TranscriptSegment.originalText] with global media timestamps.
 */
internal object TranscriptWordAligner {

  internal data class DisplayToken(
    val normalized: String,
    val startChar: Int,
    val endCharExclusive: Int,
    val weight: Double,
  )

  fun tokenizeDisplayWords(text: String): List<DisplayToken> {
    if (text.isEmpty()) return emptyList()
    val tokens = ArrayList<DisplayToken>(text.length / 4 + 1)
    val n = text.length
    var i = 0
    while (i < n) {
      while (i < n && text[i].isWhitespace()) i++
      if (i >= n) break
      val ch = text[i]
      if (isCjkChar(ch)) {
        val norm = ch.toString().lowercase(Locale.ROOT)
        tokens.add(DisplayToken(normalized = norm, startChar = i, endCharExclusive = i + 1, weight = 1.6))
        i++
      } else if (ch.isLetterOrDigit()) {
        val start = i
        i++
        while (i < n) {
          val cur = text[i]
          if (cur.isLetterOrDigit() && !isCjkChar(cur)) {
            i++
          } else if (
            (cur == '\'' || cur == '’' || cur == '-') &&
              i + 1 < n &&
              text[i + 1].isLetterOrDigit() &&
              !isCjkChar(text[i + 1])
          ) {
            i++
          } else {
            break
          }
        }
        val endExclusive = i
        val raw = text.substring(start, endExclusive)
        val norm = normalizeWord(raw)
        if (norm.isNotEmpty()) {
          tokens.add(
            DisplayToken(
              normalized = norm,
              startChar = start,
              endCharExclusive = endExclusive,
              weight = max(1.0, sqrt(norm.length.toDouble()) * 1.4),
            )
          )
        }
      } else {
        i++
      }
    }
    return tokens
  }

  fun alignWords(
    text: String,
    segmentStartMs: Long,
    segmentEndMs: Long,
    asrWordTimings: List<AsrWordTimestamp>,
  ): List<TranscriptWordTiming> {
    if (text.isBlank() || asrWordTimings.isEmpty()) return emptyList()
    val displayTokens = tokenizeDisplayWords(text)
    if (displayTokens.isEmpty()) return emptyList()

    val safeStart = segmentStartMs.coerceAtLeast(0L)
    val safeEnd = maxOf(segmentEndMs, safeStart + 1L)
    val segDur = safeEnd - safeStart

    val matchedStarts = LongArray(displayTokens.size) { -1L }
    val matchedEnds = LongArray(displayTokens.size) { -1L }

    var tokenCursor = 0
    var matchedCount = 0
    for (wt in asrWordTimings) {
      if (tokenCursor >= displayTokens.size) break
      val wtNorm = normalizeWord(wt.word)
      if (wtNorm.isEmpty()) continue

      val gStart = (safeStart + wt.startMs.coerceIn(0L, segDur)).coerceIn(safeStart, safeEnd)
      val gEnd =
        (safeStart + wt.endMs.coerceIn(0L, segDur)).coerceIn(gStart + 1L, maxOf(gStart + 1L, safeEnd))

      val searchLimit = minOf(displayTokens.size - 1, tokenCursor + 6)
      var foundIdx = -1
      for (idx in tokenCursor..searchLimit) {
        val dispNorm = displayTokens[idx].normalized
        if (
          dispNorm == wtNorm ||
            (wtNorm.length >= 2 && (dispNorm.startsWith(wtNorm) || wtNorm.startsWith(dispNorm)))
        ) {
          foundIdx = idx
          break
        }
      }
      if (foundIdx >= 0) {
        matchedStarts[foundIdx] = gStart
        matchedEnds[foundIdx] = gEnd
        tokenCursor = foundIdx + 1
        matchedCount++
      } else if (matchedCount > 0 && tokenCursor > 0) {
        val prevIdx = tokenCursor - 1
        if (matchedEnds[prevIdx] in safeStart until gEnd) {
          matchedEnds[prevIdx] = gEnd
        }
      }
    }

    if (matchedCount == 0) return emptyList()

    val result = ArrayList<TranscriptWordTiming>(displayTokens.size)
    var i = 0
    while (i < displayTokens.size) {
      if (matchedStarts[i] >= 0L) {
        val s = matchedStarts[i].coerceIn(safeStart, safeEnd)
        val e = matchedEnds[i].coerceIn(s + 1L, maxOf(s + 1L, safeEnd))
        result.add(
          TranscriptWordTiming(
            startChar = displayTokens[i].startChar,
            endCharExclusive = displayTokens[i].endCharExclusive,
            startMs = s,
            endMs = e,
          )
        )
        i++
      } else {
        val gapStart = i
        var gapEnd = i
        while (gapEnd + 1 < displayTokens.size && matchedStarts[gapEnd + 1] < 0L) {
          gapEnd++
        }
        val winStart = if (gapStart > 0 && result.isNotEmpty()) result.last().endMs else safeStart
        val winEnd =
          if (gapEnd + 1 < displayTokens.size && matchedStarts[gapEnd + 1] >= 0L) {
            matchedStarts[gapEnd + 1].coerceAtLeast(winStart)
          } else {
            safeEnd
          }
        val gapDur = (winEnd - winStart).coerceAtLeast(1L)
        val gapWeight =
          (gapStart..gapEnd).sumOf { displayTokens[it].weight }.coerceAtLeast(1.0)
        var acc = 0.0
        var curStart = winStart
        for (k in gapStart..gapEnd) {
          acc += displayTokens[k].weight
          val curEnd =
            if (k == gapEnd) {
              maxOf(curStart + 1L, winEnd)
            } else {
              (winStart + ((acc / gapWeight) * gapDur).roundToLong().coerceAtLeast(1L))
            }.coerceIn(curStart + 1L, maxOf(curStart + 1L, safeEnd))
          result.add(
            TranscriptWordTiming(
              startChar = displayTokens[k].startChar,
              endCharExclusive = displayTokens[k].endCharExclusive,
              startMs = curStart,
              endMs = curEnd,
            )
          )
          curStart = curEnd
        }
        i = gapEnd + 1
      }
    }
    return result
  }

  private fun normalizeWord(raw: String): String =
    buildString(raw.length) {
      for (ch in raw) {
        if (ch.isLetterOrDigit()) {
          append(ch.lowercaseChar())
        }
      }
    }

  private fun isCjkChar(ch: Char): Boolean {
    val block = Character.UnicodeBlock.of(ch)
    return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
      block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
      block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
      block == Character.UnicodeBlock.HIRAGANA ||
      block == Character.UnicodeBlock.KATAKANA ||
      block == Character.UnicodeBlock.HANGUL_SYLLABLES
  }
}

/** One editable word slot backed by a word-level acoustic timestamp interval `[startMs, endMs]`. */
data class EditableWordSlot(
  val leadingText: String,
  val originalWord: String,
  val editedWord: String,
  val startMs: Long,
  val endMs: Long,
)

/** Editable representation of a [TranscriptSegment]'s original text split around word timings. */
data class EditableWordDraft(
  val slots: List<EditableWordSlot>,
  val trailingText: String,
)

/** Result of rebuilding [TranscriptSegment.originalText] and updated character [wordTimings]. */
data class RebuiltSegmentTextAndTimings(
  val originalText: String,
  val wordTimings: List<TranscriptWordTiming>,
)

/** Helpers for word-by-word and free-text editing of transcribed segments with timestamp preservation. */
object TranscriptWordEditorHelper {

  fun extractDraft(segment: TranscriptSegment): EditableWordDraft {
    val text = segment.originalText
    val timings = segment.safeWordTimings
    if (text.isEmpty() || timings.isEmpty()) {
      return EditableWordDraft(slots = emptyList(), trailingText = text)
    }
    var cursor = 0
    val slots = ArrayList<EditableWordSlot>(timings.size)
    for (wt in timings) {
      val s = wt.startChar.coerceIn(cursor, text.length)
      val e = wt.endCharExclusive.coerceIn(s, text.length)
      val leading = text.substring(cursor, s)
      val word = text.substring(s, e)
      cursor = e
      if (word.isNotEmpty() || leading.isNotEmpty()) {
        slots.add(
          EditableWordSlot(
            leadingText = leading,
            originalWord = word,
            editedWord = word,
            startMs = wt.startMs.coerceAtLeast(0L),
            endMs = maxOf(wt.startMs.coerceAtLeast(0L) + 1L, wt.endMs),
          )
        )
      }
    }
    val trailing = text.substring(cursor)
    return EditableWordDraft(slots = slots, trailingText = trailing)
  }

  fun rebuildFromSlots(
    slots: List<EditableWordSlot>,
    trailingText: String,
  ): RebuiltSegmentTextAndTimings {
    val builder = StringBuilder()
    val rawTimings = ArrayList<TranscriptWordTiming>(slots.size)
    for (slot in slots) {
      val wordText = slot.editedWord.trim()
      if (wordText.isEmpty()) {
        // Keep punctuation from a deleted slot's separator, avoiding duplicate pure spaces.
        val cleanedSep = slot.leadingText
        if (cleanedSep.any { !it.isWhitespace() }) {
          appendNormalizedSeparator(builder, cleanedSep)
        }
        continue
      }
      appendNormalizedSeparator(builder, slot.leadingText)
      val wordStart = builder.length
      builder.append(wordText)
      val wordEnd = builder.length

      val startMs = slot.startMs.coerceAtLeast(0L)
      val endMs = maxOf(startMs + 1L, slot.endMs)
      val subTokens = TranscriptWordAligner.tokenizeDisplayWords(wordText)
      when {
        subTokens.isEmpty() -> {
          rawTimings.add(
            TranscriptWordTiming(
              startChar = wordStart,
              endCharExclusive = wordEnd,
              startMs = startMs,
              endMs = endMs,
            )
          )
        }
        subTokens.size == 1 -> {
          val tok = subTokens[0]
          rawTimings.add(
            TranscriptWordTiming(
              startChar = wordStart + tok.startChar,
              endCharExclusive = wordStart + tok.endCharExclusive,
              startMs = startMs,
              endMs = endMs,
            )
          )
        }
        else -> {
          val totalDur = (endMs - startMs).coerceAtLeast(1L)
          val totalWeight = subTokens.sumOf { it.weight }.coerceAtLeast(1.0)
          var accWeight = 0.0
          var curMs = startMs
          for (i in subTokens.indices) {
            val tok = subTokens[i]
            accWeight += tok.weight
            val subEndMs =
              if (i == subTokens.lastIndex) {
                maxOf(curMs + 1L, endMs)
              } else {
                (startMs + ((accWeight / totalWeight) * totalDur).roundToLong().coerceAtLeast(1L))
                  .coerceIn(curMs + 1L, maxOf(curMs + 1L, endMs))
              }
            rawTimings.add(
              TranscriptWordTiming(
                startChar = wordStart + tok.startChar,
                endCharExclusive = wordStart + tok.endCharExclusive,
                startMs = curMs,
                endMs = subEndMs,
              )
            )
            curMs = subEndMs
          }
        }
      }
    }
    if (trailingText.isNotEmpty()) {
      appendNormalizedSeparator(builder, trailingText)
    }

    val rawStr = builder.toString()
    val leadingTrimmed = rawStr.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) rawStr.length else it }
    val trimmed = rawStr.trim()
    val adjustedTimings =
      if (trimmed.isEmpty()) {
        emptyList()
      } else {
        rawTimings.mapNotNull { wt ->
          val s = (wt.startChar - leadingTrimmed).coerceIn(0, trimmed.length)
          val e = (wt.endCharExclusive - leadingTrimmed).coerceIn(s, trimmed.length)
          if (e > s) wt.copy(startChar = s, endCharExclusive = e) else null
        }
      }
    return RebuiltSegmentTextAndTimings(
      originalText = trimmed,
      wordTimings = adjustedTimings,
    )
  }

  fun realignAfterFreeTextEdit(
    segment: TranscriptSegment,
    newOriginalText: String,
  ): RebuiltSegmentTextAndTimings {
    val trimmed = newOriginalText.trim()
    val oldTimings = segment.safeWordTimings
    if (trimmed.isEmpty() || oldTimings.isEmpty()) {
      return RebuiltSegmentTextAndTimings(originalText = trimmed, wordTimings = emptyList())
    }
    val oldText = segment.originalText
    val segStart = segment.startMs.coerceAtLeast(0L)
    val asrWords =
      oldTimings.mapNotNull { wt ->
        val s = wt.startChar.coerceIn(0, oldText.length)
        val e = wt.endCharExclusive.coerceIn(s, oldText.length)
        val w = oldText.substring(s, e).trim()
        if (w.isEmpty()) {
          null
        } else {
          AsrWordTimestamp(
            word = w,
            startMs = (wt.startMs - segStart).coerceAtLeast(0L),
            endMs = (wt.endMs - segStart).coerceAtLeast((wt.startMs - segStart).coerceAtLeast(0L) + 1L),
          )
        }
      }
    val effectiveSegEnd =
      maxOf(segment.endMs, oldTimings.maxOfOrNull { it.endMs } ?: segment.endMs, segStart + 1L)
    val realigned =
      TranscriptWordAligner.alignWords(
        text = trimmed,
        segmentStartMs = segStart,
        segmentEndMs = effectiveSegEnd,
        asrWordTimings = asrWords,
      )
    return RebuiltSegmentTextAndTimings(originalText = trimmed, wordTimings = realigned)
  }

  private fun appendNormalizedSeparator(builder: StringBuilder, sep: String) {
    if (sep.isEmpty()) return
    if (builder.isEmpty()) {
      builder.append(sep.trimStart())
    } else if (builder.last().isWhitespace() && sep.first().isWhitespace()) {
      builder.append(sep.trimStart())
    } else {
      builder.append(sep)
    }
  }
}

/** Pixel bounds of the video rendered inside its viewport using FIT aspect scaling. */
data class VideoFrameRect(
  val leftPx: Float,
  val topPx: Float,
  val widthPx: Float,
  val heightPx: Float,
) {
  val rightPx: Float
    get() = leftPx + widthPx

  val bottomPx: Float
    get() = topPx + heightPx

  val isValid: Boolean
    get() = widthPx > 1f && heightPx > 1f
}

/** Aspect-matched subtitle box geometry and font sizes derived from [VideoFrameRect]. */
data class SubtitleRenderMetrics(
  val frame: VideoFrameRect,
  val unitScale: Float,
  val boxWidthPx: Float,
  val horizontalPaddingPx: Float,
  val verticalPaddingPx: Float,
  val lineSpacingPx: Float,
  val cornerRadiusPx: Float,
  val originalFontPx: Float,
  val translatedFontPx: Float,
  val shadowOffsetPx: Float,
  val shadowBlurPx: Float,
)

/** Clamped top-left pixel placement and normalized center inside a [VideoFrameRect]. */
data class SubtitleBoxPosition(
  val leftPx: Float,
  val topPx: Float,
  val clampedCenterX: Float,
  val clampedCenterY: Float,
)

/** Computes the [VideoFrameRect] corresponding to `RESIZE_MODE_FIT` in [containerWidthPx]x[containerHeightPx]. */
fun computeFitVideoFrameRect(
  containerWidthPx: Float,
  containerHeightPx: Float,
  videoAspectRatio: Float,
): VideoFrameRect {
  if (containerWidthPx <= 0f || containerHeightPx <= 0f) {
    return VideoFrameRect(leftPx = 0f, topPx = 0f, widthPx = 0f, heightPx = 0f)
  }
  val safeAspect =
    if (videoAspectRatio.isFinite()) videoAspectRatio.coerceIn(0.25f, 4.0f) else (16f / 9f)
  val containerAspect = containerWidthPx / containerHeightPx
  return if (containerAspect > safeAspect) {
    val drawnH = containerHeightPx
    val drawnW = (drawnH * safeAspect).coerceAtMost(containerWidthPx)
    VideoFrameRect(
      leftPx = (containerWidthPx - drawnW) * 0.5f,
      topPx = 0f,
      widthPx = drawnW,
      heightPx = drawnH,
    )
  } else {
    val drawnW = containerWidthPx
    val drawnH = (drawnW / safeAspect).coerceAtMost(containerHeightPx)
    VideoFrameRect(
      leftPx = 0f,
      topPx = (containerHeightPx - drawnH) * 0.5f,
      widthPx = drawnW,
      heightPx = drawnH,
    )
  }
}

/** Computes shared typography and box spacing metrics matching preview and burned-in video export. */
fun computeSubtitleRenderMetrics(
  frame: VideoFrameRect,
  settings: FullscreenSubtitleSettings,
): SubtitleRenderMetrics {
  val frameShortPx = if (frame.isValid) min(frame.widthPx, frame.heightPx) else SUBTITLE_REFERENCE_SHORT_DP
  val unitScale = (frameShortPx / SUBTITLE_REFERENCE_SHORT_DP).coerceAtLeast(0.01f)
  val clampedWidthFrac =
    settings.normalizedWidthFraction.coerceIn(MIN_SUBTITLE_WIDTH_FRACTION, MAX_SUBTITLE_WIDTH_FRACTION)
  val clampedScale =
    settings.textScaleFactor.coerceIn(MIN_SUBTITLE_TEXT_SCALE, MAX_SUBTITLE_TEXT_SCALE)
  val padScale = 0.85f + 0.15f * clampedScale
  val boxWidthPx = (frame.widthPx * clampedWidthFrac).coerceAtLeast(1f)
  return SubtitleRenderMetrics(
    frame = frame,
    unitScale = unitScale,
    boxWidthPx = boxWidthPx,
    horizontalPaddingPx = 16f * unitScale * padScale,
    verticalPaddingPx = 10f * unitScale * padScale,
    lineSpacingPx = 4f * unitScale,
    cornerRadiusPx = 12f * unitScale,
    originalFontPx = settings.textSize.originalSp * clampedScale * unitScale,
    translatedFontPx = settings.textSize.translatedSp * clampedScale * unitScale,
    shadowOffsetPx = 1.5f * unitScale,
    shadowBlurPx = 4f * unitScale,
  )
}

private fun clampNormalizedSubtitleCenter(
  centerX: Float,
  centerY: Float,
  frame: VideoFrameRect,
  boxWidthPx: Float,
  boxHeightPx: Float,
): Pair<Float, Float> {
  if (!frame.isValid) return DEFAULT_SUBTITLE_CENTER_X to DEFAULT_SUBTITLE_CENTER_Y
  val halfWFrac = ((boxWidthPx * 0.5f) / frame.widthPx).coerceIn(0.02f, 0.5f)
  val halfHFrac =
    if (boxHeightPx > 0f) ((boxHeightPx * 0.5f) / frame.heightPx).coerceIn(0.02f, 0.5f) else 0.04f
  val minX = min(halfWFrac, 0.5f)
  val maxX = max(1f - halfWFrac, 0.5f)
  val minY = min(halfHFrac, 0.5f)
  val maxY = max(1f - halfHFrac, 0.5f)
  val safeX = if (centerX.isFinite()) centerX else DEFAULT_SUBTITLE_CENTER_X
  val safeY = if (centerY.isFinite()) centerY else DEFAULT_SUBTITLE_CENTER_Y
  return safeX.coerceIn(minX, maxX) to safeY.coerceIn(minY, maxY)
}

/** Resolves clamped top-left pixel coordinates inside [frame] for a subtitle box of [boxWidthPx]x[boxHeightPx]. */
fun computeSubtitleBoxPosition(
  frame: VideoFrameRect,
  settings: FullscreenSubtitleSettings,
  boxWidthPx: Float,
  boxHeightPx: Float,
): SubtitleBoxPosition {
  if (!frame.isValid) {
    return SubtitleBoxPosition(
      leftPx = 0f,
      topPx = 0f,
      clampedCenterX = DEFAULT_SUBTITLE_CENTER_X,
      clampedCenterY = DEFAULT_SUBTITLE_CENTER_Y,
    )
  }
  val (clampedCx, clampedCy) =
    clampNormalizedSubtitleCenter(
      centerX = settings.normalizedCenterX,
      centerY = settings.normalizedCenterY,
      frame = frame,
      boxWidthPx = boxWidthPx,
      boxHeightPx = boxHeightPx,
    )
  val rawLeft = frame.leftPx + frame.widthPx * clampedCx - boxWidthPx * 0.5f
  val rawTop = frame.topPx + frame.heightPx * clampedCy - boxHeightPx * 0.5f
  val maxLeft = max(frame.leftPx, frame.rightPx - boxWidthPx)
  val maxTop = max(frame.topPx, frame.bottomPx - boxHeightPx)
  return SubtitleBoxPosition(
    leftPx = rawLeft.coerceIn(frame.leftPx, maxLeft),
    topPx = rawTop.coerceIn(frame.topPx, maxTop),
    clampedCenterX = clampedCx,
    clampedCenterY = clampedCy,
  )
}

/** Applies a drag pan delta (in screen pixels) clamped to keep the subtitle box inside [frame]. */
fun applySubtitleDragPan(
  settings: FullscreenSubtitleSettings,
  frame: VideoFrameRect,
  boxWidthPx: Float,
  boxHeightPx: Float,
  panX: Float,
  panY: Float,
): FullscreenSubtitleSettings {
  if (!frame.isValid) return settings
  val deltaX = panX / frame.widthPx
  val deltaY = panY / frame.heightPx
  val (clampedX, clampedY) =
    clampNormalizedSubtitleCenter(
      centerX = settings.normalizedCenterX + deltaX,
      centerY = settings.normalizedCenterY + deltaY,
      frame = frame,
      boxWidthPx = boxWidthPx,
      boxHeightPx = boxHeightPx,
    )
  return settings.copy(normalizedCenterX = clampedX, normalizedCenterY = clampedY)
}

/** Applies a two-finger pinch zoom gesture uniformly to subtitle width and text scale. */
fun applySubtitlePinchZoom(
  settings: FullscreenSubtitleSettings,
  frame: VideoFrameRect,
  boxHeightPx: Float,
  zoomFactor: Float,
): FullscreenSubtitleSettings {
  if (!zoomFactor.isFinite() || zoomFactor <= 0f) return settings
  val nextWidthFrac =
    (settings.normalizedWidthFraction * zoomFactor).coerceIn(
      MIN_SUBTITLE_WIDTH_FRACTION,
      MAX_SUBTITLE_WIDTH_FRACTION,
    )
  val nextTextScale =
    (settings.textScaleFactor * zoomFactor).coerceIn(
      MIN_SUBTITLE_TEXT_SCALE,
      MAX_SUBTITLE_TEXT_SCALE,
    )
  if (!frame.isValid) {
    return settings.copy(
      normalizedWidthFraction = nextWidthFrac,
      textScaleFactor = nextTextScale,
    )
  }
  val (clampedX, clampedY) =
    clampNormalizedSubtitleCenter(
      centerX = settings.normalizedCenterX,
      centerY = settings.normalizedCenterY,
      frame = frame,
      boxWidthPx = frame.widthPx * nextWidthFrac,
      boxHeightPx = boxHeightPx,
    )
  return settings.copy(
    normalizedCenterX = clampedX,
    normalizedCenterY = clampedY,
    normalizedWidthFraction = nextWidthFrac,
    textScaleFactor = nextTextScale,
  )
}

/** Applies a bottom-right corner grip drag to resize box width horizontally and text scale vertically. */
fun applySubtitleCornerDrag(
  settings: FullscreenSubtitleSettings,
  frame: VideoFrameRect,
  currentBoxHeightPx: Float,
  deltaX: Float,
  deltaY: Float,
): FullscreenSubtitleSettings {
  if (!frame.isValid) return settings
  val oldWidthPx =
    frame.widthPx *
      settings.normalizedWidthFraction.coerceIn(
        MIN_SUBTITLE_WIDTH_FRACTION,
        MAX_SUBTITLE_WIDTH_FRACTION,
      )
  val minWidthPx = frame.widthPx * MIN_SUBTITLE_WIDTH_FRACTION
  val maxWidthPx = frame.widthPx * MAX_SUBTITLE_WIDTH_FRACTION
  val nextWidthFrac =
    ((oldWidthPx + 2f * deltaX).coerceIn(minWidthPx, maxWidthPx) / frame.widthPx).coerceIn(
      MIN_SUBTITLE_WIDTH_FRACTION,
      MAX_SUBTITLE_WIDTH_FRACTION,
    )
  val verticalRefPx = max(currentBoxHeightPx, frame.heightPx * 0.14f)
  val heightFactor = ((verticalRefPx + 2f * deltaY) / verticalRefPx).coerceIn(0.85f, 1.15f)
  val nextScale =
    (settings.textScaleFactor * heightFactor).coerceIn(
      MIN_SUBTITLE_TEXT_SCALE,
      MAX_SUBTITLE_TEXT_SCALE,
    )
  val (clampedX, clampedY) =
    clampNormalizedSubtitleCenter(
      centerX = settings.normalizedCenterX,
      centerY = settings.normalizedCenterY,
      frame = frame,
      boxWidthPx = frame.widthPx * nextWidthFrac,
      boxHeightPx = currentBoxHeightPx,
    )
  return settings.copy(
    normalizedCenterX = clampedX,
    normalizedCenterY = clampedY,
    normalizedWidthFraction = nextWidthFrac,
    textScaleFactor = nextScale,
  )
}

/** Generates a safe `.mp4` output filename for a video exported with burned-in subtitles. */
fun buildSubtitledVideoDisplayName(
  sourceFileName: String?,
  timestampMs: Long = System.currentTimeMillis(),
): String {
  val raw = sourceFileName?.trim().orEmpty()
  val noExt =
    if (raw.contains('.')) {
      raw.substringBeforeLast('.')
    } else {
      raw
    }
  val sanitized =
    noExt
      .replace(Regex("[^A-Za-z0-9._-]+"), "_")
      .trim('_', '.', '-')
      .take(48)
      .ifBlank { "video_$timestampMs" }
  return "${sanitized}_subtitled_${timestampMs % 100_000}.mp4"
}
