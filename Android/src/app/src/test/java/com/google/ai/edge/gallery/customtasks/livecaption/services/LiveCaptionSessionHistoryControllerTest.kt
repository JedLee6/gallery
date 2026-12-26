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

package com.google.ai.edge.gallery.customtasks.livecaption.services

import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionEntry
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistoryFormatter
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.proto.chatSessionProto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class LiveCaptionSessionHistoryControllerTest {

  @Test
  fun protoRoundTrip_preservesTranscribedTranslatedAudioAndStartTimestamp() {
    val firstSource =
      "Today we are demonstrating continuous offline sentence-by-sentence translation in Audio Live Caption across longer video playback."
    val entries =
      listOf(
        LiveCaptionEntry(
          id = "cap-1",
          sourceText = firstSource,
          translatedText = "Heute demonstrieren wir die kontinuierliche Satz-für-Satz-Übersetzung.",
          timestampMs = 1766769342000L,
          audioFilePath = "/cache/livecaption_media/s1/audio_cap-1_16000.pcm",
          audioSampleRateHz = 16000,
        ),
        LiveCaptionEntry(
          id = "cap-2",
          sourceText = "Even without punctuation it flushes cleanly after the pause countdown.",
          translatedText = "",
          timestampMs = 1766769350000L,
          audioFilePath = "/cache/livecaption_media/s1/audio_cap-2_16000.pcm",
          audioSampleRateHz = 16000,
        ),
      )

    val messages =
      toChatMessageProtos(
        entries = entries,
        targetLanguage = Language.LANGUAGE_GERMAN,
        translationEnabled = true,
      )
    val proto = chatSessionProto {
      sessionId = "s1"
      title = LiveCaptionHistoryFormatter.buildSessionTitle(firstSource)
      timestampMs = 1766769340000L
      taskId = BuiltInTaskId.LLM_LIVE_CAPTION
      this.messages.addAll(messages)
    }

    val restored =
      proto.toLiveCaptionHistorySession(isActive = true, untitledFallback = "Untitled captions")

    assertEquals("s1", restored.sessionId)
    assertEquals(firstSource, restored.title)
    assertEquals(1766769340000L, restored.startTimestampMs)
    assertEquals(2, restored.entryCount)
    assertEquals(Language.LANGUAGE_GERMAN, restored.targetLanguage)
    assertTrue(restored.translationEnabled)
    assertTrue(restored.isActiveSession)

    val e1 = restored.entries[0]
    assertEquals("cap-1", e1.id)
    assertEquals(firstSource, e1.sourceText)
    assertEquals("Heute demonstrieren wir die kontinuierliche Satz-für-Satz-Übersetzung.", e1.translatedText)
    assertEquals("/cache/livecaption_media/s1/audio_cap-1_16000.pcm", e1.audioFilePath)
    assertEquals(16000, e1.audioSampleRateHz)
    assertFalse(e1.isTranslating)

    val e2 = restored.entries[1]
    assertEquals("cap-2", e2.id)
    assertEquals("Even without punctuation it flushes cleanly after the pause countdown.", e2.sourceText)
    assertEquals("", e2.translatedText)
    assertEquals("/cache/livecaption_media/s1/audio_cap-2_16000.pcm", e2.audioFilePath)
    assertEquals(16000, e2.audioSampleRateHz)
  }
}
