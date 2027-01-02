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

package com.google.ai.edge.gallery.customtasks.offlinelens.services

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.core.graphics.scale
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

private const val TAG = "AGOfflineLensMedia"
private const val MEDIA_DIR_NAME = "offlinelens_media"
private const val MAX_HISTORY_IMAGE_DIM = 1600

/** Persists and restores scanned Offline Lens images so recent scans reopen fully offline. */
@Singleton
class OfflineLensHistoryMediaStore internal constructor(private val rootDir: File) {

  @Inject
  constructor(@ApplicationContext context: Context) : this(File(context.cacheDir, MEDIA_DIR_NAME))

  fun saveScanBitmap(scanId: String, bitmap: Bitmap): String? {
    if (bitmap.isRecycled || bitmap.width < 2 || bitmap.height < 2) return null
    return runCatching {
      val scanDir = scanDir(scanId).apply { mkdirs() }
      val outFile = File(scanDir, "scan.jpg")
      val longest = max(bitmap.width, bitmap.height)
      val toWrite =
        if (longest <= MAX_HISTORY_IMAGE_DIM) {
          bitmap
        } else {
          val scale = MAX_HISTORY_IMAGE_DIM.toFloat() / longest.toFloat()
          bitmap.scale(
            (bitmap.width * scale).roundToInt().coerceAtLeast(1),
            (bitmap.height * scale).roundToInt().coerceAtLeast(1),
          )
        }
      try {
        FileOutputStream(outFile).use { stream ->
          toWrite.compress(Bitmap.CompressFormat.JPEG, 90, stream)
        }
      } finally {
        if (toWrite !== bitmap && !toWrite.isRecycled) {
          toWrite.recycle()
        }
      }
      outFile.absolutePath
    }.onFailure { err ->
      Log.w(TAG, "Failed saving Offline Lens history bitmap for scan=$scanId", err)
    }.getOrNull()
  }

  fun loadScanBitmap(path: String?): Bitmap? {
    if (path.isNullOrBlank()) return null
    val file = File(path)
    if (!file.isFile || file.length() == 0L) return null
    return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
  }

  fun deleteScanMedia(scanId: String) {
    runCatching {
      val dir = scanDir(scanId)
      if (dir.exists()) dir.deleteRecursively()
    }
  }

  fun clearAllMedia() {
    runCatching {
      if (rootDir.exists()) rootDir.deleteRecursively()
    }
  }

  private fun scanDir(scanId: String): File = File(rootDir, sanitizeSegment(scanId))

  private fun sanitizeSegment(raw: String): String =
    raw.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "default" }
}
