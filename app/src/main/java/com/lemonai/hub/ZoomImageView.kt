package com.lemonai.hub

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/** A picture over the whole screen: two fingers or a double tap bring it closer, one finger moves it. */
class ZoomImageView(context: Context, attrs: AttributeSet?) : AppCompatImageView(context, attrs) {
    private val shown = Matrix()
    private var fit = 1f
    /** 1 is the whole picture. */
    var zoom = 1f
        private set

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomTo(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    })
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent) = performClick()
        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomTo(if (zoom > 1.2f) 1f else 2.5f, e.x, e.y)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            shown.postTranslate(-dx, -dy)
            settle()
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        whole()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = whole()

    private fun whole() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0) return
        fit = minOf(width.toFloat() / d.intrinsicWidth, height.toFloat() / d.intrinsicHeight)
        zoom = 1f
        shown.setScale(fit, fit)
        settle()
    }

    fun zoomTo(value: Float, x: Float, y: Float) {
        // At least so far that every point of the picture can be seen.
        val next = value.coerceIn(1f, maxOf(5f, 2f / fit))
        shown.postScale(next / zoom, next / zoom, x, y)
        zoom = next
        settle()
    }

    /** No empty stripe at the side of a picture that is bigger than the screen, and a small one in the middle. */
    private fun settle() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat()).also(shown::mapRect)
        fun move(from: Float, to: Float, room: Int) = when {
            to - from <= room -> (room - to - from) / 2
            from > 0 -> -from
            to < room -> room - to
            else -> 0f
        }
        shown.postTranslate(move(r.left, r.right, width), move(r.top, r.bottom, height))
        imageMatrix = shown
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        if (!pinch.isInProgress) taps.onTouchEvent(event)
        return true
    }
}
