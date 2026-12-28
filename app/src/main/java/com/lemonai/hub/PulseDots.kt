package com.lemonai.hub

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.sin

/** Three dots that glow one after the other while an AI works. */
class PulseDots(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.ink) }

    override fun onDraw(canvas: Canvas) {
        val r = resources.displayMetrics.density * 3.5f
        val at = SystemClock.uptimeMillis() % PERIOD / PERIOD.toFloat()
        for (i in 0..2) {
            paint.alpha = (150 + 105 * sin(2 * PI * (at - i * 0.18f))).toInt().coerceIn(45, 255)
            canvas.drawCircle(r + i * r * 3.4f, height / 2f, r, paint)
        }
        if (isShown) postInvalidateDelayed(80)
    }

    private companion object {
        const val PERIOD = 1200L
    }
}
