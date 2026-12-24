/*
 * Copyright 2025 Google LLC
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

package com.google.ai.edge.gallery.ui.common

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.data.Model

private const val TAG = "AGMemoryWarning"
private const val BYTES_IN_GB = 1024f * 1024 * 1024

/** Composable function to display a memory warning alert dialog. */
@Composable
fun MemoryWarningAlert(onProceeded: () -> Unit, onDismissed: () -> Unit) {
  AlertDialog(
    title = { Text(stringResource(R.string.memory_warning_title)) },
    text = { Text(stringResource(R.string.memory_warning_content)) },
    onDismissRequest = onDismissed,
    confirmButton = {
      TextButton(onClick = onProceeded) {
        Text(stringResource(R.string.memory_warning_proceed_anyway))
      }
    },
    dismissButton = { TextButton(onClick = onDismissed) { Text(stringResource(R.string.cancel)) } },
  )
}

/**
 * Composable function to display an alert dialog when a model is not available due to insufficient
 * device memory.
 */
@Composable
fun ModelNotAvailableMemoryAlert(onDismissed: () -> Unit, modifier: Modifier = Modifier) {
  AlertDialog(
    modifier = modifier,
    title = { Text(stringResource(R.string.model_not_available_title)) },
    text = { Text(stringResource(R.string.model_not_available_memory_content)) },
    onDismissRequest = onDismissed,
    confirmButton = { TextButton(onClick = onDismissed) { Text(stringResource(R.string.ok)) } },
  )
}

/** Returns true if [model] belongs to the Gemma 4 family. */
internal fun isGemma4Model(model: Model): Boolean =
  isGemma4ModelIdentifier(name = model.name, modelId = model.modelId)

/** Returns true if [name] or [modelId] identifies a Gemma 4 model. */
internal fun isGemma4ModelIdentifier(name: String, modelId: String = ""): Boolean {
  val normalizedName = name.trim().lowercase()
  val normalizedId = modelId.trim().lowercase()
  return normalizedName.contains("gemma-4") ||
    normalizedName.contains("gemma 4") ||
    normalizedId.contains("gemma-4") ||
    normalizedId.contains("gemma 4")
}

internal fun isMemoryLowForDeviceMemBytes(model: Model, deviceMemBytes: Long): Boolean {
  // Never gate Gemma 4 models by device RAM so users can run them on any device.
  if (isGemma4Model(model)) {
    return false
  }
  val minDeviceMemoryInGb = model.minDeviceMemoryInGb ?: return false
  val deviceMemInGb = deviceMemBytes / BYTES_IN_GB
  return deviceMemInGb < minDeviceMemoryInGb
}

/** Checks if the device's memory is lower than the required minimum for the given model. */
fun isMemoryLow(context: Context, model: Model): Boolean {
  if (isGemma4Model(model)) {
    return false
  }
  val minDeviceMemoryInGb = model.minDeviceMemoryInGb ?: return false
  val activityManager =
    context.getSystemService(android.app.Activity.ACTIVITY_SERVICE) as? ActivityManager
      ?: return false
  val memoryInfo = ActivityManager.MemoryInfo()
  activityManager.getMemoryInfo(memoryInfo)
  var deviceMemBytes = memoryInfo.totalMem
  // API 34+ uses advertisedMem instead of totalMem for better accuracy.
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
    deviceMemBytes = memoryInfo.advertisedMem
  }
  val deviceMemInGb = deviceMemBytes / BYTES_IN_GB
  Log.d(
    TAG,
    "Device memory (GB): $deviceMemInGb. " +
      "Model's required min device memory (GB): $minDeviceMemoryInGb.",
  )
  return isMemoryLowForDeviceMemBytes(model = model, deviceMemBytes = deviceMemBytes)
}
