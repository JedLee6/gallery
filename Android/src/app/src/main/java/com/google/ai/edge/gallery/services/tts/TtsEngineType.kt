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

package com.google.ai.edge.gallery.services.tts

/** Text-to-speech backends that [TtsServiceProvider] can provide. */
enum class TtsEngineType {
  /** The Android platform `TextToSpeech` engine. Always present; produces direct playback. */
  ANDROID_NATIVE,

  /** ML Kit GenAI Text-to-Speech, served through Play Services. Produces direct playback. */
  ML_KIT,

  /**
   * Downloadable allowlist models (such as Kokoro 82M, PocketTTS 100M, and Phonon 31M) run
   * on-device by MediaPipe `TextToSpeech`. Produces an audio stream.
   */
  MEDIAPIPE,

  /** Downloadable Ming-3.0-tts-0.5B multi-graph LiteRT CompiledModel TTS engine. */
  MING_LITERT,

  /** Downloadable Supertonic TTS ONNX multi-stage ONNX Runtime engine. */
  SUPERTONIC_ONNX,

  /** Downloadable Audio8-TTS Realistic 0.6B multi-graph LiteRT CompiledModel engine. */
  AUDIO8_LITERT,

  /** Downloadable Magpie TTS Multilingual 357M multi-session ONNX Runtime engine. */
  MAGPIE_ONNX,

  /** Downloadable Chatterbox Multilingual ONNX multi-session ONNX Runtime engine. */
  CHATTERBOX_ONNX,

  /** Downloadable Sopro v2 Turbo streaming LiteRT CompiledModel engine. */
  SOPRO_LITERT,
}
