package com.rsp.live.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-time 20Hz - 20kHz Biquad Parametric EQ Frequency Response Graph View.
 * Renders the exact magnitude response of the active channel's:
 *  - HPF 80Hz (2nd-order Butterworth)
 *  - Low Shelf (100Hz, -12..+12 dB)
 *  - Mid Peaking (2.5kHz, Q=1.0, -12..+12 dB)
 *  - High Shelf (10kHz, -12..+12 dB)
 * in the selected channel's accent color inside a Clean Daylight frame.
 */
class EqCurveView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var lowDb: Float = 0f
        set(v) {
            field = v
            invalidate()
        }

    var midDb: Float = 0f
        set(v) {
            field = v
            invalidate()
        }

    var highDb: Float = 0f
        set(v) {
            field = v
            invalidate()
        }

    var hpfEnabled: Boolean = false
        set(v) {
            field = v
            invalidate()
        }

    var eqEnabled: Boolean = true
        set(v) {
            field = v
            invalidate()
        }

    var accentColor: Int = 0xFF2563EB.toInt()
        set(c) {
            field = c
            curvePaint.color = c
            nodePaint.color = c
            invalidate()
        }

    private data class BiquadCoeffs(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double
    ) {
        fun magnitudeSq(w: Double): Double {
            val cosW = cos(w)
            val cos2W = cos(2.0 * w)
            val sinW = sin(w)
            val sin2W = sin(2.0 * w)
            val numRe = b0 + b1 * cosW + b2 * cos2W
            val numIm = -(b1 * sinW + b2 * sin2W)
            val denRe = 1.0 + a1 * cosW + a2 * cos2W
            val denIm = -(a1 * sinW + a2 * sin2W)
            val num = numRe * numRe + numIm * numIm
            val den = (denRe * denRe + denIm * denIm).coerceAtLeast(1e-12)
            return num / den
        }
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF8FAFC.toInt()
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE2E8F0.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE2E8F0.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val zeroLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF94A3B8.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.4f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF64748B.toInt()
        textSize = resources.displayMetrics.density * 9f
    }
    private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 2.5f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bypassedCurvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF94A3B8.toInt()
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 2f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.FILL
    }
    private val nodeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 1.8f
    }

    private val rect = RectF()
    private val curvePath = Path()
    private val fillPath = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val d = resources.displayMetrics.density
        val padL = 30f * d
        val padR = 10f * d
        val padT = 12f * d
        val padB = 20f * d
        val graphW = (w - padL - padR).coerceAtLeast(20f)
        val graphH = (h - padT - padB).coerceAtLeast(20f)

        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, 12f * d, 12f * d, bgPaint)
        canvas.drawRoundRect(rect, 12f * d, 12f * d, borderPaint)

        fun freqToX(freq: Double): Float {
            val t = (ln(freq / 20.0) / ln(20000.0 / 20.0)).toFloat().coerceIn(0f, 1f)
            return padL + t * graphW
        }

        fun dbToY(db: Float): Float {
            val norm = ((15f - db) / 30f).coerceIn(0f, 1f)
            return padT + norm * graphH
        }

        // Horizontal dB grid (+12, +6, 0, -6, -12)
        val dbMarks = floatArrayOf(12f, 6f, 0f, -6f, -12f)
        labelPaint.textAlign = Paint.Align.RIGHT
        for (db in dbMarks) {
            val y = dbToY(db)
            canvas.drawLine(padL, y, padL + graphW, y, if (db == 0f) zeroLinePaint else gridPaint)
            val txt = if (db > 0f) "+${db.toInt()}" else "${db.toInt()}"
            canvas.drawText(txt, padL - 5f * d, y + 3f * d, labelPaint)
        }

        // Vertical frequency grid
        val freqMarks = doubleArrayOf(50.0, 100.0, 250.0, 1000.0, 2500.0, 10000.0)
        val freqLabels = arrayOf("50", "100", "250", "1k", "2.5k", "10k")
        labelPaint.textAlign = Paint.Align.CENTER
        for (i in freqMarks.indices) {
            val x = freqToX(freqMarks[i])
            canvas.drawLine(x, padT, x, padT + graphH, gridPaint)
            canvas.drawText(freqLabels[i], x, padT + graphH + 13f * d, labelPaint)
        }

        // Build biquad filters at 48 kHz
        val fs = 48000.0
        val hpf = if (hpfEnabled) makeButterworthHpf(fs, 80.0) else null
        val low = if (eqEnabled) makeLowShelf(fs, 100.0, lowDb.toDouble()) else null
        val mid = if (eqEnabled) makePeaking(fs, 2500.0, 1.0, midDb.toDouble()) else null
        val high = if (eqEnabled) makeHighShelf(fs, 10000.0, highDb.toDouble()) else null

        fun evalDbAt(freq: Double): Float {
            val wRad = 2.0 * PI * freq / fs
            var magSq = 1.0
            if (hpf != null) magSq *= hpf.magnitudeSq(wRad)
            if (low != null) magSq *= low.magnitudeSq(wRad)
            if (mid != null) magSq *= mid.magnitudeSq(wRad)
            if (high != null) magSq *= high.magnitudeSq(wRad)
            return (10.0 * log10(magSq.coerceAtLeast(1e-6))).toFloat().coerceIn(-15f, 15f)
        }

        curvePath.reset()
        fillPath.reset()
        val steps = 96
        val zeroY = dbToY(0f)

        for (i in 0..steps) {
            val frac = i.toDouble() / steps.toDouble()
            val freq = 20.0 * 1000.0.pow(frac)
            val x = padL + frac.toFloat() * graphW
            val y = dbToY(evalDbAt(freq))
            if (i == 0) {
                curvePath.moveTo(x, y)
                fillPath.moveTo(x, zeroY)
                fillPath.lineTo(x, y)
            } else {
                curvePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(padL + graphW, zeroY)
        fillPath.close()

        val activeColor = if (eqEnabled) accentColor else 0xFF94A3B8.toInt()
        val fillTop = Color.argb(if (eqEnabled) 72 else 28, Color.red(activeColor), Color.green(activeColor), Color.blue(activeColor))
        val fillBot = Color.argb(10, Color.red(activeColor), Color.green(activeColor), Color.blue(activeColor))
        fillPaint.shader = LinearGradient(
            0f, padT, 0f, padT + graphH,
            fillTop, fillBot, Shader.TileMode.CLAMP
        )
        canvas.save()
        canvas.clipRect(padL, padT, padL + graphW, padT + graphH)
        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(curvePath, if (eqEnabled) curvePaint else bypassedCurvePaint)
        canvas.restore()

        // Band marker dots at 100Hz, 2.5kHz, 10kHz
        if (eqEnabled) {
            val bandFreqs = doubleArrayOf(100.0, 2500.0, 10000.0)
            for (bf in bandFreqs) {
                val bx = freqToX(bf)
                val by = dbToY(evalDbAt(bf))
                canvas.drawCircle(bx, by, 4.5f * d, nodePaint)
                canvas.drawCircle(bx, by, 4.5f * d, nodeRingPaint)
            }
        }
    }

    private fun makeButterworthHpf(fs: Double, fc: Double): BiquadCoeffs {
        val w0 = 2.0 * PI * fc / fs
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * 0.70710678)
        val a0 = 1.0 + alpha
        return BiquadCoeffs(
            b0 = ((1.0 + cosW0) * 0.5) / a0,
            b1 = (-(1.0 + cosW0)) / a0,
            b2 = ((1.0 + cosW0) * 0.5) / a0,
            a1 = (-2.0 * cosW0) / a0,
            a2 = (1.0 - alpha) / a0
        )
    }

    private fun makeLowShelf(fs: Double, fc: Double, gainDb: Double): BiquadCoeffs {
        val A = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / fs
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / sqrt(2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(A) * alpha
        val a0 = (A + 1.0) + (A - 1.0) * cosW0 + twoSqrtAAlpha
        return BiquadCoeffs(
            b0 = (A * ((A + 1.0) - (A - 1.0) * cosW0 + twoSqrtAAlpha)) / a0,
            b1 = (2.0 * A * ((A - 1.0) - (A + 1.0) * cosW0)) / a0,
            b2 = (A * ((A + 1.0) - (A - 1.0) * cosW0 - twoSqrtAAlpha)) / a0,
            a1 = (-2.0 * ((A - 1.0) + (A + 1.0) * cosW0)) / a0,
            a2 = ((A + 1.0) + (A - 1.0) * cosW0 - twoSqrtAAlpha) / a0
        )
    }

    private fun makePeaking(fs: Double, fc: Double, q: Double, gainDb: Double): BiquadCoeffs {
        val A = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / fs
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)
        val a0 = 1.0 + alpha / A
        return BiquadCoeffs(
            b0 = (1.0 + alpha * A) / a0,
            b1 = (-2.0 * cosW0) / a0,
            b2 = (1.0 - alpha * A) / a0,
            a1 = (-2.0 * cosW0) / a0,
            a2 = (1.0 - alpha / A) / a0
        )
    }

    private fun makeHighShelf(fs: Double, fc: Double, gainDb: Double): BiquadCoeffs {
        val A = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / fs
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / sqrt(2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(A) * alpha
        val a0 = (A + 1.0) - (A - 1.0) * cosW0 + twoSqrtAAlpha
        return BiquadCoeffs(
            b0 = (A * ((A + 1.0) + (A - 1.0) * cosW0 + twoSqrtAAlpha)) / a0,
            b1 = (-2.0 * A * ((A - 1.0) + (A + 1.0) * cosW0)) / a0,
            b2 = (A * ((A + 1.0) + (A - 1.0) * cosW0 - twoSqrtAAlpha)) / a0,
            a1 = (2.0 * ((A - 1.0) - (A + 1.0) * cosW0)) / a0,
            a2 = ((A + 1.0) - (A - 1.0) * cosW0 - twoSqrtAAlpha) / a0
        )
    }
}
