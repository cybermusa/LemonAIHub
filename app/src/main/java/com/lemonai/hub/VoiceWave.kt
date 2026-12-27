package com.lemonai.hub

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat

/** Small bars that run from right to left and grow with the voice. */
class VoiceWave(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ink)
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3.2f * density
    }
    private val levels = ArrayDeque<Float>()

    fun add(level: Float) {
        levels.addLast(level)
        while (levels.size > MOST) levels.removeFirst()
        invalidate()
    }

    fun clear() {
        levels.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val step = 6.4f * density
        val middle = height / 2f
        var x = width - paint.strokeWidth
        var i = levels.size - 1
        while (x > paint.strokeWidth) {
            val level = levels.getOrElse(i) { 0f }
            val half = (1.6f * density + level * (height / 2f - 4 * density)).coerceAtLeast(0f)
            canvas.drawLine(x, middle - half, x, middle + half, paint)
            x -= step
            i--
        }
    }

    private companion object {
        const val MOST = 120
    }
}
