/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.clip

import android.content.ClipData
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.prauga.recorder.PlayerActivity
import org.prauga.recorder.R
import org.prauga.recorder.audio.WaveformExtractor
import org.prauga.recorder.common.toPercent
import org.prauga.recorder.models.Recording

/** Asks for a clip's shape and background, renders it and opens the share sheet. */
class ClipDialog(private val activity: PlayerActivity) {
    fun show(recording: Recording, rangeMs: LongRange) {
        val shapes = ClipExporter.Shape.entries
        val labels =
            arrayOf(
                activity.getString(R.string.clip_portrait),
                activity.getString(R.string.clip_landscape),
                activity.getString(R.string.clip_square),
            )
        var shape = shapes.first()
        var dark = true
        val dialog =
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.clip_shape)
                .setSingleChoiceItems(labels, 0) { _, which -> shape = shapes[which] }
                .setPositiveButton(R.string.clip_create) { _, _ ->
                    render(recording, rangeMs, shape, dark)
                }
                .setNeutralButton(R.string.clip_dark, null)
                .setNegativeButton(R.string.cancel, null)
                .show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            dark = !dark
            it.alpha = if (dark) 1f else OFF_ALPHA
        }
    }

    @Suppress("TooGenericExceptionCaught") // Codecs and muxers fail in vendor-specific ways
    private fun render(
        recording: Recording,
        rangeMs: LongRange,
        shape: ClipExporter.Shape,
        dark: Boolean,
    ) {
        val progress =
            MaterialAlertDialogBuilder(activity)
                .setMessage(activity.getString(R.string.clip_rendering, 0))
                .setCancelable(false)
                .show()
        activity.lifecycleScope.launch {
            try {
                val file =
                    ClipExporter.export(
                        activity,
                        recording,
                        WaveformExtractor.load(activity, recording.id, recording.uri),
                        rangeMs.first,
                        rangeMs.last,
                        activity.transcriptPane.transcript,
                        activity.transcriptPane::speakerName,
                        shape,
                        dark,
                    ) { fraction ->
                        activity.runOnUiThread {
                            progress.setMessage(
                                activity.getString(R.string.clip_rendering, fraction.toPercent())
                            )
                        }
                    }
                share(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Clip failed", e)
                Toast.makeText(activity, R.string.clip_failed, Toast.LENGTH_SHORT).show()
            } finally {
                progress.dismiss()
            }
        }
    }

    private fun share(file: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.exports", file)
        val send =
            Intent(Intent.ACTION_SEND)
                .setType("video/mp4")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        activity.startActivity(Intent.createChooser(send, null))
    }

    private companion object {
        const val TAG = "ClipDialog"
        const val OFF_ALPHA = 0.5f
    }
}
