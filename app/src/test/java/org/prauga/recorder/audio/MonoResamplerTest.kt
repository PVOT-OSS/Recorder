/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.audio

import assertk.assertThat
import assertk.assertions.isBetween
import assertk.assertions.isEqualTo
import org.junit.Test

class MonoResamplerTest {
    private fun resample(
        input: ShortArray,
        format: PcmFormat,
        outRate: Int,
        chunk: Int,
    ): List<Short> {
        val resampler = PcmDecoder.MonoResampler(outRate)
        val out = mutableListOf<Short>()
        for (start in input.indices step chunk) {
            val part = input.copyOfRange(start, minOf(start + chunk, input.size))
            resampler.process(part, part.size, format) { data, count -> out += data.take(count) }
        }
        return out
    }

    @Test
    fun `stereo is averaged to mono`() {
        val stereo = ShortArray(200) { if (it % 2 == 0) 100 else 300 }

        val mono = resample(stereo, PcmFormat(16000, 2), 16000, chunk = 200)

        assertThat(mono.distinct()).isEqualTo(listOf<Short>(200))
    }

    @Test
    fun `the length follows the rate however the audio is chunked`() {
        val input = ShortArray(48000) { 1000 }

        for (chunk in listOf(480, 1000, 48000)) {
            val out = resample(input, PcmFormat(48000, 1), 16000, chunk)
            assertThat(out.size).isBetween(15999, 16001)
        }
    }

    @Test
    fun `peaks fit the waveform's single byte`() {
        assertThat(WaveformSink.toByteLevel(0)).isEqualTo(0)
        assertThat(WaveformSink.toByteLevel(32768)).isEqualTo(255)
    }
}
