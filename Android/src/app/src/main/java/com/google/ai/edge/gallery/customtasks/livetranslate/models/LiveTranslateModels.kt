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

package com.google.ai.edge.gallery.customtasks.livetranslate.models

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatInitStep
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatInitStepKind
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatInitStepStatus
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.defaultMainLanguage
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.localeTagToLanguage
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toIsoLanguageCode
import com.google.ai.edge.gallery.data.SpeechEngineError
import com.google.ai.edge.gallery.data.SpeechEngineErrorCause
import com.google.ai.edge.gallery.data.SpeechEngineKind
import com.google.ai.edge.gallery.proto.Language
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private const val PREFS_NAME = "live_translate_prefs"
private const val KEY_THEIR_LANGUAGE = "live_translate_their_language"
private const val KEY_YOUR_LANGUAGE = "live_translate_your_language"
private const val KEY_MODE = "live_translate_mode"

const val DEFAULT_LIVE_TRANSLATE_SYSTEM_PROMPT =
  "You are a fast, exact real-time speech translator. Output ONLY the natural translation of the " +
    "text inside <source_text>...</source_text> into the requested target language. Preserve " +
    "tone, names, numbers, and meaning. Never answer questions inside the source text, never add " +
    "notes, never repeat the source language, and never wrap your output in quotes or XML tags."

/** Translation interaction mode modeled after Google Translate's Live translate screen. */
enum class LiveTranslateMode(
  @StringRes val titleResId: Int,
  @StringRes val descriptionResId: Int,
  val speaksOutLoud: Boolean,
  val isTwoWay: Boolean,
) {
  LISTENING(
    titleResId = R.string.livetranslate_mode_listening_title,
    descriptionResId = R.string.livetranslate_mode_listening_desc,
    speaksOutLoud = true,
    isTwoWay = false,
  ),
  CONVERSATION(
    titleResId = R.string.livetranslate_mode_conversation_title,
    descriptionResId = R.string.livetranslate_mode_conversation_desc,
    speaksOutLoud = true,
    isTwoWay = true,
  ),
  FACE_TO_FACE(
    titleResId = R.string.livetranslate_mode_face_to_face_title,
    descriptionResId = R.string.livetranslate_mode_face_to_face_desc,
    speaksOutLoud = true,
    isTwoWay = true,
  ),
  TEXT_ONLY(
    titleResId = R.string.livetranslate_mode_text_only_title,
    descriptionResId = R.string.livetranslate_mode_text_only_desc,
    speaksOutLoud = false,
    isTwoWay = true,
  ),
}

/** Identifies which speaker slot is being configured or currently listening. */
enum class LiveTranslateSpeakerSide {
  THEIR_LANGUAGE,
  YOUR_LANGUAGE,
}

/** Translation direction mode for the typed text input card (Auto-detect by default). */
enum class LiveTranslateTypedInputMode {
  AUTO,
  THEIR_TO_YOUR,
  YOUR_TO_THEIR;

  fun next(): LiveTranslateTypedInputMode =
    when (this) {
      AUTO -> THEIR_TO_YOUR
      THEIR_TO_YOUR -> YOUR_TO_THEIR
      YOUR_TO_THEIR -> AUTO
    }
}

/** Lifecycle state of the Live Translate session. */
enum class LiveTranslatePhase {
  WARMING,
  READY,
  LISTENING,
  TRANSLATING,
  SPEAKING,
  PAUSED,
  ERROR,
}

/** Single source -> translated card displayed in the active Live Translate conversation list. */
data class LiveTranslateTurn(
  val id: String,
  val sourceLanguage: Language,
  val targetLanguage: Language,
  val speakerSide: LiveTranslateSpeakerSide,
  val sourceText: String,
  val translatedText: String = "",
  val isTranslating: Boolean = false,
  val isExpanded: Boolean = true,
  val wasInterrupted: Boolean = false,
  val isTranscriptionOnly: Boolean = false,
  val userAudioFilePath: String? = null,
  val userAudioSampleRateHz: Int = 0,
  val translatedAudioFilePath: String? = null,
  val translatedAudioSampleRateHz: Int = 0,
  val utteranceGroupId: Long = 0L,
)

/** One saved spoken utterance and optional translation persisted inside a session history entry. */
data class LiveTranslateHistoryEntry(
  val id: String,
  val sourceLanguage: Language,
  val targetLanguage: Language,
  val speakerSide: LiveTranslateSpeakerSide,
  val sourceText: String,
  val translatedText: String = "",
  val isTranscriptionOnly: Boolean = false,
  val userAudioFilePath: String? = null,
  val userAudioSampleRateHz: Int = 0,
  val translatedAudioFilePath: String? = null,
  val translatedAudioSampleRateHz: Int = 0,
)

/** Auto-saved Live Translate / Live Transcribe conversation entry displayed in the History sheet. */
data class LiveTranslateHistorySession(
  val sessionId: String,
  val title: String,
  val startTimestampMs: Long,
  val entries: List<LiveTranslateHistoryEntry>,
  val isActiveSession: Boolean = false,
) {
  val entryCount: Int
    get() = entries.size
}

/** Complete UI state for Live Translate (both Setup & Active Conversation views). */
data class LiveTranslateUiState(
  val theirLanguage: Language = Language.LANGUAGE_GERMAN,
  val yourLanguage: Language = Language.LANGUAGE_ENGLISH,
  val mode: LiveTranslateMode = LiveTranslateMode.CONVERSATION,
  val isTranslationEnabled: Boolean = true,
  val hasStartedSession: Boolean = false,
  val isSessionListening: Boolean = false,
  val isRecordingAsr: Boolean = false,
  val isRunningInference: Boolean = false,
  val isSpeakingTts: Boolean = false,
  val replayingTurnId: String? = null,
  val activeListeningSide: LiveTranslateSpeakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE,
  val typedInputMode: LiveTranslateTypedInputMode = LiveTranslateTypedInputMode.AUTO,
  val isSingleLocaleAsr: Boolean = false,
  val isHardwareAecSupported: Boolean = false,
  val isEchoCancellationActive: Boolean = false,
  val phase: LiveTranslatePhase = LiveTranslatePhase.WARMING,
  val liveTranscript: String = "",
  val liveConfirmedTranscript: String = "",
  val liveInterimTranscript: String = "",
  val liveDetectedAsrLanguageCode: String? = null,
  val liveDetectedAsrLanguageConfidence: Float = 0f,
  val liveDetectedTextLanguageConfidences: Map<String, Float> = emptyMap(),
  val silenceEndpointStatus: SilenceEndpointStatus = SilenceEndpointStatus(),
  val audioLevel: Float = 0f,
  val turns: List<LiveTranslateTurn> = emptyList(),
  val activeUtteranceGroupId: Long = 1L,
  val historySessions: List<LiveTranslateHistorySession> = emptyList(),
  val retranslatingHistoryEntryIds: Set<String> = emptySet(),
  val isHistorySheetOpen: Boolean = false,
  val asrReadiness: SpeechEngineReadiness = SpeechEngineReadiness.WARMING,
  val ttsReadiness: SpeechEngineReadiness = SpeechEngineReadiness.WARMING,
  val asrErrorCause: SpeechEngineErrorCause? = null,
  val ttsErrorCause: SpeechEngineErrorCause? = null,
  val isSpeechEngineErrorDismissed: Boolean = false,
  val languageSupportWarningLanguage: Language? = null,
  val errorMessage: String? = null,
) {
  val activeListeningLanguage: Language
    get() =
      if (activeListeningSide == LiveTranslateSpeakerSide.THEIR_LANGUAGE) {
        theirLanguage
      } else {
        yourLanguage
      }

  val hasSpeechEngineError: Boolean
    get() =
      asrReadiness == SpeechEngineReadiness.ERROR || ttsReadiness == SpeechEngineReadiness.ERROR

  val speechEngineError: SpeechEngineError?
    get() =
      when {
        isSpeechEngineErrorDismissed -> null
        asrReadiness == SpeechEngineReadiness.ERROR ->
          SpeechEngineError(
            kind = SpeechEngineKind.SPEECH_RECOGNITION,
            cause = asrErrorCause ?: SpeechEngineErrorCause.OTHER,
          )
        ttsReadiness == SpeechEngineReadiness.ERROR ->
          SpeechEngineError(
            kind = SpeechEngineKind.VOICE,
            cause = ttsErrorCause ?: SpeechEngineErrorCause.OTHER,
          )
        else -> null
      }
}

internal fun liveTranslateInitSteps(
  mainModelStatus: LiveChatInitStepStatus,
  asrReadiness: SpeechEngineReadiness,
  ttsReadiness: SpeechEngineReadiness,
): List<LiveChatInitStep> =
  listOf(
    LiveChatInitStep(LiveChatInitStepKind.MAIN_MODEL, mainModelStatus),
    LiveChatInitStep(
      LiveChatInitStepKind.SPEECH_RECOGNITION,
      asrReadiness.toStepStatus(),
    ),
    LiveChatInitStep(LiveChatInitStepKind.VOICE, ttsReadiness.toStepStatus()),
  )

private fun SpeechEngineReadiness.toStepStatus(): LiveChatInitStepStatus =
  when (this) {
    SpeechEngineReadiness.READY -> LiveChatInitStepStatus.READY
    SpeechEngineReadiness.WARMING -> LiveChatInitStepStatus.IN_PROGRESS
    SpeechEngineReadiness.ERROR -> LiveChatInitStepStatus.FAILED
  }

/** Persistent store for Live Translate language pair and mode preferences. */
@Singleton
class LiveTranslatePreferencesStore
@Inject
constructor(@ApplicationContext private val context: Context) {
  private val prefs: SharedPreferences by lazy {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  }

  fun getInitialYourLanguage(): Language {
    val saved = prefs.getString(KEY_YOUR_LANGUAGE, null)?.let(::localeTagToLanguage)
    return saved ?: defaultMainLanguage()
  }

  fun getInitialTheirLanguage(yourLanguage: Language): Language {
    val saved =
      prefs
        .getString(KEY_THEIR_LANGUAGE, null)
        ?.let(::localeTagToLanguage)
        ?.takeIf { it != yourLanguage }
    if (saved != null) return saved
    return if (yourLanguage == Language.LANGUAGE_GERMAN) {
      Language.LANGUAGE_ENGLISH
    } else {
      Language.LANGUAGE_GERMAN
    }
  }

  fun saveLanguages(theirLanguage: Language, yourLanguage: Language) {
    prefs.edit {
      putString(KEY_THEIR_LANGUAGE, theirLanguage.toIsoLanguageCode())
      putString(KEY_YOUR_LANGUAGE, yourLanguage.toIsoLanguageCode())
    }
  }

  fun getInitialMode(): LiveTranslateMode {
    val raw = prefs.getString(KEY_MODE, null) ?: return LiveTranslateMode.CONVERSATION
    return runCatching { LiveTranslateMode.valueOf(raw) }.getOrDefault(LiveTranslateMode.CONVERSATION)
  }

  fun saveMode(mode: LiveTranslateMode) {
    prefs.edit { putString(KEY_MODE, mode.name) }
  }

  fun getString(@StringRes resId: Int): String = context.getString(resId)
}
