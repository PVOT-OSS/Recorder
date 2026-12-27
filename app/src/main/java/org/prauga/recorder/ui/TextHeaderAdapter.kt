/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.recyclerview.widget.RecyclerView
import org.prauga.recorder.R

/** One line of explanation that scrolls with the list below it. */
class TextHeaderAdapter(@StringRes private val text: Int) :
    RecyclerView.Adapter<TextHeaderAdapter.Holder>() {
    class Holder(val textView: TextView) : RecyclerView.ViewHolder(textView)

    var isShown = true
        set(value) {
            if (field == value) return
            field = value
            if (value) notifyItemInserted(0) else notifyItemRemoved(0)
        }

    override fun getItemCount() = if (isShown) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(
            LayoutInflater.from(parent.context).inflate(R.layout.text_header, parent, false)
                as TextView
        )

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.textView.setText(text)
}
