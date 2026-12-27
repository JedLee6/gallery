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

import androidx.core.net.toUri
import com.google.ai.edge.gallery.BuildConfig
import java.net.URI
import net.openid.appauth.AuthorizationServiceConfiguration

object ProjectConfig {
  private const val PLACEHOLDER_PREFIX = "REPLACE_WITH_"
  private val SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*$")

  // Hugging Face OAuth Client ID and registered Redirect URI, injected at build time via
  // HF_OAUTH_CLIENT_ID / HF_OAUTH_REDIRECT_URI (or hf.oauth.clientId / hf.oauth.redirectUri).
  val clientId: String
    get() = BuildConfig.HF_OAUTH_CLIENT_ID

  // The scheme needs to match the
  // "android.defaultConfig.manifestPlaceholders["appAuthRedirectScheme"]" field in
  // "build.gradle.kts".
  val redirectUri: String
    get() = BuildConfig.HF_OAUTH_REDIRECT_URI

  // OAuth 2.0 Endpoints (Authorization + Token Exchange)
  private const val authEndpoint = "https://huggingface.co/oauth/authorize"
  private const val tokenEndpoint = "https://huggingface.co/oauth/token"

  // OAuth service configuration (AppAuth library requires this); lazy so JVM tests can inspect
  // OAuth readiness without initializing android.net.Uri.
  val authServiceConfig: AuthorizationServiceConfiguration by lazy {
    AuthorizationServiceConfiguration(
      authEndpoint.toUri(), // Authorization endpoint
      tokenEndpoint.toUri(), // Token exchange endpoint
    )
  }

  /**
   * Returns `true` when build-time Hugging Face OAuth credentials are configured and non-placeholder
   * with a valid redirect URI scheme, `false` when the build should fall back to manual token input.
   */
  fun isOAuthConfigured(): Boolean = isValidOAuthConfig(clientId = clientId, redirectUri = redirectUri)

  internal fun isValidOAuthConfig(clientId: String?, redirectUri: String?): Boolean {
    val cleanClientId = clientId?.trim().orEmpty()
    val cleanRedirectUri = redirectUri?.trim().orEmpty()
    if (
      cleanClientId.isEmpty() ||
        cleanRedirectUri.isEmpty() ||
        cleanClientId.startsWith(PLACEHOLDER_PREFIX) ||
        cleanRedirectUri.startsWith(PLACEHOLDER_PREFIX)
    ) {
      return false
    }
    val scheme = runCatching { URI(cleanRedirectUri).scheme }.getOrNull()?.trim().orEmpty()
    return scheme.isNotEmpty() &&
      !scheme.startsWith(PLACEHOLDER_PREFIX) &&
      SCHEME_REGEX.matches(scheme)
  }
}
