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

package com.google.ai.edge.gallery.services.asr.onnx

import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrWordTimestamp
import com.google.ai.edge.gallery.services.asr.AudioTranscribing
import com.google.ai.edge.gallery.services.asr.SpeechProcessorAsrService
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriberResult
import java.util.Locale
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Configures periodic adaptive interim decoding and sliding-window seam commits for buffered
 * ONNX ASR engines while streaming live audio.
 *
 * - First interim update fires once [firstInterimMinSamples] (`600 ms`) of speech is buffered.
 * - Subsequent interim passes fire after `max(minSubsequentIntervalMs, decodeDurationMultiplier * lastDecodeMs)`
 *   new audio samples arrive (`max(800 ms, 2 * lastDecodeMs)`), preventing CPU saturation on slow
 *   devices or larger models.
 * - Once active buffered audio reaches [maxActiveWindowSamples] (`6 s`), stable leading words are
 *   committed as final (`isFinal = true`), keeping [seamOverlapSamples] (`1.5 s`) of overlap for
 *   continuous boundary stitching without duplicate or dropped words.
 */
internal data class OnnxInterimStreamingConfig(
  val enabled: Boolean = false,
  val firstInterimMinSamples: Int = DEFAULT_FIRST_INTERIM_MIN_SAMPLES,
  val minSubsequentIntervalMs: Long = DEFAULT_MIN_SUBSEQUENT_INTERVAL_MS,
  val maxSubsequentIntervalMs: Long = DEFAULT_MAX_SUBSEQUENT_INTERVAL_MS,
  val decodeDurationMultiplier: Long = DEFAULT_DECODE_DURATION_MULTIPLIER,
  val maxActiveWindowSamples: Int = DEFAULT_MAX_ACTIVE_WINDOW_SAMPLES,
  val seamOverlapSamples: Int = DEFAULT_SEAM_OVERLAP_SAMPLES,
) {
  companion object {
    const val DEFAULT_FIRST_INTERIM_MIN_SAMPLES = 9_600 // 600 ms @ 16 kHz
    const val DEFAULT_MIN_SUBSEQUENT_INTERVAL_MS = 800L
    const val DEFAULT_MAX_SUBSEQUENT_INTERVAL_MS = 1_500L
    const val DEFAULT_DECODE_DURATION_MULTIPLIER = 2L
    const val DEFAULT_MAX_ACTIVE_WINDOW_SAMPLES = 96_000 // 6.0 s @ 16 kHz
    const val DEFAULT_SEAM_OVERLAP_SAMPLES = 24_000 // 1.5 s @ 16 kHz

    val ADAPTIVE_DEFAULT = OnnxInterimStreamingConfig(enabled = true)
  }
}

/**
 * Base [AudioTranscribing] adapter that buffers 16 kHz mono float PCM frames streamed by
 * [SpeechProcessorAsrService], gates out low-energy silence segments, optionally runs adaptive
 * interim streaming with sliding seam commits, and emits finalized segments from subclass ONNX
 * inference.
 */
internal abstract class OnnxBufferedAudioTranscriber(
  private val sampleRateHz: Int = SpeechProcessorAsrService.SAMPLE_RATE_HZ,
  private val maxSegmentSamples: Int = DEFAULT_MAX_SEGMENT_SAMPLES,
  initialLanguageCode: String = AsrDefaults.AUTO_DETECT_LANGUAGE_CODE,
  private val interimConfig: OnnxInterimStreamingConfig = OnnxInterimStreamingConfig(),
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : AudioTranscribing {

  @Volatile
  protected var forcedLanguageCode: String = initialLanguageCode
    private set

  private var bufferedSamples = FloatArray(INITIAL_BUFFER_CAPACITY)
  private var bufferedCount = 0
  private var samplesSinceLastDecode = 0
  private var hasEmittedInterimInStream = false
  private var lastDecodeDurationMs = 0L
  private var lastWindowNewWords: List<String> = emptyList()
  private var committedSeamTailWords: List<String> = emptyList()
  private var lastEmittedInterimText = ""
  private var discardedSampleOffset = 0L
  private val committedWordTimings = ArrayList<AsrWordTimestamp>(32)
  @Volatile private var lastWordTimestamps: List<AsrWordTimestamp> = emptyList()
  @Volatile private var streamingInterimEnabled = interimConfig.enabled
  private var closed = false

  override fun setLanguageCode(languageCode: String) {
    forcedLanguageCode = languageCode
  }

  override fun setStreamingInterimEnabled(enabled: Boolean) {
    streamingInterimEnabled = interimConfig.enabled && enabled
  }

  override fun latestWordTimestamps(): List<AsrWordTimestamp> = lastWordTimestamps

  override fun transcribe(audioSamples: FloatArray, endOfStream: Boolean): AudioTranscriberResult {
    if (closed) return emptyResult()
    if (bufferedCount == 0 && !hasEmittedInterimInStream && audioSamples.isNotEmpty()) {
      discardedSampleOffset = 0L
      committedWordTimings.clear()
      lastWordTimestamps = emptyList()
      onUtteranceStart()
    }
    if (audioSamples.isNotEmpty()) {
      appendSamples(audioSamples)
      samplesSinceLastDecode += audioSamples.size
    }
    if (endOfStream) {
      return finishStream()
    }

    if (!streamingInterimEnabled) {
      if (bufferedCount >= maxSegmentSamples) {
        return finishStream()
      }
      return emptyResult()
    }

    // Streaming with adaptive interim updates and sliding seam commit.
    if (bufferedCount >= interimConfig.maxActiveWindowSamples) {
      return performSlidingSeamCommit()
    }

    val requiredNewSamples =
      if (!hasEmittedInterimInStream) {
        if (bufferedCount < interimConfig.firstInterimMinSamples) {
          return emptyResult()
        }
        interimConfig.firstInterimMinSamples
      } else {
        val intervalMs =
          maxOf(
              interimConfig.minSubsequentIntervalMs,
              interimConfig.decodeDurationMultiplier * lastDecodeDurationMs,
            )
            .coerceAtMost(interimConfig.maxSubsequentIntervalMs)
        ((intervalMs * sampleRateHz.toLong()) / 1000L).toInt().coerceAtLeast(1)
      }

    if (
      bufferedCount < interimConfig.firstInterimMinSamples ||
        (!hasEmittedInterimInStream && bufferedCount < requiredNewSamples) ||
        (hasEmittedInterimInStream && samplesSinceLastDecode < requiredNewSamples)
    ) {
      return emptyResult()
    }

    return runInterimPass()
  }

  override fun finishStream(): AudioTranscriberResult {
    if (closed || bufferedCount == 0) {
      resetStreamState()
      onUtteranceReset(clearCompletedDetection = false)
      return emptyResult()
    }
    val segmentSamples = bufferedSamples.copyOf(bufferedCount)
    val prevCommittedTail = committedSeamTailWords
    val baseOffsetMs = (discardedSampleOffset * 1000L) / sampleRateHz.toLong()
    val accumulatedTimings = committedWordTimings.toList()
    resetStreamState()

    val decoded = decodeWindowIfSpeech(segmentSamples, isFinal = true)
    onUtteranceReset(clearCompletedDetection = false)
    if (decoded == null) {
      lastWordTimestamps = accumulatedTimings
      return emptyResult()
    }
    val rawWords = splitWords(decoded.text)
    val finalWords = stripOverlapWords(prevCommittedTail, rawWords)
    val droppedPrefixWords = rawWords.size - finalWords.size
    val finalText = finalWords.joinToString(" ").trim()
    val shiftedWindowWords =
      dropLeadingWordTimings(decoded.wordTimings, droppedPrefixWords).map { wt ->
        AsrWordTimestamp(
          word = wt.word,
          startMs = baseOffsetMs + wt.startMs,
          endMs = baseOffsetMs + wt.endMs,
        )
      }
    lastWordTimestamps = accumulatedTimings + shiftedWindowWords
    discardedSampleOffset = 0L
    committedWordTimings.clear()
    if (finalText.isEmpty()) {
      return emptyResult()
    }

    val durationMs = (segmentSamples.size.toLong() * 1000L) / sampleRateHz.toLong()
    val segment = AudioTranscriberResult.Segment.create(finalText, true, 0L, durationMs)
    return AudioTranscriberResult.create(listOf(segment), clockMs())
  }

  override fun discardStream(): AudioTranscriberResult? {
    resetStreamState()
    clearWordTimingsState()
    onUtteranceReset(clearCompletedDetection = true)
    return null
  }

  override fun prewarm() {
    streamingInterimEnabled = interimConfig.enabled
    resetStreamState()
    clearWordTimingsState()
    onUtteranceReset(clearCompletedDetection = true)
  }

  override fun close() {
    if (closed) return
    closed = true
    resetStreamState()
    clearWordTimingsState()
    onUtteranceReset(clearCompletedDetection = true)
    closeBackend()
  }

  protected open fun onUtteranceStart() {}

  protected open fun onUtteranceReset(clearCompletedDetection: Boolean) {}

  protected open fun transcribeSegmentWithTimings(
    samples: FloatArray,
    languageCode: String,
    isFinal: Boolean,
  ): Pair<String, List<AsrWordTimestamp>> = transcribeSegment(samples, languageCode, isFinal) to emptyList()

  protected open fun transcribeSegment(
    samples: FloatArray,
    languageCode: String,
    isFinal: Boolean,
  ): String = transcribeSegment(samples, languageCode)

  protected abstract fun transcribeSegment(samples: FloatArray, languageCode: String): String

  protected abstract fun closeBackend()

  private fun clearWordTimingsState() {
    discardedSampleOffset = 0L
    committedWordTimings.clear()
    lastWordTimestamps = emptyList()
  }

  private fun runInterimPass(): AudioTranscriberResult {
    val segmentSamples = bufferedSamples.copyOf(bufferedCount)
    val baseOffsetMs = (discardedSampleOffset * 1000L) / sampleRateHz.toLong()
    samplesSinceLastDecode = 0
    val decoded = decodeWindowIfSpeech(segmentSamples, isFinal = false) ?: return emptyResult()
    lastDecodeDurationMs = decoded.elapsedMs
    hasEmittedInterimInStream = true

    val rawWords = splitWords(decoded.text)
    val newWords = stripOverlapWords(committedSeamTailWords, rawWords)
    val droppedPrefixWords = rawWords.size - newWords.size
    val shiftedInterimWords =
      dropLeadingWordTimings(decoded.wordTimings, droppedPrefixWords).map { wt ->
        AsrWordTimestamp(
          word = wt.word,
          startMs = baseOffsetMs + wt.startMs,
          endMs = baseOffsetMs + wt.endMs,
        )
      }
    lastWordTimestamps = committedWordTimings + shiftedInterimWords
    lastWindowNewWords = newWords

    val interimText = newWords.joinToString(" ").trim()
    if (interimText.isEmpty() || interimText == lastEmittedInterimText) {
      return emptyResult()
    }
    lastEmittedInterimText = interimText
    val durationMs = (segmentSamples.size.toLong() * 1000L) / sampleRateHz.toLong()
    val segment = AudioTranscriberResult.Segment.create(interimText, false, 0L, durationMs)
    return AudioTranscriberResult.create(listOf(segment), clockMs())
  }

  private fun performSlidingSeamCommit(): AudioTranscriberResult {
    val windowSamples = bufferedSamples.copyOf(bufferedCount)
    val baseOffsetMs = (discardedSampleOffset * 1000L) / sampleRateHz.toLong()
    val previousWords = lastWindowNewWords
    val keepOverlap = interimConfig.seamOverlapSamples.coerceIn(0, (bufferedCount - 1).coerceAtLeast(0))

    val decoded = decodeWindowIfSpeech(windowSamples, isFinal = false)
    if (decoded != null) {
      lastDecodeDurationMs = decoded.elapsedMs
    }
    hasEmittedInterimInStream = true

    val rawWords = decoded?.let { splitWords(it.text) }.orEmpty()
    val newWindowWords = stripOverlapWords(committedSeamTailWords, rawWords)
    val droppedPrefixWords = rawWords.size - newWindowWords.size
    val unstrippedTimings =
      decoded?.wordTimings?.let { dropLeadingWordTimings(it, droppedPrefixWords) }.orEmpty()

    val segments = ArrayList<AudioTranscriberResult.Segment>(2)
    val durationMs = (windowSamples.size.toLong() * 1000L) / sampleRateHz.toLong()

    if (newWindowWords.isNotEmpty()) {
      val commitCount =
        selectCommitWordCount(
          previousWords = previousWords,
          newWindowWords = newWindowWords,
          windowSampleCount = windowSamples.size,
          overlapSampleCount = keepOverlap,
        )
      if (commitCount > 0) {
        val committedWords = newWindowWords.subList(0, commitCount)
        committedSeamTailWords =
          (committedSeamTailWords + committedWords).takeLast(SEAM_DEDUP_TAIL_WORDS)
        val committedCount = minOf(commitCount, unstrippedTimings.size)
        for (i in 0 until committedCount) {
          val wt = unstrippedTimings[i]
          committedWordTimings.add(
            AsrWordTimestamp(wt.word, baseOffsetMs + wt.startMs, baseOffsetMs + wt.endMs)
          )
        }
        val committedText = committedWords.joinToString(" ").trim()
        if (committedText.isNotEmpty()) {
          segments.add(AudioTranscriberResult.Segment.create(committedText, true, 0L, durationMs))
        }
      }
      val remainingWords = newWindowWords.subList(commitCount, newWindowWords.size)
      val remainingTimings =
        if (commitCount < unstrippedTimings.size) {
          unstrippedTimings.subList(commitCount, unstrippedTimings.size).map { wt ->
            AsrWordTimestamp(wt.word, baseOffsetMs + wt.startMs, baseOffsetMs + wt.endMs)
          }
        } else {
          emptyList()
        }
      lastWordTimestamps = committedWordTimings + remainingTimings
      val remainingText = remainingWords.joinToString(" ").trim()
      lastEmittedInterimText = remainingText
      if (remainingText.isNotEmpty()) {
        segments.add(AudioTranscriberResult.Segment.create(remainingText, false, 0L, durationMs))
      }
    } else {
      lastEmittedInterimText = ""
      lastWordTimestamps = committedWordTimings.toList()
    }

    // Slide buffer down to retain only the overlap seam tail for right-context continuity.
    if (keepOverlap > 0 && keepOverlap < bufferedCount) {
      discardedSampleOffset += (bufferedCount - keepOverlap).toLong()
      bufferedSamples.copyInto(
        destination = bufferedSamples,
        destinationOffset = 0,
        startIndex = bufferedCount - keepOverlap,
        endIndex = bufferedCount,
      )
      bufferedCount = keepOverlap
    } else {
      discardedSampleOffset += bufferedCount.toLong()
      bufferedCount = 0
    }
    samplesSinceLastDecode = 0
    lastWindowNewWords = emptyList()

    if (segments.isEmpty()) {
      return emptyResult()
    }
    return AudioTranscriberResult.create(segments, clockMs())
  }

  private data class DecodedWindow(
    val text: String,
    val wordTimings: List<AsrWordTimestamp>,
    val elapsedMs: Long,
  )

  private fun decodeWindowIfSpeech(segmentSamples: FloatArray, isFinal: Boolean): DecodedWindow? {
    if (!hasSufficientSignal(segmentSamples)) {
      return null
    }
    val startMs = monotonicClockMs()
    val (rawText, timings) =
      try {
        transcribeSegmentWithTimings(segmentSamples, forcedLanguageCode, isFinal)
      } catch (t: Throwable) {
        OnnxAsrRuntime.logE(
          "AGOnnxBufferedAsr",
          "transcribeSegment failed (${javaClass.simpleName}, lang=$forcedLanguageCode, samples=${segmentSamples.size})",
          t,
        )
        throw t
      }
    val transcript = rawText.trim()
    val elapsedMs = (monotonicClockMs() - startMs).coerceAtLeast(0L)
    return DecodedWindow(text = transcript, wordTimings = timings, elapsedMs = elapsedMs)
  }

  private fun dropLeadingWordTimings(
    timings: List<AsrWordTimestamp>,
    dropCount: Int,
  ): List<AsrWordTimestamp> {
    if (timings.isEmpty() || dropCount <= 0) return timings
    if (dropCount >= timings.size) return emptyList()
    return timings.subList(dropCount, timings.size)
  }

  private fun hasSufficientSignal(segmentSamples: FloatArray): Boolean {
    if (segmentSamples.size < MIN_SPEECH_SAMPLES) {
      return false
    }
    var sumSq = 0.0
    var maxAbs = 0f
    for (s in segmentSamples) {
      val clamped = s.coerceIn(-1f, 1f)
      val a = if (clamped < 0f) -clamped else clamped
      if (a > maxAbs) maxAbs = a
      sumSq += clamped * clamped
    }
    val rms = sqrt(sumSq / segmentSamples.size).toFloat()
    if (rms < MIN_SIGNAL_RMS) {
      OnnxAsrRuntime.logD(
        "AGOnnxBufferedAsr",
        "Skipped segment (${javaClass.simpleName}): samples=${segmentSamples.size} rms=$rms maxAbs=$maxAbs",
      )
      return false
    }
    return true
  }

  private fun resetStreamState() {
    bufferedCount = 0
    samplesSinceLastDecode = 0
    hasEmittedInterimInStream = false
    lastDecodeDurationMs = 0L
    lastWindowNewWords = emptyList()
    committedSeamTailWords = emptyList()
    lastEmittedInterimText = ""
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
    internal const val DEFAULT_MAX_SEGMENT_SAMPLES = 25 * 16_000
    internal const val MIN_SPEECH_SAMPLES = 2_400 // 150 ms at 16 kHz
    // NeMo log-mel normalization is scale-invariant; only skip digital silence / quantization floor
    // so quiet speech (e.g. -60 dBFS) and silence-wrapped segments still transcribe.
    internal const val MIN_SIGNAL_RMS = 0.0002f
    private const val INITIAL_BUFFER_CAPACITY = 16_000 * 5
    private const val SEAM_DEDUP_TAIL_WORDS = 12
    private val WHITESPACE_REGEX = Regex("""\s+""")

    internal fun splitWords(text: String): List<String> {
      val trimmed = text.trim()
      if (trimmed.isEmpty()) return emptyList()
      return trimmed.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
    }

    internal fun normalizeWordForSeam(word: String): String =
      word.trim { !it.isLetterOrDigit() }.lowercase(Locale.ROOT)

    /**
     * Picks how many leading words of [newWindowWords] to finalize before discarding the left half
     * of a `6 s` window while retaining [overlapSampleCount].
     */
    internal fun selectCommitWordCount(
      previousWords: List<String>,
      newWindowWords: List<String>,
      windowSampleCount: Int,
      overlapSampleCount: Int,
    ): Int {
      if (newWindowWords.isEmpty()) return 0

      var lcpCount = 0
      val lcpLimit = min(previousWords.size, newWindowWords.size)
      while (
        lcpCount < lcpLimit &&
          normalizeWordForSeam(previousWords[lcpCount]) == normalizeWordForSeam(newWindowWords[lcpCount])
      ) {
        lcpCount++
      }

      if (newWindowWords.size == 1) {
        // Commit a single isolated word only if an earlier pass already saw it before the slide,
        // avoiding locking a word still sitting right at the trailing seam.
        return if (lcpCount == 1) 1 else 0
      }

      val maxSafeCommit = newWindowWords.size - 1
      val commitRatio =
        (1.0 - (overlapSampleCount.toDouble() / windowSampleCount.coerceAtLeast(1).toDouble()))
          .coerceIn(0.25, 0.90)
      val ratioCommitCount = (newWindowWords.size * commitRatio).toInt().coerceIn(1, maxSafeCommit)
      if (lcpCount > 0) {
        // Never commit fewer words than the discarded left window fraction even when
        // previousWords lagged behind on an earlier short interim pass.
        return maxOf(lcpCount, ratioCommitCount).coerceAtMost(maxSafeCommit)
      }

      return ratioCommitCount
    }

    /**
     * Removes any leading words in [newWords] that duplicate the tail of [committedTail], allowing
     * up to one split boundary fragment at index `0` when at least `2` consecutive words match.
     */
    internal fun stripOverlapWords(
      committedTail: List<String>,
      newWords: List<String>,
    ): List<String> {
      if (committedTail.isEmpty() || newWords.isEmpty()) return newWords

      val normTail = committedTail.map(::normalizeWordForSeam)
      val normNew = newWords.map(::normalizeWordForSeam)
      val maxAnchorOffset = if (normNew.size >= 3 && normTail.size >= 2) 1 else 0

      for (anchorOffset in 0..maxAnchorOffset) {
        val minOverlap = if (anchorOffset == 0) 1 else 2
        val maxK = min(normTail.size, normNew.size - anchorOffset)
        for (k in maxK downTo minOverlap) {
          var allMatched = true
          for (i in 0 until k) {
            val tailWord = normTail[normTail.size - k + i]
            val newWord = normNew[anchorOffset + i]
            if (tailWord.isEmpty() || tailWord != newWord) {
              allMatched = false
              break
            }
          }
          if (allMatched) {
            return newWords.subList(anchorOffset + k, newWords.size)
          }
        }
      }
      return newWords
    }
  }
}
