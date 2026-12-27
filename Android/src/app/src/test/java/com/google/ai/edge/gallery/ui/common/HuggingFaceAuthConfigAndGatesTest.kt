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

package com.google.ai.edge.gallery.ui.common

import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import com.google.ai.edge.gallery.common.ProjectConfig
import com.google.ai.edge.gallery.data.DownloadAuthError
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelDownloadInfo
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.ui.modelmanager.DownloadClickAction
import com.google.ai.edge.gallery.ui.modelmanager.TokenRequestResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HuggingFaceAuthConfigAndGatesTest {

  private fun gemma3Model(): Model =
    Model(
      name = "Gemma3-1B-IT",
      modelId = "litert-community/Gemma3-1B-IT",
      declaredModelType = ModelType.TASK,
      downloadInfo =
        ModelDownloadInfo(
          url =
            "https://huggingface.co/litert-community/Gemma3-1B-IT/resolve/42d538a932e8d5b12e6b3b455f5572560bd60b2c/gemma3-1b-it-int4.litertlm",
          downloadFileName = "gemma3-1b-it-int4.litertlm",
        ),
    )

  @Test
  fun projectConfig_rejectsUnconfiguredPlaceholdersAndInvalidUris() {
    assertFalse(
      ProjectConfig.isValidOAuthConfig(
        clientId = "REPLACE_WITH_YOUR_CLIENT_ID_IN_HUGGINGFACE_APP",
        redirectUri = "REPLACE_WITH_YOUR_REDIRECT_URI_IN_HUGGINGFACE_APP",
      )
    )
    assertFalse(ProjectConfig.isValidOAuthConfig(clientId = "", redirectUri = ""))
    assertFalse(
      ProjectConfig.isValidOAuthConfig(
        clientId = "client123",
        redirectUri = "REPLACE_WITH_YOUR_REDIRECT_URI_IN_HUGGINGFACE_APP",
      )
    )
    assertFalse(
      ProjectConfig.isValidOAuthConfig(clientId = "client123", redirectUri = "missing-scheme")
    )
    assertFalse(
      ProjectConfig.isValidOAuthConfig(clientId = "client123", redirectUri = "bad_scheme://oauth")
    )

    assertTrue(
      ProjectConfig.isValidOAuthConfig(
        clientId = "valid-client-id",
        redirectUri = "com.google.ai.edge.gallery.jedlee.oauth://callback",
      )
    )
    // Default open-source build has no OAuth secrets configured.
    assertFalse(ProjectConfig.isOAuthConfigured())
  }

  @Test
  fun resolveHuggingFaceRepoUrl_stripsResolveSuffix() {
    assertEquals(
      "https://huggingface.co/litert-community/Gemma3-1B-IT",
      resolveHuggingFaceRepoUrl(gemma3Model().downloadInfo.url),
    )
    assertEquals("https://huggingface.co", resolveHuggingFaceRepoUrl("https://example.com/file.bin"))
  }

  @Test
  fun resolveAuthError_promptsManualTokenSheetWhenOAuthIsNotConfigured() {
    val gateway = FakeAuthGateway(oAuthConfigured = false)
    val gates = ModelDownloadGates(context = ContextWrapper(null), authGateway = gateway)
    val model = gemma3Model()
    var accessibleToken: String? = null
    var accessibleAfterSignIn: Boolean? = null
    var abortedCount = 0

    gates.resolveAuthError(
      model = model,
      authError = DownloadAuthError.NEEDS_SIGN_IN,
      onAccessible = { token, afterSignIn ->
        accessibleToken = token
        accessibleAfterSignIn = afterSignIn
      },
      onAborted = { abortedCount++ },
    )

    assertEquals(0, gateway.oauthLaunchCount)
    assertEquals(model, gates.tokenSheetModel)
    assertFalse(gates.tokenSheetHasRejectedToken)

    // Blank tokens are ignored and keep the sheet open.
    gates.submitManualAccessToken("   ")
    assertNotNull(gates.tokenSheetModel)
    assertNull(accessibleToken)

    // Saving a valid token trims whitespace, stores it, closes the sheet, and resumes download.
    gates.submitManualAccessToken("  hf_test_token_123 \n")
    assertNull(gates.tokenSheetModel)
    assertEquals("hf_test_token_123", gateway.savedToken)
    assertEquals("hf_test_token_123", accessibleToken)
    assertEquals(true, accessibleAfterSignIn)
    assertEquals(0, abortedCount)
  }

  @Test
  fun resolveAuthError_handlesRejectedTokenAndSheetDismissal() {
    val gateway = FakeAuthGateway(oAuthConfigured = false, storedToken = "hf_old_rejected")
    val gates = ModelDownloadGates(context = ContextWrapper(null), authGateway = gateway)
    val model = gemma3Model()
    var abortedCount = 0

    gates.resolveAuthError(
      model = model,
      authError = DownloadAuthError.NEEDS_SIGN_IN,
      onAccessible = { _, _ -> },
      onAborted = { abortedCount++ },
    )

    assertEquals(model, gates.tokenSheetModel)
    assertTrue(gates.tokenSheetHasRejectedToken)

    gates.onTokenSheetDismissed()
    assertNull(gates.tokenSheetModel)
    assertFalse(gates.tokenSheetHasRejectedToken)
    assertEquals(1, abortedCount)
  }

  @Test
  fun resolveAuthError_usesOAuthWhenConfiguredAndFallsBackIfLaunchFails() {
    val oauthOkGateway = FakeAuthGateway(oAuthConfigured = true, oauthLaunchResult = true)
    val gatesOk = ModelDownloadGates(context = ContextWrapper(null), authGateway = oauthOkGateway)
    gatesOk.resolveAuthError(
      model = gemma3Model(),
      authError = DownloadAuthError.NEEDS_SIGN_IN,
      onAccessible = { _, _ -> },
    )
    assertEquals(1, oauthOkGateway.oauthLaunchCount)
    assertNull(gatesOk.tokenSheetModel)

    val oauthFailGateway = FakeAuthGateway(oAuthConfigured = true, oauthLaunchResult = false)
    val gatesFallback =
      ModelDownloadGates(context = ContextWrapper(null), authGateway = oauthFailGateway)
    val model = gemma3Model()
    gatesFallback.resolveAuthError(
      model = model,
      authError = DownloadAuthError.NEEDS_SIGN_IN,
      onAccessible = { _, _ -> },
    )
    assertEquals(1, oauthFailGateway.oauthLaunchCount)
    assertEquals(model, gatesFallback.tokenSheetModel)
  }

  @Test
  fun runAll_preservesAfterSignInOverridesOnRetry() {
    val gateway = FakeAuthGateway(oAuthConfigured = false, storedToken = "hf_retry_token")
    gateway.nextClickAction = DownloadClickAction.Download(accessToken = "hf_retry_token")
    val gates = ModelDownloadGates(context = ContextWrapper(null), authGateway = gateway)
    val model = gemma3Model()
    var passedCount = 0

    gates.runAll(
      memoryCheckModel = null,
      modelsToDownload = listOf(model),
      afterSignInOverrides = mapOf(model.name to true),
      onPassed = { passedCount++ },
      onAborted = {},
    )

    assertEquals(1, passedCount)
    assertEquals("hf_retry_token", model.downloadInfo.accessToken)
    assertEquals(mapOf(model.name to true), gateway.startedDownloads)
  }

  private class FakeAuthGateway(
    private val oAuthConfigured: Boolean,
    private val oauthLaunchResult: Boolean = false,
    private val storedToken: String? = null,
  ) : DownloadAuthGateway {
    var savedToken: String? = storedToken
    var oauthLaunchCount = 0
    var nextClickAction: DownloadClickAction =
      DownloadClickAction.ResolveAuth(DownloadAuthError.NEEDS_SIGN_IN)
    val startedDownloads = mutableMapOf<String, Boolean>()

    override fun downloadClickAction(model: Model): DownloadClickAction = nextClickAction

    override fun validStoredAccessToken(): String? = savedToken

    override fun saveManualAccessToken(accessToken: String, expiresAt: Long) {
      savedToken = accessToken
    }

    override fun isOAuthConfigured(): Boolean = oAuthConfigured

    override fun launchOAuth(launcher: ActivityResultLauncher<Intent>?): Boolean {
      oauthLaunchCount++
      return oauthLaunchResult
    }

    override fun handleAuthResult(
      result: ActivityResult,
      onTokenRequested: (TokenRequestResult) -> Unit,
    ) {}

    override fun onUserStartedDownload(model: Model, afterSignIn: Boolean) {
      startedDownloads[model.name] = afterSignIn
    }

    override fun isNotificationPermissionGranted(): Boolean = true
  }
}
