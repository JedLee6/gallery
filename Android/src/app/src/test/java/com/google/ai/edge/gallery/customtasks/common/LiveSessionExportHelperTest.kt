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

package com.google.ai.edge.gallery.customtasks.common

import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtExportMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptExportFormat
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionEntry
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistorySession
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionUiState
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistoryEntry
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistorySession
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateMode
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSpeakerSide
import com.google.ai.edge.gallery.proto.Language
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSessionExportHelperTest {

  private fun sampleTranslateSession(): LiveTranslateHistorySession =
    LiveTranslateHistorySession(
      sessionId = "tx-session-1",
      title = "Train Station Directions",
      startTimestampMs = 1_700_000_000_000L,
      entries =
        listOf(
          LiveTranslateHistoryEntry(
            id = "t1",
            sourceLanguage = Language.LANGUAGE_GERMAN,
            targetLanguage = Language.LANGUAGE_ENGLISH,
            speakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE,
            sourceText = "Wo ist der Bahnhof?",
            translatedText = "Where is the train station?",
          ),
          LiveTranslateHistoryEntry(
            id = "t2",
            sourceLanguage = Language.LANGUAGE_ENGLISH,
            targetLanguage = Language.LANGUAGE_GERMAN,
            speakerSide = LiveTranslateSpeakerSide.YOUR_LANGUAGE,
            sourceText = "Turn left at the corner.",
            translatedText = "Biegen Sie an der Ecke links ab.",
          ),
        ),
    )

  private fun sampleCaptionSession(): LiveCaptionHistorySession =
    LiveCaptionHistorySession(
      sessionId = "cap-session-1",
      title = "Podcast Keynote",
      startTimestampMs = 1_700_000_000_000L,
      targetLanguage = Language.LANGUAGE_GERMAN,
      translationEnabled = true,
      entries =
        listOf(
          LiveCaptionEntry(
            id = "c1",
            sourceText = "Welcome back to our engineering keynote.",
            translatedText = "Willkommen zurück zu unserer Entwickler-Keynote.",
            timestampMs = 1_700_000_001_000L,
          ),
          LiveCaptionEntry(
            id = "c2",
            sourceText = "Today we demonstrate low-latency translation.",
            translatedText = "Heute demonstrieren wir Übersetzung mit geringer Latenz.",
            timestampMs = 1_700_000_005_000L,
          ),
        ),
    )

  @Test
  fun filterLiveTranslateSessionsAndEntries_matchesTitleSourceAndTranslationCaseInsensitively() {
    val sessions = listOf(sampleTranslateSession())

    assertEquals(1, LiveSessionExportHelper.filterLiveTranslateSessions(sessions, "").size)
    assertEquals(1, LiveSessionExportHelper.filterLiveTranslateSessions(sessions, "BAHNHOF").size)
    assertEquals(1, LiveSessionExportHelper.filterLiveTranslateSessions(sessions, "ecke links").size)
    assertEquals(1, LiveSessionExportHelper.filterLiveTranslateSessions(sessions, "directions").size)
    assertTrue(LiveSessionExportHelper.filterLiveTranslateSessions(sessions, "airport").isEmpty())

    val filteredEntries =
      LiveSessionExportHelper.filterLiveTranslateEntries(sessions.first().entries, "station")
    assertEquals(listOf("t1"), filteredEntries.map { it.id })
  }

  @Test
  fun filterLiveCaptionSessionsAndEntries_matchesTitleSourceAndTranslation() {
    val sessions = listOf(sampleCaptionSession())

    assertEquals(1, LiveSessionExportHelper.filterLiveCaptionSessions(sessions, "keynote").size)
    assertEquals(1, LiveSessionExportHelper.filterLiveCaptionSessions(sessions, "geringer latenz").size)
    assertTrue(LiveSessionExportHelper.filterLiveCaptionSessions(sessions, "unrelated").isEmpty())

    val filteredEntries =
      LiveSessionExportHelper.filterLiveCaptionEntries(sessions.first().entries, "latenz")
    assertEquals(listOf("c2"), filteredEntries.map { it.id })
  }

  @Test
  fun exportFormatting_supportsTxtSrtCsvAndJsonForTranslateAndCaptionSessions() {
    val txSegments = LiveSessionExportHelper.toTranscriptSegments(sampleTranslateSession())
    assertEquals(2, txSegments.size)
    assertTrue(txSegments[0].startMs == 0L && txSegments[0].endMs > txSegments[0].startMs)
    assertTrue(txSegments[1].startMs >= txSegments[0].endMs)

    val capSegments = LiveSessionExportHelper.toTranscriptSegments(sampleCaptionSession())
    assertEquals(2, capSegments.size)
    assertEquals(1_000L, capSegments[0].startMs)
    assertEquals(5_000L, capSegments[1].startMs)

    val txt =
      LiveSessionExportHelper.formatSessionExport(
        segments = txSegments,
        mode = SrtExportMode.BILINGUAL,
        format = TranscriptExportFormat.TXT,
        baseName = "train",
      )
    assertTrue(txt.contains("Wo ist der Bahnhof?"))
    assertTrue(txt.contains("Where is the train station?"))

    val srt =
      LiveSessionExportHelper.formatSessionExport(
        segments = capSegments,
        mode = SrtExportMode.TRANSLATED_ONLY,
        format = TranscriptExportFormat.SRT,
        baseName = "podcast",
      )
    assertTrue(srt.contains("1\n"))
    assertTrue(srt.contains("-->"))
    assertTrue(srt.contains("Willkommen zurück"))
    assertFalse(srt.contains("Welcome back to our engineering keynote."))

    val csv =
      LiveSessionExportHelper.formatSessionExport(
        segments = txSegments,
        mode = SrtExportMode.ORIGINAL_ONLY,
        format = TranscriptExportFormat.CSV,
        baseName = "train",
      )
    assertTrue(csv.contains("Wo ist der Bahnhof?"))

    val json =
      LiveSessionExportHelper.formatSessionExport(
        segments = txSegments,
        mode = SrtExportMode.BILINGUAL,
        format = TranscriptExportFormat.JSON,
        baseName = "train",
      )
    assertTrue(json.trimStart().startsWith("{") || json.trimStart().startsWith("["))
    assertTrue(json.contains("Biegen Sie an der Ecke links ab."))
  }

  @Test
  fun suggestedFileName_sanitizesTitleAndAppliesExtension() {
    val file =
      LiveSessionExportHelper.suggestedFileName(
        baseTitle = "Hello: World / Test?!",
        format = TranscriptExportFormat.JSON,
      )
    assertEquals("Hello_World_Test.json", file)

    val fallback =
      LiveSessionExportHelper.suggestedFileName(
        baseTitle = "   ",
        format = TranscriptExportFormat.SRT,
      )
    assertEquals("transcript.srt", fallback)
  }

  @Test
  fun faceToFaceModeAndOverlayDefaults_matchExpectedContract() {
    assertTrue(LiveTranslateMode.FACE_TO_FACE.speaksOutLoud)
    assertTrue(LiveTranslateMode.FACE_TO_FACE.isTwoWay)

    val captionUi = LiveCaptionUiState()
    assertFalse(captionUi.isOverlayTouchLocked)
    assertFalse(captionUi.isOverlayCompactMode)
    assertTrue(captionUi.isOverlayAutoFadeEnabled)
  }
}
