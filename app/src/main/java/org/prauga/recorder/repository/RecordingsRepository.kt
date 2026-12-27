/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.repository

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.os.bundleOf
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import org.prauga.recorder.audio.WaveformSink
import org.prauga.recorder.common.MS_PER_SECOND
import org.prauga.recorder.data.RecordingsDatabase
import org.prauga.recorder.data.Waveforms
import org.prauga.recorder.flow.RecordingsFlow
import org.prauga.recorder.models.Recording

@Suppress("TooManyFunctions") // The one entry point to recordings and their metadata
object RecordingsRepository {
    private const val LOG_TAG = "RecordingsRepository"

    private const val ARTIST = "Recorder"

    private const val ALBUM = "Sound records"

    private const val PATH = "Recordings/${ALBUM}"
    private const val PATH_LEGACY = "Music/${ALBUM}"

    fun recordings(context: Context): Flow<List<Recording>> {
        val db = RecordingsDatabase.get(context)
        return RecordingsFlow(context).flowData().combine(db.changes) { list, _ ->
            sync(context, db, list)
            val metadata = db.metadata()
            list.map { recording ->
                metadata[recording.id]?.let {
                    recording.copy(
                        favourite = it.favourite,
                        labels = it.labels,
                        locationName = it.locationName,
                    )
                } ?: recording
            }
        }
    }

    /** One recording by content [uri], merged with its metadata, or null if it's gone. */
    suspend fun recording(context: Context, uri: Uri): Recording? =
        withContext(Dispatchers.IO) {
            val projection =
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.DATE_ADDED,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.MIME_TYPE,
                    MediaStore.Audio.Media.SIZE,
                )
            context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                var column = 0
                val id = c.getLong(column++)
                val m = RecordingsDatabase.get(context).metadata(id)
                Recording.fromMediaStore(
                        ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                        c.getString(column++),
                        c.getLong(column++),
                        c.getLong(column++),
                        id,
                        c.getString(column++).orEmpty(),
                        c.getLong(column),
                    )
                    .copy(favourite = m.favourite, labels = m.labels, locationName = m.locationName)
            }
        }

    suspend fun setFavourite(context: Context, id: Long, favourite: Boolean) =
        withContext(Dispatchers.IO) {
            RecordingsDatabase.get(context).let {
                it.upsert(it.metadata(id).copy(favourite = favourite))
            }
        }

    suspend fun setLabels(context: Context, recording: Recording, labels: List<String>) =
        withContext(Dispatchers.IO) {
            RecordingsDatabase.get(context).let {
                it.upsert(it.metadata(recording.id).copy(labels = labels))
                it.reindex(recording.id, recording.title)
            }
        }

    suspend fun setLocation(
        context: Context,
        id: Long,
        latitude: Double,
        longitude: Double,
        name: String,
        title: String,
    ) =
        withContext(Dispatchers.IO) {
            RecordingsDatabase.get(context).let {
                it.upsert(
                    it.metadata(id)
                        .copy(latitude = latitude, longitude = longitude, locationName = name)
                )
                it.reindex(id, title)
            }
        }

    fun knownLabels(context: Context): List<String> =
        RecordingsDatabase.get(context).metadata().values.flatMap { it.labels }.distinct()

    /** Copies a picked document into the recordings collection. */
    suspend fun import(context: Context, source: Uri): String? =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val name =
                resolver
                    .query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    ?: "Imported ${System.currentTimeMillis()}"
            val mimeType = resolver.getType(source) ?: "audio/*"
            val dir = File(context.cacheDir, "imports").apply { mkdirs() }
            val file = File(dir, name.replace('/', '_'))
            try {
                resolver.openInputStream(source)?.use { input ->
                    file.outputStream().use { input.copyTo(it) }
                } ?: return@withContext null
                addRecordingToContentProvider(context, file, mimeType)
            } catch (e: IOException) {
                Log.e(LOG_TAG, "Failed to import a document", e)
                file.delete()
                null
            }
        }

    fun trashed(context: Context) = RecordingsFlow(context, trashed = true).flowData()

    private fun trashedIds(context: Context): Set<Long> =
        context.contentResolver
            .query(
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                arrayOf(MediaStore.Audio.Media._ID),
                bundleOf(
                    ContentResolver.QUERY_ARG_SQL_SELECTION to
                        "${MediaStore.Audio.Media.OWNER_PACKAGE_NAME} = ?",
                    ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS to arrayOf(context.packageName),
                    MediaStore.QUERY_ARG_MATCH_TRASHED to MediaStore.MATCH_ONLY,
                ),
                null,
            )
            ?.use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } } ?: emptySet()

    private fun sync(context: Context, db: RecordingsDatabase, list: List<Recording>) {
        val keep = list.map { it.id }.toSet() + trashedIds(context)
        (db.metadata().keys + db.indexedIds() - keep).forEach { Waveforms.delete(context, it) }
        db.retainOnly(keep)
        val indexed = db.indexedIds()
        for (recording in list) {
            if (recording.id !in indexed) {
                db.reindex(recording.id, recording.title)
            }
        }
    }

    suspend fun addRecordingToContentProvider(
        context: Context,
        file: File,
        mimeType: String,
        quality: String? = null,
    ) =
        withContext(Dispatchers.IO) {
            val contentResolver = context.contentResolver

            val uri =
                contentResolver.insert(
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    buildCv(file, mimeType),
                )
                    ?: run {
                        Log.e(LOG_TAG, "Failed to insert a recording")

                        return@withContext null
                    }

            return@withContext try {
                contentResolver.openFileDescriptor(uri, "w", null)?.use { pfd ->
                    FileOutputStream(pfd.fileDescriptor).use { oStream ->
                        file.inputStream().use { iStream -> iStream.copyTo(oStream) }
                    }
                    val values =
                        ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    contentResolver.update(uri, values, null, null)
                    val id = ContentUris.parseId(uri)
                    Waveforms.adopt(context, WaveformSink.waveformFor(file), id)
                    RecordingsDatabase.get(context).let { db ->
                        db.upsert(db.metadata(id).copy(quality = quality))
                    }
                    if (!file.delete()) Log.w(LOG_TAG, "Failed to delete tmp file")

                    uri.toString()
                }
            } catch (e: IOException) {
                Log.e(LOG_TAG, "Failed to write into MediaStore", e)

                null
            }
        }

    private fun buildCv(file: File, mimeType: String) =
        ContentValues().apply {
            val name = file.name

            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.TITLE, name)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(MediaStore.Audio.Media.ARTIST, ARTIST)
            put(MediaStore.Audio.Media.ALBUM, ALBUM)
            put(MediaStore.Audio.Media.DATE_ADDED, System.currentTimeMillis() / MS_PER_SECOND)
            put(
                MediaStore.Audio.Media.RELATIVE_PATH,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PATH
                } else {
                    PATH_LEGACY
                },
            )
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
}
