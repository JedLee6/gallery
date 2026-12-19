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

package com.google.ai.edge.gallery.common

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.mutableStateOf
import java.util.Locale

/** In-memory mirror of the selected app UI language, set once on application start. */
object AppLanguageSettings {
  /** An empty tag means "follow the system language". */
  val languageTag = mutableStateOf(AppLanguage.SYSTEM)
}

/**
 * Helpers for the in-app UI language picker.
 *
 * On Android 13 (API 33) and above the platform's per-app language setting is authoritative:
 * [LocaleManager] persists the choice in the system and also surfaces it in the OS "App language"
 * settings screen (enabled by `android:localeConfig` in the manifest). On Android 12 (API 31/32)
 * the platform has no per-app language API, so the tag is persisted in the app's own DataStore and
 * applied by wrapping the activity context in [MainActivity.attachBaseContext].
 */
object AppLanguage {
  /** Empty tag: follow the system language. */
  const val SYSTEM = ""
  const val ENGLISH = "en"
  const val MANDARIN_CHINESE = "zh"
  const val HINDI = "hi"
  const val SPANISH = "es"
  const val MODERN_STANDARD_ARABIC = "ar"
  const val FRENCH = "fr"
  const val PORTUGUESE = "pt"
  const val INDONESIAN = "id"
  const val RUSSIAN = "ru"
  const val GERMAN = "de"
  const val JAPANESE = "ja"

  val OPTIONS =
    listOf(
      SYSTEM,
      ENGLISH,
      MANDARIN_CHINESE,
      HINDI,
      SPANISH,
      MODERN_STANDARD_ARABIC,
      FRENCH,
      PORTUGUESE,
      INDONESIAN,
      RUSSIAN,
      GERMAN,
      JAPANESE,
    )

  /** Maps any BCP-47 tag (including regional variants) onto one of [OPTIONS]. */
  fun supportedTag(tag: String?): String {
    if (tag.isNullOrBlank()) return SYSTEM
    return when (Locale.forLanguageTag(tag.trim().replace('_', '-')).language.lowercase(Locale.ROOT)) {
      "en" -> ENGLISH
      "zh" -> MANDARIN_CHINESE
      "hi" -> HINDI
      "es" -> SPANISH
      "ar" -> MODERN_STANDARD_ARABIC
      "fr" -> FRENCH
      "pt" -> PORTUGUESE
      "id", "in" -> INDONESIAN
      "ru" -> RUSSIAN
      "de" -> GERMAN
      "ja" -> JAPANESE
      else -> SYSTEM
    }
  }

  /**
   * Resolves the language actually in effect. On Android 13+ the OS locale is the source of truth
   * (the user may have changed it in system settings); on older versions it is the persisted tag.
   */
  fun resolve(context: Context, persistedTag: String): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val localeManager = context.getSystemService(LocaleManager::class.java)
      return supportedTag(localeManager?.applicationLocales?.toLanguageTags().orEmpty())
    }
    return supportedTag(persistedTag)
  }

  /** Updates the in-memory state, persists the choice via [persist], and applies it to the app. */
  fun apply(context: Context, tag: String, persist: (String) -> Unit) {
    val normalized = supportedTag(tag)
    AppLanguageSettings.languageTag.value = normalized
    persist(normalized)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      // Setting applicationLocales triggers a configuration change, so the activity is recreated
      // with the new resources.
      context.getSystemService(LocaleManager::class.java)?.applicationLocales =
        LocaleList.forLanguageTags(normalized)
    } else {
      // On Android 12 the locale is applied per activity in attachBaseContext; recreate so that
      // the wrapped context (and therefore every stringResource call) picks up the change.
      (context as? Activity)?.recreate()
    }
  }

  /** Applies a persisted language on Android 12 by wrapping the activity base context. */
  fun wrapContext(base: Context, tag: String): Context {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || tag.isBlank()) return base
    val locale = Locale.forLanguageTag(tag)
    val config = Configuration(base.resources.configuration)
    config.setLocale(locale)
    config.setLocales(LocaleList(locale))
    return base.createConfigurationContext(config)
  }
}
