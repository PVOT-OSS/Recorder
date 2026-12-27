/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.audio

import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import org.prauga.recorder.common.MS_PER_SECOND

/**
 * Tracks the live peak for the UI and writes one byte (peak / 128) per [WINDOW_MS] to
 * [waveformFor], so playback can draw the waveform without decoding the audio.
 */
class WaveformSink(private val file: File) : PcmSink {
    @Volatile
    var currentPeak = 0
        private set

    private var out: FileOutputStream? = null
    private var windowSamples = 0
    private var inWindow = 0
    private var windowPeak = 0

    override fun onStart(format: PcmFormat) {
        windowSamples = format.sampleRate * format.channels * WINDOW_MS / MS_PER_SECOND.toInt()
        out = FileOutputStream(waveformFor(file))
    }

    override fun onPcm(buffer: ShortArray, count: Int) {
        var peak = 0
        for (i in 0 until count) {
            val v = abs(buffer[i].toInt())
            if (v > peak) peak = v
            if (v > windowPeak) windowPeak = v
            if (++inWindow >= windowSamples) {
                out?.write(toByteLevel(windowPeak))
                inWindow = 0
                windowPeak = 0
            }
        }
        currentPeak = peak
    }

    override fun onStop() {
        out?.close()
        out = null
        currentPeak = 0
    }

    companion object {
        const val WINDOW_MS = 50
        const val MAX_LEVEL = 0xFF
        private const val PEAK_PER_LEVEL = 128

        /** A 16-bit sample peak as the single byte the waveform files store. */
        fun toByteLevel(peak: Int) = minOf(peak / PEAK_PER_LEVEL, MAX_LEVEL)

        fun waveformFor(file: File) = File(file.parentFile, file.name + ".waveform")
    }
}
