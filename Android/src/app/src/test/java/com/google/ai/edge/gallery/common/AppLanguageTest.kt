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

package com.google.ai.edge.gallery.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLanguageTest {

  @Test
  fun options_includeSystemDefaultAndAllSupportedLanguagesInDisplayOrder() {
    assertEquals(
      listOf("", "en", "zh", "hi", "es", "ar", "fr", "pt", "id", "ru", "de", "ja"),
      AppLanguage.OPTIONS,
    )
    assertTrue(AppLanguage.OPTIONS.first() == AppLanguage.SYSTEM)
  }

  @Test
  fun blankTag_resolvesToSystemDefault() {
    assertEquals(AppLanguage.SYSTEM, AppLanguage.supportedTag(null))
    assertEquals(AppLanguage.SYSTEM, AppLanguage.supportedTag(""))
    assertEquals(AppLanguage.SYSTEM, AppLanguage.supportedTag("   "))
  }

  @Test
  fun regionalTags_areMappedToTheirSupportedLanguage() {
    val regionalTags =
      mapOf(
        "en-US" to AppLanguage.ENGLISH,
        "zh-CN" to AppLanguage.MANDARIN_CHINESE,
        "hi-IN" to AppLanguage.HINDI,
        "es-MX" to AppLanguage.SPANISH,
        "ar-SA" to AppLanguage.MODERN_STANDARD_ARABIC,
        "fr-CA" to AppLanguage.FRENCH,
        "pt-BR" to AppLanguage.PORTUGUESE,
        "in-ID" to AppLanguage.INDONESIAN,
        "ru-RU" to AppLanguage.RUSSIAN,
        "de_AT" to AppLanguage.GERMAN,
        "ja-JP" to AppLanguage.JAPANESE,
      )
    regionalTags.forEach { (tag, expected) -> assertEquals(tag, expected, AppLanguage.supportedTag(tag)) }
    assertEquals(AppLanguage.INDONESIAN, AppLanguage.supportedTag("id"))
  }

  @Test
  fun unsupportedLanguage_fallsBackToSystemDefault() {
    assertEquals(AppLanguage.SYSTEM, AppLanguage.supportedTag("ko-KR"))
    assertEquals(AppLanguage.SYSTEM, AppLanguage.supportedTag("not-a-tag"))
  }
}
