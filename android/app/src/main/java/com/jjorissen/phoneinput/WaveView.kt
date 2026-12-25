package com.jjorissen.phoneinput

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** A scrolling sound wave, newest on the right. Silence shows as dots. */
class WaveView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3.5f * density
    }
    private val quiet = context.getColor(R.color.dim)
    private val loud = context.getColor(R.color.text)
    private val history = ArrayDeque<Float>()

    /** Current loudness from 0 to 1. */
    var level = 0f

    var running = false
        set(on) {
            if (field == on) return
            field = on
            removeCallbacks(tick)
            if (on) {
                history.clear()
                level = 0f
                post(tick)
            }
        }

    private val tick = object : Runnable {
        override fun run() {
            push(level)
            level *= 0.7f // Fades if the recognizer stops reporting.
            postDelayed(this, 60)
        }
    }

    fun push(value: Float) {
        history.addLast(value.coerceIn(0f, 1f))
        while (history.size > MAX) history.removeFirst()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val step = 6.5f * density
        val middle = height / 2f
        val tallest = height * 0.32f
        var x = width - bar.strokeWidth
        var i = history.size - 1
        while (x >= bar.strokeWidth) {
            val v = if (i >= 0) history[i] else 0f
            val half = if (v < 0.08f) 0.01f else tallest * v
            bar.color = if (v < 0.08f) quiet else loud
            canvas.drawLine(x, middle - half, x, middle + half, bar)
            x -= step
            i--
        }
    }

    private companion object {
        const val MAX = 200
    }
}
