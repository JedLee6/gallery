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

package com.google.ai.edge.gallery.customtasks.livecaption.services

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class LiveCaptionHistoryMediaStoreTest {

  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun saveAndLoadPcmAudio_preservesEvenSamplesAndDeletesSessionDirectory() {
    val store = LiveCaptionHistoryMediaStore(tempFolder.newFolder("livecaption_media"))
    val pcm = byteArrayOf(10, 20, 30, 40, 50) // odd byte aligned down cleanly

    val path =
      store.savePcmAudio(
        sessionId = "cap/session:1",
        entryId = "entry/1",
        pcmBytes = pcm,
        sampleRateHz = 16000,
      )

    assertNotNull(path)
    assertArrayEquals(byteArrayOf(10, 20, 30, 40), store.loadPcmAudio(path))

    store.deleteSessionMedia("cap/session:1")
    assertNull(store.loadPcmAudio(path))
  }

  @Test
  fun clearAllMedia_removesAllSavedAudioDirectories() {
    val store = LiveCaptionHistoryMediaStore(tempFolder.newFolder("livecaption_all"))
    val p1 = store.savePcmAudio("s1", "e1", byteArrayOf(1, 2, 3, 4), 16000)
    val p2 = store.savePcmAudio("s2", "e2", byteArrayOf(5, 6, 7, 8), 16000)

    assertNotNull(store.loadPcmAudio(p1))
    assertNotNull(store.loadPcmAudio(p2))

    store.clearAllMedia()

    assertNull(store.loadPcmAudio(p1))
    assertNull(store.loadPcmAudio(p2))
  }
}
