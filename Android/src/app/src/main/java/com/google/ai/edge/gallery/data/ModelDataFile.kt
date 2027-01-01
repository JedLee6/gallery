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

package com.google.ai.edge.gallery.data

import android.content.Context
import com.google.ai.edge.gallery.R
import com.google.gson.annotations.SerializedName

/**
 * Represents metadata about an additional or supplementary data file that must be downloaded
 * alongside the main model.
 *
 * All properties have defaults so that Gson uses the generated no-arg constructor and preserves
 * defaults (e.g. an empty [targetTaskTypes] list) when optional fields are omitted in JSON.
 */
data class ModelDataFile(
  /** The user-facing name of the data file. */
  val name: String = "",
  /** The URL to download the data file from. */
  val url: String = "",
  /** The name of the downloaded data file. */
  val downloadFileName: String = "",
  /** The size of the data file in bytes. */
  val sizeInBytes: Long = 0L,
  /** The task types this data file is targeted for. */
  val targetTaskTypes: List<String> = emptyList(),
) {
  /** Returns a copy whose fields are guaranteed non-null even if Gson deserialized explicit JSON nulls. */
  @Suppress("USELESS_ELVIS")
  fun sanitized(): ModelDataFile {
    val safeName = name ?: ""
    val safeUrl = url ?: ""
    val safeFileName = downloadFileName ?: ""
    val safeTargetTaskTypes = (targetTaskTypes ?: emptyList()).filterNotNull()
    return ModelDataFile(
      name = safeName,
      url = safeUrl,
      downloadFileName = safeFileName,
      sizeInBytes = sizeInBytes,
      targetTaskTypes = safeTargetTaskTypes,
    )
  }
  /**
   * The user-facing label for this optional component with capitalized first letter (e.g. "Sample
   * images").
   */
  fun componentLabel(context: Context? = null): String {
    if (context != null) {
      if (name.equals("sample images", ignoreCase = true)) {
        return context.getString(R.string.sample_images)
      }
    }
    return name.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
  }

  val componentLabel: String
    get() = componentLabel(null)

  /** Localized checkbox label to download this optional component with a model. */
  fun downloadLabel(context: Context): String {
    if (name.equals("sample images", ignoreCase = true)) {
      return context.getString(R.string.download_sample_images_optional)
    }
    val displayComponent = componentLabel(context)
    return context.getString(R.string.download_optional_component_format, displayComponent)
  }

  /**
   * Returns whether this data file targets the given task id. If [targetTaskTypes] is empty, it
   * targets all tasks.
   */
  @Suppress("USELESS_ELVIS")
  fun isTargeted(taskId: String? = null): Boolean {
    val safeTargetTaskTypes: List<String>? = targetTaskTypes
    if (safeTargetTaskTypes.isNullOrEmpty()) {
      return true
    }
    if (taskId == null) {
      return false
    }
    return safeTargetTaskTypes.contains(taskId)
  }
}

data class ModelFile(
  @SerializedName("fileName") val fileName: String = "",
  @SerializedName("commitHash") val commitHash: String = "",
) {
  @Suppress("USELESS_ELVIS")
  fun sanitized(): ModelFile =
    ModelFile(
      fileName = fileName ?: "",
      commitHash = commitHash ?: "",
    )
}
