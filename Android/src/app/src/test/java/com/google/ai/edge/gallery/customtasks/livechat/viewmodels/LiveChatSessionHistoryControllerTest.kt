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

package com.google.ai.edge.gallery.customtasks.livechat.viewmodels

import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatHistoryFormatter
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTurn
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVisionAttachmentSource
import com.google.ai.edge.gallery.data.BuiltInTaskId
import com.google.ai.edge.gallery.proto.chatSessionProto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class LiveChatSessionHistoryControllerTest {

  @Test
  fun protoRoundTrip_preservesTextAudioImageInterruptedAndLongTitle() {
    val longUserPrompt =
      "Can you check what object is on the wooden table in this camera photo and tell me its German name aloud?"
    val turns =
      listOf(
        LiveChatTurn(
          id = "t1",
          isUser = true,
          text = longUserPrompt,
          visionSource = LiveChatVisionAttachmentSource.CAMERA,
          imageFilePath = "/cache/livechat_media/s1/img_t1.png",
          audioFilePath = "/cache/livechat_media/s1/audio_t1_16000.pcm",
          audioSampleRateHz = 16_000,
        ),
        LiveChatTurn(
          id = "t2",
          isUser = false,
          text = "That is a coffee mug, called Kaffeetasse in German.",
          wasInterrupted = true,
          audioFilePath = "/cache/livechat_media/s1/audio_t2_24000.pcm",
          audioSampleRateHz = 24_000,
        ),
      )

    val protos = toChatMessageProtos(turns)
    val sessionProto = chatSessionProto {
      sessionId = "s1"
      title = LiveChatHistoryFormatter.extractSessionTitle(turns, "Live conversation")
      timestampMs = 1766751342000L
      taskId = BuiltInTaskId.LLM_LIVE_CHAT
      messages.addAll(protos)
    }

    val restored = fromChatSessionProto(sessionProto, untitledFallback = "Live conversation")

    assertEquals("s1", restored.sessionId)
    assertEquals(longUserPrompt, restored.title)
    assertEquals(1766751342000L, restored.timestampMs)
    assertEquals(2, restored.turns.size)

    val u1 = restored.turns[0]
    assertTrue(u1.isUser)
    assertEquals(longUserPrompt, u1.text)
    assertEquals("/cache/livechat_media/s1/img_t1.png", u1.imageFilePath)
    assertEquals(LiveChatVisionAttachmentSource.CAMERA, u1.visionSource)
    assertEquals("/cache/livechat_media/s1/audio_t1_16000.pcm", u1.audioFilePath)
    assertEquals(16_000, u1.audioSampleRateHz)
    assertFalse(u1.wasInterrupted)

    val a1 = restored.turns[1]
    assertFalse(a1.isUser)
    assertTrue(a1.wasInterrupted)
    assertEquals("/cache/livechat_media/s1/audio_t2_24000.pcm", a1.audioFilePath)
    assertEquals(24_000, a1.audioSampleRateHz)
  }

  @Test
  fun toChatMessageProtos_keepsMediaOnlyTurnWhenTextIsBlank() {
    val turns =
      listOf(
        LiveChatTurn(
          id = "img_only",
          isUser = true,
          text = "",
          visionSource = LiveChatVisionAttachmentSource.SCREEN_SHARE,
          imageFilePath = "/cache/livechat_media/s2/img_only.png",
        )
      )

    val protos = toChatMessageProtos(turns)
    assertEquals(1, protos.size)
    assertEquals(listOf("/cache/livechat_media/s2/img_only.png"), protos[0].imageFilePathsList)
  }
}
