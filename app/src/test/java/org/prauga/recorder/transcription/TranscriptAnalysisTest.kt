/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.transcription

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import org.junit.Test
import org.prauga.recorder.data.Segment
import org.prauga.recorder.data.Word

class TranscriptAnalysisTest {
    private fun segment(text: String, startMs: Long = 0, endMs: Long = 2_000) =
        Segment(startMs = startMs, endMs = endMs, text = text)

    private fun utterance(vararg vector: Float, lengthMs: Long = 2_000) =
        Utterance(segment("words", endMs = lengthMs), vector)

    @Test
    fun `keywords are the most frequent words that carry meaning`() {
        val segments =
            listOf(segment("the budget and the budget don't"), segment("our garden budget garden"))

        assertThat(Keywords.extract(segments)).containsExactly("budget", "garden")
        assertThat(Keywords.suggestTitles(listOf(segment("the and")), "Pune")).isEmpty()
    }

    @Test
    fun `a single voice gets no speaker labels`() {
        val labelled = Speakers.label(listOf(utterance(1f, 0f), utterance(0.9f, 0.1f)))

        assertThat(labelled.map { it.speaker }).containsExactly(-1, -1)
    }

    @Test
    fun `different voices are told apart and recognised again`() {
        val labelled =
            Speakers.label(listOf(utterance(1f, 0f), utterance(0f, 1f), utterance(0.95f, 0.05f)))

        assertThat(labelled.map { it.speaker }).containsExactly(0, 1, 0)
    }

    @Test
    fun `a short utterance never starts a new voice`() {
        val labelled = Speakers.label(listOf(utterance(1f, 0f), utterance(0f, 1f, lengthMs = 500)))

        assertThat(labelled.map { it.speaker }).containsExactly(-1, -1)
    }

    @Test
    fun `words survive being stored`() {
        val words = listOf(Word(0, 250, "one"), Word(250, 900, "two"))

        assertThat(Word.decode(Word.encode(words))).isEqualTo(words)
        assertThat(Word.decode("")).isEmpty()
    }
}
