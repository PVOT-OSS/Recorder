/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.service

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import androidx.annotation.StringRes
import java.io.File
import org.prauga.recorder.R

/** Decides when a running recording has to stop to be saved safely. */
class RecordingGuards(context: Context) {
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    /** Why recording into [directory] must stop now, or null. */
    @StringRes
    fun stopReason(directory: File?): Int? =
        when {
            directory != null && directory.usableSpace < MIN_FREE_BYTES -> R.string.guard_storage
            isBatteryEmpty() -> R.string.guard_battery
            power.currentThermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL ->
                R.string.guard_thermal
            else -> null
        }

    private fun isBatteryEmpty() =
        !battery.isCharging &&
            battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in
                0..MIN_BATTERY_PERCENT

    private companion object {
        const val MIN_FREE_BYTES = 50L * 1024 * 1024
        const val MIN_BATTERY_PERCENT = 3
    }
}
