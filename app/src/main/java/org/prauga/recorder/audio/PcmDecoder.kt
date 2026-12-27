/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Decodes the first audio track of [uri] to interleaved 16-bit PCM. */
object PcmDecoder {
    private const val TIMEOUT_US = 10_000L
    private val SAMPLE_RANGE = Short.MIN_VALUE.toInt()..Short.MAX_VALUE.toInt()

    fun interface Consumer {
        fun onPcm(buffer: ShortArray, count: Int, format: PcmFormat)
    }

    suspend fun decode(context: Context, uri: Uri, consumer: Consumer) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val inputFormat = extractor.selectAudioTrack() ?: return
            val mimeType = inputFormat.getString(MediaFormat.KEY_MIME) ?: return
            val codec = MediaCodec.createDecoderByType(mimeType)
            codec.configure(inputFormat, null, null, 0)
            codec.start()
            try {
                Decoding(extractor, codec, inputFormat.toPcmFormat(), consumer).run()
            } finally {
                codec.stop()
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    private fun MediaFormat.toPcmFormat() =
        PcmFormat(
            getInteger(MediaFormat.KEY_SAMPLE_RATE),
            getInteger(MediaFormat.KEY_CHANNEL_COUNT),
        )

    private class Decoding(
        private val extractor: MediaExtractor,
        private val codec: MediaCodec,
        private var format: PcmFormat,
        private val consumer: Consumer,
    ) {
        private val info = MediaCodec.BufferInfo()
        private var shorts = ShortArray(0)
        private var inputDone = false
        private var outputDone = false

        suspend fun run() {
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) feed()
                drain()
            }
        }

        private fun feed() {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index < 0) return
            val size = extractor.readSampleData(codec.inputBufferAt(index), 0)
            if (size < 0) {
                codec.queueEndOfStream(index)
                inputDone = true
            } else {
                codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                extractor.advance()
            }
        }

        private fun drain() {
            val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                format = codec.outputFormat.toPcmFormat()
            } else if (index >= 0) {
                deliver(codec.outputBufferAt(index))
                codec.releaseOutputBuffer(index, false)
                outputDone = info.has(MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        }

        private fun deliver(buffer: ByteBuffer) {
            val count = info.size / BYTES_PER_SAMPLE
            if (count <= 0) return
            if (shorts.size < count) shorts = ShortArray(count)
            buffer.position(info.offset)
            buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts, 0, count)
            consumer.onPcm(shorts, count, format)
        }
    }

    /** Decodes [uri] to mono PCM at [sampleRate] (linear resampling), delivered in chunks. */
    suspend fun decodeMono(
        context: Context,
        uri: Uri,
        sampleRate: Int,
        consumer: (ShortArray, Int) -> Unit,
    ) {
        val resampler = MonoResampler(sampleRate)
        decode(context, uri) { buffer, count, format ->
            resampler.process(buffer, count, format, consumer)
        }
    }

    /** Linear-interpolating downmix + resample; keeps the last frame across chunks. */
    class MonoResampler(private val outRate: Int) {
        private var position = 0.0
        private var previous = 0f
        private var out = ShortArray(0)

        fun process(
            buffer: ShortArray,
            count: Int,
            format: PcmFormat,
            consumer: (ShortArray, Int) -> Unit,
        ) {
            val channels = format.channels
            val frames = count / channels
            if (frames == 0) return
            val step = format.sampleRate.toDouble() / outRate
            val maxOut = (frames / step).toInt() + 2
            if (out.size < maxOut) out = ShortArray(maxOut)

            fun frame(i: Int): Float {
                if (i < 0) return previous
                var sum = 0f
                for (c in 0 until channels) sum += buffer[i * channels + c]
                return sum / channels
            }

            var n = 0
            while (position < frames - 1) {
                val i = floor(position).toInt()
                val frac = (position - i).toFloat()
                val a = frame(i)
                val b = frame(i + 1)
                out[n++] = (a + (b - a) * frac).toInt().coerceIn(SAMPLE_RANGE).toShort()
                position += step
            }
            position -= frames
            previous = frame(frames - 1)
            consumer(out, n)
        }
    }
}
