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

package com.google.ai.edge.gallery.customtasks.texttospeech.viewmodels

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import androidx.core.os.ConfigurationCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.ai.edge.gallery.R
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TextToSpeechUiState
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TimedWordSpan
import com.google.ai.edge.gallery.customtasks.texttospeech.models.TtsLanguageOption
import com.google.ai.edge.gallery.customtasks.texttospeech.services.TextToSpeechGenerator
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.ALL_SUPPORTED_LANGUAGES
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.SpeechEngineReadiness
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.normalizeLocaleTag
import com.google.ai.edge.gallery.customtasks.xrlanguageteacher.models.toLocale
import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.data.ModelType
import com.google.ai.edge.gallery.data.SpeechEngineError
import com.google.ai.edge.gallery.data.SpeechEngineErrorCause
import com.google.ai.edge.gallery.data.SpeechEngineKind
import com.google.ai.edge.gallery.data.TtsVoice
import com.google.ai.edge.gallery.data.supplementary.SpeechModelState
import com.google.ai.edge.gallery.data.supplementary.SpeechSelectionUseCase
import com.google.ai.edge.gallery.data.supplementary.SupplementarySpeechModelRepository
import com.google.ai.edge.gallery.di.IoDispatcher
import com.google.ai.edge.gallery.services.tts.DEFAULT_TTS_LANGUAGE_CODE
import com.google.ai.edge.gallery.services.tts.TtsConfig
import com.google.ai.edge.gallery.services.tts.TtsEngineType
import com.google.ai.edge.gallery.services.tts.TtsModelIdentifier
import com.google.ai.edge.gallery.services.tts.TtsModelRegistry
import com.google.ai.edge.gallery.services.tts.TtsQueueMode
import com.google.ai.edge.gallery.services.tts.TtsServiceError
import com.google.ai.edge.gallery.services.tts.TtsServiceProvider
import com.google.ai.edge.gallery.services.tts.TtsSettingsRepository
import com.google.ai.edge.gallery.services.tts.TtsVoicePreviewPhrases
import com.google.ai.edge.gallery.services.tts.isPseudoLocale
import com.google.ai.edge.gallery.ui.modelmanager.ANDROID_SYSTEM_TTS_MODEL
import com.google.ai.edge.gallery.ui.modelmanager.isBuiltInSystemTtsModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "AGTextToSpeechVM"
private const val PLAYBACK_TICK_MS = 40L

/**
 * Coordinates TTS model selection metadata, speech language & voice configuration, offline audio
 * synthesis via [TextToSpeechGenerator], seekable WAV preview playback with live word highlighting,
 * and Downloads/Share export actions.
 */
@HiltViewModel
class TextToSpeechViewModel
@Inject
constructor(
  @ApplicationContext private val context: Context,
  private val ttsSettingsRepository: TtsSettingsRepository,
  private val ttsServiceProvider: TtsServiceProvider,
  private val speechSelectionUseCase: SpeechSelectionUseCase,
  private val supplementarySpeechModelRepository: SupplementarySpeechModelRepository,
  private val generator: TextToSpeechGenerator,
  @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

  private val _uiState = MutableStateFlow(TextToSpeechUiState())
  val uiState: StateFlow<TextToSpeechUiState> = _uiState.asStateFlow()

  private val platformRefreshTrigger = MutableStateFlow(0L)
  private var onRunningStateChangedCallback: (Boolean) -> Unit = {}

  private var generationJob: Job? = null
  private var playbackTickerJob: Job? = null
  private var mediaPlayer: MediaPlayer? = null
  private var playerPrepared = false
  private var wasPlayingBeforeScrub = false
  private var hasSeededVoiceFromRepo = false

  private data class EngineSnapshot(
    val selectedEngineId: String,
    val selectedVoiceId: String,
    val selectedLangCode: String,
    val repoModels: List<Model>,
    val registryModels: List<Model>,
    val modelStates: Map<String, SpeechModelState>,
    val warmingEngineIds: Set<String>,
  )

  init {
    viewModelScope.launch {
      val settingsFlow =
        combine(
          ttsSettingsRepository.selectedTtsModelID,
          ttsSettingsRepository.selectedTtsVoice,
          ttsSettingsRepository.selectedLanguageCode,
          ttsSettingsRepository.warmingEngineIds,
        ) { engineId, voiceId, langCode, warming ->
          arrayOf<Any>(engineId, voiceId, langCode, warming)
        }

      val catalogFlow =
        combine(
          supplementarySpeechModelRepository.models,
          TtsModelRegistry.allowlistModelsFlow,
          supplementarySpeechModelRepository.modelStates,
          platformRefreshTrigger,
        ) { repoModels, registryModels, modelStates, _ ->
          arrayOf<Any>(repoModels, registryModels, modelStates)
        }

      combine(settingsFlow, catalogFlow) { settings, catalog ->
          @Suppress("UNCHECKED_CAST")
          EngineSnapshot(
            selectedEngineId = settings[0] as String,
            selectedVoiceId = settings[1] as String,
            selectedLangCode = settings[2] as String,
            warmingEngineIds = settings[3] as Set<String>,
            repoModels = catalog[0] as List<Model>,
            registryModels = catalog[1] as List<Model>,
            modelStates = catalog[2] as Map<String, SpeechModelState>,
          )
        }
        .collect { snap -> applyEngineSnapshot(snap) }
    }

    // Populate system TTS installed offline languages and voices asynchronously.
    viewModelScope.launch(ioDispatcher) {
      runCatching {
        val platformEngine = ttsServiceProvider.service(forEngineType = TtsEngineType.ANDROID_NATIVE)
        platformEngine.prepare(
          TtsConfig(
            modelId = TtsModelIdentifier.ANDROID_NATIVE,
            languageCode = DEFAULT_TTS_LANGUAGE_CODE,
          )
        )
      }
      platformRefreshTrigger.value = System.currentTimeMillis()
    }
  }

  fun setRunningStateCallback(callback: (Boolean) -> Unit) {
    onRunningStateChangedCallback = callback
  }

  /**
   * Aligns internal TTS selection if entered via a deep link or shortcut carrying [selectedModel].
   */
  fun syncHostModelSelection(selectedModel: Model) {
    if (selectedModel.modelType != ModelType.TTS) return
    val currentId = ttsSettingsRepository.selectedTtsModelID.value
    if (isBuiltInSystemTtsModel(selectedModel)) {
      if (!TtsModelIdentifier.isSystemEngine(currentId)) {
        ttsSettingsRepository.setSelectedTtsModelID(
          id = TtsModelIdentifier.ANDROID_NATIVE,
          isExplicitUserSelection = true,
          model = null,
        )
      }
    } else {
      val engineId =
        selectedModel.ttsProfile?.engineModelId?.ifEmpty { null } ?: selectedModel.name
      if (currentId != engineId) {
        ttsSettingsRepository.setSelectedTtsModelID(
          id = engineId,
          isExplicitUserSelection = true,
          model = selectedModel,
        )
      }
    }
  }

  private fun applyEngineSnapshot(snap: EngineSnapshot) {
    val allTtsModels =
      (snap.repoModels + snap.registryModels)
        .filter { it.modelType == ModelType.TTS }
        .distinctBy { it.name }

    val savedEngineId = snap.selectedEngineId.ifEmpty { TtsModelIdentifier.ANDROID_NATIVE }
    val savedModel =
      if (TtsModelIdentifier.isSystemEngine(savedEngineId)) {
        null
      } else {
        allTtsModels.firstOrNull {
          it.ttsProfile?.engineModelId == savedEngineId ||
            it.name == savedEngineId ||
            (it.modelId.isNotEmpty() && it.modelId == savedEngineId)
        }
      }

    val effective = speechSelectionUseCase.effectiveTtsSelection()
    val effectiveEngineId =
      if (TtsModelIdentifier.isSystemEngine(savedEngineId)) {
        TtsModelIdentifier.ANDROID_NATIVE
      } else {
        savedEngineId
      }

    val service = ttsServiceProvider.service(forModelId = effectiveEngineId)
    val readiness =
      when {
        TtsModelIdentifier.isSystemEngine(effectiveEngineId) -> SpeechEngineReadiness.READY
        effective.notice != null -> SpeechEngineReadiness.ERROR
        effectiveEngineId in snap.warmingEngineIds -> SpeechEngineReadiness.WARMING
        savedModel != null ->
          when (snap.modelStates[savedModel.name]) {
            is SpeechModelState.Ready,
            null -> SpeechEngineReadiness.READY
            SpeechModelState.Checking,
            is SpeechModelState.Downloading,
            is SpeechModelState.Queued -> SpeechEngineReadiness.WARMING
            else -> SpeechEngineReadiness.ERROR
          }
        else -> SpeechEngineReadiness.READY
      }

    val modelName =
      when {
        TtsModelIdentifier.isSystemEngine(savedEngineId) ->
          ANDROID_SYSTEM_TTS_MODEL.displayName
        savedModel != null -> savedModel.displayName.ifEmpty { savedModel.name }
        else -> savedEngineId
      }

    val languageOptions = buildLanguageOptions(effectiveEngineId, savedModel, service.availableModels)
    val desiredLang =
      _uiState.value.selectedLanguageCode
        .ifBlank { snap.selectedLangCode }
        .ifBlank { DEFAULT_TTS_LANGUAGE_CODE }
    val resolvedLang = resolveBestLanguageTag(desiredLang, languageOptions)

    val voices = buildVoiceOptions(effectiveEngineId, resolvedLang, allTtsModels)
    val currentVoice = _uiState.value.selectedVoiceId
    val resolvedVoiceId =
      when {
        !hasSeededVoiceFromRepo -> {
          hasSeededVoiceFromRepo = true
          if (
            snap.selectedVoiceId.isNotBlank() &&
              snap.selectedVoiceId != TtsSettingsRepository.DEFAULT_SYSTEM_VOICE &&
              voices.any { it.id == snap.selectedVoiceId }
          ) {
            snap.selectedVoiceId
          } else {
            ""
          }
        }
        currentVoice.isEmpty() -> ""
        voices.any { it.id == currentVoice } -> currentVoice
        snap.selectedVoiceId.isNotBlank() &&
          snap.selectedVoiceId != TtsSettingsRepository.DEFAULT_SYSTEM_VOICE &&
          voices.any { it.id == snap.selectedVoiceId } -> snap.selectedVoiceId
        else -> ""
      }

    _uiState.update { cur ->
      cur.copy(
        ttsEngineId = effectiveEngineId,
        ttsModelName = modelName,
        ttsReadiness = readiness,
        unavailableModelName = effective.notice?.modelName,
        supportsSpeedControl = service.supportsSpeedControl,
        languageOptions = languageOptions,
        selectedLanguageCode = resolvedLang,
        availableVoices = voices,
        selectedVoiceId = resolvedVoiceId,
      )
    }
  }

  private fun buildLanguageOptions(
    engineId: String,
    model: Model?,
    liveModels: List<com.google.ai.edge.gallery.services.tts.TtsModelMetadata>,
  ): List<TtsLanguageOption> {
    val rawTags =
      buildList {
          if (model != null) {
            val fromProfile = TtsModelRegistry.supportedLanguages(model)
            if (fromProfile.isNotEmpty()) {
              addAll(fromProfile)
            } else {
              addAll(speechSelectionUseCase.supportedLanguageCodes(model))
            }
          }
          val liveMeta =
            liveModels.firstOrNull {
              it.modelId == engineId ||
                (model != null && (it.modelId == model.modelId || it.modelId == model.ttsProfile?.engineModelId))
            }
          if (liveMeta != null && liveMeta.supportedLanguages.isNotEmpty()) {
            addAll(liveMeta.supportedLanguages)
          }
          if (TtsModelIdentifier.isSystemEngine(engineId)) {
            if (isEmpty()) {
              addAll(ALL_SUPPORTED_LANGUAGES.map { it.toLocale().toLanguageTag() })
            } else {
              // Ensure common gallery locales stay selectable alongside device offline packs.
              for (lang in ALL_SUPPORTED_LANGUAGES) {
                val tag = lang.toLocale().toLanguageTag()
                val primary = tag.substringBefore('-').lowercase(Locale.ROOT)
                if (none { it.substringBefore('-').equals(primary, ignoreCase = true) }) {
                  add(tag)
                }
              }
            }
          }
        }
        .map(::normalizeLocaleTag)
        .filter { it.isNotBlank() && !it.isPseudoLocale() }
        .distinctBy { it.lowercase(Locale.ROOT) }
        .ifEmpty { listOf(DEFAULT_TTS_LANGUAGE_CODE) }

    val displayLocale =
      ConfigurationCompat.getLocales(context.resources.configuration)[0] ?: Locale.getDefault()
    val primaryCounts = rawTags.groupingBy { it.substringBefore('-').lowercase(Locale.ROOT) }.eachCount()

    return rawTags
      .map { tag ->
        val locale = Locale.forLanguageTag(tag)
        val primary = locale.language.lowercase(Locale.ROOT)
        val needsCountryDisambiguation = (primaryCounts[primary] ?: 0) > 1
        val label =
          if (needsCountryDisambiguation && locale.displayCountry.isNotBlank()) {
            locale.getDisplayName(displayLocale)
          } else {
            locale.getDisplayLanguage(displayLocale).ifBlank { tag }
          }
        TtsLanguageOption(
          tag = tag,
          displayName =
            label.replaceFirstChar { ch ->
              if (ch.isLowerCase()) ch.titlecase(displayLocale) else ch.toString()
            },
        )
      }
      .sortedWith(
        compareBy<TtsLanguageOption>(
          { !it.tag.equals(DEFAULT_TTS_LANGUAGE_CODE, ignoreCase = true) },
          { it.displayName.lowercase(Locale.ROOT) },
        )
      )
  }

  private fun buildVoiceOptions(
    engineId: String,
    selectedLang: String,
    allTtsModels: List<Model>,
  ): List<TtsVoice> {
    val autoVoice =
      TtsVoice(
        id = "",
        displayName = context.getString(R.string.tts_feature_voice_auto),
        locale = selectedLang,
      )
    val rawVoices =
      ttsSettingsRepository
        .getAvailableVoicesForEngine(engineId, allTtsModels)
        .filter { it.id != TtsSettingsRepository.DEFAULT_SYSTEM_VOICE && it.id.isNotBlank() }
    if (rawVoices.isEmpty()) {
      return listOf(autoVoice)
    }
    val languageFiltered = ttsSettingsRepository.filterVoicesForLanguage(rawVoices, selectedLang)
    val ordered =
      if (languageFiltered.isNotEmpty()) {
        languageFiltered + rawVoices.filter { v -> languageFiltered.none { it.id == v.id } }
      } else {
        rawVoices
      }
    return listOf(autoVoice) + ordered
  }

  private fun resolveBestLanguageTag(
    requestedTag: String,
    options: List<TtsLanguageOption>,
  ): String {
    if (options.isEmpty()) return requestedTag.ifBlank { DEFAULT_TTS_LANGUAGE_CODE }
    options.firstOrNull { it.tag.equals(requestedTag, ignoreCase = true) }?.let { return it.tag }
    val requestedPrimary = normalizeLocaleTag(requestedTag).substringBefore('-').lowercase(Locale.ROOT)
    options
      .firstOrNull { it.tag.substringBefore('-').equals(requestedPrimary, ignoreCase = true) }
      ?.let { return it.tag }
    options.firstOrNull { it.tag.equals(DEFAULT_TTS_LANGUAGE_CODE, ignoreCase = true) }?.let {
      return it.tag
    }
    return options.first().tag
  }

  fun onInputTextChanged(text: String) {
    _uiState.update { it.copy(inputText = text, errorMessage = null) }
  }

  fun clearInputText() {
    _uiState.update { it.copy(inputText = "", errorMessage = null) }
  }

  fun insertSampleText() {
    val lang = _uiState.value.selectedLanguageCode
    val sample =
      if (lang.startsWith("en", ignoreCase = true)) {
        "Welcome to Google AI Edge Gallery. On-device text-to-speech lets you listen to any text, scrub through the audio timeline, save WAV files directly to Downloads, and share them anywhere."
      } else {
        TtsVoicePreviewPhrases.previewText(lang)
      }
    _uiState.update { it.copy(inputText = sample, errorMessage = null) }
  }

  fun onLanguageSelected(languageTag: String) {
    val normalized = normalizeLocaleTag(languageTag)
    val currentVoice = _uiState.value.selectedVoiceId
    val allVoices =
      ttsSettingsRepository
        .getAvailableVoicesForEngine(
          _uiState.value.ttsEngineId,
          supplementarySpeechModelRepository.models.value,
        )
        .filter { it.id != TtsSettingsRepository.DEFAULT_SYSTEM_VOICE && it.id.isNotBlank() }
    val matching = ttsSettingsRepository.filterVoicesForLanguage(allVoices, normalized)
    val nextVoice =
      if (currentVoice.isEmpty() || matching.none { it.id == currentVoice }) "" else currentVoice
    val updatedVoices = buildVoiceOptions(_uiState.value.ttsEngineId, normalized, supplementarySpeechModelRepository.models.value)

    ttsSettingsRepository.setSelectedLanguageCode(
      normalized,
      supplementarySpeechModelRepository.models.value,
    )
    _uiState.update {
      it.copy(
        selectedLanguageCode = normalized,
        availableVoices = updatedVoices,
        selectedVoiceId = nextVoice,
        errorMessage = null,
      )
    }
  }

  fun onVoiceSelected(voiceId: String) {
    if (voiceId.isNotBlank()) {
      ttsSettingsRepository.setSelectedTtsVoice(voiceId)
    } else {
      ttsSettingsRepository.setSelectedTtsVoice(TtsSettingsRepository.DEFAULT_SYSTEM_VOICE)
    }
    _uiState.update { it.copy(selectedVoiceId = voiceId, errorMessage = null) }
  }

  fun generateSpeech() {
    val text = _uiState.value.inputText.trim()
    if (text.isEmpty() || _uiState.value.isGenerating) return

    generationJob?.cancel()
    releaseMediaPlayer()
    onRunningStateChangedCallback(true)

    val snapshot = _uiState.value
    val activeVoiceLabel =
      snapshot.availableVoices.firstOrNull { it.id == snapshot.selectedVoiceId }?.displayName
        ?: context.getString(R.string.tts_feature_voice_auto)
    val targetEngineId =
      if (snapshot.unavailableModelName != null) {
        TtsModelIdentifier.ANDROID_NATIVE
      } else {
        snapshot.ttsEngineId
      }
    val config =
      TtsConfig(
        modelId = targetEngineId,
        languageCode = snapshot.selectedLanguageCode.ifBlank { DEFAULT_TTS_LANGUAGE_CODE },
        voiceId = snapshot.selectedVoiceId.takeIf { it.isNotBlank() },
        queueMode = TtsQueueMode.FLUSH,
      )

    _uiState.update {
      it.copy(
        isGenerating = true,
        statusMessage = context.getString(R.string.tts_feature_preparing_status, snapshot.ttsModelName),
        errorMessage = null,
        isPlaying = false,
        currentPositionMs = 0L,
        isScrubbing = false,
        scrubPositionMs = 0L,
      )
    }

    generationJob = viewModelScope.launch {
      try {
        val result =
          generator.generateAudio(
            text = text,
            config = config,
            modelDisplayName =
              if (snapshot.unavailableModelName != null) ANDROID_SYSTEM_TTS_MODEL.displayName
              else snapshot.ttsModelName,
            voiceLabel = activeVoiceLabel,
            onStatusUpdate = { status ->
              _uiState.update { it.copy(statusMessage = status) }
            },
          )
        prepareMediaPlayer(result.wavFilePath)
        _uiState.update {
          it.copy(
            isGenerating = false,
            statusMessage = "",
            generatedAudio = result,
            currentPositionMs = 0L,
            scrubPositionMs = 0L,
            isScrubbing = false,
            isPlaying = false,
          )
        }
      } catch (_: CancellationException) {
        _uiState.update { it.copy(isGenerating = false, statusMessage = "") }
      } catch (e: Exception) {
        Log.e(TAG, "Failed generating TTS audio", e)
        val mappedError = mapTtsServiceError(e)
        _uiState.update {
          it.copy(
            isGenerating = false,
            statusMessage = "",
            speechEngineError = mappedError,
            errorMessage =
              if (mappedError == null) e.localizedMessage ?: "Failed to generate audio."
              else null,
          )
        }
      } finally {
        onRunningStateChangedCallback(false)
      }
    }
  }

  fun cancelGeneration() {
    generationJob?.cancel()
    generationJob = null
    runCatching { ttsServiceProvider.stopAll() }
    onRunningStateChangedCallback(false)
    _uiState.update { it.copy(isGenerating = false, statusMessage = "") }
  }

  private fun prepareMediaPlayer(filePath: String) {
    releaseMediaPlayer()
    playerPrepared = false
    val player = MediaPlayer()
    player.setAudioAttributes(
      AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    )
    player.setDataSource(filePath)
    player.prepare()
    player.setOnCompletionListener {
      playbackTickerJob?.cancel()
      _uiState.update { cur ->
        cur.copy(
          isPlaying = false,
          currentPositionMs = cur.generatedAudio?.durationMs ?: 0L,
        )
      }
    }
    mediaPlayer = player
    playerPrepared = true
  }

  fun togglePlayPause() {
    val audio = _uiState.value.generatedAudio ?: return
    if (!playerPrepared || mediaPlayer == null) {
      runCatching { prepareMediaPlayer(audio.wavFilePath) }
        .onFailure {
          _uiState.update { s -> s.copy(errorMessage = it.localizedMessage) }
          return
        }
    }
    val player = mediaPlayer ?: return
    if (player.isPlaying) {
      pausePlaybackInternal(player)
    } else {
      startPlaybackInternal(player, audio.durationMs)
    }
  }

  fun stopPlayback() {
    playbackTickerJob?.cancel()
    wasPlayingBeforeScrub = false
    mediaPlayer?.let { player ->
      runCatching {
        if (player.isPlaying) {
          player.pause()
        }
      }
    }
    _uiState.update { it.copy(isPlaying = false, isScrubbing = false) }
  }

  fun replayFromStart() {
    val audio = _uiState.value.generatedAudio ?: return
    if (!playerPrepared || mediaPlayer == null) {
      runCatching { prepareMediaPlayer(audio.wavFilePath) }.getOrNull() ?: return
    }
    val player = mediaPlayer ?: return
    runCatching { player.seekTo(0) }
    _uiState.update { it.copy(currentPositionMs = 0L, scrubPositionMs = 0L) }
    startPlaybackInternal(player, audio.durationMs)
  }

  fun seekRelative(deltaMs: Long) {
    val audio = _uiState.value.generatedAudio ?: return
    val base = _uiState.value.displayPositionMs
    seekTo((base + deltaMs).coerceIn(0L, audio.durationMs))
  }

  fun seekTo(positionMs: Long) {
    val audio = _uiState.value.generatedAudio ?: return
    val clamped = positionMs.coerceIn(0L, audio.durationMs)
    mediaPlayer?.let { player ->
      if (playerPrepared) {
        runCatching { player.seekTo(clamped.toInt()) }
      }
    }
    _uiState.update { it.copy(currentPositionMs = clamped, scrubPositionMs = clamped) }
  }

  fun startOrUpdateScrub(positionMs: Long) {
    val duration = _uiState.value.generatedAudio?.durationMs ?: return
    val clamped = positionMs.coerceIn(0L, duration)
    if (!_uiState.value.isScrubbing) {
      wasPlayingBeforeScrub = _uiState.value.isPlaying
    }
    _uiState.update { it.copy(isScrubbing = true, scrubPositionMs = clamped) }
  }

  fun finishScrub() {
    if (!_uiState.value.isScrubbing) return
    val targetMs = _uiState.value.scrubPositionMs
    val audio = _uiState.value.generatedAudio
    mediaPlayer?.let { player ->
      if (playerPrepared) {
        runCatching { player.seekTo(targetMs.toInt()) }
        if (wasPlayingBeforeScrub && !player.isPlaying && audio != null) {
          startPlaybackInternal(player, audio.durationMs)
        }
      }
    }
    _uiState.update { it.copy(isScrubbing = false, currentPositionMs = targetMs) }
    wasPlayingBeforeScrub = false
  }

  fun onWordClicked(span: TimedWordSpan) {
    val audio = _uiState.value.generatedAudio ?: return
    if (!playerPrepared || mediaPlayer == null) {
      runCatching { prepareMediaPlayer(audio.wavFilePath) }.getOrNull() ?: return
    }
    val player = mediaPlayer ?: return
    val targetMs = span.startMs.coerceIn(0L, audio.durationMs)
    runCatching { player.seekTo(targetMs.toInt()) }
    _uiState.update { it.copy(currentPositionMs = targetMs, scrubPositionMs = targetMs, isScrubbing = false) }
    if (!player.isPlaying) {
      startPlaybackInternal(player, audio.durationMs)
    }
  }

  fun setPlaybackSpeed(speed: Float) {
    val clamped = speed.coerceIn(0.5f, 2.0f)
    _uiState.update { it.copy(playbackSpeed = clamped) }
    val player = mediaPlayer ?: return
    if (playerPrepared && player.isPlaying) {
      runCatching { player.playbackParams = player.playbackParams.setSpeed(clamped) }
    }
  }

  private fun startPlaybackInternal(player: MediaPlayer, durationMs: Long) {
    if (_uiState.value.currentPositionMs >= durationMs - 80L && durationMs > 0L) {
      runCatching { player.seekTo(0) }
      _uiState.update { it.copy(currentPositionMs = 0L) }
    }
    runCatching {
      player.start()
      // Only update PlaybackParams while actively playing so paused MediaPlayer doesn't auto-play.
      val speed = _uiState.value.playbackSpeed
      val activeSpeed = runCatching { player.playbackParams.speed }.getOrDefault(1.0f)
      if (kotlin.math.abs(activeSpeed - speed) > 0.01f) {
        player.playbackParams = player.playbackParams.setSpeed(speed)
      }
      _uiState.update { it.copy(isPlaying = true) }
      startPlaybackTicker()
    }.onFailure { e ->
      Log.e(TAG, "Failed starting WAV playback", e)
      _uiState.update { it.copy(isPlaying = false, errorMessage = e.localizedMessage) }
    }
  }

  private fun pausePlaybackInternal(player: MediaPlayer) {
    playbackTickerJob?.cancel()
    runCatching {
      if (player.isPlaying) {
        player.pause()
      }
    }
    val pos = runCatching { player.currentPosition.toLong() }.getOrDefault(_uiState.value.currentPositionMs)
    _uiState.update { it.copy(isPlaying = false, currentPositionMs = pos.coerceAtLeast(0L)) }
  }

  private fun startPlaybackTicker() {
    playbackTickerJob?.cancel()
    playbackTickerJob = viewModelScope.launch {
      while (isActive) {
        val player = mediaPlayer ?: break
        val playing = runCatching { player.isPlaying }.getOrDefault(false)
        if (!playing) {
          break
        }
        if (!_uiState.value.isScrubbing) {
          val pos = runCatching { player.currentPosition.toLong() }.getOrDefault(0L).coerceAtLeast(0L)
          _uiState.update { cur ->
            val maxDur = cur.generatedAudio?.durationMs ?: pos
            cur.copy(currentPositionMs = pos.coerceAtMost(maxDur))
          }
        }
        delay(PLAYBACK_TICK_MS)
      }
    }
  }

  fun saveToDownloads() {
    val audio = _uiState.value.generatedAudio ?: return
    if (_uiState.value.isSavingToDownloads) return
    _uiState.update { it.copy(isSavingToDownloads = true, errorMessage = null) }
    viewModelScope.launch {
      val result =
        generator.saveWavToDownloads(
          wavFile = File(audio.wavFilePath),
          displayName = audio.suggestedFileName,
        )
      _uiState.update { cur ->
        if (result.isSuccess) {
          cur.copy(
            isSavingToDownloads = false,
            statusToastMessage =
              context.getString(R.string.tts_feature_saved_downloads_msg, audio.suggestedFileName),
          )
        } else {
          cur.copy(
            isSavingToDownloads = false,
            errorMessage =
              result.exceptionOrNull()?.localizedMessage
                ?: context.getString(R.string.tts_feature_save_failed_msg),
          )
        }
      }
    }
  }

  fun createShareAudioIntent(): Intent? {
    val audio = _uiState.value.generatedAudio ?: return null
    return generator.createShareIntent(
      wavFile = File(audio.wavFilePath),
      displayName = audio.suggestedFileName,
      chooserTitle = context.getString(R.string.tts_feature_share_chooser_title),
    )
  }

  fun consumeStatusToast() {
    _uiState.update { it.copy(statusToastMessage = null) }
  }

  fun dismissError() {
    _uiState.update { it.copy(errorMessage = null) }
  }

  fun dismissSpeechEngineError() {
    _uiState.update { it.copy(speechEngineError = null) }
  }

  private fun mapTtsServiceError(error: Throwable): SpeechEngineError? {
    val cause =
      when (error) {
        is TtsServiceError.ServiceDisconnected -> SpeechEngineErrorCause.SPEECH_SERVICES_OUTDATED
        is TtsServiceError.VoiceNotInstalledYet -> SpeechEngineErrorCause.LANGUAGE_NOT_INSTALLED
        is TtsServiceError.UnsupportedOperation -> SpeechEngineErrorCause.NOT_SUPPORTED
        is TtsServiceError -> SpeechEngineErrorCause.OTHER
        else -> return null
      }
    return SpeechEngineError(kind = SpeechEngineKind.VOICE, cause = cause)
  }

  private fun releaseMediaPlayer() {
    playbackTickerJob?.cancel()
    playbackTickerJob = null
    playerPrepared = false
    mediaPlayer?.let { player ->
      runCatching { if (player.isPlaying) player.stop() }
      runCatching { player.release() }
    }
    mediaPlayer = null
  }

  override fun onCleared() {
    super.onCleared()
    generationJob?.cancel()
    releaseMediaPlayer()
    onRunningStateChangedCallback(false)
  }
}
