/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import org.prauga.recorder.PlayerActivity
import org.prauga.recorder.R
import org.prauga.recorder.RecorderActivity
import org.prauga.recorder.utils.RecordIntentHelper

/** Builds the recorder's notifications: ongoing, finished and stopped by a guard. */
class RecordingNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun createChannel() {
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                    CHANNEL,
                    context.getString(R.string.sound_channel_title),
                    NotificationManager.IMPORTANCE_LOW,
                )
                .apply { description = context.getString(R.string.sound_channel_desc) }
        )
    }

    fun showRecording(elapsedSeconds: Long, paused: Boolean, micSilenced: Boolean) =
        manager.notify(RECORDING_ID, recording(elapsedSeconds, paused, micSilenced))

    fun showFinished(uri: Uri, mimeType: String, elapsedSeconds: Long) =
        manager.notify(RECORDING_ID, finished(uri, mimeType, elapsedSeconds))

    fun showGuard(@StringRes reason: Int) =
        manager.notify(
            GUARD_ID,
            builder(R.string.guard_title)
                .setContentText(context.getString(reason))
                .setAutoCancel(true)
                .build(),
        )

    fun recording(elapsedSeconds: Long, paused: Boolean, micSilenced: Boolean): Notification {
        val title =
            if (paused) R.string.sound_recording_title_paused
            else R.string.sound_recording_title_working
        val text =
            if (micSilenced) context.getString(R.string.mic_silenced) else duration(elapsedSeconds)
        val builder =
            builder(title).setOngoing(true).setContentText(text).setContentIntent(openApp())
        if (paused) {
            builder.addServiceAction(
                R.drawable.ic_play_arrow,
                R.string.resume,
                SoundRecorderService.ACTION_RESUME,
            )
        } else {
            builder.addServiceAction(
                R.drawable.ic_pause,
                R.string.pause,
                SoundRecorderService.ACTION_PAUSE,
            )
        }
        return builder
            .addServiceAction(R.drawable.ic_stop, R.string.stop, SoundRecorderService.ACTION_STOP)
            .build()
    }

    private fun finished(uri: Uri, mimeType: String, elapsedSeconds: Long): Notification =
        builder(R.string.sound_notification_title)
            .setWhen(System.currentTimeMillis())
            .setContentText(duration(elapsedSeconds))
            .setContentIntent(openApp())
            .addActivityAction(
                R.drawable.ic_play_arrow,
                R.string.play,
                PlayerActivity.intent(context, uri),
            )
            .addActivityAction(
                R.drawable.ic_share,
                R.string.share,
                RecordIntentHelper.getShareIntent(uri, mimeType),
            )
            .addActivityAction(
                R.drawable.ic_delete,
                R.string.delete,
                RecordIntentHelper.getDeleteIntent(context),
            )
            .build()

    private fun builder(@StringRes title: Int) =
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(context.getString(title))

    private fun duration(elapsedSeconds: Long) =
        context.getString(
            R.string.sound_notification_message,
            DateUtils.formatElapsedTime(elapsedSeconds),
        )

    private fun openApp() =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, RecorderActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )

    private fun NotificationCompat.Builder.addServiceAction(
        @DrawableRes icon: Int,
        @StringRes label: Int,
        action: String,
    ) =
        addAction(
            icon,
            context.getString(label),
            PendingIntent.getService(
                context,
                0,
                Intent(context, SoundRecorderService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        )

    private fun NotificationCompat.Builder.addActivityAction(
        @DrawableRes icon: Int,
        @StringRes label: Int,
        intent: Intent,
    ) =
        addAction(
            icon,
            context.getString(label),
            PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )

    companion object {
        const val RECORDING_ID = 60
        private const val GUARD_ID = 61
        private const val CHANNEL = "soundrecorder_notification_channel"
    }
}
