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

package com.google.ai.edge.gallery.customtasks.offlinelens.models

import kotlin.math.max

/** Parsed parameters from a `PP-OCRv6_*_det_onnx/inference.yml` file. */
data class PpOcrV6DetConfig(
  val modelName: String = "PP-OCRv6_small_det",
  val thresh: Float = 0.2f,
  val boxThresh: Float = 0.45f,
  val maxCandidates: Int = 3000,
  val unclipRatio: Float = 1.4f,
  val scale: Float = 1f / 255f,
  val mean: FloatArray = floatArrayOf(0.485f, 0.456f, 0.406f),
  val std: FloatArray = floatArrayOf(0.229f, 0.224f, 0.225f),
  val limitSideLen: Int = 960,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is PpOcrV6DetConfig) return false
    return modelName == other.modelName &&
      thresh == other.thresh &&
      boxThresh == other.boxThresh &&
      maxCandidates == other.maxCandidates &&
      unclipRatio == other.unclipRatio &&
      scale == other.scale &&
      mean.contentEquals(other.mean) &&
      std.contentEquals(other.std) &&
      limitSideLen == other.limitSideLen
  }

  override fun hashCode(): Int {
    var result = modelName.hashCode()
    result = 31 * result + thresh.hashCode()
    result = 31 * result + boxThresh.hashCode()
    result = 31 * result + maxCandidates
    result = 31 * result + unclipRatio.hashCode()
    result = 31 * result + scale.hashCode()
    result = 31 * result + mean.contentHashCode()
    result = 31 * result + std.contentHashCode()
    result = 31 * result + limitSideLen
    return result
  }
}

/** Parsed parameters and CTC character vocabulary from a `PP-OCRv6_*_rec_onnx/inference.yml` file. */
data class PpOcrV6RecConfig(
  val modelName: String = "PP-OCRv6_small_rec",
  val recChannels: Int = 3,
  val recHeight: Int = 48,
  val recWidth: Int = 320,
  /**
   * CTC label lookup aligned with PaddleX `CTCLabelDecode(use_space_char=True)`: index `0` is
   * `"blank"`, `1..N` come from `character_dict`, and `N + 1` is `" "`.
   */
  val vocabulary: List<String>,
)

/**
 * Lightweight, zero-dependency parser for official `PP-OCRv6_*_onnx/inference.yml` configs.
 */
object PpOcrV6ConfigParser {

  fun parseDetConfig(yamlText: String): PpOcrV6DetConfig {
    var modelName = "PP-OCRv6_small_det"
    var thresh = 0.2f
    var boxThresh = 0.45f
    var maxCandidates = 3000
    var unclipRatio = 1.4f
    var scale = 1f / 255f
    val mean = mutableListOf<Float>()
    val std = mutableListOf<Float>()

    var activeListKey = ""
    for (rawLine in yamlText.lineSequence()) {
      val trimmed = rawLine.trim()
      if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

      if (trimmed.startsWith("- ") && activeListKey.isNotEmpty()) {
        val value = trimmed.removePrefix("- ").trim().toFloatOrNull()
        if (value != null) {
          when (activeListKey) {
            "mean" -> if (mean.size < 3) mean.add(value)
            "std" -> if (std.size < 3) std.add(value)
          }
        }
        continue
      }

      if (!trimmed.startsWith("-")) {
        activeListKey = ""
      }

      val colonIdx = trimmed.indexOf(':')
      if (colonIdx <= 0) continue
      val key = trimmed.substring(0, colonIdx).trim()
      val valStr = trimmed.substring(colonIdx + 1).trim()

      when (key) {
        "model_name" -> if (valStr.isNotEmpty()) modelName = unquoteYamlScalar(valStr)
        "thresh" -> valStr.toFloatOrNull()?.let { thresh = it }
        "box_thresh" -> valStr.toFloatOrNull()?.let { boxThresh = it }
        "max_candidates" -> valStr.toIntOrNull()?.let { maxCandidates = max(1, it) }
        "unclip_ratio" -> valStr.toFloatOrNull()?.let { unclipRatio = it }
        "scale" -> parseScaleExpression(valStr)?.let { scale = it }
        "mean" -> {
          mean.clear()
          activeListKey = "mean"
        }
        "std" -> {
          std.clear()
          activeListKey = "std"
        }
      }
    }

    return PpOcrV6DetConfig(
      modelName = modelName,
      thresh = thresh,
      boxThresh = boxThresh,
      maxCandidates = maxCandidates,
      unclipRatio = unclipRatio,
      scale = scale,
      mean = if (mean.size == 3) mean.toFloatArray() else floatArrayOf(0.485f, 0.456f, 0.406f),
      std = if (std.size == 3) std.toFloatArray() else floatArrayOf(0.229f, 0.224f, 0.225f),
    )
  }

  fun parseRecConfig(yamlText: String): PpOcrV6RecConfig {
    var modelName = "PP-OCRv6_small_rec"
    val imageShape = mutableListOf<Int>()
    val dictTokens = mutableListOf<String>()

    var readingImageShape = false
    var inCharacterDict = false
    var dictIndent = -1

    for (rawLine in yamlText.lineSequence()) {
      val trimmed = rawLine.trim()
      if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

      val indent = rawLine.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }

      if (inCharacterDict) {
        if (indent <= dictIndent && !trimmed.startsWith("-")) {
          inCharacterDict = false
        } else {
          val dashPos = rawLine.indexOf('-')
          if (dashPos >= 0 && rawLine.substring(0, dashPos).isBlank()) {
            val afterDash =
              if (dashPos + 1 < rawLine.length && rawLine[dashPos + 1] == ' ') {
                rawLine.substring(dashPos + 2)
              } else {
                rawLine.substring(dashPos + 1)
              }
            dictTokens.add(unquoteYamlScalar(afterDash))
          }
          continue
        }
      }

      if (readingImageShape) {
        if (trimmed.startsWith("- ")) {
          trimmed.removePrefix("- ").trim().toIntOrNull()?.let { imageShape.add(it) }
          continue
        } else {
          readingImageShape = false
        }
      }

      val colonIdx = trimmed.indexOf(':')
      if (colonIdx <= 0) continue
      val key = trimmed.substring(0, colonIdx).trim()
      val valStr = trimmed.substring(colonIdx + 1).trim()

      when (key) {
        "model_name" -> if (valStr.isNotEmpty()) modelName = unquoteYamlScalar(valStr)
        "image_shape" -> {
          imageShape.clear()
          readingImageShape = true
        }
        "character_dict" -> {
          inCharacterDict = true
          dictIndent = indent
        }
      }
    }

    val channels = imageShape.getOrNull(0)?.coerceAtLeast(1) ?: 3
    val height = imageShape.getOrNull(1)?.coerceAtLeast(8) ?: 48
    val width = imageShape.getOrNull(2)?.coerceAtLeast(32) ?: 320

    val vocabulary =
      ArrayList<String>(dictTokens.size + 2).apply {
        add("blank")
        addAll(dictTokens)
        add(" ")
      }

    return PpOcrV6RecConfig(
      modelName = modelName,
      recChannels = channels,
      recHeight = height,
      recWidth = width,
      vocabulary = vocabulary,
    )
  }

  private fun parseScaleExpression(expr: String): Float? {
    val clean = expr.replace(" ", "").trim()
    val slashIdx = clean.indexOf('/')
    if (slashIdx > 0) {
      val num = clean.substring(0, slashIdx).toFloatOrNull()
      val den = clean.substring(slashIdx + 1).toFloatOrNull()
      if (num != null && den != null && den != 0f) {
        return num / den
      }
    }
    return clean.toFloatOrNull()
  }

  internal fun unquoteYamlScalar(raw: String): String {
    if (raw.length >= 2 && raw.first() == '\'' && raw.last() == '\'') {
      return raw.substring(1, raw.length - 1).replace("''", "'")
    }
    if (raw.length >= 2 && raw.first() == '"' && raw.last() == '"') {
      val inner = raw.substring(1, raw.length - 1)
      val sb = StringBuilder(inner.length)
      var i = 0
      while (i < inner.length) {
        val ch = inner[i]
        if (ch == '\\' && i + 1 < inner.length) {
          val next = inner[i + 1]
          when (next) {
            '\\' -> {
              sb.append('\\')
              i += 2
            }
            '"' -> {
              sb.append('"')
              i += 2
            }
            'n' -> {
              sb.append('\n')
              i += 2
            }
            'r' -> {
              sb.append('\r')
              i += 2
            }
            't' -> {
              sb.append('\t')
              i += 2
            }
            else -> {
              sb.append(next)
              i += 2
            }
          }
        } else {
          sb.append(ch)
          i++
        }
      }
      return sb.toString()
    }
    return raw
  }
}
