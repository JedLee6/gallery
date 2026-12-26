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

package com.google.ai.edge.gallery.ui.modelmanager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AudioTranscribeHistorySession
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtFormatter
import com.google.ai.edge.gallery.customtasks.audiotranscribe.views.AudioTranscribeHistorySheet
import com.google.ai.edge.gallery.customtasks.livecaption.views.LiveCaptionHistorySheet
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatHistoryFormatter
import com.google.ai.edge.gallery.customtasks.livechat.views.LiveChatHistorySideSheet
import com.google.ai.edge.gallery.customtasks.livetranslate.views.LiveTranslateHistorySheet
import com.google.ai.edge.gallery.data.BuiltInTaskId
import kotlinx.coroutines.launch

/**
 * Displays the historical conversations sheet for [taskId] directly from persisted repositories,
 * remaining immediately responsive even before ASR, TTS, or LLM models are downloaded or loaded.
 */
@Composable
fun ModelSelectionHistoryHost(
  taskId: String,
  isOpen: Boolean,
  onDismiss: () -> Unit,
) {
  if (!isOpen || !supportsModelSelectionHistory(taskId)) return

  val historyViewModel: ModelSelectionHistoryViewModel = hiltViewModel()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  when (taskId) {
    BuiltInTaskId.LLM_LIVE_CHAT -> {
      val sessions by historyViewModel.liveChatSessions.collectAsStateWithLifecycle()
      LiveChatHistorySideSheet(
        sessions = sessions,
        replayingTurnId = null,
        loadImage = historyViewModel::loadLiveChatImage,
        loadAudio = historyViewModel::loadLiveChatAudio,
        onToggleTtsReplay = { _, _ ->
          Toast.makeText(
            context,
            context.getString(R.string.history_tts_replay_open_task_hint),
            Toast.LENGTH_SHORT,
          ).show()
        },
        onStopTtsReplay = {},
        onOpenDetailSession = {},
        onNewChatClicked = onDismiss,
        onDeleteSession = historyViewModel::deleteLiveChatSession,
        onDeleteAllSessions = historyViewModel::clearLiveChatSessions,
        onDismissRequest = onDismiss,
      )
    }

    BuiltInTaskId.LLM_AUDIO_TRANSCRIBE_TRANSLATION -> {
      val sessions by historyViewModel.audioTranscribeSessions.collectAsStateWithLifecycle()
      var detailSession by remember { mutableStateOf<AudioTranscribeHistorySession?>(null) }

      AudioTranscribeHistorySheet(
        sessions = sessions,
        activeSessionId = null,
        onSelectSession = { detailSession = it },
        onDeleteSession = { deletedId ->
          if (detailSession?.sessionId == deletedId) {
            detailSession = null
          }
          historyViewModel.deleteAudioTranscribeSession(deletedId)
        },
        onClearAll = {
          detailSession = null
          historyViewModel.clearAudioTranscribeSessions()
        },
        onDismiss = onDismiss,
      )

      detailSession?.let { selected ->
        AudioTranscribeHistoryDetailDialog(
          session = selected,
          onCopyAll = {
            val txt = historyViewModel.buildAudioTranscribeTextExport(selected)
            if (txt.isBlank()) {
              Toast.makeText(
                context,
                context.getString(R.string.audiotranscribe_no_export_content),
                Toast.LENGTH_SHORT,
              ).show()
            } else {
              val clipboard = context.getSystemService(ClipboardManager::class.java)
              clipboard?.setPrimaryClip(ClipData.newPlainText("transcript", txt))
              Toast.makeText(
                context,
                context.getString(R.string.audiotranscribe_srt_copied),
                Toast.LENGTH_SHORT,
              ).show()
            }
          },
          onShare = {
            scope.launch {
              val intent = historyViewModel.createAudioTranscribeShareIntent(selected)
              if (intent == null) {
                Toast.makeText(
                  context,
                  context.getString(R.string.audiotranscribe_no_export_content),
                  Toast.LENGTH_SHORT,
                ).show()
              } else {
                val chooser =
                  Intent.createChooser(
                    intent,
                    context.getString(R.string.audiotranscribe_share_srt),
                  ).apply { addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                runCatching { context.startActivity(chooser) }
                  .onFailure {
                    Toast.makeText(
                      context,
                      context.getString(R.string.audiotranscribe_share_failed),
                      Toast.LENGTH_SHORT,
                    ).show()
                  }
              }
            }
          },
          onDismiss = { detailSession = null },
        )
      }
    }

    BuiltInTaskId.LLM_LIVE_TRANSLATE -> {
      val sessions by historyViewModel.liveTranslateSessions.collectAsStateWithLifecycle()
      LiveTranslateHistorySheet(
        sessions = sessions,
        replayingTurnId = null,
        isSpeakingTts = false,
        loadAudio = historyViewModel::loadLiveTranslateAudio,
        onToggleTtsReplay = {
          Toast.makeText(
            context,
            context.getString(R.string.history_tts_replay_open_task_hint),
            Toast.LENGTH_SHORT,
          ).show()
        },
        onStopTtsReplay = {},
        onNewSession = onDismiss,
        onDeleteSession = historyViewModel::deleteLiveTranslateSession,
        onClearAll = historyViewModel::clearLiveTranslateSessions,
        onDismiss = onDismiss,
      )
    }

    BuiltInTaskId.LLM_LIVE_CAPTION -> {
      val sessions by historyViewModel.liveCaptionSessions.collectAsStateWithLifecycle()
      LiveCaptionHistorySheet(
        sessions = sessions,
        loadAudio = historyViewModel::loadLiveCaptionAudio,
        onDeleteSession = historyViewModel::deleteLiveCaptionSession,
        onClearAll = historyViewModel::clearLiveCaptionSessions,
        onDismiss = onDismiss,
      )
    }
  }
}

@Composable
private fun AudioTranscribeHistoryDetailDialog(
  session: AudioTranscribeHistorySession,
  onCopyAll: () -> Unit,
  onShare: () -> Unit,
  onDismiss: () -> Unit,
) {
  val title =
    session.title.ifBlank {
      session.audioName.ifBlank { stringResource(R.string.audiotranscribe_history_untitled) }
    }
  val timestamp =
    LiveChatHistoryFormatter.formatStartTimestamp(session.startTimestampMs)

  Dialog(
    onDismissRequest = onDismiss,
    properties =
      DialogProperties(
        dismissOnBackPress = true,
        dismissOnClickOutside = false,
        usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false,
      ),
  ) {
    Surface(
      color = MaterialTheme.colorScheme.surface,
      modifier = Modifier.fillMaxSize(),
    ) {
      Column(
        modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
          IconButton(onClick = onDismiss) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
              contentDescription = null,
            )
          }
          Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(
              text = title,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
            val subtitle =
              listOfNotNull(
                timestamp.takeIf { it.isNotBlank() },
                session.audioName.takeIf { it.isNotBlank() },
              ).joinToString(" • ")
            if (subtitle.isNotBlank()) {
              Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
          IconButton(onClick = onCopyAll) {
            Icon(
              imageVector = Icons.Rounded.ContentCopy,
              contentDescription = stringResource(R.string.audiotranscribe_copy_srt),
            )
          }
          IconButton(onClick = onShare) {
            Icon(
              imageVector = Icons.Rounded.Share,
              contentDescription = stringResource(R.string.audiotranscribe_share_srt),
            )
          }
        }
        HorizontalDivider()
        LazyColumn(
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier.weight(1f),
        ) {
          items(session.segments, key = { it.id }) { segment ->
            Surface(
              shape = RoundedCornerShape(14.dp),
              color = MaterialTheme.colorScheme.surfaceContainerLow,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(14.dp),
              ) {
                Text(
                  text =
                    "${SrtFormatter.formatUiTimestamp(segment.startMs)} – " +
                      "${SrtFormatter.formatUiTimestamp(segment.endMs)} • #${segment.index + 1}",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.primary,
                )
                if (segment.originalText.isNotBlank()) {
                  SelectionContainer {
                    Text(
                      text = segment.originalText,
                      style = MaterialTheme.typography.bodyLarge,
                      color = MaterialTheme.colorScheme.onSurface,
                    )
                  }
                }
                if (segment.translatedText.isNotBlank()) {
                  HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                  )
                  SelectionContainer {
                    Text(
                      text = segment.translatedText,
                      style = MaterialTheme.typography.bodyMedium,
                      color = MaterialTheme.colorScheme.primary,
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}
