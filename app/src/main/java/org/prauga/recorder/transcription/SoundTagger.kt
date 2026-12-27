/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.transcription

import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.prauga.recorder.audio.PcmDecoder
import org.prauga.recorder.common.MS_PER_SECOND
import org.prauga.recorder.data.RecordingsDatabase
import org.prauga.recorder.data.Tag
import org.tensorflow.lite.Interpreter

/** Labels what's heard over time (music, applause, laughter…) with YAMNet. */
@Suppress("MagicNumber") // Class indices and byte signatures fixed by YAMNet's label file
object SoundTagger {
    private const val SAMPLE_RATE = 16000
    private const val WINDOW = 15600
    private const val WINDOW_MS = WINDOW * MS_PER_SECOND / SAMPLE_RATE
    private const val MIN_SCORE = 0.3f
    private const val FULL_SCALE = 32768f

    /** Class indices in YAMNet's AudioSet label list. */
    private val SPEECH_CLASSES = 0..5
    private val MUSIC_CLASSES = 132..276
    private const val SILENCE_CLASS = 494

    private val ZIP_ENTRY_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    /** Coarse categories stored as tag labels; also the search terms for them. */
    const val SPEECH = "speech"
    const val MUSIC = "music"
    const val SINGING = "singing"
    const val APPLAUSE = "applause"
    const val LAUGHTER = "laughter"
    const val ANIMAL = "animal"
    const val SILENCE = "silence"

    /** Categories worth surfacing; speech and silence are too common to be interesting. */
    val NOTABLE = listOf(MUSIC, SINGING, APPLAUSE, LAUGHTER, ANIMAL)

    private val SHORT_EVENTS = setOf(APPLAUSE, LAUGHTER)

    private fun category(index: Int, label: String): String? {
        val l = label.lowercase()
        return when {
            listOf("laugh", "giggle", "chuckle", "chortle", "snicker").any { it in l } -> LAUGHTER
            listOf("applause", "clapping", "cheering").any { it in l } -> APPLAUSE
            listOf("singing", "choir", "chant", "rapping", "humming", "yodel").any { it in l } ->
                SINGING
            index in MUSIC_CLASSES -> MUSIC
            listOf("dog", "cat", "bird", "animal", "bark", "meow", "chirp", "crow", "rooster").any {
                it in l
            } -> ANIMAL
            index == SILENCE_CLASS -> SILENCE
            index in SPEECH_CLASSES ||
                listOf("speech", "conversation", "narration").any { it in l } -> SPEECH
            else -> null
        }
    }

    /** Tags [uri]; false when the model isn't installed. */
    suspend fun tag(
        context: Context,
        id: Long,
        uri: Uri,
        title: String,
        onProgress: (Float) -> Unit,
        durationMs: Long,
    ): Boolean =
        withContext(Dispatchers.Default) {
            val file = ModelManager.taggerFile(context) ?: return@withContext false
            val labels = labels(file)
            val interpreter = Interpreter(file)
            try {
                val input = FloatArray(WINDOW)
                val output = arrayOf(FloatArray(labels.size))
                var filled = 0
                var window = 0
                val categories = mutableListOf<String?>()
                val totalWindows = (durationMs / WINDOW_MS).coerceAtLeast(1)
                PcmDecoder.decodeMono(context, uri, SAMPLE_RATE) { buffer, count ->
                    var offset = 0
                    while (offset < count) {
                        val n = minOf(count - offset, WINDOW - filled)
                        for (i in 0 until n) input[filled + i] = buffer[offset + i] / FULL_SCALE
                        filled += n
                        offset += n
                        if (filled == WINDOW) {
                            interpreter.run(input, output)
                            val scores = output[0]
                            var best = 0
                            for (i in scores.indices) if (scores[i] > scores[best]) best = i
                            categories.add(
                                if (scores[best] >= MIN_SCORE) category(best, labels[best])
                                else null
                            )
                            filled = 0
                            onProgress((++window).toFloat() / totalWindows)
                        }
                    }
                }
                val tags = merge(categories)
                RecordingsDatabase.get(context).let {
                    it.replaceTags(id, tags)
                    it.reindex(id, title)
                }
                true
            } finally {
                interpreter.close()
            }
        }

    /** Joins runs of the same category; lone windows only count for short events. */
    private fun merge(categories: List<String?>): List<Tag> {
        val tags = mutableListOf<Tag>()
        var i = 0
        while (i < categories.size) {
            val c = categories[i]
            var j = i
            while (j + 1 < categories.size && categories[j + 1] == c) j++
            val windows = j - i + 1
            if (c != null && (windows > 1 || c in SHORT_EVENTS)) {
                tags.add(Tag(i * WINDOW_MS, (j + 1) * WINDOW_MS, c, windows.toFloat()))
            }
            i = j + 1
        }
        return tags
    }

    /**
     * The labels are a zip appended to the model (TFLite metadata), which `ZipFile` rejects because
     * of the prefix; read it from its local header instead, once.
     */
    private fun labels(file: File): List<String> {
        val cache = File(file.parentFile, "labels.txt")
        if (cache.exists()) return cache.readLines()
        val bytes = file.readBytes()
        val offset =
            (bytes.size - ZIP_ENTRY_SIGNATURE.size downTo 0).firstOrNull { start ->
                ZIP_ENTRY_SIGNATURE.indices.all { bytes[start + it] == ZIP_ENTRY_SIGNATURE[it] }
            } ?: error("No label list in ${file.name}")
        val labels =
            ZipInputStream(ByteArrayInputStream(bytes, offset, bytes.size - offset)).use {
                it.nextEntry ?: error("Empty label list")
                it.bufferedReader().readLines()
            }
        cache.writeText(labels.joinToString("\n"))
        return labels
    }
}
