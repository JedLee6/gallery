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

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.automirrored.rounded.StopScreenShare
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.screentranslator.ScreenTranslatorViewModel
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenBlockSource
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenOverlayBackdropStyle
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslateMode
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslatorUiState
import com.google.ai.edge.gallery.customtasks.screentranslator.services.ScreenTranslatorForegroundService
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.ALL_SUPPORTED_LANGUAGES
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toNameResId
import com.google.ai.edge.gallery.proto.Language

private enum class LanguagePickerTarget {
  SCREEN,
  INPUT,
}

/** Setup and preview screen for **Screen Translator** floating bubble translation & copying. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ScreenTranslatorScreen(
  bottomPadding: Dp,
  uiState: ScreenTranslatorUiState,
  viewModel: ScreenTranslatorViewModel,
  onChooseOcrModel: () -> Unit,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current

  var showAccessibilityPromptDialog by remember { mutableStateOf(false) }
  var showTranslatorDropdown by remember { mutableStateOf(false) }
  var languagePickerTarget by remember { mutableStateOf<LanguagePickerTarget?>(null) }
  var pendingActionAfterOverlay by remember { mutableStateOf<(() -> Unit)?>(null) }
  var pendingActionAfterNotification by remember { mutableStateOf<(() -> Unit)?>(null) }

  val mediaProjectionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val resultData = result.data
      if (result.resultCode == Activity.RESULT_OK && resultData != null) {
        ScreenTranslatorForegroundService.startWithProjection(
          context = context,
          resultCode = result.resultCode,
          data = resultData,
        )
      }
      viewModel.refreshPermissions()
    }

  fun launchMediaProjectionConsent() {
    val manager =
      context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    mediaProjectionLauncher.launch(manager.createScreenCaptureIntent())
  }

  fun startBubbleService(withProjection: Boolean) {
    if (withProjection) {
      launchMediaProjectionConsent()
      return
    }
    ScreenTranslatorForegroundService.startService(context)
    if (!uiState.permissions.canCaptureScreen) {
      showAccessibilityPromptDialog = true
    }
  }

  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
      val next = pendingActionAfterNotification
      pendingActionAfterNotification = null
      next?.invoke()
    }

  fun runWithNotificationPermission(action: () -> Unit) {
    if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
          PackageManager.PERMISSION_GRANTED
    ) {
      pendingActionAfterNotification = action
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      return
    }
    action()
  }

  val overlayPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
      viewModel.refreshPermissions()
      val granted = Settings.canDrawOverlays(context)
      val next = pendingActionAfterOverlay
      pendingActionAfterOverlay = null
      if (granted && next != null) {
        runWithNotificationPermission(next)
      }
    }

  fun requestStartBubble(withProjection: Boolean) {
    if (!Settings.canDrawOverlays(context)) {
      pendingActionAfterOverlay = { startBubbleService(withProjection) }
      overlayPermissionLauncher.launch(
        Intent(
          Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
          Uri.parse("package:${context.packageName}"),
        )
      )
      return
    }
    runWithNotificationPermission { startBubbleService(withProjection) }
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        viewModel.refreshPermissions()
        viewModel.syncModelStatuses()
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  if (showAccessibilityPromptDialog) {
    AlertDialog(
      onDismissRequest = { showAccessibilityPromptDialog = false },
      icon = { Icon(imageVector = Icons.Rounded.AccessibilityNew, contentDescription = null) },
      title = { Text(stringResource(R.string.screentranslator_perm_accessibility)) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(stringResource(R.string.screentranslator_perm_accessibility_desc))
          Text(
            text = stringResource(R.string.skydive_perm_restricted_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
            showAccessibilityPromptDialog = false
            openAccessibilitySettings(context)
          }
        ) {
          Text(stringResource(R.string.skydive_perm_grant))
        }
      },
      dismissButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          TextButton(
            onClick = {
              showAccessibilityPromptDialog = false
              openAppInfoSettings(context)
            }
          ) {
            Text(stringResource(R.string.skydive_perm_open_app_info))
          }
          TextButton(
            onClick = {
              showAccessibilityPromptDialog = false
              launchMediaProjectionConsent()
            }
          ) {
            Text(stringResource(R.string.screentranslator_perm_projection))
          }
        }
      },
    )
  }

  languagePickerTarget?.let { target ->
    val currentSelection =
      if (target == LanguagePickerTarget.SCREEN) uiState.screenTargetLanguage
      else uiState.inputTargetLanguage
    ModalBottomSheet(onDismissRequest = { languagePickerTarget = null }) {
      Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Text(
          text =
            stringResource(
              if (target == LanguagePickerTarget.SCREEN) R.string.screentranslator_screen_target_label
              else R.string.screentranslator_input_target_label
            ),
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        )
        LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
          items(ALL_SUPPORTED_LANGUAGES) { lang ->
            val selected = lang == currentSelection
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
              modifier =
                Modifier.fillMaxWidth()
                  .clickable {
                    if (target == LanguagePickerTarget.SCREEN) {
                      viewModel.setScreenTargetLanguage(lang)
                    } else {
                      viewModel.setInputTargetLanguage(lang)
                    }
                    languagePickerTarget = null
                  }
                  .padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
              Text(
                text = stringResource(lang.toNameResId()),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color =
                  if (selected) MaterialTheme.colorScheme.primary
                  else MaterialTheme.colorScheme.onSurface,
              )
              if (selected) {
                Icon(
                  imageVector = Icons.Rounded.Check,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                )
              }
            }
          }
        }
      }
    }
  }

  LazyColumn(
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    modifier =
      Modifier.fillMaxSize()
        .background(MaterialTheme.colorScheme.surface)
        .navigationBarsPadding()
        .padding(bottom = bottomPadding),
  ) {
    // 1. Floating Bubble & Permissions Card
    item(key = "permissions_and_controls") {
      ScreenTranslatorCard {
        Text(
          text = stringResource(R.string.screentranslator_permissions_title),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
        )

        PermissionRow(
          icon = Icons.Rounded.Layers,
          title = stringResource(R.string.screentranslator_perm_overlay),
          description = stringResource(R.string.screentranslator_perm_overlay_desc),
          granted = uiState.permissions.hasOverlayPermission,
          onEnable = {
            overlayPermissionLauncher.launch(
              Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
              )
            )
          },
        )

        PermissionRow(
          icon = Icons.Rounded.AccessibilityNew,
          title = stringResource(R.string.screentranslator_perm_accessibility),
          description = stringResource(R.string.screentranslator_perm_accessibility_desc),
          granted = uiState.permissions.hasAccessibilityService,
          onEnable = { openAccessibilitySettings(context) },
          secondaryActionLabel =
            if (!uiState.permissions.hasAccessibilityService) {
              stringResource(R.string.skydive_perm_open_app_info)
            } else {
              null
            },
          onSecondaryAction = { openAppInfoSettings(context) },
        )

        if (!uiState.permissions.hasAccessibilityService) {
          Text(
            text = stringResource(R.string.skydive_perm_restricted_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        PermissionRow(
          icon = Icons.AutoMirrored.Rounded.ScreenShare,
          title = stringResource(R.string.screentranslator_perm_projection),
          description = stringResource(R.string.screentranslator_perm_projection_desc),
          granted = uiState.permissions.hasMediaProjectionCapture,
          onEnable = { requestStartBubble(withProjection = true) },
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

        if (!uiState.isBubbleEnabled) {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
              onClick = { requestStartBubble(withProjection = false) },
              modifier = Modifier.fillMaxWidth(),
            ) {
              Icon(
                imageVector = Icons.Rounded.Translate,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(stringResource(R.string.screentranslator_enable_bubble_button))
            }
            FilledTonalButton(
              onClick = { requestStartBubble(withProjection = true) },
              modifier = Modifier.fillMaxWidth(),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.ScreenShare,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(8.dp))
              Text(stringResource(R.string.screentranslator_preview_capture_button))
            }
          }
        } else {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              FilledTonalButton(
                onClick = { ScreenTranslatorForegroundService.showOrRecenterBubble(context) },
                modifier = Modifier.weight(1f),
              ) {
                Text(stringResource(R.string.screentranslator_show_bubble_button))
              }
              OutlinedButton(
                onClick = {
                  viewModel.disableBubble()
                  ScreenTranslatorForegroundService.stopService(context)
                },
                colors =
                  ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                  ),
                modifier = Modifier.weight(1f),
              ) {
                Text(stringResource(R.string.screentranslator_disable_bubble_button))
              }
            }

            if (uiState.permissions.hasMediaProjectionCapture) {
              OutlinedButton(
                onClick = { viewModel.stopMediaProjectionCapture() },
                colors =
                  ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                  ),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Icon(
                  imageVector = Icons.AutoMirrored.Rounded.StopScreenShare,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.screentranslator_stop_capture_button))
              }
            } else {
              FilledTonalButton(
                onClick = { requestStartBubble(withProjection = true) },
                modifier = Modifier.fillMaxWidth(),
              ) {
                Icon(
                  imageVector = Icons.AutoMirrored.Rounded.ScreenShare,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.screentranslator_preview_capture_button))
              }
            }
          }
        }
      }
    }

    // 2. OCR & Translation Models Card
    item(key = "models_card") {
      ScreenTranslatorCard {
        Text(
          text = stringResource(R.string.screentranslator_models_title),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
        )

        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.screentranslator_ocr_model_label),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
              text =
                uiState.ocrModel?.let { it.displayName.ifEmpty { it.name } }
                  ?: "No OCR model selected",
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = FontWeight.Medium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = if (uiState.isOcrModelReady) "Initialized & ready" else "Will load when scanning",
              style = MaterialTheme.typography.labelSmall,
              color =
                if (uiState.isOcrModelReady) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Spacer(modifier = Modifier.width(8.dp))
          FilledTonalButton(onClick = onChooseOcrModel) {
            Text(stringResource(R.string.screentranslator_change_ocr))
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

        Box(modifier = Modifier.fillMaxWidth()) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth().clickable { showTranslatorDropdown = true },
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.screentranslator_translator_model_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Text(
                text =
                  uiState.translatorModel?.let { it.displayName.ifEmpty { it.name } }
                    ?: stringResource(R.string.screentranslator_translator_none),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              if (uiState.isInitializingTranslator) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                  Text(
                    text = "Initializing translation model…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                  )
                }
              } else if (uiState.translatorModel != null) {
                Text(
                  text =
                    if (uiState.isTranslatorReady) "Initialized & ready"
                    else "Auto-loads on first translation",
                  style = MaterialTheme.typography.labelSmall,
                  color =
                    if (uiState.isTranslatorReady) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            Icon(
              imageVector = Icons.Rounded.KeyboardArrowDown,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }

          DropdownMenu(
            expanded = showTranslatorDropdown,
            onDismissRequest = { showTranslatorDropdown = false },
          ) {
            DropdownMenuItem(
              text = { Text(stringResource(R.string.screentranslator_translator_none)) },
              trailingIcon = {
                if (uiState.translatorModel == null) {
                  Icon(imageVector = Icons.Rounded.Check, contentDescription = null)
                }
              },
              onClick = {
                showTranslatorDropdown = false
                viewModel.selectTranslatorModel(null)
              },
            )
            uiState.availableTranslatorModels.forEach { candidate ->
              val selected = candidate.name == uiState.translatorModel?.name
              DropdownMenuItem(
                text = { Text(candidate.displayName.ifEmpty { candidate.name }) },
                trailingIcon = {
                  if (selected) {
                    Icon(imageVector = Icons.Rounded.Check, contentDescription = null)
                  }
                },
                onClick = {
                  showTranslatorDropdown = false
                  viewModel.selectTranslatorModel(candidate)
                },
              )
            }
          }
        }

        if (uiState.availableTranslatorModels.isEmpty()) {
          Text(
            text = stringResource(R.string.screentranslator_no_translator_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }

    // 3. Languages, Bubble Modes & Overlay Style Card
    item(key = "languages_and_behavior") {
      ScreenTranslatorCard {
        Text(
          text = stringResource(R.string.screentranslator_languages_title),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
        )

        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          LanguageSelectorPill(
            label = stringResource(R.string.screentranslator_screen_target_label),
            value = stringResource(uiState.screenTargetLanguage.toNameResId()),
            onClick = { languagePickerTarget = LanguagePickerTarget.SCREEN },
            modifier = Modifier.weight(1f),
          )
          IconButton(onClick = { viewModel.swapTargetLanguages() }) {
            Icon(
              imageVector = Icons.Rounded.SwapHoriz,
              contentDescription = stringResource(R.string.screentranslator_swap_langs_cd),
            )
          }
          LanguageSelectorPill(
            label = stringResource(R.string.screentranslator_input_target_label),
            value = stringResource(uiState.inputTargetLanguage.toNameResId()),
            onClick = { languagePickerTarget = LanguagePickerTarget.INPUT },
            modifier = Modifier.weight(1f),
          )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

        Text(
          text = stringResource(R.string.screentranslator_mode_label),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          modeChipSpec().forEach { (mode, labelRes) ->
            FilterChip(
              selected = uiState.activeMode == mode,
              onClick = { viewModel.setActiveMode(mode) },
              label = { Text(stringResource(labelRes)) },
            )
          }
        }

        Text(
          text = stringResource(R.string.screentranslator_backdrop_label),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          backdropChipSpec().forEach { (style, labelRes) ->
            FilterChip(
              selected = uiState.backdropStyle == style,
              onClick = { viewModel.setBackdropStyle(style) },
              label = { Text(stringResource(labelRes)) },
            )
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

        ToggleSettingRow(
          label = stringResource(R.string.screentranslator_drag_spot_toggle),
          checked = uiState.dragBubbleSpotTranslate,
          onCheckedChange = viewModel::setDragBubbleSpotTranslate,
        )
        ToggleSettingRow(
          label = stringResource(R.string.screentranslator_auto_replace_input_toggle),
          checked = uiState.autoReplaceInputBox,
          onCheckedChange = viewModel::setAutoReplaceInputBox,
        )
        ToggleSettingRow(
          label = stringResource(R.string.screentranslator_prefer_a11y_toggle),
          checked = uiState.preferAccessibilityTextMerge,
          onCheckedChange = viewModel::setPreferAccessibilityTextMerge,
        )
      }
    }

    // 4. Error Banner (if any)
    uiState.errorMessage?.let { errorMsg ->
      item(key = "error_banner") {
        Surface(
          color = MaterialTheme.colorScheme.errorContainer,
          shape = RoundedCornerShape(14.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
          ) {
            Text(
              text = errorMsg,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { viewModel.clearError() }) {
              Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
              )
            }
          }
        }
      }
    }

    // 5. Latest Capture & Extracted Text Preview
    item(key = "latest_capture_header") {
      ScreenTranslatorCard {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.screentranslator_last_capture_title),
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
            )
            val statusSub =
              buildList {
                if (uiState.lastCapturedAppLabel.isNotBlank()) add(uiState.lastCapturedAppLabel)
                if (uiState.statusMessage.isNotBlank()) add(uiState.statusMessage)
                uiState.scanDurationMs?.let { add("${it}ms") }
              }.joinToString(" • ")
            if (statusSub.isNotBlank()) {
              Text(
                text = statusSub,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
          if (uiState.blocks.isNotEmpty()) {
            TextButton(
              onClick = {
                viewModel.copyAllOrSelectedBlocks(preferTranslated = true)
                Toast.makeText(
                  context,
                  context.getString(R.string.screentranslator_copied_toast),
                  Toast.LENGTH_SHORT,
                ).show()
              }
            ) {
              Icon(
                imageVector = Icons.Rounded.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(stringResource(R.string.screentranslator_copy_all))
            }
          }
        }

        val previewBmp = uiState.latestPreviewBitmap
        if (previewBmp != null && !previewBmp.isRecycled) {
          val imageBitmap = remember(previewBmp) { previewBmp.asImageBitmap() }
          Image(
            bitmap = imageBitmap,
            contentDescription = null,
            contentScale = ContentScale.FillWidth,
            modifier =
              Modifier.fillMaxWidth()
                .heightIn(max = 220.dp)
                .clip(RoundedCornerShape(12.dp)),
          )
        }

        if (uiState.blocks.isEmpty()) {
          Text(
            text = stringResource(R.string.screentranslator_last_capture_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        } else {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            uiState.blocks.forEach { block ->
              Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Row(
                  verticalAlignment = Alignment.Top,
                  horizontalArrangement = Arrangement.SpaceBetween,
                  modifier = Modifier.padding(10.dp),
                ) {
                  Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.weight(1f),
                  ) {
                    if (block.translatedText.isNotBlank()) {
                      Text(
                        text = block.translatedText,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                      )
                    }
                    Text(
                      text = block.originalText,
                      style =
                        if (block.translatedText.isNotBlank()) MaterialTheme.typography.bodySmall
                        else MaterialTheme.typography.bodyMedium,
                      color =
                        if (block.translatedText.isNotBlank())
                          MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                      text =
                        when (block.source) {
                          ScreenBlockSource.ACCESSIBILITY -> "UI Tree"
                          ScreenBlockSource.OCR -> "OCR"
                          ScreenBlockSource.HYBRID -> "UI + OCR"
                        },
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.primary,
                    )
                  }
                  IconButton(
                    onClick = {
                      val toCopy = block.translatedText.ifBlank { block.originalText }
                      viewModel.copySingleBlock(toCopy)
                      Toast.makeText(
                        context,
                        context.getString(R.string.screentranslator_copied_toast),
                        Toast.LENGTH_SHORT,
                      ).show()
                    }
                  ) {
                    Icon(
                      imageVector = Icons.Rounded.ContentCopy,
                      contentDescription = null,
                      modifier = Modifier.size(18.dp),
                    )
                  }
                }
              }
            }
          }
        }
      }
    }

    item(key = "bottom_spacer") { Spacer(modifier = Modifier.height(12.dp)) }
  }
}

@Composable
private fun ScreenTranslatorCard(content: @Composable () -> Unit) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    shape = RoundedCornerShape(18.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(14.dp)) {
      content()
    }
  }
}

@Composable
private fun PermissionRow(
  icon: ImageVector,
  title: String,
  description: String,
  granted: Boolean,
  onEnable: () -> Unit,
  secondaryActionLabel: String? = null,
  onSecondaryAction: (() -> Unit)? = null,
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint =
        if (granted) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.size(22.dp),
    )
    Column(modifier = Modifier.weight(1f)) {
      Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
      Text(
        text = description,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Column(horizontalAlignment = Alignment.End) {
      if (granted) {
        Text(
          text = stringResource(R.string.skydive_perm_granted),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.primary,
          fontWeight = FontWeight.SemiBold,
        )
      } else {
        TextButton(onClick = onEnable, contentPadding = PaddingValues(horizontal = 8.dp)) {
          Text(stringResource(R.string.skydive_perm_grant))
        }
        if (secondaryActionLabel != null && onSecondaryAction != null) {
          TextButton(
            onClick = onSecondaryAction,
            contentPadding = PaddingValues(horizontal = 8.dp),
          ) {
            Text(secondaryActionLabel, style = MaterialTheme.typography.labelSmall)
          }
        }
      }
    }
  }
}

@Composable
private fun LanguageSelectorPill(
  label: String,
  value: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  OutlinedCard(
    onClick = onClick,
    shape = RoundedCornerShape(12.dp),
    modifier = modifier,
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
      modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = label,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = value,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Icon(
        imageVector = Icons.Rounded.KeyboardArrowDown,
        contentDescription = null,
        modifier = Modifier.size(18.dp),
      )
    }
  }
}

@Composable
private fun ToggleSettingRow(
  label: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodySmall,
      modifier = Modifier.weight(1f).padding(end = 12.dp),
    )
    Switch(checked = checked, onCheckedChange = onCheckedChange)
  }
}

private fun modeChipSpec(): List<Pair<ScreenTranslateMode, Int>> =
  listOf(
    ScreenTranslateMode.FULL_SCREEN to R.string.screentranslator_mode_full,
    ScreenTranslateMode.REGION to R.string.screentranslator_mode_region,
    ScreenTranslateMode.COPY to R.string.screentranslator_mode_copy,
    ScreenTranslateMode.MANGA to R.string.screentranslator_mode_manga,
    ScreenTranslateMode.INPUT_BOX to R.string.screentranslator_mode_input,
  )

private fun backdropChipSpec(): List<Pair<ScreenOverlayBackdropStyle, Int>> =
  listOf(
    ScreenOverlayBackdropStyle.AUTO_SAMPLE to R.string.screentranslator_backdrop_auto,
    ScreenOverlayBackdropStyle.DARK_PILL to R.string.screentranslator_backdrop_dark,
    ScreenOverlayBackdropStyle.COMIC_WHITE to R.string.screentranslator_backdrop_comic,
    ScreenOverlayBackdropStyle.TRANSPARENT_OUTLINE to R.string.screentranslator_backdrop_outline,
  )

private fun openAccessibilitySettings(context: Context) {
  val intent =
    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
  runCatching { context.startActivity(intent) }
}

private fun openAppInfoSettings(context: Context) {
  val intent =
    Intent(
      Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
      Uri.parse("package:${context.packageName}"),
    ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
  runCatching { context.startActivity(intent) }
}
