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

package com.google.ai.edge.gallery.customtasks.livechat.models

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveChatGreetingPickerTest {

  private val greetings =
    listOf(
      "Hi, talk to me to start.",
      "Hey there, I'm listening.",
      "Hi! What's on your mind?",
      "Hello, I'm all ears.",
    )

  @Test
  fun emptyOrBlankGreetings_returnNull() {
    assertNull(LiveChatGreetingPicker.pick(emptyList()))
    assertNull(LiveChatGreetingPicker.pick(listOf("", "  ", "\t")))
  }

  @Test
  fun singleGreeting_isReturnedEvenWhenItWasPlayedLastTime() {
    val only = listOf("Hi, talk to me to start.")
    assertEquals(only[0], LiveChatGreetingPicker.pick(only, previous = only[0]))
  }

  @Test
  fun previousGreeting_isNeverRepeatedWhenAlternativesExist() {
    for (seed in 0 until 64) {
      val previous = greetings[seed % greetings.size]
      assertFalse(
        previous ==
          LiveChatGreetingPicker.pick(greetings, previous = previous, random = Random(seed)),
      )
    }
  }

  @Test
  fun seededRandom_isDeterministicAndReturnsAMemberOfThePool() {
    for (seed in 0 until 32) {
      val first = LiveChatGreetingPicker.pick(greetings, random = Random(seed))
      val second = LiveChatGreetingPicker.pick(greetings, random = Random(seed))
      assertEquals(first, second)
      assertTrue(first in greetings)
    }
  }

  @Test
  fun whitespaceAndDuplicates_areNormalizedBeforePicking() {
    val messy = listOf("  Hi there.  ", "Hi there.", "", "Hey!")
    val picked = LiveChatGreetingPicker.pick(messy, previous = "Hey!", random = Random(1))
    assertEquals("Hi there.", picked)
  }

  @Test
  fun repeatedPicks_eventuallyCoverEveryGreeting() {
    val random = Random(7)
    val seen = mutableSetOf<String>()
    var previous: String? = null
    repeat(200) {
      val picked = LiveChatGreetingPicker.pick(greetings, previous = previous, random = random)
      assertFalse(picked == previous)
      picked?.let { seen.add(it) }
      previous = picked
    }
    assertEquals(greetings.toSet(), seen)
  }

  @Test
  fun greetingResourceIds_areDistinctAndNonZero() {
    // Resource IDs are compile-time constants; every entry must be a valid, distinct resource.
    for (resId in LIVE_CHAT_GREETING_RES_IDS) {
      assertTrue(resId != 0)
    }
    assertEquals(8, LIVE_CHAT_GREETING_RES_IDS.size)
    assertEquals(LIVE_CHAT_GREETING_RES_IDS.size, LIVE_CHAT_GREETING_RES_IDS.toSet().size)
  }
}
