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

package com.google.ai.edge.gallery.customtasks.livecaption.views

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionEntry
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistoryFormatter
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistorySession
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVoiceClipRecorder
import com.google.ai.edge.gallery.ui.common.SideSheetDialog
import com.google.ai.edge.gallery.ui.common.chat.AudioPlaybackPanel

/**
 * Side sheet listing auto-saved Audio Live Caption sessions and opening any selected session in a
 * full-page viewer with transcribed texts, translations, and per-entry captured audio playback.
 */
@Composable
fun LiveCaptionHistorySheet(
  sessions: List<LiveCaptionHistorySession>,
  loadAudio: suspend (String?) -> ByteArray?,
  onDeleteSession: (String) -> Unit,
  onClearAll: () -> Unit,
  onDismiss: () -> Unit,
) {
  var selectedSessionId by remember { mutableStateOf<String?>(null) }
  var showClearConfirm by remember { mutableStateOf(false) }

  val selectedSession =
    remember(sessions, selectedSessionId) {
      selectedSessionId?.let { id -> sessions.firstOrNull { it.sessionId == id } }
    }

  SideSheetDialog(onDismissed = onDismiss) { dismissWithAnim ->
    Surface(
      color = MaterialTheme.colorScheme.surface,
      modifier = Modifier.fillMaxSize(),
    ) {
      Column(
        modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
      ) {
        LiveCaptionHistoryListHeader(
          hasSessions = sessions.isNotEmpty(),
          onRequestClearAll = { showClearConfirm = true },
          onClose = dismissWithAnim,
        )
        HorizontalDivider()
        if (sessions.isEmpty()) {
          LiveCaptionHistoryEmptyState(modifier = Modifier.fillMaxSize())
        } else {
          LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
          ) {
            items(sessions, key = { it.sessionId }) { session ->
              LiveCaptionHistorySessionRow(
                session = session,
                onClick = { selectedSessionId = session.sessionId },
                onDelete = {
                  if (selectedSessionId == session.sessionId) {
                    selectedSessionId = null
                  }
                  onDeleteSession(session.sessionId)
                },
              )
            }
          }
        }
      }
    }
  }

  if (selectedSession != null) {
    LiveCaptionHistoryDetailDialog(
      session = selectedSession,
      loadAudio = loadAudio,
      onDeleteSession = {
        val idToDelete = selectedSession.sessionId
        selectedSessionId = null
        onDeleteSession(idToDelete)
      },
      onDismissRequest = { selectedSessionId = null },
    )
  }

  if (showClearConfirm) {
    AlertDialog(
      onDismissRequest = { showClearConfirm = false },
      title = { Text(stringResource(R.string.livecaption_history_clear_confirm_title)) },
      text = { Text(stringResource(R.string.livecaption_history_clear_confirm_body)) },
      confirmButton = {
        TextButton(
          onClick = {
            showClearConfirm = false
            selectedSessionId = null
            onClearAll()
          }
        ) {
          Text(
            text = stringResource(R.string.livecaption_history_clear_all),
            color = MaterialTheme.colorScheme.error,
          )
        }
      },
      dismissButton = {
        TextButton(onClick = { showClearConfirm = false }) {
          Text(stringResource(android.R.string.cancel))
        }
      },
    )
  }
}

@Composable
private fun LiveCaptionHistoryListHeader(
  hasSessions: Boolean,
  onRequestClearAll: () -> Unit,
  onClose: () -> Unit,
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
  ) {
    Icon(
      imageVector = Icons.Rounded.History,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.primary,
      modifier = Modifier.size(22.dp),
    )
    Spacer(modifier = Modifier.size(10.dp))
    Text(
      text = stringResource(R.string.livecaption_history_title),
      style = MaterialTheme.typography.titleLarge,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier.weight(1f),
    )
    if (hasSessions) {
      TextButton(onClick = onRequestClearAll) {
        Text(
          text = stringResource(R.string.livecaption_history_clear_all),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.error,
        )
      }
    }
    IconButton(onClick = onClose) {
      Icon(
        imageVector = Icons.Rounded.Close,
        contentDescription = stringResource(android.R.string.cancel),
      )
    }
  }
}

@Composable
private fun LiveCaptionHistorySessionRow(
  session: LiveCaptionHistorySession,
  onClick: () -> Unit,
  onDelete: () -> Unit,
) {
  val formattedStartTime =
    remember(session.startTimestampMs) {
      LiveCaptionHistoryFormatter.formatSessionStartTimestamp(session.startTimestampMs)
    }
  val titleText =
    session.title.ifBlank { stringResource(R.string.livecaption_history_untitled) }
  val hasAudio =
    remember(session.entries) { session.entries.any { !it.audioFilePath.isNullOrBlank() } }

  Surface(
    shape = RoundedCornerShape(16.dp),
    color =
      if (session.isActiveSession) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
      } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
      },
    border =
      BorderStroke(
        width = 1.dp,
        color =
          if (session.isActiveSession) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
          } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
          },
      ),
    modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
    ) {
      Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.weight(1f),
      ) {
        Text(
          text = titleText,
          style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp),
          fontWeight = FontWeight.Medium,
          maxLines = 4,
          overflow = TextOverflow.Ellipsis,
        )
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          if (formattedStartTime.isNotBlank()) {
            Text(
              text = formattedStartTime,
              style =
                MaterialTheme.typography.labelMedium.copy(
                  fontFeatureSettings = "tnum",
                ),
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Text(
            text = "• ${stringResource(R.string.livecaption_history_turns_count, session.entryCount)}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (hasAudio) {
            Icon(
              imageVector = Icons.Rounded.GraphicEq,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
              modifier = Modifier.size(14.dp),
            )
          }
        }
      }
      IconButton(
        onClick = onDelete,
        modifier = Modifier.size(36.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.DeleteOutline,
          contentDescription = stringResource(R.string.livecaption_history_delete_cd),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(18.dp),
        )
      }
      Icon(
        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun LiveCaptionHistoryDetailDialog(
  session: LiveCaptionHistorySession,
  loadAudio: suspend (String?) -> ByteArray?,
  onDeleteSession: () -> Unit,
  onDismissRequest: () -> Unit,
) {
  var showDeleteConfirm by remember { mutableStateOf(false) }

  val formattedStartTime =
    remember(session.startTimestampMs) {
      LiveCaptionHistoryFormatter.formatSessionStartTimestamp(session.startTimestampMs)
    }

  Dialog(
    onDismissRequest = onDismissRequest,
    properties =
      DialogProperties(
        usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false,
      ),
  ) {
    Surface(
      modifier = Modifier.fillMaxSize(),
      color = MaterialTheme.colorScheme.background,
    ) {
      Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Surface(
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          tonalElevation = 1.dp,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            IconButton(onClick = onDismissRequest) {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.livecaption_history_back_cd),
              )
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
              Text(
                text =
                  session.title.ifBlank { stringResource(R.string.livecaption_history_untitled) },
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
              )
              Spacer(modifier = Modifier.height(2.dp))
              Text(
                text =
                  buildString {
                    if (formattedStartTime.isNotBlank()) {
                      append(formattedStartTime)
                      append(" • ")
                    }
                    append(stringResource(R.string.livecaption_history_turns_count, session.entryCount))
                  },
                style =
                  MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            IconButton(onClick = { showDeleteConfirm = true }) {
              Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = stringResource(R.string.livecaption_history_delete_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
          modifier = Modifier.weight(1f).fillMaxWidth(),
          contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
          items(items = session.entries, key = { it.id }) { entry ->
            LiveCaptionHistoryEntryCard(
              entry = entry,
              loadAudio = loadAudio,
            )
          }
        }
      }
    }
  }

  if (showDeleteConfirm) {
    AlertDialog(
      onDismissRequest = { showDeleteConfirm = false },
      title = { Text(stringResource(R.string.delete)) },
      text = { Text(stringResource(R.string.livechat_history_delete_confirm)) },
      confirmButton = {
        TextButton(
          onClick = {
            showDeleteConfirm = false
            onDeleteSession()
          }
        ) {
          Text(
            text = stringResource(R.string.delete),
            color = MaterialTheme.colorScheme.error,
          )
        }
      },
      dismissButton = {
        TextButton(onClick = { showDeleteConfirm = false }) {
          Text(stringResource(android.R.string.cancel))
        }
      },
    )
  }
}

@Composable
private fun LiveCaptionHistoryEntryCard(
  entry: LiveCaptionEntry,
  loadAudio: suspend (String?) -> ByteArray?,
) {
  val hasTranslation = entry.translatedText.isNotBlank()
  val recordedAudio by
    produceState<ByteArray?>(
      initialValue = null,
      key1 = entry.id,
      key2 = entry.audioFilePath,
    ) {
      if (!entry.audioFilePath.isNullOrBlank()) {
        value = loadAudio(entry.audioFilePath)
      }
    }

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.fillMaxWidth().padding(16.dp),
    ) {
      val pcmAudio = recordedAudio
      if (pcmAudio != null && pcmAudio.size >= 2) {
        AudioPlaybackPanel(
          audioData = pcmAudio,
          sampleRate =
            entry.audioSampleRateHz.takeIf { it > 0 }
              ?: LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
          isRecording = false,
          modifier = Modifier.fillMaxWidth(),
        )
      }

      if (entry.sourceText.isNotBlank()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = stringResource(R.string.livecaption_history_original_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          SelectionContainer {
            Text(
              text = entry.sourceText,
              style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
        }
      }

      if (hasTranslation) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = stringResource(R.string.livecaption_history_translated_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
          )
          SelectionContainer {
            Text(
              text = entry.translatedText,
              style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun LiveCaptionHistoryEmptyState(modifier: Modifier = Modifier) {
  Box(
    contentAlignment = Alignment.Center,
    modifier = modifier.padding(32.dp),
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.ClosedCaption,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.size(44.dp),
      )
      Text(
        text = stringResource(R.string.livecaption_history_empty),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )
    }
  }
}
