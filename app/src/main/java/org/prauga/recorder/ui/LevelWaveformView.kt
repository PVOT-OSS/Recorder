/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import kotlin.math.max
import kotlin.math.sqrt

/** The last seconds of a running recording as bars, the newest one at the end. */
class LevelWaveformView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {
    private val density = resources.displayMetrics.density
    private val barWidth = BAR_WIDTH_DP * density
    private val barStep = barWidth + BAR_GAP_DP * density
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeWidth = barWidth
        }
    private val activeColor = MaterialColors.getColor(this, android.R.attr.colorPrimary)
    private val pausedColor = MaterialColors.getColor(this, MaterialR.attr.colorOutline)

    private var levels = FloatArray(0)
    private var newest = -1

    var isPaused = false
        set(value) {
            field = value
            invalidate()
        }

    fun clear() {
        levels.fill(0f)
        invalidate()
    }

    /** Appends the loudest 16-bit sample since the last call. */
    fun addPeak(peak: Int) {
        if (levels.isEmpty()) return
        newest = (newest + 1) % levels.size
        levels[newest] = sqrt((peak / Short.MAX_VALUE.toFloat()).coerceIn(0f, 1f))
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val count = max(1, (w / barStep).toInt())
        if (count == levels.size) return
        val kept = FloatArray(count)
        for (age in 0 until minOf(count, levels.size)) {
            kept[count - 1 - age] = levelAt(age)
        }
        levels = kept
        newest = count - 1
    }

    private fun levelAt(age: Int) = levels[Math.floorMod(newest - age, levels.size)]

    override fun onDraw(canvas: Canvas) {
        paint.color = if (isPaused) pausedColor else activeColor
        val middle = height / 2f
        val reach = middle - barWidth
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        for (age in levels.indices) {
            val fromEnd = barWidth + age * barStep
            val x = if (rtl) fromEnd else width - fromEnd
            val half = max(MIN_HALF_HEIGHT_DP * density, reach * levelAt(age))
            canvas.drawLine(x, middle - half, x, middle + half, paint)
        }
    }

    private companion object {
        const val BAR_WIDTH_DP = 3
        const val BAR_GAP_DP = 3
        const val MIN_HALF_HEIGHT_DP = 0.5f
    }
}
