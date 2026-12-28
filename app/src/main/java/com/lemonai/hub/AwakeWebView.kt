package com.lemonai.hub

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView

/**
 * A page that does not notice when the app leaves the screen while it is working. A page that
 * knows it is hidden gets slow clocks from the browser, and some sites stop to write.
 */
@SuppressLint("ViewConstructor")
class AwakeWebView(context: Context) : WebView(context) {
    private var awake = false
    private var window = View.VISIBLE

    private var touchedAt = -TOUCH_LASTS
    /** A person has just used the page. Making a file can take a moment after the tap. */
    val wasTouched get() = SystemClock.elapsedRealtime() - touchedAt < TOUCH_LASTS

    override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
        touchedAt = SystemClock.elapsedRealtime()
        return super.dispatchTouchEvent(event)
    }

    fun stayAwake(on: Boolean) {
        if (awake == on) return
        awake = on
        onWindowVisibilityChanged(window)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        window = visibility
        super.onWindowVisibilityChanged(if (awake) View.VISIBLE else visibility)
    }

    private companion object {
        const val TOUCH_LASTS = 180_000L
    }
}
