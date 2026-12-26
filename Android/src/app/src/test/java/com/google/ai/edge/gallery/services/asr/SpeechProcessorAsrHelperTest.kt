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

import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriberResult
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechProcessorAsrHelperTest {

  @Test
  fun reduceTranscriptState_retainsMultipleUnconfirmedInterimSegmentsWhenEnabled() {
    val segments =
      listOf(
        AudioTranscriberResult.Segment.create("First clause", false, 0L, 1200L),
        AudioTranscriberResult.Segment.create("second clause", false, 1200L, 2400L),
      )

    val withInterim =
      reduceTranscriptState(TranscriptState(), segments = segments, includeInterim = true)
    assertEquals("First clause second clause", withInterim.combinedTranscript())

    val withoutInterim =
      reduceTranscriptState(TranscriptState(), segments = segments, includeInterim = false)
    assertEquals("", withoutInterim.combinedTranscript())
  }

  @Test
  fun reduceTranscriptState_promotesFinalTextAndPreservesSubsequentUnconfirmedTail() {
    val firstPass =
      reduceTranscriptState(
        TranscriptState(),
        segments =
          listOf(
            AudioTranscriberResult.Segment.create("Confirmed part", true, 0L, 5000L),
            AudioTranscriberResult.Segment.create("unconfirmed tail", false, 5000L, 6200L),
          ),
        includeInterim = true,
      )
    assertEquals("Confirmed part unconfirmed tail", firstPass.combinedTranscript())
    assertEquals("Confirmed part", firstPass.finalTranscript)
    assertEquals("unconfirmed tail", firstPass.interimTranscript)

    val finalizedTail =
      reduceTranscriptState(
        firstPass,
        segments = listOf(AudioTranscriberResult.Segment.create("confirmed tail.", true, 5000L, 6200L)),
        includeInterim = true,
      )
    assertEquals("Confirmed part confirmed tail.", finalizedTail.finalTranscript)
    assertEquals("", finalizedTail.interimTranscript)
  }
}
