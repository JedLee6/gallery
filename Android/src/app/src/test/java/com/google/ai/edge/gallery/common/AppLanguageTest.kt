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
  fun options_includeSystemDefaultEnglishAndGerman() {
    assertEquals(listOf("", "en", "de"), AppLanguage.OPTIONS)
    assertTrue(AppLanguage.OPTIONS.contains(AppLanguage.SYSTEM))
  }

  @Test
  fun blankTag_resolvesToSystemDefault() {
    assertEquals(AppLanguage.SYSTEM, AppLanguage.supportedTag(null))
    assertEquals(AppLanguage.SYSTEM, AppLanguage.supportedTag(""))
    assertEquals(AppLanguage.SYSTEM, AppLanguage.supportedTag("   "))
  }

  @Test
  fun regionalTags_areMappedToTheirSupportedLanguage() {
    assertEquals(AppLanguage.ENGLISH, AppLanguage.supportedTag("en-US"))
    assertEquals(AppLanguage.ENGLISH, AppLanguage.supportedTag("en_GB"))
    assertEquals(AppLanguage.GERMAN, AppLanguage.supportedTag("de-DE"))
    assertEquals(AppLanguage.GERMAN, AppLanguage.supportedTag("de_AT"))
    assertEquals(AppLanguage.GERMAN, AppLanguage.supportedTag("DE"))
  }

  @Test
  fun unsupportedLanguage_fallsBackToSystemDefault() {
    assertEquals(AppLanguage.SYSTEM, AppLanguage.supportedTag("fr-FR"))
    assertEquals(AppLanguage.SYSTEM, AppLanguage.supportedTag("zh-CN"))
    assertEquals(AppLanguage.SYSTEM, AppLanguage.supportedTag("not-a-tag"))
  }
}
