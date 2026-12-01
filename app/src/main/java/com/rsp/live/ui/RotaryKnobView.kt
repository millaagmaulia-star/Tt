package com.rsp.live.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Pro Digital Console Rotary Encoder with 13-LED Collar Ring,
 * brushed metallic cap shading, and bipolar/unipolar arc sweep.
 * Supports smooth vertical drag and double-tap reset.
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
            ledActivePaint.color = c
            pointerPaint.color = c
            invalidate()
        }

    var onValueChanged: ((Float) -> Unit)? = null

    private var lastTouchY = 0f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF20252E.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ledDimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF262B36.toInt()
        style = Paint.Style.FILL
    }
    private val ledActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.FILL
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bodyBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4A5365.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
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
        val strokeW = (2.2f * density).coerceAtLeast(1.8f)
        trackPaint.strokeWidth = strokeW
        arcActivePaint.strokeWidth = strokeW
        pointerPaint.strokeWidth = (2.2f * density).coerceAtLeast(1.8f)

        val cx = w * 0.5f
        val cy = h * 0.5f
        val ledRingRadius = size * 0.45f
        val arcRadius = size * 0.38f
        arcRect.set(cx - arcRadius, cy - arcRadius, cx + arcRadius, cy + arcRadius)

        val norm = ((value - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)

        // Outer 13-LED Collar Ring (like digital mixing console encoders)
        val totalDots = 13
        val dotRadius = (1.15f * density).coerceAtLeast(1.2f)
        for (i in 0 until totalDots) {
            val dotNorm = i.toFloat() / (totalDots - 1).toFloat()
            val angleDeg = 135f + dotNorm * 270f
            val rad = Math.toRadians(angleDeg.toDouble())
            val dx = cx + ledRingRadius * cos(rad).toFloat()
            val dy = cy + ledRingRadius * sin(rad).toFloat()

            val isLit = if (isBipolar) {
                val mid = 0.5f
                if (norm >= mid) (dotNorm in mid..norm + 0.02f) else (dotNorm in (norm - 0.02f)..mid)
            } else {
                dotNorm <= norm + 0.02f
            }
            canvas.drawCircle(dx, dy, dotRadius, if (isLit) ledActivePaint else ledDimPaint)
        }

        // Inner Arc Track
        canvas.drawArc(arcRect, 135f, 270f, false, trackPaint)
        if (isBipolar) {
            canvas.drawArc(arcRect, 270f, (norm - 0.5f) * 270f, false, arcActivePaint)
        } else {
            canvas.drawArc(arcRect, 135f, norm * 270f, false, arcActivePaint)
        }

        // Metallic 3D Knurled Knob Body
        val innerR = arcRadius * 0.72f
        bodyPaint.shader = RadialGradient(
            cx - innerR * 0.28f,
            cy - innerR * 0.28f,
            innerR * 1.4f,
            intArrayOf(0xFF3E4554.toInt(), 0xFF1E222B.toInt(), 0xFF13161C.toInt()),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, innerR, bodyPaint)
        canvas.drawCircle(cx, cy, innerR, bodyBorderPaint)

        val angleDeg = 135f + norm * 270f
        val angleRad = Math.toRadians(angleDeg.toDouble())
        val px = cx + (innerR * 0.84f) * cos(angleRad).toFloat()
        val py = cy + (innerR * 0.84f) * sin(angleRad).toFloat()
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
