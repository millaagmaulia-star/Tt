package com.rsp.live.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * 60fps Vertical Segmented LED VU Meter (Green #81C784 -> Orange #FFB74D -> Red #EF5350)
 * with subtle peak-hold indicator.
 */
class VuMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var level: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (clamped >= peakHold) {
                peakHold = clamped
                peakHoldFrames = 24
            } else if (peakHoldFrames > 0) {
                peakHoldFrames--
            } else {
                peakHold = (peakHold - 0.025f).coerceAtLeast(clamped)
            }
            if (field != clamped || peakHold > 0f) {
                field = clamped
                invalidate()
            }
        }

    private var peakHold: Float = 0f
    private var peakHoldFrames: Int = 0

    private val numSegments = 16
    private val rect = RectF()

    private val unlitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF20242D.toInt()
    }
    private val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF81C784.toInt()
    }
    private val orangePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFB74D.toInt()
    }
    private val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFEF5350.toInt()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val gap = 2f * density
        val segHeight = ((h - gap * (numSegments - 1)) / numSegments).coerceAtLeast(2f)
        val litCount = (level * numSegments).toInt()
        val peakIdx = ((peakHold * numSegments).toInt() - 1).coerceIn(-1, numSegments - 1)

        for (i in 0 until numSegments) {
            // Draw from bottom (i = 0) to top (i = numSegments - 1)
            val top = h - (i + 1) * segHeight - i * gap
            val bottom = top + segHeight
            rect.set(0f, top, w, bottom)

            val isLit = i < litCount || (peakHold > 0.03f && i == peakIdx)
            val paint = if (!isLit) {
                unlitPaint
            } else when {
                i >= 13 -> redPaint
                i >= 9 -> orangePaint
                else -> greenPaint
            }
            canvas.drawRoundRect(rect, 1.5f * density, 1.5f * density, paint)
        }
    }
}
