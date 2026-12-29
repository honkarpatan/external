package com.xhln.host

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.util.AttributeSet
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Cornerless organic amoeba blob container for the server status & Start/Stop action.
 * Smoothly morphs with gentle harmonic waves while the server is running and rests calmly when stopped.
 */
class AmoebaStatusView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val outerPath = Path()
    private val mainPath = Path()
    private val innerPath = Path()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val outerAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
    }

    private val samples = Array(14) { PointF() }
    private var phase = 0f
    private var isRunning = false
    private var animator: ValueAnimator? = null

    init {
        setWillNotDraw(false)
        applyColors()
    }

    fun setRunning(running: Boolean) {
        if (this.isRunning == running) return
        this.isRunning = running
        applyColors()
        if (running) {
            startMorph()
        } else {
            stopMorph()
        }
        invalidate()
    }

    private fun applyColors() {
        val fillColor = ContextCompat.getColor(
            context,
            if (isRunning) R.color.amoeba_running_fill else R.color.amoeba_stopped_fill
        )
        val ringColor = ContextCompat.getColor(
            context,
            if (isRunning) R.color.amoeba_running_ring else R.color.amoeba_stopped_ring
        )
        fillPaint.color = fillColor
        outerAuraPaint.color = (fillColor and 0x00FFFFFF) or 0x55000000
        strokePaint.color = (ringColor and 0x00FFFFFF) or if (isRunning) 0x99000000.toInt() else 0x44000000
    }

    private fun startMorph() {
        if (animator != null || !isAttachedToWindow) return
        animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = 9000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                phase = va.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopMorph() {
        animator?.cancel()
        animator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isRunning) startMorph()
    }

    override fun onDetachedFromWindow() {
        stopMorph()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) {
            super.onDraw(canvas)
            return
        }

        val cx = w / 2f
        val cy = h / 2f
        val rx = w * 0.39f
        val ry = h * 0.38f

        buildBlobPath(outerPath, cx, cy, rx * 1.07f, ry * 1.07f, phase * 1.0f + 0.8f, 0.07f)
        buildBlobPath(mainPath, cx, cy, rx, ry, phase, 0.065f)
        buildBlobPath(innerPath, cx, cy, rx * 0.94f, ry * 0.93f, -phase * 0.7f + 1.4f, 0.045f)

        canvas.drawPath(outerPath, outerAuraPaint)
        canvas.drawPath(mainPath, fillPaint)
        canvas.drawPath(innerPath, strokePaint)

        super.onDraw(canvas)
    }

    /**
     * Generates a strictly smooth, cornerless closed organic curve using midpoint quadratic Bezier interpolation.
     */
    private fun buildBlobPath(
        out: Path,
        cx: Float,
        cy: Float,
        baseRx: Float,
        baseRy: Float,
        t: Float,
        amp: Float
    ) {
        val n = samples.size
        val step = (2.0 * PI / n).toFloat()
        for (i in 0 until n) {
            val angle = i * step
            // Harmonic asymmetry so it clearly reads as a playful organic amoeba (zero straight edges or corners)
            val wave =
                amp * sin(3f * angle + t).toFloat() +
                    (amp * 0.62f) * cos(5f * angle - t * 1.2f + 0.9f).toFloat() +
                    (amp * 0.48f) * sin(2f * angle + t * 0.6f + 0.35f).toFloat()
            val scale = 1f + wave
            samples[i].set(
                cx + baseRx * scale * cos(angle).toFloat(),
                cy + baseRy * scale * sin(angle).toFloat()
            )
        }

        out.reset()
        val last = samples[n - 1]
        val first = samples[0]
        var startMidX = (last.x + first.x) / 2f
        var startMidY = (last.y + first.y) / 2f
        out.moveTo(startMidX, startMidY)

        for (i in 0 until n) {
            val curr = samples[i]
            val next = samples[(i + 1) % n]
            val midX = (curr.x + next.x) / 2f
            val midY = (curr.y + next.y) / 2f
            out.quadTo(curr.x, curr.y, midX, midY)
        }
        out.close()
    }
}
