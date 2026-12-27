/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.utils

import android.app.NotificationManager
import android.content.Context
import org.prauga.recorder.service.RecordingNotifications

object Utils {
    fun cancelShareNotification(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.cancel(RecordingNotifications.RECORDING_ID)
    }
}
