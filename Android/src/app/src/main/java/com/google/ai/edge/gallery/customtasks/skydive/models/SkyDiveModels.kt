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

package com.google.ai.edge.gallery.customtasks.skydive.models

import android.graphics.Bitmap
import com.google.ai.edge.gallery.customtasks.livechat.models.SilenceEndpointStatus
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.SpeechEngineError
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.services.asr.AsrDefaults
import com.google.ai.edge.gallery.services.asr.AsrEngineType
import com.google.ai.edge.gallery.services.asr.AsrLanguageControlMode
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Locale
import kotlin.math.roundToInt

const val SKYDIVE_MAX_STEPS_PER_COMMAND = 24
const val SKYDIVE_MAX_NODES_IN_PROMPT = 65

enum class SkyDivePhase {
  IDLE,
  LISTENING,
  EXECUTING,
  COMPLETED,
  ERROR,
  CANCELLED,
}

data class SkyDivePermissionState(
  val hasAccessibility: Boolean = false,
  val hasOverlay: Boolean = false,
  val hasRecordAudio: Boolean = false,
) {
  val allReady: Boolean
    get() = hasAccessibility && hasOverlay && hasRecordAudio
}

data class ScreenNodeInfo(
  val id: Int,
  val roleTag: String,
  val text: String = "",
  val contentDescription: String = "",
  val resourceIdShort: String = "",
  val classNameShort: String = "",
  val leftPx: Int = 0,
  val topPx: Int = 0,
  val rightPx: Int = 0,
  val bottomPx: Int = 0,
  val centerX: Int = 0,
  val centerY: Int = 0,
  val normalizedCenterX: Int = 0,
  val normalizedCenterY: Int = 0,
  val isClickable: Boolean = false,
  val isEditable: Boolean = false,
  val isScrollable: Boolean = false,
  val isFocused: Boolean = false,
  val isChecked: Boolean = false,
  val isSelected: Boolean = false,
  val isPassword: Boolean = false,
) {
  fun toPromptLine(): String {
    val labelParts = buildList {
      val cleanText =
        if (isPassword) "<password>" else text.replace('\n', ' ').replace(Regex("\\s+"), " ").trim().take(64)
      val cleanDesc =
        contentDescription.replace('\n', ' ').replace(Regex("\\s+"), " ").trim().take(64)
      val primary = cleanText.ifEmpty { cleanDesc }
      if (primary.isNotEmpty()) {
        add("\"$primary\"")
      }
      if (cleanText.isNotEmpty() && cleanDesc.isNotEmpty() && !cleanDesc.equals(cleanText, ignoreCase = true)) {
        add("desc=\"$cleanDesc\"")
      }
    }
    val flags = buildList {
      if (isEditable) add("editable")
      if (isClickable) add("clickable")
      if (isScrollable) add("scrollable")
      if (isFocused) add("focused")
      if (isChecked) add("checked")
      if (isSelected) add("selected")
    }
    return buildString {
      append('[').append(id).append("] ").append(roleTag)
      if (labelParts.isNotEmpty()) {
        append(' ').append(labelParts.joinToString(" "))
      }
      if (resourceIdShort.isNotBlank()) {
        append(" id=").append(resourceIdShort)
      }
      append(" @(").append(normalizedCenterX).append(',').append(normalizedCenterY).append(')')
      if (flags.isNotEmpty()) {
        append(' ').append(flags.joinToString(","))
      }
    }
  }
}

data class ScreenSnapshot(
  val packageName: String = "",
  val appName: String = "",
  val screenWidthPx: Int = 1080,
  val screenHeightPx: Int = 2400,
  val capturedTimestampMs: Long = 0L,
  val nodes: List<ScreenNodeInfo> = emptyList(),
) {
  fun toPromptDescription(matchingApps: List<AppLaunchTarget> = emptyList()): String {
    val activeLabel =
      when {
        appName.isNotBlank() && packageName.isNotBlank() -> "$appName ($packageName)"
        packageName.isNotBlank() -> packageName
        else -> "Unknown window"
      }
    return buildString {
      appendLine("Active App: $activeLabel")
      appendLine("Screen Size: ${screenWidthPx}x${screenHeightPx} (normalized coordinates 0..1000)")
      if (matchingApps.isNotEmpty()) {
        appendLine(
          "Relevant Installed Apps: " +
            matchingApps.joinToString(", ") { "${it.label} (${it.packageName})" }
        )
      }
      if (nodes.isEmpty()) {
        appendLine("UI Elements: (none detected)")
      } else {
        appendLine("UI Elements:")
        nodes.take(SKYDIVE_MAX_NODES_IN_PROMPT).forEach { node ->
          appendLine(node.toPromptLine())
        }
      }
    }.trim()
  }
}

data class AppLaunchTarget(
  val label: String,
  val packageName: String,
  val activityName: String = "",
)

object InstalledAppMatcher {

  private val NOISE_WORDS =
    setOf("app", "application", "the", "open", "launch", "start", "please", "on", "phone")

  private val SYNONYM_HINTS =
    mapOf(
      "yt" to listOf("youtube"),
      "you tube" to listOf("youtube"),
      "油管" to listOf("youtube"),
      "设置" to listOf("settings"),
      "einstellungen" to listOf("settings"),
      "相机" to listOf("camera"),
      "浏览器" to listOf("chrome", "browser"),
      "地图" to listOf("maps", "amap", "baidu"),
      "邮件" to listOf("gmail", "mail", "email"),
      "短信" to listOf("messages", "sms"),
      "电话" to listOf("phone", "dialer"),
      "计算器" to listOf("calculator"),
      "闹钟" to listOf("clock"),
    )

  internal fun normalizeForMatch(raw: String): String =
    raw.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9\\u4e00-\\u9fff\\s]"), " ").replace(Regex("\\s+"), " ").trim()

  internal fun cleanAppQuery(rawQuery: String): String {
    val norm = normalizeForMatch(rawQuery)
    val tokens = norm.split(' ').filter { it.isNotBlank() && it !in NOISE_WORDS }
    return if (tokens.isNotEmpty()) tokens.joinToString(" ") else norm
  }

  fun findBestApp(rawQuery: String, installedApps: List<AppLaunchTarget>): AppLaunchTarget? {
    if (installedApps.isEmpty()) return null
    val cleaned = cleanAppQuery(rawQuery)
    if (cleaned.isBlank()) return null

    val candidateTerms = buildList {
      add(cleaned)
      SYNONYM_HINTS[cleaned]?.let { addAll(it) }
    }

    var bestApp: AppLaunchTarget? = null
    var bestScore = 0
    for (app in installedApps) {
      val normLabel = normalizeForMatch(app.label)
      val compactLabel = normLabel.replace(" ", "")
      val normPkg = app.packageName.lowercase(Locale.ROOT)
      val pkgSegments = normPkg.split('.')

      var appScore = 0
      for ((idx, term) in candidateTerms.withIndex()) {
        val termCompact = term.replace(" ", "")
        val weightMultiplier = if (idx == 0) 1 else 1 // alias match is equally valid
        val termTokens = term.split(' ').filter { it.isNotBlank() }
        val score =
          when {
            normLabel == term || compactLabel == termCompact -> 1000
            normLabel.startsWith(term) || term.startsWith(normLabel) && normLabel.length >= 3 -> 700
            termCompact.length >= 3 && compactLabel.contains(termCompact) -> 550
            termTokens.isNotEmpty() && termTokens.all { tok -> normLabel.split(' ').contains(tok) } -> 480
            termCompact.length >= 3 && pkgSegments.any { seg -> seg == termCompact } -> 420
            termCompact.length >= 4 && normPkg.contains(termCompact) -> 260
            else -> 0
          } * weightMultiplier
        if (score > appScore) appScore = score
      }

      if (appScore > bestScore) {
        bestScore = appScore
        bestApp = app
      }
    }
    return bestApp
  }

  fun findRelatedAppsForGoal(
    goal: String,
    installedApps: List<AppLaunchTarget>,
    limit: Int = 8,
  ): List<AppLaunchTarget> {
    if (goal.isBlank() || installedApps.isEmpty()) return emptyList()
    val normGoal = normalizeForMatch(goal)
    val compactGoal = normGoal.replace(" ", "")
    val scored =
      installedApps.mapNotNull { app ->
        val normLabel = normalizeForMatch(app.label)
        val compactLabel = normLabel.replace(" ", "")
        if (normLabel.length < 2) return@mapNotNull null
        var score = 0
        if (compactLabel.length >= 3 && compactGoal.contains(compactLabel)) {
          score += 500 + compactLabel.length
        } else {
          val labelTokens = normLabel.split(' ').filter { it.length >= 3 }
          val hitCount = labelTokens.count { tok -> normGoal.contains(tok) }
          if (hitCount > 0) {
            score += hitCount * 200
          }
        }
        SYNONYM_HINTS.forEach { (alias, targets) ->
          if (normGoal.contains(alias) && targets.any { t -> compactLabel.contains(t) }) {
            score += 350
          }
        }
        if (score > 0) app to score else null
      }
    return scored.sortedByDescending { it.second }.take(limit).map { it.first }
  }
}

sealed class SkyDiveAction {
  abstract val humanSummary: String

  data class OpenApp(val appName: String, val reason: String = "") : SkyDiveAction() {
    override val humanSummary: String
      get() = "Open app: $appName"
  }

  data class TapNode(val nodeId: Int, val reason: String = "") : SkyDiveAction() {
    override val humanSummary: String
      get() = "Tap element [$nodeId]"
  }

  data class TapCoordinates(val normX: Int, val normY: Int, val reason: String = "") :
    SkyDiveAction() {
    override val humanSummary: String
      get() = "Tap screen @($normX,$normY)"
  }

  data class TypeText(
    val nodeId: Int?,
    val text: String,
    val submit: Boolean = true,
    val reason: String = "",
  ) : SkyDiveAction() {
    override val humanSummary: String
      get() =
        if (nodeId != null) {
          "Type \"$text\" into [$nodeId]${if (submit) " + submit" else ""}"
        } else {
          "Type \"$text\"${if (submit) " + submit" else ""}"
        }
  }

  data class Scroll(
    val direction: String,
    val nodeId: Int? = null,
    val reason: String = "",
  ) : SkyDiveAction() {
    override val humanSummary: String
      get() = "Scroll $direction"
  }

  /**
   * Direct physical finger swipe gesture in [direction] (`left`, `right`, `up`, `down`), centered
   * around normalized `(normX, normY)`. Ideal for games like 2048, carousels, and canvases.
   */
  data class SwipeDirection(
    val direction: String,
    val normX: Int = 500,
    val normY: Int = 520,
    val reason: String = "",
  ) : SkyDiveAction() {
    override val humanSummary: String
      get() = "Swipe $direction"
  }

  /** Arbitrary start-to-end finger swipe across normalized `[0..1000]` coordinates. */
  data class SwipeCoordinates(
    val startNormX: Int,
    val startNormY: Int,
    val endNormX: Int,
    val endNormY: Int,
    val reason: String = "",
  ) : SkyDiveAction() {
    override val humanSummary: String
      get() = "Swipe @($startNormX,$startNormY)->@($endNormX,$endNormY)"
  }

  /** Multi-direction rapid swipe chain executed consecutively (e.g. for 2048 / game moves). */
  data class SwipeSequence(
    val directions: List<String>,
    val normX: Int = 500,
    val normY: Int = 520,
    val reason: String = "",
  ) : SkyDiveAction() {
    override val humanSummary: String
      get() = "Swipes: ${directions.joinToString(" -> ")}"
  }

  data class PressBack(val reason: String = "") : SkyDiveAction() {
    override val humanSummary: String
      get() = "Press Back"
  }

  data class PressHome(val reason: String = "") : SkyDiveAction() {
    override val humanSummary: String
      get() = "Press Home"
  }

  data class PressRecents(val reason: String = "") : SkyDiveAction() {
    override val humanSummary: String
      get() = "Open Recents"
  }

  data class Wait(val durationMs: Long = 1200L, val reason: String = "") : SkyDiveAction() {
    override val humanSummary: String
      get() = "Wait ${durationMs}ms"
  }

  data class Done(val summary: String) : SkyDiveAction() {
    override val humanSummary: String
      get() = "Done: $summary"
  }

  data class Fail(val summary: String) : SkyDiveAction() {
    override val humanSummary: String
      get() = "Stopped: $summary"
  }
}

object SkyDiveActionParser {

  internal fun stripThinkingAndFences(raw: String): String {
    var cleaned = raw.trim()
    cleaned = cleaned.replace(Regex("(?is)<thought>.*?</thought>"), "")
    cleaned = cleaned.replace(Regex("(?is)<thinking>.*?</thinking>"), "")
    if (cleaned.contains("</thought>", ignoreCase = true)) {
      cleaned = cleaned.substringAfterLast("</thought>")
    }
    if (cleaned.contains("```")) {
      cleaned =
        cleaned
          .replace(Regex("(?i)```json\\s*"), "")
          .replace("```", "")
    }
    return cleaned.trim()
  }

  internal fun extractFirstJsonObjectString(text: String): String? {
    val start = text.indexOf('{')
    if (start < 0) return null
    var depth = 0
    var inString = false
    var escaped = false
    for (i in start until text.length) {
      val ch = text[i]
      if (escaped) {
        escaped = false
        continue
      }
      if (ch == '\\' && inString) {
        escaped = true
        continue
      }
      if (ch == '"') {
        inString = !inString
        continue
      }
      if (!inString) {
        if (ch == '{') depth++
        else if (ch == '}') {
          depth--
          if (depth == 0) {
            return text.substring(start, i + 1)
          }
        }
      }
    }
    return null
  }

  fun parse(
    rawResponse: String,
    screenWidthPx: Int = 1080,
    screenHeightPx: Int = 2400,
  ): SkyDiveAction? {
    val stripped = stripThinkingAndFences(rawResponse)
    val jsonStr = extractFirstJsonObjectString(stripped) ?: return null
    val normalizedJson = jsonStr.replace(Regex(",\\s*([}\\]])"), "$1")
    val element: JsonElement =
      runCatching { JsonParser.parseString(normalizedJson) }.getOrNull() ?: return null
    val obj = element.takeIf { it.isJsonObject }?.asJsonObject ?: return null

    val rawAction =
      firstString(obj, "action", "type", "tool", "command", "op", "name")
        ?.trim()
        ?.lowercase(Locale.ROOT)
        .orEmpty()
    val reason = firstString(obj, "reason", "thought", "explanation", "note").orEmpty()
    val nodeId = firstNodeId(obj, "node", "node_id", "nodeId", "id", "element", "index", "target")

    return when (rawAction) {
      "open_app", "launch_app", "start_app", "open", "launch" -> {
        val appName =
          firstString(obj, "app", "app_name", "appName", "package", "package_name", "target_app")
            .orEmpty()
            .trim()
        when {
          appName.isNotEmpty() -> SkyDiveAction.OpenApp(appName = appName, reason = reason)
          nodeId != null -> SkyDiveAction.TapNode(nodeId = nodeId, reason = reason)
          else -> null
        }
      }
      "tap", "click", "press", "select", "tap_node", "click_node" -> {
        if (nodeId != null) {
          SkyDiveAction.TapNode(nodeId = nodeId, reason = reason)
        } else {
          val x = firstNormalizedAxis(obj, screenWidthPx, "x", "norm_x", "center_x")
          val y = firstNormalizedAxis(obj, screenHeightPx, "y", "norm_y", "center_y")
          if (x != null && y != null) {
            SkyDiveAction.TapCoordinates(normX = x, normY = y, reason = reason)
          } else {
            null
          }
        }
      }
      "tap_xy", "click_xy", "tap_coordinates", "tap_point", "click_at", "tap_at" -> {
        val x = firstNormalizedAxis(obj, screenWidthPx, "x", "norm_x", "center_x")
        val y = firstNormalizedAxis(obj, screenHeightPx, "y", "norm_y", "center_y")
        if (x != null && y != null) {
          SkyDiveAction.TapCoordinates(normX = x, normY = y, reason = reason)
        } else if (nodeId != null) {
          SkyDiveAction.TapNode(nodeId = nodeId, reason = reason)
        } else {
          null
        }
      }
      "type", "type_text", "input", "input_text", "set_text", "enter_text", "search" -> {
        val text =
          firstString(obj, "text", "query", "keyword", "value", "input", "content")
            .orEmpty()
        val submit = firstBoolean(obj, "submit", "enter", "press_enter", "confirm") ?: true
        if (text.isNotEmpty()) {
          SkyDiveAction.TypeText(
            nodeId = nodeId,
            text = text,
            submit = submit,
            reason = reason,
          )
        } else if (nodeId != null) {
          SkyDiveAction.TapNode(nodeId = nodeId, reason = reason)
        } else {
          null
        }
      }
      "scroll" -> {
        val dir = normalizeDirection(firstString(obj, "direction", "dir"))
        SkyDiveAction.Scroll(direction = dir, nodeId = nodeId, reason = reason)
      }
      "swipe", "fling", "slide", "move" -> {
        val dirs = firstStringList(obj, "directions", "moves", "sequence")
        if (dirs.size >= 2) {
          val cx = firstNormalizedAxis(obj, screenWidthPx, "x", "norm_x", "center_x") ?: 500
          val cy = firstNormalizedAxis(obj, screenHeightPx, "y", "norm_y", "center_y") ?: 520
          SkyDiveAction.SwipeSequence(
            directions = dirs.take(6).map(::normalizeDirection),
            normX = cx,
            normY = cy,
            reason = reason,
          )
        } else {
          val x1 = firstNormalizedAxis(obj, screenWidthPx, "x1", "start_x", "from_x")
          val y1 = firstNormalizedAxis(obj, screenHeightPx, "y1", "start_y", "from_y")
          val x2 = firstNormalizedAxis(obj, screenWidthPx, "x2", "end_x", "to_x")
          val y2 = firstNormalizedAxis(obj, screenHeightPx, "y2", "end_y", "to_y")
          if (x1 != null && y1 != null && x2 != null && y2 != null) {
            SkyDiveAction.SwipeCoordinates(
              startNormX = x1,
              startNormY = y1,
              endNormX = x2,
              endNormY = y2,
              reason = reason,
            )
          } else {
            val dir =
              normalizeDirection(
                dirs.firstOrNull() ?: firstString(obj, "direction", "dir")
              )
            val cx = firstNormalizedAxis(obj, screenWidthPx, "x", "norm_x", "center_x") ?: 500
            val cy = firstNormalizedAxis(obj, screenHeightPx, "y", "norm_y", "center_y") ?: 520
            SkyDiveAction.SwipeDirection(direction = dir, normX = cx, normY = cy, reason = reason)
          }
        }
      }
      "swipe_xy", "drag" -> {
        val x1 = firstNormalizedAxis(obj, screenWidthPx, "x1", "start_x", "from_x")
        val y1 = firstNormalizedAxis(obj, screenHeightPx, "y1", "start_y", "from_y")
        val x2 = firstNormalizedAxis(obj, screenWidthPx, "x2", "end_x", "to_x")
        val y2 = firstNormalizedAxis(obj, screenHeightPx, "y2", "end_y", "to_y")
        if (x1 != null && y1 != null && x2 != null && y2 != null) {
          SkyDiveAction.SwipeCoordinates(
            startNormX = x1,
            startNormY = y1,
            endNormX = x2,
            endNormY = y2,
            reason = reason,
          )
        } else {
          val dir = normalizeDirection(firstString(obj, "direction", "dir"))
          SkyDiveAction.SwipeDirection(direction = dir, reason = reason)
        }
      }
      "swipe_sequence", "multi_swipe", "game_moves" -> {
        val dirs = firstStringList(obj, "directions", "moves", "sequence")
        if (dirs.isNotEmpty()) {
          val cx = firstNormalizedAxis(obj, screenWidthPx, "x", "norm_x", "center_x") ?: 500
          val cy = firstNormalizedAxis(obj, screenHeightPx, "y", "norm_y", "center_y") ?: 520
          SkyDiveAction.SwipeSequence(
            directions = dirs.take(6).map(::normalizeDirection),
            normX = cx,
            normY = cy,
            reason = reason,
          )
        } else {
          null
        }
      }
      "back", "press_back", "navigate_back", "go_back" -> SkyDiveAction.PressBack(reason = reason)
      "home", "press_home", "go_home" -> SkyDiveAction.PressHome(reason = reason)
      "recents", "press_recents", "recent_apps" -> SkyDiveAction.PressRecents(reason = reason)
      "wait", "sleep", "pause" -> {
        val ms = (firstLong(obj, "ms", "duration_ms", "durationMs", "wait_ms") ?: 1200L)
          .coerceIn(300L, 5_000L)
        SkyDiveAction.Wait(durationMs = ms, reason = reason)
      }
      "done", "finish", "finished", "complete", "completed", "success" -> {
        val summary =
          firstString(obj, "summary", "message", "result", "reason")
            ?.takeIf { it.isNotBlank() } ?: "Completed"
        SkyDiveAction.Done(summary = summary)
      }
      "fail", "failed", "error", "impossible", "cannot" -> {
        val summary =
          firstString(obj, "summary", "message", "error", "reason")
            ?.takeIf { it.isNotBlank() } ?: "Unable to complete command"
        SkyDiveAction.Fail(summary = summary)
      }
      else -> null
    }
  }

  private fun firstString(obj: JsonObject, vararg keys: String): String? {
    for (k in keys) {
      val v = obj.get(k)
      if (v != null && v.isJsonPrimitive && v.asJsonPrimitive.isString) {
        return v.asString
      }
    }
    return null
  }

  private fun firstInt(obj: JsonObject, vararg keys: String): Int? {
    for (k in keys) {
      val v = obj.get(k) ?: continue
      if (!v.isJsonPrimitive) continue
      val p = v.asJsonPrimitive
      if (p.isNumber) return p.asInt
      if (p.isString) {
        p.asString.replace(Regex("[^0-9-]"), "").toIntOrNull()?.let { return it }
      }
    }
    return null
  }

  private fun firstLong(obj: JsonObject, vararg keys: String): Long? {
    for (k in keys) {
      val v = obj.get(k) ?: continue
      if (!v.isJsonPrimitive) continue
      val p = v.asJsonPrimitive
      if (p.isNumber) return p.asLong
      if (p.isString) {
        p.asString.replace(Regex("[^0-9-]"), "").toLongOrNull()?.let { return it }
      }
    }
    return null
  }

  private fun firstNodeId(obj: JsonObject, vararg keys: String): Int? =
    firstInt(obj, *keys)?.takeIf { it > 0 }

  private fun firstBoolean(obj: JsonObject, vararg keys: String): Boolean? {
    for (k in keys) {
      val v = obj.get(k) ?: continue
      if (!v.isJsonPrimitive) continue
      val p = v.asJsonPrimitive
      if (p.isBoolean) return p.asBoolean
      if (p.isString) {
        when (p.asString.trim().lowercase(Locale.ROOT)) {
          "true", "1", "yes" -> return true
          "false", "0", "no" -> return false
        }
      }
    }
    return null
  }

  private fun normalizeDirection(rawDir: String?): String =
    when (rawDir?.trim()?.lowercase(Locale.ROOT)) {
      "up", "down", "left", "right" -> rawDir.trim().lowercase(Locale.ROOT)
      "forward" -> "down"
      "backward", "back" -> "up"
      else -> "down"
    }

  private fun firstStringList(obj: JsonObject, vararg keys: String): List<String> {
    for (k in keys) {
      val el = obj.get(k) ?: continue
      if (el.isJsonArray) {
        val list =
          el.asJsonArray.mapNotNull { item ->
            if (item.isJsonPrimitive && item.asJsonPrimitive.isString) item.asString.trim()
            else null
          }.filter { it.isNotEmpty() }
        if (list.isNotEmpty()) return list
      }
    }
    return emptyList()
  }

  private fun firstNormalizedAxis(
    obj: JsonObject,
    screenDimPx: Int,
    vararg keys: String,
  ): Int? {
    for (k in keys) {
      val el = obj.get(k) ?: continue
      if (!el.isJsonPrimitive) continue
      val p = el.asJsonPrimitive
      val value =
        when {
          p.isNumber -> p.asFloat
          p.isString -> p.asString.replace(Regex("[^0-9.-]"), "").toFloatOrNull()
          else -> null
        } ?: continue
      if (!value.isFinite()) continue
      return when {
        value > 0f && value < 1f -> (value * 1000f).roundToInt().coerceIn(0, 1000)
        value > 1000f && screenDimPx > 1000 ->
          ((value / screenDimPx.toFloat()) * 1000f).roundToInt().coerceIn(0, 1000)
        else -> value.roundToInt().coerceIn(0, 1000)
      }
    }
    return null
  }
}

object SkyDivePromptBuilder {

  const val SYSTEM_INSTRUCTION =
    """You are SkyDive, an autonomous Android phone control AI using both Accessibility UI inspection and visual screen perception (when a screenshot image is attached).
Respond with EXACTLY ONE JSON object for the very next UI action and NOTHING ELSE (no markdown, no prose outside JSON).

Allowed actions:
- {"action":"open_app","app":"App Name","reason":"short reason"}
- {"action":"tap","node":12,"reason":"short reason"}
- {"action":"tap_xy","x":500,"y":300,"reason":"tap visual icon/button at normalized [0..1000] coordinates"}
- {"action":"type","node":5,"text":"query or message","submit":true,"reason":"short reason"}
- {"action":"swipe","direction":"left|right|up|down","x":500,"y":520,"reason":"move finger directly in direction (ideal for games like 2048 or carousels)"}
- {"action":"swipe_sequence","directions":["left","down","right","down"],"reason":"up to 4 rapid swipes in order for games like 2048"}
- {"action":"swipe_xy","x1":700,"y1":550,"x2":250,"y2":550,"reason":"custom swipe from (x1,y1) to (x2,y2)"}
- {"action":"scroll","direction":"down|up|left|right","reason":"scroll scrollable lists or web pages"}
- {"action":"back","reason":"short reason"}
- {"action":"home","reason":"short reason"}
- {"action":"wait","ms":1200,"reason":"short reason"}
- {"action":"done","summary":"short result summary"}
- {"action":"fail","summary":"why task cannot proceed"}

Rules:
1. When a screenshot is attached, visually examine the full screen in normalized [0..1000] coordinates (top-left=(0,0), center=(500,500), bottom-right=(1000,1000)).
2. If an icon or game control (such as a 2048 Undo arrow, Restart button, toolbar icon, or WebView/Canvas control) has no matching Accessibility [node] or lacks clickable text, use "tap_xy" at its visual center (x, y)!
3. For games like 2048 or sliding boards: use "swipe" (finger moves in exact tile direction: "left", "right", "up", "down") or "swipe_sequence" (e.g. ["left","down","right","down"]) centered around the board, rather than "scroll".
4. Prefer "open_app" first if the requested app is not already the Active App.
5. Call "done" only when the requested outcome or goal has been completed."""

  fun buildStepPrompt(
    goal: String,
    snapshot: ScreenSnapshot,
    stepNumber: Int,
    maxSteps: Int,
    actionHistory: List<String>,
    matchingApps: List<AppLaunchTarget> = emptyList(),
    hasVisualScreenshot: Boolean = false,
    nudge: String? = null,
  ): String =
    buildString {
      appendLine("User Goal: $goal")
      appendLine("Step: $stepNumber / $maxSteps")
      if (hasVisualScreenshot) {
        appendLine("Visual Input: Live phone screenshot attached (top-left=0,0, bottom-right=1000,1000). Use tap_xy or swipe for visual/canvas controls.")
      }
      if (actionHistory.isNotEmpty()) {
        appendLine("Previous Actions:")
        actionHistory.takeLast(6).forEach { appendLine("- $it") }
      }
      if (!nudge.isNullOrBlank()) {
        appendLine("Important Hint: $nudge")
      }
      appendLine()
      appendLine(snapshot.toPromptDescription(matchingApps = matchingApps))
      appendLine()
      append("Output the single next JSON action object now:")
    }
}

data class SkyDiveStepLog(
  val stepNumber: Int,
  val actionLabel: String,
  val detail: String,
  val success: Boolean = true,
  val timestampMs: Long = System.currentTimeMillis(),
)

data class SkyDiveCommandRun(
  val id: String,
  val command: String,
  val statusSummary: String,
  val isSuccess: Boolean,
  val timestampMs: Long,
  val steps: List<SkyDiveStepLog> = emptyList(),
)

data class SkyDiveUiState(
  val phase: SkyDivePhase = SkyDivePhase.IDLE,
  val permissions: SkyDivePermissionState = SkyDivePermissionState(),
  val isOverlayEnabled: Boolean = false,
  val isOverlayCollapsed: Boolean = false,
  val isVisualVisionEnabled: Boolean = true,
  val isScreenShareActive: Boolean = false,
  val latestScreenPreview: Bitmap? = null,
  val selectedAiModel: Model? = null,
  val availableAiModels: List<Model> = emptyList(),
  val isInitializingAiModel: Boolean = false,
  val asrModelName: String = "System Speech",
  val asrEngineType: AsrEngineType = AsrEngineType.SYSTEM_DEFAULT,
  val asrLanguageControlMode: AsrLanguageControlMode = AsrLanguageControlMode.AUTO_OR_FORCED,
  val availableAsrLanguages: List<Language> = emptyList(),
  val asrLanguageCode: String = AsrDefaults.LANGUAGE_CODE,
  val asrReadiness: SpeechEngineReadiness = SpeechEngineReadiness.WARMING,
  val speechEngineError: SpeechEngineError? = null,
  val commandDraft: String = "",
  val liveTranscriptConfirmed: String = "",
  val liveTranscriptInterim: String = "",
  val audioLevel: Float = 0f,
  val autoSendOnPause: Boolean = true,
  val silenceEndpointStatus: SilenceEndpointStatus = SilenceEndpointStatus(),
  val currentStepNumber: Int = 0,
  val maxSteps: Int = SKYDIVE_MAX_STEPS_PER_COMMAND,
  val statusMessage: String = "",
  val activeAppName: String = "",
  val liveStepLogs: List<SkyDiveStepLog> = emptyList(),
  val historyRuns: List<SkyDiveCommandRun> = emptyList(),
  val errorMessage: String? = null,
) {
  val isExecuting: Boolean
    get() = phase == SkyDivePhase.EXECUTING

  val isListening: Boolean
    get() = phase == SkyDivePhase.LISTENING
}
