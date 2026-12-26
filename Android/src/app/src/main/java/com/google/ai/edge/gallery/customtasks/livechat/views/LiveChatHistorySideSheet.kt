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

package com.google.ai.edge.gallery.customtasks.livechat.views

import android.graphics.Bitmap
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
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatHistoryFormatter
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatHistorySession
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTurn
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatVoiceClipRecorder
import com.google.ai.edge.gallery.ui.common.SideSheetDialog
import com.google.ai.edge.gallery.ui.common.chat.AudioPlaybackPanel
import com.google.ai.edge.gallery.ui.common.chat.FullScreenImageViewerDialog
import com.google.ai.edge.gallery.ui.common.chat.MessageBubbleShape
import com.google.ai.edge.gallery.ui.theme.customColors

/**
 * Right-anchored slide-in side sheet displaying auto-saved and active Live Chat conversations,
 * opening any tapped conversation in a full-page viewer with text selection, audio replay, and
 * full-screen image review.
 */
@Composable
fun LiveChatHistorySideSheet(
  sessions: List<LiveChatHistorySession>,
  replayingTurnId: String?,
  loadImage: suspend (String?) -> Bitmap?,
  loadAudio: suspend (String?) -> ByteArray?,
  onToggleTtsReplay: (turnId: String, text: String) -> Unit,
  onStopTtsReplay: () -> Unit,
  onOpenDetailSession: () -> Unit,
  onNewChatClicked: () -> Unit,
  onDeleteSession: (String) -> Unit,
  onDeleteAllSessions: () -> Unit,
  onDismissRequest: () -> Unit,
) {
  var selectedSessionId by remember { mutableStateOf<String?>(null) }

  SideSheetDialog(
    onDismissed = {
      onStopTtsReplay()
      onDismissRequest()
    }
  ) { requestDismiss ->
    LiveChatHistorySideSheetContent(
      sessions = sessions,
      onSelectSession = { session ->
        onOpenDetailSession()
        selectedSessionId = session.sessionId
      },
      onNewChatClicked = onNewChatClicked,
      onDeleteSession = { deletedId ->
        if (selectedSessionId == deletedId) {
          selectedSessionId = null
        }
        onDeleteSession(deletedId)
      },
      onDeleteAllSessions = {
        selectedSessionId = null
        onDeleteAllSessions()
      },
      onDismissRequest = requestDismiss,
    )
  }

  val selectedSession =
    selectedSessionId?.let { id -> sessions.firstOrNull { it.sessionId == id } }
  if (selectedSession != null) {
    LiveChatHistoryDetailDialog(
      session = selectedSession,
      replayingTurnId = replayingTurnId,
      loadImage = loadImage,
      loadAudio = loadAudio,
      onToggleTtsReplay = onToggleTtsReplay,
      onStopTtsReplay = onStopTtsReplay,
      onDeleteSession = {
        onStopTtsReplay()
        onDeleteSession(selectedSession.sessionId)
        selectedSessionId = null
      },
      onDismissRequest = {
        onStopTtsReplay()
        selectedSessionId = null
      },
    )
  }
}

@Composable
private fun LiveChatHistorySideSheetContent(
  sessions: List<LiveChatHistorySession>,
  onSelectSession: (LiveChatHistorySession) -> Unit,
  onNewChatClicked: () -> Unit,
  onDeleteSession: (String) -> Unit,
  onDeleteAllSessions: () -> Unit,
  onDismissRequest: () -> Unit,
) {
  var pendingDeleteSessionId by remember { mutableStateOf<String?>(null) }
  var showClearAllDialog by remember { mutableStateOf(false) }

  Column(modifier = Modifier.fillMaxSize()) {
    Row(
      modifier =
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 20.dp, bottom = 14.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = stringResource(R.string.livechat_history_title),
          style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
          color = MaterialTheme.colorScheme.onSurface,
        )
      }
      if (sessions.isNotEmpty()) {
        TextButton(onClick = { showClearAllDialog = true }) {
          Text(stringResource(R.string.livechat_history_delete_all))
        }
      }
      IconButton(onClick = onDismissRequest) {
        Icon(
          imageVector = Icons.Rounded.Close,
          contentDescription = stringResource(R.string.close),
        )
      }
    }

    // "+ New chat" button matching ChatHistorySideSheet.
    Row(
      modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 14.dp),
      horizontalArrangement = Arrangement.Start,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Button(
        onClick = {
          onNewChatClicked()
          onDismissRequest()
        },
        colors =
          ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
          ),
      ) {
        Icon(Icons.Rounded.AddComment, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.size(8.dp))
        Text(stringResource(R.string.new_chat))
      }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    if (sessions.isEmpty()) {
      Box(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        contentAlignment = Alignment.Center,
      ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          Icon(
            imageVector = Icons.Rounded.History,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(44.dp),
          )
          Spacer(modifier = Modifier.height(12.dp))
          Text(
            text = stringResource(R.string.livechat_history_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    } else {
      LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        items(items = sessions, key = { it.sessionId }) { session ->
          LiveChatHistorySessionCard(
            session = session,
            formattedTime = LiveChatHistoryFormatter.formatStartTimestamp(session.timestampMs),
            onClick = { onSelectSession(session) },
            onDeleteClick = { pendingDeleteSessionId = session.sessionId },
          )
        }
      }
    }
  }

  pendingDeleteSessionId?.let { sessionId ->
    ConfirmDeleteDialog(
      title = stringResource(R.string.delete),
      body = stringResource(R.string.livechat_history_delete_confirm),
      onConfirm = {
        onDeleteSession(sessionId)
        pendingDeleteSessionId = null
      },
      onDismiss = { pendingDeleteSessionId = null },
    )
  }

  if (showClearAllDialog) {
    ConfirmDeleteDialog(
      title = stringResource(R.string.livechat_history_delete_all),
      body = stringResource(R.string.livechat_history_delete_all_confirm),
      onConfirm = {
        onDeleteAllSessions()
        showClearAllDialog = false
      },
      onDismiss = { showClearAllDialog = false },
    )
  }
}

@Composable
private fun ConfirmDeleteDialog(
  title: String,
  body: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(body) },
    confirmButton = {
      Button(onClick = onConfirm) {
        Text(stringResource(R.string.delete))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(R.string.cancel))
      }
    },
  )
}

@Composable
private fun LiveChatHistorySessionCard(
  session: LiveChatHistorySession,
  formattedTime: String,
  onClick: () -> Unit,
  onDeleteClick: () -> Unit,
) {
  val hasAudio =
    remember(session.turns) {
      session.turns.any { !it.audioFilePath.isNullOrBlank() || (!it.isUser && it.text.isNotBlank()) }
    }
  val hasImages =
    remember(session.turns) {
      session.turns.any {
        (it.attachedImage != null && !it.attachedImage.isRecycled) || !it.imageFilePath.isNullOrBlank()
      }
    }

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        if (session.isActiveSession) {
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.padding(bottom = 6.dp),
          ) {
            Text(
              text = stringResource(R.string.livechat_history_active_badge),
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
        }
        Text(
          text = session.title,
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 4,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text =
              buildString {
                if (formattedTime.isNotEmpty()) {
                  append(formattedTime)
                  append(" • ")
                }
                append(stringResource(R.string.livechat_history_turns_count, session.turns.size))
              },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (hasAudio) {
            Icon(
              imageVector = Icons.Rounded.GraphicEq,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
              modifier = Modifier.size(14.dp),
            )
          }
          if (hasImages) {
            Icon(
              imageVector = Icons.Outlined.Image,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
              modifier = Modifier.size(14.dp),
            )
          }
        }
      }
      IconButton(onClick = onDeleteClick) {
        Icon(
          imageVector = Icons.Outlined.Delete,
          contentDescription = stringResource(R.string.delete),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
private fun LiveChatHistoryDetailDialog(
  session: LiveChatHistorySession,
  replayingTurnId: String?,
  loadImage: suspend (String?) -> Bitmap?,
  loadAudio: suspend (String?) -> ByteArray?,
  onToggleTtsReplay: (turnId: String, text: String) -> Unit,
  onStopTtsReplay: () -> Unit,
  onDeleteSession: () -> Unit,
  onDismissRequest: () -> Unit,
) {
  val loadedImagesByTurnId = remember(session.sessionId) { mutableStateMapOf<String, Bitmap>() }
  var viewerImages by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
  var viewerInitialIndex by remember { mutableStateOf(0) }
  var showDeleteConfirm by remember { mutableStateOf(false) }

  DisposableEffect(session.sessionId) {
    onDispose { onStopTtsReplay() }
  }

  val formattedStartTime =
    remember(session.timestampMs) {
      LiveChatHistoryFormatter.formatStartTimestamp(session.timestampMs)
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
        // Full-page header bar.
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
                contentDescription = stringResource(R.string.livechat_history_back_cd),
              )
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
              Text(
                text = session.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
              )
              Spacer(modifier = Modifier.height(2.dp))
              Text(
                text =
                  buildString {
                    if (formattedStartTime.isNotEmpty()) {
                      append(formattedStartTime)
                      append(" • ")
                    }
                    append(stringResource(R.string.livechat_history_turns_count, session.turns.size))
                  },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            IconButton(onClick = { showDeleteConfirm = true }) {
              Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = stringResource(R.string.delete),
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
          items(items = session.turns, key = { it.id }) { turn ->
            LiveChatHistoryDetailTurnItem(
              turn = turn,
              isReplayingTts = replayingTurnId == turn.id,
              loadImage = loadImage,
              loadAudio = loadAudio,
              onBitmapLoaded = { bmp -> loadedImagesByTurnId[turn.id] = bmp },
              onImageClick = { clickedBitmap ->
                val validImages =
                  session.turns
                    .mapNotNull { candidate ->
                      val resolved =
                        candidate.attachedImage?.takeUnless { it.isRecycled }
                          ?: loadedImagesByTurnId[candidate.id]?.takeUnless { it.isRecycled }
                      resolved?.let { candidate.id to it }
                    }
                val clickedIndex =
                  validImages.indexOfFirst { it.first == turn.id }.takeIf { it >= 0 } ?: 0
                viewerImages =
                  if (validImages.isNotEmpty()) validImages.map { it.second }
                  else listOf(clickedBitmap)
                viewerInitialIndex = clickedIndex
              },
              onToggleTtsReplay = { onToggleTtsReplay(turn.id, turn.text) },
            )
          }
        }
      }
    }
  }

  if (viewerImages.isNotEmpty()) {
    FullScreenImageViewerDialog(
      images = viewerImages,
      initialIndex = viewerInitialIndex,
      fileNamePrefix = "live_chat_history",
      onDismissRequest = { viewerImages = emptyList() },
    )
  }

  if (showDeleteConfirm) {
    ConfirmDeleteDialog(
      title = stringResource(R.string.delete),
      body = stringResource(R.string.livechat_history_delete_confirm),
      onConfirm = {
        showDeleteConfirm = false
        onDeleteSession()
      },
      onDismiss = { showDeleteConfirm = false },
    )
  }
}

@Composable
private fun LiveChatHistoryDetailTurnItem(
  turn: LiveChatTurn,
  isReplayingTts: Boolean,
  loadImage: suspend (String?) -> Bitmap?,
  loadAudio: suspend (String?) -> ByteArray?,
  onBitmapLoaded: (Bitmap) -> Unit,
  onImageClick: (Bitmap) -> Unit,
  onToggleTtsReplay: () -> Unit,
) {
  val isUser = turn.isUser
  val resolvedBitmap by
    produceState<Bitmap?>(
      initialValue = turn.attachedImage?.takeUnless { it.isRecycled },
      key1 = turn.id,
      key2 = turn.imageFilePath,
    ) {
      val inMemory = turn.attachedImage?.takeUnless { it.isRecycled }
      if (inMemory != null) {
        onBitmapLoaded(inMemory)
        value = inMemory
      } else if (!turn.imageFilePath.isNullOrBlank()) {
        val decoded = loadImage(turn.imageFilePath)
        if (decoded != null && !decoded.isRecycled) {
          onBitmapLoaded(decoded)
          value = decoded
        }
      }
    }

  val resolvedAudio by
    produceState<ByteArray?>(
      initialValue = null,
      key1 = turn.id,
      key2 = turn.audioFilePath,
    ) {
      if (!turn.audioFilePath.isNullOrBlank()) {
        value = loadAudio(turn.audioFilePath)
      }
    }

  val userBg = MaterialTheme.customColors.userBubbleBgColor
  val agentBg = MaterialTheme.customColors.agentBubbleBgColor
  val bubbleBg = if (isUser) userBg else agentBg
  val isDarkBubble = bubbleBg.luminance() < 0.5f
  val textColor = if (isUser) Color.White else MaterialTheme.colorScheme.onSurface
  val bubbleShape =
    MessageBubbleShape(
      radius = dimensionResource(R.dimen.chat_bubble_corner_radius),
      hardCornerAtLeftOrRight = !isUser,
    )

  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
  ) {
    Column(
      modifier = Modifier.fillMaxWidth(0.86f),
      horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
      resolvedBitmap?.takeUnless { it.isRecycled }?.let { bitmap ->
        LiveChatTurnImageAttachment(
          bitmap = bitmap,
          isUser = isUser,
          visionSource = turn.visionSource,
          onClick = onImageClick,
        )
      }

      Surface(
        shape = bubbleShape,
        color = bubbleBg,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text =
                if (isUser) {
                  stringResource(R.string.livechat_user_label)
                } else {
                  stringResource(R.string.livechat_assistant_label)
                },
              style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
              color = textColor.copy(alpha = 0.8f),
            )
            if (turn.wasInterrupted) {
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = stringResource(R.string.livechat_interrupted_tag),
                style = MaterialTheme.typography.labelSmall,
                color =
                  if (isUser) Color.White.copy(alpha = 0.85f)
                  else MaterialTheme.colorScheme.tertiary,
              )
            }
          }

          val pcmAudio = resolvedAudio
          if (pcmAudio != null && pcmAudio.size >= 2) {
            Spacer(modifier = Modifier.height(6.dp))
            AudioPlaybackPanel(
              audioData = pcmAudio,
              sampleRate =
                turn.audioSampleRateHz.takeIf { it > 0 }
                  ?: LiveChatVoiceClipRecorder.LIVE_USER_ASR_SAMPLE_RATE_HZ,
              isRecording = false,
              onDarkBg = isDarkBubble,
              modifier = Modifier.fillMaxWidth(),
            )
          } else if (!isUser && turn.text.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = textColor.copy(alpha = 0.1f),
              modifier = Modifier.clickable(onClick = onToggleTtsReplay),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
              ) {
                Icon(
                  imageVector = if (isReplayingTts) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                  contentDescription =
                    stringResource(
                      if (isReplayingTts) R.string.livechat_history_stop_audio
                      else R.string.livechat_history_replay_audio
                    ),
                  tint = textColor,
                  modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                  text =
                    stringResource(
                      if (isReplayingTts) R.string.livechat_history_stop_audio
                      else R.string.livechat_history_replay_audio
                    ),
                  style = MaterialTheme.typography.labelMedium,
                  color = textColor,
                )
              }
            }
          }

          if (turn.text.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            val selectionColors =
              if (isDarkBubble) {
                TextSelectionColors(
                  handleColor = Color.White,
                  backgroundColor = Color.White.copy(alpha = 0.35f),
                )
              } else {
                LocalTextSelectionColors.current
              }
            CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
              SelectionContainer {
                Text(
                  text = turn.text,
                  style = MaterialTheme.typography.bodyMedium,
                  color = textColor,
                )
              }
            }
          }
        }
      }
    }
  }
}
