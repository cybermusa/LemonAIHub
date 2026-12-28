package com.lemonai.hub

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Three dots that wander around each other while an AI works: now a triangle, now nearly a line. */
class OrbitDrawable(color: Int, private val density: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val again = Runnable { invalidateSelf() }

    override fun draw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val turn = 2 * PI * (now % TURN) / TURN
        val bend = 0.95 * sin(2 * PI * (now % BEND) / BEND)
        val dot = density * 1.9f
        val way = minOf(bounds.width(), bounds.height()) / 2f - dot - density
        for (i in 0..2) {
            val at = turn + i * 2 * PI / 3
            canvas.drawCircle(bounds.exactCenterX() + way * cos(at).toFloat(), bounds.exactCenterY() + way * sin(at + bend).toFloat(), dot, paint)
        }
        if (isVisible) scheduleSelf(again, now + 66)
    }

    override fun getIntrinsicWidth() = (22 * density).toInt()
    override fun getIntrinsicHeight() = (22 * density).toInt()
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val TURN = 2400L
        const val BEND = 5200L
    }
}

/** The dots as a view for layouts. */
class OrbitDots(context: Context, attrs: AttributeSet?) : AppCompatImageView(context, attrs) {
    init {
        setImageDrawable(OrbitDrawable(ContextCompat.getColor(context, R.color.ink), resources.displayMetrics.density))
        scaleType = ScaleType.FIT_XY
    }
}
