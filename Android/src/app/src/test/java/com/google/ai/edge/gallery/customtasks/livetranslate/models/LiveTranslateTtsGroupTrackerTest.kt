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

import com.google.ai.edge.gallery.proto.Language
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTranslateTtsGroupTrackerTest {

  @Test
  fun threeSentencesBeforePause_speaksAllCompletedAndWaitsForUpcomingTranslations() {
    val tracker = LiveTranslateTtsGroupTracker()
    val group1 = 1L

    // Sentences 1 & 2 recognized continuously before 1.25s pause triggers.
    tracker.registerTurn(groupId = group1, turnId = "t1", targetLanguage = Language.LANGUAGE_ENGLISH)
    tracker.registerTurn(groupId = group1, turnId = "t2", targetLanguage = Language.LANGUAGE_ENGLISH)

    // Sentence 1 finishes translating before 1.25s triggers -> must NOT close or skip yet.
    val preArmComplete1 =
      tracker.onTurnCompleted(
        groupId = group1,
        turnId = "t1",
        finalTranslatedText = "First translated sentence.",
        targetLanguage = Language.LANGUAGE_ENGLISH,
        isEndOfUtterance = false,
      )
    assertTrue(preArmComplete1.chunksToSpeak.isEmpty())
    assertFalse(preArmComplete1.shouldCloseStream)

    // Sentence 2 produces partial tokens right before 1.25s -> must NOT advance offset while unarmed.
    val preArmPartial2 =
      tracker.onPartialTranslation(
        groupId = group1,
        turnId = "t2",
        sanitizedText = "Second translated",
        targetLanguage = Language.LANGUAGE_ENGLISH,
      )
    assertTrue(preArmPartial2.isEmpty())

    // 1.25s silence triggers: Sentence 3 is tail item with isEndOfUtterance = true.
    tracker.registerTurn(groupId = group1, turnId = "t3", targetLanguage = Language.LANGUAGE_ENGLISH)
    tracker.markPendingEndOfUtterance(groupId = group1)
    val arm = tracker.armGroup(groupId = group1)

    // Already-translated Sentence 1 starts reading aloud immediately; stream stays open for t2 & t3.
    assertEquals(listOf("t1" to "First translated sentence."), arm.readyChunks.map { it.turnId to it.text })
    assertFalse(arm.shouldCloseStreamImmediately)

    // Sentence 2 completes while TTS is speaking Sentence 1 -> full Sentence 2 enqueues without losing prefix.
    val step2 =
      tracker.onTurnCompleted(
        groupId = group1,
        turnId = "t2",
        finalTranslatedText = "Second translated sentence.",
        targetLanguage = Language.LANGUAGE_ENGLISH,
        isEndOfUtterance = false,
      )
    assertEquals(listOf("t2" to "Second translated sentence."), step2.chunksToSpeak.map { it.turnId to it.text })
    assertFalse(step2.shouldCloseStream)

    // Upcoming Sentence 3 streams & finishes -> enqueues all of Sentence 3 and closes TTS stream.
    val partial3 =
      tracker.onPartialTranslation(
        groupId = group1,
        turnId = "t3",
        sanitizedText = "Third sentence starts here. Trailing clause",
        targetLanguage = Language.LANGUAGE_ENGLISH,
      )
    assertEquals(listOf("t3" to "Third sentence starts here."), partial3.map { it.turnId to it.text })

    val step3 =
      tracker.onTurnCompleted(
        groupId = group1,
        turnId = "t3",
        finalTranslatedText = "Third sentence starts here. Trailing clause ends!",
        targetLanguage = Language.LANGUAGE_ENGLISH,
        isEndOfUtterance = true,
      )
    assertEquals(listOf("t3" to "Trailing clause ends!"), step3.chunksToSpeak.map { it.turnId to it.text })
    assertTrue(step3.shouldCloseStream)
  }

  @Test
  fun allThreeSentencesAlreadyTranslatedBeforeEmptyFlush_speaksAllThreeInOrder() {
    val tracker = LiveTranslateTtsGroupTracker()
    val group1 = 1L

    tracker.registerTurn(group1, "t1", Language.LANGUAGE_GERMAN)
    tracker.registerTurn(group1, "t2", Language.LANGUAGE_GERMAN)
    tracker.registerTurn(group1, "t3", Language.LANGUAGE_GERMAN)

    tracker.onTurnCompleted(group1, "t1", "Eins.", Language.LANGUAGE_GERMAN, isEndOfUtterance = false)
    tracker.onTurnCompleted(group1, "t2", "Zwei.", Language.LANGUAGE_GERMAN, isEndOfUtterance = false)
    tracker.onTurnCompleted(group1, "t3", "Drei.", Language.LANGUAGE_GERMAN, isEndOfUtterance = false)

    // 1.25s silence arrives with empty remaining tail -> flush queued with pendingEndOfUtterance.
    tracker.markPendingEndOfUtterance(group1)
    val arm = tracker.armGroup(group1)

    assertEquals(
      listOf("t1" to "Eins.", "t2" to "Zwei.", "t3" to "Drei."),
      arm.readyChunks.map { it.turnId to it.text },
    )
    assertFalse(arm.shouldCloseStreamImmediately)

    val flushStep = tracker.onFlushCompleted(group1)
    assertTrue(flushStep.chunksToSpeak.isEmpty())
    assertTrue(flushStep.shouldCloseStream)
  }

  @Test
  fun newUtteranceAfterEndOfUtterance_usesDistinctGroupWithoutCrossContamination() {
    val tracker = LiveTranslateTtsGroupTracker()

    tracker.registerTurn(1L, "t1", Language.LANGUAGE_SPANISH)
    tracker.markPendingEndOfUtterance(1L)
    tracker.armGroup(1L)
    val g1Done = tracker.onTurnCompleted(1L, "t1", "Uno.", Language.LANGUAGE_SPANISH, isEndOfUtterance = true)
    assertEquals(listOf("t1" to "Uno."), g1Done.chunksToSpeak.map { it.turnId to it.text })
    assertTrue(g1Done.shouldCloseStream)

    // Second utterance (after 1.25s pause) starts on group 2.
    tracker.registerTurn(2L, "t2", Language.LANGUAGE_SPANISH)
    val g2PreArm = tracker.onTurnCompleted(2L, "t2", "Dos.", Language.LANGUAGE_SPANISH, isEndOfUtterance = false)
    assertTrue(g2PreArm.chunksToSpeak.isEmpty())
    assertFalse(tracker.isGroupArmed(2L))

    tracker.markPendingEndOfUtterance(2L)
    val g2Arm = tracker.armGroup(2L)
    assertEquals(listOf("t2" to "Dos."), g2Arm.readyChunks.map { it.turnId to it.text })
  }
}
