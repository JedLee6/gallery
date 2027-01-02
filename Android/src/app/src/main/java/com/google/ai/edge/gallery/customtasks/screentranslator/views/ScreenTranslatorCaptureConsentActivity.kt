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

package com.google.ai.edge.gallery.customtasks.screentranslator.views

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.ai.edge.gallery.customtasks.screentranslator.services.ScreenTranslatorForegroundService

/**
 * One-shot translucent trampoline activity requesting optional [MediaProjection] screen capture
 * consent when starting Screen Translator from the setup screen or floating bubble.
 */
class ScreenTranslatorCaptureConsentActivity : ComponentActivity() {

  private val projectionLauncher =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val data = result.data
      if (result.resultCode == Activity.RESULT_OK && data != null) {
        ScreenTranslatorForegroundService.startWithProjection(
          context = applicationContext,
          resultCode = result.resultCode,
          data = data,
        )
      }
      finish()
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val projectionManager =
      getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
  }

  companion object {
    fun launch(context: Context) {
      val intent =
        Intent(context, ScreenTranslatorCaptureConsentActivity::class.java).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
      runCatching { context.startActivity(intent) }
    }
  }
}
