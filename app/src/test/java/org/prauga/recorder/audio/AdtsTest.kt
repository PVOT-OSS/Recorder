/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.audio

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import org.junit.Test

class AdtsTest {
    private val first = byteArrayOf(1, 2, 3)
    private val second = ByteArray(700) { it.toByte() }

    private fun journal(vararg frames: ByteArray, sampleRate: Int = 32000, channels: Int = 1) =
        frames.fold(ByteArray(0)) { all, frame ->
            all + Adts.header(frame.size, sampleRate, channels) + frame
        }

    @Test
    fun `frames read back what was written`() {
        val frames = Adts.frames(journal(first, second).inputStream()).toList()

        assertThat(frames).hasSize(2)
        assertThat(frames[0].data).isEqualTo(first)
        assertThat(frames[1].data).isEqualTo(second)
        assertThat(frames.map { it.sampleRate }).containsExactly(32000, 32000)
    }

    @Test
    fun `stereo and sample rate survive the header`() {
        val frame =
            Adts.frames(journal(first, sampleRate = 48000, channels = 2).inputStream()).single()

        assertThat(frame.channels).isEqualTo(2)
        assertThat(frame.sampleRate).isEqualTo(48000)
    }

    @Test
    fun `a frame cut off by a crash is dropped`() {
        val journal = journal(first, second)

        val frames = Adts.frames(journal.copyOf(journal.size - 1).inputStream()).toList()

        assertThat(frames.map { it.data.size }).containsExactly(first.size)
    }

    @Test
    fun `garbage and empty input give no frames`() {
        assertThat(Adts.frames(ByteArray(64).inputStream()).toList()).isEmpty()
        assertThat(Adts.frames(ByteArray(0).inputStream()).toList()).isEmpty()
    }
}
