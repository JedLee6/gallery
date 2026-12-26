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

package com.google.ai.edge.gallery.customtasks.livetranslate.viewmodels

import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateSpeakerSide
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateTurn
import com.google.ai.edge.gallery.customtasks.livetranslate.services.splitConfirmedAndInterim
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.proto.chatSessionProto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTranslateSessionHistoryTest {

  @Test
  fun historySerialization_preservesTranslatedAndTranscriptionOnlyTurnsAndFirstUtteranceTitle() {
    val firstUtterance = "Hello, can you recognize long sentences as I speak?"
    val turns =
      listOf(
        LiveTranslateTurn(
          id = "turn-1",
          sourceLanguage = Language.LANGUAGE_ENGLISH,
          targetLanguage = Language.LANGUAGE_GERMAN,
          speakerSide = LiveTranslateSpeakerSide.YOUR_LANGUAGE,
          sourceText = firstUtterance,
          translatedText = "Hallo, können Sie lange Sätze erkennen, während ich spreche?",
          isTranscriptionOnly = false,
          userAudioFilePath = "/cache/livetranslate_media/session-1/audio_user_turn-1_16000.pcm",
          userAudioSampleRateHz = 16_000,
          translatedAudioFilePath = "/cache/livetranslate_media/session-1/audio_ai_turn-1_24000.pcm",
          translatedAudioSampleRateHz = 24_000,
        ),
        LiveTranslateTurn(
          id = "turn-2",
          sourceLanguage = Language.LANGUAGE_GERMAN,
          targetLanguage = Language.LANGUAGE_ENGLISH,
          speakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE,
          sourceText = "Ja, das funktioniert jetzt ohne Übersetzung im Transkribiermodus.",
          translatedText = "",
          isTranscriptionOnly = true,
        ),
      )

    val protos = turns.toChatMessageProtos()
    val startMs = 1_798_314_843_000L
    val sessionProto = chatSessionProto {
      sessionId = "session-1"
      title = firstUtterance
      timestampMs = startMs
      taskId = BuiltInTaskId.LLM_LIVE_TRANSLATE
      messages.addAll(protos)
    }

    val history = sessionProto.toHistorySession(isActive = true)
    assertEquals("session-1", history.sessionId)
    assertEquals(firstUtterance, history.title)
    assertEquals(startMs, history.startTimestampMs)
    assertTrue(history.isActiveSession)
    assertEquals(2, history.entries.size)

    assertEquals(firstUtterance, history.entries[0].sourceText)
    assertEquals(
      "Hallo, können Sie lange Sätze erkennen, während ich spreche?",
      history.entries[0].translatedText,
    )
    assertEquals(Language.LANGUAGE_ENGLISH, history.entries[0].sourceLanguage)
    assertEquals(Language.LANGUAGE_GERMAN, history.entries[0].targetLanguage)
    assertFalse(history.entries[0].isTranscriptionOnly)
    assertEquals(
      "/cache/livetranslate_media/session-1/audio_user_turn-1_16000.pcm",
      history.entries[0].userAudioFilePath,
    )
    assertEquals(16_000, history.entries[0].userAudioSampleRateHz)
    assertEquals(
      "/cache/livetranslate_media/session-1/audio_ai_turn-1_24000.pcm",
      history.entries[0].translatedAudioFilePath,
    )
    assertEquals(24_000, history.entries[0].translatedAudioSampleRateHz)

    assertEquals(
      "Ja, das funktioniert jetzt ohne Übersetzung im Transkribiermodus.",
      history.entries[1].sourceText,
    )
    assertEquals("", history.entries[1].translatedText)
    assertTrue(history.entries[1].isTranscriptionOnly)
  }

  @Test
  fun historySerialization_fallsBackToFirstTranscribedEntryTitleWhenProtoTitleEmpty() {
    val turns =
      listOf(
        LiveTranslateTurn(
          id = "turn-a",
          sourceLanguage = Language.LANGUAGE_ENGLISH,
          targetLanguage = Language.LANGUAGE_GERMAN,
          speakerSide = LiveTranslateSpeakerSide.THEIR_LANGUAGE,
          sourceText = "First spoken sentence",
          translatedText = "",
          isTranscriptionOnly = true,
        ),
      )

    val sessionProto = chatSessionProto {
      sessionId = "session-2"
      timestampMs = 1_798_314_800_000L
      taskId = BuiltInTaskId.LLM_LIVE_TRANSLATE
      messages.addAll(turns.toChatMessageProtos())
    }

    val history = sessionProto.toHistorySession(isActive = false)
    assertEquals("First spoken sentence", history.title)
    assertFalse(history.isActiveSession)
  }

  @Test
  fun splitConfirmedAndInterim_separatesFinishedWhiteTextFromGreyInterimSpeech() {
    val (confirmed, interim) =
      splitConfirmedAndInterim(
        cleanUserText = "that, or I cannot do that? Let's hope it that it could be very long.",
        rawConfirmedText = "that, or I cannot do that?",
        rawInterimText = "Let's hope it that it could be very long.",
        ignoredPrefix = "",
      )
    assertEquals("that, or I cannot do that?", confirmed)
    assertEquals("Let's hope it that it could be very long.", interim)

    val (fallbackConfirmed, fallbackInterim) =
      splitConfirmedAndInterim(
        cleanUserText = "Still recognizing without snapshot",
        rawConfirmedText = "",
        rawInterimText = "",
        ignoredPrefix = "",
      )
    assertEquals("", fallbackConfirmed)
    assertEquals("Still recognizing without snapshot", fallbackInterim)
  }
}
