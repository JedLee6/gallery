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

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.common.ProjectConfig
import com.google.ai.edge.gallery.data.DownloadAuthError
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.ui.modelmanager.DownloadClickAction
import com.google.ai.edge.gallery.ui.modelmanager.ModelManagerViewModel
import com.google.ai.edge.gallery.ui.modelmanager.TokenRequestResult
import com.google.ai.edge.gallery.ui.modelmanager.TokenRequestResultType

private const val TAG = "AGModelDownloadGates"
private const val HF_TOKENS_SETTINGS_URL = "https://huggingface.co/settings/tokens"
private const val MANUAL_TOKEN_TTL_MS = 315_360_000_000L

private fun logDebug(message: String) {
  runCatching { Log.d(TAG, message) }
}

private fun logWarn(message: String, cause: Throwable) {
  runCatching { Log.w(TAG, message, cause) }
}

internal interface DownloadAuthGateway {
  fun downloadClickAction(model: Model): DownloadClickAction

  fun validStoredAccessToken(): String?

  fun saveManualAccessToken(accessToken: String, expiresAt: Long)

  fun isOAuthConfigured(): Boolean

  fun launchOAuth(launcher: ActivityResultLauncher<Intent>?): Boolean

  fun handleAuthResult(result: ActivityResult, onTokenRequested: (TokenRequestResult) -> Unit)

  fun onUserStartedDownload(model: Model, afterSignIn: Boolean) {}

  fun isNotificationPermissionGranted(): Boolean = false
}

private class ViewModelDownloadAuthGateway(
  private val context: Context,
  private val modelManagerViewModel: ModelManagerViewModel,
) : DownloadAuthGateway {
  override fun downloadClickAction(model: Model): DownloadClickAction =
    modelManagerViewModel.downloadClickAction(model)

  override fun validStoredAccessToken(): String? = modelManagerViewModel.validStoredAccessToken()

  override fun saveManualAccessToken(accessToken: String, expiresAt: Long) {
    modelManagerViewModel.saveAccessToken(
      accessToken = accessToken,
      refreshToken = "",
      expiresAt = expiresAt,
    )
  }

  override fun isOAuthConfigured(): Boolean = ProjectConfig.isOAuthConfigured()

  override fun launchOAuth(launcher: ActivityResultLauncher<Intent>?): Boolean {
    if (launcher == null || !isOAuthConfigured()) return false
    return runCatching {
        val authRequest = modelManagerViewModel.getAuthorizationRequest()
        val authIntent =
          modelManagerViewModel.authService.getAuthorizationRequestIntent(authRequest)
        launcher.launch(authIntent)
      }
      .onFailure { t ->
        logWarn("Hugging Face OAuth launch failed; falling back to token sheet", t)
      }
      .isSuccess
  }

  override fun handleAuthResult(
    result: ActivityResult,
    onTokenRequested: (TokenRequestResult) -> Unit,
  ) {
    modelManagerViewModel.handleAuthResult(result, onTokenRequested)
  }

  override fun onUserStartedDownload(model: Model, afterSignIn: Boolean) {
    modelManagerViewModel.onUserStartedDownload(model = model, afterSignIn = afterSignIn)
  }

  override fun isNotificationPermissionGranted(): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
      PackageManager.PERMISSION_GRANTED

  val curAccessToken: String
    get() = modelManagerViewModel.curAccessToken
}

/**
 * Derives the repository overview page (where users accept gated model licenses) from a Hugging
 * Face `/resolve/` download URL, falling back to Hugging Face's home page.
 */
internal fun resolveHuggingFaceRepoUrl(downloadUrl: String): String {
  val index = downloadUrl.indexOf("/resolve/")
  return if (index > 0) downloadUrl.substring(0, index) else "https://huggingface.co"
}

/**
 * The checks that run before a model download starts: the low-memory warning, Hugging Face
 * authentication (including the gated-repo user agreement), and the notification permission.
 *
 * Shared by [DownloadAndTryButton], which runs them for one model, and by screens that download
 * several models at once, which run them one after another with [runAll]. Create it with
 * [rememberModelDownloadGates] and render its dialogs with [ModelDownloadGatesHost].
 */
@Stable
class ModelDownloadGates
internal constructor(
  private val context: Context,
  private val authGateway: DownloadAuthGateway,
) {
  internal constructor(
    context: Context,
    modelManagerViewModel: ModelManagerViewModel,
  ) : this(
    context = context,
    authGateway =
      ViewModelDownloadAuthGateway(
        context = context,
        modelManagerViewModel = modelManagerViewModel,
      ),
  )
  /** The low-memory warning waiting for the user's answer, or `null` if none is shown. */
  internal var memoryWarning by mutableStateOf<MemoryWarningRequest?>(null)
    private set

  /** The gated model whose user agreement sheet is shown, or `null` if none is shown. */
  internal var agreementSheetModel by mutableStateOf<Model?>(null)
    private set

  /**
   * The Hugging Face model whose manual access token sheet is shown when OAuth is not configured,
   * or `null` if none is shown.
   */
  internal var tokenSheetModel by mutableStateOf<Model?>(null)
    private set

  /** Whether a stored Hugging Face token already exists (and was rejected) for [tokenSheetModel]. */
  internal var tokenSheetHasRejectedToken by mutableStateOf(false)
    private set

  internal var launchers: Launchers? = null

  /** See [ModelDownloadGatesFallback]. */
  internal var fallback: ModelDownloadGatesFallback? = null

  private var accessRequest: AccessRequest? = null
  private var onNotificationPermissionResult: (() -> Unit)? = null

  /**
   * Shows the low-memory warning if the device has less memory than [model] needs. Calls
   * [onProceed] right away when memory is enough or once the user proceeds anyway, and [onCancel]
   * if the user cancels.
   */
  fun checkMemory(model: Model, onProceed: () -> Unit, onCancel: () -> Unit = {}) {
    if (isMemoryLow(context = context, model = model)) {
      memoryWarning = MemoryWarningRequest(onProceed = onProceed, onCancel = onCancel)
    } else {
      onProceed()
    }
  }

  /**
   * Decides what starting [model]'s download does (see
   * [ModelManagerViewModel.downloadClickAction]):
   * - Calls [onAccessible] right away with the stored access token (`null` when none is needed) if
   *   no prior download attempt was refused, or once the user completes OAuth or the gated-repo
   *   agreement.
   * - Calls [onAborted] when the user cancels OAuth or the agreement sheet.
   */
  fun checkAccess(
    model: Model,
    onAccessible: (accessToken: String?, afterSignIn: Boolean) -> Unit,
    onAborted: () -> Unit,
  ) {
    when (val action = authGateway.downloadClickAction(model)) {
      is DownloadClickAction.Download -> onAccessible(action.accessToken, false)
      is DownloadClickAction.ResolveAuth ->
        resolveAuthError(
          model = model,
          authError = action.authError,
          onAccessible = onAccessible,
          onAborted = onAborted,
        )
    }
  }

  /**
   * Prompts the user for the missing access reported by a refused Hugging Face download
   * ([authError] from [ModelManagerViewModel.takeAuthErrorToPrompt]), and calls [onAccessible] once
   * the user signs in or closes the license agreement tab.
   */
  fun resolveAuthError(
    model: Model,
    authError: DownloadAuthError,
    onAccessible: (accessToken: String?, afterSignIn: Boolean) -> Unit,
    onAborted: () -> Unit = {},
  ) {
    accessRequest = AccessRequest(model = model, onAccessible = onAccessible, onAborted = onAborted)
    when (authError) {
      DownloadAuthError.NEEDS_SIGN_IN -> {
        logDebug("Model '${model.name}' needs a Hugging Face token. Resolving auth...")
        startTokenExchangeOrPrompt(model)
      }
      DownloadAuthError.NEEDS_LICENSE_ACCEPTANCE -> {
        logDebug("Model '${model.name}' is gated. Displaying license acknowledgment sheet.")
        agreementSheetModel = model
      }
    }
  }

  /**
   * Requests the notification permission, used for download progress notifications, if it isn't
   * granted yet.
   *
   * Calls [onDone] once the permission is granted or the user answers the request, whatever the
   * answer. When the permission can't be requested (below Android 13) and isn't granted, calls
   * [onUnavailable] instead.
   */
  fun requestNotificationPermission(onDone: () -> Unit, onUnavailable: () -> Unit = {}) {
    when {
      authGateway.isNotificationPermissionGranted() -> onDone()
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
        onNotificationPermissionResult = onDone
        launchers?.permission?.launch(Manifest.permission.POST_NOTIFICATIONS)
      }
      else -> onUnavailable()
    }
  }

  /**
   * Runs the gates for downloading several models together, one after another: the low-memory
   * warning for [memoryCheckModel] (if any), the access check for each of [modelsToDownload] (which
   * stores the access token on the model and records the user-started download), and then the
   * notification permission once.
   *
   * Calls [onPassed] when every gate passes, or [onAborted] as soon as one fails or the user
   * cancels.
   */
  fun runAll(
    memoryCheckModel: Model?,
    modelsToDownload: List<Model>,
    afterSignInOverrides: Map<String, Boolean> = emptyMap(),
    onPassed: () -> Unit,
    onAborted: () -> Unit,
  ) {
    fun checkAccessFrom(index: Int) {
      if (index >= modelsToDownload.size) {
        if (modelsToDownload.isEmpty()) {
          onPassed()
        } else {
          requestNotificationPermission(onDone = onPassed, onUnavailable = onPassed)
        }
        return
      }
      val model = modelsToDownload[index]
      checkAccess(
        model = model,
        onAccessible = { accessToken, afterSignIn ->
          model.downloadInfo.accessToken = accessToken?.takeIf { it.isNotEmpty() }
          authGateway.onUserStartedDownload(
            model = model,
            afterSignIn = afterSignIn || (afterSignInOverrides[model.name] == true),
          )
          checkAccessFrom(index + 1)
        },
        onAborted = onAborted,
      )
    }

    if (memoryCheckModel != null) {
      checkMemory(
        model = memoryCheckModel,
        onProceed = { checkAccessFrom(0) },
        onCancel = onAborted,
      )
    } else {
      checkAccessFrom(0)
    }
  }

  internal fun onMemoryWarningProceeded() {
    val request = memoryWarning ?: return
    memoryWarning = null
    request.onProceed()
  }

  internal fun onMemoryWarningDismissed() {
    val request = memoryWarning ?: return
    memoryWarning = null
    request.onCancel()
  }

  internal fun onNotificationPermissionResult() {
    val callback = onNotificationPermissionResult ?: fallback?.onNotificationPermissionResult
    onNotificationPermissionResult = null
    callback?.invoke()
  }

  /** Handles the result of the authentication flow, then continues with the new token. */
  internal fun onAuthResult(result: ActivityResult) {
    authGateway.handleAuthResult(
      result,
      onTokenRequested = { tokenRequestResult ->
        when (tokenRequestResult.status) {
          TokenRequestResultType.SUCCEEDED -> {
            logDebug("Token request succeeded. Restarting the download.")
            val request = accessRequest ?: fallback?.toAccessRequest() ?: return@handleAuthResult
            accessRequest = null
            val token =
              (authGateway as? ViewModelDownloadAuthGateway)?.curAccessToken
                ?: authGateway.validStoredAccessToken()
                ?: ""
            request.onAccessible(token, true)
          }

          TokenRequestResultType.FAILED -> {
            logDebug(
              "Token request done. Error message: ${tokenRequestResult.errorMessage ?: ""}"
            )
            abortAccessRequest()
          }

          TokenRequestResultType.USER_CANCELLED -> {
            logDebug("User cancelled. Do nothing")
            abortAccessRequest()
          }
        }
      },
    )
  }

  /** Continues the download once the user closes the user agreement tab. */
  internal fun onAgreementTabClosed() {
    logDebug("User closes the browser tab. Restarting the download.")
    // The token may have expired while the tab was open; sign in again rather than retry with it.
    val token = authGateway.validStoredAccessToken()
    if (token == null) {
      val request = accessRequest ?: fallback?.toAccessRequest()
      if (request != null) {
        accessRequest = request
        startTokenExchangeOrPrompt(request.model)
      } else {
        abortAccessRequest()
      }
    } else {
      val request = accessRequest ?: fallback?.toAccessRequest() ?: return
      accessRequest = null
      request.onAccessible(token, false)
    }
  }

  /** Opens [model]'s user agreement in a custom tab and dismisses the agreement sheet. */
  internal fun openUserAgreement(model: Model) {
    val repoUrl = resolveHuggingFaceRepoUrl(model.downloadInfo.url)
    val launcher = launchers?.agreement
    if (model.downloadInfo.url.contains("/resolve/") && launcher != null) {
      val customTabsIntent = CustomTabsIntent.Builder().build()
      customTabsIntent.intent.setData(repoUrl.toUri())
      launcher.launch(customTabsIntent.intent)
      agreementSheetModel = null
    } else {
      agreementSheetModel = null
      abortAccessRequest()
    }
  }

  internal fun onAgreementSheetDismissed() {
    agreementSheetModel = null
    abortAccessRequest()
  }

  /** Saves a manually pasted Hugging Face access token and continues the pending download. */
  internal fun submitManualAccessToken(rawToken: String) {
    val token = rawToken.trim()
    if (token.isEmpty()) return
    authGateway.saveManualAccessToken(
      accessToken = token,
      expiresAt = System.currentTimeMillis() + MANUAL_TOKEN_TTL_MS,
    )
    tokenSheetModel = null
    tokenSheetHasRejectedToken = false
    val request = accessRequest ?: fallback?.toAccessRequest() ?: return
    accessRequest = null
    request.onAccessible(token, true)
  }

  internal fun onTokenSheetDismissed() {
    tokenSheetModel = null
    tokenSheetHasRejectedToken = false
    abortAccessRequest()
  }

  /** Opens an external browser tab (model license page or token settings) without closing the sheet. */
  internal fun openExternalUrl(url: String) {
    val customTabOpened =
      runCatching {
          val customTabsIntent = CustomTabsIntent.Builder().build()
          customTabsIntent.launchUrl(context, url.toUri())
        }
        .isSuccess
    if (!customTabOpened) {
      runCatching {
        val fallbackIntent =
          Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(fallbackIntent)
      }
    }
  }

  /**
   * Launches Hugging Face OAuth PKCE when configured at build time, or falls back to an in-app
   * manual Hugging Face access token prompt so builds without OAuth credentials never open an
   * invalid `REPLACE_WITH_YOUR_...` authorize URL.
   */
  private fun startTokenExchangeOrPrompt(model: Model) {
    if (authGateway.isOAuthConfigured() && authGateway.launchOAuth(launchers?.auth)) {
      return
    }
    tokenSheetHasRejectedToken = authGateway.validStoredAccessToken() != null
    tokenSheetModel = model
  }

  private fun abortAccessRequest() {
    val request = accessRequest ?: fallback?.toAccessRequest() ?: return
    accessRequest = null
    request.onAborted()
  }

  private fun ModelDownloadGatesFallback.toAccessRequest(): AccessRequest =
    AccessRequest(model = model, onAccessible = onAccessible, onAborted = onAborted)

  /** A low-memory warning waiting for the user's answer. */
  internal class MemoryWarningRequest(val onProceed: () -> Unit, val onCancel: () -> Unit)

  /** Activity result launchers registered by [rememberModelDownloadGates]. */
  internal class Launchers(
    val permission: ActivityResultLauncher<String>,
    val auth: ActivityResultLauncher<Intent>,
    val agreement: ActivityResultLauncher<Intent>,
  )

  private class AccessRequest(
    val model: Model,
    val onAccessible: (accessToken: String?, afterSignIn: Boolean) -> Unit,
    val onAborted: () -> Unit,
  )
}

/**
 * What [ModelDownloadGates] does with an activity result (notification permission, authentication,
 * or user agreement tab) that arrives without a pending request, which happens when the activity
 * was recreated while the result activity was showing. Single-model callers such as
 * [DownloadAndTryButton] pass it so the download still continues in that case.
 *
 * @property model The model being downloaded.
 * @property onAccessible Called with the access token and whether it came from a fresh sign-in.
 * @property onAborted Called when the user cancels OAuth or the agreement sheet.
 * @property onNotificationPermissionResult Called once the user answers the permission request.
 */
class ModelDownloadGatesFallback(
  val model: Model,
  val onAccessible: (accessToken: String?, afterSignIn: Boolean) -> Unit,
  val onAborted: () -> Unit,
  val onNotificationPermissionResult: () -> Unit,
)

/**
 * Creates and remembers [ModelDownloadGates], registering the activity result launchers it needs.
 *
 * @param fallback See [ModelDownloadGatesFallback].
 */
@Composable
fun rememberModelDownloadGates(
  modelManagerViewModel: ModelManagerViewModel,
  fallback: ModelDownloadGatesFallback? = null,
): ModelDownloadGates {
  val context = LocalContext.current
  val gates =
    remember(modelManagerViewModel) {
      ModelDownloadGates(context = context, modelManagerViewModel = modelManagerViewModel)
    }

  // A launcher for requesting notification permission.
  val permissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
      gates.onNotificationPermissionResult()
    }
  // A launcher for handling the authentication flow.
  val authResultLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      gates.onAuthResult(result)
    }
  // A launcher for opening the custom tabs intent for requesting user agreement ack.
  val agreementAckLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
      gates.onAgreementTabClosed()
    }
  SideEffect {
    gates.fallback = fallback
    gates.launchers =
      ModelDownloadGates.Launchers(
        permission = permissionLauncher,
        auth = authResultLauncher,
        agreement = agreementAckLauncher,
      )
  }
  return gates
}

/**
 * Renders the dialogs of [gates]: the gated-repo user agreement sheet and the low-memory warning.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelDownloadGatesHost(gates: ModelDownloadGates) {
  // A ModalBottomSheet composable that displays information about the user agreement
  // for a gated model and provides a button to open the agreement in a custom tab.
  val agreementSheetModel = gates.agreementSheetModel
  if (agreementSheetModel != null) {
    val agreementSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = { gates.onAgreementSheetDismissed() },
      sheetState = agreementSheetState,
      modifier = Modifier.wrapContentHeight(),
    ) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(horizontal = 16.dp),
      ) {
        Text(
          stringResource(R.string.acknowledge_user_agreement),
          style = MaterialTheme.typography.titleLarge,
        )
        Text(
          stringResource(R.string.gated_model_agreement_help),
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.padding(vertical = 16.dp),
        )
        Button(onClick = { gates.openUserAgreement(agreementSheetModel) }) {
          Text(stringResource(R.string.open_user_agreement))
        }
      }
    }
  }

  val tokenSheetModel = gates.tokenSheetModel
  if (tokenSheetModel != null) {
    val tokenSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var tokenInput by remember(tokenSheetModel.name) { mutableStateOf("") }
    ModalBottomSheet(
      onDismissRequest = { gates.onTokenSheetDismissed() },
      sheetState = tokenSheetState,
      modifier = Modifier.wrapContentHeight(),
    ) {
      Column(
        modifier =
          Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text(
          stringResource(R.string.hf_token_sheet_title),
          style = MaterialTheme.typography.titleLarge,
        )
        Text(
          stringResource(R.string.hf_token_sheet_help, tokenSheetModel.name),
          style = MaterialTheme.typography.bodyMedium,
        )
        if (gates.tokenSheetHasRejectedToken) {
          Text(
            stringResource(R.string.hf_token_sheet_rejected_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
          )
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(
            onClick = {
              gates.openExternalUrl(resolveHuggingFaceRepoUrl(tokenSheetModel.downloadInfo.url))
            },
            modifier = Modifier.weight(1f),
          ) {
            Text(stringResource(R.string.hf_token_open_model_page))
          }
          OutlinedButton(
            onClick = { gates.openExternalUrl(HF_TOKENS_SETTINGS_URL) },
            modifier = Modifier.weight(1f),
          ) {
            Text(stringResource(R.string.hf_token_get_token))
          }
        }
        OutlinedTextField(
          value = tokenInput,
          onValueChange = { tokenInput = it },
          singleLine = true,
          label = { Text(stringResource(R.string.hf_token_input_label)) },
          placeholder = { Text("hf_...") },
          trailingIcon = {
            if (tokenInput.isNotEmpty()) {
              IconButton(onClick = { tokenInput = "" }) {
                Icon(
                  Icons.Rounded.Clear,
                  contentDescription = stringResource(R.string.cancel),
                )
              }
            }
          },
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
          keyboardActions =
            KeyboardActions(
              onDone = {
                if (tokenInput.trim().isNotEmpty()) {
                  gates.submitManualAccessToken(tokenInput)
                }
              }
            ),
          modifier = Modifier.fillMaxWidth(),
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.End,
        ) {
          TextButton(onClick = { gates.onTokenSheetDismissed() }) {
            Text(stringResource(R.string.cancel))
          }
          Spacer(modifier = Modifier.padding(horizontal = 4.dp))
          Button(
            onClick = { gates.submitManualAccessToken(tokenInput) },
            enabled = tokenInput.trim().isNotEmpty(),
          ) {
            Text(stringResource(R.string.hf_token_save_and_download))
          }
        }
        Spacer(modifier = Modifier.height(8.dp))
      }
    }
  }

  if (gates.memoryWarning != null) {
    MemoryWarningAlert(
      onProceeded = { gates.onMemoryWarningProceeded() },
      onDismissed = { gates.onMemoryWarningDismissed() },
    )
  }
}

/**
 * Asks the user to agree to download [downloadBytes] using mobile data, which can cost money.
 *
 * @param onDownload Called when the user agrees.
 * @param onCancel Called when the user doesn't, which starts nothing.
 */
@Composable
fun MobileDataDownloadDialog(
  downloadBytes: Long,
  onDownload: () -> Unit,
  onCancel: () -> Unit,
  modifier: Modifier = Modifier,
) {
  AlertDialog(
    onDismissRequest = onCancel,
    modifier = modifier,
    title = { Text(stringResource(R.string.mobile_data_download_dialog_title)) },
    text = {
      Text(
        stringResource(
          R.string.mobile_data_download_dialog_message,
          Formatter.formatShortFileSize(LocalContext.current, downloadBytes),
        )
      )
    },
    confirmButton = {
      TextButton(onClick = onDownload) { Text(stringResource(R.string.download)) }
    },
    dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
  )
}

/**
 * Shows the mobile data dialog of the download waiting for the user's answer in
 * [ModelManagerViewModel.mobileDataDownloadConfirmation], if any. The app shows it once, above all
 * its screens.
 */
@Composable
fun MobileDataDownloadConfirmationHost(modelManagerViewModel: ModelManagerViewModel) {
  val confirmation by
    modelManagerViewModel.mobileDataDownloadConfirmation.collectAsStateWithLifecycle()
  confirmation?.let {
    MobileDataDownloadDialog(
      downloadBytes = it.downloadBytes,
      onDownload = modelManagerViewModel::onMobileDataDownloadConfirmed,
      onCancel = modelManagerViewModel::onMobileDataDownloadCancelled,
    )
  }
}
