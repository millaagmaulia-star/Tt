package com.rsp.live.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/**
 * Studio Hardware Vertical Fader (-36 dB to +6 dB) with calibrated dB scale ticks,
 * glowing level groove, and machined fader cap. Double-tap resets to 0.0 dB.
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

    var accentColor: Int = 0xFF4DD0E1.toInt()
        set(value) {
            field = value
            activeSlotPaint.color = value
            capIndicatorPaint.color = value
            invalidate()
        }

    var onValueChanged: ((Float) -> Unit)? = null

    private val slotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF0D0F12.toInt()
        style = Paint.Style.FILL
    }
    private val activeSlotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.FILL
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4A5363.toInt()
        strokeWidth = 2f
    }
    private val unityTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF81C784.toInt()
        strokeWidth = 3f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8892A2.toInt()
        textAlign = Paint.Align.RIGHT
        textSize = resources.displayMetrics.density * 8.5f
    }
    private val capBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2D333F.toInt()
        style = Paint.Style.FILL
    }
    private val capBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF596275.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val capIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        strokeWidth = 3.5f
    }

    private val tempRect = RectF()
    private val scaleMarks = floatArrayOf(6f, 0f, -6f, -12f, -18f, -24f, -36f)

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
        val capHeight = 20f * density
        val capWidth = (w * 0.56f).coerceAtLeast(24f * density)
        val topPad = capHeight * 0.6f
        val bottomPad = capHeight * 0.6f
        val trackHeight = (h - topPad - bottomPad).coerceAtLeast(10f)
        val trackCenterX = w * 0.62f
        val slotWidth = 4f * density

        // Draw dB Scale Ticks & Labels on left of slot
        val tickLeft = trackCenterX - capWidth * 0.48f
        val tickRight = trackCenterX - slotWidth
        for (db in scaleMarks) {
            val norm = (db - minDb) / (maxDb - minDb)
            val y = topPad + (1f - norm) * trackHeight
            val paint = if (db == 0f) unityTickPaint else tickPaint
            canvas.drawLine(tickLeft, y, tickRight, y, paint)
            val txt = if (db > 0f) "+${db.roundToInt()}" else "${db.roundToInt()}"
            canvas.drawText(txt, tickLeft - 2f * density, y + 3f * density, labelPaint)
        }

        // Draw Fader Track Slot
        tempRect.set(
            trackCenterX - slotWidth * 0.5f,
            topPad,
            trackCenterX + slotWidth * 0.5f,
            topPad + trackHeight
        )
        canvas.drawRoundRect(tempRect, slotWidth * 0.5f, slotWidth * 0.5f, slotPaint)

        // Normalized position [0..1]
        val norm = ((currentDb - minDb) / (maxDb - minDb)).coerceIn(0f, 1f)
        val thumbY = topPad + (1f - norm) * trackHeight

        // Active glowing fill below fader thumb
        tempRect.set(
            trackCenterX - slotWidth * 0.5f,
            thumbY,
            trackCenterX + slotWidth * 0.5f,
            topPad + trackHeight
        )
        canvas.drawRoundRect(tempRect, slotWidth * 0.5f, slotWidth * 0.5f, activeSlotPaint)

        // Draw Fader Cap
        val capLeft = trackCenterX - capWidth * 0.5f
        val capRight = trackCenterX + capWidth * 0.5f
        val capTop = thumbY - capHeight * 0.5f
        val capBottom = thumbY + capHeight * 0.5f
        tempRect.set(capLeft, capTop, capRight, capBottom)
        canvas.drawRoundRect(tempRect, 4f * density, 4f * density, capBodyPaint)
        canvas.drawRoundRect(tempRect, 4f * density, 4f * density, capBorderPaint)

        // Center glowing line on cap
        canvas.drawLine(
            capLeft + 3f * density,
            thumbY,
            capRight - 3f * density,
            thumbY,
            capIndicatorPaint
        )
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
