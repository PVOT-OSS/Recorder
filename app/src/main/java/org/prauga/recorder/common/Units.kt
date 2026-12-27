/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.common

import android.text.format.DateUtils

const val MS_PER_SECOND = 1000L
const val US_PER_SECOND = 1_000_000L
const val PERCENT = 100

fun formatDuration(ms: Long): String = DateUtils.formatElapsedTime(ms / MS_PER_SECOND)

fun Float.toPercent(): Int = (this * PERCENT).toInt()
