package com.anowar.syncmusic.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.min
import kotlin.math.sin

/** Pulsing radar rings shown while searching for / waiting for people. */
class RadarView(context: Context) : View(context) {
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
        color = Theme.ACCENT
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Theme.ACCENT }
    private var phase = 0f
    private var animator: ValueAnimator? = null
    var searching: Boolean = true
        set(value) { field = value; if (value) startAnim() else stopAnim(); invalidate() }

    private fun startAnim() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1800
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { phase = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    private fun stopAnim() { animator?.cancel(); animator = null }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (searching) startAnim() }
    override fun onDetachedFromWindow() { stopAnim(); super.onDetachedFromWindow() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = (110 * resources.displayMetrics.density).toInt()
        setMeasuredDimension(s, s)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f; val cy = height / 2f
        val maxR = min(cx, cy) - ringPaint.strokeWidth
        for (i in 0 until 3) {
            val p = (phase + i / 3f) % 1f
            ringPaint.alpha = ((1f - p) * 200).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, maxR * p, ringPaint)
        }
        dotPaint.alpha = 255
        canvas.drawCircle(cx, cy, 7f * resources.displayMetrics.density, dotPaint)
    }
}

/** Animated equalizer bars shown while music is playing. */
class EqualizerView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Theme.ACCENT }
    private var phase = 0f
    private var animator: ValueAnimator? = null
    var playing: Boolean = false
        set(value) { field = value; if (value) startAnim() else { stopAnim(); invalidate() } }

    private fun startAnim() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
            duration = 900
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            // ~12fps is plenty for bars; full-rate invalidate stole CPU
            // from audio decoding on low-end phones.
            var lastDraw = 0L
            addUpdateListener {
                phase = it.animatedValue as Float
                val now = System.currentTimeMillis()
                if (now - lastDraw >= 80) { lastDraw = now; invalidate() }
            }
            start()
        }
    }
    private fun stopAnim() { animator?.cancel(); animator = null }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (playing) startAnim() }
    override fun onDetachedFromWindow() { stopAnim(); super.onDetachedFromWindow() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).takeIf { it > 0 }
            ?: (200 * resources.displayMetrics.density).toInt()
        setMeasuredDimension(w, (44 * resources.displayMetrics.density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bars = 24
        val gap = width.toFloat() / bars
        val barW = gap * 0.55f
        val d = resources.displayMetrics.density
        for (i in 0 until bars) {
            val amp = if (playing)
                0.25f + 0.75f * kotlin.math.abs(sin(phase + i * 0.55f)).toFloat()
            else 0.12f
            val h = height * amp
            val x = i * gap + (gap - barW) / 2
            paint.alpha = if (playing) 255 else 90
            canvas.drawRoundRect(x, height - h, x + barW, height.toFloat(), 3f * d, 3f * d, paint)
        }
    }
}
