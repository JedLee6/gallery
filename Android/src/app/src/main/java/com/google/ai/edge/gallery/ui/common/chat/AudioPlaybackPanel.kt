/*
 * Copyright 2025 Google LLC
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

package com.google.ai.edge.gallery.ui.common.chat

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.data.MAX_AUDIO_CLIP_DURATION_SEC
import com.google.ai.edge.gallery.ui.theme.customColors
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "AGAudioPlaybackPanel"
private const val BAR_SPACE = 2
private const val BAR_WIDTH = 2
private const val MIN_BAR_COUNT = 16
private const val MAX_BAR_COUNT = 48

/**
 * A Composable that displays an interactive audio playback panel, including play/stop controls, a
 * draggable & tappable waveform seek bar, and current/total playback timestamps.
 */
@Composable
fun AudioPlaybackPanel(
  audioData: ByteArray,
  sampleRate: Int,
  isRecording: Boolean,
  modifier: Modifier = Modifier,
  onDarkBg: Boolean = false,
) {
  val coroutineScope = rememberCoroutineScope()
  var isPlaying by remember { mutableStateOf(false) }
  val audioTrackState = remember { mutableStateOf<AudioTrack?>(null) }
  val playbackJobState = remember { mutableStateOf<Job?>(null) }
  val durationInSeconds =
    remember(audioData, sampleRate) {
      val bytesPerSample = 2
      val bytesPerFrame = bytesPerSample * 1 // mono
      val totalFrames = audioData.size.toDouble() / bytesPerFrame
      if (sampleRate > 0) totalFrames / sampleRate else 0.0
    }
  val barCount =
    remember(durationInSeconds) {
      val f = (durationInSeconds / MAX_AUDIO_CLIP_DURATION_SEC).coerceIn(0.0, 1.0)
      ((MAX_BAR_COUNT - MIN_BAR_COUNT) * f + MIN_BAR_COUNT).toInt()
    }
  val amplitudeLevels =
    remember(audioData, barCount) { generateAmplitudeLevels(audioData = audioData, barCount = barCount) }
  var playbackProgress by remember(audioData) { mutableFloatStateOf(0f) }
  var isDragging by remember { mutableStateOf(false) }
  var playGeneration by remember { mutableIntStateOf(0) }

  fun stopPlaybackAndReset(resetProgress: Boolean) {
    playGeneration++
    playbackJobState.value?.cancel()
    playbackJobState.value = null
    stopPlayAudio(audioTrackState = audioTrackState)
    isPlaying = false
    if (resetProgress) {
      playbackProgress = 0f
    }
  }

  fun startPlaybackFrom(fraction: Float) {
    val clamped = fraction.coerceIn(0f, 0.995f)
    playGeneration++
    val myGen = playGeneration
    playbackJobState.value?.cancel()
    stopPlayAudio(audioTrackState = audioTrackState)
    isPlaying = true
    playbackProgress = clamped
    playbackJobState.value =
      coroutineScope.launch {
        playAudio(
          audioTrackState = audioTrackState,
          audioData = audioData,
          sampleRate = sampleRate,
          startFraction = clamped,
          onProgress = { p ->
            if (!isDragging && playGeneration == myGen) {
              playbackProgress = p
            }
          },
          onCompletion = {
            if (playGeneration == myGen) {
              playbackProgress = 0f
              isPlaying = false
              playbackJobState.value = null
            }
          },
        )
      }
  }

  // Reset when a new recording is started.
  LaunchedEffect(isRecording) {
    if (isRecording) {
      stopPlaybackAndReset(resetProgress = true)
    }
  }

  // Cleanup on Composable Disposal.
  DisposableEffect(audioData) {
    onDispose {
      stopPlaybackAndReset(resetProgress = true)
    }
  }

  Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
    // Button to play/stop the clip.
    IconButton(
      onClick = {
        if (!isPlaying) {
          startPlaybackFrom(playbackProgress)
        } else {
          stopPlaybackAndReset(resetProgress = false)
        }
      }
    ) {
      Icon(
        if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
        contentDescription =
          stringResource(
            if (isPlaying) R.string.cd_stop_playback_icon else R.string.cd_play_audio_icon
          ),
        tint = if (onDarkBg) Color.White else MaterialTheme.colorScheme.primary,
      )
    }

    // Draggable / tappable amplitude waveform scrubber.
    var graphWidthPx by remember { mutableIntStateOf(1) }
    var wasPlayingBeforeDrag by remember { mutableStateOf(false) }

    AmplitudeBarGraph(
      amplitudeLevels = amplitudeLevels,
      progress = playbackProgress,
      showThumb = playbackProgress > 0f || isPlaying || isDragging,
      modifier =
        Modifier.weight(1f, fill = false)
          .widthIn(min = 96.dp, max = maxOf((barCount * BAR_WIDTH + (barCount - 1) * BAR_SPACE).dp, 180.dp))
          .height(30.dp)
          .onSizeChanged { size -> graphWidthPx = size.width.coerceAtLeast(1) }
          .pointerInput(audioData) {
            detectTapGestures { offset ->
              val fraction = (offset.x / graphWidthPx.toFloat()).coerceIn(0f, 1f)
              playbackProgress = fraction
              startPlaybackFrom(fraction)
            }
          }
          .pointerInput(audioData) {
            detectHorizontalDragGestures(
              onDragStart = { offset ->
                isDragging = true
                wasPlayingBeforeDrag = isPlaying
                if (isPlaying) {
                  playGeneration++
                  playbackJobState.value?.cancel()
                  playbackJobState.value = null
                  stopPlayAudio(audioTrackState = audioTrackState)
                  isPlaying = false
                }
                playbackProgress = (offset.x / graphWidthPx.toFloat()).coerceIn(0f, 1f)
              },
              onHorizontalDrag = { change, _ ->
                change.consume()
                playbackProgress = (change.position.x / graphWidthPx.toFloat()).coerceIn(0f, 1f)
              },
              onDragEnd = {
                isDragging = false
                if (wasPlayingBeforeDrag) {
                  startPlaybackFrom(playbackProgress)
                }
              },
              onDragCancel = {
                isDragging = false
              },
            )
          },
      onDarkBg = onDarkBg,
    )

    // Current / total timestamp.
    val currentSeconds = durationInSeconds * playbackProgress.coerceIn(0f, 1f)
    val timeText =
      if (playbackProgress > 0.005f || isPlaying || isDragging) {
        "${"%.1f".format(currentSeconds)}s / ${"%.1f".format(durationInSeconds)}s"
      } else {
        "${"%.1f".format(durationInSeconds)}s"
      }
    Text(
      text = timeText,
      style = MaterialTheme.typography.labelLarge,
      color = if (onDarkBg) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(start = 10.dp),
    )
  }
}

@Composable
private fun AmplitudeBarGraph(
  amplitudeLevels: List<Float>,
  progress: Float,
  showThumb: Boolean,
  modifier: Modifier = Modifier,
  onDarkBg: Boolean = false,
) {
  val barColor = MaterialTheme.customColors.waveFormBgColor
  val progressColor = if (onDarkBg) Color.White else MaterialTheme.colorScheme.primary

  Canvas(modifier = modifier) {
    val barCount = amplitudeLevels.size
    val barWidth = (size.width - BAR_SPACE.dp.toPx() * (barCount - 1)) / barCount
    val cornerRadius = CornerRadius(x = barWidth, y = barWidth)
    val maxBarHeight = size.height * 0.78f

    drawIntoCanvas { canvas ->
      canvas.saveLayer(size.toRect(), androidx.compose.ui.graphics.Paint())

      amplitudeLevels.forEachIndexed { index, level ->
        val barHeight = (level * maxBarHeight).coerceAtLeast(2f)
        val left = index * (barWidth + BAR_SPACE.dp.toPx())
        drawRoundRect(
          color = barColor,
          topLeft = Offset(x = left, y = size.height / 2 - barHeight / 2),
          size = Size(barWidth, barHeight),
          cornerRadius = cornerRadius,
        )
      }

      val progressWidth = size.width * progress.coerceIn(0f, 1f)
      drawRect(
        color = progressColor,
        topLeft = Offset.Zero,
        size = Size(progressWidth, size.height),
        blendMode = BlendMode.SrcIn,
      )

      canvas.restore()
    }

    if (showThumb) {
      val thumbX = (size.width * progress.coerceIn(0f, 1f)).coerceIn(4.dp.toPx(), size.width - 4.dp.toPx())
      drawCircle(
        color = progressColor,
        radius = 4.5.dp.toPx(),
        center = Offset(thumbX, size.height / 2f),
      )
    }
  }
}

private suspend fun playAudio(
  audioTrackState: MutableState<AudioTrack?>,
  audioData: ByteArray,
  sampleRate: Int,
  startFraction: Float,
  onProgress: (Float) -> Unit,
  onCompletion: () -> Unit,
) {
  Log.d(TAG, "Start playing audio from fraction=$startFraction...")
  var cancelled = false

  try {
    withContext(Dispatchers.IO) {
      val evenTotalBytes = audioData.size and 1.inv()
      if (evenTotalBytes < 2 || sampleRate <= 0) return@withContext
      val bytesPerFrame = 2 // PCM 16-bit Mono
      val rawStartByte = ((startFraction.coerceIn(0f, 0.995f) * evenTotalBytes).toInt()) and 1.inv()
      val startByte = rawStartByte.coerceIn(0, (evenTotalBytes - 2).coerceAtLeast(0))
      val remainingBytes = evenTotalBytes - startByte
      if (remainingBytes < 2) return@withContext

      val totalFrames = evenTotalBytes / bytesPerFrame
      val startFrame = startByte / bytesPerFrame
      val remainingFrames = remainingBytes / bytesPerFrame

      var lastProgressUpdateMs = 0L
      audioTrackState.value?.release()
      val audioTrack =
        AudioTrack.Builder()
          .setAudioAttributes(
            AudioAttributes.Builder()
              .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
              .setUsage(AudioAttributes.USAGE_MEDIA)
              .build()
          )
          .setAudioFormat(
            AudioFormat.Builder()
              .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
              .setSampleRate(sampleRate)
              .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
              .build()
          )
          .setTransferMode(AudioTrack.MODE_STATIC)
          .setBufferSizeInBytes(remainingBytes)
          .build()

      audioTrackState.value = audioTrack
      audioTrack.write(audioData, startByte, remainingBytes)
      audioTrack.play()

      while (isActive && audioTrack.playState == AudioTrack.PLAYSTATE_PLAYING) {
        val currentFrames = audioTrack.playbackHeadPosition
        if (currentFrames >= remainingFrames) {
          break
        }
        val overallFrames = startFrame + currentFrames
        val progress = (overallFrames.toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f)
        val curMs = System.currentTimeMillis()
        if (curMs - lastProgressUpdateMs > 30) {
          onProgress(progress)
          lastProgressUpdateMs = curMs
        }
      }

      if (isActive) {
        runCatching { audioTrackState.value?.stop() }
      }
    }
  } catch (e: CancellationException) {
    cancelled = true
    throw e
  } catch (e: Exception) {
    // Ignore
  } finally {
    if (!cancelled) {
      onProgress(1f)
      onCompletion()
    }
  }
}

private fun stopPlayAudio(audioTrackState: MutableState<AudioTrack?>) {
  Log.d(TAG, "Stopping playing audio...")

  val audioTrack = audioTrackState.value
  runCatching { audioTrack?.stop() }
  runCatching { audioTrack?.release() }
  audioTrackState.value = null
}

/**
 * Processes a raw PCM 16-bit audio byte array to generate a list of normalized amplitude levels for
 * visualization.
 */
private fun generateAmplitudeLevels(audioData: ByteArray, barCount: Int): List<Float> {
  if (audioData.isEmpty() || barCount <= 0) {
    return List(barCount.coerceAtLeast(1)) { 0f }
  }

  val shortBuffer = ByteBuffer.wrap(audioData).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
  val samples = ShortArray(shortBuffer.remaining())
  shortBuffer.get(samples)

  if (samples.isEmpty()) {
    return List(barCount) { 0f }
  }

  val chunkSize = (samples.size / barCount).coerceAtLeast(1)
  val amplitudeLevels = mutableListOf<Float>()

  for (i in 0 until barCount) {
    val chunkStart = i * chunkSize
    if (chunkStart >= samples.size) {
      amplitudeLevels.add(0f)
      continue
    }
    val chunkEnd = (chunkStart + chunkSize).coerceAtMost(samples.size)

    var maxAmplitudeInChunk = 0.0

    for (j in chunkStart until chunkEnd) {
      val sampleAbs = kotlin.math.abs(samples[j].toDouble())
      if (sampleAbs > maxAmplitudeInChunk) {
        maxAmplitudeInChunk = sampleAbs
      }
    }

    val normalizedRms = (maxAmplitudeInChunk / Short.MAX_VALUE).toFloat().coerceIn(0f, 1f)
    amplitudeLevels.add(normalizedRms)
  }

  val maxVal = amplitudeLevels.max()
  if (maxVal == 0f) {
    return amplitudeLevels
  }
  val scaleFactor = 0.9f / maxVal
  return amplitudeLevels.map { it * scaleFactor }
}
