/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Writes a WAV file whose header is refreshed every second, so a killed recording stays valid. */
class WavSink(private val file: File) : PcmSink {
    private var out: RandomAccessFile? = null
    private var bytes = ByteArray(0)
    private var format = PcmFormat(0, 0)
    private var dataBytes = 0L
    private var lastHeaderAt = 0L

    override fun onStart(format: PcmFormat) {
        this.format = format
        out =
            RandomAccessFile(file, "rw").apply {
                setLength(0)
                write(header(format, 0))
            }
    }

    override fun onPcm(buffer: ShortArray, count: Int) {
        val out = out ?: return
        if (bytes.size < count * BYTES_PER_SAMPLE) {
            bytes = ByteArray(count * BYTES_PER_SAMPLE)
        }
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(buffer, 0, count)
        out.write(bytes, 0, count * BYTES_PER_SAMPLE)
        dataBytes += count * BYTES_PER_SAMPLE
        val byteRate = format.sampleRate * format.channels * BYTES_PER_SAMPLE.toLong()
        if (dataBytes - lastHeaderAt >= byteRate) {
            lastHeaderAt = dataBytes
            writeSizes(out, dataBytes)
            out.fd.sync()
        }
    }

    override fun onStop() {
        out?.let {
            writeSizes(it, dataBytes)
            it.close()
        }
        out = null
    }

    companion object {
        const val HEADER_SIZE = 44
        const val CHANNELS_OFFSET = 22
        const val SAMPLE_RATE_OFFSET = 24
        private const val RIFF_SIZE_OFFSET = 4L
        private const val DATA_SIZE_OFFSET = 40L
        private const val RIFF_PREFIX_SIZE = 8
        private const val FMT_CHUNK_SIZE = 16
        private const val FORMAT_PCM: Short = 1

        fun header(format: PcmFormat, dataBytes: Long): ByteArray =
            ByteBuffer.allocate(HEADER_SIZE)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    put("RIFF".toByteArray())
                    putInt((dataBytes + HEADER_SIZE - RIFF_PREFIX_SIZE).toInt())
                    put("WAVE".toByteArray())
                    put("fmt ".toByteArray())
                    putInt(FMT_CHUNK_SIZE)
                    putShort(FORMAT_PCM)
                    putShort(format.channels.toShort())
                    putInt(format.sampleRate)
                    putInt(format.sampleRate * format.channels * BYTES_PER_SAMPLE)
                    putShort((format.channels * BYTES_PER_SAMPLE).toShort())
                    putShort(Short.SIZE_BITS.toShort())
                    put("data".toByteArray())
                    putInt(dataBytes.toInt())
                }
                .array()

        fun writeSizes(out: RandomAccessFile, dataBytes: Long) {
            val pos = out.filePointer
            val b = ByteBuffer.allocate(Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            out.seek(RIFF_SIZE_OFFSET)
            out.write(b.putInt(0, (dataBytes + HEADER_SIZE - RIFF_PREFIX_SIZE).toInt()).array())
            out.seek(DATA_SIZE_OFFSET)
            out.write(b.putInt(0, dataBytes.toInt()).array())
            out.seek(pos)
        }
    }
}
