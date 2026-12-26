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

package com.google.ai.edge.gallery.ui.modelmanager

import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.proto.ChatSideProto
import com.google.ai.edge.gallery.proto.chatMessageProto
import com.google.ai.edge.gallery.proto.chatSessionProto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSelectionHistoryViewModelTest {

  @Test
  fun supportsModelSelectionHistory_matchesAllFourRequestedTasksOnly() {
    assertTrue(supportsModelSelectionHistory(BuiltInTaskId.LLM_LIVE_CHAT))
    assertTrue(supportsModelSelectionHistory(BuiltInTaskId.LLM_AUDIO_TRANSCRIBE_TRANSLATION))
    assertTrue(supportsModelSelectionHistory(BuiltInTaskId.LLM_LIVE_TRANSLATE))
    assertTrue(supportsModelSelectionHistory(BuiltInTaskId.LLM_LIVE_CAPTION))

    assertFalse(supportsModelSelectionHistory(BuiltInTaskId.LLM_CHAT))
    assertFalse(supportsModelSelectionHistory(BuiltInTaskId.LLM_ASK_AUDIO))
    assertFalse(supportsModelSelectionHistory(""))
  }

  @Test
  fun mapHistorySessions_filtersByTaskIdAndSortsDescending() {
    val sessions =
      listOf(
        chatSessionProto {
          sessionId = "lc-old"
          taskId = BuiltInTaskId.LLM_LIVE_CHAT
          timestampMs = 1000L
          messages.add(
            chatMessageProto {
              side = ChatSideProto.CHAT_SIDE_USER
              content = "Old live chat"
            }
          )
        },
        chatSessionProto {
          sessionId = "lc-new"
          taskId = BuiltInTaskId.LLM_LIVE_CHAT
          timestampMs = 3000L
          messages.add(
            chatMessageProto {
              side = ChatSideProto.CHAT_SIDE_USER
              content = "New live chat"
            }
          )
        },
        chatSessionProto {
          sessionId = "lt-1"
          taskId = BuiltInTaskId.LLM_LIVE_TRANSLATE
          timestampMs = 2000L
          messages.add(
            chatMessageProto {
              side = ChatSideProto.CHAT_SIDE_USER
              content = "Guten Tag"
              accelerator = "transcribe|LANGUAGE_GERMAN|LANGUAGE_ENGLISH|THEIR_LANGUAGE|turn1"
            }
          )
        },
        chatSessionProto {
          sessionId = "cap-1"
          taskId = BuiltInTaskId.LLM_LIVE_CAPTION
          timestampMs = 2500L
          messages.add(
            chatMessageProto {
              side = ChatSideProto.CHAT_SIDE_USER
              content = "Live caption line"
              accelerator = "caption_src|e1|2500|LANGUAGE_ENGLISH|0|1"
            }
          )
        },
        chatSessionProto {
          sessionId = "lc-empty"
          taskId = BuiltInTaskId.LLM_LIVE_CHAT
          timestampMs = 5000L
        },
      )

    val liveChat = mapLiveChatHistorySessions(sessions, untitledFallback = "Untitled")
    assertEquals(listOf("lc-new", "lc-old"), liveChat.map { it.sessionId })

    val liveTranslate = mapLiveTranslateHistorySessions(sessions)
    assertEquals(listOf("lt-1"), liveTranslate.map { it.sessionId })

    val liveCaption = mapLiveCaptionHistorySessions(sessions, untitledFallback = "Untitled")
    assertEquals(listOf("cap-1"), liveCaption.map { it.sessionId })
    assertEquals("Live caption line", liveCaption.single().entries.single().sourceText)
  }
}
