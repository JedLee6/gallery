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

package com.google.ai.edge.gallery.customtasks.audiotranscribe.services

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FileAsrTranscriberTest {

  @Test
  fun wrapWithSilenceEnvelopePadsLeadingAndTrailingZerosPreservingPayload() {
    val payload = byteArrayOf(12, 34, 56, 78, -90, 127)
    val wrapped = FileAsrTranscriber.wrapWithSilenceEnvelope(payload)

    assertEquals(9_600 + payload.size + 19_200, wrapped.size)
    for (i in 0 until 9_600) {
      assertEquals("Leading silence byte $i must be zero", 0.toByte(), wrapped[i])
    }
    assertArrayEquals(payload, wrapped.copyOfRange(9_600, 9_600 + payload.size))
    for (i in (9_600 + payload.size) until wrapped.size) {
      assertEquals("Trailing silence byte $i must be zero", 0.toByte(), wrapped[i])
    }
  }

  @Test
  fun wrapWithSilenceEnvelopeReturnsEmptyForEmptyInput() {
    val empty = ByteArray(0)
    assertEquals(0, FileAsrTranscriber.wrapWithSilenceEnvelope(empty).size)
  }
}
