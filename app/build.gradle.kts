/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

plugins {
    alias(libs.plugins.pvot.android.application)
    alias(libs.plugins.dependency.guard)
}

dependencyGuard { configuration("releaseRuntimeClasspath") { tree = true } }

// The baselines record PvotLib from Maven; a source build in PvotLib/ resolves differently.
val pvotLibFromSource = rootProject.file("PvotLib/settings.gradle.kts").exists()

tasks
    .matching { it.name.startsWith("dependencyGuard") || it.name.startsWith("dependencyTreeDiff") }
    .configureEach { enabled = !pvotLibFromSource }

base { archivesName = "PvotRecorder-v${rootProject.extra["versionName"]}" }

android {
    namespace = "org.prauga.recorder"

    defaultConfig {
        applicationId = "org.prauga.recorder"
        versionCode = rootProject.extra["versionCode"] as Int
        versionName = rootProject.extra["versionName"] as String
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
            resValue("string", "application_id", "org.prauga.recorder.dev")
        }
        release {
            resValue("string", "application_id", "org.prauga.recorder")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures { resValues = true }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.preference.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.pvot.design.system.views)
    implementation(libs.vosk.android)
    implementation(variantOf(libs.jna) { artifactType("aar") })
    implementation(libs.litert)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.recyclerview.selection)
    testImplementation(libs.assertk)
}
