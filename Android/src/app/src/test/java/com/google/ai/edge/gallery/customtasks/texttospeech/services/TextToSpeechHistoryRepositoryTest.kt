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

package com.google.ai.edge.gallery.customtasks.texttospeech.services

import com.google.ai.edge.gallery.customtasks.texttospeech.models.GeneratedSpeechAudio
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TimedWordSpan
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TextToSpeechHistoryRepositoryTest {

  @get:Rule val tempDir = TemporaryFolder()

  private fun createRepo(
    indexFile: File = File(tempDir.root, "tts_history.json"),
    audioDir: File = File(tempDir.root, "tts_history_audio"),
  ): TextToSpeechHistoryRepository =
    TextToSpeechHistoryRepository(
      indexFile = indexFile,
      audioDir = audioDir,
      ioDispatcher = Dispatchers.IO,
    )

  private fun createTempWav(name: String, payload: ByteArray): File {
    val file = tempDir.newFile(name)
    file.writeBytes(payload)
    return file
  }

  @Test
  fun saveGeneratedAudio_persistsMetadataWordSpansAndWavAcrossReload() = runBlocking {
    val indexFile = File(tempDir.root, "tts_history.json")
    val audioDir = File(tempDir.root, "tts_history_audio")
    val wavBytes = byteArrayOf(0x52, 0x49, 0x46, 0x46, 1, 2, 3, 4)
    val sourceWav = createTempWav("cache_export.wav", wavBytes)
    val spans = listOf(TimedWordSpan(0..4, 0L, 600L), TimedWordSpan(6..10, 600L, 1_200L))
    val audio =
      GeneratedSpeechAudio(
        wavFilePath = sourceWav.absolutePath,
        suggestedFileName = "tts_demo.wav",
        sourceText = "Hello world",
        durationMs = 1_200L,
        sampleRateHz = 24_000,
        modelDisplayName = "Kokoro 82M (TTS)",
        languageTag = "en-US",
        voiceLabel = "Heart",
        wordSpans = spans,
      )

    val repo1 = createRepo(indexFile, audioDir)
    val saved = repo1.saveGeneratedAudio(audio, createdAtMs = 1_700_000_000_000L)
    assertNotNull(saved)
    // Simulate cache cleanup deleting temporary export WAV.
    assertTrue(sourceWav.delete())

    val repo2 = createRepo(indexFile, audioDir)
    repo2.ensureLoaded()
    val loaded = repo2.entries.value
    assertEquals(1, loaded.size)
    val reloaded = loaded.single()
    assertEquals(saved!!.id, reloaded.id)
    assertEquals("Hello world", reloaded.sourceText)
    assertEquals("Kokoro 82M (TTS)", reloaded.modelDisplayName)
    assertEquals("en-US", reloaded.languageTag)
    assertEquals("Heart", reloaded.voiceLabel)
    assertEquals(1_200L, reloaded.durationMs)
    assertEquals(spans, reloaded.wordSpans)

    val persistedWav = File(reloaded.wavFilePath)
    assertTrue(persistedWav.isFile)
    assertArrayEquals(wavBytes, persistedWav.readBytes())
  }

  @Test
  fun deleteAndClearAll_removeEntriesAndPersistedWavFiles() = runBlocking {
    val indexFile = File(tempDir.root, "tts_history.json")
    val audioDir = File(tempDir.root, "tts_history_audio")
    val wav1 = createTempWav("a.wav", byteArrayOf(1, 2, 3, 4))
    val wav2 = createTempWav("b.wav", byteArrayOf(5, 6, 7, 8))

    val repo = createRepo(indexFile, audioDir)
    val first =
      repo.saveGeneratedAudio(
        GeneratedSpeechAudio(
          wavFilePath = wav1.absolutePath,
          suggestedFileName = "a.wav",
          sourceText = "First clip",
          durationMs = 800L,
          sampleRateHz = 24_000,
          modelDisplayName = "PocketTTS 100M",
          languageTag = "en-US",
          voiceLabel = "Auto",
          wordSpans = listOf(TimedWordSpan(0..4, 0L, 400L), TimedWordSpan(6..9, 400L, 800L)),
        ),
        createdAtMs = 1_000L,
      )!!
    val second =
      repo.saveGeneratedAudio(
        GeneratedSpeechAudio(
          wavFilePath = wav2.absolutePath,
          suggestedFileName = "b.wav",
          sourceText = "Second clip",
          durationMs = 900L,
          sampleRateHz = 24_000,
          modelDisplayName = "Supertonic 3 TTS",
          languageTag = "en-US",
          voiceLabel = "F1",
          wordSpans = listOf(TimedWordSpan(0..5, 0L, 450L), TimedWordSpan(7..10, 450L, 900L)),
        ),
        createdAtMs = 2_000L,
      )!!

    assertEquals(listOf(second.id, first.id), repo.entries.value.map { it.id })

    repo.deleteEntry(first.id)
    assertEquals(listOf(second.id), repo.entries.value.map { it.id })
    assertFalse(File(first.wavFilePath).exists())
    assertTrue(File(second.wavFilePath).isFile)

    repo.clearAll()
    assertTrue(repo.entries.value.isEmpty())
    assertFalse(indexFile.exists())
    assertTrue((audioDir.listFiles()?.size ?: 0) == 0)
  }

  @Test
  fun saveGeneratedAudio_rejectsBlankTextOrMissingFile() = runBlocking {
    val repo = createRepo()
    val existingWav = createTempWav("empty_text.wav", byteArrayOf(1, 2, 3))

    val blankText =
      repo.saveGeneratedAudio(
        GeneratedSpeechAudio(
          wavFilePath = existingWav.absolutePath,
          suggestedFileName = "x.wav",
          sourceText = "   ",
          durationMs = 500L,
          sampleRateHz = 24_000,
          modelDisplayName = "Kokoro",
          languageTag = "en-US",
          voiceLabel = "Auto",
          wordSpans = emptyList(),
        )
      )
    assertNull(blankText)

    val missingWav =
      repo.saveGeneratedAudio(
        GeneratedSpeechAudio(
          wavFilePath = File(tempDir.root, "missing.wav").absolutePath,
          suggestedFileName = "missing.wav",
          sourceText = "Hello",
          durationMs = 500L,
          sampleRateHz = 24_000,
          modelDisplayName = "Kokoro",
          languageTag = "en-US",
          voiceLabel = "Auto",
          wordSpans = emptyList(),
        )
      )
    assertNull(missingWav)
  }
}
