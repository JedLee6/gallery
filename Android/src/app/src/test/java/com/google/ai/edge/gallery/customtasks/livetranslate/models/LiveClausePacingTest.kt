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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveClausePacingTest {

  @Test
  fun extractCompletedSentences_splitsSubstantialCommaClauseWhenSpeechContinues() {
    val shortLeading = "Well, I think so maybe"
    assertEquals(
      emptyList<String>(),
      LiveTranslateSentenceStreamer.extractCompletedSentences(
        remainingConfirmedText = "",
        remainingFullText = shortLeading,
      ),
    )

    val longClauseWithContinuation =
      "When we arrived at the train station this morning, the platform was already crowded with commuters"
    val extracted =
      LiveTranslateSentenceStreamer.extractCompletedSentences(
        remainingConfirmedText = "",
        remainingFullText = longClauseWithContinuation,
      )
    assertEquals(listOf("When we arrived at the train station this morning,"), extracted)
  }

  @Test
  fun extractCompletedSentences_splitsCjkCommaClauseImmediately() {
    val cjkWithComma = "我们今天早上到达火车站的时候，站台上已经挤满了准备出发的乘客"
    val extracted =
      LiveTranslateSentenceStreamer.extractCompletedSentences(
        remainingConfirmedText = "",
        remainingFullText = cjkWithComma,
      )
    assertEquals(listOf("我们今天早上到达火车站的时候，"), extracted)
  }

  @Test
  fun extractCompletedSentences_splitsNonstopSpeechAtConjunctionSoftCeiling() {
    val nonstopLatin =
      "I wanted to call the project manager before noon because the design team needed final numbers for Friday"
    val extracted =
      LiveTranslateSentenceStreamer.extractCompletedSentences(
        remainingConfirmedText = "",
        remainingFullText = nonstopLatin,
      )
    assertEquals(1, extracted.size)
    assertEquals("I wanted to call the project manager before noon", extracted.first())
  }

  @Test
  fun extractCompletedSentences_splitsUnspacedCjkAtSoftCeiling() {
    val nonstopCjk = "我们今天下午需要和客户一起确认一下下个季度的产品发布时间表和预算安排"
    val extracted =
      LiveTranslateSentenceStreamer.extractCompletedSentences(
        remainingConfirmedText = "",
        remainingFullText = nonstopCjk,
      )
    assertEquals(1, extracted.size)
    assertTrue(extracted.first().length in 10..LiveTranslateSentenceStreamer.MAX_CJK_CLAUSE_CHARS)
    assertTrue(nonstopCjk.startsWith(extracted.first()))
  }

  @Test
  fun stripDispatchedPrefix_handlesUnspacedCjkAndPunctuationDrift() {
    val clause1 = "我们今天早上到达火车站的时候，"
    val cumulativeCjk = "我们今天早上到达火车站的时候。站台上已经挤满了乘客"
    val strippedCjk =
      LiveTranslateSentenceStreamer.stripDispatchedPrefix(
        fullText = cumulativeCjk,
        confirmedText = clause1,
        interimText = "站台上已经挤满了乘客",
        dispatchedPrefixText = clause1,
        dispatchedWordCount = 1,
      )
    assertEquals("站台上已经挤满了乘客", strippedCjk.remainingFullText)
    assertEquals("", strippedCjk.remainingConfirmedText)
    assertEquals("站台上已经挤满了乘客", strippedCjk.remainingInterimText)

    val latinClause1 = "When we arrived at the station,"
    val latinCumulative = "When we arrived at the station and waited for the train"
    val strippedLatin =
      LiveTranslateSentenceStreamer.stripDispatchedPrefix(
        fullText = latinCumulative,
        confirmedText = "",
        interimText = latinCumulative,
        dispatchedPrefixText = latinClause1,
        dispatchedWordCount = 6,
      )
    assertEquals("and waited for the train", strippedLatin.remainingFullText)
  }

  @Test
  fun extractForcedClause_handlesPauseAnd2sTimeoutSeparately() {
    assertEquals(
      emptyList<String>(),
      LiveTranslateSentenceStreamer.extractForcedClause(
        remainingConfirmedText = "",
        remainingFullText = "Okay wait",
        trigger = LiveClauseCommitTrigger.PAUSE,
      ),
    )

    val pauseClause = "Let us check the schedule together right now"
    assertEquals(
      listOf(pauseClause),
      LiveTranslateSentenceStreamer.extractForcedClause(
        remainingConfirmedText = "",
        remainingFullText = pauseClause,
        trigger = LiveClauseCommitTrigger.PAUSE,
      ),
    )

    // TIMEOUT_2S holds back the active trailing word during uninterrupted speech.
    val timeoutClause = "Let us check the schedule together right"
    val extractedTimeout =
      LiveTranslateSentenceStreamer.extractForcedClause(
        remainingConfirmedText = "",
        remainingFullText = timeoutClause,
        trigger = LiveClauseCommitTrigger.TIMEOUT_2S,
      )
    assertEquals(listOf("Let us check the schedule together"), extractedTimeout)
  }

  @Test
  fun clausePacingTracker_triggers450msPause_250msMicroPause_and2sContinuousTimeout() {
    val tracker =
      LiveClausePacingTracker(
        pauseClauseDelayMs = 450L,
        longClauseMicroPauseMs = 250L,
        forceClauseTimeoutMs = 2_000L,
      )
    val shortDraft = "When we meet at the office tomorrow"
    tracker.onPendingTranscriptChanged(shortDraft, nowMs = 1_000L)

    // Before 450 ms pause and before 2.0 s timeout: nothing forced yet.
    assertNull(
      tracker.evaluateForcedCommit(
        remainingConfirmedText = "",
        remainingFullText = shortDraft,
        quietDurationMs = 300L,
        lastSpeechActivityMs = 1_000L,
        isFinalizingAsr = false,
        nowMs = 1_300L,
      )
    )

    // At 450 ms brief pause: forces PAUSE clause split.
    val pauseCommit =
      tracker.evaluateForcedCommit(
        remainingConfirmedText = "",
        remainingFullText = shortDraft,
        quietDurationMs = 450L,
        lastSpeechActivityMs = 1_000L,
        isFinalizingAsr = false,
        nowMs = 1_450L,
      )
    assertNotNull(pauseCommit)
    assertEquals(LiveClauseCommitTrigger.PAUSE, pauseCommit!!.first)
    assertEquals(listOf(shortDraft), pauseCommit.second)

    // Repeated poll at the same speech activity timestamp must not double-fire PAUSE.
    assertNull(
      tracker.evaluateForcedCommit(
        remainingConfirmedText = "",
        remainingFullText = shortDraft,
        quietDurationMs = 500L,
        lastSpeechActivityMs = 1_000L,
        isFinalizingAsr = false,
        nowMs = 1_500L,
      )
    )

    // Long pending clause (>= 48 chars) uses 250 ms micro-pause threshold.
    tracker.reset()
    val longDraft = "The quarterly presentation includes updated engineering benchmarks"
    tracker.onPendingTranscriptChanged(longDraft, nowMs = 5_000L)
    val microPause =
      tracker.evaluateForcedCommit(
        remainingConfirmedText = "",
        remainingFullText = longDraft,
        quietDurationMs = 250L,
        lastSpeechActivityMs = 5_000L,
        isFinalizingAsr = false,
        nowMs = 5_250L,
      )
    assertNotNull(microPause)
    assertEquals(LiveClauseCommitTrigger.PAUSE, microPause!!.first)

    // Continuous uninterrupted speech (quietDurationMs = 40 ms) forces TIMEOUT_2S at 2.0 s.
    tracker.reset()
    val continuousDraft = "This sentence has kept flowing nonstop for two seconds straight now"
    tracker.onPendingTranscriptChanged(continuousDraft, nowMs = 10_000L)
    assertNull(
      tracker.evaluateForcedCommit(
        remainingConfirmedText = "",
        remainingFullText = continuousDraft,
        quietDurationMs = 40L,
        lastSpeechActivityMs = 11_900L,
        isFinalizingAsr = false,
        nowMs = 11_940L,
      )
    )
    val timeoutCommit =
      tracker.evaluateForcedCommit(
        remainingConfirmedText = "",
        remainingFullText = continuousDraft,
        quietDurationMs = 40L,
        lastSpeechActivityMs = 11_960L,
        isFinalizingAsr = false,
        nowMs = 12_000L,
      )
    assertNotNull(timeoutCommit)
    assertEquals(LiveClauseCommitTrigger.TIMEOUT_2S, timeoutCommit!!.first)
    assertEquals(
      listOf("This sentence has kept flowing nonstop for two seconds straight"),
      timeoutCommit.second,
    )

    // Committing clauses restarts the 2.0 s timer for any remaining tail.
    tracker.onImmediateClausesCommitted(remainingAfterCommit = "now", nowMs = 12_000L)
    assertEquals(2_000L, tracker.nextWakeDelayMs(nowMs = 12_000L))
  }

  @Test
  fun joinClauses_preservesLatinSpacesAndAvoidsCjkSpaces() {
    assertEquals(
      "When we arrived, the platform was crowded.",
      LiveTranslateSentenceStreamer.joinClauses(
        listOf("When we arrived,", "the platform was crowded.")
      ),
    )
    assertEquals(
      "我们今天早上到达火车站的时候，站台上已经挤满了乘客。",
      LiveTranslateSentenceStreamer.joinClauses(
        listOf("我们今天早上到达火车站的时候，", "站台上已经挤满了乘客。")
      ),
    )
  }
}
