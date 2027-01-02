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

package com.google.ai.edge.gallery.customtasks.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.SrtExportMode
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.TranscriptExportFormat

/** Compact Material 3 search bar reused inside Live Translate and Live Caption History sheets. */
@Composable
internal fun LiveHistorySearchBar(
  query: String,
  onQueryChanged: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  OutlinedTextField(
    value = query,
    onValueChange = onQueryChanged,
    singleLine = true,
    leadingIcon = {
      Icon(
        imageVector = Icons.Rounded.Search,
        contentDescription = null,
        modifier = Modifier.size(18.dp),
      )
    },
    trailingIcon = {
      if (query.isNotEmpty()) {
        IconButton(onClick = { onQueryChanged("") }, modifier = Modifier.size(28.dp)) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(android.R.string.cancel),
            modifier = Modifier.size(16.dp),
          )
        }
      }
    },
    placeholder = {
      Text(
        text = stringResource(R.string.history_search_placeholder),
        style = MaterialTheme.typography.bodyMedium,
      )
    },
    shape = RoundedCornerShape(14.dp),
    modifier = modifier.fillMaxWidth(),
  )
}

/**
 * Reusable popup dialog to edit a transcribed source string and its translation, with one-tap
 * Save or Save & Re-translate actions.
 */
@Composable
internal fun InlineEditTranslationDialog(
  initialSourceText: String,
  initialTranslatedText: String,
  canRetranslate: Boolean,
  onSaveOnly: (editedSource: String, editedTranslation: String) -> Unit,
  onSaveAndRetranslate: (editedSource: String) -> Unit,
  onDismiss: () -> Unit,
) {
  var sourceDraft by remember(initialSourceText) { mutableStateOf(initialSourceText) }
  var translationDraft by remember(initialTranslatedText) { mutableStateOf(initialTranslatedText) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.livetranslate_edit_dialog_title)) },
    text = {
      Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
      ) {
        OutlinedTextField(
          value = sourceDraft,
          onValueChange = { sourceDraft = it },
          label = { Text(stringResource(R.string.livetranslate_edit_source_label)) },
          minLines = 2,
          maxLines = 6,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = translationDraft,
          onValueChange = { translationDraft = it },
          label = { Text(stringResource(R.string.livetranslate_edit_translation_label)) },
          minLines = 2,
          maxLines = 6,
          modifier = Modifier.fillMaxWidth(),
        )
        if (canRetranslate) {
          OutlinedButton(
            onClick = { onSaveAndRetranslate(sourceDraft.trim()) },
            enabled = sourceDraft.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Icon(
              imageVector = Icons.Rounded.Refresh,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.livetranslate_edit_retranslate_button))
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = { onSaveOnly(sourceDraft.trim(), translationDraft.trim()) },
        enabled = sourceDraft.isNotBlank() || translationDraft.isNotBlank(),
      ) {
        Text(stringResource(R.string.livetranslate_edit_save_button))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(stringResource(android.R.string.cancel))
      }
    },
  )
}

/** Shared export bottom sheet supporting TXT, SRT, CSV, JSON and Bilingual/Original/Translated. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiveHistoryExportBottomSheet(
  exportFormat: TranscriptExportFormat,
  exportMode: SrtExportMode,
  exportContent: String,
  suggestedFileName: String,
  onExportFormatSelected: (TranscriptExportFormat) -> Unit,
  onExportModeSelected: (SrtExportMode) -> Unit,
  onSaveFile: () -> Unit,
  onCopy: () -> Unit,
  onShare: () -> Unit,
  onDismiss: () -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
    Column(
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp),
    ) {
      Text(
        text = stringResource(R.string.audiotranscribe_srt_preview_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
      )
      Text(
        text = suggestedFileName,
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Text(
        text = stringResource(R.string.audiotranscribe_export_format_label),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      ) {
        TranscriptExportFormat.entries.forEach { format ->
          FilterChip(
            selected = exportFormat == format,
            onClick = { onExportFormatSelected(format) },
            label = { Text(format.label) },
          )
        }
      }

      Text(
        text = stringResource(R.string.audiotranscribe_export_content_label),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      ) {
        FilterChip(
          selected = exportMode == SrtExportMode.BILINGUAL,
          onClick = { onExportModeSelected(SrtExportMode.BILINGUAL) },
          label = { Text(stringResource(R.string.audiotranscribe_view_bilingual)) },
        )
        FilterChip(
          selected = exportMode == SrtExportMode.ORIGINAL_ONLY,
          onClick = { onExportModeSelected(SrtExportMode.ORIGINAL_ONLY) },
          label = { Text(stringResource(R.string.audiotranscribe_view_original)) },
        )
        FilterChip(
          selected = exportMode == SrtExportMode.TRANSLATED_ONLY,
          onClick = { onExportModeSelected(SrtExportMode.TRANSLATED_ONLY) },
          label = { Text(stringResource(R.string.audiotranscribe_view_translated)) },
        )
      }

      Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 260.dp),
      ) {
        SelectionContainer {
          Text(
            text = exportContent.ifBlank { "(No transcript content yet)" },
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
          )
        }
      }

      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Button(
          onClick = onSaveFile,
          enabled = exportContent.isNotBlank(),
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier.weight(1.2f),
        ) {
          Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(stringResource(R.string.audiotranscribe_save_srt), maxLines = 1)
        }
        FilledTonalButton(
          onClick = onCopy,
          enabled = exportContent.isNotBlank(),
          shape = RoundedCornerShape(12.dp),
        ) {
          Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        FilledTonalButton(
          onClick = onShare,
          enabled = exportContent.isNotBlank(),
          shape = RoundedCornerShape(12.dp),
        ) {
          Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
        }
      }
    }
  }
}
