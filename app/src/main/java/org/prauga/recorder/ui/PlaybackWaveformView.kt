/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import org.prauga.recorder.audio.WaveformSink
import org.prauga.recorder.common.formatDuration

/** Static waveform of a recording with progress, seeking, an optional selection and tag ranges. */
@Suppress("TooManyFunctions") // Drawing, touch and accessibility of one custom view
class PlaybackWaveformView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {
    interface Listener {
        fun onScrub(positionMs: Long) {}

        fun onSeek(positionMs: Long)

        fun onSelectionChanged(startMs: Long, endMs: Long) {}
    }

    data class Range(val startMs: Long, val endMs: Long, val color: Int)

    var listener: Listener? = null

    private var amplitudes = ByteArray(0)
    var durationMs = 0L
        private set

    var positionMs = 0L
        set(value) {
            if (!dragging) {
                field = value.coerceIn(0, durationMs)
                if (abs(xFor(field) - drawnPlayheadX) >= MIN_PLAYHEAD_STEP_PX) invalidate()
            }
        }

    var ranges: List<Range> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    var selectionEnabled = false
        set(value) {
            field = value
            updateGestureExclusion()
            if (value && selectionEndMs <= selectionStartMs) {
                selectionStartMs = 0
                selectionEndMs = durationMs
            }
            invalidate()
        }

    var selectionStartMs = 0L
        private set

    var selectionEndMs = 0L
        private set

    private val density = resources.displayMetrics.density
    private val barWidth = 2 * density
    private val barGap = BAR_GAP_DP * density
    private val handleWidth = HANDLE_WIDTH_DP * density

    private val playedPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MaterialColors.getColor(this@PlaybackWaveformView, android.R.attr.colorPrimary)
            strokeCap = Paint.Cap.ROUND
            strokeWidth = barWidth
        }
    private val restPaint =
        Paint(playedPaint).apply {
            color =
                MaterialColors.getColor(
                    this@PlaybackWaveformView,
                    MaterialR.attr.colorOutlineVariant,
                )
        }
    private val cursorPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color =
                MaterialColors.getColor(
                    this@PlaybackWaveformView,
                    MaterialR.attr.colorOnSurface,
                )
            strokeWidth = 2 * density
        }
    private val selectionPaint =
        Paint().apply {
            color =
                MaterialColors.getColor(
                    this@PlaybackWaveformView,
                    MaterialR.attr.colorPrimaryContainer,
                )
            alpha = SELECTION_ALPHA
        }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = playedPaint.color }
    private val rangePaint = Paint()

    private var bars = FloatArray(0)
    private var drawnPlayheadX = 0f
    private var dragging = false
    private var dragTarget = DRAG_POSITION

    init {
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun setWaveform(amplitudes: ByteArray, durationMs: Long) {
        this.amplitudes = amplitudes
        this.durationMs = max(durationMs, amplitudes.size.toLong() * WaveformSink.WINDOW_MS)
        if (selectionEndMs == 0L) selectionEndMs = this.durationMs
        updateBars()
    }

    private fun xFor(ms: Long) =
        if (durationMs == 0L) paddingLeft.toFloat()
        else paddingLeft + contentWidth() * ms / durationMs.toFloat()

    private fun msFor(x: Float) =
        if (contentWidth() <= 0f) 0L
        else ((x - paddingLeft) / contentWidth() * durationMs).toLong().coerceIn(0, durationMs)

    private fun contentWidth() = (width - paddingLeft - paddingRight).toFloat()

    override fun onDraw(canvas: Canvas) {
        val top = paddingTop.toFloat()
        val bottom = (height - paddingBottom).toFloat()

        for (range in ranges) {
            rangePaint.color = range.color
            canvas.drawRect(xFor(range.startMs), top, xFor(range.endMs), bottom, rangePaint)
        }

        if (selectionEnabled) {
            val l = xFor(selectionStartMs)
            val r = xFor(selectionEndMs)
            canvas.drawRect(l, top, r, bottom, selectionPaint)
            canvas.drawRect(l - handleWidth / 2, top, l + handleWidth / 2, bottom, handlePaint)
            canvas.drawRect(r - handleWidth / 2, top, r + handleWidth / 2, bottom, handlePaint)
        }

        val playheadX = xFor(positionMs)
        val played = bars.indices.step(COORDINATES).count { bars[it] <= playheadX } * COORDINATES
        canvas.drawLines(bars, 0, played, playedPaint)
        canvas.drawLines(bars, played, bars.size - played, restPaint)
        canvas.drawLine(playheadX, top, playheadX, bottom, cursorPaint)
        drawnPlayheadX = playheadX
    }

    /** Lays the bars out once per size and recording, so moving the playhead stays cheap. */
    private fun updateBars() {
        val step = barWidth + barGap
        val count = if (amplitudes.isEmpty()) 0 else (contentWidth() / step).toInt()
        val middle = (paddingTop + height - paddingBottom) / 2f
        val reach = (height - paddingTop - paddingBottom) / 2f - barWidth
        bars = FloatArray(count * COORDINATES)
        for (bar in 0 until count) {
            val from = (bar.toLong() * amplitudes.size / count).toInt()
            val to = max(from + 1, ((bar + 1L) * amplitudes.size / count).toInt())
            var peak = 0
            for (i in from until minOf(to, amplitudes.size)) {
                peak = max(peak, amplitudes[i].toInt() and WaveformSink.MAX_LEVEL)
            }
            val half = max(barWidth / 2, reach * sqrt(peak / WaveformSink.MAX_LEVEL.toFloat()))
            val x = paddingLeft + bar * step + barWidth / 2
            floatArrayOf(x, middle - half, x, middle + half).copyInto(bars, bar * COORDINATES)
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = updateBars()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (durationMs == 0L) return false
        val ms = msFor(event.x)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                dragTarget = DRAG_POSITION
                if (selectionEnabled) {
                    val slop = HANDLE_SLOP_DP * density
                    val dl = abs(event.x - xFor(selectionStartMs))
                    val dr = abs(event.x - xFor(selectionEndMs))
                    if (dl < slop || dr < slop) {
                        dragTarget = if (dl <= dr) DRAG_START else DRAG_END
                    }
                }
                update(ms)
            }
            MotionEvent.ACTION_MOVE -> update(ms)
            MotionEvent.ACTION_UP -> {
                update(ms)
                dragging = false
                if (dragTarget == DRAG_POSITION) listener?.onSeek(positionMs)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    private fun update(ms: Long) {
        when (dragTarget) {
            DRAG_START -> selectionStartMs = ms.coerceAtMost(selectionEndMs - MIN_SELECTION_MS)
            DRAG_END -> selectionEndMs = ms.coerceAtLeast(selectionStartMs + MIN_SELECTION_MS)
            else -> {
                positionMsInternal(ms)
                listener?.onScrub(ms)
            }
        }
        if (dragTarget != DRAG_POSITION) {
            selectionStartMs = selectionStartMs.coerceIn(0, durationMs)
            selectionEndMs = selectionEndMs.coerceIn(0, durationMs)
            listener?.onSelectionChanged(selectionStartMs, selectionEndMs)
        }
        invalidate()
    }

    private fun positionMsInternal(ms: Long) {
        val wasDragging = dragging
        dragging = false
        positionMs = ms
        dragging = wasDragging
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateGestureExclusion()
    }

    /** Edge handles would otherwise start the system back gesture. */
    private fun updateGestureExclusion() {
        systemGestureExclusionRects =
            if (selectionEnabled) listOf(Rect(0, 0, width, height)) else emptyList()
    }

    override fun performClick() = super.performClick()

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = SeekBar::class.java.name
        info.stateDescription = "${formatDuration(positionMs)} / " + formatDuration(durationMs)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val delta =
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> A11Y_STEP_MS
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -A11Y_STEP_MS
                else -> return super.performAccessibilityAction(action, arguments)
            }
        positionMs += delta
        listener?.onSeek(positionMs)
        return true
    }

    companion object {
        private const val COORDINATES = 4
        private const val MIN_PLAYHEAD_STEP_PX = 0.5f
        private const val BAR_GAP_DP = 1.5f
        private const val HANDLE_WIDTH_DP = 4
        private const val HANDLE_SLOP_DP = 24
        private const val SELECTION_ALPHA = 140
        private const val DRAG_POSITION = 0
        private const val DRAG_START = 1
        private const val DRAG_END = 2
        private const val MIN_SELECTION_MS = 500L
        private const val A11Y_STEP_MS = 10_000L
    }
}
