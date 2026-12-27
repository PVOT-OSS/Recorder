/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.clip

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Surface
import androidx.core.graphics.ColorUtils
import com.prauga.pvot.designsystem.views.R as PvotR
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.prauga.recorder.audio.PcmDecoder
import org.prauga.recorder.audio.WaveformSink
import org.prauga.recorder.audio.has
import org.prauga.recorder.audio.outputBufferAt
import org.prauga.recorder.audio.queueEndOfStream
import org.prauga.recorder.audio.queuePcm
import org.prauga.recorder.common.MS_PER_SECOND
import org.prauga.recorder.common.US_PER_SECOND
import org.prauga.recorder.data.Segment
import org.prauga.recorder.models.Recording

/** Renders a range of a recording as an MP4: waveform, progress and captions over the audio. */
object ClipExporter {
    @Suppress("MagicNumber") // Pixel sizes of the clip shapes
    enum class Shape(val width: Int, val height: Int) {
        PORTRAIT(720, 1280),
        LANDSCAPE(1280, 720),
        SQUARE(1080, 1080),
    }

    const val MAX_LENGTH_MS = 60_000L
    private const val FPS = 15
    private const val VIDEO_BITRATE = 2_000_000
    private const val AUDIO_BITRATE = 96_000
    private const val AUDIO_RATE = 44100
    private const val TIMEOUT_US = 10_000L
    private const val MAX_IN_FLIGHT = 1
    private const val MAX_WAITS = 50
    private const val AUDIO_SHARE = 0.2f

    private class Sample(val data: ByteArray, val ptsUs: Long, val flags: Int)

    suspend fun export(
        context: Context,
        recording: Recording,
        waveform: ByteArray,
        startMs: Long,
        endMs: Long,
        segments: List<Segment>,
        speakerName: (Int) -> String?,
        shape: Shape,
        dark: Boolean,
        onProgress: (Float) -> Unit,
    ): File =
        withContext(Dispatchers.Default) {
            val end = minOf(endMs, startMs + MAX_LENGTH_MS)
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val out = File(dir, "${recording.title.substringBeforeLast('.').replace('/', '_')}.mp4")

            val (audioFormat, audio) = encodeAudio(context, recording, startMs, end)
            onProgress(AUDIO_SHARE)

            val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val frames = ((end - startMs) * FPS / MS_PER_SECOND).toInt().coerceAtLeast(1)
                val renderer =
                    Renderer(
                        shape,
                        Colors.of(context, dark),
                        recording,
                        waveform,
                        startMs,
                        end,
                        segments,
                        speakerName,
                    )
                encodeVideo(shape, frames, renderer, muxer, audioFormat, audio) {
                    onProgress(AUDIO_SHARE + (1 - AUDIO_SHARE) * it)
                }
            } finally {
                muxer.release()
            }
            out
        }

    /** Decodes the range, resamples to 44.1 kHz mono and encodes AAC into memory. */
    private suspend fun encodeAudio(
        context: Context,
        recording: Recording,
        startMs: Long,
        endMs: Long,
    ): Pair<MediaFormat, List<Sample>> {
        val pcm = decodeRange(context, recording, startMs, endMs)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AUDIO_RATE, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                setInteger(
                    MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC,
                )
            },
            null,
            null,
            MediaCodec.CONFIGURE_FLAG_ENCODE,
        )
        codec.start()
        try {
            return AudioEncoding(codec, pcm).run()
        } finally {
            codec.stop()
            codec.release()
        }
    }

    private suspend fun decodeRange(
        context: Context,
        recording: Recording,
        startMs: Long,
        endMs: Long,
    ): ShortArray {
        val pcm = ShortArrayBuilder()
        val resampler = PcmDecoder.MonoResampler(AUDIO_RATE)
        val from = startMs * AUDIO_RATE / MS_PER_SECOND
        val until = endMs * AUDIO_RATE / MS_PER_SECOND
        var seen = 0L
        PcmDecoder.decode(context, recording.uri) { buffer, count, format ->
            if (seen >= until) return@decode
            resampler.process(buffer, count, format) { out, n ->
                for (i in 0 until n) {
                    if (seen in from until until) pcm.add(out[i])
                    seen++
                }
            }
        }
        return pcm.build()
    }

    private class AudioEncoding(private val codec: MediaCodec, private val pcm: ShortArray) {
        private val samples = mutableListOf<Sample>()
        private val info = MediaCodec.BufferInfo()
        private var format: MediaFormat? = null
        private var offset = 0
        private var inputDone = false
        private var outputDone = false

        suspend fun run(): Pair<MediaFormat, List<Sample>> {
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) feed()
                drain()
            }
            return checkNotNull(format) { "The encoder never reported its format" } to samples
        }

        private fun feed() {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index < 0) return
            val ptsUs = offset * US_PER_SECOND / AUDIO_RATE
            if (offset >= pcm.size) {
                codec.queueEndOfStream(index, ptsUs)
                inputDone = true
            } else {
                offset += codec.queuePcm(index, pcm, offset, pcm.size, ptsUs)
            }
        }

        private fun drain() {
            val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                format = codec.outputFormat
            } else if (index >= 0) {
                if (!info.has(MediaCodec.BUFFER_FLAG_CODEC_CONFIG) && info.size > 0) {
                    val bytes = ByteArray(info.size)
                    codec.outputBufferAt(index).apply { position(info.offset) }.get(bytes)
                    samples.add(Sample(bytes, info.presentationTimeUs, info.flags))
                }
                codec.releaseOutputBuffer(index, false)
                outputDone = info.has(MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        }
    }

    private suspend fun encodeVideo(
        shape: Shape,
        frames: Int,
        renderer: Renderer,
        muxer: MediaMuxer,
        audioFormat: MediaFormat,
        audio: List<Sample>,
        onProgress: (Float) -> Unit,
    ) {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, shape.width, shape.height)
                .apply {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
                    setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                },
            null,
            null,
            MediaCodec.CONFIGURE_FLAG_ENCODE,
        )
        val surface: Surface = codec.createInputSurface()
        codec.start()
        val output = VideoOutput(codec, muxer, audioFormat, audio)
        try {
            for (frame in 0 until frames) {
                currentCoroutineContext().ensureActive()
                val canvas = surface.lockHardwareCanvas()
                renderer.draw(canvas, frame.toFloat() / frames)
                surface.unlockCanvasAndPost(canvas)
                // The input surface drops frames that arrive faster than the encoder takes them,
                // so wait for this one to come out before drawing the next
                output.awaitFrames(frame + 1L - MAX_IN_FLIGHT)
                onProgress((frame + 1f) / frames)
            }
            codec.signalEndOfInputStream()
            output.finish()
            muxer.stop()
        } finally {
            codec.stop()
            codec.release()
            surface.release()
        }
    }

    private class VideoOutput(
        private val codec: MediaCodec,
        private val muxer: MediaMuxer,
        private val audioFormat: MediaFormat,
        private val audio: List<Sample>,
    ) {
        private val info = MediaCodec.BufferInfo()
        private var track = -1
        private var written = 0L

        fun awaitFrames(count: Long) {
            var waits = 0
            while (written < count && waits++ < MAX_WAITS) {
                while (drainOne()) Unit
            }
        }

        fun finish() {
            do {
                drainOne()
            } while (!info.has(MediaCodec.BUFFER_FLAG_END_OF_STREAM))
        }

        /** Handles one encoder output; false when there is none to handle. */
        private fun drainOne(): Boolean {
            val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                startMuxer()
            } else if (index >= 0) {
                writeFrame(index)
                codec.releaseOutputBuffer(index, false)
            }
            return index >= 0 || index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
        }

        private fun startMuxer() {
            track = muxer.addTrack(codec.outputFormat)
            val audioTrack = muxer.addTrack(audioFormat)
            muxer.start()
            val audioInfo = MediaCodec.BufferInfo()
            for (sample in audio) {
                audioInfo.set(0, sample.data.size, sample.ptsUs, sample.flags)
                muxer.writeSampleData(audioTrack, ByteBuffer.wrap(sample.data), audioInfo)
            }
        }

        private fun writeFrame(index: Int) {
            if (info.has(MediaCodec.BUFFER_FLAG_CODEC_CONFIG) || info.size <= 0 || track < 0) return
            // Canvas frames carry wall-clock times; restamp them at the clip rate
            info.presentationTimeUs = written++ * US_PER_SECOND / FPS
            muxer.writeSampleData(track, codec.outputBufferAt(index), info)
        }
    }

    private class Colors(val background: Int, val foreground: Int, val accent: Int) {
        companion object {
            fun of(context: Context, dark: Boolean) =
                if (dark) {
                    Colors(
                        context.getColor(PvotR.color.pvot_background_dark),
                        context.getColor(PvotR.color.pvot_on_background_dark),
                        context.getColor(PvotR.color.pvot_primary_dark),
                    )
                } else {
                    Colors(
                        context.getColor(PvotR.color.pvot_background_light),
                        context.getColor(PvotR.color.pvot_on_background_light),
                        context.getColor(PvotR.color.pvot_primary_light),
                    )
                }
        }
    }

    @Suppress("MagicNumber") // Drawing proportions, relative to the frame
    private class Renderer(
        shape: Shape,
        private val colors: Colors,
        recording: Recording,
        private val waveform: ByteArray,
        private val startMs: Long,
        private val endMs: Long,
        private val segments: List<Segment>,
        private val speakerName: (Int) -> String?,
    ) {
        private val width = shape.width.toFloat()
        private val height = shape.height.toFloat()
        private val unit = minOf(width, height) / 20f
        private val muted = ColorUtils.setAlphaComponent(colors.foreground, 0x66)
        private val title = recording.title.substringBeforeLast('.')
        private val titlePaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.foreground
                textSize = unit * 1.1f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
        private val captionPaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.foreground
                textSize = unit * 1.2f
            }
        private val speakerPaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colors.accent
                textSize = unit * 0.8f
            }
        private val barPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeCap = Paint.Cap.ROUND
                strokeWidth = unit * 0.25f
            }

        fun draw(canvas: Canvas, fraction: Float) {
            canvas.drawColor(colors.background)
            val margin = unit * 1.5f
            val titleText =
                TextUtils.ellipsize(title, titlePaint, width - 2 * margin, TextUtils.TruncateAt.END)
            canvas.drawText(titleText, 0, titleText.length, margin, margin + unit, titlePaint)

            val waveTop = height * 0.18f
            val waveBottom = height * 0.45f
            val mid = (waveTop + waveBottom) / 2
            val half = (waveBottom - waveTop) / 2
            val from = (startMs / WaveformSink.WINDOW_MS).toInt().coerceIn(0, waveform.size)
            val to = (endMs / WaveformSink.WINDOW_MS).toInt().coerceIn(from, waveform.size)
            val bars = ((width - 2 * margin) / (unit * 0.45f)).toInt().coerceAtLeast(1)
            for (b in 0 until bars) {
                val a = from + (to - from) * b / bars
                val z = max(a + 1, from + (to - from) * (b + 1) / bars)
                var peak = 0
                for (i in a until minOf(z, waveform.size)) peak =
                    max(peak, waveform[i].toInt() and 0xFF)
                val h = max(barPaint.strokeWidth / 2, half * sqrt(peak / 255f))
                val x = margin + (width - 2 * margin) * (b + 0.5f) / bars
                barPaint.color = if (b.toFloat() / bars <= fraction) colors.accent else muted
                canvas.drawLine(x, mid - h, x, mid + h, barPaint)
            }

            val nowMs = startMs + ((endMs - startMs) * fraction).toLong()
            val segment = segments.lastOrNull { it.startMs <= nowMs && nowMs <= it.endMs + 1500 }
            if (segment != null) {
                var y = height * 0.52f
                speakerName(segment.speaker)?.let {
                    canvas.drawText(it, margin, y + speakerPaint.textSize, speakerPaint)
                    y += speakerPaint.textSize * 1.6f
                }
                val layout =
                    StaticLayout.Builder.obtain(
                            segment.text,
                            0,
                            segment.text.length,
                            captionPaint,
                            (width - 2 * margin).toInt(),
                        )
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setMaxLines(
                            ((height * 0.9f - y) / (captionPaint.textSize * 1.3f))
                                .toInt()
                                .coerceAtLeast(1)
                        )
                        .setEllipsize(TextUtils.TruncateAt.START)
                        .build()
                canvas.save()
                canvas.translate(margin, y)
                layout.draw(canvas)
                canvas.restore()
            }
        }
    }

    private class ShortArrayBuilder {
        private var data = ShortArray(AUDIO_RATE)
        private var size = 0

        fun add(value: Short) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = value
        }

        fun build() = data.copyOf(size)
    }
}
