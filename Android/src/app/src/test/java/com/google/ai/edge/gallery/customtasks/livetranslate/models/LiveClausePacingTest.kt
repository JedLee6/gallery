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
import org.junit.Assert.assertFalse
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

  @Test
  fun progressiveClauseBuffer_mergesGraduatingFromHisAndMastersProgramIntoOneEntry() {
    var nextId = 0
    val allocateId = { "entry_${++nextId}" }
    val buffer = LiveProgressiveClauseBuffer()

    // 1. At 2.0 s continuous timeout without punctuation, ASR has:
    //    "He's actually graduating from his" (holdBackActiveWord keeps trailing incomplete word if any)
    val forcedChunk =
      LiveTranslateSentenceStreamer.extractForcedClauses(
        remainingConfirmedText = "",
        remainingFullText = "He's actually graduating from his master",
        trigger = LiveClauseCommitTrigger.TIMEOUT_2S,
      )
    assertEquals(1, forcedChunk.size)
    assertEquals("He's actually graduating from his", forcedChunk[0].text)
    assertEquals(LiveClauseBoundaryKind.OPEN, forcedChunk[0].kind)

    val step1 = buffer.advance(forcedChunk[0], allocateId)
    assertEquals("entry_1", step1.clauseId)
    assertEquals("He's actually graduating from his", step1.fullSourceText)
    assertFalse(step1.isExpandingExisting)
    assertFalse(step1.shouldCloseAfterCommit)

    // 2. Next words arrive and hit the comma: "master's program next week, and both"
    val strippedAfterStep1 =
      LiveTranslateSentenceStreamer.stripDispatchedPrefix(
        fullText = "He's actually graduating from his master's program next week, and both",
        confirmedText = "",
        interimText = "He's actually graduating from his master's program next week, and both",
        dispatchedPrefixText = "He's actually graduating from his",
        dispatchedWordCount = 5,
      )
    assertEquals("master's program next week, and both", strippedAfterStep1.remainingFullText)

    val closedClauses =
      LiveTranslateSentenceStreamer.extractCompletedClauses(
        remainingConfirmedText = strippedAfterStep1.remainingConfirmedText,
        remainingFullText = strippedAfterStep1.remainingFullText,
        priorOpenClauseText = buffer.currentOpenSourceText,
      )
    assertEquals(1, closedClauses.size)
    assertEquals("master's program next week,", closedClauses[0].text)
    assertEquals(LiveClauseBoundaryKind.CLOSED, closedClauses[0].kind)

    val step2 = buffer.advance(closedClauses[0], allocateId)
    assertEquals("entry_1", step2.clauseId)
    assertEquals("He's actually graduating from his master's program next week,", step2.fullSourceText)
    assertTrue(step2.isExpandingExisting)
    assertTrue(step2.shouldCloseAfterCommit)
    assertNull(buffer.currentOpenId)

    // 3. Subsequent clause allocates a brand-new entry ID instead of reusing entry_1.
    val step3 =
      buffer.advance(
        ExtractedLiveClause("and both of us are continuing to grapple", LiveClauseBoundaryKind.OPEN),
        allocateId,
      )
    assertEquals("entry_2", step3.clauseId)
    assertFalse(step3.isExpandingExisting)
  }

  @Test
  fun progressiveClauseBuffer_expandsABCBeforeClosingCleanly() {
    var nextId = 0
    val allocateId = { "turn_${++nextId}" }
    val buffer = LiveProgressiveClauseBuffer()

    val stepA =
      buffer.advance(ExtractedLiveClause("Part A of this clause", LiveClauseBoundaryKind.OPEN), allocateId)
    assertEquals("turn_1", stepA.clauseId)
    assertEquals("Part A of this clause", stepA.fullSourceText)
    assertFalse(stepA.isExpandingExisting)
    assertFalse(stepA.shouldCloseAfterCommit)

    val stepB =
      buffer.advance(
        ExtractedLiveClause("extends with part B", LiveClauseBoundaryKind.OPEN),
        allocateId,
      )
    assertEquals("turn_1", stepB.clauseId)
    assertEquals("Part A of this clause extends with part B", stepB.fullSourceText)
    assertTrue(stepB.isExpandingExisting)
    assertFalse(stepB.shouldCloseAfterCommit)

    val stepC =
      buffer.advance(
        ExtractedLiveClause("and finishes with part C.", LiveClauseBoundaryKind.CLOSED),
        allocateId,
      )
    assertEquals("turn_1", stepC.clauseId)
    assertEquals("Part A of this clause extends with part B and finishes with part C.", stepC.fullSourceText)
    assertTrue(stepC.isExpandingExisting)
    assertTrue(stepC.shouldCloseAfterCommit)
    assertNull(buffer.currentOpenId)
  }

  @Test
  fun progressiveClauseBuffer_closesAtCapAndHandlesUtteranceEndTailCleanly() {
    var nextId = 0
    val allocateId = { "id_${++nextId}" }
    val buffer = LiveProgressiveClauseBuffer()

    // Cap prevents unbounded unpunctuated growth (MAX_OPEN_CLAUSE_LATIN_CHARS = 180).
    val step1 =
      buffer.advance(
        ExtractedLiveClause("a".repeat(100), LiveClauseBoundaryKind.OPEN),
        allocateId,
      )
    assertFalse(step1.shouldCloseAfterCommit)
    val step2 =
      buffer.advance(
        ExtractedLiveClause("b".repeat(85), LiveClauseBoundaryKind.OPEN),
        allocateId,
      )
    assertEquals("id_1", step2.clauseId)
    assertTrue(step2.isExpandingExisting)
    assertTrue(step2.shouldCloseAfterCommit)
    assertNull(buffer.currentOpenId)

    // Utterance end with trailing tail merges onto open clause; empty tail closes existing open ID.
    val stepOpen =
      buffer.advance(
        ExtractedLiveClause("Walking toward the station", LiveClauseBoundaryKind.OPEN),
        allocateId,
      )
    assertEquals("id_2", stepOpen.clauseId)
    val endWithTail = buffer.closeAtUtteranceEnd("right now", allocateId)
    assertNotNull(endWithTail)
    assertEquals("id_2", endWithTail!!.clauseId)
    assertEquals("Walking toward the station right now", endWithTail.fullSourceText)
    assertTrue(endWithTail.isExpandingExisting)
    assertTrue(endWithTail.shouldCloseAfterCommit)

    val stepOpen2 =
      buffer.advance(
        ExtractedLiveClause("See you soon", LiveClauseBoundaryKind.OPEN),
        allocateId,
      )
    assertEquals("id_3", stepOpen2.clauseId)
    val endNoTail = buffer.closeAtUtteranceEnd("", allocateId)
    assertNotNull(endNoTail)
    assertEquals("id_3", endNoTail!!.clauseId)
    assertEquals("See you soon", endNoTail.fullSourceText)
    assertTrue(endNoTail.isExpandingExisting)
    assertTrue(endNoTail.shouldCloseAfterCommit)
  }

  @Test
  fun extractCompletedClauses_andForcedTimeout_respectPriorOpenClauseContext() {
    // Even a short trailing word+comma like "soon," closes an already-open substantial clause.
    val commaClosed =
      LiveTranslateSentenceStreamer.extractCompletedClauses(
        remainingConfirmedText = "",
        remainingFullText = "soon, and everyone will join",
        priorOpenClauseText = "He's actually graduating from his",
      )
    assertEquals(
      listOf(ExtractedLiveClause("soon,", LiveClauseBoundaryKind.CLOSED)),
      commaClosed,
    )

    // An open unpunctuated continuation at 2.0 s timeout still merges onto prior open clause.
    val expandedTimeout =
      LiveTranslateSentenceStreamer.extractForcedClauses(
        remainingConfirmedText = "",
        remainingFullText = "master's program in",
        trigger = LiveClauseCommitTrigger.TIMEOUT_2S,
        priorOpenClauseText = "He's actually graduating from his",
      )
    assertEquals(
      listOf(ExtractedLiveClause("master's program", LiveClauseBoundaryKind.OPEN)),
      expandedTimeout,
    )
  }
}
