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

package com.google.ai.edge.gallery.customtasks.livetranslate.services

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "AGLiveTranslateMedia"
private const val MEDIA_DIR_NAME = "livetranslate_media"

/** Persists and loads Live Translate user and translated PCM16 audio recordings in an isolated cache directory. */
@Singleton
class LiveTranslateHistoryMediaStore internal constructor(private val rootDir: File) {

  @Inject
  constructor(@ApplicationContext context: Context) : this(File(context.cacheDir, MEDIA_DIR_NAME))

  fun savePcmAudio(
    sessionId: String,
    turnId: String,
    roleTag: String,
    pcmBytes: ByteArray,
    sampleRateHz: Int,
  ): String? {
    val evenLen = pcmBytes.size and 1.inv()
    if (evenLen < 2 || sampleRateHz <= 0) return null
    return runCatching {
      val sessionDir = sessionDir(sessionId).apply { mkdirs() }
      val file =
        File(
          sessionDir,
          "audio_${sanitizePathSegment(roleTag)}_${sanitizePathSegment(turnId)}_${sampleRateHz}.pcm",
        )
      FileOutputStream(file).use { out ->
        out.write(pcmBytes, 0, evenLen)
      }
      file.absolutePath
    }.onFailure { error ->
      Log.w(TAG, "Failed saving Live Translate history audio for turn=$turnId role=$roleTag", error)
    }.getOrNull()
  }

  fun loadPcmAudio(path: String?): ByteArray? {
    if (path.isNullOrBlank()) return null
    val file = File(path)
    if (!file.isFile || file.length() < 2L) return null
    return runCatching {
      val raw = file.readBytes()
      val evenLen = raw.size and 1.inv()
      if (evenLen < 2) null else if (evenLen == raw.size) raw else raw.copyOf(evenLen)
    }.getOrNull()
  }

  fun deleteSessionMedia(sessionId: String) {
    runCatching {
      val dir = sessionDir(sessionId)
      if (dir.exists()) {
        dir.deleteRecursively()
      }
    }
  }

  fun clearAllMedia() {
    runCatching {
      if (rootDir.exists()) {
        rootDir.deleteRecursively()
      }
    }
  }

  private fun sessionDir(sessionId: String): File = File(rootDir, sanitizePathSegment(sessionId))

  private fun sanitizePathSegment(raw: String): String =
    raw.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "default" }
}
