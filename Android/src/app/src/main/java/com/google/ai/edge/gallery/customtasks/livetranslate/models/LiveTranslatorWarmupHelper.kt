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

package com.google.ai.edge.gallery.customtasks.livetranslate.models

import com.google.ai.edge.gallery.data.Model
import com.google.ai.edge.gallery.proto.Language
import com.google.ai.edge.gallery.runtime.runtimeHelper
import com.google.ai.edge.gallery.runtime.voxnexus.VoxNexusTranslationContext
import com.google.ai.edge.gallery.runtime.voxnexus.isVoxNexusMtModel
import com.google.ai.edge.litertlm.Contents
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope

/**
 * Coordinates silent translator warm-up alongside ASR initialization and post-turn idle conversation
 * resets across Live Translate and Audio Live Caption.
 *
 * Must be invoked from the feature's single sequential inference worker coroutine so conversation
 * creation/reset never races with active inference calls.
 */
internal class LiveTranslatorWarmupHelper {
  private val lock = Any()
  private var warmedInstanceRef: WeakReference<Any>? = null
  private var cleanConversationInstanceRef: WeakReference<Any>? = null
  private var cleanSystemInstruction: String = ""
  @Volatile private var activeWarmupModel: Model? = null
  private val warmupPreempted = AtomicBoolean(false)

  /**
   * Invalidates the clean-conversation readiness flag (for example when pausing, stopping, or
   * changing models) so a shared [Model.instance] reused by another task starts cleanly next time.
   */
  fun invalidateConversation() {
    synchronized(lock) {
      cleanConversationInstanceRef = null
      cleanSystemInstruction = ""
    }
  }

  /**
   * Signals any currently running silent 1-token warm-up inference to abort immediately when real
   * user speech/text arrives so user-visible translation takes priority without waiting.
   */
  fun preemptActiveWarmupIfRunning() {
    warmupPreempted.set(true)
    activeWarmupModel?.let { model ->
      runCatching { model.runtimeHelper.stopResponse(model) }
    }
  }

  /**
   * Ensures [model] holds a fresh conversation bound to [systemInstruction] before executing a
   * real translation turn. Skips redundant native `Conversation` recreation on LiteRT-LM when an
   * idle/warm-up reset has already prepared one cleanly.
   */
  fun ensurePreparedBeforeTurn(
    model: Model,
    systemInstruction: String,
    forceReset: Boolean = false,
  ) {
    val instance = model.instance
    val canSkipReset =
      synchronized(lock) {
        val cleanOk =
          !forceReset &&
            instance != null &&
            cleanConversationInstanceRef?.get() === instance &&
            cleanSystemInstruction == systemInstruction &&
            !isVoxNexusMtModel(model) &&
            !model.isAiCore
        cleanConversationInstanceRef = null
        cleanSystemInstruction = ""
        cleanOk
      }
    if (!canSkipReset) {
      model.runtimeHelper.resetConversation(
        model = model,
        supportImage = false,
        supportAudio = false,
        systemInstruction = Contents.of(systemInstruction),
      )
    }
  }

  /**
   * Primes the loaded runtime graph once per [Model.instance] (compiling shaders / pinning buffers
   * while ASR starts up) and leaves a clean `Conversation` initialized with [systemInstruction].
   */
  suspend fun runWarmupIfNeeded(
    model: Model,
    systemInstruction: String,
    sampleTargetLanguage: Language,
    isStillValid: () -> Boolean,
    coroutineScope: CoroutineScope,
  ) {
    val instance = model.instance ?: return
    if (!isStillValid()) return

    val alreadyClean =
      synchronized(lock) {
        warmedInstanceRef?.get() === instance &&
          cleanConversationInstanceRef?.get() === instance &&
          cleanSystemInstruction == systemInstruction
      }
    if (alreadyClean) return

    val needsGraphPrime =
      synchronized(lock) {
        !model.isAiCore && warmedInstanceRef?.get() !== instance
      }

    if (needsGraphPrime) {
      warmupPreempted.set(false)
      model.runtimeHelper.resetConversation(
        model = model,
        supportImage = false,
        supportAudio = false,
        systemInstruction = Contents.of(systemInstruction),
      )
      if (!isStillValid() || warmupPreempted.get()) return

      val done = CompletableDeferred<Unit>()
      activeWarmupModel = model
      try {
        model.runtimeHelper.runInference(
          model = model,
          input = "hi",
          extraContext =
            mapOf("max_output_tokens" to "1") +
              VoxNexusTranslationContext.create(
                sourceText = "hi",
                targetLanguage = sampleTargetLanguage,
              ),
          resultListener = { _, isDone, _ ->
            if (isDone && !done.isCompleted) done.complete(Unit)
          },
          cleanUpListener = {
            if (!done.isCompleted) done.complete(Unit)
          },
          onError = {
            if (!done.isCompleted) done.complete(Unit)
          },
          coroutineScope = coroutineScope,
        )
        done.await()
        if (!warmupPreempted.get() && model.instance === instance) {
          synchronized(lock) {
            warmedInstanceRef = WeakReference(instance)
          }
        }
      } catch (e: CancellationException) {
        runCatching { model.runtimeHelper.stopResponse(model) }
        throw e
      } finally {
        activeWarmupModel = null
      }
    }

    if (!isStillValid() || warmupPreempted.get() || model.instance !== instance) return
    model.runtimeHelper.resetConversation(
      model = model,
      supportImage = false,
      supportAudio = false,
      systemInstruction = Contents.of(systemInstruction),
    )
    synchronized(lock) {
      if (model.instance === instance) {
        if (model.isAiCore) {
          warmedInstanceRef = WeakReference(instance)
        }
        cleanConversationInstanceRef = WeakReference(instance)
        cleanSystemInstruction = systemInstruction
      }
    }
  }

  /**
   * Re-initializes a fresh `Conversation` immediately after delivering a turn only when the queue
   * has no waiting real work (`isQueueIdle() == true`), hiding native setup cost during speech idle.
   */
  fun prepareNextAfterTurnIfIdle(
    model: Model,
    systemInstruction: String,
    isQueueIdle: () -> Boolean,
  ) {
    val instance = model.instance ?: return
    if (!isQueueIdle() || isVoxNexusMtModel(model) || model.isAiCore) return
    runCatching {
      model.runtimeHelper.resetConversation(
        model = model,
        supportImage = false,
        supportAudio = false,
        systemInstruction = Contents.of(systemInstruction),
      )
      synchronized(lock) {
        if (model.instance === instance) {
          warmedInstanceRef = WeakReference(instance)
          cleanConversationInstanceRef = WeakReference(instance)
          cleanSystemInstruction = systemInstruction
        }
      }
    }
  }
}
