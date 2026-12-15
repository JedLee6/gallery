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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EchoCancelledAudioCaptureTest {

  @Test
  fun normalizePcm16Bytes_emptyBuffer_returnsZero() {
    assertEquals(0f, normalizePcm16Bytes(ByteArray(0), 0), 0.0001f)
    assertEquals(0f, normalizePcm16Bytes(ByteArray(1), 1), 0.0001f)
  }

  @Test
  fun normalizePcm16Bytes_fullScaleSignal_clampedToOne() {
    // 16-bit signed little-endian PCM: -32768 (0x00, 0x80) and +32767 (0xFF, 0x7F).
    val fullScale = byteArrayOf(0x00, 0x80.toByte(), 0xFF.toByte(), 0x7F)
    val level = normalizePcm16Bytes(fullScale, fullScale.size)
    assertEquals(1f, level, 0.01f)
  }

  @Test
  fun normalizePcm16Bytes_quietSignal_scalesMonotonicallyAndCapsAtOne() {
    // Low amplitude sample (256) vs moderate sample (2048) vs full-scale sample (32767) in 16-bit LE PCM.
    val veryQuietSignal = byteArrayOf(0x00, 0x01, 0x00, 0x01)
    val moderateSignal = byteArrayOf(0x00, 0x08, 0x00, 0x08)
    val fullScaleSignal = byteArrayOf(0xFF.toByte(), 0x7F, 0xFF.toByte(), 0x7F)
    val veryQuietLevel = normalizePcm16Bytes(veryQuietSignal, veryQuietSignal.size)
    val moderateLevel = normalizePcm16Bytes(moderateSignal, moderateSignal.size)
    val fullScaleLevel = normalizePcm16Bytes(fullScaleSignal, fullScaleSignal.size)
    assertTrue(veryQuietLevel >= 0f)
    assertTrue(moderateLevel > veryQuietLevel)
    assertTrue(moderateLevel <= fullScaleLevel)
    assertTrue(fullScaleLevel <= 1f)
  }

  @Test
  fun voiceCommunicationAudioEffects_afterReleaseOrIllegalState_returnsFalseSafely() {
    var shouldThrow = false
    val effects =
      VoiceCommunicationAudioEffects(
        acousticEchoCanceler = null,
        noiseSuppressor = null,
        readAecEnabled = {
          if (shouldThrow) throw IllegalStateException("getEnabled() called on uninitialized AudioEffect")
          true
        },
      )

    assertTrue(effects.isHardwareAecEnabled)

    // Uninitialized / broken AudioEffect state must not propagate IllegalStateException.
    shouldThrow = true
    assertFalse(effects.isHardwareAecEnabled)

    // Releasing must short-circuit isHardwareAecEnabled to false even if native getter would succeed.
    shouldThrow = false
    effects.release()
    assertFalse(effects.isHardwareAecEnabled)
  }
}
