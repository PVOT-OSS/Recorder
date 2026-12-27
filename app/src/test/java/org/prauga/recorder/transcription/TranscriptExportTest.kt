/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.transcription

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.prauga.recorder.data.Segment

class TranscriptExportTest {
    private val segments =
        listOf(
            Segment(startMs = 0, endMs = 1_500, text = "hello", speaker = 0),
            Segment(startMs = 3_661_042, endMs = 3_662_000, text = "goodbye"),
        )

    private fun render(format: TranscriptExport.Format) =
        TranscriptExport.render(segments, format) { if (it == 0) "Asha" else null }

    @Test
    fun `srt numbers its cues and uses a comma before milliseconds`() {
        assertThat(render(TranscriptExport.Format.SRT))
            .isEqualTo(
                "1\n00:00:00,000 --> 00:00:01,500\nAsha: hello\n\n" +
                    "2\n01:01:01,042 --> 01:01:02,000\ngoodbye\n"
            )
    }

    @Test
    fun `vtt starts with its signature and uses a dot before milliseconds`() {
        assertThat(render(TranscriptExport.Format.VTT))
            .isEqualTo(
                "WEBVTT\n\n00:00:00.000 --> 00:00:01.500\nAsha: hello\n\n" +
                    "01:01:01.042 --> 01:01:02.000\ngoodbye\n"
            )
    }

    @Test
    fun `text shows hours only when there are any`() {
        assertThat(render(TranscriptExport.Format.TEXT))
            .isEqualTo("Asha · 00:00\nhello\n\n01:01:01\ngoodbye")
    }
}
