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

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatHistorySession
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatTurn
import com.google.ai.edge.gallery.ui.common.SideSheetDialog

/**
 * Right-anchored slide-in side sheet displaying saved and current Live Chat conversation
 * transcripts.
 */
@Composable
fun LiveChatHistorySideSheet(
  sessions: List<LiveChatHistorySession>,
  onNewChatClicked: () -> Unit,
  onDeleteSession: (String) -> Unit,
  onDeleteAllSessions: () -> Unit,
  onDismissRequest: () -> Unit,
) {
  val context = LocalContext.current
  SideSheetDialog(onDismissed = onDismissRequest) { requestDismiss ->
    LiveChatHistorySideSheetContent(
      sessions = sessions,
      onNewChatClicked = onNewChatClicked,
      onDeleteSession = onDeleteSession,
      onDeleteAllSessions = onDeleteAllSessions,
      onDismissRequest = requestDismiss,
      formatTimestamp = { ts ->
        DateUtils.getRelativeTimeSpanString(
          ts,
          System.currentTimeMillis(),
          DateUtils.MINUTE_IN_MILLIS,
        ).toString()
      },
    )
  }
}

@Composable
private fun LiveChatHistorySideSheetContent(
  sessions: List<LiveChatHistorySession>,
  onNewChatClicked: () -> Unit,
  onDeleteSession: (String) -> Unit,
  onDeleteAllSessions: () -> Unit,
  onDismissRequest: () -> Unit,
  formatTimestamp: (Long) -> String,
) {
  val expandedBySessionId = remember { mutableStateMapOf<String, Boolean>() }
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
          val isExpanded = expandedBySessionId[session.sessionId] ?: session.isActiveSession
          LiveChatHistorySessionCard(
            session = session,
            isExpanded = isExpanded,
            formattedTime = formatTimestamp(session.timestampMs),
            onToggleExpand = {
              expandedBySessionId[session.sessionId] = !isExpanded
            },
            onDeleteClick = { pendingDeleteSessionId = session.sessionId },
          )
        }
      }
    }
  }

  pendingDeleteSessionId?.let { sessionId ->
    AlertDialog(
      onDismissRequest = { pendingDeleteSessionId = null },
      title = { Text(stringResource(R.string.delete)) },
      text = { Text(stringResource(R.string.livechat_history_title)) },
      confirmButton = {
        Button(
          onClick = {
            onDeleteSession(sessionId)
            pendingDeleteSessionId = null
          }
        ) {
          Text(stringResource(R.string.delete))
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDeleteSessionId = null }) {
          Text(stringResource(R.string.cancel))
        }
      },
    )
  }

  if (showClearAllDialog) {
    AlertDialog(
      onDismissRequest = { showClearAllDialog = false },
      title = { Text(stringResource(R.string.livechat_history_delete_all)) },
      text = { Text(stringResource(R.string.livechat_history_title)) },
      confirmButton = {
        Button(
          onClick = {
            onDeleteAllSessions()
            showClearAllDialog = false
          }
        ) {
          Text(stringResource(R.string.delete))
        }
      },
      dismissButton = {
        TextButton(onClick = { showClearAllDialog = false }) {
          Text(stringResource(R.string.cancel))
        }
      },
    )
  }
}

@Composable
private fun LiveChatHistorySessionCard(
  session: LiveChatHistorySession,
  isExpanded: Boolean,
  formattedTime: String,
  onToggleExpand: () -> Unit,
  onDeleteClick: () -> Unit,
) {
  val chevronRotation by animateFloatAsState(
    targetValue = if (isExpanded) 180f else 0f,
    animationSpec = tween(200),
    label = "historyChevron",
  )

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      Row(
        modifier =
          Modifier.fillMaxWidth().clickable(onClick = onToggleExpand).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
              text = session.title,
              style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f, fill = false),
            )
            if (session.isActiveSession) {
              Spacer(modifier = Modifier.width(8.dp))
              Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
              ) {
                Text(
                  text = stringResource(R.string.livechat_history_active_badge),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onPrimaryContainer,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
              }
            }
          }
          Spacer(modifier = Modifier.height(4.dp))
          Text(
            text =
              "$formattedTime • " +
                stringResource(R.string.livechat_history_turns_count, session.turns.size),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        IconButton(onClick = onDeleteClick) {
          Icon(
            imageVector = Icons.Outlined.Delete,
            contentDescription = stringResource(R.string.delete),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Icon(
          imageVector = Icons.Rounded.ExpandMore,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.rotate(chevronRotation),
        )
      }

      AnimatedVisibility(
        visible = isExpanded,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
      ) {
        Column(
          modifier =
            Modifier.fillMaxWidth()
              .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
          session.turns.forEach { turn ->
            LiveChatHistoryTurnRow(turn = turn)
          }
        }
      }
    }
  }
}

@Composable
private fun LiveChatHistoryTurnRow(turn: LiveChatTurn) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        text =
          if (turn.isUser) {
            stringResource(R.string.livechat_user_label)
          } else {
            stringResource(R.string.livechat_assistant_label)
          },
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
        color =
          if (turn.isUser) {
            MaterialTheme.colorScheme.primary
          } else {
            MaterialTheme.colorScheme.secondary
          },
      )
      if (turn.wasInterrupted) {
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text = stringResource(R.string.livechat_interrupted_tag),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.tertiary,
        )
      }
    }
    Spacer(modifier = Modifier.height(2.dp))
    SelectionContainer {
      Text(
        text = turn.text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
    }
  }
}
