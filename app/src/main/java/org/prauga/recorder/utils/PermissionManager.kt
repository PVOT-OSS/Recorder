/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.utils

import android.Manifest.permission
import android.app.Activity
import android.app.NotificationManager
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.prauga.recorder.R

class PermissionManager(private val activity: Activity) {
    private val notificationManager = activity.getSystemService(NotificationManager::class.java)

    /** Asks for the microphone, and for notifications along with it; false if it's granted. */
    fun requestEssentialPermissions(): Boolean {
        if (hasRecordAudioPermission()) return false
        val missing = buildList {
            add(permission.RECORD_AUDIO)
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !notificationManager.areNotificationsEnabled()
            ) {
                add(permission.POST_NOTIFICATIONS)
            }
        }
        activity.requestPermissions(missing.toTypedArray(), REQUEST_CODE)
        return true
    }

    fun requestLocationPermission() {
        if (!hasLocationPermission()) {
            val requestArray =
                arrayOf(permission.ACCESS_COARSE_LOCATION, permission.ACCESS_FINE_LOCATION)
            activity.requestPermissions(requestArray, REQUEST_CODE)
        }
    }

    fun hasRecordAudioPermission(): Boolean {
        return (activity.checkSelfPermission(permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED)
    }

    fun hasLocationPermission() =
        listOf(permission.ACCESS_COARSE_LOCATION, permission.ACCESS_FINE_LOCATION).any {
            activity.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }

    fun onEssentialPermissionsDenied() {
        if (activity.shouldShowRequestPermissionRationale(permission.RECORD_AUDIO)) {
            showPermissionRationale(R.string.dialog_permissions_mic) {
                requestEssentialPermissions()
            }
        } else {
            showPermissionError(R.string.snack_permissions_no_permission)
        }
    }

    fun onLocationPermissionDenied() {
        if (activity.shouldShowRequestPermissionRationale(permission.ACCESS_FINE_LOCATION)) {
            showPermissionRationale(R.string.dialog_permissions_location) {
                requestLocationPermission()
            }
        } else {
            showPermissionError(R.string.snack_permissions_no_permission_location)
        }
    }

    private fun showPermissionRationale(@StringRes messageRes: Int, requestAgain: Runnable) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.dialog_permissions_title)
            .setMessage(messageRes)
            .setPositiveButton(R.string.dialog_permissions_ask) { dialog: DialogInterface, _: Int ->
                dialog.dismiss()
                requestAgain.run()
            }
            .setNegativeButton(R.string.dialog_permissions_dismiss, null)
            .show()
    }

    private fun showPermissionError(@StringRes messageRes: Int) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.dialog_permissions_title)
            .setMessage(messageRes)
            .setPositiveButton(R.string.permissions_open_settings) { _, _ -> openAppSettings() }
            .setNegativeButton(R.string.dialog_permissions_dismiss, null)
            .show()
    }

    private fun openAppSettings() {
        activity.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", activity.packageName, null),
            )
        )
    }

    companion object {
        const val REQUEST_CODE = 440
    }
}
