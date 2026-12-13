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

package com.google.ai.edge.gallery.customtasks.livechat.services

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler
import android.util.Log
import com.google.ai.edge.gallery.services.asr.LiveChatEchoCancellationBridge
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

private const val TAG = "AGLiveChatAudioSession"

/**
 * Manages full-duplex communication audio routing and hardware echo-cancellation session state for
 * Live Chat.
 */
interface LiveChatAudioSessionController {
  /** Whether hardware [AcousticEchoCanceler] is available on this device. */
  val isHardwareAecSupported: Boolean

  /** Enters communication audio mode, requests speech audio focus, and routes output cleanly. */
  fun activate()

  /** Refreshes the active communication output route (e.g. speakerphone vs connected headset). */
  fun updateAudioRoute()

  /** Restores the system audio mode, clears communication routing, and abandons audio focus. */
  fun deactivate()
}

/** No-op [LiveChatAudioSessionController] for JVM unit tests. */
internal object NoOpLiveChatAudioSessionController : LiveChatAudioSessionController {
  override val isHardwareAecSupported: Boolean = true

  override fun activate() {}

  override fun updateAudioRoute() {}

  override fun deactivate() {}
}

/**
 * Android [AudioManager] implementation that configures `MODE_IN_COMMUNICATION` and speakerphone /
 * headset routing so Android's audio HAL feeds TTS output as the reference signal into hardware
 * [AcousticEchoCanceler].
 */
class AndroidLiveChatAudioSessionController
@Inject
constructor(@ApplicationContext context: Context) : LiveChatAudioSessionController {

  private val audioManager: AudioManager? =
    context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

  private val lock = Any()
  private var isActive = false
  private var previousMode: Int = AudioManager.MODE_NORMAL
  private var focusRequest: AudioFocusRequest? = null

  override val isHardwareAecSupported: Boolean
    get() = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)

  override fun activate() {
    val manager = audioManager ?: return
    synchronized(lock) {
      if (!isActive) {
        previousMode = runCatching { manager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        isActive = true
      }
      requestAudioFocus(manager)
      runCatching {
          if (manager.mode != AudioManager.MODE_IN_COMMUNICATION) {
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
          }
        }
        .onFailure { Log.w(TAG, "Failed to enter MODE_IN_COMMUNICATION", it) }
      routeCommunicationDevice(manager)
      LiveChatEchoCancellationBridge.registerRouteProbe { readSpeakerAndVolumeState(manager) }
    }
  }

  override fun updateAudioRoute() {
    val manager = audioManager ?: return
    synchronized(lock) {
      if (!isActive) return
      runCatching {
          if (manager.mode != AudioManager.MODE_IN_COMMUNICATION) {
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
          }
        }
        .onFailure { Log.w(TAG, "Failed to maintain MODE_IN_COMMUNICATION", it) }
      routeCommunicationDevice(manager)
      val (isSpeaker, volumeRatio) = readSpeakerAndVolumeState(manager)
      LiveChatEchoCancellationBridge.updateAudioRouteState(isSpeaker, volumeRatio)
    }
  }

  override fun deactivate() {
    val manager = audioManager ?: return
    synchronized(lock) {
      if (!isActive) return
      isActive = false
      LiveChatEchoCancellationBridge.registerRouteProbe(null)
      LiveChatEchoCancellationBridge.resetAll()
      runCatching { manager.clearCommunicationDevice() }
        .onFailure { Log.w(TAG, "Failed to clear communication device", it) }
      runCatching { manager.mode = previousMode }
        .onFailure { Log.w(TAG, "Failed to restore audio mode", it) }
      focusRequest?.let { req ->
        runCatching { manager.abandonAudioFocusRequest(req) }
          .onFailure { Log.w(TAG, "Failed to abandon audio focus", it) }
      }
    }
  }

  private fun requestAudioFocus(manager: AudioManager) {
    val request =
      focusRequest
        ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
          .setAudioAttributes(
            AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
              .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
              .build()
          )
          .build()
          .also { focusRequest = it }
    runCatching { manager.requestAudioFocus(request) }
      .onFailure { Log.w(TAG, "Failed to request audio focus", it) }
  }

  private fun routeCommunicationDevice(manager: AudioManager) {
    runCatching {
        val devices = manager.availableCommunicationDevices
        val preferredExternal =
          devices.firstOrNull { it.type in HEADSET_COMMUNICATION_DEVICE_TYPES }
        val speaker =
          devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        val targetDevice = preferredExternal ?: speaker
        if (targetDevice != null && manager.communicationDevice?.id != targetDevice.id) {
          manager.setCommunicationDevice(targetDevice)
        }
      }
      .onFailure { Log.w(TAG, "Failed to route communication device", it) }
  }

  private fun readSpeakerAndVolumeState(manager: AudioManager): Pair<Boolean, Float> {
    val currentDeviceType = manager.communicationDevice?.type
    val isExternalHeadset =
      currentDeviceType in HEADSET_COMMUNICATION_DEVICE_TYPES ||
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
          it.type in HEADSET_COMMUNICATION_DEVICE_TYPES
        }
    val voiceRatio = streamVolumeRatio(manager, AudioManager.STREAM_VOICE_CALL)
    val musicRatio = streamVolumeRatio(manager, AudioManager.STREAM_MUSIC)
    return (!isExternalHeadset) to maxOf(voiceRatio, musicRatio)
  }

  private fun streamVolumeRatio(manager: AudioManager, streamType: Int): Float =
    runCatching {
        val maxVol = manager.getStreamMaxVolume(streamType)
        if (maxVol <= 0) 0f else (manager.getStreamVolume(streamType).toFloat() / maxVol).coerceIn(0f, 1f)
      }
      .getOrDefault(0.75f)

  private companion object {
    val HEADSET_COMMUNICATION_DEVICE_TYPES =
      setOf(
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_HEARING_AID,
      )
  }
}
