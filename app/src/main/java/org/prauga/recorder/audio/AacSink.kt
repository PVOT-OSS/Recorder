/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import org.prauga.recorder.common.US_PER_SECOND

/**
 * Encodes PCM to AAC-LC into an MPEG-4 file. Every frame is also appended to an ADTS journal
 * ([journalFor]) that is deleted after a clean stop; [RecordingRepair] re-muxes it otherwise.
 */
class AacSink(private val file: File, private val bitrate: Int) : PcmSink {
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var journal: FileOutputStream? = null
    private var track = -1
    private var format = PcmFormat(0, 0)
    private var samplesQueued = 0L
    private val info = MediaCodec.BufferInfo()

    override fun onStart(format: PcmFormat) {
        this.format = format
        val mediaFormat =
            MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    format.sampleRate,
                    format.channels,
                )
                .apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(
                        MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC,
                    )
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_BYTES)
                }
        codec =
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
        muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        journal = FileOutputStream(journalFor(file))
    }

    override fun onPcm(buffer: ShortArray, count: Int) {
        val codec = codec ?: return
        var offset = 0
        while (offset < count) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index < 0) {
                drain(false)
                continue
            }
            val n = codec.queuePcm(index, buffer, offset, count, ptsUs())
            samplesQueued += n / format.channels
            offset += n
            drain(false)
        }
    }

    override fun onStop() {
        val codec = codec ?: return
        val index = codec.dequeueInputBuffer(STOP_TIMEOUT_US)
        if (index >= 0) {
            codec.queueEndOfStream(index, ptsUs())
        }
        drain(true)
        codec.stop()
        codec.release()
        this.codec = null
        journal?.close()
        journal = null
        muxer?.let {
            if (track >= 0) {
                it.stop()
            }
            it.release()
        }
        muxer = null
        if (track >= 0) {
            journalFor(file).delete()
        }
    }

    private fun ptsUs() = samplesQueued * US_PER_SECOND / format.sampleRate

    private fun drain(endOfStream: Boolean) {
        val codec = codec ?: return
        val timeoutUs = if (endOfStream) TIMEOUT_US else 0
        var idle = 0
        var draining = true
        while (draining) {
            val index = codec.dequeueOutputBuffer(info, timeoutUs)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> startMuxer(codec.outputFormat)
                index >= 0 -> {
                    writeFrame(codec.outputBufferAt(index))
                    codec.releaseOutputBuffer(index, false)
                    draining = !info.has(MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
                else -> draining = endOfStream && ++idle <= MAX_IDLE_DRAINS
            }
        }
    }

    private fun startMuxer(outputFormat: MediaFormat) {
        muxer?.let {
            track = it.addTrack(outputFormat)
            it.start()
        }
    }

    private fun writeFrame(output: ByteBuffer) {
        if (info.has(MediaCodec.BUFFER_FLAG_CODEC_CONFIG) || info.size <= 0 || track < 0) return
        muxer?.writeSampleData(track, output, info)
        val frame = ByteArray(info.size)
        output.position(info.offset)
        output.get(frame)
        journal?.write(Adts.header(frame.size, format.sampleRate, format.channels))
        journal?.write(frame)
    }

    companion object {
        private const val TIMEOUT_US = 10_000L
        private const val STOP_TIMEOUT_US = 100_000L
        private const val MAX_INPUT_BYTES = 16 * 1024
        private const val MAX_IDLE_DRAINS = 100

        fun journalFor(file: File) = File(file.parentFile, file.name + ".adts")
    }
}
