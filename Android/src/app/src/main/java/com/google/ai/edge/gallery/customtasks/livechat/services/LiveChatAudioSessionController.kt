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
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatAudioRoute
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatAudioRoutePreference
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatAudioRouteState
import com.google.ai.edge.gallery.services.asr.LiveChatEchoCancellationBridge
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "AGLiveChatAudioSession"

/**
 * Manages full-duplex communication audio routing and hardware echo-cancellation session state for
 * Live Chat.
 */
interface LiveChatAudioSessionController {
  /** Whether hardware [AcousticEchoCanceler] is available on this device. */
  val isHardwareAecSupported: Boolean

  /** Observable snapshot of the current output route and available devices. */
  val audioRouteState: StateFlow<LiveChatAudioRouteState>

  /** Enters communication audio mode, requests speech audio focus, and routes output cleanly. */
  fun activate()

  /** Refreshes the active communication output route (e.g. speakerphone vs connected headset). */
  fun updateAudioRoute()

  /** Applies an explicit [LiveChatAudioRoutePreference] (auto, speaker, bluetooth, or earpiece). */
  fun setAudioRoutePreference(preference: LiveChatAudioRoutePreference)

  /** Restores the system audio mode, clears communication routing, and abandons audio focus. */
  fun deactivate()
}

/** No-op [LiveChatAudioSessionController] for JVM unit tests. */
internal object NoOpLiveChatAudioSessionController : LiveChatAudioSessionController {
  private val _audioRouteState = MutableStateFlow(LiveChatAudioRouteState())

  override val isHardwareAecSupported: Boolean = true

  override val audioRouteState: StateFlow<LiveChatAudioRouteState> = _audioRouteState.asStateFlow()

  override fun activate() {}

  override fun updateAudioRoute() {}

  override fun setAudioRoutePreference(preference: LiveChatAudioRoutePreference) {
    val active =
      when (preference) {
        LiveChatAudioRoutePreference.BLUETOOTH -> LiveChatAudioRoute.BLUETOOTH
        LiveChatAudioRoutePreference.EARPIECE -> LiveChatAudioRoute.EARPIECE
        LiveChatAudioRoutePreference.AUTO,
        LiveChatAudioRoutePreference.SPEAKER -> LiveChatAudioRoute.SPEAKER
      }
    _audioRouteState.value = _audioRouteState.value.copy(activeRoute = active, preference = preference)
  }

  override fun deactivate() {}
}

/**
 * Android [AudioManager] implementation that configures `MODE_IN_COMMUNICATION` and speakerphone /
 * headset routing so Android's audio HAL feeds TTS output as the reference signal into hardware
 * [AcousticEchoCanceler].
 */
class AndroidLiveChatAudioSessionController
@Inject
constructor(@ApplicationContext private val context: Context) : LiveChatAudioSessionController {

  private val audioManager: AudioManager? =
    context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

  private val lock = Any()
  private var isActive = false
  private var previousMode: Int = AudioManager.MODE_NORMAL
  private var focusRequest: AudioFocusRequest? = null
  private var routePreference: LiveChatAudioRoutePreference = LiveChatAudioRoutePreference.AUTO
  private val _audioRouteState = MutableStateFlow(LiveChatAudioRouteState())
  override val audioRouteState: StateFlow<LiveChatAudioRouteState> = _audioRouteState.asStateFlow()

  private var audioDeviceCallback: AudioDeviceCallback? = null
  private var commDeviceChangedListener: Any? = null

  override val isHardwareAecSupported: Boolean
    get() = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)

  init {
    audioManager?.let { publishRouteStateLocked(it) }
  }

  override fun activate() {
    val manager = audioManager ?: return
    synchronized(lock) {
      if (!isActive) {
        previousMode = runCatching { manager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        isActive = true
        registerDeviceCallbacksLocked(manager)
      }
      requestAudioFocus(manager)
      runCatching {
          if (manager.mode != AudioManager.MODE_IN_COMMUNICATION) {
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
          }
        }
        .onFailure { Log.w(TAG, "Failed to enter MODE_IN_COMMUNICATION", it) }
      routeCommunicationDevice(manager)
      publishRouteStateLocked(manager)
      LiveChatEchoCancellationBridge.registerRouteProbe { readSpeakerAndVolumeState(manager) }
    }
  }

  override fun updateAudioRoute() {
    val manager = audioManager ?: return
    synchronized(lock) {
      if (!isActive) {
        publishRouteStateLocked(manager)
        return
      }
      runCatching {
          if (manager.mode != AudioManager.MODE_IN_COMMUNICATION) {
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
          }
        }
        .onFailure { Log.w(TAG, "Failed to maintain MODE_IN_COMMUNICATION", it) }
      routeCommunicationDevice(manager)
      publishRouteStateLocked(manager)
      val (isSpeaker, volumeRatio) = readSpeakerAndVolumeState(manager)
      LiveChatEchoCancellationBridge.updateAudioRouteState(isSpeaker, volumeRatio)
    }
  }

  override fun setAudioRoutePreference(preference: LiveChatAudioRoutePreference) {
    val manager = audioManager
    synchronized(lock) {
      routePreference = preference
      if (manager != null) {
        if (isActive) {
          routeCommunicationDevice(manager)
          val (isSpeaker, volumeRatio) = readSpeakerAndVolumeState(manager)
          LiveChatEchoCancellationBridge.updateAudioRouteState(isSpeaker, volumeRatio)
        }
        publishRouteStateLocked(manager)
      } else {
        _audioRouteState.value = _audioRouteState.value.copy(preference = preference)
      }
    }
  }

  override fun deactivate() {
    val manager = audioManager ?: return
    synchronized(lock) {
      if (!isActive) return
      isActive = false
      unregisterDeviceCallbacksLocked(manager)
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
      publishRouteStateLocked(manager)
    }
  }

  private fun registerDeviceCallbacksLocked(manager: AudioManager) {
    if (audioDeviceCallback == null) {
      val callback =
        object : AudioDeviceCallback() {
          override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            updateAudioRoute()
          }

          override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            updateAudioRoute()
          }
        }
      audioDeviceCallback = callback
      runCatching {
        val handler = runCatching { Handler(Looper.getMainLooper()) }.getOrNull()
        manager.registerAudioDeviceCallback(callback, handler)
      }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && commDeviceChangedListener == null) {
      val listener =
        AudioManager.OnCommunicationDeviceChangedListener {
          synchronized(lock) {
            if (isActive) {
              val (isSpeaker, volumeRatio) = readSpeakerAndVolumeState(manager)
              LiveChatEchoCancellationBridge.updateAudioRouteState(isSpeaker, volumeRatio)
            }
            publishRouteStateLocked(manager)
          }
        }
      commDeviceChangedListener = listener
      runCatching { manager.addOnCommunicationDeviceChangedListener(context.mainExecutor, listener) }
    }
  }

  private fun unregisterDeviceCallbacksLocked(manager: AudioManager) {
    audioDeviceCallback?.let { cb ->
      runCatching { manager.unregisterAudioDeviceCallback(cb) }
    }
    audioDeviceCallback = null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val listener = commDeviceChangedListener as? AudioManager.OnCommunicationDeviceChangedListener
      if (listener != null) {
        runCatching { manager.removeOnCommunicationDeviceChangedListener(listener) }
      }
    }
    commDeviceChangedListener = null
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
        val bluetooth = devices.firstOrNull { it.type in BLUETOOTH_COMMUNICATION_DEVICE_TYPES }
        val wired = devices.firstOrNull { it.type in WIRED_COMMUNICATION_DEVICE_TYPES }
        val earpiece = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
        val speaker = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        val targetDevice =
          when (routePreference) {
            LiveChatAudioRoutePreference.AUTO -> bluetooth ?: wired ?: speaker ?: earpiece
            LiveChatAudioRoutePreference.BLUETOOTH -> bluetooth ?: wired ?: speaker ?: earpiece
            LiveChatAudioRoutePreference.SPEAKER -> speaker ?: wired ?: bluetooth ?: earpiece
            LiveChatAudioRoutePreference.EARPIECE -> earpiece ?: wired ?: speaker ?: bluetooth
          }
        if (targetDevice != null && manager.communicationDevice?.id != targetDevice.id) {
          manager.setCommunicationDevice(targetDevice)
        }
      }
      .onFailure { Log.w(TAG, "Failed to route communication device", it) }
  }

  private fun publishRouteStateLocked(manager: AudioManager) {
    runCatching {
      val commDevices = manager.availableCommunicationDevices
      val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
      val isBtAvailable =
        commDevices.any { it.type in BLUETOOTH_COMMUNICATION_DEVICE_TYPES } ||
          outputs.any { it.type in BLUETOOTH_COMMUNICATION_DEVICE_TYPES }
      val isWiredAvailable =
        commDevices.any { it.type in WIRED_COMMUNICATION_DEVICE_TYPES } ||
          outputs.any { it.type in WIRED_COMMUNICATION_DEVICE_TYPES }
      val isEarpieceAvailable =
        commDevices.any { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE } ||
          outputs.any { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
      val currentDevice = manager.communicationDevice
      val activeRoute =
        when {
          currentDevice != null && currentDevice.type in BLUETOOTH_COMMUNICATION_DEVICE_TYPES ->
            LiveChatAudioRoute.BLUETOOTH
          currentDevice != null && currentDevice.type in WIRED_COMMUNICATION_DEVICE_TYPES ->
            LiveChatAudioRoute.WIRED_HEADSET
          currentDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE ->
            LiveChatAudioRoute.EARPIECE
          currentDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ->
            LiveChatAudioRoute.SPEAKER
          !isActive && routePreference == LiveChatAudioRoutePreference.EARPIECE && isEarpieceAvailable ->
            LiveChatAudioRoute.EARPIECE
          !isActive && routePreference == LiveChatAudioRoutePreference.SPEAKER ->
            LiveChatAudioRoute.SPEAKER
          isBtAvailable -> LiveChatAudioRoute.BLUETOOTH
          isWiredAvailable -> LiveChatAudioRoute.WIRED_HEADSET
          else -> LiveChatAudioRoute.SPEAKER
        }
      _audioRouteState.value =
        LiveChatAudioRouteState(
          activeRoute = activeRoute,
          preference = routePreference,
          activeDeviceName = currentDevice?.productName?.toString()?.takeIf { it.isNotBlank() },
          isBluetoothAvailable = isBtAvailable,
          isWiredHeadsetAvailable = isWiredAvailable,
          isEarpieceAvailable = isEarpieceAvailable,
        )
    }
  }

  private fun readSpeakerAndVolumeState(manager: AudioManager): Pair<Boolean, Float> {
    val currentDeviceType = manager.communicationDevice?.type
    val isSpeaker =
      when {
        currentDeviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> true
        currentDeviceType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> false
        currentDeviceType in HEADSET_COMMUNICATION_DEVICE_TYPES -> false
        else ->
          manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none {
            it.type in HEADSET_COMMUNICATION_DEVICE_TYPES
          }
      }
    val voiceRatio = streamVolumeRatio(manager, AudioManager.STREAM_VOICE_CALL)
    val musicRatio = streamVolumeRatio(manager, AudioManager.STREAM_MUSIC)
    return isSpeaker to maxOf(voiceRatio, musicRatio)
  }

  private fun streamVolumeRatio(manager: AudioManager, streamType: Int): Float =
    runCatching {
        val maxVol = manager.getStreamMaxVolume(streamType)
        if (maxVol <= 0) 0f else (manager.getStreamVolume(streamType).toFloat() / maxVol).coerceIn(0f, 1f)
      }
      .getOrDefault(0.75f)

  private companion object {
    val BLUETOOTH_COMMUNICATION_DEVICE_TYPES =
      setOf(
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_HEARING_AID,
      )
    val WIRED_COMMUNICATION_DEVICE_TYPES =
      setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET,
      )
    val HEADSET_COMMUNICATION_DEVICE_TYPES =
      BLUETOOTH_COMMUNICATION_DEVICE_TYPES + WIRED_COMMUNICATION_DEVICE_TYPES
  }
}
