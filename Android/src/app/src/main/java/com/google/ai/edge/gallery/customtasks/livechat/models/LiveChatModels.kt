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

package com.google.ai.edge.gallery.customtasks.livechat.models

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.data.SpeechEngineError
import com.google.ai.edge.gallery.data.SpeechEngineErrorCause
import com.google.ai.edge.gallery.data.SpeechEngineKind
import com.google.ai.edge.gallery.data.TtsVoice
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private const val PREFS_NAME = "live_chat_prefs"
private const val KEY_SYSTEM_PROMPT_OVERRIDE = "live_chat_system_prompt_override"
private const val KEY_LAST_ENTRY_GREETING = "live_chat_last_entry_greeting"
private const val KEY_SILENCE_THRESHOLD_MS = "live_chat_silence_threshold_ms"
private const val KEY_BARGE_IN_SENSITIVITY = "live_chat_barge_in_sensitivity"
private const val KEY_TTS_SPEED = "live_chat_tts_speed"
private const val KEY_AUDIO_ROUTE_PREFERENCE = "live_chat_audio_route_preference"

const val MIN_LIVE_CHAT_TTS_SPEED = 0.2f
const val MAX_LIVE_CHAT_TTS_SPEED = 3.0f
const val DEFAULT_LIVE_CHAT_TTS_SPEED = 1.0f
const val DEFAULT_LIVE_CHAT_SILENCE_THRESHOLD_MS = 600L

fun normalizeLiveChatTtsSpeed(speed: Float): Float =
  (((speed.coerceIn(MIN_LIVE_CHAT_TTS_SPEED, MAX_LIVE_CHAT_TTS_SPEED) * 20f).toInt().let { steps ->
    val rounded = kotlin.math.round(speed.coerceIn(MIN_LIVE_CHAT_TTS_SPEED, MAX_LIVE_CHAT_TTS_SPEED) * 20f)
    rounded / 20f
  })).coerceIn(MIN_LIVE_CHAT_TTS_SPEED, MAX_LIVE_CHAT_TTS_SPEED)

const val DEFAULT_LIVE_CHAT_SYSTEM_PROMPT =
  "You are a helpful, friendly, and natural voice assistant in a real-time live conversation. " +
    "Keep your responses clear, conversational, and concise so they sound great when spoken aloud. " +
    "Avoid markdown tables, code blocks, or long bulleted lists unless the user specifically asks for them."

/** Lifecycle phase of the Live Chat voice conversation. */
enum class LiveChatPhase {
  /** Main AI model, ASR engine, or TTS engine is still warming up. */
  WARMING,

  /** Subsystems are ready; waiting to start (e.g., mic permission needed). */
  READY,

  /** Echo-cancelled ASR is actively listening for the user's voice. */
  LISTENING,

  /** User speech was submitted; the AI model is generating a response. */
  THINKING,

  /** TTS engine is speaking the AI's reply while echo-cancelled ASR monitors for barge-in. */
  SPEAKING,

  /** User paused/muted the live microphone. */
  PAUSED,

  /** One of the selected speech engines failed and needs user attention. */
  ERROR,
}

/** A single turn in the Live Chat transcript. */
data class LiveChatTurn(
  val id: String,
  val isUser: Boolean,
  val text: String,
  val wasInterrupted: Boolean = false,
  val attachedImage: Bitmap? = null,
  val visionSource: LiveChatVisionAttachmentSource = LiveChatVisionAttachmentSource.NONE,
  val imageFilePath: String? = null,
  val audioFilePath: String? = null,
  val audioSampleRateHz: Int = 0,
)

/** Checklist step displayed while Live Chat initializes its subsystems. */
enum class LiveChatInitStepKind(@StringRes val labelResId: Int) {
  MAIN_MODEL(R.string.livechat_init_step_main_model),
  SPEECH_RECOGNITION(R.string.livechat_init_step_asr),
  VOICE(R.string.livechat_init_step_tts),
}

enum class LiveChatInitStepStatus {
  IN_PROGRESS,
  READY,
  FAILED,
}

data class LiveChatInitStep(val kind: LiveChatInitStepKind, val status: LiveChatInitStepStatus)

internal fun liveChatInitSteps(
  mainModelStatus: LiveChatInitStepStatus,
  asrReadiness: SpeechEngineReadiness,
  ttsReadiness: SpeechEngineReadiness,
): List<LiveChatInitStep> =
  listOf(
    LiveChatInitStep(LiveChatInitStepKind.MAIN_MODEL, mainModelStatus),
    LiveChatInitStep(LiveChatInitStepKind.SPEECH_RECOGNITION, asrReadiness.toLiveChatStepStatus()),
    LiveChatInitStep(LiveChatInitStepKind.VOICE, ttsReadiness.toLiveChatStepStatus()),
  )

private fun SpeechEngineReadiness.toLiveChatStepStatus(): LiveChatInitStepStatus =
  when (this) {
    SpeechEngineReadiness.READY -> LiveChatInitStepStatus.READY
    SpeechEngineReadiness.WARMING -> LiveChatInitStepStatus.IN_PROGRESS
    SpeechEngineReadiness.ERROR -> LiveChatInitStepStatus.FAILED
  }

/** Display item in the Live Chat history side sheet. */
data class LiveChatHistorySession(
  val sessionId: String,
  val title: String,
  val timestampMs: Long,
  val turns: List<LiveChatTurn>,
  val isActiveSession: Boolean = false,
)

/** Active output device route used during Live Chat communication audio mode. */
enum class LiveChatAudioRoute {
  SPEAKER,
  BLUETOOTH,
  WIRED_HEADSET,
  EARPIECE,
}

/** User preference for selecting the Live Chat communication audio output route. */
enum class LiveChatAudioRoutePreference {
  AUTO,
  SPEAKER,
  BLUETOOTH,
  EARPIECE,
}

/** Snapshot of active and available Live Chat audio routes. */
data class LiveChatAudioRouteState(
  val activeRoute: LiveChatAudioRoute = LiveChatAudioRoute.SPEAKER,
  val preference: LiveChatAudioRoutePreference = LiveChatAudioRoutePreference.AUTO,
  val activeDeviceName: String? = null,
  val isBluetoothAvailable: Boolean = false,
  val isWiredHeadsetAvailable: Boolean = false,
  val isEarpieceAvailable: Boolean = false,
)

/** UI state for the Live Chat screen. */
data class LiveChatUiState(
  val phase: LiveChatPhase = LiveChatPhase.WARMING,
  val isLiveSessionActive: Boolean = false,
  val isRecordingAsr: Boolean = false,
  val isRunningInference: Boolean = false,
  val isWaitingForFirstToken: Boolean = false,
  val isSpeakingTts: Boolean = false,
  val isTtsDucked: Boolean = false,
  val isEchoCancellationActive: Boolean = false,
  val isHardwareAecSupported: Boolean = false,
  val isCameraEnabled: Boolean = false,
  val useFrontCamera: Boolean = false,
  val isScreenShareEnabled: Boolean = false,
  val hasOverlayPermission: Boolean = false,
  val latestScreenCapturePreview: Bitmap? = null,
  val lastScreenCapturedAtMs: Long = 0L,
  val liveTranscript: String = "",
  val silenceEndpointStatus: SilenceEndpointStatus =
    SilenceEndpointStatus(totalMs = DEFAULT_LIVE_CHAT_SILENCE_THRESHOLD_MS),
  val silenceThresholdMs: Long = DEFAULT_LIVE_CHAT_SILENCE_THRESHOLD_MS,
  val bargeInSensitivity: LiveChatBargeInSensitivity = LiveChatBargeInSensitivity.MEDIUM,
  val ttsSpeed: Float = DEFAULT_LIVE_CHAT_TTS_SPEED,
  val ttsSupportsSpeedControl: Boolean = true,
  val availableTtsVoices: List<TtsVoice> = emptyList(),
  val selectedTtsVoiceId: String = "",
  val audioRouteState: LiveChatAudioRouteState = LiveChatAudioRouteState(),
  val assistantDialogue: String = "",
  val activeSpokenText: String = "",
  val activeSpokenWordIndex: Int? = null,
  val activeSpokenWordCharRange: IntRange? = null,
  val activeSpokenOffsetHint: Int = 0,
  val turns: List<LiveChatTurn> = emptyList(),
  val audioLevel: Float = 0f,
  val asrReadiness: SpeechEngineReadiness = SpeechEngineReadiness.WARMING,
  val ttsReadiness: SpeechEngineReadiness = SpeechEngineReadiness.WARMING,
  val asrErrorCause: SpeechEngineErrorCause? = null,
  val ttsErrorCause: SpeechEngineErrorCause? = null,
  val isSpeechEngineErrorDismissed: Boolean = false,
  val errorMessage: String? = null,
  val asrModelDisplayName: String = "",
  val asrLanguageCode: String = AsrDefaults.LANGUAGE_CODE,
  val asrDetectedLanguageCode: String? = null,
  val asrLanguageControlMode: AsrLanguageControlMode = AsrLanguageControlMode.FORCED_SINGLE,
  val availableAsrLanguages: List<Language> = emptyList(),
  val replayingTurnId: String? = null,
  val replayingHistoryTurnId: String? = null,
) {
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

/**
 * Transitions [LiveChatUiState] to mic-muted without interrupting any active AI inference or TTS
 * playback.
 */
internal fun LiveChatUiState.withMicMuted(): LiveChatUiState =
  copy(
    isLiveSessionActive = false,
    isEchoCancellationActive = false,
    liveTranscript = "",
    audioLevel = 0f,
    phase =
      when {
        hasSpeechEngineError -> LiveChatPhase.ERROR
        isSpeakingTts -> LiveChatPhase.SPEAKING
        isRunningInference -> LiveChatPhase.THINKING
        else -> LiveChatPhase.PAUSED
      },
  )

/**
 * Transitions [LiveChatUiState] to mic-unmuted while preserving active AI thinking/speaking state.
 */
internal fun LiveChatUiState.withMicUnmuted(isHardwareAecSupported: Boolean): LiveChatUiState =
  copy(
    isLiveSessionActive = true,
    isEchoCancellationActive = true,
    isHardwareAecSupported = isHardwareAecSupported,
    phase =
      when {
        hasSpeechEngineError -> LiveChatPhase.ERROR
        isSpeakingTts -> LiveChatPhase.SPEAKING
        isRunningInference -> LiveChatPhase.THINKING
        else -> LiveChatPhase.LISTENING
      },
  )

/** Stores Live Chat preferences and string resolution outside the ViewModel. */
@Singleton
class LiveChatPreferencesStore
@Inject
constructor(@ApplicationContext private val context: Context) {
  private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  fun getString(@StringRes resId: Int, vararg formatArgs: Any): String =
    context.getString(resId, *formatArgs)

  fun getSystemPromptOverride(): String? = prefs.getString(KEY_SYSTEM_PROMPT_OVERRIDE, null)

  fun saveSystemPromptOverride(prompt: String?) {
    prefs.edit {
      if (prompt.isNullOrBlank()) {
        remove(KEY_SYSTEM_PROMPT_OVERRIDE)
      } else {
        putString(KEY_SYSTEM_PROMPT_OVERRIDE, prompt)
      }
    }
  }

  /** Last spoken entry greeting, used to avoid repeating the same line on consecutive entries. */
  fun getLastEntryGreeting(): String? = prefs.getString(KEY_LAST_ENTRY_GREETING, null)

  fun saveLastEntryGreeting(greeting: String) {
    prefs.edit { putString(KEY_LAST_ENTRY_GREETING, greeting) }
  }

  fun getSilenceThresholdMs(): Long {
    val raw = prefs.getLong(KEY_SILENCE_THRESHOLD_MS, DEFAULT_LIVE_CHAT_SILENCE_THRESHOLD_MS)
    return LiveChatSilenceEndpointDetector.clampThresholdMs(raw)
  }

  fun saveSilenceThresholdMs(thresholdMs: Long) {
    prefs.edit {
      putLong(KEY_SILENCE_THRESHOLD_MS, LiveChatSilenceEndpointDetector.clampThresholdMs(thresholdMs))
    }
  }

  fun getBargeInSensitivity(): LiveChatBargeInSensitivity {
    val stored = prefs.getString(KEY_BARGE_IN_SENSITIVITY, null)
    return LiveChatBargeInSensitivity.entries.firstOrNull { it.name == stored }
      ?: LiveChatBargeInSensitivity.MEDIUM
  }

  fun saveBargeInSensitivity(sensitivity: LiveChatBargeInSensitivity) {
    prefs.edit { putString(KEY_BARGE_IN_SENSITIVITY, sensitivity.name) }
  }

  fun getTtsSpeed(): Float =
    normalizeLiveChatTtsSpeed(prefs.getFloat(KEY_TTS_SPEED, DEFAULT_LIVE_CHAT_TTS_SPEED))

  fun saveTtsSpeed(speed: Float) {
    prefs.edit { putFloat(KEY_TTS_SPEED, normalizeLiveChatTtsSpeed(speed)) }
  }

  fun getAudioRoutePreference(): LiveChatAudioRoutePreference {
    val stored = prefs.getString(KEY_AUDIO_ROUTE_PREFERENCE, null)
    return LiveChatAudioRoutePreference.entries.firstOrNull { it.name == stored }
      ?: LiveChatAudioRoutePreference.AUTO
  }

  fun saveAudioRoutePreference(preference: LiveChatAudioRoutePreference) {
    prefs.edit { putString(KEY_AUDIO_ROUTE_PREFERENCE, preference.name) }
  }
}
