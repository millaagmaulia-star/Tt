package com.rsp.live.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Compact Hardware Rotary Knob for Gain, Pan, and Aux Sends.
 * Supports smooth vertical drag adjustment and double-tap reset to defaultValue.
 */
class RotaryKnobView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var minValue: Float = 0f
    var maxValue: Float = 1f
    var defaultValue: Float = 0f
    var isBipolar: Boolean = false
    var value: Float = 0f
        set(v) {
            val clamped = v.coerceIn(minValue, maxValue)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    var accentColor: Int = 0xFF4DD0E1.toInt()
        set(c) {
            field = c
            arcActivePaint.color = c
            pointerPaint.color = c
            invalidate()
        }

    var onValueChanged: ((Float) -> Unit)? = null

    private var lastTouchY = 0f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF282D38.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1E222B.toInt()
        style = Paint.Style.FILL
    }
    private val bodyBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF3E4554.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val pointerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcRect = RectF()

    private val doubleTapDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                value = defaultValue
                onValueChanged?.invoke(defaultValue)
                return true
            }
        }
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val size = min(w, h)
        if (size <= 0f) return

        val density = resources.displayMetrics.density
        val strokeW = (3.2f * density).coerceAtLeast(2f)
        trackPaint.strokeWidth = strokeW
        arcActivePaint.strokeWidth = strokeW
        pointerPaint.strokeWidth = (2.4f * density).coerceAtLeast(2f)

        val cx = w * 0.5f
        val cy = h * 0.5f
        val radius = size * 0.42f
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // 270-degree sweep starting at 135 degrees
        canvas.drawArc(arcRect, 135f, 270f, false, trackPaint)

        val norm = ((value - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)
        if (isBipolar) {
            val midSweep = (norm - 0.5f) * 270f
            canvas.drawArc(arcRect, 270f, midSweep, false, arcActivePaint)
        } else {
            canvas.drawArc(arcRect, 135f, norm * 270f, false, arcActivePaint)
        }

        val innerR = radius * 0.70f
        canvas.drawCircle(cx, cy, innerR, bodyPaint)
        canvas.drawCircle(cx, cy, innerR, bodyBorderPaint)

        val angleDeg = 135f + norm * 270f
        val angleRad = Math.toRadians(angleDeg.toDouble())
        val px = cx + (innerR * 0.82f) * cos(angleRad).toFloat()
        val py = cy + (innerR * 0.82f) * sin(angleRad).toFloat()
        canvas.drawLine(cx, cy, px, py, pointerPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        doubleTapDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchY = event.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = lastTouchY - event.y
                lastTouchY = event.y
                val sensitivity = (maxValue - minValue) / (110f * resources.displayMetrics.density)
                value += dy * sensitivity
                onValueChanged?.invoke(value)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()
}
