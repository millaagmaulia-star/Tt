package com.rsp.live.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/**
 * Clean Daylight Studio Vertical Fader (-36 dB to +6 dB) with calibrated
 * silk-screened dB scale (+6, 0, -6, -12, -24), recessed track slot,
 * silver aluminum fader cap, and glowing accent center hairline.
 * Double-tap resets to 0.0 dB.
 */
class VerticalFaderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var minDb: Float = -36f
    var maxDb: Float = 6f
    var currentDb: Float = 0f
        set(value) {
            val clamped = value.coerceIn(minDb, maxDb)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    var accentColor: Int = 0xFF2563EB.toInt()
        set(value) {
            field = value
            activeSlotPaint.color = value
            activeSlotPaint.alpha = 225
            capIndicatorPaint.color = value
            unityTickPaint.color = value
            unityLabelPaint.color = value
            invalidate()
        }

    var onValueChanged: ((Float) -> Unit)? = null

    private val wellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF1F5F9.toInt()
        style = Paint.Style.FILL
    }
    private val slotBevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFCBD5E1.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.4f
    }
    private val slotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFCBD5E1.toInt()
        style = Paint.Style.FILL
    }
    private val activeSlotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        alpha = 225
        style = Paint.Style.FILL
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF94A3B8.toInt()
        strokeWidth = 1.6f
    }
    private val unityTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        strokeWidth = 2.6f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF64748B.toInt()
        textAlign = Paint.Align.RIGHT
        textSize = resources.displayMetrics.density * 8f
    }
    private val unityLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        textAlign = Paint.Align.RIGHT
        isFakeBoldText = true
        textSize = resources.displayMetrics.density * 8.5f
    }
    private val capShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x330F172A.toInt()
        style = Paint.Style.FILL
    }
    private val capBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val capBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF94A3B8.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val capRidgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF94A3B8.toInt()
        strokeWidth = 1.2f
    }
    private val capIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        strokeWidth = 2.8f
    }

    private val tempRect = RectF()
    private val scaleMarks = floatArrayOf(6f, 0f, -6f, -12f, -24f)

    private val doubleTapDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                currentDb = 0f
                onValueChanged?.invoke(0f)
                return true
            }
        }
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val isCompactHeight = h < 120f * density
        val capHeight = if (isCompactHeight) 18f * density else 23f * density
        val capWidth = (w * 0.48f).coerceIn(22f * density, 34f * density)
        val topPad = capHeight * 0.6f
        val bottomPad = capHeight * 0.6f
        val trackHeight = (h - topPad - bottomPad).coerceAtLeast(10f)
        val trackCenterX = w * 0.66f
        val slotWidth = 4.6f * density

        // Soft daylight recessed fader well
        tempRect.set(
            trackCenterX - capWidth * 0.44f,
            topPad - 4f * density,
            trackCenterX + capWidth * 0.44f,
            topPad + trackHeight + 4f * density
        )
        canvas.drawRoundRect(tempRect, 6f * density, 6f * density, wellPaint)
        canvas.drawRoundRect(tempRect, 6f * density, 6f * density, slotBevelPaint)

        // Calibrated dB Scale (+6, 0, -6, -12, -24)
        val tickLeft = trackCenterX - capWidth * 0.60f
        val tickRight = trackCenterX - capWidth * 0.47f
        labelPaint.textSize = if (isCompactHeight) 7f * density else 8f * density
        unityLabelPaint.textSize = if (isCompactHeight) 7.5f * density else 8.5f * density
        for (db in scaleMarks) {
            val norm = (db - minDb) / (maxDb - minDb)
            val y = topPad + (1f - norm) * trackHeight
            val isUnity = (db == 0f)
            canvas.drawLine(tickLeft, y, tickRight, y, if (isUnity) unityTickPaint else tickPaint)
            val txt = if (db > 0f) "+${db.roundToInt()}" else "${db.roundToInt()}"
            canvas.drawText(
                txt,
                tickLeft - 2f * density,
                y + 2.8f * density,
                if (isUnity) unityLabelPaint else labelPaint
            )
        }

        // Track slot
        tempRect.set(
            trackCenterX - slotWidth * 0.5f,
            topPad,
            trackCenterX + slotWidth * 0.5f,
            topPad + trackHeight
        )
        canvas.drawRoundRect(tempRect, slotWidth * 0.5f, slotWidth * 0.5f, slotPaint)

        val norm = ((currentDb - minDb) / (maxDb - minDb)).coerceIn(0f, 1f)
        val thumbY = topPad + (1f - norm) * trackHeight

        // Accent fill beneath fader cap
        tempRect.set(
            trackCenterX - slotWidth * 0.5f,
            thumbY,
            trackCenterX + slotWidth * 0.5f,
            topPad + trackHeight
        )
        canvas.drawRoundRect(tempRect, slotWidth * 0.5f, slotWidth * 0.5f, activeSlotPaint)

        // Soft shadow under fader cap
        val capLeft = trackCenterX - capWidth * 0.5f
        val capRight = trackCenterX + capWidth * 0.5f
        val capTop = thumbY - capHeight * 0.5f
        val capBottom = thumbY + capHeight * 0.5f
        tempRect.set(capLeft + 0.5f * density, capTop + 2f * density, capRight + 0.5f * density, capBottom + 2.5f * density)
        canvas.drawRoundRect(tempRect, 5f * density, 5f * density, capShadowPaint)

        // Brushed silver/white studio fader cap
        capBodyPaint.shader = LinearGradient(
            0f, capTop, 0f, capBottom,
            intArrayOf(0xFFFFFFFF.toInt(), 0xFFF1F5F9.toInt(), 0xFFE2E8F0.toInt(), 0xFFFFFFFF.toInt()),
            floatArrayOf(0f, 0.42f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        tempRect.set(capLeft, capTop, capRight, capBottom)
        canvas.drawRoundRect(tempRect, 5f * density, 5f * density, capBodyPaint)
        canvas.drawRoundRect(tempRect, 5f * density, 5f * density, capBorderPaint)

        // Tactile finger grip ridges
        val ridgeOffset = 4.2f * density
        canvas.drawLine(capLeft + 4.5f * density, thumbY - ridgeOffset, capRight - 4.5f * density, thumbY - ridgeOffset, capRidgePaint)
        canvas.drawLine(capLeft + 4.5f * density, thumbY + ridgeOffset, capRight - 4.5f * density, thumbY + ridgeOffset, capRidgePaint)

        // Center accent hairline
        canvas.drawLine(capLeft + 3f * density, thumbY, capRight - 3f * density, thumbY, capIndicatorPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        doubleTapDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                updateFromTouchY(event.y)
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

    private fun updateFromTouchY(y: Float) {
        val density = resources.displayMetrics.density
        val pad = 12f * density
        val usable = (height - pad * 2f).coerceAtLeast(1f)
        val norm = (1f - ((y - pad) / usable)).coerceIn(0f, 1f)
        val db = minDb + norm * (maxDb - minDb)
        currentDb = db
        onValueChanged?.invoke(currentDb)
    }
}
