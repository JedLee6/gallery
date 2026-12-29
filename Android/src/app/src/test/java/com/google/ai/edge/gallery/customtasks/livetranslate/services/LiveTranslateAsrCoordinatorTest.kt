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

package com.google.ai.edge.gallery.customtasks.livetranslate.services

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveTranslateAsrCoordinatorTest {

  @Test
  fun resolveFinalizedPendingTranscript_prefersFinalizedSnapshotOverStaleInterim() {
    val result =
      resolveFinalizedPendingTranscript(
        confirmedBase = "",
        latestRaw = "Ich...",
        snapshotFinalText = "Ich bin Softwareentwickler mit sechs Jahren Erfahrung.",
        snapshotInterimText = "",
        ignoredEchoPrefix = "",
        fallbackLiveTranscript = "Ich...",
      )
    assertEquals("Ich bin Softwareentwickler mit sechs Jahren Erfahrung.", result)
  }

  @Test
  fun resolveFinalizedPendingTranscript_mergesConfirmedBaseAndSnapshotTail() {
    val result =
      resolveFinalizedPendingTranscript(
        confirmedBase = "Guten Tag.",
        latestRaw = "Guten Tag. Ich...",
        snapshotFinalText = "Ich bin Softwareentwickler",
        snapshotInterimText = "mit sechs Jahren Erfahrung.",
        ignoredEchoPrefix = "",
        fallbackLiveTranscript = "Guten Tag. Ich...",
      )
    assertEquals("Guten Tag. Ich bin Softwareentwickler mit sechs Jahren Erfahrung.", result)
  }

  @Test
  fun resolveFinalizedPendingTranscript_stripsIgnoredEchoPrefixFromSnapshot() {
    val result =
      resolveFinalizedPendingTranscript(
        confirmedBase = "",
        latestRaw = "Die Geheimnisse?",
        snapshotFinalText = "Die Geheimnisse? Ich bin Softwareentwickler.",
        snapshotInterimText = "",
        ignoredEchoPrefix = "Die Geheimnisse?",
        fallbackLiveTranscript = "",
      )
    assertEquals("Ich bin Softwareentwickler.", result)
  }

  @Test
  fun resolveFinalizedPendingTranscript_fallsBackToCachedRawAndFallbackLiveWhenSnapshotBlank() {
    assertEquals(
      "Hallo Welt",
      resolveFinalizedPendingTranscript(
        confirmedBase = "",
        latestRaw = "Hallo Welt",
        snapshotFinalText = "",
        snapshotInterimText = "   ",
        ignoredEchoPrefix = "",
        fallbackLiveTranscript = "fallback",
      ),
    )
    assertEquals(
      "fallback text",
      resolveFinalizedPendingTranscript(
        confirmedBase = "",
        latestRaw = "",
        snapshotFinalText = "",
        snapshotInterimText = "",
        ignoredEchoPrefix = "",
        fallbackLiveTranscript = "  fallback text  ",
      ),
    )
  }
}
