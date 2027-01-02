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

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtExportMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptExportFormat
import com.google.ai.edge.gallery.customtasks.common.InlineEditTranslationDialog
import com.google.ai.edge.gallery.customtasks.common.LiveHistoryExportBottomSheet
import com.google.ai.edge.gallery.customtasks.common.LiveHistorySearchBar
import com.google.ai.edge.gallery.customtasks.common.LiveSessionExportHelper
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionEntry
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistoryFormatter
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistorySession
import com.google.ai.edge.gallery.customtasks.livecaption.models.LiveCaptionHistorySummaryState
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVoiceClipRecorder
import com.google.ai.edge.gallery.ui.common.SideSheetDialog
import com.google.ai.edge.gallery.ui.common.chat.AudioPlaybackPanel
import kotlinx.coroutines.launch

/**
 * Side sheet listing auto-saved Audio Live Caption sessions and opening any selected session in a
 * full-page viewer with transcribed texts, translations, and per-entry captured audio playback.
 */
@Composable
fun LiveCaptionHistorySheet(
  sessions: List<LiveCaptionHistorySession>,
  retranslatingEntryIds: Set<String> = emptySet(),
  summariesBySessionId: Map<String, LiveCaptionHistorySummaryState> = emptyMap(),
  loadAudio: suspend (String?) -> ByteArray?,
  onEditEntry: ((sessionId: String, entryId: String, newSource: String, newTranslation: String) -> Unit)? = null,
  onRetranslateEntry: ((sessionId: String, entry: LiveCaptionEntry, editedSource: String?) -> Boolean)? = null,
  onSummarizeSession: ((LiveCaptionHistorySession) -> Boolean)? = null,
  onDeleteSession: (String) -> Unit,
  onClearAll: () -> Unit,
  onDismiss: () -> Unit,
) {
  var selectedSessionId by remember { mutableStateOf<String?>(null) }
  var showClearConfirm by remember { mutableStateOf(false) }
  var searchQuery by remember { mutableStateOf("") }

  val filteredSessions =
    remember(sessions, searchQuery) {
      LiveSessionExportHelper.filterLiveCaptionSessions(sessions, searchQuery)
    }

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
        if (sessions.isNotEmpty()) {
          LiveHistorySearchBar(
            query = searchQuery,
            onQueryChanged = { searchQuery = it },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
          )
        }
        if (sessions.isEmpty()) {
          LiveCaptionHistoryEmptyState(modifier = Modifier.fillMaxSize())
        } else if (filteredSessions.isEmpty()) {
          Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
          ) {
            Text(
              text = stringResource(R.string.history_search_no_results),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        } else {
          LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
          ) {
            items(filteredSessions, key = { it.sessionId }) { session ->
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
      retranslatingEntryIds = retranslatingEntryIds,
      summaryState = summariesBySessionId[selectedSession.sessionId],
      loadAudio = loadAudio,
      onEditEntry = onEditEntry,
      onRetranslateEntry = onRetranslateEntry,
      onSummarizeSession = onSummarizeSession,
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
  retranslatingEntryIds: Set<String>,
  summaryState: LiveCaptionHistorySummaryState? = null,
  loadAudio: suspend (String?) -> ByteArray?,
  onEditEntry: ((sessionId: String, entryId: String, newSource: String, newTranslation: String) -> Unit)?,
  onRetranslateEntry: ((sessionId: String, entry: LiveCaptionEntry, editedSource: String?) -> Boolean)?,
  onSummarizeSession: ((LiveCaptionHistorySession) -> Boolean)?,
  onDeleteSession: () -> Unit,
  onDismissRequest: () -> Unit,
) {
  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()
  var showDeleteConfirm by remember { mutableStateOf(false) }
  var detailSearchQuery by remember { mutableStateOf("") }
  var editingEntry by remember { mutableStateOf<LiveCaptionEntry?>(null) }
  var showExportSheet by remember { mutableStateOf(false) }
  var exportFormat by remember { mutableStateOf(TranscriptExportFormat.TXT) }
  var exportMode by remember { mutableStateOf(SrtExportMode.BILINGUAL) }

  val filteredEntries =
    remember(session.entries, detailSearchQuery) {
      LiveSessionExportHelper.filterLiveCaptionEntries(session.entries, detailSearchQuery)
    }

  val exportSegments =
    remember(session.entries, session.startTimestampMs) {
      LiveSessionExportHelper.toTranscriptSegments(session)
    }
  val exportContent =
    remember(exportSegments, exportFormat, exportMode, session.title) {
      LiveSessionExportHelper.formatSessionExport(
        segments = exportSegments,
        mode = exportMode,
        format = exportFormat,
        baseName = session.title.ifBlank { "live_caption" },
      )
    }
  val exportSuggestedFileName =
    remember(session.title, exportFormat) {
      LiveSessionExportHelper.suggestedFileName(
        baseTitle = session.title.ifBlank { "live_caption" },
        format = exportFormat,
      )
    }

  val exportDocumentLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.CreateDocument(exportFormat.mimeType)
    ) { uri ->
      if (uri != null) {
        coroutineScope.launch {
          val ok = LiveSessionExportHelper.writeExportToUri(context, uri, exportContent)
          if (ok) {
            Toast.makeText(
                context,
                context.getString(R.string.audiotranscribe_srt_saved, exportSuggestedFileName),
                Toast.LENGTH_SHORT,
              )
              .show()
          }
        }
      }
    }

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
            if (onSummarizeSession != null) {
              IconButton(
                onClick = {
                  if (!onSummarizeSession(session)) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.livecaption_summary_no_model_hint),
                        Toast.LENGTH_SHORT,
                      )
                      .show()
                  }
                },
                enabled = exportSegments.isNotEmpty() && summaryState?.isGenerating != true,
              ) {
                if (summaryState?.isGenerating == true) {
                  CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                  )
                } else {
                  Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = stringResource(R.string.livecaption_summary_action),
                    tint = MaterialTheme.colorScheme.primary,
                  )
                }
              }
            }
            IconButton(
              onClick = { showExportSheet = true },
              enabled = exportSegments.isNotEmpty(),
            ) {
              Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = stringResource(R.string.history_export_cd),
                tint = MaterialTheme.colorScheme.primary,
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

        if (session.entries.isNotEmpty()) {
          LiveHistorySearchBar(
            query = detailSearchQuery,
            onQueryChanged = { detailSearchQuery = it },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
          )
        }

        if (session.entries.isNotEmpty() && filteredEntries.isEmpty()) {
          Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp),
          ) {
            Text(
              text = stringResource(R.string.history_search_no_results),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        } else {
          LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
          ) {
            if (exportSegments.isNotEmpty() && (onSummarizeSession != null || summaryState != null)) {
              item(key = "ai_summary_card") {
                LiveCaptionSessionSummaryCard(
                  summaryState = summaryState,
                  onSummarize = {
                    val started = onSummarizeSession?.invoke(session) == true
                    if (!started) {
                      Toast.makeText(
                          context,
                          context.getString(R.string.livecaption_summary_no_model_hint),
                          Toast.LENGTH_SHORT,
                        )
                        .show()
                    }
                  },
                  onCopySummary = { summaryText ->
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("summary", summaryText))
                    Toast.makeText(
                        context,
                        context.getString(R.string.livecaption_summary_copied),
                        Toast.LENGTH_SHORT,
                      )
                      .show()
                  },
                )
              }
            }
            items(items = filteredEntries, key = { it.id }) { entry ->
              LiveCaptionHistoryEntryCard(
                entry = entry,
                isRetranslating = entry.id in retranslatingEntryIds,
                loadAudio = loadAudio,
                onEditClick = onEditEntry?.let { { editingEntry = entry } },
                onRetranslateClick =
                  onRetranslateEntry?.let { handler ->
                    {
                      if (!handler(session.sessionId, entry, null)) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.history_retranslate_load_model_hint),
                            Toast.LENGTH_SHORT,
                          )
                          .show()
                      }
                    }
                  },
              )
            }
          }
        }
      }
    }
  }

  editingEntry?.let { entry ->
    InlineEditTranslationDialog(
      initialSourceText = entry.sourceText,
      initialTranslatedText = entry.translatedText,
      canRetranslate = onRetranslateEntry != null,
      onSaveOnly = { editedSource, editedTranslation ->
        onEditEntry?.invoke(session.sessionId, entry.id, editedSource, editedTranslation)
        editingEntry = null
      },
      onSaveAndRetranslate = { editedSource ->
        val started = onRetranslateEntry?.invoke(session.sessionId, entry, editedSource) == true
        if (!started) {
          onEditEntry?.invoke(session.sessionId, entry.id, editedSource, entry.translatedText)
          Toast.makeText(
              context,
              context.getString(R.string.history_retranslate_load_model_hint),
              Toast.LENGTH_SHORT,
            )
            .show()
        }
        editingEntry = null
      },
      onDismiss = { editingEntry = null },
    )
  }

  if (showExportSheet) {
    LiveHistoryExportBottomSheet(
      exportFormat = exportFormat,
      exportMode = exportMode,
      exportContent = exportContent,
      suggestedFileName = exportSuggestedFileName,
      onExportFormatSelected = { exportFormat = it },
      onExportModeSelected = { exportMode = it },
      onSaveFile = { exportDocumentLauncher.launch(exportSuggestedFileName) },
      onCopy = {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText(exportSuggestedFileName, exportContent))
        Toast.makeText(
            context,
            context.getString(R.string.audiotranscribe_srt_copied),
            Toast.LENGTH_SHORT,
          )
          .show()
      },
      onShare = {
        coroutineScope.launch {
          val intent =
            LiveSessionExportHelper.createShareExportIntent(
              context = context,
              content = exportContent,
              fileName = exportSuggestedFileName,
              format = exportFormat,
            )
          if (intent == null) {
            Toast.makeText(
                context,
                context.getString(R.string.audiotranscribe_no_export_content),
                Toast.LENGTH_SHORT,
              )
              .show()
          } else {
            runCatching {
              context.startActivity(
                Intent.createChooser(intent, context.getString(R.string.audiotranscribe_share_srt))
              )
            }.onFailure {
              Toast.makeText(
                  context,
                  context.getString(R.string.audiotranscribe_share_failed),
                  Toast.LENGTH_SHORT,
                )
                .show()
            }
          }
        }
      },
      onDismiss = { showExportSheet = false },
    )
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
private fun LiveCaptionSessionSummaryCard(
  summaryState: LiveCaptionHistorySummaryState?,
  onSummarize: () -> Unit,
  onCopySummary: (String) -> Unit,
) {
  var isExpanded by remember { mutableStateOf(true) }

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.fillMaxWidth().padding(14.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Icon(
          imageVector = Icons.Rounded.AutoAwesome,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.livecaption_summary_title),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
          )
          if (summaryState == null) {
            Text(
              text = stringResource(R.string.livecaption_summary_subtitle),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        when {
          summaryState == null -> {
            FilledTonalButton(
              onClick = onSummarize,
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
              Text(
                text = stringResource(R.string.livecaption_summary_action),
                style = MaterialTheme.typography.labelMedium,
              )
            }
          }
          summaryState.isGenerating -> {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
              Text(
                text = stringResource(R.string.livecaption_summary_generating),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
              )
            }
          }
          else -> {
            if (summaryState.summaryText.isNotBlank()) {
              IconButton(
                onClick = { onCopySummary(summaryState.summaryText) },
                modifier = Modifier.size(30.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.ContentCopy,
                  contentDescription = stringResource(R.string.livecaption_copy_button),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(17.dp),
                )
              }
            }
            IconButton(onClick = onSummarize, modifier = Modifier.size(30.dp)) {
              Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = stringResource(R.string.livecaption_summary_regenerate_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp),
              )
            }
            if (summaryState.summaryText.isNotBlank()) {
              IconButton(
                onClick = { isExpanded = !isExpanded },
                modifier = Modifier.size(30.dp),
              ) {
                Icon(
                  imageVector =
                    if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(18.dp),
                )
              }
            }
          }
        }
      }

      if (summaryState != null) {
        AnimatedVisibility(visible = isExpanded) {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (summaryState.summaryText.isNotBlank()) {
              SelectionContainer {
                Text(
                  text = summaryState.summaryText,
                  style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                  color = MaterialTheme.colorScheme.onSurface,
                )
              }
            } else if (!summaryState.errorMessage.isNullOrBlank()) {
              Text(
                text = summaryState.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun LiveCaptionHistoryEntryCard(
  entry: LiveCaptionEntry,
  isRetranslating: Boolean,
  loadAudio: suspend (String?) -> ByteArray?,
  onEditClick: (() -> Unit)?,
  onRetranslateClick: (() -> Unit)?,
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
      if (onEditClick != null || onRetranslateClick != null) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.End,
          modifier = Modifier.fillMaxWidth(),
        ) {
          if (onEditClick != null) {
            IconButton(onClick = onEditClick, modifier = Modifier.size(30.dp)) {
              Icon(
                imageVector = Icons.Rounded.Edit,
                contentDescription = stringResource(R.string.livetranslate_edit_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp),
              )
            }
          }
          if (onRetranslateClick != null) {
            IconButton(
              onClick = onRetranslateClick,
              enabled = !isRetranslating,
              modifier = Modifier.size(30.dp),
            ) {
              if (isRetranslating) {
                CircularProgressIndicator(
                  strokeWidth = 2.dp,
                  modifier = Modifier.size(15.dp),
                )
              } else {
                Icon(
                  imageVector = Icons.Rounded.Refresh,
                  contentDescription = stringResource(R.string.livetranslate_retranslate_cd),
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(17.dp),
                )
              }
            }
          }
        }
      }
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
