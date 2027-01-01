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

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.AUDIO_PLAYBACK_SPEED_PRESETS
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.DEFAULT_AUDIO_PLAYBACK_SPEED
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.MAX_AUDIO_PLAYBACK_SPEED
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.MIN_AUDIO_PLAYBACK_SPEED
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.formatPlaybackSpeed
import com.google.ai.edge.gallery.customtasks.audiotranscribe.models.normalizePlaybackSpeed
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatSpokenHighlightMatcher
import com.google.ai.edge.gallery.customtasks.texttospeech.models.GeneratedSpeechAudio
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TextToSpeechUiState
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TimedWordSpan
import com.google.ai.edge.gallery.customtasks.texttospeech.viewmodels.TextToSpeechViewModel
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.speechEngineStatusDotColor
import com.google.ai.edge.gallery.data.TtsVoice
import java.util.Locale

@Composable
fun TextToSpeechScreen(
  bottomPadding: Dp,
  uiState: TextToSpeechUiState,
  viewModel: TextToSpeechViewModel,
  onChooseTtsModel: () -> Unit,
) {
  val context = LocalContext.current

  LaunchedEffect(uiState.statusToastMessage) {
    val msg = uiState.statusToastMessage ?: return@LaunchedEffect
    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
    viewModel.consumeStatusToast()
  }

  Column(
    modifier =
      Modifier.fillMaxSize()
        .background(MaterialTheme.colorScheme.surface)
        .navigationBarsPadding()
        .padding(bottom = bottomPadding),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(12.dp),
      modifier =
        Modifier.weight(1f)
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
      TtsSetupAndInputCard(
        uiState = uiState,
        onChooseTtsModel = onChooseTtsModel,
        onLanguageSelected = viewModel::onLanguageSelected,
        onVoiceSelected = viewModel::onVoiceSelected,
        onInputChanged = viewModel::onInputTextChanged,
        onClearInput = viewModel::clearInputText,
        onInsertSample = viewModel::insertSampleText,
        onGenerate = viewModel::generateSpeech,
        onCancel = viewModel::cancelGeneration,
      )

      AnimatedVisibility(visible = uiState.unavailableModelName != null) {
        uiState.unavailableModelName?.let { unavailableName ->
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
              Text(
                text =
                  stringResource(
                    R.string.tts_feature_engine_notice_fallback,
                    unavailableName,
                  ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
              )
              TextButton(onClick = onChooseTtsModel) {
                Text(stringResource(R.string.tts_feature_switch_model))
              }
            }
          }
        }
      }

      AnimatedVisibility(visible = uiState.isGenerating) {
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(14.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
              Text(
                text =
                  uiState.statusMessage.ifBlank {
                    stringResource(R.string.tts_feature_generating_status)
                  },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
              )
            }
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
          }
        }
      }

      uiState.errorMessage?.let { err ->
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = MaterialTheme.colorScheme.errorContainer,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
          ) {
            Text(
              text = err,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onErrorContainer,
              modifier = Modifier.weight(1f),
            )
            IconButton(onClick = viewModel::dismissError, modifier = Modifier.size(28.dp)) {
              Icon(
                Icons.Rounded.Close,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }

      uiState.generatedAudio?.let { audio ->
        LiveSpokenTextPreviewCard(
          audio = audio,
          activeWordSpan = uiState.activeWordSpan,
          onWordClicked = viewModel::onWordClicked,
        )
      }
    }

    uiState.generatedAudio?.let { audio ->
      DockedSpeechPlayerAndExportBar(
        audio = audio,
        isPlaying = uiState.isPlaying,
        displayPositionMs = uiState.displayPositionMs,
        playbackSpeed = uiState.playbackSpeed,
        isSavingToDownloads = uiState.isSavingToDownloads,
        onTogglePlayPause = viewModel::togglePlayPause,
        onReplay = viewModel::replayFromStart,
        onSeekRelative = viewModel::seekRelative,
        onScrubChange = viewModel::startOrUpdateScrub,
        onScrubFinished = viewModel::finishScrub,
        onPlaybackSpeedChanged = viewModel::setPlaybackSpeed,
        onSaveDownloads = viewModel::saveToDownloads,
        onShareAudio = {
          viewModel.createShareAudioIntent()?.let { intent -> context.startActivity(intent) }
        },
      )
    }
  }

  if (uiState.isHistorySheetOpen) {
    TextToSpeechHistorySheet(
      uiState = uiState,
      onReplayToggle = viewModel::toggleHistoryEntryReplay,
      onReplayFromStart = viewModel::replayHistoryFromStart,
      onSeekHistory = { entry, posMs -> viewModel.seekHistoryTo(entry, posMs) },
      onHistoryWordClicked = viewModel::onHistoryWordClicked,
      onOpenInPlayer = { entry -> viewModel.loadHistoryEntry(entry, autoPlay = true) },
      onDeleteEntry = viewModel::deleteHistoryEntry,
      onClearAll = viewModel::clearAllHistory,
      onDismissError = viewModel::dismissError,
      onDismiss = viewModel::dismissHistorySheet,
    )
  }
}

@Composable
private fun TtsSetupAndInputCard(
  uiState: TextToSpeechUiState,
  onChooseTtsModel: () -> Unit,
  onLanguageSelected: (String) -> Unit,
  onVoiceSelected: (String) -> Unit,
  onInputChanged: (String) -> Unit,
  onClearInput: () -> Unit,
  onInsertSample: () -> Unit,
  onGenerate: () -> Unit,
  onCancel: () -> Unit,
) {
  var showLangMenu by remember { mutableStateOf(false) }
  var showVoiceMenu by remember { mutableStateOf(false) }
  val statusDotColor =
    speechEngineStatusDotColor(uiState.ttsReadiness, MaterialTheme.colorScheme)
  val selectedLangLabel =
    uiState.languageOptions.firstOrNull {
      it.tag.equals(uiState.selectedLanguageCode, ignoreCase = true)
    }?.displayName ?: uiState.selectedLanguageCode
  val selectedVoiceLabel =
    uiState.availableVoices.firstOrNull { it.id == uiState.selectedVoiceId }?.displayName
      ?: stringResource(R.string.tts_feature_voice_auto)

  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    shape = RoundedCornerShape(20.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.padding(14.dp),
    ) {
      // TTS Model + Speech Language Row
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = MaterialTheme.colorScheme.surfaceContainer,
          modifier =
            Modifier.weight(1f).clickable(enabled = !uiState.isGenerating) {
              onChooseTtsModel()
            },
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
          ) {
            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(statusDotColor))
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.tts_feature_engine_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              Text(
                text = uiState.ttsModelName.ifBlank { "TTS" },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
            Icon(
              imageVector = Icons.Rounded.Tune,
              contentDescription = stringResource(R.string.tts_feature_switch_model),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(16.dp),
            )
          }
        }

        Box {
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier =
              Modifier.clickable(
                enabled = !uiState.isGenerating && uiState.languageOptions.isNotEmpty()
              ) {
                showLangMenu = true
              },
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
              Column {
                Text(
                  text = stringResource(R.string.tts_feature_language_label),
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                  text = selectedLangLabel,
                  style = MaterialTheme.typography.bodySmall,
                  fontWeight = FontWeight.Medium,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              Spacer(Modifier.width(4.dp))
              Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
            }
          }
          DropdownMenu(
            expanded = showLangMenu,
            onDismissRequest = { showLangMenu = false },
            modifier = Modifier.heightIn(max = 360.dp),
          ) {
            uiState.languageOptions.forEach { option ->
              val isSelected = option.tag.equals(uiState.selectedLanguageCode, ignoreCase = true)
              DropdownMenuItem(
                text = { Text(option.displayName) },
                trailingIcon = {
                  if (isSelected) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                  }
                },
                onClick = {
                  showLangMenu = false
                  onLanguageSelected(option.tag)
                },
              )
            }
          }
        }
      }

      // Optional Voice Selector when the model provides multiple voices
      if (uiState.availableVoices.size > 1) {
        Box {
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier =
              Modifier.fillMaxWidth().clickable(enabled = !uiState.isGenerating) {
                showVoiceMenu = true
              },
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
              ) {
                Icon(
                  imageVector = Icons.Rounded.RecordVoiceOver,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(18.dp),
                )
                Column {
                  Text(
                    text = stringResource(R.string.tts_feature_voice_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  Text(
                    text = selectedVoiceLabel,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
              Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
            }
          }
          DropdownMenu(
            expanded = showVoiceMenu,
            onDismissRequest = { showVoiceMenu = false },
            modifier = Modifier.heightIn(max = 360.dp),
          ) {
            uiState.availableVoices.forEach { voice: TtsVoice ->
              val isSelected = voice.id == uiState.selectedVoiceId
              DropdownMenuItem(
                text = { Text(voice.displayName.ifBlank { voice.id }) },
                trailingIcon = {
                  if (isSelected) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                  }
                },
                onClick = {
                  showVoiceMenu = false
                  onVoiceSelected(voice.id)
                },
              )
            }
          }
        }
      }

      // Text input box
      OutlinedTextField(
        value = uiState.inputText,
        onValueChange = onInputChanged,
        enabled = !uiState.isGenerating,
        label = { Text(stringResource(R.string.tts_feature_input_label)) },
        placeholder = { Text(stringResource(R.string.tts_feature_input_placeholder)) },
        trailingIcon = {
          if (uiState.inputText.isNotEmpty() && !uiState.isGenerating) {
            IconButton(onClick = onClearInput) {
              Icon(Icons.Rounded.Close, contentDescription = null)
            }
          }
        },
        minLines = 3,
        maxLines = 7,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
      )

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = stringResource(R.string.tts_feature_char_count, uiState.inputText.length),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilterChip(
          selected = false,
          enabled = !uiState.isGenerating,
          onClick = onInsertSample,
          label = {
            Text(
              text = stringResource(R.string.tts_feature_use_sample),
              style = MaterialTheme.typography.labelSmall,
            )
          },
        )
      }

      if (uiState.isGenerating) {
        FilledTonalButton(
          onClick = onCancel,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(stringResource(R.string.tts_feature_cancel_button))
        }
      } else {
        Button(
          onClick = onGenerate,
          enabled = true,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Icon(
            imageVector = Icons.Rounded.GraphicEq,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text(
            text =
              if (uiState.generatedAudio == null) {
                stringResource(R.string.tts_feature_generate_button)
              } else {
                stringResource(R.string.tts_feature_regenerate_button)
              }
          )
        }
      }
    }
  }
}

@Composable
private fun LiveSpokenTextPreviewCard(
  audio: GeneratedSpeechAudio,
  activeWordSpan: TimedWordSpan?,
  onWordClicked: (TimedWordSpan) -> Unit,
) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    shape = RoundedCornerShape(20.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.padding(14.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = stringResource(R.string.tts_feature_transcript_title),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
        )
        Text(
          text = stringResource(R.string.tts_feature_transcript_hint),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Text(
        text = "${audio.modelDisplayName} • ${audio.languageTag} • ${audio.voiceLabel}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

      AutoScrollingWordHighlightedText(
        sourceText = audio.sourceText,
        wordSpans = audio.wordSpans,
        activeWordSpan = activeWordSpan,
        onWordClicked = onWordClicked,
        modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 260.dp),
      )
    }
  }
}

@Composable
internal fun AutoScrollingWordHighlightedText(
  sourceText: String,
  wordSpans: List<TimedWordSpan>,
  activeWordSpan: TimedWordSpan?,
  onWordClicked: (TimedWordSpan) -> Unit,
  modifier: Modifier = Modifier,
) {
  val scrollState = rememberScrollState()
  var viewportHeightPx by remember { mutableStateOf(0) }
  var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }

  val highlightBg = MaterialTheme.colorScheme.primary
  val highlightFg = MaterialTheme.colorScheme.onPrimary

  val annotatedText =
    remember(sourceText, activeWordSpan, highlightBg, highlightFg) {
      buildHighlightedSourceText(
        sourceText = sourceText,
        activeWordSpan = activeWordSpan,
        wordHighlightBg = highlightBg,
        wordHighlightFg = highlightFg,
      )
    }

  // Smoothly scroll so newly spoken lines stay comfortably visible while playing or scrubbing.
  LaunchedEffect(activeWordSpan, textLayoutResult, viewportHeightPx) {
    val layout = textLayoutResult ?: return@LaunchedEffect
    val span = activeWordSpan ?: return@LaunchedEffect
    if (viewportHeightPx <= 0 || sourceText.isEmpty()) return@LaunchedEffect
    val lineIdx =
      LiveChatSpokenHighlightMatcher.resolveSafeLineIndex(
        textLength = sourceText.length,
        lineCount = layout.lineCount,
        targetOffset = span.charRange.first,
        lineForOffset = { offset -> layout.getLineForOffset(offset) },
      ) ?: return@LaunchedEffect
    val lineTop = layout.getLineTop(lineIdx)
    val lineBottom = layout.getLineBottom(lineIdx)
    val currentScroll = scrollState.value.toFloat()
    val delta =
      LiveChatSpokenHighlightMatcher.computeHighlightScrollDeltaPx(
        lineTopY = lineTop,
        lineBottomY = lineBottom,
        viewportTopY = currentScroll,
        viewportBottomY = currentScroll + viewportHeightPx.toFloat(),
      )
    if (delta != 0f) {
      val targetScroll = (currentScroll + delta).toInt().coerceIn(0, scrollState.maxValue)
      scrollState.animateScrollTo(targetScroll)
    }
  }

  Box(
    modifier =
      modifier
        .onGloballyPositioned { coords -> viewportHeightPx = coords.size.height }
        .verticalScroll(scrollState),
  ) {
    Text(
      text = annotatedText,
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurface,
      onTextLayout = { textLayoutResult = it },
      modifier =
        Modifier.fillMaxWidth().pointerInput(wordSpans, textLayoutResult) {
          detectTapGestures { offset ->
            val layout = textLayoutResult ?: return@detectTapGestures
            val charIdx = layout.getOffsetForPosition(offset)
            val tapped =
              wordSpans.firstOrNull { charIdx in it.charRange }
                ?: wordSpans.minByOrNull { span ->
                  minOf(
                    kotlin.math.abs(charIdx - span.charRange.first),
                    kotlin.math.abs(charIdx - span.charRange.last),
                  )
                }
            tapped?.let(onWordClicked)
          }
        },
    )
  }
}

private fun buildHighlightedSourceText(
  sourceText: String,
  activeWordSpan: TimedWordSpan?,
  wordHighlightBg: androidx.compose.ui.graphics.Color,
  wordHighlightFg: androidx.compose.ui.graphics.Color,
): AnnotatedString {
  if (activeWordSpan == null || activeWordSpan.charRange.isEmpty() || sourceText.isEmpty()) {
    return AnnotatedString(sourceText)
  }
  val start = activeWordSpan.charRange.first.coerceIn(0, sourceText.length)
  val endExclusive = (activeWordSpan.charRange.last + 1).coerceIn(start, sourceText.length)
  return buildAnnotatedString {
    append(sourceText)
    if (endExclusive > start) {
      addStyle(
        style =
          SpanStyle(
            background = wordHighlightBg,
            color = wordHighlightFg,
            fontWeight = FontWeight.SemiBold,
          ),
        start = start,
        end = endExclusive,
      )
    }
  }
}

@Composable
private fun DockedSpeechPlayerAndExportBar(
  audio: GeneratedSpeechAudio,
  isPlaying: Boolean,
  displayPositionMs: Long,
  playbackSpeed: Float,
  isSavingToDownloads: Boolean,
  onTogglePlayPause: () -> Unit,
  onReplay: () -> Unit,
  onSeekRelative: (Long) -> Unit,
  onScrubChange: (Long) -> Unit,
  onScrubFinished: () -> Unit,
  onPlaybackSpeedChanged: (Float) -> Unit,
  onSaveDownloads: () -> Unit,
  onShareAudio: () -> Unit,
) {
  var showSpeedMenu by remember { mutableStateOf(false) }

  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    tonalElevation = 4.dp,
    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(6.dp),
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = formatTimeMs(displayPositionMs),
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
          text = formatTimeMs(audio.durationMs),
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      Slider(
        value = displayPositionMs.toFloat(),
        onValueChange = { onScrubChange(it.toLong()) },
        onValueChangeFinished = onScrubFinished,
        valueRange = 0f..audio.durationMs.coerceAtLeast(1L).toFloat(),
        modifier = Modifier.fillMaxWidth(),
      )

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Box {
          val isCustomSpeed =
            kotlin.math.abs(playbackSpeed - DEFAULT_AUDIO_PLAYBACK_SPEED) > 0.01f
          Surface(
            shape = RoundedCornerShape(10.dp),
            color =
              if (isCustomSpeed) MaterialTheme.colorScheme.primaryContainer
              else MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier =
              Modifier.clip(RoundedCornerShape(10.dp)).clickable { showSpeedMenu = true },
          ) {
            Text(
              text = formatPlaybackSpeed(playbackSpeed),
              style =
                MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
              fontWeight = FontWeight.SemiBold,
              color =
                if (isCustomSpeed) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
          }

          DropdownMenu(
            expanded = showSpeedMenu,
            onDismissRequest = { showSpeedMenu = false },
            modifier = Modifier.width(268.dp),
          ) {
            Column(
              verticalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text = stringResource(R.string.tts_playback_speed),
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.SemiBold,
                )
                Text(
                  text = formatPlaybackSpeed(playbackSpeed),
                  style =
                    MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.primary,
                )
              }

              Slider(
                value =
                  playbackSpeed.coerceIn(MIN_AUDIO_PLAYBACK_SPEED, MAX_AUDIO_PLAYBACK_SPEED),
                onValueChange = { onPlaybackSpeedChanged(normalizePlaybackSpeed(it)) },
                valueRange = MIN_AUDIO_PLAYBACK_SPEED..MAX_AUDIO_PLAYBACK_SPEED,
                modifier = Modifier.fillMaxWidth(),
              )

              Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text = formatPlaybackSpeed(MIN_AUDIO_PLAYBACK_SPEED),
                  style =
                    MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                  text = formatPlaybackSpeed(DEFAULT_AUDIO_PLAYBACK_SPEED),
                  style =
                    MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                  text = formatPlaybackSpeed(MAX_AUDIO_PLAYBACK_SPEED),
                  style =
                    MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }

              Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
              ) {
                AUDIO_PLAYBACK_SPEED_PRESETS.forEach { preset ->
                  val selected = kotlin.math.abs(playbackSpeed - preset) < 0.02f
                  Surface(
                    shape = RoundedCornerShape(8.dp),
                    color =
                      if (selected) MaterialTheme.colorScheme.primary
                      else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier =
                      Modifier.weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onPlaybackSpeedChanged(preset) },
                  ) {
                    Text(
                      text = formatPlaybackSpeed(preset),
                      style =
                        MaterialTheme.typography.labelSmall.copy(
                          fontFamily = FontFamily.Monospace
                        ),
                      fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                      color =
                        if (selected) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                      textAlign = TextAlign.Center,
                      maxLines = 1,
                      modifier = Modifier.padding(vertical = 6.dp),
                    )
                  }
                }
              }
            }
          }
        }

        IconButton(onClick = { onSeekRelative(-10_000L) }) {
          Icon(Icons.Rounded.Replay10, contentDescription = null)
        }

        FilledIconButton(
          onClick = onTogglePlayPause,
          modifier = Modifier.size(48.dp),
        ) {
          Icon(
            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = null,
            modifier = Modifier.size(28.dp),
          )
        }

        IconButton(onClick = { onSeekRelative(10_000L) }) {
          Icon(Icons.Rounded.Forward10, contentDescription = null)
        }

        IconButton(onClick = onReplay) {
          Icon(Icons.Rounded.Replay, contentDescription = null)
        }
      }

      Spacer(Modifier.height(2.dp))

      Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        OutlinedButton(
          onClick = onSaveDownloads,
          enabled = !isSavingToDownloads,
          modifier = Modifier.weight(1f),
        ) {
          if (isSavingToDownloads) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
          } else {
            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
          }
          Spacer(Modifier.width(6.dp))
          Text(
            text = stringResource(R.string.tts_feature_save_downloads),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        FilledTonalButton(
          onClick = onShareAudio,
          modifier = Modifier.weight(1f),
        ) {
          Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(
            text = stringResource(R.string.tts_feature_share_audio),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
  }
}

internal fun formatTimeMs(ms: Long): String {
  val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
  val hours = totalSeconds / 3600L
  val minutes = (totalSeconds % 3600L) / 60L
  val seconds = totalSeconds % 60L
  return if (hours > 0L) {
    String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
  } else {
    String.format(Locale.US, "%02d:%02d", minutes, seconds)
  }
}
