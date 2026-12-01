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
 * Pro Console Hardware Vertical Fader (-36 dB to +6 dB) modeled after
 * Allen & Heath / Midas motorized faders: recessed dust-shielded slot,
 * calibrated silk-screened dB scale, metallic gradient concave fader cap
 * with grip ridges, and glowing center hairline. Double-tap resets to 0.0 dB.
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

    private val wellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF0B0D10.toInt()
        style = Paint.Style.FILL
    }
    private val slotBevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF282E3A.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val slotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF040507.toInt()
        style = Paint.Style.FILL
    }
    private val activeSlotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        alpha = 185
        style = Paint.Style.FILL
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF566073.toInt()
        strokeWidth = 1.8f
    }
    private val unityTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF81C784.toInt()
        strokeWidth = 3f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF939DAE.toInt()
        textAlign = Paint.Align.RIGHT
        textSize = resources.displayMetrics.density * 8f
    }
    private val unityLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF81C784.toInt()
        textAlign = Paint.Align.RIGHT
        isFakeBoldText = true
        textSize = resources.displayMetrics.density * 8.5f
    }
    private val capShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99000000.toInt()
        style = Paint.Style.FILL
    }
    private val capBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val capBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6B7487.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
    }
    private val capRidgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF171A21.toInt()
        strokeWidth = 1.4f
    }
    private val capIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        strokeWidth = 3f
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
        val isCompactHeight = h < 130f * density
        val capHeight = if (isCompactHeight) 17f * density else 22f * density
        val capWidth = (w * 0.44f).coerceIn(20f * density, 30f * density)
        val topPad = capHeight * 0.58f
        val bottomPad = capHeight * 0.58f
        val trackHeight = (h - topPad - bottomPad).coerceAtLeast(10f)
        val trackCenterX = w * 0.68f
        val slotWidth = 4.2f * density

        // Recessed hardware fader track bay
        tempRect.set(
            trackCenterX - capWidth * 0.44f,
            topPad - 4f * density,
            trackCenterX + capWidth * 0.44f,
            topPad + trackHeight + 4f * density
        )
        canvas.drawRoundRect(tempRect, 4f * density, 4f * density, wellPaint)
        canvas.drawRoundRect(tempRect, 4f * density, 4f * density, slotBevelPaint)

        // Silk-screened dB Scale Ticks & Labels cleanly separated on left
        val tickLeft = trackCenterX - capWidth * 0.62f
        val tickRight = trackCenterX - capWidth * 0.48f
        labelPaint.textSize = if (isCompactHeight) 6.5f * density else 7.8f * density
        unityLabelPaint.textSize = if (isCompactHeight) 7f * density else 8.2f * density
        for (db in scaleMarks) {
            if (isCompactHeight && (db == -6f || db == -18f)) continue
            val norm = (db - minDb) / (maxDb - minDb)
            val y = topPad + (1f - norm) * trackHeight
            val isUnity = (db == 0f)
            canvas.drawLine(tickLeft, y, tickRight, y, if (isUnity) unityTickPaint else tickPaint)
            val txt = when {
                db <= minDb -> "-∞"
                db > 0f -> "+${db.roundToInt()}"
                else -> "${db.roundToInt()}"
            }
            canvas.drawText(
                txt,
                tickLeft - 2f * density,
                y + 2.5f * density,
                if (isUnity) unityLabelPaint else labelPaint
            )
        }

        // Dust-shielded dark slot
        tempRect.set(
            trackCenterX - slotWidth * 0.5f,
            topPad,
            trackCenterX + slotWidth * 0.5f,
            topPad + trackHeight
        )
        canvas.drawRoundRect(tempRect, slotWidth * 0.5f, slotWidth * 0.5f, slotPaint)

        val norm = ((currentDb - minDb) / (maxDb - minDb)).coerceIn(0f, 1f)
        val thumbY = topPad + (1f - norm) * trackHeight

        // Glowing fill beneath fader cap
        tempRect.set(
            trackCenterX - slotWidth * 0.45f,
            thumbY,
            trackCenterX + slotWidth * 0.45f,
            topPad + trackHeight
        )
        canvas.drawRoundRect(tempRect, slotWidth * 0.45f, slotWidth * 0.45f, activeSlotPaint)

        // Drop shadow under fader cap
        val capLeft = trackCenterX - capWidth * 0.5f
        val capRight = trackCenterX + capWidth * 0.5f
        val capTop = thumbY - capHeight * 0.5f
        val capBottom = thumbY + capHeight * 0.5f
        tempRect.set(capLeft + 1f * density, capTop + 2.5f * density, capRight + 1f * density, capBottom + 3f * density)
        canvas.drawRoundRect(tempRect, 3.5f * density, 3.5f * density, capShadowPaint)

        // Sculpted metallic concave gradient fader cap
        capBodyPaint.shader = LinearGradient(
            0f, capTop, 0f, capBottom,
            intArrayOf(0xFF474F5E.toInt(), 0xFF282D37.toInt(), 0xFF1F232C.toInt(), 0xFF3A4150.toInt()),
            floatArrayOf(0f, 0.42f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        tempRect.set(capLeft, capTop, capRight, capBottom)
        canvas.drawRoundRect(tempRect, 3.5f * density, 3.5f * density, capBodyPaint)
        canvas.drawRoundRect(tempRect, 3.5f * density, 3.5f * density, capBorderPaint)

        // Tactile finger grip ridges above & below center hairline
        val ridgeOffset = 4.2f * density
        canvas.drawLine(capLeft + 4f * density, thumbY - ridgeOffset, capRight - 4f * density, thumbY - ridgeOffset, capRidgePaint)
        canvas.drawLine(capLeft + 4f * density, thumbY + ridgeOffset, capRight - 4f * density, thumbY + ridgeOffset, capRidgePaint)

        // Luminous center fader hairline
        canvas.drawLine(capLeft + 2.5f * density, thumbY, capRight - 2.5f * density, thumbY, capIndicatorPaint)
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
