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

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "AGLiveChatMediaStore"
private const val MEDIA_DIR_NAME = "livechat_media"

/** Persists and loads Live Chat turn image and PCM16 audio attachments on local app storage. */
@Singleton
class LiveChatHistoryMediaStore internal constructor(private val rootDir: File) {

  @Inject
  constructor(@ApplicationContext context: Context) : this(File(context.cacheDir, MEDIA_DIR_NAME))

  fun saveImage(sessionId: String, turnId: String, bitmap: Bitmap): String? {
    if (bitmap.isRecycled) return null
    return runCatching {
      val sessionDir = sessionDir(sessionId).apply { mkdirs() }
      val file = File(sessionDir, "img_${sanitizePathSegment(turnId)}.png")
      FileOutputStream(file).use { out ->
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
          return null
        }
      }
      file.absolutePath
    }.onFailure { error ->
      Log.w(TAG, "Failed saving Live Chat history image for turn=$turnId", error)
    }.getOrNull()
  }

  fun savePcmAudio(
    sessionId: String,
    turnId: String,
    pcmBytes: ByteArray,
    sampleRateHz: Int,
  ): String? {
    val evenLen = pcmBytes.size and 1.inv()
    if (evenLen < 2 || sampleRateHz <= 0) return null
    return runCatching {
      val sessionDir = sessionDir(sessionId).apply { mkdirs() }
      val file = File(sessionDir, "audio_${sanitizePathSegment(turnId)}_${sampleRateHz}.pcm")
      FileOutputStream(file).use { out ->
        out.write(pcmBytes, 0, evenLen)
      }
      file.absolutePath
    }.onFailure { error ->
      Log.w(TAG, "Failed saving Live Chat history audio for turn=$turnId", error)
    }.getOrNull()
  }

  fun loadImage(path: String?): Bitmap? {
    if (path.isNullOrBlank()) return null
    val file = File(path)
    if (!file.isFile) return null
    return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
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
