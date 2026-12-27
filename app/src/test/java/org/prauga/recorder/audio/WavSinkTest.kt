/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.audio

import assertk.assertThat
import assertk.assertions.isEqualTo
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WavSinkTest {
    @get:Rule val folder = TemporaryFolder()

    private fun File.header() = ByteBuffer.wrap(readBytes()).order(ByteOrder.LITTLE_ENDIAN)

    @Test
    fun `the header describes the samples written`() {
        val file = folder.newFile("a.wav")
        val sink = WavSink(file)

        sink.onStart(PcmFormat(48000, 2))
        sink.onPcm(shortArrayOf(1, 2, 3, 4), 4)
        sink.onStop()

        val header = file.header()
        assertThat(file.length()).isEqualTo(WavSink.HEADER_SIZE + 8L)
        assertThat(header.getInt(4)).isEqualTo(36 + 8)
        assertThat(header.getInt(16)).isEqualTo(16)
        assertThat(header.getShort(20)).isEqualTo(1)
        assertThat(header.getShort(WavSink.CHANNELS_OFFSET)).isEqualTo(2)
        assertThat(header.getInt(WavSink.SAMPLE_RATE_OFFSET)).isEqualTo(48000)
        assertThat(header.getInt(28)).isEqualTo(48000 * 4)
        assertThat(header.getShort(32)).isEqualTo(4)
        assertThat(header.getShort(34)).isEqualTo(16)
        assertThat(header.getInt(40)).isEqualTo(8)
    }

    @Test
    fun `writing the sizes repairs a stale header`() {
        val file = folder.newFile("b.wav")
        file.writeBytes(WavSink.header(PcmFormat(16000, 1), 0) + ByteArray(100))

        RandomAccessFile(file, "rw").use { WavSink.writeSizes(it, 100) }

        assertThat(file.header().getInt(4)).isEqualTo(136)
        assertThat(file.header().getInt(40)).isEqualTo(100)
    }
}
