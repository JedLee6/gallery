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

package com.google.ai.edge.gallery.customtasks.texttospeech.views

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TextToSpeechHistoryEntry
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TextToSpeechUiState
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TimedWordSpan
import com.google.ai.edge.gallery.ui.common.SideSheetDialog

@Composable
fun TextToSpeechHistorySheet(
  uiState: TextToSpeechUiState,
  onReplayToggle: (TextToSpeechHistoryEntry) -> Unit,
  onReplayFromStart: (TextToSpeechHistoryEntry) -> Unit,
  onSeekHistory: (TextToSpeechHistoryEntry, Long) -> Unit,
  onHistoryWordClicked: (TextToSpeechHistoryEntry, TimedWordSpan) -> Unit,
  onOpenInPlayer: (TextToSpeechHistoryEntry) -> Unit,
  onDeleteEntry: (String) -> Unit,
  onClearAll: () -> Unit,
  onDismissError: () -> Unit,
  onDismiss: () -> Unit,
) {
  var showClearConfirm by remember { mutableStateOf(false) }

  SideSheetDialog(onDismissed = onDismiss) { dismissWithAnim ->
    Surface(
      color = MaterialTheme.colorScheme.surface,
      modifier = Modifier.fillMaxSize(),
    ) {
      Column(
        modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier =
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.History,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp),
          )
          Spacer(modifier = Modifier.size(10.dp))
          Text(
            text = stringResource(R.string.tts_feature_history_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
          )
          if (uiState.historyEntries.isNotEmpty()) {
            TextButton(onClick = { showClearConfirm = true }) {
              Text(
                text = stringResource(R.string.tts_feature_history_clear_all),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
              )
            }
          }
          IconButton(onClick = dismissWithAnim) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = stringResource(android.R.string.cancel),
            )
          }
        }

        HorizontalDivider()

        uiState.errorMessage?.let { err ->
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
              Text(
                text = err,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
              )
              IconButton(onClick = onDismissError, modifier = Modifier.size(26.dp)) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onErrorContainer,
                  modifier = Modifier.size(16.dp),
                )
              }
            }
          }
        }

        if (uiState.historyEntries.isEmpty()) {
          Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize().padding(32.dp),
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.size(48.dp),
              )
              Text(
                text = stringResource(R.string.tts_feature_history_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
              )
            }
          }
        } else {
          LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
          ) {
            items(uiState.historyEntries, key = { it.id }) { entry ->
              val isReplayingThis = uiState.replayingHistoryId == entry.id
              val isPlayingThis = isReplayingThis && uiState.isHistoryPlaying
              val inlinePosMs =
                if (isReplayingThis) {
                  uiState.historyPlaybackPositionMs.coerceIn(0L, entry.durationMs.coerceAtLeast(0L))
                } else {
                  0L
                }
              val activeSpan = uiState.activeWordSpanForHistory(entry)

              TextToSpeechHistoryRow(
                entry = entry,
                isLoadedInMainPlayer = entry.id == uiState.activeHistoryId,
                isReplayingInline = isReplayingThis,
                isPlayingInline = isPlayingThis,
                inlinePositionMs = inlinePosMs,
                activeWordSpan = activeSpan,
                onReplayToggle = { onReplayToggle(entry) },
                onReplayFromStart = { onReplayFromStart(entry) },
                onSeekTo = { posMs -> onSeekHistory(entry, posMs) },
                onWordClicked = { span -> onHistoryWordClicked(entry, span) },
                onOpenInPlayer = { onOpenInPlayer(entry) },
                onDelete = { onDeleteEntry(entry.id) },
              )
            }
          }
        }
      }
    }
  }

  if (showClearConfirm) {
    AlertDialog(
      onDismissRequest = { showClearConfirm = false },
      title = { Text(stringResource(R.string.tts_feature_history_clear_confirm_title)) },
      text = { Text(stringResource(R.string.tts_feature_history_clear_confirm_body)) },
      confirmButton = {
        TextButton(
          onClick = {
            showClearConfirm = false
            onClearAll()
          }
        ) {
          Text(
            text = stringResource(R.string.tts_feature_history_clear_all),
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
private fun TextToSpeechHistoryRow(
  entry: TextToSpeechHistoryEntry,
  isLoadedInMainPlayer: Boolean,
  isReplayingInline: Boolean,
  isPlayingInline: Boolean,
  inlinePositionMs: Long,
  activeWordSpan: TimedWordSpan?,
  onReplayToggle: () -> Unit,
  onReplayFromStart: () -> Unit,
  onSeekTo: (Long) -> Unit,
  onWordClicked: (TimedWordSpan) -> Unit,
  onOpenInPlayer: () -> Unit,
  onDelete: () -> Unit,
) {
  val formattedTime =
    remember(entry.createdAtMs) {
      LiveTranslateLanguageHelper.formatSessionStartTimestamp(entry.createdAtMs)
    }
  val highlighted = isReplayingInline || isLoadedInMainPlayer

  Surface(
    shape = RoundedCornerShape(16.dp),
    color =
      if (highlighted) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
      } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
      },
    border =
      BorderStroke(
        width = 1.dp,
        color =
          if (highlighted) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
          } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
          },
      ),
    modifier =
      Modifier.fillMaxWidth().let { base ->
        if (isReplayingInline) base else base.clickable(onClick = onOpenInPlayer)
      },
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
    ) {
      Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          verticalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.weight(1f),
        ) {
          if (isReplayingInline) {
            AutoScrollingWordHighlightedText(
              sourceText = entry.sourceText,
              wordSpans = entry.wordSpans,
              activeWordSpan = activeWordSpan,
              onWordClicked = onWordClicked,
              modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp, max = 180.dp),
            )
          } else {
            Text(
              text = entry.sourceText,
              style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp),
              fontWeight = FontWeight.Medium,
              maxLines = 4,
              overflow = TextOverflow.Ellipsis,
            )
          }

          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.GraphicEq,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(14.dp),
            )
            Text(
              text = "${entry.modelDisplayName} • ${entry.languageTag} • ${entry.voiceLabel}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
          }

          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = formatTimeMs(entry.durationMs),
              style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (formattedTime.isNotBlank()) {
              Text(
                text = formattedTime,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            contentDescription = stringResource(R.string.tts_feature_history_delete_cd),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
          )
        }
      }

      if (isReplayingInline) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Slider(
            value = inlinePositionMs.toFloat(),
            onValueChange = { onSeekTo(it.toLong()) },
            valueRange = 0f..entry.durationMs.coerceAtLeast(1L).toFloat(),
            modifier = Modifier.fillMaxWidth(),
          )
          Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = formatTimeMs(inlinePositionMs),
              style = MaterialTheme.typography.labelSmall,
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
              text = stringResource(R.string.tts_feature_transcript_hint),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.padding(horizontal = 8.dp),
            )
            Text(
              text = formatTimeMs(entry.durationMs),
              style = MaterialTheme.typography.labelSmall,
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        FilledTonalButton(
          onClick = onReplayToggle,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        ) {
          Icon(
            imageVector = if (isPlayingInline) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(4.dp))
          Text(
            text =
              if (isPlayingInline) {
                stringResource(R.string.tts_feature_history_pause_inline)
              } else {
                stringResource(R.string.tts_feature_history_replay_inline)
              },
            style = MaterialTheme.typography.labelMedium,
          )
        }

        if (isReplayingInline) {
          IconButton(
            onClick = onReplayFromStart,
            modifier = Modifier.size(34.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.Replay,
              contentDescription = stringResource(R.string.tts_feature_history_replay_again_cd),
              modifier = Modifier.size(18.dp),
            )
          }
        }

        Spacer(modifier = Modifier.weight(1f))

        TextButton(
          onClick = onOpenInPlayer,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.OpenInNew,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
          )
          Spacer(modifier = Modifier.width(4.dp))
          Text(
            text = stringResource(R.string.tts_feature_history_open_player),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
          )
        }
      }
    }
  }
}
