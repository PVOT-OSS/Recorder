/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.utils

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.util.Log
import java.io.IOException
import java.util.Locale

class LocationHelper(private val context: Context) {
    private val preferences = PreferencesManager(context)

    // System services
    private val locationManager: LocationManager? by lazy {
        context.getSystemService(LocationManager::class.java)
    }

    val currentLocationName: String?
        get() =
            lastGoodLocation
                ?.let { lastGoodLocation: Location ->
                    val geocoder = Geocoder(context)
                    try {
                        geocoder.getFromLocation(
                            lastGoodLocation.latitude,
                            lastGoodLocation.longitude,
                            1,
                        )
                    } catch (e: IOException) {
                        Log.e(TAG, "Failed to obtain address from last known location", e)
                        emptyList<Address>()
                    }
                }
                ?.firstOrNull()
                ?.let { address: Address ->
                    address.featureName?.takeIf {
                        // Street numbers may be returned here, ignore them
                        it.length > MAX_STREET_NUMBER_LENGTH
                    } ?: address.locality ?: address.countryName
                }

    /** Last known location if tagging is enabled and permitted. */
    val currentLocation: Location?
        get() = lastGoodLocation

    /** A readable place name; coordinates when no geocoder is available (e.g. no GMS). */
    fun describe(location: Location): String {
        val name =
            if (Geocoder.isPresent()) {
                try {
                    Geocoder(context)
                        .getFromLocation(location.latitude, location.longitude, 1)
                        ?.firstOrNull()
                        ?.let { it.locality ?: it.subAdminArea ?: it.adminArea ?: it.countryName }
                } catch (e: IOException) {
                    Log.w(TAG, "Geocoding failed", e)
                    null
                }
            } else null
        return name
            ?: String.format(
                Locale.ROOT,
                "%.4f, %.4f",
                location.latitude,
                location.longitude,
            )
    }

    private val lastGoodLocation: Location?
        get() {
            if (!preferences.tagWithLocation) {
                return null
            }

            val lastGoodLocation =
                try {
                    locationManager?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                        ?: locationManager?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                        ?: locationManager?.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
                } catch (e: SecurityException) {
                    Log.w(TAG, "No location permission", e)
                    null
                }

            return lastGoodLocation?.takeIf { it.accuracy != 0f }
        }

    companion object {
        private const val TAG = "LocationHelper"
        private const val MAX_STREET_NUMBER_LENGTH = 3
    }
}
