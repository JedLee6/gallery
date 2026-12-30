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

package com.google.ai.edge.gallery.customtasks.texttospeech.models

import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.data.SpeechEngineError
import com.google.ai.edge.gallery.data.TtsVoice
import com.google.ai.edge.gallery.services.tts.DEFAULT_TTS_LANGUAGE_CODE
import com.google.ai.edge.gallery.services.tts.TtsModelIdentifier
import com.google.ai.edge.gallery.services.tts.TtsSettingsRepository

/** Selectable speech synthesis language option exposed by the active TTS model. */
data class TtsLanguageOption(
  val tag: String,
  val displayName: String,
)

/** A speakable word slice in [GeneratedSpeechAudio.sourceText] paired with its millisecond window. */
data class TimedWordSpan(
  val charRange: IntRange,
  val startMs: Long,
  val endMs: Long,
)

/** Result of synthesizing text into a seekable WAV file with aligned word timings. */
data class GeneratedSpeechAudio(
  val wavFilePath: String,
  val suggestedFileName: String,
  val sourceText: String,
  val durationMs: Long,
  val sampleRateHz: Int,
  val modelDisplayName: String,
  val languageTag: String,
  val voiceLabel: String,
  val wordSpans: List<TimedWordSpan>,
)

/** Auto-saved Text to Speech history record backed by a persistent WAV copy and word spans. */
data class TextToSpeechHistoryEntry(
  val id: String,
  val createdAtMs: Long,
  val sourceText: String,
  val wavFilePath: String,
  val suggestedFileName: String,
  val durationMs: Long,
  val sampleRateHz: Int,
  val modelDisplayName: String,
  val languageTag: String,
  val voiceLabel: String,
  val wordSpans: List<TimedWordSpan>,
) {
  fun toGeneratedSpeechAudio(): GeneratedSpeechAudio =
    GeneratedSpeechAudio(
      wavFilePath = wavFilePath,
      suggestedFileName = suggestedFileName,
      sourceText = sourceText,
      durationMs = durationMs,
      sampleRateHz = sampleRateHz,
      modelDisplayName = modelDisplayName,
      languageTag = languageTag,
      voiceLabel = voiceLabel,
      wordSpans = wordSpans,
    )
}

/** Complete UI state for the Text to Speech screen. */
data class TextToSpeechUiState(
  val ttsEngineId: String = TtsModelIdentifier.ANDROID_NATIVE,
  val ttsModelName: String = "",
  val ttsReadiness: SpeechEngineReadiness = SpeechEngineReadiness.READY,
  val unavailableModelName: String? = null,
  val supportsSpeedControl: Boolean = true,
  val languageOptions: List<TtsLanguageOption> = emptyList(),
  val selectedLanguageCode: String = DEFAULT_TTS_LANGUAGE_CODE,
  val availableVoices: List<TtsVoice> = emptyList(),
  val selectedVoiceId: String = "",
  val inputText: String = "",
  val isGenerating: Boolean = false,
  val isPreparingEngine: Boolean = false,
  val statusMessage: String = "",
  val generatedAudio: GeneratedSpeechAudio? = null,
  val isPlaying: Boolean = false,
  val currentPositionMs: Long = 0L,
  val isScrubbing: Boolean = false,
  val scrubPositionMs: Long = 0L,
  val playbackSpeed: Float = 1.0f,
  val errorMessage: String? = null,
  val statusToastMessage: String? = null,
  val speechEngineError: SpeechEngineError? = null,
  val isSavingToDownloads: Boolean = false,
  val historyEntries: List<TextToSpeechHistoryEntry> = emptyList(),
  val isHistorySheetOpen: Boolean = false,
  val activeHistoryId: String? = null,
  val replayingHistoryId: String? = null,
  val historyPlaybackPositionMs: Long = 0L,
  val isHistoryPlaying: Boolean = false,
) {
  /** Effective timeline position shown on the scrubber and used to highlight the active word. */
  val displayPositionMs: Long
    get() {
      val duration = generatedAudio?.durationMs ?: 0L
      val raw = if (isScrubbing) scrubPositionMs else currentPositionMs
      return if (duration > 0L) raw.coerceIn(0L, duration) else 0L
    }

  /** Currently highlighted word span in [GeneratedSpeechAudio.sourceText], if any. */
  val activeWordSpan: TimedWordSpan?
    get() {
      val audio = generatedAudio ?: return null
      return TextToSpeechWordAligner.findActiveWordSpan(
        spans = audio.wordSpans,
        positionMs = displayPositionMs,
        durationMs = audio.durationMs,
        isActiveOrScrubbing = isPlaying || isScrubbing || displayPositionMs > 0L,
      )
    }

  /** Currently highlighted word span for inline playback inside the TTS history sheet. */
  fun activeWordSpanForHistory(entry: TextToSpeechHistoryEntry): TimedWordSpan? {
    if (replayingHistoryId != entry.id) return null
    val clampedPos =
      if (entry.durationMs > 0L) {
        historyPlaybackPositionMs.coerceIn(0L, entry.durationMs)
      } else {
        0L
      }
    return TextToSpeechWordAligner.findActiveWordSpan(
      spans = entry.wordSpans,
      positionMs = clampedPos,
      durationMs = entry.durationMs,
      isActiveOrScrubbing = isHistoryPlaying || clampedPos > 0L,
    )
  }
}
