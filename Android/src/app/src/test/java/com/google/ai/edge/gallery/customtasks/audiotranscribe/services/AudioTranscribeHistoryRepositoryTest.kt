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

package com.google.ai.edge.gallery.customtasks.audiotranscribe.services

import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeHistorySession
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptSegment
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioTranscribeHistoryRepositoryTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private fun sampleSession(
    id: String,
    startMs: Long,
    title: String = "Opening sentence",
    translated: String = "",
  ) =
    AudioTranscribeHistorySession(
      sessionId = id,
      title = title,
      startTimestampMs = startMs,
      audioUri = "content://media/external/video/$id",
      audioName = "$id.mp4",
      fileDurationMs = 12_500L,
      isVideoFile = true,
      videoAspectRatio = 16f / 9f,
      asrModelName = "Parakeet TDT 0.6B ASR",
      asrLanguageCode = "auto",
      translationEnabled = translated.isNotBlank(),
      targetLanguageName = "LANGUAGE_SPANISH",
      segments =
        listOf(
          TranscriptSegment(
            id = "seg-$id-1",
            index = 0,
            startMs = 0L,
            endMs = 3_000L,
            originalText = title,
            translatedText = translated,
            isTranslating = true,
          )
        ),
    )

  @Test
  fun upsertSortsNewestFirstUpdatesExistingAndReloadsFromDisk() = runBlocking {
    val storeFile = File(tempFolder.root, "audiotranscribe_history.json")
    val repo = AudioTranscribeHistoryRepository(storeFile, Dispatchers.IO)
    repo.ensureLoaded()
    assertTrue(repo.sessions.value.isEmpty())

    repo.upsertSession(sampleSession("older", 1_000L, title = "Older clip"))
    repo.upsertSession(sampleSession("newer", 2_000L, title = "Newer clip"))

    assertEquals(listOf("newer", "older"), repo.sessions.value.map { it.sessionId })
    // Sanitized on save: transient isTranslating flag resets to false.
    assertFalse(repo.sessions.value.first().segments.first().isTranslating)

    // Updating the same sessionId preserves ordering and attaches translated text.
    repo.upsertSession(
      sampleSession("older", 1_000L, title = "Older clip", translated = "Clip anterior")
    )
    val reloaded = AudioTranscribeHistoryRepository(storeFile, Dispatchers.IO)
    reloaded.ensureLoaded()
    assertEquals(2, reloaded.sessions.value.size)
    assertEquals("newer", reloaded.sessions.value[0].sessionId)
    assertEquals("Clip anterior", reloaded.sessions.value[1].segments.first().translatedText)
    assertTrue(reloaded.sessions.value[1].translationEnabled)
  }

  @Test
  fun deleteAndClearAllRemovePersistedHistory() = runBlocking {
    val storeFile = File(tempFolder.root, "audiotranscribe_history.json")
    val repo = AudioTranscribeHistoryRepository(storeFile, Dispatchers.IO)
    repo.ensureLoaded()
    repo.upsertSession(sampleSession("a", 100L))
    repo.upsertSession(sampleSession("b", 200L))

    repo.deleteSession("b")
    assertEquals(listOf("a"), repo.sessions.value.map { it.sessionId })

    repo.clearAll()
    assertTrue(repo.sessions.value.isEmpty())
    assertFalse(storeFile.exists())
  }
}
