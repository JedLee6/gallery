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

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Translate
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
import androidx.compose.runtime.DisposableEffect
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
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVoiceClipRecorder
import com.google.ai.edge.gallery.customtasks.livechat.services.LIVE_TTS_SAMPLE_RATE_HZ
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistoryEntry
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateHistorySession
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.getLanguageName
import com.google.ai.edge.gallery.ui.common.SideSheetDialog
import com.google.ai.edge.gallery.ui.common.chat.AudioPlaybackPanel
import kotlinx.coroutines.launch

@Composable
fun LiveTranslateHistorySheet(
  sessions: List<LiveTranslateHistorySession>,
  replayingTurnId: String?,
  retranslatingEntryIds: Set<String> = emptySet(),
  isSpeakingTts: Boolean,
  loadAudio: suspend (String?) -> ByteArray?,
  onToggleTtsReplay: (LiveTranslateHistoryEntry) -> Unit,
  onStopTtsReplay: () -> Unit,
  onEditEntry: (sessionId: String, entryId: String, newSource: String, newTranslation: String) -> Unit = { _, _, _, _ -> },
  onRetranslateEntry: (sessionId: String, entry: LiveTranslateHistoryEntry, editedSource: String?) -> Boolean = { _, _, _ -> false },
  onNewSession: () -> Unit,
  onDeleteSession: (String) -> Unit,
  onClearAll: () -> Unit,
  onDismiss: () -> Unit,
) {
  var selectedSessionId by remember { mutableStateOf<String?>(null) }
  var showClearConfirm by remember { mutableStateOf(false) }
  var searchQuery by remember { mutableStateOf("") }

  val filteredSessions =
    remember(sessions, searchQuery) {
      LiveSessionExportHelper.filterLiveTranslateSessions(sessions, searchQuery)
    }

  val selectedSession =
    remember(sessions, selectedSessionId) {
      selectedSessionId?.let { id -> sessions.firstOrNull { it.sessionId == id } }
    }

  SideSheetDialog(
    onDismissed = {
      onStopTtsReplay()
      onDismiss()
    }
  ) { dismissWithAnim ->
    Surface(
      color = MaterialTheme.colorScheme.surface,
      modifier = Modifier.fillMaxSize(),
    ) {
      Column(
        modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
      ) {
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
        if (sessions.isNotEmpty()) {
          LiveHistorySearchBar(
            query = searchQuery,
            onQueryChanged = { searchQuery = it },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
          )
        }
        if (sessions.isEmpty()) {
          LiveTranslateHistoryEmptyState(modifier = Modifier.fillMaxSize())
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
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
          ) {
            items(filteredSessions, key = { it.sessionId }) { session ->
              LiveTranslateHistorySessionRow(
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
    LiveTranslateHistoryDetailDialog(
      session = selectedSession,
      replayingTurnId = replayingTurnId,
      retranslatingEntryIds = retranslatingEntryIds,
      isSpeakingTts = isSpeakingTts,
      loadAudio = loadAudio,
      onToggleTtsReplay = onToggleTtsReplay,
      onStopTtsReplay = onStopTtsReplay,
      onEditEntry = { entryId, newSrc, newTx ->
        onEditEntry(selectedSession.sessionId, entryId, newSrc, newTx)
      },
      onRetranslateEntry = { entry, editedSrc ->
        onRetranslateEntry(selectedSession.sessionId, entry, editedSrc)
      },
      onDeleteSession = {
        onStopTtsReplay()
        val idToDelete = selectedSession.sessionId
        selectedSessionId = null
        onDeleteSession(idToDelete)
      },
      onDismissRequest = {
        onStopTtsReplay()
        selectedSessionId = null
      },
    )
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
private fun LiveTranslateHistoryDetailDialog(
  session: LiveTranslateHistorySession,
  replayingTurnId: String?,
  retranslatingEntryIds: Set<String>,
  isSpeakingTts: Boolean,
  loadAudio: suspend (String?) -> ByteArray?,
  onToggleTtsReplay: (LiveTranslateHistoryEntry) -> Unit,
  onStopTtsReplay: () -> Unit,
  onEditEntry: (entryId: String, newSource: String, newTranslation: String) -> Unit,
  onRetranslateEntry: (entry: LiveTranslateHistoryEntry, editedSource: String?) -> Boolean,
  onDeleteSession: () -> Unit,
  onDismissRequest: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var showDeleteConfirm by remember { mutableStateOf(false) }
  var showSearchBar by remember { mutableStateOf(false) }
  var detailSearchQuery by remember { mutableStateOf("") }
  var editingEntry by remember { mutableStateOf<LiveTranslateHistoryEntry?>(null) }

  var showExportSheet by remember { mutableStateOf(false) }
  var exportFormat by remember { mutableStateOf(TranscriptExportFormat.SRT) }
  var exportMode by remember { mutableStateOf(SrtExportMode.BILINGUAL) }

  val filteredEntries =
    remember(session.entries, detailSearchQuery) {
      LiveSessionExportHelper.filterLiveTranslateEntries(session.entries, detailSearchQuery)
    }

  val exportSegments =
    remember(session) { LiveSessionExportHelper.toTranscriptSegments(session) }
  val exportSuggestedName =
    remember(session.title, exportFormat) {
      LiveSessionExportHelper.suggestedFileName(
        baseTitle = session.title.ifBlank { "live_translate" },
        format = exportFormat,
      )
    }
  val exportContent =
    remember(exportSegments, exportMode, exportFormat, exportSuggestedName) {
      LiveSessionExportHelper.formatSessionExport(
        segments = exportSegments,
        mode = exportMode,
        format = exportFormat,
        baseName = exportSuggestedName,
      )
    }

  val saveExportLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
      if (uri != null) {
        scope.launch {
          val ok = LiveSessionExportHelper.writeExportToUri(context, uri, exportContent)
          if (ok) {
            Toast.makeText(
                context,
                context.getString(R.string.audiotranscribe_srt_saved, exportSuggestedName),
                Toast.LENGTH_SHORT,
              )
              .show()
          }
        }
      }
    }

  DisposableEffect(session.sessionId) {
    onDispose { onStopTtsReplay() }
  }

  val formattedStartTime =
    remember(session.startTimestampMs) {
      LiveTranslateLanguageHelper.formatSessionStartTimestamp(session.startTimestampMs)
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
          Column(modifier = Modifier.fillMaxWidth()) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              IconButton(onClick = onDismissRequest) {
                Icon(
                  imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                  contentDescription = stringResource(R.string.livetranslate_history_back_cd),
                )
              }
              Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                  text =
                    session.title.ifBlank { stringResource(R.string.livetranslate_history_untitled) },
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
                      append(stringResource(R.string.livetranslate_history_turns_count, session.entryCount))
                    },
                  style =
                    MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              IconButton(
                onClick = {
                  showSearchBar = !showSearchBar
                  if (!showSearchBar) detailSearchQuery = ""
                }
              ) {
                Icon(
                  imageVector = Icons.Rounded.Search,
                  contentDescription = stringResource(R.string.history_search_placeholder),
                  tint =
                    if (showSearchBar) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              IconButton(
                onClick = { showExportSheet = true },
                enabled = session.entries.isNotEmpty(),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Download,
                  contentDescription = stringResource(R.string.history_export_cd),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              IconButton(onClick = { showDeleteConfirm = true }) {
                Icon(
                  imageVector = Icons.Rounded.DeleteOutline,
                  contentDescription = stringResource(R.string.livetranslate_history_delete_cd),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            if (showSearchBar) {
              LiveHistorySearchBar(
                query = detailSearchQuery,
                onQueryChanged = { detailSearchQuery = it },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
              )
            }
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (filteredEntries.isEmpty()) {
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
            items(items = filteredEntries, key = { it.id }) { entry ->
              LiveTranslateHistoryEntryCard(
                entry = entry,
                isReplayingTts = isSpeakingTts && replayingTurnId == entry.id,
                isRetranslating = entry.id in retranslatingEntryIds,
                loadAudio = loadAudio,
                onToggleTtsReplay = { onToggleTtsReplay(entry) },
                onEditClick = { editingEntry = entry },
                onRetranslateClick = {
                  val started = onRetranslateEntry(entry, null)
                  if (!started) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.history_retranslate_load_model_hint),
                        Toast.LENGTH_SHORT,
                      )
                      .show()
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
      canRetranslate = entry.sourceText.isNotBlank(),
      onSaveOnly = { editedSource, editedTx ->
        onEditEntry(entry.id, editedSource, editedTx)
        editingEntry = null
      },
      onSaveAndRetranslate = { editedSource ->
        val started = onRetranslateEntry(entry, editedSource)
        if (!started) {
          onEditEntry(entry.id, editedSource, entry.translatedText)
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
      suggestedFileName = exportSuggestedName,
      onExportFormatSelected = { exportFormat = it },
      onExportModeSelected = { exportMode = it },
      onSaveFile = { saveExportLauncher.launch(exportSuggestedName) },
      onCopy = {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText(exportSuggestedName, exportContent))
        Toast.makeText(
            context,
            context.getString(R.string.audiotranscribe_srt_copied),
            Toast.LENGTH_SHORT,
          )
          .show()
      },
      onShare = {
        scope.launch {
          val intent =
            LiveSessionExportHelper.createShareExportIntent(
              context = context,
              content = exportContent,
              fileName = exportSuggestedName,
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
            val chooser =
              Intent.createChooser(intent, context.getString(R.string.audiotranscribe_share_srt))
            runCatching { context.startActivity(chooser) }.onFailure {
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
  val hasAudio =
    remember(session.entries) {
      session.entries.any {
        !it.userAudioFilePath.isNullOrBlank() ||
          !it.translatedAudioFilePath.isNullOrBlank() ||
          it.translatedText.isNotBlank()
      }
    }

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
            text = "• ${stringResource(R.string.livetranslate_history_turns_count, session.entryCount)}",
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
          contentDescription = stringResource(R.string.livetranslate_history_delete_cd),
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
private fun LiveTranslateHistoryEntryCard(
  entry: LiveTranslateHistoryEntry,
  isReplayingTts: Boolean,
  isRetranslating: Boolean,
  loadAudio: suspend (String?) -> ByteArray?,
  onToggleTtsReplay: () -> Unit,
  onEditClick: () -> Unit,
  onRetranslateClick: () -> Unit,
) {
  val sourceName = getLanguageName(entry.sourceLanguage)
  val targetName = getLanguageName(entry.targetLanguage)
  val hasTranslation = entry.translatedText.isNotBlank()

  val userPcmAudio by
    produceState<ByteArray?>(
      initialValue = null,
      key1 = entry.id,
      key2 = entry.userAudioFilePath,
    ) {
      if (!entry.userAudioFilePath.isNullOrBlank()) {
        value = loadAudio(entry.userAudioFilePath)
      }
    }

  val aiPcmAudio by
    produceState<ByteArray?>(
      initialValue = null,
      key1 = entry.id,
      key2 = entry.translatedAudioFilePath,
    ) {
      if (!entry.translatedAudioFilePath.isNullOrBlank()) {
        value = loadAudio(entry.translatedAudioFilePath)
      }
    }

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(12.dp),
      modifier = Modifier.fillMaxWidth().padding(16.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(
          imageVector = if (hasTranslation) Icons.Rounded.Translate else Icons.Rounded.Subtitles,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(16.dp),
        )
        Text(
          text =
            if (hasTranslation) {
              "$sourceName → $targetName"
            } else {
              stringResource(R.string.livetranslate_transcribe_header, sourceName)
            },
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.weight(1f),
        )
        if (isRetranslating) {
          CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
        } else if (entry.sourceText.isNotBlank()) {
          IconButton(onClick = onRetranslateClick, modifier = Modifier.size(32.dp)) {
            Icon(
              imageVector = Icons.Rounded.Refresh,
              contentDescription = stringResource(R.string.livetranslate_retranslate_cd),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(18.dp),
            )
          }
        }
        IconButton(onClick = onEditClick, modifier = Modifier.size(32.dp)) {
          Icon(
            imageVector = Icons.Rounded.Edit,
            contentDescription = stringResource(R.string.livetranslate_edit_cd),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
          )
        }
      }

      if (entry.sourceText.isNotBlank() || userPcmAudio != null) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = stringResource(R.string.livetranslate_history_original_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          val recordedUserAudio = userPcmAudio
          if (recordedUserAudio != null && recordedUserAudio.size >= 2) {
            AudioPlaybackPanel(
              audioData = recordedUserAudio,
              sampleRate =
                entry.userAudioSampleRateHz.takeIf { it > 0 }
                  ?: LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
              isRecording = false,
              modifier = Modifier.fillMaxWidth(),
            )
          }
          if (entry.sourceText.isNotBlank()) {
            SelectionContainer {
              Text(
                text = entry.sourceText,
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }
      }

      if (hasTranslation || aiPcmAudio != null) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = stringResource(R.string.livetranslate_history_translated_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
          )
          val recordedAiAudio = aiPcmAudio
          if (recordedAiAudio != null && recordedAiAudio.size >= 2) {
            AudioPlaybackPanel(
              audioData = recordedAiAudio,
              sampleRate =
                entry.translatedAudioSampleRateHz.takeIf { it > 0 }
                  ?: LIVE_TTS_SAMPLE_RATE_HZ,
              isRecording = false,
              modifier = Modifier.fillMaxWidth(),
            )
          } else if (hasTranslation) {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
              modifier = Modifier.clickable(onClick = onToggleTtsReplay),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
              ) {
                Icon(
                  imageVector = if (isReplayingTts) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                  contentDescription =
                    stringResource(
                      if (isReplayingTts) R.string.livechat_history_stop_audio
                      else R.string.livechat_history_replay_audio
                    ),
                  tint = MaterialTheme.colorScheme.onPrimaryContainer,
                  modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                  text =
                    stringResource(
                      if (isReplayingTts) R.string.livechat_history_stop_audio
                      else R.string.livechat_history_replay_audio
                    ),
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
              }
            }
          }
          if (hasTranslation) {
            SelectionContainer {
              Text(
                text = entry.translatedText,
                style =
                  MaterialTheme.typography.titleMedium.copy(
                    fontSize = 19.sp,
                    lineHeight = 27.sp,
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
