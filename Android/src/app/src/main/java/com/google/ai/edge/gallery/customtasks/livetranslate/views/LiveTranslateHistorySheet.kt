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

package com.google.ai.edge.gallery.customtasks.livetranslate.views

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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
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
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistoryEntry
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistorySession
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.getLanguageName
import com.google.ai.edge.gallery.ui.common.SideSheetDialog

@Composable
fun LiveTranslateHistorySheet(
  sessions: List<LiveTranslateHistorySession>,
  onNewSession: () -> Unit,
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
        if (selectedSession == null) {
          LiveTranslateHistoryListHeader(
            hasSessions = sessions.isNotEmpty(),
            onNewSession = {
              onNewSession()
              dismissWithAnim()
            },
            onRequestClearAll = { showClearConfirm = true },
            onClose = dismissWithAnim,
          )
          HorizontalDivider()
          if (sessions.isEmpty()) {
            LiveTranslateHistoryEmptyState(modifier = Modifier.fillMaxSize())
          } else {
            LazyColumn(
              contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.weight(1f),
            ) {
              items(sessions, key = { it.sessionId }) { session ->
                LiveTranslateHistorySessionRow(
                  session = session,
                  onClick = { selectedSessionId = session.sessionId },
                  onDelete = { onDeleteSession(session.sessionId) },
                )
              }
            }
          }
        } else {
          LiveTranslateHistoryDetailHeader(
            session = selectedSession,
            onBack = { selectedSessionId = null },
            onDelete = {
              val idToDelete = selectedSession.sessionId
              selectedSessionId = null
              onDeleteSession(idToDelete)
            },
            onClose = dismissWithAnim,
          )
          HorizontalDivider()
          LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f),
          ) {
            items(selectedSession.entries, key = { it.id }) { entry ->
              LiveTranslateHistoryEntryCard(entry = entry)
            }
          }
        }
      }
    }
  }

  if (showClearConfirm) {
    AlertDialog(
      onDismissRequest = { showClearConfirm = false },
      title = { Text(stringResource(R.string.livetranslate_history_clear_confirm_title)) },
      text = { Text(stringResource(R.string.livetranslate_history_clear_confirm_body)) },
      confirmButton = {
        TextButton(
          onClick = {
            showClearConfirm = false
            selectedSessionId = null
            onClearAll()
          }
        ) {
          Text(
            text = stringResource(R.string.livetranslate_history_clear_all),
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
private fun LiveTranslateHistoryListHeader(
  hasSessions: Boolean,
  onNewSession: () -> Unit,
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
      text = stringResource(R.string.livetranslate_history_title),
      style = MaterialTheme.typography.titleLarge,
      fontWeight = FontWeight.SemiBold,
      modifier = Modifier.weight(1f),
    )
    FilledTonalButton(
      onClick = onNewSession,
      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
      modifier = Modifier.height(34.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.Add,
        contentDescription = null,
        modifier = Modifier.size(16.dp),
      )
      Spacer(modifier = Modifier.size(4.dp))
      Text(
        text = stringResource(R.string.livetranslate_history_new_session),
        style = MaterialTheme.typography.labelMedium,
      )
    }
    if (hasSessions) {
      TextButton(onClick = onRequestClearAll) {
        Text(
          text = stringResource(R.string.livetranslate_history_clear_all),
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
private fun LiveTranslateHistoryDetailHeader(
  session: LiveTranslateHistorySession,
  onBack: () -> Unit,
  onDelete: () -> Unit,
  onClose: () -> Unit,
) {
  val formattedStartTime =
    remember(session.startTimestampMs) {
      LiveTranslateLanguageHelper.formatSessionStartTimestamp(session.startTimestampMs)
    }
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
  ) {
    IconButton(onClick = onBack) {
      Icon(
        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
        contentDescription = stringResource(R.string.livetranslate_history_back_cd),
      )
    }
    Column(modifier = Modifier.weight(1f)) {
      if (formattedStartTime.isNotBlank()) {
        Text(
          text = formattedStartTime,
          style =
            MaterialTheme.typography.titleSmall.copy(
              fontWeight = FontWeight.SemiBold,
              fontFeatureSettings = "tnum",
            ),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Text(
        text = stringResource(R.string.livetranslate_history_turns_count, session.entryCount),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    IconButton(onClick = onDelete) {
      Icon(
        imageVector = Icons.Rounded.DeleteOutline,
        contentDescription = stringResource(R.string.livetranslate_history_delete_cd),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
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
private fun LiveTranslateHistorySessionRow(
  session: LiveTranslateHistorySession,
  onClick: () -> Unit,
  onDelete: () -> Unit,
) {
  val formattedStartTime =
    remember(session.startTimestampMs) {
      LiveTranslateLanguageHelper.formatSessionStartTimestamp(session.startTimestampMs)
    }
  val titleText =
    session.title.ifBlank { stringResource(R.string.livetranslate_history_untitled) }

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
      verticalAlignment = Alignment.Top,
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
            text = "• ${stringResource(R.string.livetranslate_history_turns_count, session.entryCount)}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
      IconButton(
        onClick = onDelete,
        modifier = Modifier.size(36.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.DeleteOutline,
          contentDescription = stringResource(R.string.livetranslate_history_delete_cd),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(18.dp),
        )
      }
    }
  }
}

@Composable
private fun LiveTranslateHistoryEntryCard(entry: LiveTranslateHistoryEntry) {
  val sourceName = getLanguageName(entry.sourceLanguage)
  val targetName = getLanguageName(entry.targetLanguage)
  val hasTranslation = entry.translatedText.isNotBlank()

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.fillMaxWidth().padding(14.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(
          imageVector = if (hasTranslation) Icons.Rounded.Translate else Icons.Rounded.Subtitles,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(15.dp),
        )
        Text(
          text =
            if (hasTranslation) {
              "$sourceName → $targetName"
            } else {
              stringResource(R.string.livetranslate_transcribe_header, sourceName)
            },
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.primary,
          fontWeight = FontWeight.SemiBold,
        )
      }

      if (entry.sourceText.isNotBlank()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = stringResource(R.string.livetranslate_history_original_label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          SelectionContainer {
            Text(
              text = entry.sourceText,
              style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp),
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
        }
      }

      if (hasTranslation) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = stringResource(R.string.livetranslate_history_translated_label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
          )
          SelectionContainer {
            Text(
              text = entry.translatedText,
              style =
                MaterialTheme.typography.titleMedium.copy(
                  lineHeight = 24.sp,
                  fontWeight = FontWeight.Medium,
                ),
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun LiveTranslateHistoryEmptyState(modifier: Modifier = Modifier) {
  Box(
    contentAlignment = Alignment.Center,
    modifier = modifier.padding(28.dp),
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.History,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        modifier = Modifier.size(44.dp),
      )
      Text(
        text = stringResource(R.string.livetranslate_history_empty),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )
    }
  }
}
