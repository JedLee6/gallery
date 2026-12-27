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

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveSpeechEndpointUiPhase
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus

internal const val LIVE_ASR_LOADING_INLINE_ID = "live_asr_loading"
internal const val LIVE_ASR_COUNTDOWN_INLINE_ID = "live_asr_countdown"
private const val COMPOSE_INLINE_CONTENT_ANNOTATION_TAG =
  "androidx.compose.foundation.text.inlineContent"

/**
 * Formats [remainingMs] into a compact tenths-of-a-second countdown string (e.g. `1.2s` .. `0.1s`),
 * avoiding `0.0s` while timeout is still non-zero.
 */
internal fun formatSilenceCountdownSeconds(remainingMs: Long): String {
  if (remainingMs <= 0L) return "0.0s"
  val tenths = (remainingMs / 100L).coerceAtLeast(1L)
  return "${tenths / 10}.${tenths % 10}s"
}

/**
 * Resolves the effective display phase when live partial text is rendered.
 */
internal fun resolveStreamingEndpointPhase(
  isStreaming: Boolean,
  status: SilenceEndpointStatus,
): LiveSpeechEndpointUiPhase =
  when {
    !isStreaming -> LiveSpeechEndpointUiPhase.NONE
    status.phase == LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN ->
      LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN
    else -> LiveSpeechEndpointUiPhase.RECOGNIZING
  }

/**
 * Builds an [AnnotatedString] with either a loading spinner placeholder or a quiet-voice countdown
 * placeholder appended immediately at the end of the user's recognizing text.
 */
internal fun buildLiveRecognizingAnnotatedText(
  text: String,
  isStreaming: Boolean,
  status: SilenceEndpointStatus,
): AnnotatedString = buildAnnotatedString {
  append(text)
  appendLiveSpeechEndpointIndicator(
    phase = resolveStreamingEndpointPhase(isStreaming = isStreaming, status = status),
    remainingMs = status.remainingMs,
  )
}

/**
 * Appends the compact circular ASR loading spinner inline placeholder to this [AnnotatedString.Builder].
 */
internal fun AnnotatedString.Builder.appendLiveLoadingSpinner() {
  append(" ")
  appendInlineContent(id = LIVE_ASR_LOADING_INLINE_ID, alternateText = "…")
}

/**
 * Appends the active endpoint indicator ([LIVE_ASR_LOADING_INLINE_ID] or [LIVE_ASR_COUNTDOWN_INLINE_ID])
 * to this [AnnotatedString.Builder].
 */
internal fun AnnotatedString.Builder.appendLiveSpeechEndpointIndicator(
  phase: LiveSpeechEndpointUiPhase,
  remainingMs: Long,
) {
  when (phase) {
    LiveSpeechEndpointUiPhase.NONE -> Unit
    LiveSpeechEndpointUiPhase.RECOGNIZING -> appendLiveLoadingSpinner()
    LiveSpeechEndpointUiPhase.QUIET_COUNTDOWN -> {
      append(" ")
      val countdown = formatSilenceCountdownSeconds(remainingMs)
      appendInlineContent(id = LIVE_ASR_COUNTDOWN_INLINE_ID, alternateText = "($countdown)")
    }
  }
}

/**
 * Creates the [InlineTextContent] map rendering either:
 * - a compact circular loading spinner while ASR is recognizing speech, or
 * - a compact radial countdown pill showing the remaining quiet-voice window (1.25 s timeout).
 */
@Composable
internal fun rememberLiveSpeechInlineContent(
  status: SilenceEndpointStatus,
  indicatorColor: Color,
  pillBackgroundColor: Color,
  pillBorderColor: Color,
): Map<String, InlineTextContent> {
  val recognizingCd = stringResource(R.string.live_speech_recognizing_cd)
  val countdownText = formatSilenceCountdownSeconds(status.remainingMs)
  val countdownCd = stringResource(R.string.live_speech_countdown_cd, countdownText)
  val totalMs = status.totalMs.coerceAtLeast(1L).toFloat()
  val remainingFraction = (status.remainingMs.toFloat() / totalMs).coerceIn(0f, 1f)

  return remember(
    recognizingCd,
    countdownText,
    countdownCd,
    remainingFraction,
    indicatorColor,
    pillBackgroundColor,
    pillBorderColor,
  ) {
    mapOf(
      LIVE_ASR_LOADING_INLINE_ID to
        InlineTextContent(
          placeholder =
            Placeholder(
              width = 24.sp,
              height = 18.sp,
              placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
            )
        ) {
          Box(
            contentAlignment = Alignment.Center,
            modifier =
              Modifier.fillMaxSize().semantics { contentDescription = recognizingCd },
          ) {
            CircularProgressIndicator(
              modifier = Modifier.size(13.dp),
              strokeWidth = 2.dp,
              color = indicatorColor,
            )
          }
        },
      LIVE_ASR_COUNTDOWN_INLINE_ID to
        InlineTextContent(
          placeholder =
            Placeholder(
              width = 58.sp,
              height = 20.sp,
              placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
            )
        ) {
          Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.fillMaxSize()) {
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = pillBackgroundColor,
              border = BorderStroke(0.75.dp, pillBorderColor),
              modifier = Modifier.semantics { contentDescription = countdownCd },
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
              ) {
                CircularProgressIndicator(
                  progress = { remainingFraction },
                  modifier = Modifier.size(11.dp),
                  strokeWidth = 1.8.dp,
                  color = indicatorColor,
                  trackColor = indicatorColor.copy(alpha = 0.22f),
                )
                Text(
                  text = countdownText,
                  style =
                    MaterialTheme.typography.labelSmall.copy(
                      fontSize = 10.sp,
                      lineHeight = 12.sp,
                      fontWeight = FontWeight.SemiBold,
                      fontFeatureSettings = "tnum",
                    ),
                  color = indicatorColor,
                  maxLines = 1,
                  softWrap = false,
                )
              }
            }
          }
        },
    )
  }
}

/**
 * Returns `true` when [this] [AnnotatedString] carries an `appendInlineContent` placeholder tag.
 */
internal fun AnnotatedString.hasLiveSpeechInlineContent(): Boolean =
  length > 0 &&
    getStringAnnotations(
      tag = COMPOSE_INLINE_CONTENT_ANNOTATION_TAG,
      start = 0,
      end = length,
    ).isNotEmpty()

/**
 * Renders [text] with [inlineContent] when streaming/recognizing indicators are present (Compose's
 * [SelectionContainer] strips [InlineTextContent] boxes), and wraps idle text in [SelectionContainer]
 * so long-pressing opens Android's Copy / Select All system popup.
 */
@Composable
internal fun SelectableOrStreamingText(
  text: AnnotatedString,
  inlineContent: Map<String, InlineTextContent>,
  disableSelection: Boolean,
  modifier: Modifier = Modifier,
  color: Color = Color.Unspecified,
  fontSize: TextUnit = TextUnit.Unspecified,
  lineHeight: TextUnit = TextUnit.Unspecified,
  maxLines: Int = Int.MAX_VALUE,
  overflow: TextOverflow = TextOverflow.Clip,
  style: TextStyle = LocalTextStyle.current,
  onTextLayout: (TextLayoutResult) -> Unit = {},
) {
  val keepInlineVisible =
    disableSelection || (inlineContent.isNotEmpty() && text.hasLiveSpeechInlineContent())
  if (keepInlineVisible) {
    Text(
      text = text,
      inlineContent = inlineContent,
      modifier = modifier,
      color = color,
      fontSize = fontSize,
      lineHeight = lineHeight,
      maxLines = maxLines,
      overflow = overflow,
      style = style,
      onTextLayout = onTextLayout,
    )
  } else {
    SelectionContainer {
      Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        lineHeight = lineHeight,
        maxLines = maxLines,
        overflow = overflow,
        style = style,
        onTextLayout = onTextLayout,
      )
    }
  }
}
