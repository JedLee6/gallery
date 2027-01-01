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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkyDiveActionParserAndScreenTest {

  @Test
  fun parseExtractsOpenAppFromMarkdownFencesAndThinkingTags() {
    val raw =
      """
      <thought>
      User wants YouTube first. Let's call open_app.
      </thought>
      ```json
      {"action": "open_app", "app": "YouTube", "reason": "Open YouTube first"}
      ```
      """.trimIndent()
    val parsed = SkyDiveActionParser.parse(raw)
    assertTrue(parsed is SkyDiveAction.OpenApp)
    val open = parsed as SkyDiveAction.OpenApp
    assertEquals("YouTube", open.appName)
    assertEquals("Open YouTube first", open.reason)
  }

  @Test
  fun parseSupportsTapAliasesTypeSubmitAndScrollDirections() {
    val clickAlias =
      SkyDiveActionParser.parse("""Here is next step: {"action":"click","element":"[14]","reason":"Search"}""")
    assertEquals(SkyDiveAction.TapNode(nodeId = 14, reason = "Search"), clickAlias)

    val typeCmd =
      SkyDiveActionParser.parse(
        """{"action":"type","node":5,"keyword":"AI Dance","submit":true,"reason":"Search AI Dance",}"""
      )
    assertEquals(
      SkyDiveAction.TypeText(nodeId = 5, text = "AI Dance", submit = true, reason = "Search AI Dance"),
      typeCmd,
    )

    val scrollBack = SkyDiveActionParser.parse("""{"action":"scroll","direction":"backward"}""")
    assertEquals(SkyDiveAction.Scroll(direction = "up"), scrollBack)

    val done = SkyDiveActionParser.parse("""{"action":"finished","summary":"Showing AI Dance results"}""")
    assertEquals(SkyDiveAction.Done("Showing AI Dance results"), done)

    assertNull(SkyDiveActionParser.parse("no json at all here"))
  }

  @Test
  fun installedAppMatcherFindsBestAppForNaturalCommands() {
    val apps =
      listOf(
        AppLaunchTarget(label = "YouTube", packageName = "com.google.android.youtube"),
        AppLaunchTarget(label = "YouTube Music", packageName = "com.google.android.apps.youtube.music"),
        AppLaunchTarget(label = "Chrome", packageName = "com.android.chrome"),
        AppLaunchTarget(label = "Settings", packageName = "com.android.settings"),
      )

    val yt = InstalledAppMatcher.findBestApp("the Youtube App", apps)
    assertNotNull(yt)
    assertEquals("com.google.android.youtube", yt!!.packageName)

    val related =
      InstalledAppMatcher.findRelatedAppsForGoal("Open the Youtube App and search AI Dance", apps)
    assertTrue(related.any { it.packageName == "com.google.android.youtube" })
  }

  @Test
  fun screenSnapshotAndPromptBuilderMaskPasswordsAndFormatCompactly() {
    val snapshot =
      ScreenSnapshot(
        packageName = "com.google.android.youtube",
        appName = "YouTube",
        screenWidthPx = 1080,
        screenHeightPx = 2400,
        nodes =
          listOf(
            ScreenNodeInfo(
              id = 1,
              roleTag = "BTN",
              contentDescription = "Search",
              resourceIdShort = "menu_search",
              normalizedCenterX = 890,
              normalizedCenterY = 70,
              isClickable = true,
            ),
            ScreenNodeInfo(
              id = 2,
              roleTag = "INPUT",
              text = "secret123",
              resourceIdShort = "pin_input",
              normalizedCenterX = 500,
              normalizedCenterY = 500,
              isEditable = true,
              isPassword = true,
            ),
          ),
      )

    val prompt =
      SkyDivePromptBuilder.buildStepPrompt(
        goal = "Open the Youtube App and search the keyword AI Dance",
        snapshot = snapshot,
        stepNumber = 2,
        maxSteps = 12,
        actionHistory = listOf("Step 1: Open app: YouTube -> ok"),
        matchingApps = listOf(AppLaunchTarget("YouTube", "com.google.android.youtube")),
      )

    assertTrue(prompt.contains("Open the Youtube App and search the keyword AI Dance"))
    assertTrue(prompt.contains("Step: 2 / 12"))
    assertTrue(prompt.contains("[1] BTN \"Search\" id=menu_search @(890,70) clickable"))
    assertTrue(prompt.contains("\"<password>\""))
    assertTrue(!prompt.contains("secret123"))

    val visualPrompt =
      SkyDivePromptBuilder.buildStepPrompt(
        goal = "Play 2048 and click Undo",
        snapshot = snapshot,
        stepNumber = 1,
        maxSteps = 24,
        actionHistory = emptyList(),
        hasVisualScreenshot = true,
      )
    assertTrue(visualPrompt.contains("Live phone screenshot attached"))
  }

  @Test
  fun parseSupportsGameSwipesSequencesAndFractionOrPixelCoordinates() {
    val swipeLeft =
      SkyDiveActionParser.parse("""{"action":"swipe","direction":"left","reason":"merge tiles"}""")
    assertEquals(
      SkyDiveAction.SwipeDirection(direction = "left", normX = 500, normY = 520, reason = "merge tiles"),
      swipeLeft,
    )

    val swipeSeq =
      SkyDiveActionParser.parse(
        """{"action":"swipe_sequence","directions":["left","down","right","up"],"x":500,"y":560}"""
      )
    assertEquals(
      SkyDiveAction.SwipeSequence(
        directions = listOf("left", "down", "right", "up"),
        normX = 500,
        normY = 560,
      ),
      swipeSeq,
    )

    val swipeXy =
      SkyDiveActionParser.parse("""{"action":"swipe_xy","x1":720,"y1":550,"x2":260,"y2":550}""")
    assertEquals(
      SkyDiveAction.SwipeCoordinates(startNormX = 720, startNormY = 550, endNormX = 260, endNormY = 550),
      swipeXy,
    )

    val fracTap =
      SkyDiveActionParser.parse("""{"action":"tap_xy","x":0.82,"y":0.18,"reason":"tap Undo"}""")
    assertEquals(SkyDiveAction.TapCoordinates(normX = 820, normY = 180, reason = "tap Undo"), fracTap)

    val pxTap =
      SkyDiveActionParser.parse(
        rawResponse = """{"action":"tap_xy","x":1080,"y":2400}""",
        screenWidthPx = 1080,
        screenHeightPx = 2400,
      )
    assertEquals(SkyDiveAction.TapCoordinates(normX = 1000, normY = 1000), pxTap)
  }
}
