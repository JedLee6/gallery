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

package com.google.ai.edge.gallery.customtasks.skydive.views

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.automirrored.rounded.StopScreenShare
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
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
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDiveCommandRun
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDivePhase
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDiveStepLog
import com.google.ai.edge.gallery.customtasks.skydive.models.SkyDiveUiState
import com.google.ai.edge.gallery.customtasks.skydive.services.SkyDiveForegroundService
import com.google.ai.edge.gallery.customtasks.skydive.viewmodels.SkyDiveViewModel
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.getLanguageName
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.speechEngineStatusDotColor
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toLocale
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode

@Composable
fun SkyDiveScreen(
  bottomPadding: Dp,
  uiState: SkyDiveUiState,
  viewModel: SkyDiveViewModel,
  onChooseAiModel: () -> Unit,
  onChooseAsrModel: () -> Unit,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current

  var pendingStartOverlayAfterPerm by remember { mutableStateOf(false) }
  var pendingScreenShareAfterPerm by remember { mutableStateOf(false) }
  var showAccessibilityPromptDialog by remember { mutableStateOf(false) }
  var showAiModelDropdown by remember { mutableStateOf(false) }
  var showAsrLangDropdown by remember { mutableStateOf(false) }

  val screenShareLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val data = result.data
      if (result.resultCode == Activity.RESULT_OK && data != null) {
        SkyDiveForegroundService.startWithProjection(
          context = context,
          resultCode = result.resultCode,
          data = data,
        )
      }
    }

  fun launchMediaProjectionConsent() {
    val projectionManager =
      context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    screenShareLauncher.launch(projectionManager.createScreenCaptureIntent())
  }

  val overlayPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
      viewModel.refreshPermissions()
      val wantOverlay = pendingStartOverlayAfterPerm
      val wantScreenShare = pendingScreenShareAfterPerm
      pendingStartOverlayAfterPerm = false
      pendingScreenShareAfterPerm = false
      if (wantOverlay && Settings.canDrawOverlays(context)) {
        if (!viewModel.uiState.value.permissions.hasAccessibility) {
          showAccessibilityPromptDialog = true
        } else if (wantScreenShare) {
          launchMediaProjectionConsent()
        } else {
          SkyDiveForegroundService.startService(context)
        }
      }
    }

  val recordAudioPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      viewModel.refreshPermissions()
      if (granted && pendingStartOverlayAfterPerm) {
        if (!Settings.canDrawOverlays(context)) {
          overlayPermissionLauncher.launch(
            Intent(
              Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
              Uri.parse("package:${context.packageName}"),
            )
          )
        } else {
          val wantScreenShare = pendingScreenShareAfterPerm
          pendingStartOverlayAfterPerm = false
          pendingScreenShareAfterPerm = false
          if (!viewModel.uiState.value.permissions.hasAccessibility) {
            showAccessibilityPromptDialog = true
          } else if (wantScreenShare) {
            launchMediaProjectionConsent()
          } else {
            SkyDiveForegroundService.startService(context)
          }
        }
      } else {
        pendingStartOverlayAfterPerm = false
        pendingScreenShareAfterPerm = false
      }
    }

  fun startFloatingControlWithChecks(withScreenShare: Boolean = false) {
    viewModel.refreshPermissions()
    val hasMic =
      ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    if (!hasMic) {
      pendingStartOverlayAfterPerm = true
      pendingScreenShareAfterPerm = withScreenShare
      recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
      return
    }
    if (!Settings.canDrawOverlays(context)) {
      pendingStartOverlayAfterPerm = true
      pendingScreenShareAfterPerm = withScreenShare
      overlayPermissionLauncher.launch(
        Intent(
          Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
          Uri.parse("package:${context.packageName}"),
        )
      )
      return
    }
    if (!uiState.permissions.hasAccessibility) {
      showAccessibilityPromptDialog = true
      return
    }
    if (withScreenShare) {
      launchMediaProjectionConsent()
    } else {
      SkyDiveForegroundService.startService(context)
    }
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        viewModel.refreshPermissions()
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  if (showAccessibilityPromptDialog) {
    AlertDialog(
      onDismissRequest = { showAccessibilityPromptDialog = false },
      title = { Text(stringResource(R.string.skydive_perm_accessibility)) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(stringResource(R.string.skydive_accessibility_service_description))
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
              SkyDiveForegroundService.startService(context)
            }
          ) {
            Text(stringResource(R.string.skydive_recenter_floating_button))
          }
        }
      },
    )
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
    // 1. Primary Floating Window Control & Permissions Card
    item(key = "permissions_and_toggle") {
      Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.padding(14.dp),
        ) {
          Text(
            text = stringResource(R.string.skydive_permissions_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
          )

          PermissionChecklistRow(
            icon = Icons.Rounded.AccessibilityNew,
            title = stringResource(R.string.skydive_perm_accessibility),
            description = stringResource(R.string.skydive_perm_accessibility_desc),
            granted = uiState.permissions.hasAccessibility,
            onEnable = { openAccessibilitySettings(context) },
            secondaryActionLabel =
              if (!uiState.permissions.hasAccessibility) {
                stringResource(R.string.skydive_perm_open_app_info)
              } else {
                null
              },
            onSecondaryAction = { openAppInfoSettings(context) },
          )

          if (!uiState.permissions.hasAccessibility) {
            Text(
              text = stringResource(R.string.skydive_perm_restricted_hint),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }

          PermissionChecklistRow(
            icon = Icons.Rounded.Layers,
            title = stringResource(R.string.skydive_perm_overlay),
            description = stringResource(R.string.skydive_perm_overlay_desc),
            granted = uiState.permissions.hasOverlay,
            onEnable = {
              overlayPermissionLauncher.launch(
                Intent(
                  Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                  Uri.parse("package:${context.packageName}"),
                )
              )
            },
          )

          PermissionChecklistRow(
            icon = Icons.Rounded.Mic,
            title = stringResource(R.string.skydive_perm_mic),
            description = stringResource(R.string.skydive_perm_mic_desc),
            granted = uiState.permissions.hasRecordAudio,
            onEnable = { recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
          )

          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

          if (!uiState.isOverlayEnabled) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Button(
                onClick = { startFloatingControlWithChecks(withScreenShare = true) },
                modifier = Modifier.fillMaxWidth(),
              ) {
                Icon(
                  imageVector = Icons.AutoMirrored.Rounded.ScreenShare,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.skydive_enable_with_screen_button))
              }
              FilledTonalButton(
                onClick = { startFloatingControlWithChecks(withScreenShare = false) },
                modifier = Modifier.fillMaxWidth(),
              ) {
                Icon(
                  imageVector = Icons.Rounded.TouchApp,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.skydive_enable_floating_button))
              }
            }
          } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
              ) {
                FilledTonalButton(
                  onClick = { SkyDiveForegroundService.showOrRecenterOverlay(context) },
                  modifier = Modifier.weight(1f),
                ) {
                  Text(stringResource(R.string.skydive_recenter_floating_button))
                }
                OutlinedButton(
                  onClick = {
                    viewModel.disableFloatingOverlay()
                    SkyDiveForegroundService.stopService(context)
                  },
                  colors =
                    ButtonDefaults.outlinedButtonColors(
                      contentColor = MaterialTheme.colorScheme.error
                    ),
                  modifier = Modifier.weight(1f),
                ) {
                  Text(stringResource(R.string.skydive_disable_floating_button))
                }
              }

              if (uiState.isScreenShareActive) {
                OutlinedButton(
                  onClick = { viewModel.stopScreenShare() },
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
                  Text(stringResource(R.string.skydive_stop_screen_share_button))
                }
              } else {
                FilledTonalButton(
                  onClick = ::launchMediaProjectionConsent,
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ScreenShare,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(stringResource(R.string.skydive_share_screen_button))
                }
              }
            }
          }
        }
      }
    }

    // 2. Active AI & Voice ASR Models Card
    item(key = "models_card") {
      Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.padding(14.dp),
        ) {
          Text(
            text = stringResource(R.string.skydive_models_card_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
          )

          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Box(modifier = Modifier.weight(1f)) {
              Column {
                Text(
                  text = uiState.selectedAiModel?.displayName?.ifEmpty { uiState.selectedAiModel.name }
                    ?: "No AI model selected",
                  style = MaterialTheme.typography.bodyMedium,
                  fontWeight = FontWeight.Medium,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text =
                    if (uiState.isInitializingAiModel) "Initializing AI…"
                    else "On-device screen agent",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              DropdownMenu(
                expanded = showAiModelDropdown,
                onDismissRequest = { showAiModelDropdown = false },
              ) {
                uiState.availableAiModels.forEach { candidate ->
                  DropdownMenuItem(
                    text = { Text(candidate.displayName.ifEmpty { candidate.name }) },
                    onClick = {
                      showAiModelDropdown = false
                      viewModel.onSelectAiModel(candidate)
                    },
                  )
                }
              }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              if (uiState.availableAiModels.size > 1) {
                TextButton(onClick = { showAiModelDropdown = true }) {
                  Text("Switch")
                }
              }
              FilledTonalButton(
                onClick = onChooseAiModel,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
              ) {
                Text(stringResource(R.string.skydive_change_ai_model))
              }
            }
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.weight(1f),
            ) {
              Box(
                modifier =
                  Modifier.size(9.dp)
                    .clip(CircleShape)
                    .background(
                      speechEngineStatusDotColor(
                        uiState.asrReadiness,
                        MaterialTheme.colorScheme,
                      )
                    )
              )
              Column {
                Text(
                  text = uiState.asrModelName,
                  style = MaterialTheme.typography.bodyMedium,
                  fontWeight = FontWeight.Medium,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                if (
                  uiState.asrLanguageControlMode != AsrLanguageControlMode.AUTO_DETECT_ONLY &&
                    uiState.availableAsrLanguages.isNotEmpty()
                ) {
                  val selectedLangLabel =
                    if (AsrDefaults.isAutoDetectLanguageCode(uiState.asrLanguageCode)) {
                      "Auto-detect"
                    } else {
                      uiState.availableAsrLanguages
                        .firstOrNull {
                          it.toLocale().toLanguageTag().equals(uiState.asrLanguageCode, true)
                        }
                        ?.let { getLanguageName(it) } ?: uiState.asrLanguageCode
                    }
                  Box {
                    TextButton(
                      onClick = { showAsrLangDropdown = true },
                      contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                      modifier = Modifier.height(26.dp),
                    ) {
                      Text(
                        text = "Language: $selectedLangLabel ▾",
                        style = MaterialTheme.typography.labelSmall,
                      )
                    }
                    DropdownMenu(
                      expanded = showAsrLangDropdown,
                      onDismissRequest = { showAsrLangDropdown = false },
                    ) {
                      if (uiState.asrLanguageControlMode == AsrLanguageControlMode.AUTO_OR_FORCED) {
                        DropdownMenuItem(
                          text = { Text("Auto-detect") },
                          onClick = {
                            showAsrLangDropdown = false
                            viewModel.onAsrLanguageCodeSelected(AsrDefaults.AUTO_DETECT_LANGUAGE_CODE)
                          },
                        )
                      }
                      uiState.availableAsrLanguages.forEach { lang ->
                        DropdownMenuItem(
                          text = { Text(getLanguageName(lang)) },
                          onClick = {
                            showAsrLangDropdown = false
                            viewModel.onAsrLanguageCodeSelected(lang.toLocale().toLanguageTag())
                          },
                        )
                      }
                    }
                  }
                }
              }
            }
            FilledTonalButton(
              onClick = onChooseAsrModel,
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
              Text(stringResource(R.string.skydive_change_asr_model))
            }
          }

          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = "Auto-run voice command on speech pause",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.weight(1f),
            )
            Switch(
              checked = uiState.autoSendOnPause,
              onCheckedChange = { viewModel.toggleAutoSendOnPause(it) },
            )
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

          val aiSupportsImage = uiState.selectedAiModel?.supportImage == true
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
              Text(
                text = stringResource(R.string.skydive_visual_vision_toggle),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
              )
              Text(
                text =
                  stringResource(
                    if (aiSupportsImage) R.string.skydive_visual_vision_desc_supported
                    else R.string.skydive_visual_vision_desc_text_only
                  ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Switch(
              checked = uiState.isVisualVisionEnabled,
              onCheckedChange = { viewModel.toggleVisualVision(it) },
            )
          }

          val previewBitmap = uiState.latestScreenPreview
          if (previewBitmap != null && !previewBitmap.isRecycled) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              Text(
                text = stringResource(R.string.skydive_screen_preview_title),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Surface(
                color = Color.Black,
                shape = RoundedCornerShape(12.dp),
                border =
                  BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth(),
              ) {
                Image(
                  bitmap = previewBitmap.asImageBitmap(),
                  contentDescription = stringResource(R.string.skydive_screen_preview_title),
                  contentScale = ContentScale.Fit,
                  modifier = Modifier.fillMaxWidth().height(160.dp),
                )
              }
            }
          }
        }
      }
    }

    // 3. In-App Command Console & Live Step Progress
    item(key = "command_console") {
      Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.padding(14.dp),
        ) {
          Text(
            text = stringResource(R.string.skydive_command_section_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
          )

          OutlinedTextField(
            value = uiState.commandDraft,
            onValueChange = { viewModel.updateCommandDraft(it) },
            placeholder = {
              Text(
                text = stringResource(R.string.skydive_command_hint),
                style = MaterialTheme.typography.bodySmall,
              )
            },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth(),
          )

          AnimatedVisibility(visible = uiState.isListening) {
            LinearProgressIndicator(
              progress = { uiState.audioLevel.coerceIn(0.05f, 1f) },
              modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
            )
          }

          Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            FilledTonalButton(
              onClick = {
                val hasMic =
                  ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                if (!hasMic) {
                  recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                  viewModel.toggleVoiceCommand()
                }
              },
              modifier = Modifier.weight(1f),
            ) {
              Icon(
                imageVector = if (uiState.isListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                stringResource(
                  if (uiState.isListening) R.string.skydive_stop_mic_button
                  else R.string.skydive_speak_button
                )
              )
            }

            if (uiState.isExecuting) {
              Button(
                onClick = { viewModel.stopExecution() },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.weight(1f),
              ) {
                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.skydive_stop_ai_button))
              }
            } else {
              Button(
                onClick = { viewModel.submitCommand(uiState.commandDraft) },
                enabled = uiState.commandDraft.isNotBlank(),
                modifier = Modifier.weight(1f),
              ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.skydive_send_button))
              }
            }
          }

          Text(
            text = stringResource(R.string.skydive_examples_label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          val examples =
            remember {
              listOf(
                "Open the YouTube app and search AI Dance",
                "Play 2048: swipe in any direction to score",
                "Open Settings and check Wi-Fi",
                "Open Chrome and search weather today",
              )
            }
          Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          ) {
            examples.forEach { example ->
              AssistChip(
                onClick = { viewModel.updateCommandDraft(example) },
                label = { Text(example, maxLines = 1) },
              )
            }
          }

          if (uiState.statusMessage.isNotBlank() || uiState.liveStepLogs.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            if (uiState.statusMessage.isNotBlank()) {
              Text(
                text = uiState.statusMessage,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color =
                  when (uiState.phase) {
                    SkyDivePhase.ERROR -> MaterialTheme.colorScheme.error
                    SkyDivePhase.COMPLETED -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurface
                  },
              )
            }
            uiState.liveStepLogs.forEach { step ->
              StepLogRow(step)
            }
          }
        }
      }
    }

    // 4. Command History Section
    item(key = "history_header") {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = stringResource(R.string.skydive_history_label),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
        )
        if (uiState.historyRuns.isNotEmpty()) {
          TextButton(onClick = { viewModel.clearHistory() }) {
            Text(stringResource(R.string.skydive_clear_history))
          }
        }
      }
    }

    if (uiState.historyRuns.isEmpty()) {
      item(key = "empty_history") {
        Text(
          text = stringResource(R.string.skydive_empty_history),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(vertical = 8.dp),
        )
      }
    } else {
      items(uiState.historyRuns, key = { it.id }) { run ->
        HistoryRunCard(run)
      }
    }
  }
}

@Composable
private fun PermissionChecklistRow(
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
      imageVector = if (granted) Icons.Rounded.CheckCircle else icon,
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
    if (granted) {
      Surface(
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
        shape = RoundedCornerShape(999.dp),
      ) {
        Text(
          text = stringResource(R.string.skydive_perm_granted),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.primary,
          fontWeight = FontWeight.Medium,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
      }
    } else {
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (secondaryActionLabel != null && onSecondaryAction != null) {
          TextButton(
            onClick = onSecondaryAction,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
          ) {
            Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(secondaryActionLabel)
          }
        }
        FilledTonalButton(
          onClick = onEnable,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        ) {
          Text(stringResource(R.string.skydive_perm_grant))
        }
      }
    }
  }
}

@Composable
private fun StepLogRow(step: SkyDiveStepLog) {
  Row(
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Text(
      text = "${step.stepNumber}.",
      style = MaterialTheme.typography.labelSmall,
      color =
        if (step.success) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.error,
      fontWeight = FontWeight.Bold,
    )
    Text(
      text = "${step.actionLabel} — ${step.detail}",
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

@Composable
private fun HistoryRunCard(run: SkyDiveCommandRun) {
  var expanded by remember { mutableStateOf(false) }
  Surface(
    onClick = { expanded = !expanded },
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    shape = RoundedCornerShape(14.dp),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(4.dp),
      modifier = Modifier.padding(12.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = run.command,
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.Medium,
          modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = if (run.isSuccess) "Done" else "Stopped",
          style = MaterialTheme.typography.labelSmall,
          color =
            if (run.isSuccess) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.error,
        )
      }
      Text(
        text = run.statusSummary,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      AnimatedVisibility(visible = expanded && run.steps.isNotEmpty()) {
        Column(
          verticalArrangement = Arrangement.spacedBy(3.dp),
          modifier = Modifier.padding(top = 4.dp),
        ) {
          run.steps.forEach { step ->
            StepLogRow(step)
          }
        }
      }
    }
  }
}

private fun openAccessibilitySettings(context: Context) {
  val intent =
    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
  runCatching { context.startActivity(intent) }
}

private fun openAppInfoSettings(context: Context) {
  val intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
      data = Uri.parse("package:${context.packageName}")
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
  runCatching { context.startActivity(intent) }
}
