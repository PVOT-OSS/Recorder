/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.audio

import android.media.MediaCodec
import android.media.MediaFormat
import java.io.InputStream
import java.nio.ByteBuffer

/** ADTS framing for the AAC journal that lets a killed recording be re-muxed. */
@Suppress("MagicNumber") // Bit positions and rates from ISO/IEC 13818-7 and 14496-3
object Adts {
    private val SAMPLE_RATES =
        intArrayOf(
            96000,
            88200,
            64000,
            48000,
            44100,
            32000,
            24000,
            22050,
            16000,
            12000,
            11025,
            8000,
        )

    private const val PROFILE_LC = 2
    private const val HEADER_SIZE = 7
    private const val CRC_SIZE = 2

    fun frequencyIndex(sampleRate: Int) =
        SAMPLE_RATES.indexOf(sampleRate).also {
            require(it >= 0) { "Unsupported AAC sample rate $sampleRate" }
        }

    fun header(frameLength: Int, sampleRate: Int, channels: Int): ByteArray {
        val length = frameLength + HEADER_SIZE
        val freq = frequencyIndex(sampleRate)
        return byteArrayOf(
            0xFF.toByte(),
            0xF1.toByte(),
            (((PROFILE_LC - 1) shl 6) or (freq shl 2) or (channels shr 2)).toByte(),
            (((channels and 3) shl 6) or (length shr 11)).toByte(),
            ((length and 0x7FF) shr 3).toByte(),
            (((length and 7) shl 5) or 0x1F).toByte(),
            0xFC.toByte(),
        )
    }

    /** AudioSpecificConfig for MediaMuxer's csd-0. */
    fun csd(sampleRate: Int, channels: Int): ByteBuffer {
        val freq = frequencyIndex(sampleRate)
        return ByteBuffer.wrap(
            byteArrayOf(
                ((PROFILE_LC shl 3) or (freq shr 1)).toByte(),
                (((freq and 1) shl 7) or (channels shl 3)).toByte(),
            )
        )
    }

    fun mediaFormat(sampleRate: Int, channels: Int): MediaFormat =
        MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setByteBuffer("csd-0", csd(sampleRate, channels))
        }

    class Frame(val data: ByteArray, val sampleRate: Int, val channels: Int)

    /** Reads ADTS frames until EOF or the first truncated frame. */
    fun frames(input: InputStream): Sequence<Frame> = sequence {
        var frame = nextFrame(input)
        while (frame != null) {
            yield(frame)
            frame = nextFrame(input)
        }
    }

    private fun nextFrame(input: InputStream): Frame? {
        val header = ByteArray(HEADER_SIZE)
        val complete = input.readFully(header) == HEADER_SIZE
        val synced = header[0] == 0xFF.toByte() && (header[1].toInt() and 0xF0) == 0xF0
        if (!complete || !synced) return null
        val freq = (header[2].toInt() shr 2) and 0xF
        val channels = ((header[2].toInt() and 1) shl 2) or ((header[3].toInt() shr 6) and 3)
        val length =
            ((header[3].toInt() and 3) shl 11) or
                ((header[4].toInt() and 0xFF) shl 3) or
                ((header[5].toInt() and 0xFF) shr 5)
        val crcSize = if (header[1].toInt() and 1 == 1) 0 else CRC_SIZE
        val data = ByteArray((length - HEADER_SIZE - crcSize).coerceAtLeast(0))
        val read = input.readFully(ByteArray(crcSize)) + input.readFully(data)
        return if (data.isEmpty() || read < crcSize + data.size) null
        else Frame(data, SAMPLE_RATES.getOrElse(freq) { 44100 }, channels)
    }

    private fun InputStream.readFully(buffer: ByteArray): Int {
        var read = 0
        while (read < buffer.size) {
            val n = read(buffer, read, buffer.size - read)
            if (n < 0) {
                break
            }
            read += n
        }
        return read
    }

    const val SAMPLES_PER_FRAME = 1024

    fun bufferInfo(size: Int, ptsUs: Long) =
        MediaCodec.BufferInfo().apply { set(0, size, ptsUs, MediaCodec.BUFFER_FLAG_KEY_FRAME) }
}
