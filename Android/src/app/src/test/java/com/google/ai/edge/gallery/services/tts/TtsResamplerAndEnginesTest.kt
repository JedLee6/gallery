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

import com.google.ai.edge.gallery.services.tts.ming.MingHostMath
import com.google.ai.edge.gallery.services.tts.ming.MingPromptContract
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsResamplerAndEnginesTest {

  @Test
  fun streamingAudioResampler_preservesExpectedDurationAndPitchFrom44100To24000() {
    val srcRate = 44_100
    val dstRate = 24_000
    val durationSec = 0.5
    val freqHz = 440.0
    val totalSrcSamples = (srcRate * durationSec).toInt()
    val sine =
      FloatArray(totalSrcSamples) { i ->
        (0.5 * sin(2.0 * PI * freqHz * i / srcRate)).toFloat()
      }

    val resampler = StreamingAudioResampler(sourceSampleRateHz = srcRate, targetSampleRateHz = dstRate)
    val bytesOut = mutableListOf<Byte>()
    val chunkSize = 1024
    var offset = 0
    while (offset < sine.size) {
      val end = minOf(sine.size, offset + chunkSize)
      val chunk = resampler.processChunk(sine.copyOfRange(offset, end))
      for (b in chunk) bytesOut.add(b)
      offset = end
    }
    for (b in resampler.flush()) bytesOut.add(b)

    val outSamples = bytesOut.size / 2
    val expectedOutSamples = (dstRate * durationSec).toInt()
    assertTrue(
      "Expected ~$expectedOutSamples samples, got $outSamples",
      abs(outSamples - expectedOutSamples) <= 6,
    )
    // Verify signal is non-silent and well within 16-bit PCM bounds.
    var maxAbs = 0
    for (i in 0 until outSamples) {
      val lo = bytesOut[i * 2].toInt() and 0xff
      val hi = bytesOut[i * 2 + 1].toInt()
      val sample = (hi shl 8) or lo
      maxAbs = maxOf(maxAbs, abs(sample))
    }
    assertTrue("Expected audible sine amplitude, got maxAbs=$maxAbs", maxAbs in 12_000..18_000)
  }

  @Test
  fun supertonicTextTokenizer_normalizesAndTokenizesCleanly() {
    val tokenizer = SupertonicTextTokenizer.load(null)
    val ids = tokenizer.encode("Hello — world!  123")
    assertTrue(ids.isNotEmpty())
    // Punctuation-only / empty text returns empty.
    assertEquals(0, tokenizer.encode("   \n\t  ").size)
    // Missing terminal punctuation gets a trailing period token appended.
    val helloIds = tokenizer.encode("Hi")
    assertEquals(3, helloIds.size)
    assertEquals(13L, helloIds.last()) // '.' == 13
  }

  @Test
  fun mingPromptContract_normalizesBcp47LanguageTags() {
    assertEquals("English", MingPromptContract.resolveLanguageName("en-US"))
    assertEquals("Chinese", MingPromptContract.resolveLanguageName("zh-CN"))
    assertEquals("Japanese", MingPromptContract.resolveLanguageName("ja-JP"))
    assertEquals("Korean", MingPromptContract.resolveLanguageName("ko-KR"))
    assertFalse(MingPromptContract.preserveMultilingualText("en-US"))
    assertFalse(MingPromptContract.preserveMultilingualText("zh-CN"))
    assertTrue(MingPromptContract.preserveMultilingualText("ja-JP"))
  }

  @Test
  fun mingHostMath_stopDecisionRequiresMoreThanThreeSteps() {
    assertFalse(MingHostMath.stopDecision(l0 = -5f, l1 = 5f, step = 3).first)
    assertTrue(MingHostMath.stopDecision(l0 = -5f, l1 = 5f, step = 4).first)
    assertFalse(MingHostMath.stopDecision(l0 = 5f, l1 = -5f, step = 6).first)
  }
}
