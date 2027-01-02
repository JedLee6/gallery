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

package com.google.ai.edge.gallery.customtasks.screentranslator.services

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.media.projection.MediaProjection
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.graphics.scale
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.livechat.models.LiveChatScreenShareHelper
import com.google.ai.edge.gallery.customtasks.livetranslate.models.LiveTranslateLanguageHelper
import com.google.ai.edge.gallery.customtasks.offlinelens.models.LensTileRegion
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensImageTiler
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensOrientationMode
import com.google.ai.edge.gallery.customtasks.offlinelens.models.OfflineLensScanMode
import com.google.ai.edge.gallery.customtasks.offlinelens.models.PaddleOcrSpottingParser
import com.google.ai.edge.gallery.customtasks.offlinelens.models.ParsedSpottingOutput
import com.google.ai.edge.gallery.customtasks.offlinelens.models.SpottedTextBlock
import com.google.ai.edge.gallery.customtasks.offlinelens.models.isPpOcrV6OnnxModel
import com.google.ai.edge.gallery.customtasks.offlinelens.services.PpOcrV6OnnxEngine
import com.google.ai.edge.gallery.customtasks.screentranslator.models.AccessibilityScreenTextNode
import com.google.ai.edge.gallery.customtasks.screentranslator.models.EditableInputBoxSnapshot
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenBlockSource
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenOverlayBackdropStyle
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenPermissionState
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTextBlock
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslateMode
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslatorPhase
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslatorTextHelper
import com.google.ai.edge.gallery.customtasks.screentranslator.models.ScreenTranslatorUiState
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.ALL_SUPPORTED_LANGUAGES
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.defaultMainLanguage
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toIsoLanguageCode
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.di.DefaultDispatcher
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.runtime.aicore.EXTRA_CONTEXT_EPHEMERAL_INFERENCE
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.gallery.runtime.voxnexus.VoxNexusTranslationContext
import com.google.ai.edge.gallery.runtime.voxnexus.isVoxNexusMtModel
import com.google.ai.edge.litertlm.Contents
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.languageid.LanguageIdentifier
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "AGScreenTransMgr"
private const val MODEL_INIT_TIMEOUT_MS = 45_000L
private const val LANG_ID_TIMEOUT_MS = 500L
private const val AUTO_LOOP_INTERVAL_MS = 2_400L
private const val AUTO_LOOP_DIFF_THRESHOLD = 0.03f
private const val MAX_BLOCKS_TO_TRANSLATE = 32
const val SCREEN_TRANSLATOR_OVERLAY_TITLE_PREFIX = "ScreenTranslatorOverlay"

/** Hook allowing the overlay window controller to temporarily hide all overlays before capture. */
typealias OverlayCaptureHideGuard = suspend (suspend () -> CapturedScreenFrame?) -> CapturedScreenFrame?

/**
 * Process-scoped coordinator owning Screen Translator state, OCR + Accessibility hybrid extraction,
 * on-device batch/spot translation, foreground bubble controls, and chat input-box injection.
 */
@Singleton
class ScreenTranslatorSessionManager
@Inject
constructor(
  @param:ApplicationContext private val context: Context,
  private val captureController: ScreenTranslatorCaptureController,
  @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
  @param:DefaultDispatcher private val inferenceDispatcher: CoroutineDispatcher,
) {

  private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private val _uiState =
    MutableStateFlow(
      ScreenTranslatorUiState(
        screenTargetLanguage = defaultMainLanguage(),
        inputTargetLanguage =
          if (defaultMainLanguage() == Language.LANGUAGE_ENGLISH) Language.LANGUAGE_JAPANESE
          else Language.LANGUAGE_ENGLISH,
      )
    )
  val uiState: StateFlow<ScreenTranslatorUiState> = _uiState.asStateFlow()

  private val languageIdentifierLazy: Lazy<LanguageIdentifier> = lazy {
    LanguageIdentification.getClient(
      LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.45f).build()
    )
  }

  private var onInitializeModelFn: (Model) -> Unit = {}
  private var onCleanupModelFn: (Model) -> Unit = {}
  private var overlayHideGuard: OverlayCaptureHideGuard? = null

  private var scanJob: Job? = null
  private var autoLoopJob: Job? = null
  private var frozenRegionFrame: CapturedScreenFrame? = null
  private var lastAutoLoopFrameBitmap: Bitmap? = null

  val isBubbleActive: Boolean
    get() = _uiState.value.isBubbleEnabled

  init {
    managerScope.launch {
      ScreenTranslatorAccessibilityService.isConnected.collect { connected ->
        _uiState.update { state ->
          state.copy(
            permissions =
              state.permissions.copy(
                hasAccessibilityService =
                  connected || ScreenTranslatorAccessibilityService.isServiceEnabled(context),
              )
          )
        }
      }
    }
    managerScope.launch {
      captureController.isCaptureActive.collect { active ->
        _uiState.update { state ->
          state.copy(permissions = state.permissions.copy(hasMediaProjectionCapture = active))
        }
      }
    }
  }

  fun attachOverlayCaptureHideGuard(guard: OverlayCaptureHideGuard?) {
    overlayHideGuard = guard
  }

  fun registerHostContext(
    ocrModel: Model,
    isOcrReady: Boolean,
    availableTranslatorModels: List<Model>,
    onInitializeModel: (Model) -> Unit,
    onCleanupModel: (Model) -> Unit,
  ) {
    onInitializeModelFn = onInitializeModel
    onCleanupModelFn = onCleanupModel
    _uiState.update { current ->
      val preferredTranslator =
        current.translatorModel?.let { chosen ->
          availableTranslatorModels.firstOrNull { it.name == chosen.name }
        }
          ?: availableTranslatorModels.firstOrNull {
            it.name.contains("Hy-MT", ignoreCase = true) || isVoxNexusMtModel(it)
          }
          ?: availableTranslatorModels.firstOrNull()
      current.copy(
        ocrModel = ocrModel,
        isOcrModelReady = isOcrReady || ocrModel.instance != null,
        availableTranslatorModels = availableTranslatorModels,
        translatorModel = preferredTranslator,
        isTranslatorReady = preferredTranslator?.instance != null,
        isInitializingTranslator =
          preferredTranslator?.initStatusFlow?.value is Model.InitializationStatus.Initializing,
      )
    }
    refreshPermissions()
  }

  fun syncModelStatuses() {
    _uiState.update { state ->
      val ocr = state.ocrModel
      val tx = state.translatorModel
      state.copy(
        isOcrModelReady = ocr?.instance != null,
        isTranslatorReady = tx?.instance != null,
        isInitializingTranslator =
          tx?.initStatusFlow?.value is Model.InitializationStatus.Initializing,
      )
    }
  }

  fun refreshPermissions() {
    _uiState.update { state ->
      state.copy(
        permissions =
          ScreenPermissionState(
            hasOverlayPermission = Settings.canDrawOverlays(context),
            hasAccessibilityService = ScreenTranslatorAccessibilityService.isServiceEnabled(context),
            hasMediaProjectionCapture = captureController.isCaptureActive.value,
          )
      )
    }
  }

  fun onBubbleServiceStarted() {
    _uiState.update { it.copy(isBubbleEnabled = true) }
    refreshPermissions()
  }

  fun disableBubble() {
    stopActiveScanAndAutoLoop()
    captureController.stopScreenCapture()
    frozenRegionFrame = null
    _uiState.update {
      it.copy(
        isBubbleEnabled = false,
        isQuickMenuExpanded = false,
        phase = ScreenTranslatorPhase.IDLE,
        blocks = emptyList(),
        editableInputBox = null,
        inputTranslatedText = "",
      )
    }
  }

  fun startWithMediaProjection(projection: MediaProjection): Boolean {
    val started = captureController.startWithProjection(projection)
    if (started) {
      _uiState.update {
        it.copy(
          isBubbleEnabled = true,
          permissions = it.permissions.copy(hasMediaProjectionCapture = true),
          errorMessage = null,
        )
      }
    }
    return started
  }

  fun stopMediaProjectionCapture() {
    captureController.stopScreenCapture()
    refreshPermissions()
  }

  fun selectTranslatorModel(model: Model?) {
    _uiState.update {
      it.copy(
        translatorModel = model,
        isTranslatorReady = model?.instance != null,
        isInitializingTranslator =
          model?.initStatusFlow?.value is Model.InitializationStatus.Initializing,
      )
    }
  }

  fun setScreenTargetLanguage(language: Language) {
    _uiState.update { it.copy(screenTargetLanguage = language) }
  }

  fun setInputTargetLanguage(language: Language) {
    _uiState.update { it.copy(inputTargetLanguage = language) }
  }

  fun swapTargetLanguages() {
    _uiState.update { state ->
      state.copy(
        screenTargetLanguage = state.inputTargetLanguage,
        inputTargetLanguage = state.screenTargetLanguage,
      )
    }
  }

  fun setActiveMode(mode: ScreenTranslateMode) {
    _uiState.update { it.copy(activeMode = mode) }
  }

  fun setBackdropStyle(style: ScreenOverlayBackdropStyle) {
    _uiState.update { it.copy(backdropStyle = style) }
  }

  fun setDragBubbleSpotTranslate(enabled: Boolean) {
    _uiState.update { it.copy(dragBubbleSpotTranslate = enabled) }
  }

  fun setAutoReplaceInputBox(enabled: Boolean) {
    _uiState.update { it.copy(autoReplaceInputBox = enabled) }
  }

  fun setPreferAccessibilityTextMerge(enabled: Boolean) {
    _uiState.update { it.copy(preferAccessibilityTextMerge = enabled) }
  }

  fun toggleQuickMenuExpanded() {
    _uiState.update { it.copy(isQuickMenuExpanded = !it.isQuickMenuExpanded) }
  }

  fun collapseQuickMenu() {
    if (_uiState.value.isQuickMenuExpanded) {
      _uiState.update { it.copy(isQuickMenuExpanded = false) }
    }
  }

  fun toggleShowOriginalOnOverlay() {
    _uiState.update { it.copy(showOriginalOnOverlay = !it.showOriginalOnOverlay) }
  }

  fun clearError() {
    _uiState.update {
      it.copy(
        errorMessage = null,
        phase = if (it.blocks.isNotEmpty()) ScreenTranslatorPhase.SHOWING_OVERLAY else ScreenTranslatorPhase.IDLE,
      )
    }
  }

  fun dismissOverlayResults() {
    stopAutoLoop()
    scanJob?.cancel()
    scanJob = null
    frozenRegionFrame = null
    _uiState.update {
      it.copy(
        phase = ScreenTranslatorPhase.IDLE,
        isQuickMenuExpanded = false,
        blocks = emptyList(),
        editableInputBox = null,
        inputTranslatedText = "",
        showOriginalOnOverlay = false,
        errorMessage = null,
      )
    }
  }

  fun toggleAutoLoop() {
    if (_uiState.value.autoLoopEnabled) {
      stopAutoLoop()
    } else {
      startAutoLoop()
    }
  }

  private fun startAutoLoop() {
    stopAutoLoop()
    _uiState.update { it.copy(autoLoopEnabled = true, isQuickMenuExpanded = false) }
    autoLoopJob =
      managerScope.launch {
        while (isActive && _uiState.value.autoLoopEnabled && _uiState.value.isBubbleEnabled) {
          if (!_uiState.value.isBusy && _uiState.value.phase != ScreenTranslatorPhase.SELECTING_REGION) {
            runCaptureAndProcessInternal(
              mode =
                if (_uiState.value.activeMode == ScreenTranslateMode.MANGA) ScreenTranslateMode.MANGA
                else ScreenTranslateMode.FULL_SCREEN,
              skipIfUnchangedFrame = true,
            )
          }
          delay(AUTO_LOOP_INTERVAL_MS)
        }
      }
  }

  private fun stopAutoLoop() {
    autoLoopJob?.cancel()
    autoLoopJob = null
    lastAutoLoopFrameBitmap = null
    if (_uiState.value.autoLoopEnabled) {
      _uiState.update { it.copy(autoLoopEnabled = false) }
    }
  }

  /** Executes the selected [mode] (Full Screen, Area, Copy, Manga, or Chat Input Box) over apps. */
  fun triggerModeAction(mode: ScreenTranslateMode = _uiState.value.activeMode) {
    _uiState.update { it.copy(activeMode = mode, isQuickMenuExpanded = false, errorMessage = null) }
    when (mode) {
      ScreenTranslateMode.INPUT_BOX -> triggerInputBoxTranslate()
      ScreenTranslateMode.REGION -> beginRegionSelection()
      ScreenTranslateMode.FULL_SCREEN,
      ScreenTranslateMode.COPY,
      ScreenTranslateMode.MANGA -> {
        scanJob?.cancel()
        scanJob = managerScope.launch { runCaptureAndProcessInternal(mode = mode) }
      }
    }
  }

  /** Translates ONLY the tight text spot directly beneath where the floating bubble was dropped. */
  fun triggerBubbleDropSpotTranslate(dropCenterXPx: Float, dropCenterYPx: Float) {
    _uiState.update { it.copy(isQuickMenuExpanded = false, errorMessage = null) }
    scanJob?.cancel()
    scanJob =
      managerScope.launch {
        val frame = captureScreenCleanly()
        if (frame == null) {
          reportCaptureUnavailable()
          return@launch
        }
        val boxW = (frame.displayWidthPx * 0.56f).coerceIn(220f, frame.displayWidthPx.toFloat())
        val boxH = (frame.displayHeightPx * 0.22f).coerceIn(140f, frame.displayHeightPx.toFloat())
        val l = (dropCenterXPx - boxW * 0.5f).coerceIn(0f, (frame.displayWidthPx - boxW).coerceAtLeast(0f))
        val t = (dropCenterYPx - boxH * 0.5f).coerceIn(0f, (frame.displayHeightPx - boxH).coerceAtLeast(0f))
        frozenRegionFrame = frame
        processCapturedFrame(
          frame = frame,
          mode = _uiState.value.activeMode.let {
            if (it == ScreenTranslateMode.MANGA) ScreenTranslateMode.MANGA else ScreenTranslateMode.FULL_SCREEN
          },
          regionScreenRect = RectF(l, t, l + boxW, t + boxH),
          copyOnly = _uiState.value.activeMode == ScreenTranslateMode.COPY,
        )
      }
  }

  private fun beginRegionSelection() {
    stopAutoLoop()
    scanJob?.cancel()
    scanJob =
      managerScope.launch {
        val frame = captureScreenCleanly()
        if (frame == null) {
          reportCaptureUnavailable()
          return@launch
        }
        frozenRegionFrame = frame
        _uiState.update {
          it.copy(
            phase = ScreenTranslatorPhase.SELECTING_REGION,
            blocks = emptyList(),
            latestPreviewBitmap = createThumb(frame.bitmap),
            errorMessage = null,
          )
        }
      }
  }

  /** Completes area selection using coordinates drawn in physical screen pixels. */
  fun submitSelectedRegion(
    regionRectScreenPx: RectF,
    copyOnly: Boolean = false,
  ) {
    val frame = frozenRegionFrame
    if (frame == null || frame.bitmap.isRecycled) {
      dismissOverlayResults()
      return
    }
    scanJob?.cancel()
    scanJob =
      managerScope.launch {
        val mode = if (copyOnly) ScreenTranslateMode.COPY else ScreenTranslateMode.REGION
        processCapturedFrame(
          frame = frame,
          mode = mode,
          regionScreenRect = regionRectScreenPx,
          copyOnly = copyOnly,
        )
      }
  }

  /** Reads the focused chat box across other apps and translates draft text in place. */
  fun triggerInputBoxTranslate() {
    stopAutoLoop()
    scanJob?.cancel()
    scanJob =
      managerScope.launch {
        val a11y = ScreenTranslatorAccessibilityService.instance
        if (a11y == null) {
          _uiState.update {
            it.copy(
              phase = ScreenTranslatorPhase.ERROR,
              errorMessage =
                "Enable Screen Translator Accessibility Service first to read and translate chat input boxes.",
            )
          }
          return@launch
        }

        val inputSnap =
          a11y.readFocusedOrActiveInputBox(
            ownPackageName = context.packageName,
            overlayTitlePrefix = SCREEN_TRANSLATOR_OVERLAY_TITLE_PREFIX,
          )
        if (inputSnap == null) {
          _uiState.update {
            it.copy(
              phase = ScreenTranslatorPhase.INPUT_PREVIEW,
              editableInputBox = EditableInputBoxSnapshot("", "", 0, 0, 0, 0),
              inputTranslatedText = "",
              statusMessage = "Tap inside any chat box or type below to translate & insert",
              errorMessage = null,
            )
          }
          return@launch
        }

        if (inputSnap.text.isBlank()) {
          _uiState.update {
            it.copy(
              phase = ScreenTranslatorPhase.INPUT_PREVIEW,
              editableInputBox = inputSnap,
              inputTranslatedText = "",
              statusMessage = "Type below and tap Insert into chat",
              errorMessage = null,
            )
          }
          return@launch
        }

        translateAndPreviewInputDraft(
          draftText = inputSnap.text,
          inputSnapshot = inputSnap,
          autoInjectIfConfigured = _uiState.value.autoReplaceInputBox,
        )
      }
  }

  fun translateCustomInputDraftAndMaybeInsert(draftText: String, insertImmediately: Boolean) {
    val clean = draftText.trim()
    if (clean.isEmpty()) return
    scanJob?.cancel()
    scanJob =
      managerScope.launch {
        val curSnap =
          _uiState.value.editableInputBox
            ?: EditableInputBoxSnapshot(packageName = "", text = clean, 0, 0, 0, 0)
        translateAndPreviewInputDraft(
          draftText = clean,
          inputSnapshot = curSnap.copy(text = clean),
          autoInjectIfConfigured = insertImmediately,
        )
      }
  }

  private suspend fun translateAndPreviewInputDraft(
    draftText: String,
    inputSnapshot: EditableInputBoxSnapshot,
    autoInjectIfConfigured: Boolean,
  ) {
    val translator = _uiState.value.translatorModel
    if (translator == null) {
      _uiState.update {
        it.copy(
          phase = ScreenTranslatorPhase.INPUT_PREVIEW,
          editableInputBox = inputSnapshot,
          inputTranslatedText = "",
          errorMessage = context.getString(R.string.screentranslator_no_translator_hint),
        )
      }
      return
    }
    _uiState.update {
      it.copy(
        phase = ScreenTranslatorPhase.TRANSLATING,
        editableInputBox = inputSnapshot,
        errorMessage = null,
      )
    }
    try {
      val ready = ensureTranslatorReadyWithRamFallback(translator)
      if (!ready) {
        _uiState.update {
          it.copy(
            phase = ScreenTranslatorPhase.INPUT_PREVIEW,
            errorMessage = "Translator model failed to initialize",
          )
        }
        return
      }
      val detectedTag = identifyLanguageTag(draftText)
      val detectedIso = detectedTag?.substringBefore('-')?.lowercase(Locale.ROOT)
      val srcLang =
        ALL_SUPPORTED_LANGUAGES.firstOrNull { it.toIsoLanguageCode() == detectedIso }
          ?: Language.LANGUAGE_ENGLISH
      val targetLang = _uiState.value.inputTargetLanguage
      val prompt =
        LiveTranslateLanguageHelper.buildTranslationPrompt(
          sourceText = draftText,
          sourceLanguage = srcLang,
          targetLanguage = targetLang,
        )
      val rawOut =
        runSingleTranslationInference(
          model = translator,
          prompt = prompt,
          extraTranslationContext =
            VoxNexusTranslationContext.create(
              sourceText = draftText,
              targetLanguage = targetLang,
              sourceLanguageTag = detectedTag,
            ),
        )
      val cleanOut = LiveTranslateLanguageHelper.sanitizeTranslationOutput(rawOut, draftText)

      var updatedSnapshot = inputSnapshot.copy(undoPreviousText = inputSnapshot.text)
      if (autoInjectIfConfigured && cleanOut.isNotBlank()) {
        val outcome =
          ScreenTranslatorAccessibilityService.instance?.replaceInputBoxText(
            ownPackageName = context.packageName,
            overlayTitlePrefix = SCREEN_TRANSLATOR_OVERLAY_TITLE_PREFIX,
            translatedText = cleanOut,
          )
        if (outcome?.success == true) {
          updatedSnapshot = updatedSnapshot.copy(text = cleanOut, undoPreviousText = inputSnapshot.text)
        }
      }

      _uiState.update {
        it.copy(
          phase = ScreenTranslatorPhase.INPUT_PREVIEW,
          editableInputBox = updatedSnapshot,
          inputTranslatedText = cleanOut,
          statusMessage =
            if (autoInjectIfConfigured && cleanOut.isNotBlank()) "Replaced text in chat input box"
            else "Ready to replace chat input box",
          errorMessage = null,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      _uiState.update {
        it.copy(
          phase = ScreenTranslatorPhase.INPUT_PREVIEW,
          errorMessage = e.message ?: "Chat translation failed",
        )
      }
    }
  }

  fun applyTranslatedTextToChatInput(overrideText: String? = null) {
    val state = _uiState.value
    val textToInject = (overrideText ?: state.inputTranslatedText).trim()
    if (textToInject.isEmpty()) return
    managerScope.launch {
      val a11y = ScreenTranslatorAccessibilityService.instance
      if (a11y == null) {
        copyTextToClipboard(textToInject)
        _uiState.update { it.copy(errorMessage = "Accessibility disconnected; copied to clipboard instead") }
        return@launch
      }
      val outcome =
        a11y.replaceInputBoxText(
          ownPackageName = context.packageName,
          overlayTitlePrefix = SCREEN_TRANSLATOR_OVERLAY_TITLE_PREFIX,
          translatedText = textToInject,
        )
      if (outcome.success) {
        _uiState.update { cur ->
          val prevDraft = cur.editableInputBox?.undoPreviousText ?: cur.editableInputBox?.text
          cur.copy(
            editableInputBox =
              cur.editableInputBox?.copy(text = textToInject, undoPreviousText = prevDraft),
            statusMessage = "Inserted into chat input box",
            errorMessage = null,
          )
        }
      } else {
        copyTextToClipboard(textToInject)
        _uiState.update {
          it.copy(errorMessage = "${outcome.message} — copied translation to clipboard")
        }
      }
    }
  }

  fun undoChatInputReplacement() {
    val prev = _uiState.value.editableInputBox?.undoPreviousText ?: return
    if (prev.isBlank()) return
    managerScope.launch {
      val outcome =
        ScreenTranslatorAccessibilityService.instance?.replaceInputBoxText(
          ownPackageName = context.packageName,
          overlayTitlePrefix = SCREEN_TRANSLATOR_OVERLAY_TITLE_PREFIX,
          translatedText = prev,
        )
      if (outcome?.success == true) {
        _uiState.update { cur ->
          cur.copy(
            editableInputBox = cur.editableInputBox?.copy(text = prev),
            statusMessage = "Restored original draft",
          )
        }
      }
    }
  }

  fun toggleBlockSelection(blockId: String) {
    _uiState.update { state ->
      state.copy(
        blocks =
          state.blocks.map { blk ->
            if (blk.id == blockId) blk.copy(isSelected = !blk.isSelected) else blk
          }
      )
    }
  }

  fun selectAllBlocks(selected: Boolean) {
    _uiState.update { state ->
      state.copy(blocks = state.blocks.map { it.copy(isSelected = selected) })
    }
  }

  fun copyAllOrSelectedBlocks(preferTranslated: Boolean): Int {
    val state = _uiState.value
    val chosen = state.blocks.filter { it.isSelected }.ifEmpty { state.blocks }
    val text =
      chosen
        .mapNotNull { blk ->
          val candidate =
            if (preferTranslated && blk.translatedText.isNotBlank()) blk.translatedText
            else blk.originalText
          candidate.trim().takeIf { it.isNotEmpty() }
        }
        .joinToString("\n")
    if (text.isNotEmpty()) {
      copyTextToClipboard(text)
    }
    return text.length
  }

  fun copySingleBlock(text: String) {
    if (text.isNotBlank()) copyTextToClipboard(text.trim())
  }

  fun translateSelectedCopyBlocks() {
    val state = _uiState.value
    val chosen = state.blocks.filter { it.isSelected }.ifEmpty { state.blocks }
    if (chosen.isEmpty()) return
    scanJob?.cancel()
    scanJob =
      managerScope.launch {
        translateBlocksBatch(chosen.map { it.id }.toSet())
      }
  }

  private fun copyTextToClipboard(text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("Screen Translator", text))
  }

  private suspend fun captureScreenCleanly(): CapturedScreenFrame? {
    val guard = overlayHideGuard
    return if (guard != null) {
      guard { captureSingleFrameDirect() }
    } else {
      captureSingleFrameDirect()
    }
  }

  private suspend fun captureSingleFrameDirect(): CapturedScreenFrame? {
    if (captureController.isCaptureActive.value) {
      captureController.awaitFrame()?.let { return it }
    }
    val a11y = ScreenTranslatorAccessibilityService.instance
    if (a11y != null) {
      return a11y.takeVisualScreenshot(maxLongestSide = 1440)
    }
    return null
  }

  private fun reportCaptureUnavailable() {
    refreshPermissions()
    _uiState.update {
      it.copy(
        phase = ScreenTranslatorPhase.ERROR,
        errorMessage =
          "Could not capture screen. Enable Screen Translator Accessibility Service or start MediaProjection Screen Capture.",
      )
    }
  }

  private suspend fun runCaptureAndProcessInternal(
    mode: ScreenTranslateMode,
    skipIfUnchangedFrame: Boolean = false,
  ) {
    _uiState.update { it.copy(phase = ScreenTranslatorPhase.CAPTURING, errorMessage = null) }
    val frame = captureScreenCleanly()
    if (frame == null) {
      reportCaptureUnavailable()
      return
    }
    if (skipIfUnchangedFrame) {
      val prev = lastAutoLoopFrameBitmap
      if (
        prev != null &&
          !prev.isRecycled &&
          ScreenTranslatorTextHelper.computeBitmapDifferenceFraction(prev, frame.bitmap) <
            AUTO_LOOP_DIFF_THRESHOLD &&
          _uiState.value.blocks.isNotEmpty()
      ) {
        _uiState.update { it.copy(phase = ScreenTranslatorPhase.SHOWING_OVERLAY) }
        return
      }
      lastAutoLoopFrameBitmap = frame.bitmap
    }
    processCapturedFrame(
      frame = frame,
      mode = mode,
      regionScreenRect = null,
      copyOnly = mode == ScreenTranslateMode.COPY,
    )
  }

  private suspend fun processCapturedFrame(
    frame: CapturedScreenFrame,
    mode: ScreenTranslateMode,
    regionScreenRect: RectF?,
    copyOnly: Boolean,
  ) {
    val startedMs = SystemClock.elapsedRealtime()
    val ocrModel = _uiState.value.ocrModel
    val preferA11y =
      _uiState.value.preferAccessibilityTextMerge && mode != ScreenTranslateMode.MANGA

    _uiState.update {
      it.copy(
        phase = ScreenTranslatorPhase.OCR_SCANNING,
        latestPreviewBitmap = createThumb(frame.bitmap),
        showOriginalOnOverlay = copyOnly,
        errorMessage = null,
      )
    }

    // 1. Grab Accessibility UI tree if enabled (skip heavy tree walk in strict Manga OCR mode).
    val (pkg, appLabel, rawA11yNodes) =
      if (preferA11y) {
        ScreenTranslatorAccessibilityService.instance?.captureVisibleTextNodes(
          ownPackageName = context.packageName,
          overlayTitlePrefix = SCREEN_TRANSLATOR_OVERLAY_TITLE_PREFIX,
        ) ?: Triple("", "", emptyList())
      } else {
        Triple(frame.packageName, frame.appLabel, emptyList())
      }

    // 2. Crop captured bitmap if Region or Spot Drop was requested.
    val scaleX = frame.bitmap.width.toFloat() / frame.displayWidthPx.coerceAtLeast(1).toFloat()
    val scaleY = frame.bitmap.height.toFloat() / frame.displayHeightPx.coerceAtLeast(1).toFloat()

    val cropLeftScreenPx: Float
    val cropTopScreenPx: Float
    val cropWidthScreenPx: Float
    val cropHeightScreenPx: Float
    val ocrBitmap: Bitmap

    if (regionScreenRect != null) {
      val sx1 = regionScreenRect.left.coerceIn(0f, frame.displayWidthPx.toFloat() - 2f)
      val sy1 = regionScreenRect.top.coerceIn(0f, frame.displayHeightPx.toFloat() - 2f)
      val sx2 = regionScreenRect.right.coerceIn(sx1 + 2f, frame.displayWidthPx.toFloat())
      val sy2 = regionScreenRect.bottom.coerceIn(sy1 + 2f, frame.displayHeightPx.toFloat())
      cropLeftScreenPx = sx1
      cropTopScreenPx = sy1
      cropWidthScreenPx = sx2 - sx1
      cropHeightScreenPx = sy2 - sy1

      val bx = (sx1 * scaleX).roundToInt().coerceIn(0, (frame.bitmap.width - 2).coerceAtLeast(0))
      val by = (sy1 * scaleY).roundToInt().coerceIn(0, (frame.bitmap.height - 2).coerceAtLeast(0))
      val bw = ((sx2 - sx1) * scaleX).roundToInt().coerceIn(2, frame.bitmap.width - bx)
      val bh = ((sy2 - sy1) * scaleY).roundToInt().coerceIn(2, frame.bitmap.height - by)
      ocrBitmap = Bitmap.createBitmap(frame.bitmap, bx, by, bw, bh)
    } else {
      cropLeftScreenPx = 0f
      cropTopScreenPx = 0f
      cropWidthScreenPx = frame.displayWidthPx.toFloat()
      cropHeightScreenPx = frame.displayHeightPx.toFloat()
      ocrBitmap = frame.bitmap
    }

    val filteredA11yNodes =
      if (regionScreenRect != null) {
        rawA11yNodes.filter { n ->
          val cx = (n.leftPx + n.rightPx) * 0.5f
          val cy = (n.topPx + n.bottomPx) * 0.5f
          cx in regionScreenRect.left..regionScreenRect.right &&
            cy in regionScreenRect.top..regionScreenRect.bottom
        }
      } else {
        rawA11yNodes
      }

    // 3. Run selected OCR model over full screen or crop region.
    val ocrDetections =
      if (ocrModel != null && ensureModelInitialized(ocrModel)) {
        runOcrOverBitmap(
          ocrModel = ocrModel,
          bitmap = ocrBitmap,
          isManga = mode == ScreenTranslateMode.MANGA,
          isRegionCrop = regionScreenRect != null,
        )
      } else {
        emptyList()
      }

    val mergedBlocks =
      ScreenTranslatorTextHelper.mergeAccessibilityAndOcrBlocks(
        a11yNodes = filteredA11yNodes,
        ocrBlocks = ocrDetections,
        cropLeftPx = cropLeftScreenPx,
        cropTopPx = cropTopScreenPx,
        cropWidthPx = cropWidthScreenPx,
        cropHeightPx = cropHeightScreenPx,
        screenWidthPx = frame.displayWidthPx,
        screenHeightPx = frame.displayHeightPx,
        mergeMangaParagraphs = mode == ScreenTranslateMode.MANGA,
        preferAccessibilityText = preferA11y,
      ).map { blk ->
        val (bgArgb, fgArgb) =
          ScreenTranslatorTextHelper.sampleBackdropColors(
            bitmap = frame.bitmap,
            leftPx = blk.leftPx,
            topPx = blk.topPx,
            rightPx = blk.rightPx,
            bottomPx = blk.bottomPx,
            scaleX = scaleX,
            scaleY = scaleY,
          )
        blk.copy(backdropColorArgb = bgArgb, textColorArgb = fgArgb)
      }

    if (mergedBlocks.isEmpty()) {
      _uiState.update {
        it.copy(
          phase = ScreenTranslatorPhase.ERROR,
          blocks = emptyList(),
          lastCapturedPackageName = pkg,
          lastCapturedAppLabel = appLabel,
          scanDurationMs = SystemClock.elapsedRealtime() - startedMs,
          errorMessage = "No text detected on screen.",
        )
      }
      return
    }

    _uiState.update {
      it.copy(
        blocks = mergedBlocks,
        lastCapturedPackageName = pkg,
        lastCapturedAppLabel = appLabel,
        scanDurationMs = SystemClock.elapsedRealtime() - startedMs,
        phase =
          if (copyOnly || _uiState.value.translatorModel == null) {
            ScreenTranslatorPhase.SHOWING_OVERLAY
          } else {
            ScreenTranslatorPhase.TRANSLATING
          },
      )
    }

    // 4. Translate extracted blocks if a translation model is selected and not in Copy-only mode.
    val translator = _uiState.value.translatorModel
    if (!copyOnly && translator != null) {
      translateBlocksBatch(targetBlockIds = null)
    }
  }

  private suspend fun runOcrOverBitmap(
    ocrModel: Model,
    bitmap: Bitmap,
    isManga: Boolean,
    isRegionCrop: Boolean,
  ): List<SpottedTextBlock> {
    val isOnnx = isPpOcrV6OnnxModel(ocrModel)
    val aspectRatio = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat()
    val scanMode =
      if (isManga || !isRegionCrop) OfflineLensScanMode.AUTO_TILED
      else OfflineLensScanMode.SINGLE_PASS
    val orientationMode =
      if (isManga) OfflineLensOrientationMode.ALL_ANGLES else OfflineLensOrientationMode.AUTO

    val tiles =
      if (isRegionCrop) {
        if (orientationMode == OfflineLensOrientationMode.ALL_ANGLES) {
          listOf(
            LensTileRegion(0f, 0f, 1f, 1f, rotationClockwiseDeg = 0),
            LensTileRegion(0f, 0f, 1f, 1f, rotationClockwiseDeg = 90),
            LensTileRegion(0f, 0f, 1f, 1f, rotationClockwiseDeg = 270),
          )
        } else {
          listOf(LensTileRegion(0f, 0f, 1f, 1f, rotationClockwiseDeg = 0))
        }
      } else if (isOnnx) {
        OfflineLensImageTiler.planOnnxTiles(
          imageWidth = bitmap.width,
          imageHeight = bitmap.height,
          scanMode = scanMode,
          orientationMode = orientationMode,
        )
      } else {
        OfflineLensImageTiler.planTiles(
          imageWidth = bitmap.width,
          imageHeight = bitmap.height,
          scanMode = OfflineLensScanMode.SINGLE_PASS,
          orientationMode = orientationMode,
        )
      }

    val allDetections = mutableListOf<SpottedTextBlock>()
    for ((idx, tile) in tiles.withIndex()) {
      currentCoroutineContext().ensureActive()
      val parsed = inferSingleTile(ocrModel, isOnnx, scanMode, bitmap, tile, idPrefix = "st$idx")
      if (parsed.blocks.isNotEmpty()) {
        allDetections.addAll(parsed.blocks)
      }
    }
    return PaddleOcrSpottingParser.mergeTileDetections(allDetections, aspectRatio = aspectRatio)
  }

  private suspend fun inferSingleTile(
    ocrModel: Model,
    isOnnx: Boolean,
    scanMode: OfflineLensScanMode,
    sourceBitmap: Bitmap,
    tile: LensTileRegion,
    idPrefix: String,
  ): ParsedSpottingOutput {
    val maxDim = if (isOnnx) 1600 else 784
    val tileBitmap =
      withContext(ioDispatcher) {
        OfflineLensImageTiler.cropTileBitmap(
          source = sourceBitmap,
          tile = tile,
          maxOutputDimension = maxDim,
        )
      }
    return try {
      if (isOnnx) {
        val limitSideLen = if (scanMode == OfflineLensScanMode.AUTO_TILED) 960 else 640
        withContext(inferenceDispatcher) {
          PpOcrV6OnnxEngine.detectAndRecognize(
            model = ocrModel,
            tileBitmap = tileBitmap,
            tileRegion = tile,
            idPrefix = idPrefix,
            limitSideLen = limitSideLen,
          )
        }
      } else {
        val raw = runSingleVlmOcrInference(model = ocrModel, image = tileBitmap)
        PaddleOcrSpottingParser.parse(rawOutput = raw, tileRegion = tile, idPrefix = idPrefix)
      }
    } finally {
      if (tileBitmap !== sourceBitmap && !tileBitmap.isRecycled) {
        tileBitmap.recycle()
      }
    }
  }

  private suspend fun translateBlocksBatch(targetBlockIds: Set<String>?) {
    val translator = _uiState.value.translatorModel ?: return
    val targetLang = _uiState.value.screenTargetLanguage
    val allBlocks = _uiState.value.blocks
    val blocksToTranslate =
      allBlocks
        .filter { blk ->
          blk.originalText.isNotBlank() &&
            (targetBlockIds == null || blk.id in targetBlockIds)
        }
        .take(MAX_BLOCKS_TO_TRANSLATE)
    if (blocksToTranslate.isEmpty()) {
      _uiState.update { it.copy(phase = ScreenTranslatorPhase.SHOWING_OVERLAY) }
      return
    }

    _uiState.update {
      it.copy(
        phase = ScreenTranslatorPhase.TRANSLATING,
        showOriginalOnOverlay = false,
      )
    }

    try {
      val ready = ensureTranslatorReadyWithRamFallback(translator)
      if (!ready) {
        _uiState.update {
          it.copy(
            phase = ScreenTranslatorPhase.SHOWING_OVERLAY,
            errorMessage = "Translator model failed to initialize",
          )
        }
        return
      }

      val translatedById = mutableMapOf<String, String>()
      if (isVoxNexusMtModel(translator)) {
        for (blk in blocksToTranslate) {
          currentCoroutineContext().ensureActive()
          val tag = identifyLanguageTag(blk.originalText)
          val tx =
            runSingleTranslationInference(
              model = translator,
              prompt = blk.originalText,
              extraTranslationContext =
                VoxNexusTranslationContext.create(
                  sourceText = blk.originalText,
                  targetLanguage = targetLang,
                  sourceLanguageTag = tag,
                ),
            ).trim()
          if (tx.isNotEmpty()) {
            translatedById[blk.id] = tx
            applyTranslationsIncrementally(translatedById)
          }
        }
      } else {
        for (chunk in ScreenTranslatorTextHelper.chunkForBatchTranslation(blocksToTranslate)) {
          currentCoroutineContext().ensureActive()
          val prompt = ScreenTranslatorTextHelper.buildBatchTranslationPrompt(chunk, targetLang)
          val raw = runSingleTranslationInference(model = translator, prompt = prompt)
          val parsed = ScreenTranslatorTextHelper.parseBatchTranslations(raw, chunk.size)
          parsed.forEach { (idx, tx) ->
            chunk.getOrNull(idx)?.let { blk -> translatedById[blk.id] = tx }
          }
          if (translatedById.isNotEmpty()) {
            applyTranslationsIncrementally(translatedById)
          }
        }
      }

      _uiState.update {
        it.copy(
          phase = ScreenTranslatorPhase.SHOWING_OVERLAY,
          errorMessage = null,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Screen block batch translation failed", e)
      _uiState.update {
        it.copy(
          phase = ScreenTranslatorPhase.SHOWING_OVERLAY,
          errorMessage = e.message ?: "Translation failed",
        )
      }
    }
  }

  private fun applyTranslationsIncrementally(translatedById: Map<String, String>) {
    _uiState.update { current ->
      current.copy(
        blocks =
          current.blocks.map { blk ->
            val tx = translatedById[blk.id]
            if (tx != null) blk.copy(translatedText = tx, isTranslating = false) else blk
          }
      )
    }
  }

  private suspend fun runSingleVlmOcrInference(model: Model, image: Bitmap): String =
    withContext(inferenceDispatcher) {
      currentCoroutineContext().ensureActive()
      val completion = CompletableDeferred<String>()
      val raw = StringBuilder()
      model.runtimeHelper.runInference(
        model = model,
        input = "Spotting:",
        images = listOf(image),
        extraContext = mapOf(EXTRA_CONTEXT_EPHEMERAL_INFERENCE to "true"),
        resultListener = { partial, done, _ ->
          if (partial.isNotEmpty()) raw.append(partial)
          if (done && !completion.isCompleted) completion.complete(raw.toString())
        },
        cleanUpListener = {
          if (!completion.isCompleted) completion.complete(raw.toString())
        },
        onError = { msg ->
          if (!completion.isCompleted) {
            completion.completeExceptionally(IllegalStateException(msg.ifBlank { "OCR error" }))
          }
        },
        coroutineScope = managerScope,
      )
      try {
        completion.await()
      } catch (e: CancellationException) {
        runCatching { model.runtimeHelper.stopResponse(model) }
        throw e
      }
    }

  private suspend fun runSingleTranslationInference(
    model: Model,
    prompt: String,
    extraTranslationContext: Map<String, String> = emptyMap(),
  ): String =
    withContext(inferenceDispatcher) {
      currentCoroutineContext().ensureActive()
      model.runtimeHelper.resetConversation(
        model = model,
        supportImage = false,
        supportAudio = false,
        systemInstruction =
          Contents.of(
            "You are a concise, accurate screen translator. Translate cleanly without explanations."
          ),
      )
      currentCoroutineContext().ensureActive()
      val completion = CompletableDeferred<String>()
      val raw = StringBuilder()
      model.runtimeHelper.runInference(
        model = model,
        input = prompt,
        extraContext = extraTranslationContext + (EXTRA_CONTEXT_EPHEMERAL_INFERENCE to "true"),
        resultListener = { partial, done, _ ->
          if (partial.isNotEmpty()) raw.append(partial)
          if (done && !completion.isCompleted) completion.complete(raw.toString())
        },
        cleanUpListener = {
          if (!completion.isCompleted) completion.complete(raw.toString())
        },
        onError = { msg ->
          if (!completion.isCompleted) {
            completion.completeExceptionally(
              IllegalStateException(msg.ifBlank { "Translation error" })
            )
          }
        },
        coroutineScope = managerScope,
      )
      try {
        completion.await()
      } catch (e: CancellationException) {
        runCatching { model.runtimeHelper.stopResponse(model) }
        throw e
      }
    }

  private suspend fun ensureTranslatorReadyWithRamFallback(translator: Model): Boolean {
    if (translator.instance != null) return true
    if (ensureModelInitialized(translator)) return true
    val ocr = _uiState.value.ocrModel
    if (ocr != null && ocr.name != translator.name && ocr.instance != null && !isPpOcrV6OnnxModel(ocr)) {
      Log.i(TAG, "Unloading PaddleOCR-VL before loading translator '${translator.name}'")
      withContext(inferenceDispatcher) { onCleanupModelFn(ocr) }
      _uiState.update { it.copy(isOcrModelReady = false) }
      return ensureModelInitialized(translator)
    }
    return false
  }

  private suspend fun ensureModelInitialized(model: Model): Boolean {
    if (model.instance != null) return true
    if (model.initStatusFlow.value !is Model.InitializationStatus.Initializing) {
      withContext(Dispatchers.Main) { onInitializeModelFn(model) }
    }
    val status =
      withTimeoutOrNull(MODEL_INIT_TIMEOUT_MS) {
        model.initStatusFlow.first {
          it is Model.InitializationStatus.Initialized || it is Model.InitializationStatus.Failed
        }
      }
    return status is Model.InitializationStatus.Initialized && model.instance != null
  }

  private suspend fun identifyLanguageTag(text: String): String? {
    val sample = text.trim().take(240)
    if (sample.isEmpty()) return null
    return withTimeoutOrNull(LANG_ID_TIMEOUT_MS) {
      suspendCancellableCoroutine<String?> { cont ->
        languageIdentifierLazy.value
          .identifyLanguage(sample)
          .addOnSuccessListener { tag ->
            if (cont.isActive) cont.resume(tag.takeUnless { it == "und" || it.isBlank() })
          }
          .addOnFailureListener {
            if (cont.isActive) cont.resume(null)
          }
      }
    }
  }

  private fun stopActiveScanAndAutoLoop() {
    stopAutoLoop()
    scanJob?.cancel()
    scanJob = null
  }

  private fun createThumb(bitmap: Bitmap): Bitmap? {
    if (bitmap.isRecycled) return null
    val size =
      LiveChatScreenShareHelper.computeScaledDimensionsPreservingAspect(
        width = bitmap.width,
        height = bitmap.height,
        maxLongestSide = 360,
      )
    return runCatching { bitmap.scale(size.width, size.height) }.getOrNull()
  }
}
