/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

const val BYTES_PER_SAMPLE = 2

fun MediaCodec.inputBufferAt(index: Int): ByteBuffer =
    checkNotNull(getInputBuffer(index)) { "No input buffer $index" }

fun MediaCodec.outputBufferAt(index: Int): ByteBuffer =
    checkNotNull(getOutputBuffer(index)) { "No output buffer $index" }

fun MediaCodec.queueEndOfStream(index: Int, ptsUs: Long = 0) =
    queueInputBuffer(index, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)

/** Queues as much of [data] from [offset] as fits in input buffer [index]; returns the count. */
fun MediaCodec.queuePcm(
    index: Int,
    data: ShortArray,
    offset: Int,
    limit: Int,
    ptsUs: Long,
): Int {
    val buffer = inputBufferAt(index)
    buffer.clear()
    val count = minOf(limit - offset, buffer.remaining() / BYTES_PER_SAMPLE)
    buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(data, offset, count)
    queueInputBuffer(index, 0, count * BYTES_PER_SAMPLE, ptsUs, 0)
    return count
}

/** Selects the first audio track and returns its format, or null if there is none. */
fun MediaExtractor.selectAudioTrack(): MediaFormat? {
    val track =
        (0 until trackCount).firstOrNull {
            getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: return null
    selectTrack(track)
    return getTrackFormat(track)
}

fun MediaCodec.BufferInfo.has(flag: Int) = flags and flag != 0
