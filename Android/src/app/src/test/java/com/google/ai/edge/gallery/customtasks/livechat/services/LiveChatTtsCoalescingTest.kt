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

package com.google.ai.edge.gallery.customtasks.livechat.services

import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveChatTtsCoalescingTest {

  @Test
  fun coalesceReadyAudioStreamSentences_combinesQueuedSentencesWithinLimitAndPreservesOverflow() {
    val channel = Channel<String>(capacity = Channel.UNLIMITED)
    channel.trySend("Second sentence.")
    channel.trySend("   ...   ") // Non-speakable skipped
    channel.trySend("Third sentence.")
    channel.trySend("Fourth very long sentence that pushes past the cap cleanly.")

    val (coalesced, overflow) =
      coalesceReadyAudioStreamSentences(
        firstSentence = "First sentence.",
        sentenceChannel = channel,
        maxChars = 60,
      )

    assertEquals("First sentence. Second sentence. Third sentence.", coalesced)
    assertEquals("Fourth very long sentence that pushes past the cap cleanly.", overflow)
    assertNull(channel.tryReceive().getOrNull())
  }

  @Test
  fun coalesceReadyAudioStreamSentences_returnsImmediatelyWhenQueueEmpty() {
    val channel = Channel<String>(capacity = Channel.UNLIMITED)
    val (coalesced, overflow) =
      coalesceReadyAudioStreamSentences(
        firstSentence = "Only sentence ready.",
        sentenceChannel = channel,
        maxChars = 240,
      )

    assertEquals("Only sentence ready.", coalesced)
    assertNull(overflow)
  }
}
