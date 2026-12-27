/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.ui

import android.app.Activity
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import org.prauga.recorder.R

/** The icon, title and hint shown in place of an empty list. */
class EmptyState(activity: Activity) {
    private val root = activity.findViewById<View>(R.id.listEmptyView)
    private val icon = activity.findViewById<ImageView>(R.id.listEmptyImageView)
    private val title = activity.findViewById<TextView>(R.id.listEmptyTextView)
    private val body = activity.findViewById<TextView>(R.id.listEmptyBodyTextView)

    fun show(@DrawableRes iconRes: Int, @StringRes titleRes: Int, @StringRes bodyRes: Int) {
        icon.setImageResource(iconRes)
        title.setText(titleRes)
        body.setText(bodyRes)
        root.isVisible = true
    }

    fun hide() {
        root.isVisible = false
    }
}
