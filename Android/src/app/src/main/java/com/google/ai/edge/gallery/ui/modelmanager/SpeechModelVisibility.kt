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

package com.google.ai.edge.gallery.ui.modelmanager

import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelDownloadStatus
import com.google.ai.edge.gallery.data.ModelDownloadStatusType
import com.google.ai.edge.gallery.data.supplementary.SpeechModelState
import com.google.ai.edge.gallery.services.asr.AsrModelIdentifier

/**
 * Returns whether [ML Kit ASR (Advanced)] is usable on the current device based on its latest
 * repository gate [speechState] and downloader [downloadStatus].
 */
internal fun isMlKitAsrAdvancedUsable(
  speechState: SpeechModelState?,
  downloadStatus: ModelDownloadStatus?,
): Boolean {
  val stateUsable =
    when (speechState) {
      null,
      SpeechModelState.Checking,
      is SpeechModelState.Ready,
      is SpeechModelState.Downloadable,
      is SpeechModelState.NeedsLanguagePack,
      is SpeechModelState.Downloading,
      is SpeechModelState.Queued -> true
      is SpeechModelState.Hidden,
      is SpeechModelState.Unavailable,
      is SpeechModelState.NeedsUpdate,
      is SpeechModelState.NeedsOptIn,
      is SpeechModelState.CheckFailed,
      is SpeechModelState.EngineError -> false
    }
  val statusUsable =
    when (downloadStatus?.status) {
      ModelDownloadStatusType.UNAVAILABLE,
      ModelDownloadStatusType.FAILED -> false
      else -> true
    }
  return stateUsable && statusUsable
}

/**
 * Returns whether supplementary speech [model] should be shown in selection lists and cards.
 * Models hidden by their gate are excluded, and `ML Kit ASR (Advanced)` is hidden whenever it is
 * not usable on the device.
 */
internal fun isSpeechModelVisible(
  model: Model,
  speechState: SpeechModelState?,
  downloadStatus: ModelDownloadStatus?,
): Boolean {
  if (model.modelId == AsrModelIdentifier.MLKIT_ADVANCED) {
    if (!isMlKitAsrAdvancedUsable(speechState = speechState, downloadStatus = downloadStatus)) {
      return false
    }
  }
  return speechState !is SpeechModelState.Hidden
}
