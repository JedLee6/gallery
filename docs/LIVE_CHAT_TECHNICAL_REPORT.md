# Live Chat Technical Architecture Report

**Repository:** `JedLee6/gallery` (Google AI Edge Gallery fork)  
**Task ID:** `BuiltInTaskId.LLM_LIVE_CHAT`  
**Primary Package:** `com.google.ai.edge.gallery.customtasks.livechat`  
**Key Supporting Package:** `com.google.ai.edge.gallery.services.asr` / `com.google.ai.edge.gallery.services.tts`

This document provides a detailed technical reference for every feature inside the **Live Chat** full-duplex voice and multimodal conversation experience, including Mermaid diagrams illustrating the operating principle of each subsystem.

---

## Table of Contents

1. [High-Level Architecture](#1-high-level-architecture)
2. [Session Lifecycle & Phase State Machine](#2-session-lifecycle--phase-state-machine)
3. [Model Selection & Subsystem Filtering](#3-model-selection--subsystem-filtering)
4. [Entry Greeting](#4-entry-greeting)
5. [Full-Duplex Audio Session & 3-Layer Echo Cancellation](#5-full-duplex-audio-session--3-layer-echo-cancellation)
6. [Dual-Path Barge-In Interruption](#6-dual-path-barge-in-interruption)
7. [Continuous ASR & Adaptive Silence Endpoint Detection](#7-continuous-asr--adaptive-silence-endpoint-detection)
8. [Multi-Language Support (TTS & ASR)](#8-multi-language-support-tts--asr)
9. [Streaming PCM Audio Player & Dual Playback Pipelines](#9-streaming-pcm-audio-player--dual-playback-pipelines)
10. [Real-Time Word Highlighting & Auto-Scroll](#10-real-time-word-highlighting--auto-scroll)
11. [Multimodal Camera Vision & Subtitle Toggle](#11-multimodal-camera-vision--subtitle-toggle)
12. [Control Dock, Mic Waveform & Session History](#12-control-dock-mic-waveform--session-history)
13. [Source File Map & Unit Test Coverage](#13-source-file-map--unit-test-coverage)

---

## 1. High-Level Architecture

Live Chat is registered as a Hilt-injected `CustomTask` (`LiveChatTask`) implementing ChatGPT-style hands-free conversation on-device. The UI (`LiveChatScreen`) observes a single immutable `StateFlow<LiveChatUiState>` exposed by `LiveChatViewModel`, while domain responsibilities are split into dedicated coordinators and pure, unit-testable helper objects.

```mermaid
flowchart LR
    subgraph UI["UI Layer (Jetpack Compose)"]
        Task["LiveChatTask"]
        Screen["LiveChatScreen"]
        Dock["LiveChatControlDock"]
        HistoryUI["LiveChatHistorySideSheet"]
    end

    subgraph VM["State & Orchestration"]
        ViewModel["LiveChatViewModel"]
        HistoryCtrl["LiveChatSessionHistoryController"]
    end

    subgraph ASR["ASR & Capture Pipeline"]
        AsrCoord["LiveChatAsrCoordinator"]
        SilenceDet["LiveChatSilenceEndpointDetector"]
        BargeEval["LiveChatBargeInEvaluator"]
        AcousticDet["LiveChatAcousticBargeInDetector"]
        AsrSvc["AsrService (System / ML Kit / Parakeet)"]
    end

    subgraph AEC["Echo Cancellation Bridge"]
        AudioSess["AndroidLiveChatAudioSessionController"]
        AecBridge["LiveChatEchoCancellationBridge"]
        NlmsAec["SoftwareAcousticEchoCanceller"]
    end

    subgraph LLM["On-Device Multimodal LLM"]
        Runtime["model.runtimeHelper (LiteRT-LM / AICore)"]
        Cam["LiveCameraView + frozenCopy()"]
    end

    subgraph TTS["Multi-Language TTS Pipeline"]
        LangFmt["LiveChatLanguageFormatter"]
        MlKitLid["ML Kit LanguageIdentifier"]
        TtsCoord["LiveChatTtsCoordinator"]
        PcmPlayer["LiveChatPcmAudioPlayer (24 kHz PCM16)"]
        TtsSvc["TtsService (AudioStream / DirectPlayback)"]
    end

    Task --> Screen
    Task --> HistoryUI
    Screen --> Dock
    Screen --> ViewModel
    HistoryUI --> HistoryCtrl
    HistoryCtrl --> ViewModel

    ViewModel --> AsrCoord
    ViewModel --> TtsCoord
    ViewModel --> AudioSess
    ViewModel --> Runtime
    Cam --> ViewModel

    AsrSvc --> AsrCoord
    AsrCoord --> BargeEval
    AsrCoord --> AcousticDet
    AsrCoord --> SilenceDet
    AsrSvc <--> AecBridge
    AecBridge --> NlmsAec
    AudioSess --> AecBridge

    Runtime --> LangFmt
    LangFmt --> TtsCoord
    TtsCoord --> MlKitLid
    TtsCoord --> TtsSvc
    TtsCoord --> PcmPlayer
    PcmPlayer -->|"24kHz->16kHz ref"| AecBridge
```

---

## 2. Session Lifecycle & Phase State Machine

`LiveChatPhase` tracks the macro state of the Live Chat screen. Transitions are coordinated by `LiveChatViewModel`, `onSubsystemReadinessChanged()`, `muteMicrophone()`, `pauseLiveSession()`, `runLiveTurn()`, and `onTtsPlaybackFinished()`.

```mermaid
stateDiagram-v2
    [*] --> WARMING
    WARMING --> READY: "model, ASR, and TTS ready (mic not started)"
    WARMING --> LISTENING: "model, ASR, and TTS ready (mic active)"
    WARMING --> ERROR: "ASR or TTS readiness == ERROR"

    READY --> LISTENING: "startOrResumeLiveSession()"
    PAUSED --> LISTENING: "startOrResumeLiveSession() / unmute"

    LISTENING --> PAUSED: "muteMicrophone() / pauseLiveSession() / background"
    LISTENING --> THINKING: "Silence endpoint or Send Now / text message"

    THINKING --> SPEAKING: "First TTS audio starts"
    THINKING --> LISTENING: "Inference done without audio / error / cancel"
    THINKING --> PAUSED: "muteMicrophone() while idle after cancel"

    SPEAKING --> LISTENING: "TTS finishes & echo tail / barge-in / Stop"
    SPEAKING --> PAUSED: "pauseLiveSession() / Stop while mic muted"

    LISTENING --> ERROR: "Fatal ASR error"
    THINKING --> ERROR: "Fatal TTS/ASR error"
    SPEAKING --> ERROR: "Fatal TTS/ASR error"
    ERROR --> WARMING: "retrySpeechEngine()"
```

**Key Lifecycle Guarantees:**
- **Warm-up gate:** The initialization overlay (`LiveChatInitializingOverlay`) remains visible until `isModelReady`, `asrReadiness == READY`, and `ttsReadiness == READY`.
- **Epoch fencing:** Three independent `AtomicLong` epochs prevent stale callbacks from corrupting state across rapid turns or cancellations: `sessionEpoch` (LLM), `asrSessionEpoch` (ASR), and `ttsPlaybackEpoch` (TTS).
- **App backgrounding:** `OnAppBackgroundedEffect` calls `onAppBackgrounded()`, which pauses live sessions and deactivates `MODE_IN_COMMUNICATION` cleanly. `Lifecycle.Event.ON_RESUME` calls `prepareTtsEngineIfEvicted()` to recover evicted TTS engines.
- **Native conversation safety:** Cancelling an in-flight LiteRT-LM conversation marks `isConversationInitialized = false` so the next turn calls `resetConversation` and replays up to the last 6 turns via `buildReplayPrompt()`.

---

## 3. Model Selection & Subsystem Filtering

Live Chat defines `LIVE_CHAT_MODEL_SELECTION_CONFIG` in `LiveChatModelSelection.kt` with three independent sections and strict modality filters so models never leak across sections.

```mermaid
flowchart TD
    Config["LIVE_CHAT_MODEL_SELECTION_CONFIG"]
    Config --> Main["Main Models (MAIN_MODEL)<br/>LLM & Multimodal models"]
    Config --> Asr["ASR Models (ASR_MODEL)<br/>modelFilter = isLiveChatAsrModel<br/>(model.modelType == ModelType.ASR)"]
    Config --> Tts["TTS Models (TTS_MODEL)<br/>modelFilter = isLiveChatTtsModel<br/>(model.modelType == ModelType.TTS)"]

    Asr --> AsrOpts["System Default, ML Kit ASR,<br/>Parakeet TDT 0.6B, Gemma ASR"]
    Tts --> TtsOpts["Android System (Built-in),<br/>Kokoro 82M, PocketTTS 100M, Phonon 31M"]
```

- `hideSystemSpeechDefaults = false` ensures both built-in Android Speech Recognition and Android System (Built-in) TTS are selectable alongside downloadable on-device models.

---

## 4. Entry Greeting

When all three subsystems first become ready inside a `LiveChatViewModel` lifetime, `playEntryGreeting()` selects a short, random greeting from `LIVE_CHAT_GREETING_RES_IDS` (8 localized strings).

```mermaid
flowchart LR
    Ready["Subsystems Ready<br/>(entryGreetingPlayed == false)"] --> Guard{"Already played,<br/>running, speaking,<br/>or error?"}
    Guard -->|Yes| Skip["Skip"]
    Guard -->|No| Pick["LiveChatGreetingPicker.pick()<br/>(excludes last saved greeting)"]
    Pick --> Save["Save last greeting in<br/>LiveChatPreferencesStore"]
    Save --> Append["Append assistant turn to UI"]
    Append --> Route["audioSessionController.activate()"]
    Route --> Tts["startStreamingTts() -> enqueue -> finish"]
```

Routing the greeting through the normal streaming TTS pipeline ensures it automatically receives:
1. Proper communication audio routing (`MODE_IN_COMMUNICATION`).
2. Echo-cancellation registration (`appendRecentSpokenTtsText`).
3. Real-time word-by-word highlighting in the transcript bubble.

---

## 5. Full-Duplex Audio Session & 3-Layer Echo Cancellation

Because Live Chat keeps the microphone open while the assistant speaks, preventing the assistant's own voice from triggering false barge-in or polluting the user's transcript requires **three coordinated layers**.

```mermaid
flowchart TD
    subgraph Layer1["Layer 1: Audio HAL & Hardware AEC"]
        Mic["Device Microphone"] --> AudioRec["AudioRecord (16 kHz Mono PCM16)<br/>AudioSource.VOICE_COMMUNICATION"]
        AudioRec --> HwFx["Hardware AcousticEchoCanceler<br/>+ NoiseSuppressor (if supported)"]
        AudioMgr["AndroidLiveChatAudioSessionController<br/>MODE_IN_COMMUNICATION +<br/>AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK"]
        AudioMgr -.->|"HAL reference path"| HwFx
    end

    subgraph Layer2["Layer 2: Software Delay-Compensating NLMS AEC"]
        TtsOut["LiveChatPcmAudioPlayer<br/>24 kHz Mono PCM16"] -->|"3:2 downsample"| RefRing["Far-end Reference Ring<br/>(3.0 s @ 16 kHz)"]
        HwFx --> Bridge["LiveChatEchoCancellationBridge"]
        RefRing --> LagSearch["Coarse/Fine Lag Search<br/>(+/- 125 ms around track delay)"]
        Bridge --> LagSearch
        LagSearch --> HwBypass{"hwAecEnabled &&<br/>bestCorr < 0.35?"}
        HwBypass -->|Yes| PassClean["Pass voice untouched"]
        HwBypass -->|No| Nlms["128-tap NLMS Filter<br/>(stepSize=0.45, frozen on double-talk)"]
        Nlms --> PureCheck{"Pure Echo?<br/>(quiet floor / high ERLE /<br/>residual corr >= threshold)"}
        PureCheck -->|Yes| Zero["Zero frame + amplitude = 0f"]
        PureCheck -->|No| Residual["Pass NLMS-cleaned residual<br/>(preserves double-talk user speech)"]
    end

    subgraph Layer3["Layer 3: Transcript Residual-Echo Guard"]
        Residual --> AsrEngine["Selected ASR Engine"]
        PassClean --> AsrEngine
        AsrEngine --> Eval["LiveChatBargeInEvaluator"]
        TtsText["recentSpokenTtsText +<br/>activeSpokenText (max 700 chars)"] --> Eval
        Eval --> Decision{"Echo or<br/>User Speech?"}
        Decision -->|"Prefix match / overlap >= 0.65 /<br/>CJK bigram >= 0.50 / filler"| Suppress["EchoSuppressed<br/>(update ignoredEchoPrefix)"]
        Decision -->|"New speech / explicit<br/>interrupt word"| BargeIn["BargeIn(userText)"]
    end
```

### Key Echo Cancellation Parameters

| Layer / Component | Parameter | Value | Purpose |
| :--- | :--- | :--- | :--- |
| `LiveChatTtsCoordinator` | `POST_TTS_ECHO_TAIL_MS` | `1_100 ms` | Guards against speaker reverb & ASR pipeline lag after TTS ends |
| `EchoSuppressionState` | `DIRECT_PLAYBACK_ECHO_DRAIN_MS` | `400 ms` | Short drain window for `DirectPlayback` engines |
| `SoftwareAcousticEchoCanceller` | `DEFAULT_FILTER_TAPS` | `128` | Adaptive FIR filter length at 16 kHz (8 ms span) |
| `SoftwareAcousticEchoCanceller` | `DEFAULT_NLMS_STEP_SIZE` | `0.45f` | Adaptation speed (`mu`) |
| `SoftwareAcousticEchoCanceller` | `REF_RING_CAPACITY` | `48,000 samples` | 3.0 s far-end reference buffer @ 16 kHz |
| `SoftwareAcousticEchoCanceller` | `LAG_SEARCH_RADIUS_SAMPLES` | `±2,000 samples` | ±125 ms search around `DEFAULT_TRACK_DELAY_SAMPLES` (80 ms) |
| `SoftwareAcousticEchoCanceller` | `DOUBLE_TALK_MIN_RMS` / `MAX_CORR` | `0.055f` / `0.42f` | Freezes NLMS weight updates when user speaks over TTS |
| `SoftwareAcousticEchoCanceller` | `HW_AEC_RESIDUAL_CORR_THRESHOLD` | `0.35f` | Bypasses NLMS if hardware AEC already suppressed echo |
| `LiveChatBargeInEvaluator` | `ECHO_OVERLAP_THRESHOLD` | `0.65f` | Word-level echo suppression threshold |
| `LiveChatBargeInEvaluator` | `CJK_BIGRAM_OVERLAP_THRESHOLD` | `0.50f` | Character bigram overlap threshold for CJK scripts |

### Audio Routing & Headset Detection
`AndroidLiveChatAudioSessionController` prefers external communication devices (`TYPE_BLE_HEADSET`, `TYPE_BLUETOOTH_SCO`, `TYPE_WIRED_HEADSET`, `TYPE_USB_HEADSET`, `TYPE_HEARING_AID`) over `TYPE_BUILTIN_SPEAKER`. It registers a route probe polled at most every `1_000 ms` so `SoftwareAcousticEchoCanceller` becomes a transparent pass-through when headphones are connected (no acoustic speaker-to-mic bleed).

---

## 6. Dual-Path Barge-In Interruption

Loud speaker TTS can degrade microphone SNR enough that ASR emits no words while the user is actively trying to interrupt. Live Chat solves this with **two parallel interruption paths**:

```mermaid
sequenceDiagram
    participant User
    participant Mic as "Post-AEC Mic Stream"
    participant Acoustic as "LiveChatAcousticBargeInDetector"
    participant Asr as "ASR Engine + BargeInEvaluator"
    participant VM as "LiveChatViewModel"
    participant TTS as "TTS + LiveChatPcmAudioPlayer"
    participant LLM as "LiteRT-LM Inference"

    User->>Mic: Speaks while AI is speaking
    par Acoustic Path (Energy-based, fast)
        Mic->>Acoustic: onAudioAmplitude(level, isTtsSpeaking=true, nowMs)
        Note over Acoustic: After 350 ms onset grace:<br/>level >= max(minAmp, echoFloor + margin)<br/>for minFrames & minMs
        Acoustic-->>VM: true (once per TTS turn)
        VM->>TTS: requestStopAndFlushImmediately()
        VM->>LLM: cancel job & mark conversation uninitialized
        VM-->>VM: phase = LISTENING (speaker now silent for ASR)
    and Transcript Path (Semantic)
        Mic->>Asr: Audio frames
        Asr-->>VM: LiveChatAsrEvaluation.BargeIn(userText)
        VM->>TTS: requestStopAndFlushImmediately()
        VM->>LLM: cancel job & record partial turn (wasInterrupted=true)
        VM-->>VM: phase = LISTENING, liveTranscript = userText
        VM-->>VM: scheduleSilenceAutoSubmit()
    end
```

### Acoustic Barge-In Presets (`LiveChatBargeInSensitivity`)

| Preset | `minAmplitudeThreshold` | `echoFloorMargin` | `minSustainedFrames` | `minSustainedMs` |
| :--- | :---: | :---: | :---: | :---: |
| `LOW` | `0.52f` | `0.24f` | `6` | `260 ms` |
| `MEDIUM` *(default)* | `0.38f` | `0.18f` | `4` | `180 ms` |
| `HIGH` | `0.28f` | `0.14f` | `3` | `140 ms` |

- **Onset grace period:** `350 ms` after TTS starts to calibrate the residual echo floor EMA without false triggers on speaker-start pops.
- **Single-fire per turn:** `triggeredForCurrentTtsTurn` prevents repeated interrupts for the same TTS utterance.
- **Explicit interrupt phrases:** Single words like `"stop"`, `"wait"`, `"pause"`, `"quiet"`, `"cancel"`, `"hey"`, `"actually"`, `"excuse"`, `"hold"`, `"no"`, `"sorry"` bypass noise-filler suppression when not present in recent TTS text.
- **Noise filler filtering:** Single-word residual fillers (`"a"`, `"the"`, `"uh"`, `"um"`, etc.) and single non-CJK letters do not interrupt TTS.

---

## 7. Continuous ASR & Adaptive Silence Endpoint Detection

`LiveChatAsrCoordinator` keeps ASR listening continuously across turns, pauses, and recognition segment rollovers.

```mermaid
flowchart TD
    Start["startContinuousAsrListening()"] --> Prep["prepareSelectedAsrEngine()<br/>(check engine + language pack)"]
    Prep --> AmpLoop["Collect service.currentAmplitude<br/>(update UI audioLevel, check acoustic barge-in,<br/>feed LiveChatSilenceEndpointDetector)"]
    Prep --> RecSeg["startRecognitionSegment(epoch, segmentBase)"]
    RecSeg --> Emit["Collect segmentText"]
    Emit --> Join["joinTranscript(segmentBase, segmentText)"]
    Join --> Eval["handleAsrTranscriptUpdate()"]
    Eval -->|"UserSpeech / BargeIn"| UpdateDet["silenceEndpointDetector.onUserTranscriptUpdated()"]
    UpdateDet --> Timer["scheduleSilenceAutoSubmit()<br/>(1,250 ms countdown)"]
    RecSeg -->|"Segment completes /<br/>NoSpeechDetected"| Rollover["Save confirmedAsrTranscript &<br/>scheduleNextRecognitionSegmentIfNeeded()"]
    Timer -->|"remainingDelayMs == 0"| Submit["submitCurrentSpokenUtterance()"]
```

### Handling Long Utterances on Windowed ASR (e.g., Parakeet)
Stateful on-device ASR models (such as 5-second windowed Parakeet) can go several seconds without emitting a transcript update while the user is still speaking continuously. `LiveChatSilenceEndpointDetector` solves this:
- `DEFAULT_SILENCE_SUBMIT_DELAY_MS = 1_250L` — silence wait after last speech activity.
- `DEFAULT_MIN_VOICE_AMPLITUDE_THRESHOLD = 0.22f` with `DEFAULT_NOISE_FLOOR_MARGIN = 0.12f` over an adaptive ambient noise floor EMA.
- `DEFAULT_SUSTAINED_VOICE_FRAMES_REQUIRED = 2` consecutive above-threshold frames extend the turn timer.
- `DEFAULT_MAX_AMPLITUDE_EXTENSION_AFTER_TRANSCRIPT_MS = 8_000L` — bounds amplitude-only extensions so continuous background noise can never hold a turn open forever.
- Duplicate partial/final emissions with identical normalized text return `false` from `onUserTranscriptUpdated()` so they do not artificially keep resetting the countdown.

### Post-TTS Echo Segment Reset
After TTS finishes and the echo tail expires (`POST_TTS_ECHO_TAIL_MS + 100L = 1_200 ms`), `resetAsrSegmentAfterEchoIfIdle()` clears any stale `ignoredEchoPrefix` / recognizer buffer if the user hasn't started speaking, ensuring the next turn begins cleanly.

---

## 8. Multi-Language Support (TTS & ASR)

### 8.1 Multi-Language TTS Pipeline (Per-Chunk ML Kit Language ID)

Rather than relying on fragile prompt-only language tags, Live Chat splits streaming LLM output on sentence boundaries, common punctuation/clause symbols, and Unicode script transitions, then identifies each chunk's language on-device using **ML Kit Language Identification** (`com.google.mlkit.nl.languageid.LanguageIdentification`).

```mermaid
flowchart TD
    LlmStream["Streaming LLM Tokens"] --> Consume["LiveChatLanguageFormatter<br/>.consumeStreamingSegments()"]
    Consume --> Split["splitSentenceByCommonSymbols()<br/>• Quotes/parens<br/>• Punctuation (.!?,;:—–、，；：،؛؟।॥)<br/>• Unicode script transitions<br/>• Merge short lightweight comma chunks"]
    Split --> Clean["TtsTextNormalizer.cleanMarkdownForSpeech()<br/>(strip markdown & emojis)"]
    Clean --> Lid["identifyLanguageTagForSegment()<br/>ML Kit LanguageIdentifier<br/>(confidence >= 0.5f, timeout = 500 ms)"]
    Lid --> Norm["normalizeLanguageCode()<br/>• Reject 'und' and '*-Latn'<br/>• Map cmn->zh, in->id, iw->he, ji->yi<br/>• Expand short codes (de -> de-DE)"]
    Norm --> Resolve["resolveSegmentLanguageAndVoice()<br/>• Exact or primary lang match<br/>• Clear incompatible default voiceId<br/>on foreign language"]
    Resolve --> Fallback["prepareSegmentServiceOrFallback()<br/>If selected engine lacks lang or pack:<br/>try Android Native TTS first,<br/>else fall back to default TTS lang"]
    Fallback --> Coalesce["coalesceReadyAudioStreamSegmentsAsync()<br/>(merge adjacent same-language chunks<br/>up to 320 chars; keep boundaries intact)"]
    Coalesce --> Barrier{"Model or language<br/>changed?"}
    Barrier -->|Yes| Drain["Queue LivePreparedTtsSegment.Drain<br/>(finishStream + stopAndFlush AudioTrack)"]
    Barrier -->|No| Synth["Synthesize & Play"]
    Drain --> Synth
```

**Why this prevents overlapping speech & mispronunciations:**
- **Short-chunk merging:** `mergeShortLightweightChunks()` merges very short comma-terminated chunks of the same script family so ML Kit Language ID has enough context to identify the language reliably.
- **Drain barrier on engine/language switch:** `shouldWaitForPriorPlaybackBeforeSegment()` detects when either `modelId` or `languageCode` changes and inserts a `LivePreparedTtsSegment.Drain` barrier. Buffered PCM audio in `LiveChatPcmAudioPlayer` drains completely before the new engine/language begins speaking, preventing concurrent playback.
- **Voice clearing:** When switching from e.g. English (`en-US`) to German (`de-DE`), `defaultVoiceId` is cleared to `null` so the target engine chooses an appropriate voice for the foreign locale instead of locking to an English voice.

### 8.2 ASR Language Configuration

```mermaid
flowchart LR
    Repo["AsrSettingsRepository<br/>.selectedLanguageCode"] --> Prep["prepareSelectedAsrEngine()"]
    Prep --> CheckPack{"metadata.installsLanguagePacks?"}
    CheckPack -->|"Yes (ML Kit Basic)"| Verify["Verify language pack installed<br/>else report LANGUAGE_NOT_INSTALLED"]
    CheckPack -->|"No (Parakeet / System / Advanced)"| Ready["Prepare AsrService with<br/>AsrPreparationConfig(languageCode)"]
    Verify --> Ready
```

- ASR language selection is driven by `asrSettingsRepository.selectedLanguageCode` (defaulting to `"en-US"`). Changing `selectedModelId` or `selectedLanguageCode` automatically triggers `prepareAsrEngine()`.
- Multi-language auto-detection on ASR depends on the selected engine (for example, Parakeet supports multi-language detection natively, whereas ML Kit Basic listens in the single configured language pack).

### 8.3 Supported Languages Matrix (ASR & TTS)

Configured in `services/asr/AsrModelRegistry.kt`, `services/tts/MediaPipeTtsModels.kt`, and `model_allowlists/1_0_24.json`:

#### ASR (Understanding / Listening)

| Model | Supported | Mode | Locales |
| :--- | :--- | :--- | :--- |
| **ML Kit ASR (Basic)** | **15 locales** (14 languages) | Single selected language per session (per-language pack download) | `en-US`, `fr-FR`, `it-IT`, `de-DE`, `es-ES`, `hi-IN`, `ja-JP`, `pt-BR`, `tr-TR`, `pl-PL`, `cmn-Hans-CN`, `ko-KR`, `cmn-Hant-TW`, `ru-RU`, `vi-VN` |
| **ML Kit ASR (Advanced)** | **21 locales** (20 languages) | Auto-detects language | `en-US`, `ko-KR`, `es-ES`, `fr-FR`, `de-DE`, `it-IT`, `pt-PT`, `cmn-Hans-CN`, `cmn-Hant-TW`, `ja-JP`, `th-TH`, `ru-RU`, `nl-NL`, `da-DK`, `sv-SE`, `pl-PL`, `hi-IN`, `vi-VN`, `id-ID`, `ar-SA`, `tr-TR` |
| **Parakeet TDT 0.6B ASR** | **25 locales** (25 European languages) | Auto-detects language | `bg-BG`, `hr-HR`, `cs-CZ`, `da-DK`, `nl-NL`, `en-US`, `et-EE`, `fi-FI`, `fr-FR`, `de-DE`, `el-GR`, `hu-HU`, `it-IT`, `lv-LV`, `lt-LT`, `mt-MT`, `pl-PL`, `pt-PT`, `ro-RO`, `ru-RU`, `sk-SK`, `sl-SI`, `es-ES`, `sv-SE`, `uk-UA` |
| **Android Speech Recognition (Built-in)** | **Device-dependent** | Single selected language | Uses the phone's built-in recognizer; the UI picker lists the `21` locales from `MLKIT_ADVANCED_SUPPORTED_LOCALES` |

#### TTS (Speaking)

| Model | Supported | Locales |
| :--- | :--- | :--- |
| **ML Kit TTS** | **20 locales** (17 languages) | `da-DK`, `de-DE`, `en-GB`, `en-US`, `es-ES`, `es-US`, `fr-CA`, `fr-FR`, `hi-IN`, `id-ID`, `it-IT`, `ja-JP`, `ko-KR`, `nb-NO`, `nl-NL`, `pl-PL`, `pt-BR`, `ru-RU`, `sv-SE`, `tr-TR` |
| **Kokoro 82M (TTS)** | **9 locales** (8 languages) | `en-US`, `en-GB`, `es-ES`, `fr-FR`, `hi-IN`, `it-IT`, `pt-BR`, `ja-JP`, `zh-CN` |
| **PocketTTS 100M (TTS)** | **7 locales** (7 languages) | `en-US`, `fr-FR`, `de-DE`, `es-ES`, `it-IT`, `pt-BR`, `nl-NL` |
| **Phonon 31M (TTS)** | **1 locale** (1 language) | `en-US` |
| **Android System (Built-in)** | **Device-dependent** | Whatever languages/voices are installed on the device's Android TTS engine |

> **Routing note:** If the selected on-device TTS model does not support the language detected by ML Kit Language Identification for a chunk (for example, German on `Kokoro 82M` or any non-English chunk on `Phonon 31M`), Live Chat automatically routes that segment to **Android System (Built-in) TTS** when available.

---

## 9. Streaming PCM Audio Player & Dual Playback Pipelines

Live Chat supports both streaming PCM engines (`TtsOutput.AudioStream`: Kokoro 82M, PocketTTS 100M, Phonon 31M) and direct-playback engines (`TtsOutput.DirectPlayback`: Android System TTS, ML Kit TTS) through a producer/consumer architecture in `LiveChatTtsCoordinator`.

```mermaid
flowchart LR
    subgraph Producer["Producer Coroutine"]
        Ch["ttsChannel (cap 64)"] --> Prep["Resolve lang, fallback,<br/>coalesce (<= 320 chars)"]
        Prep --> Retry["SegmentRetries &<br/>TtsServiceReconnects"]
        Retry --> Branch{"TtsOutput Type"}
        Branch -->|"AudioStream"| StreamJob["streamJob -> pcmChannel"]
        Branch -->|"DirectPlayback"| DirectJob["completionJob<br/>(timeout = max(15s, 180ms/char))"]
    end

    subgraph Consumer["Consumer Loop (preparedQueue)"]
        StreamJob --> Pcm["LiveChatPcmAudioPlayer<br/>24 kHz mono PCM16<br/>• 960 ms AudioTrack buffer<br/>• 280 ms fast floor / 500 ms target<br/>• 560-800 ms underrun recovery<br/>• 80 ms non-blocking sliced writes<br/>• Leading digital silence trim"]
        DirectJob --> Direct["collectDirectPlayback()<br/>+ wordRangeFlow"]
        Pcm --> Ref["Push PCM ref to<br/>LiveChatEchoCancellationBridge"]
    end
```

- **Continuous cross-sentence streaming:** `LiveChatPcmAudioPlayer.playStream()` keeps the `AudioTrack` open across consecutive `AudioStream` segments (`shouldFlushOnEnd()` returns `false` when another `Stream` segment is already queued).
- **Leading silence trimming:** Continuation segments trim leading digital silence (`abs <= 64`, ~`-54 dB`, capped at 500 ms) so inter-sentence gaps sound natural.
- **Lock-free interruption:** `requestStopAndFlushImmediately()` increments `playbackGeneration` and calls `pause()` / `flush()` / `stop()` without suspending on any coroutine mutex, unblocking active writers immediately on barge-in.

---

## 10. Real-Time Word Highlighting & Auto-Scroll

Assistant bubbles highlight both the active sentence and the currently spoken word, smoothly scrolling the transcript list to keep the active line visible.

```mermaid
flowchart TD
    subgraph AudioStreamPath["AudioStream Path (PCM)"]
        Poll["20 ms polling loop<br/>(streamHighlightJob)"] --> Head["pcmAudioPlayer<br/>.currentPlaybackHeadFrames()"]
        Head --> MatchFrame["LiveChatSpokenHighlightMatcher<br/>.findActiveWordIndexForFrame()<br/>(+1680 frames / 70 ms lead,<br/>monotonic high-water mark)"]
        MatchFrame --> State["Update LiveChatUiState:<br/>activeSpokenText, activeSpokenWordIndex"]
    end

    subgraph DirectPath["DirectPlayback Path"]
        RangeFlow["direct.wordRangeFlow"] --> State2["Update LiveChatUiState:<br/>activeSpokenText, activeSpokenWordCharRange"]
    end

    State --> Bubble["LiveChatTranscriptBubble"]
    State2 --> Bubble
    Bubble --> Map["buildHighlightedTextWithSpan()<br/>Normalized text map +<br/>word-token fallback"]
    Map --> Bounds["resolveSafeLineIndex()<br/>-> lineTopY, lineBottomY in root"]
    Bounds --> Scroll["computeHighlightScrollDeltaPx()<br/>targetTopFraction = 0.30f<br/>320 ms FastOutSlowInEasing"]
    Scroll --> UserCheck{"User scrolled manually?<br/>(NestedScrollConnection)"}
    UserCheck -->|No| Animate["transcriptListState.animateScrollBy()"]
    UserCheck -->|Yes| Pause["Pause auto-follow until<br/>next spoken turn"]
```

- **Bounds safety:** `resolveSafeLineIndex()` clamps both text offsets and layout line indices into `[0, lineCount)` to prevent `MultiParagraph.getLineTop` out-of-bounds crashes during streaming updates.

---

## 11. Multimodal Camera Vision & Subtitle Toggle

When the selected main model supports vision (`selectedModel.supportImage == true`), users can enable a full-screen live camera backdrop (`LiveCameraView`).

```mermaid
flowchart LR
    CamBtn["Camera Toggle Button"] --> Perm["CAMERA Permission Check"]
    Perm --> LiveCam["LiveCameraView<br/>(preferredSize = 640,<br/>front/back switch)"]
    LiveCam -->|"onBitmap"| Ref["latestCameraBitmapRef<br/>+ pendingCameraFrameDeferred"]
    LiveCam --> Close["imageProxy.close()"]

    Submit["User speaks or sends text"] --> Snap["captureCameraSnapshotBitmap()<br/>(immutable frozenCopy())"]
    Snap -->|"if null"| Wait["awaitCameraSnapshotBitmap()<br/>(800 ms timeout)"]
    Wait --> Prep["prepareFrameBitmap()<br/>center-crop square -> scale 512x512"]
    Prep --> Llm["runInference(images=[bitmap])<br/>+ EXTRA_CONTEXT_MULTI_TURN_VISION_SESSION<br/>for AICore"]

    CamBtn -->|"when camera enabled"| SubBtn["Subtitle Button (left of Camera)<br/>Subtitles / SubtitlesOff"]
    SubBtn --> Toggle["showChatBubbles = !isCameraActive || showSubtitles<br/>AnimatedVisibility(fadeIn/fadeOut)"]
```

- When the camera is turned off, `showSubtitles` automatically resets to `true` so chat bubbles are always visible in voice-only mode.
- While the camera is active, `LiveChatControlDock` tightens spacing (`6.dp`) and secondary icon button sizes (`40.dp`) so Subtitle, Camera, Flip Camera, Mic, Stop/Send, and Keyboard buttons all fit cleanly.

---

## 12. Control Dock, Mic Waveform & Session History

### 12.1 Bottom Control Dock (`LiveChatControlDock`)
- **Microphone button:** Strictly toggles mute/unmute (`viewModel.toggleMicActive()`), never interrupting AI speech. When `isLiveSessionActive && audioLevel > 0.06f`, renders a pulsing halo circle and 5-bar `AsrWaveformBars` driven by post-AEC `audioLevel`.
- **Stop button (red):** Shown when `isSpeakingTts || isRunningInference`; uniquely handles manual interruption of the AI (`interruptOrSendNow()`).
- **Send Now button:** Shown when `isRecordingAsr && liveTranscript.isNotBlank()` to submit immediately without waiting for the silence timer.
- **Keyboard button:** Toggles `LiveChatTextComposer` for typed multimodal/text turns.

### 12.2 Session History (`LiveChatSessionHistoryController` & `LiveChatHistorySideSheet`)

```mermaid
flowchart TD
    Save["saveCurrentLiveSession()<br/>(mutex-guarded, requires >= 1 assistant turn)"] --> Proto["ChatSessionProto<br/>taskId = BuiltInTaskId.LLM_LIVE_CHAT<br/>title = first user turn (max 60 chars)"]
    Proto --> Repo["ChatSessionRepository (DataStore)"]
    Repo --> Flow["historySessions: StateFlow<List<ChatSessionProto>>"]
    Flow --> Merge["buildDisplayHistorySessions()<br/>(active session first + persisted sessions)"]
    Merge --> Sheet["LiveChatHistorySideSheet<br/>• + New chat button -> resetLiveSession()<br/>• Expandable transcripts<br/>• Delete single / Clear all"]
```

---

## 13. Source File Map & Unit Test Coverage

### Production Files

| File | Responsibility |
| :--- | :--- |
| `customtasks/livechat/LiveChatTask.kt` | `CustomTask` registration, Hilt binding, history sheet & error dialog wiring |
| `customtasks/livechat/LiveChatTaskModule.kt` | Hilt multibinding module |
| `customtasks/livechat/viewmodels/LiveChatViewModel.kt` | Central state machine, LLM turn execution, camera snapshot capture, greeting |
| `customtasks/livechat/viewmodels/LiveChatSessionHistoryController.kt` | Session persistence, display list assembly, delete/clear-all |
| `customtasks/livechat/services/LiveChatAudioSessionController.kt` | `MODE_IN_COMMUNICATION`, audio focus, headset/speaker route probing |
| `customtasks/livechat/services/LiveChatAsrCoordinator.kt` | Continuous ASR lifecycle, segment rollover, amplitude monitoring |
| `customtasks/livechat/services/LiveChatTtsCoordinator.kt` | Multi-language TTS routing, ML Kit LID, coalescing, drain barriers, retries |
| `customtasks/livechat/services/LiveChatPcmAudioPlayer.kt` | 24 kHz PCM16 `AudioTrack` player, jitter prebuffer, echo ref feed, lock-free stop |
| `customtasks/livechat/models/LiveChatModels.kt` | `LiveChatUiState`, `LiveChatPhase`, `LiveChatTurn`, preferences store |
| `customtasks/livechat/models/LiveChatModelSelection.kt` | Model selection sections & strict `ModelType` filters |
| `customtasks/livechat/models/LiveChatLanguageFormatter.kt` | Streaming sentence/symbol/script splitting & BCP-47 normalization |
| `customtasks/livechat/models/LiveChatBargeInEvaluator.kt` | Transcript residual-echo suppression & semantic barge-in detection |
| `customtasks/livechat/models/LiveChatAcousticBargeInDetector.kt` | Post-AEC energy-based barge-in detector with adaptive echo floor |
| `customtasks/livechat/models/LiveChatSilenceEndpointDetector.kt` | Adaptive silence endpointing with amplitude extension window |
| `customtasks/livechat/models/LiveChatSpokenHighlightMatcher.kt` | Frame-to-word mapping, transcript span lookup, safe scroll math |
| `customtasks/livechat/models/LiveChatGreetingPicker.kt` | Non-repeating random greeting selector |
| `customtasks/livechat/views/LiveChatScreen.kt` | Full-duplex screen, camera backdrop, subtitle toggle, dock, waveform |
| `customtasks/livechat/views/LiveChatHistorySideSheet.kt` | Slide-in history sheet with `+ New chat` button |
| `services/asr/SoftwareAcousticEchoCanceller.kt` | 16 kHz delay-compensating NLMS AEC & `LiveChatEchoCancellationBridge` |

### Unit Test Files

| Test File | What It Verifies |
| :--- | :--- |
| `models/LiveChatAcousticBargeInDetectorTest.kt` | Grace window, sensitivity presets, adaptive echo floor, single-fire per turn |
| `models/LiveChatBargeInEvaluatorTest.kt` | Prefix stripping, echo overlap, CJK bigram echo, interrupt words, fillers |
| `models/LiveChatGreetingPickerTest.kt` | Random greeting selection & avoiding consecutive repeats |
| `models/LiveChatLanguageFormatterTest.kt` | Symbol/script splitting, short chunk merging, BCP-47 & `*-Latn` filtering |
| `models/LiveChatModelSelectionTest.kt` | Strict ASR / TTS filtering & system default inclusion |
| `models/LiveChatSilenceEndpointDetectorTest.kt` | Duplicate transcript ignoring, noise floor adaptation, 8 s extension cap |
| `models/LiveChatSpokenHighlightMatcherTest.kt` | Frame lookup, lead frames, high-water mark, safe line bounds, scroll delta |
| `services/LiveChatPcmAudioPlayerTest.kt` | Jitter prebuffer, underrun recovery, silence trim, draining, lock-free stop |
| `services/LiveChatTtsCoalescingTest.kt` | Same-language coalescing, boundary preservation, drain barrier conditions |
| `services/asr/SoftwareAcousticEchoCancellerTest.kt` | 24 kHz→16 kHz resampling, lag search, NLMS cancellation, double-talk |
