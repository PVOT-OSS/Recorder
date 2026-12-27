/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.flow

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.provider.MediaStore
import androidx.core.os.bundleOf
import kotlinx.coroutines.flow.Flow
import org.prauga.recorder.ext.mapEachRow
import org.prauga.recorder.ext.queryFlow
import org.prauga.recorder.models.Recording
import org.prauga.recorder.query.Query
import org.prauga.recorder.query.eq

class RecordingsFlow(val context: Context, private val trashed: Boolean = false) :
    QueryFlow<Recording>() {
    override fun flowCursor(): Flow<Cursor?> {
        val uri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val selection = MediaStore.Audio.Media.OWNER_PACKAGE_NAME eq Query.ARG
        val selectionArgs = arrayOf(context.packageName)
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"

        return context.contentResolver.queryFlow(
            uri,
            projection,
            bundleOf(
                ContentResolver.QUERY_ARG_SQL_SELECTION to selection.build(),
                ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS to selectionArgs,
                ContentResolver.QUERY_ARG_SQL_SORT_ORDER to sortOrder,
                MediaStore.QUERY_ARG_MATCH_TRASHED to
                    if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE,
            ),
        )
    }

    override fun flowData() =
        flowCursor().mapEachRow(projection) { cursor, indexCache ->
            var i = 0

            val id = cursor.getLong(indexCache[i++])
            val displayName = cursor.getString(indexCache[i++])
            val dateAdded = cursor.getLong(indexCache[i++])
            val duration = cursor.getLong(indexCache[i++])
            val mimeType = cursor.getString(indexCache[i++]) ?: ""
            val size = cursor.getLong(indexCache[i++])

            val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

            Recording.fromMediaStore(uri, displayName, dateAdded, duration, id, mimeType, size)
        }

    companion object {
        private val projection =
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.SIZE,
            )
    }
}
