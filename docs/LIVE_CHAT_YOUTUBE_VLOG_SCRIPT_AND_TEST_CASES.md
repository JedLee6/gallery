# YouTube Vlog Script & Demo Test Cases — Live Chat in Google AI Edge Gallery

**Video Angle:** Building a ChatGPT-style, fully **offline**, **open-source**, real-time **Live Chat** voice & vision assistant on Android (fork of Google AI Edge Gallery).  
**Suggested Video Length:** ~6–8 minutes  
**Key Selling Points:** Fast streaming responses • 100% offline & private • Open source • 3-layer Echo Cancellation • Dual-path Barge-In Interruption • Multimodal Camera Vision (with Subtitle Toggle) • Speaks up to **20 locales (17 languages)** & understands up to **25 languages**

---

## Part 1: Pre-Shoot Checklist & Recommended Demo Setup

| Item | Recommended Setting | Why It Matters on Camera |
| :--- | :--- | :--- |
| **Network** | **Airplane Mode ON** (show quick settings swipe) | Proves 100% offline, on-device execution |
| **Main LLM** | `Gemma-4-E2B-it` (or `Gemma-4-E4B-it` if 12 GB+ RAM) | Fast first-token latency + vision support (`supportImage = true`) |
| **ASR Model (Demo A — Multi-language)** | `Parakeet TDT 0.6B ASR` (25 European languages, auto-detect) | Best single model for showing multilingual voice understanding |
| **ASR Model (Demo B — Non-European)** | `ML Kit ASR (Advanced)` (21 locales / 20 languages, auto-detect) or `ML Kit ASR (Basic)` (15 locales) | Needed if speaking Japanese, Chinese, Korean, Hindi, Arabic, etc. |
| **TTS Model** | `ML Kit TTS` (20 locales / 17 languages — install `en-US`, `de-DE`, `fr-FR`, `ja-JP` packs beforehand) **or** `Kokoro 82M (TTS)` + Android System TTS fallback | Seamless multi-language voice switching |
| **Audio** | Phone built-in speaker (at ~60–75% volume) | Actually demonstrates Echo Cancellation live without headphones |
| **B-Roll / Overlay** | Screen recording + overhead/talking-head camera | Shows both real-world audio and crisp transcript word highlighting |
| **Props for Camera Vision** | Coffee mug, book cover, houseplant, or desk gadgets | Instant, unmistakable visual Q&A |

> **Tip:** Open **Live Chat** once off-camera to let the main LLM, ASR, and TTS warm up. Before recording each take, use **History → `+ New chat`** so the transcript starts clean.

---

## Part 2: YouTube Vlog Script

### [0:00 – 0:35] Hook & Airplane Mode Proof

- **Visual:** Fast cut of you speaking to the phone, interrupting it mid-sentence, pointing the camera at a coffee mug, and switching languages. Then cut to you holding the phone and pulling down Quick Settings to show **Airplane Mode ON**.
- **Spoken Script:**
  > "What if you could have a real-time, ChatGPT-style voice and vision conversation on your phone—completely **offline**, zero cloud APIs, zero subscription, and **100% open source**?
  >
  > Today I'm showing off the new **Live Chat** feature I built inside my fork of **Google AI Edge Gallery**. My phone is in **Airplane Mode** right now—no Wi-Fi, no cellular. Let's put it to the test."

---

### [0:35 – 1:15] Entering Live Chat & Fast Streaming Response

- **Visual:** Tap **Live Chat** → show the warm-up overlay briefly (or already ready) → hear the **random spoken entry greeting** with real-time word-by-word highlight.
- **Spoken Script:**
  > "The moment Live Chat finishes warming up, it greets you out loud—and notice how fast and responsive it feels. Under the hood, it doesn't wait for the whole paragraph to finish generating. As soon as the LLM finishes a sentence or clause, it streams directly into the TTS engine and plays back in real time over a 24 kHz audio buffer, while highlighting every word as it's spoken."
- **Demo Action:** Ask a short question (see **TC-01**). Point out the waveform animation on the mic button when you speak and the blue word highlight following the AI's voice.

---

### [1:15 – 2:30] Feature 1 — 3-Layer Echo Cancellation (No Headphones!)

- **Visual:** Hold the phone out loud on speakerphone (~60–75% volume). Show that the mic button stays **active/unmuted** while the AI speaks a longer paragraph, yet the user transcript stays completely empty.
- **On-Screen Graphic (optional):**
  1. `Layer 1: Hardware AEC (VOICE_COMMUNICATION)`
  2. `Layer 2: 128-tap Software NLMS Filter`
  3. `Layer 3: Transcript Residual-Echo Guard`
- **Spoken Script:**
  > "If you've ever tried building full-duplex voice chat on Android, you know the #1 nightmare: the microphone hears the speaker, and the AI starts talking to itself.
  >
  > I solved this with a **3-layer echo cancellation pipeline**:
  > - First, Android's `MODE_IN_COMMUNICATION` route and hardware `AcousticEchoCanceler` + `NoiseSuppressor`.
  > - Second, a custom **delay-compensating 128-tap NLMS adaptive filter** that takes the TTS audio stream, downsamples it from 24 kHz to 16 kHz, aligns the echo lag, and subtracts the AI's voice from the mic in real time.
  > - And third, a **transcript-level residual-echo guard** that compares anything leaking through to the last 700 characters the AI actually spoke.
  >
  > Let's let it give a longer answer on speakerphone—no headphones—and watch the transcript. Nothing gets echoed back as my message."
- **Demo Action:** Run **TC-02**.

---

### [2:30 – 3:40] Feature 2 — Natural Barge-In Interruption

- **Visual:** Ask the AI to tell a short story or explain something in 5–6 sentences. While it is speaking loudly, naturally jump in and say: *"Wait, stop—give me the short version in one sentence."*
- **Spoken Script:**
  > "Echo cancellation is only half the story—you also want to be able to **interrupt the AI mid-sentence** just like talking to a real person.
  >
  > Live Chat uses **dual-path barge-in**:
  > - An **acoustic energy detector** that monitors post-AEC microphone volume over an adaptive echo floor, so even when the speaker is loud it cuts the AI off fast.
  > - And a **semantic transcript evaluator** that catches explicit interrupt phrases like *'stop'*, *'wait'*, or *'actually'* while ignoring tiny noise fillers.
  >
  > Watch what happens when I cut it off right now…"
- **Demo Action:** Run **TC-03** (voice barge-in) and briefly tap the **red Stop button** in **TC-04** to show manual stop vs. mic mute decoupling.
  > "And notice the mic button only mutes/unmutes—the dedicated red Stop button handles manual interruption."

---

### [3:40 – 4:50] Feature 3 — Multimodal Camera Vision + Subtitle Toggle

- **Visual:** Tap the **Camera button** in the bottom dock. Point at a prop (e.g., coffee mug + notebook on your desk). Show the **Subtitle button** that appears to the left of the camera button—toggle it OFF for a clean viewfinder, then ON again.
- **Spoken Script:**
  > "Because this runs on multimodal Gemma models, you can turn on the **live camera** right inside Live Chat.
  >
  > Notice a neat detail too: as soon as the camera turns on, a **subtitle button** appears to the left of the camera button so you can hide or show chat bubbles anytime for a clean camera view.
  >
  > When I ask a question, it grabs an immutable snapshot of the live frame, scales it to 512×512, and sends it straight to the on-device vision model. Let's try it."
- **Demo Action:** Run **TC-05** (ask *"What am I holding right now?"*) and **TC-06** (flip camera / toggle subtitles).

---

### [4:50 – 6:10] Feature 4 — Multilingual Voice Chat (20 TTS Locales & 25 ASR Languages)

- **Visual:** Briefly show the **Model Selection** screen for Live Chat highlighting the language counts:
  - **ASR:** `Parakeet TDT 0.6B ASR` (**25 languages**), `ML Kit ASR (Advanced)` (**21 locales / 20 languages**), `ML Kit ASR (Basic)` (**15 locales**)
  - **TTS:** `ML Kit TTS` (**20 locales / 17 languages**), `Kokoro 82M` (**9 locales**), `PocketTTS 100M` (**7 locales**)
- **Spoken Script:**
  > "Live Chat is also **multilingual**. For understanding your voice, **Parakeet TDT 0.6B** supports **25 European languages** with automatic language detection, while **ML Kit ASR** covers up to **20 languages** including Chinese, Japanese, Korean, Hindi, and Arabic.
  >
  > For speaking back, **ML Kit TTS** supports **20 locales**, and every streaming reply is split by punctuation and script transitions, then tagged per chunk using on-device **ML Kit Language Identification**. When the language switches, it drains the audio buffer first so voices never overlap—and if your on-device TTS doesn't support a language, it automatically falls back to Android's built-in TTS.
  >
  > Let's ask it to introduce itself in English, German, and French!"
- **Demo Action:** Run **TC-07** (mixed English/German/French reply) and **TC-08** (speak directly to it in German or Spanish using `Parakeet TDT 0.6B`).

---

### [6:10 – 6:50] Open Source & Outro

- **Visual:** Show **History side sheet** (`+ New chat`, saved conversations), then display the GitHub repo link overlay.
- **Spoken Script:**
  > "Your entire conversation history stays locally on your device, and everything is **open source** on GitHub—check the link in the description if you want to try the APK or dig into the architecture report and source code.
  >
  > If you enjoyed this build, hit like and subscribe—and let me know in the comments what feature you want to see next on-device!"

---

## Part 3: Live Demo Test Cases

### TC-01: Offline Readiness, Entry Greeting & Fast Streaming
- **Objective:** Verify Live Chat works completely offline, greets the user, streams quickly, and highlights words.
- **Preconditions:**
  - Device in **Airplane Mode**.
  - Main LLM (`Gemma-4-E2B-it`), ASR, and TTS already downloaded and ready.
- **Steps:**
  1. Launch Google AI Edge Gallery and open **Live Chat**.
  2. Wait for the warm-up overlay to disappear.
  3. Listen for the entry greeting and observe the transcript bubble.
  4. Say: *"Give me one quick fun fact about space."*
- **Expected Result:**
  - Greeting plays once automatically and is highlighted in the transcript.
  - Mic button displays a pulsing halo + 5-bar waveform animation while speaking.
  - Assistant starts speaking the first sentence/clause before the full reply finishes generating.
  - Word highlighting tracks playback smoothly and auto-scrolls if the bubble spans multiple lines.

---

### TC-02: Speakerphone Echo Cancellation (3-Layer AEC)
- **Objective:** Confirm the assistant's loud speaker output does **not** self-trigger ASR or interrupt itself.
- **Preconditions:**
  - No headphones connected; speaker volume at **60–75%**.
  - Mic is unmuted (`isLiveSessionActive = true`).
- **Steps:**
  1. Say: *"Explain in five sentences why the sky looks blue."*
  2. Stay completely silent while the assistant speaks the entire answer out loud.
  3. Observe the live user transcript bubble and whether playback finishes uninterrupted.
- **Expected Result:**
  - Assistant completes all five sentences without self-interrupting.
  - No phantom user message containing echoed AI text is created or submitted.
  - After playback ends (+ `1,100 ms` echo tail), Live Chat returns cleanly to listening with an empty transcript.

---

### TC-03: Voice Barge-In Interruption (Dual-Path)
- **Objective:** Verify speaking naturally while TTS plays immediately interrupts the AI and captures the new request.
- **Preconditions:**
  - Speakerphone active, mic unmuted.
- **Steps:**
  1. Say: *"Tell me a slow, detailed story about a cat exploring a big library."*
  2. Wait ~2–3 seconds after TTS begins speaking loudly.
  3. Speak clearly over the AI: *"Wait, stop—make it just one sentence instead."*
- **Expected Result:**
  - TTS audio stops and flushes immediately (`requestStopAndFlushImmediately()`).
  - The interrupted assistant turn is kept in the transcript marked **Interrupted**.
  - Live Chat transitions back to listening, captures your new request, and answers with a one-sentence summary.
- **Backup Note for Filming:** If a very loud speaker delays transcript decoding, the acoustic energy detector still cuts TTS off so the follow-up sentence is transcribed cleanly.

---

### TC-04: Decoupled Mic Mute vs. Red Stop Button
- **Objective:** Confirm mic mute/unmute does not kill AI speech, while the red Stop button exclusively interrupts playback.
- **Preconditions:**
  - Assistant is actively speaking a multi-sentence reply.
- **Steps:**
  1. While AI is speaking, tap the **Microphone** button to mute.
  2. Verify AI continues speaking.
  3. Tap the **Microphone** button again to unmute.
  4. Tap the **red Stop button**.
- **Expected Result:**
  - Tapping Mic only toggles mute/unmute; TTS continues uninterrupted.
  - Tapping the red Stop button immediately stops AI generation and TTS playback.

---

### TC-05: Multimodal Camera Vision Q&A
- **Objective:** Verify live camera frame capture is sent alongside spoken ASR text to the multimodal LLM.
- **Preconditions:**
  - Vision-capable model selected (`Gemma-4-E2B-it` / `Gemma-4-E4B-it`).
  - Camera permission granted.
- **Steps:**
  1. Tap the **Camera** button in the bottom dock.
  2. Hold a recognizable object (e.g., coffee mug, keyboard, plant) steady in front of the lens.
  3. Say: *"What am I holding in front of the camera, and what color is it?"*
- **Expected Result:**
  - Camera preview stays live and smooth (not frozen).
  - An immutable snapshot is center-cropped and scaled to `512×512`.
  - Assistant accurately identifies the object and its color out loud.

---

### TC-06: Camera Subtitle Toggle & Camera Flip
- **Objective:** Verify the subtitle button appears only when the camera is active and cleanly hides/shows chat bubbles.
- **Preconditions:**
  - At least 1 user + 1 assistant message on screen.
- **Steps:**
  1. Observe the bottom dock with camera **off** → verify no subtitle button is shown and chat bubbles are visible.
  2. Turn **Camera ON** → verify the **Subtitle** icon appears to the left of the **Camera** button.
  3. Tap **Subtitle** to hide bubbles (verify camera view is unobstructed and dock remains anchored at the bottom).
  4. Tap **Subtitle** again to restore bubbles (verify list auto-scrolls to newest item).
  5. Tap **Flip Camera** to switch between rear and front cameras.
  6. Turn **Camera OFF** → verify chat bubbles automatically reappear (`showSubtitles` resets to `true`).
- **Expected Result:**
  - All dock controls fit cleanly on screen in camera mode without clipping.
  - Subtitle fade animation works smoothly in both directions.

---

### TC-07: Multi-Language TTS Switching in One Reply
- **Objective:** Verify Live Chat detects language changes inside a single reply and switches TTS voices without overlapping audio.
- **Preconditions:**
  - `ML Kit TTS` selected with `en-US`, `de-DE`, and `fr-FR` packs installed (or `Kokoro 82M` with Android System TTS available for German fallback).
- **Steps:**
  1. Say: *"How do you say 'Nice to meet you' in German and in French?"*
  2. Listen closely as the assistant speaks the English explanation, the German phrase, and the French phrase.
- **Expected Result:**
  - English explanation plays in English voice.
  - German phrase (e.g., *"Freut mich, dich kennenzulernen."*) plays in a German voice.
  - French phrase (e.g., *"Enchanté."*) plays in a French voice.
  - No two languages play simultaneously (`Drain` barrier flushes buffered PCM before switching engine/language).

---

### TC-08: Multi-Language ASR Understanding (25 European Languages)
- **Objective:** Verify Live Chat understands spoken input in multiple languages automatically without manually switching ASR language.
- **Preconditions:**
  - `Parakeet TDT 0.6B ASR` selected.
- **Steps:**
  1. Speak in **English**: *"What is the capital of Germany?"*
  2. After the reply, speak in **German**: *"Wie spät ist es in Tokio, wenn es in Berlin zwölf Uhr ist?"*
  3. *(Optional)* Speak in **Spanish** or **French**: *"¿Cómo se dice 'good morning' en inglés?"* / *"Bonjour, comment ça va ?"*
- **Expected Result:**
  - `Parakeet TDT 0.6B ASR` accurately transcribes each utterance in its spoken language without changing settings.
  - The assistant responds accurately in the corresponding language using the matching TTS voice.

---

### TC-09: Long Continuous Utterance (Windowed ASR Handling)
- **Objective:** Verify the silence endpoint detector does not prematurely cut off a long spoken message on windowed ASR (`Parakeet`).
- **Preconditions:**
  - `Parakeet TDT 0.6B ASR` selected.
- **Steps:**
  1. Speak continuously for 8–12 seconds with only short natural breaths (e.g., introducing yourself and asking two connected questions).
  2. Stop speaking and wait ~1.5 seconds.
- **Expected Result:**
  - Live Chat keeps listening while vocal energy stays above the adaptive noise floor (up to the `8,000 ms` extension cap between transcript updates).
  - The full utterance is submitted automatically ~`1,250 ms` after you actually finish speaking.

---

### TC-10: History Persistence & New Chat Reset
- **Objective:** Verify conversations persist locally and `+ New chat` cleanly resets the session for the next video take.
- **Preconditions:**
  - Completed at least one exchange with an assistant reply.
- **Steps:**
  1. Tap the **History** button to open `LiveChatHistorySideSheet`.
  2. Expand the current conversation and confirm user/assistant turns appear.
  3. Tap **`+ New chat`**.
- **Expected Result:**
  - Sheet closes and Live Chat starts a fresh empty session ready for the next recording.
  - Previous conversation remains saved locally inside the History sheet.
