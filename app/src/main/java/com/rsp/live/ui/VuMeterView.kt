package com.rsp.live.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Clean Daylight 60fps Segmented LED VU Meter.
 * 20 segments: Green (#16A34A), Amber (#F59E0B), Clip Red (#EF4444)
 * with sticky peak-hold bar inside a light recessed frame.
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
        color = 0xFFF1F5F9.toInt()
        style = Paint.Style.FILL
    }
    private val housingBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFCBD5E1.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
    }
    private val unlitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE2E8F0.toInt()
    }
    private val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF16A34A.toInt()
    }
    private val orangePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF59E0B.toInt()
    }
    private val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFEF4444.toInt()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, 3f * density, 3f * density, housingPaint)
        canvas.drawRoundRect(rect, 3f * density, 3f * density, housingBorderPaint)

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
            canvas.drawRoundRect(rect, 1.2f * density, 1.2f * density, paint)
        }
    }
}
