package com.rsp.live.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * 60fps Pro Console Segmented LED VU Meter inside a recessed dark glass bezel.
 * 20 high-contrast segments: Green (#81C784), Amber (#FFB74D), Clip Red (#EF5350)
 * with sticky peak-hold LED bar.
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
                peakHoldFrames = 26
            } else if (peakHoldFrames > 0) {
                peakHoldFrames--
            } else {
                peakHold = (peakHold - 0.022f).coerceAtLeast(clamped)
            }
            if (field != clamped || peakHold > 0f) {
                field = clamped
                invalidate()
            }
        }

    private var peakHold: Float = 0f
    private var peakHoldFrames: Int = 0

    private val numSegments = 20
    private val rect = RectF()

    private val housingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF080A0D.toInt()
        style = Paint.Style.FILL
    }
    private val housingBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF282E3A.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
    }
    private val unlitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1A1E26.toInt()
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
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, 2.5f * density, 2.5f * density, housingPaint)
        canvas.drawRoundRect(rect, 2.5f * density, 2.5f * density, housingBorderPaint)

        val pad = 1.6f * density
        val innerH = (h - pad * 2f).coerceAtLeast(4f)
        val gap = 1.5f * density
        val segHeight = ((innerH - gap * (numSegments - 1)) / numSegments).coerceAtLeast(1.5f)
        val litCount = (level * numSegments).toInt()
        val peakIdx = ((peakHold * numSegments).toInt() - 1).coerceIn(-1, numSegments - 1)

        for (i in 0 until numSegments) {
            val top = h - pad - (i + 1) * segHeight - i * gap
            val bottom = top + segHeight
            rect.set(pad, top, w - pad, bottom)

            val isLit = i < litCount || (peakHold > 0.03f && i == peakIdx)
            val paint = if (!isLit) {
                unlitPaint
            } else when {
                i >= 16 -> redPaint
                i >= 11 -> orangePaint
                else -> greenPaint
            }
            canvas.drawRoundRect(rect, 1f * density, 1f * density, paint)
        }
    }
}
