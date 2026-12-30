/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.spotless) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.dependency.guard) apply false
    alias(libs.plugins.pvot.quality.spotless)
}

extra.apply {
    val versionMajor = 1
    val versionMinor = 2
    val versionPatch = 1
    set("versionCode", versionMajor * 10000 + versionMinor * 100 + versionPatch)
    set("versionName", "$versionMajor.$versionMinor.$versionPatch")
}
