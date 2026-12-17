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

import androidx.annotation.StringRes
import com.google.ai.edge.gallery.R
import kotlin.random.Random

/** Short, self-contained greetings spoken when the user first enters Live Chat. */
@StringRes
val LIVE_CHAT_GREETING_RES_IDS: IntArray =
  intArrayOf(
    R.string.livechat_greeting_1,
    R.string.livechat_greeting_2,
    R.string.livechat_greeting_3,
    R.string.livechat_greeting_4,
    R.string.livechat_greeting_5,
    R.string.livechat_greeting_6,
    R.string.livechat_greeting_7,
    R.string.livechat_greeting_8,
  )

/** Pure, clock-free policy for choosing the entry greeting (kept free of Android dependencies). */
object LiveChatGreetingPicker {
  /**
   * Returns a random, non-blank greeting from [greetings], avoiding [previous] when there is more
   * than one option so consecutive page entries do not repeat the same line. Returns null when no
   * speakable greeting is available.
   */
  fun pick(
    greetings: List<String>,
    previous: String? = null,
    random: Random = Random.Default,
  ): String? {
    val candidates = greetings.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (candidates.isEmpty()) return null
    if (candidates.size == 1) return candidates.first()
    val pool = candidates.filterNot { it.equals(previous?.trim(), ignoreCase = true) }
    val usable = pool.ifEmpty { candidates }
    return usable[random.nextInt(usable.size)]
  }
}
