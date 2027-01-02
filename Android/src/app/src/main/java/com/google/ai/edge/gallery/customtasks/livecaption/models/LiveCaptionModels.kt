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

package com.google.ai.edge.gallery.customtasks.livecaption.models

import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranslationPromptHelper
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.SpeechEngineError
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrEngineType
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import com.google.ai.edge.gallery.services.tts.TtsTextNormalizer

/** Lifecycle state of an Audio Live Caption session. */
enum class LiveCaptionPhase {
  IDLE,
  PREPARING,
  CAPTURING,
  ERROR,
}

/** Font size presets for the floating caption overlay. */
enum class LiveCaptionFontSize(val originalSp: Float, val translatedSp: Float) {
  SMALL(originalSp = 13f, translatedSp = 13f),
  MEDIUM(originalSp = 15.5f, translatedSp = 15.5f),
  LARGE(originalSp = 18.5f, translatedSp = 18.5f);

  fun next(): LiveCaptionFontSize =
    when (this) {
      SMALL -> MEDIUM
      MEDIUM -> LARGE
      LARGE -> SMALL
    }
}

/** Controls which text tracks render in the floating overlay and transcript view. */
enum class LiveCaptionDisplayMode {
  BILINGUAL,
  ORIGINAL_ONLY,
  TRANSLATED_ONLY,
}

/** Visual presentation style for the Live Caption floating overlay window. */
enum class LiveCaptionOverlayStyle {
  BOXED,
  CINEMA,
}

/** Reactive AI summary status for a single archived or active Live Caption session. */
data class LiveCaptionHistorySummaryState(
  val summaryText: String = "",
  val isGenerating: Boolean = false,
  val errorMessage: String? = null,
)

/** One committed live caption block with optional AI translation and recorded playback audio. */
data class LiveCaptionEntry(
  val id: String,
  val sourceText: String,
  val translatedText: String = "",
  val isTranslating: Boolean = false,
  val translationError: String? = null,
  val timestampMs: Long = 0L,
  val audioFilePath: String? = null,
  val audioSampleRateHz: Int = 0,
  val utteranceGroupId: Long = 0L,
)

/** Summary and entries of an auto-saved or active Audio Live Caption session for History display. */
data class LiveCaptionHistorySession(
  val sessionId: String,
  val title: String,
  val startTimestampMs: Long,
  val targetLanguage: Language = Language.LANGUAGE_ENGLISH,
  val translationEnabled: Boolean = false,
  val entries: List<LiveCaptionEntry>,
  val isActiveSession: Boolean = false,
) {
  val entryCount: Int
    get() = entries.size
}

/** Full reactive UI & overlay state for Audio Live Caption. */
data class LiveCaptionUiState(
  val phase: LiveCaptionPhase = LiveCaptionPhase.IDLE,
  val isPaused: Boolean = false,
  val isFloatingWindowVisible: Boolean = false,
  val audioLevel: Float = 0f,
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
  val hasRecordAudioPermission: Boolean = false,
  val hasOverlayPermission: Boolean = false,
  val entries: List<LiveCaptionEntry> = emptyList(),
  val activeUtteranceGroupId: Long = 1L,
  val liveOriginalText: String = "",
  val liveConfirmedText: String = "",
  val liveInterimText: String = "",
  val silenceEndpointStatus: SilenceEndpointStatus = SilenceEndpointStatus(),
  val historySessions: List<LiveCaptionHistorySession> = emptyList(),
  val retranslatingHistoryEntryIds: Set<String> = emptySet(),
  val displayMode: LiveCaptionDisplayMode = LiveCaptionDisplayMode.BILINGUAL,
  val overlayStyle: LiveCaptionOverlayStyle = LiveCaptionOverlayStyle.BOXED,
  val overlayOpacity: Float = DEFAULT_OVERLAY_OPACITY,
  val fontSize: LiveCaptionFontSize = LiveCaptionFontSize.MEDIUM,
  val isOverlayTouchLocked: Boolean = false,
  val isOverlayCompactMode: Boolean = false,
  val isOverlayMinimizedToBubble: Boolean = false,
  val isOverlayAutoFadeEnabled: Boolean = true,
  val includeMicrophone: Boolean = false,
  val historySummariesBySessionId: Map<String, LiveCaptionHistorySummaryState> = emptyMap(),
  val errorMessage: String? = null,
  val speechEngineError: SpeechEngineError? = null,
) {
  val isCapturing: Boolean
    get() = phase == LiveCaptionPhase.CAPTURING

  val isBusy: Boolean
    get() = phase == LiveCaptionPhase.PREPARING || phase == LiveCaptionPhase.CAPTURING

  companion object {
    const val DEFAULT_OVERLAY_OPACITY = 0.74f
    const val MIN_OVERLAY_OPACITY = 0.30f
    const val MAX_OVERLAY_OPACITY = 0.95f
  }
}

/** Outcome of feeding a cumulative ASR update into [LiveCaptionTranscriptTracker]. */
data class CaptionTrackerUpdate(
  val newlyCommittedSegments: List<String>,
  val liveTailText: String,
)

/**
 * Pure-Kotlin incremental caption splitter for continuous ASR streams.
 *
 * Emits complete sentence-punctuated segments promptly into the finalized caption log (for both
 * readable subtitle scrolling and serial AI translation), keeps unpunctuated trailing words live in
 * `liveTailText`, and enforces a soft word/character ceiling so unpunctuated speech still breaks
 * into timely captions without re-translating earlier text.
 */
class LiveCaptionTranscriptTracker(
  private val maxUnpunctuatedChars: Int = DEFAULT_MAX_UNPUNCTUATED_CHARS,
  private val minForcedChunkChars: Int = DEFAULT_MIN_FORCED_CHUNK_CHARS,
) {
  private var committedPrefixLength: Int = 0
  private var latestCumulativeText: String = ""

  /** Clears tracker cursors at the start of a new ASR recognition segment. */
  fun resetForNewSegment() {
    committedPrefixLength = 0
    latestCumulativeText = ""
  }

  /** Processes the latest cumulative ASR transcript and returns new commits + trailing live text. */
  fun onCumulativeTranscript(rawTranscript: String): CaptionTrackerUpdate {
    val normalized = rawTranscript.trim()
    if (normalized.isEmpty()) {
      latestCumulativeText = ""
      return CaptionTrackerUpdate(emptyList(), "")
    }
    if (normalized.length < committedPrefixLength) {
      // Recognizer revised earlier hypotheses shorter than our cursor; pull cursor back safely.
      committedPrefixLength = findSafeRevertIndex(normalized)
    }
    latestCumulativeText = normalized
    val unconsumed =
      if (committedPrefixLength < normalized.length) {
        normalized.substring(committedPrefixLength)
      } else {
        ""
      }
    if (unconsumed.isBlank()) {
      return CaptionTrackerUpdate(emptyList(), "")
    }

    val committedSegments = mutableListOf<String>()
    val sentenceChunks =
      TtsTextNormalizer.segmentTextIntoChunks(text = unconsumed, includeIncompleteTail = false)
    if (sentenceChunks.isNotEmpty()) {
      for (chunk in sentenceChunks) {
        val clean = chunk.text.trim()
        if (clean.isNotEmpty()) {
          committedSegments.add(clean)
        }
      }
      committedPrefixLength += sentenceChunks.last().endIndex
    }

    // Check remaining unpunctuated tail against soft ceiling so unpunctuated streams keep flowing.
    var remaining =
      if (committedPrefixLength < normalized.length) {
        normalized.substring(committedPrefixLength).trimStart()
      } else {
        ""
      }
    while (remaining.length >= maxUnpunctuatedChars) {
      val leadingWs =
        normalized.length - committedPrefixLength - normalized.substring(committedPrefixLength).trimStart().length
      val splitLen = findOverflowSplitLength(remaining)
      if (splitLen <= 0) break
      val flushed = remaining.substring(0, splitLen).trim()
      if (flushed.isNotEmpty()) {
        committedSegments.add(flushed)
      }
      committedPrefixLength += leadingWs + splitLen
      remaining =
        if (committedPrefixLength < normalized.length) {
          normalized.substring(committedPrefixLength).trimStart()
        } else {
          ""
        }
    }

    return CaptionTrackerUpdate(
      newlyCommittedSegments = committedSegments,
      liveTailText = remaining.trim(),
    )
  }

  /** Flushes any remaining un-committed trailing text (e.g. after a speech pause or ASR restart). */
  fun flushPendingTail(): String? {
    val tail =
      if (committedPrefixLength < latestCumulativeText.length) {
        latestCumulativeText.substring(committedPrefixLength).trim()
      } else {
        ""
      }
    committedPrefixLength = latestCumulativeText.length
    return tail.takeIf { it.isNotEmpty() }
  }

  private fun findOverflowSplitLength(text: String): Int {
    // Prefer a clause delimiter past `minForcedChunkChars` before falling back to whitespace.
    for (idx in text.length - 1 downTo minForcedChunkChars) {
      val ch = text[idx]
      if (ch == ',' || ch == ';' || ch == ':' || ch == '，' || ch == '；' || ch == '、') {
        return idx + 1
      }
    }
    for (idx in text.length - 1 downTo minForcedChunkChars) {
      if (text[idx].isWhitespace()) {
        return idx
      }
    }
    return text.length.coerceAtMost(maxUnpunctuatedChars)
  }

  private fun findSafeRevertIndex(text: String): Int {
    val lastBoundary = text.indexOfLast { it == '.' || it == '!' || it == '?' || it == '。' || it == '！' || it == '？' }
    return if (lastBoundary >= 0) lastBoundary + 1 else 0
  }

  companion object {
    const val DEFAULT_MAX_UNPUNCTUATED_CHARS = 135
    const val DEFAULT_MIN_FORCED_CHUNK_CHARS = 55
  }
}

/** Pure-Kotlin window bounds math for dragging and resizing the floating caption overlay. */
data class FloatingWindowBounds(
  val x: Int,
  val y: Int,
  val width: Int,
  val height: Int,
)

object FloatingWindowBoundsCalculator {
  fun clampMove(
    current: FloatingWindowBounds,
    deltaX: Int,
    deltaY: Int,
    screenWidth: Int,
    screenHeight: Int,
    edgeMarginPx: Int = 8,
  ): FloatingWindowBounds {
    val maxX = (screenWidth - current.width - edgeMarginPx).coerceAtLeast(edgeMarginPx)
    val maxY = (screenHeight - current.height - edgeMarginPx).coerceAtLeast(edgeMarginPx)
    val clampedX = (current.x + deltaX).coerceIn(edgeMarginPx, maxX)
    val clampedY = (current.y + deltaY).coerceIn(edgeMarginPx, maxY)
    return current.copy(x = clampedX, y = clampedY)
  }

  fun clampResize(
    current: FloatingWindowBounds,
    deltaWidth: Int,
    deltaHeight: Int,
    screenWidth: Int,
    screenHeight: Int,
    minWidthPx: Int,
    minHeightPx: Int,
    edgeMarginPx: Int = 8,
  ): FloatingWindowBounds {
    val maxWidth = (screenWidth - current.x - edgeMarginPx).coerceAtLeast(minWidthPx)
    val maxHeight =
      minOf(
          (screenHeight * 0.72f).toInt(),
          screenHeight - current.y - edgeMarginPx,
        )
        .coerceAtLeast(minHeightPx)
    val clampedW = (current.width + deltaWidth).coerceIn(minWidthPx, maxWidth)
    val clampedH = (current.height + deltaHeight).coerceIn(minHeightPx, maxHeight)
    return current.copy(width = clampedW, height = clampedH)
  }

  /**
   * Computes a docked position on whichever horizontal screen edge (left or right) is closest to
   * [bounds] while keeping the pill vertically within safe screen margins.
   */
  fun snapToNearestHorizontalEdge(
    bounds: FloatingWindowBounds,
    screenWidth: Int,
    screenHeight: Int,
    edgeMarginPx: Int = 8,
    topMarginPx: Int = 48,
    bottomMarginPx: Int = 48,
  ): FloatingWindowBounds {
    val maxX = (screenWidth - bounds.width - edgeMarginPx).coerceAtLeast(edgeMarginPx)
    val centerX = bounds.x + bounds.width / 2
    val targetX = if (centerX < screenWidth / 2) edgeMarginPx else maxX
    val maxY = (screenHeight - bounds.height - bottomMarginPx).coerceAtLeast(topMarginPx)
    val targetY = bounds.y.coerceIn(topMarginPx, maxY)
    return bounds.copy(x = targetX, y = targetY)
  }

  /** Computes bottom-center subtitle bounds for Cinema preset in both portrait and landscape. */
  fun cinemaSubtitleBounds(
    screenWidth: Int,
    screenHeight: Int,
    isBilingual: Boolean,
    density: Float,
  ): FloatingWindowBounds {
    val width = (screenWidth * 0.94f).toInt().coerceAtLeast((240f * density).toInt())
    val maxH = (screenHeight * 0.36f).toInt().coerceAtLeast((88f * density).toInt())
    val desiredH = ((if (isBilingual) 150f else 98f) * density).toInt().coerceAtMost(maxH)
    val x = ((screenWidth - width) / 2).coerceAtLeast((8f * density).toInt())
    val bottomPad = (28f * density).toInt()
    val y = (screenHeight - desiredH - bottomPad).coerceAtLeast((24f * density).toInt())
    return FloatingWindowBounds(x = x, y = y, width = width, height = desiredH)
  }
}

/** Prompt builder and cleaner reusing subtitle translation instructions. */
object LiveCaptionTranslationPromptHelper {
  const val SYSTEM_INSTRUCTION = AudioTranslationPromptHelper.SYSTEM_INSTRUCTION

  fun buildPrompt(sourceText: String, targetLanguage: Language): String =
    AudioTranslationPromptHelper.buildSegmentTranslationPrompt(
      text = sourceText,
      targetLanguage = targetLanguage,
    )

  fun sanitizeOutput(rawOutput: String, sourceText: String): String =
    AudioTranslationPromptHelper.sanitizeOutput(rawOutput = rawOutput, sourceText = sourceText)
}

/** Pure-Kotlin PCM16 little-endian audio mixing & amplitude helpers for playback + mic capture. */
object Pcm16AudioMixer {
  /**
   * Mixes [playbackBytes] bytes from [playback] with up to [micBytes] bytes from [mic] into
   * [out], clamping each signed 16-bit sample to `[-32768, 32767]` to prevent wraparound clipping.
   * Any trailing playback bytes beyond [micBytes] are copied unmodified. Returns total bytes written.
   */
  fun mixLittleEndianInPlace(
    playback: ByteArray,
    playbackBytes: Int,
    mic: ByteArray,
    micBytes: Int,
    out: ByteArray = playback,
  ): Int {
    val safePlaybackBytes = playbackBytes.coerceIn(0, minOf(playback.size, out.size)) and 1.inv()
    val safeMicBytes = micBytes.coerceIn(0, minOf(mic.size, safePlaybackBytes)) and 1.inv()
    var i = 0
    while (i < safeMicBytes) {
      val pSample = ((playback[i].toInt() and 0xFF) or (playback[i + 1].toInt() shl 8)).toShort().toInt()
      val mSample = ((mic[i].toInt() and 0xFF) or (mic[i + 1].toInt() shl 8)).toShort().toInt()
      val summed = (pSample + mSample).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
      out[i] = (summed and 0xFF).toByte()
      out[i + 1] = ((summed ushr 8) and 0xFF).toByte()
      i += 2
    }
    if (out !== playback) {
      while (i < safePlaybackBytes) {
        out[i] = playback[i]
        out[i + 1] = playback[i + 1]
        i += 2
      }
    }
    return safePlaybackBytes
  }

  /** Normalized RMS amplitude in `[0f, 1f]` for signed little-endian 16-bit mono PCM data. */
  fun computeRmsNormalized(pcm: ByteArray, lengthBytes: Int): Float {
    val safeBytes = lengthBytes.coerceIn(0, pcm.size) and 1.inv()
    if (safeBytes < 2) return 0f
    var sumSquares = 0.0
    var i = 0
    var samples = 0
    while (i < safeBytes) {
      val sample = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort().toDouble()
      val norm = sample / 32768.0
      sumSquares += norm * norm
      i += 2
      samples++
    }
    if (samples == 0) return 0f
    val rms = kotlin.math.sqrt(sumSquares / samples).toFloat()
    return (rms * 3.2f).coerceIn(0f, 1f)
  }
}
