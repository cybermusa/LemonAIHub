package com.lemonai.hub

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebView

/**
 * A page that does not notice when the app leaves the screen while it is working. A page that
 * knows it is hidden gets slow clocks from the browser, and some sites stop to write.
 */
@SuppressLint("ViewConstructor")
class AwakeWebView(context: Context) : WebView(context) {
    private var awake = false
    private var window = View.VISIBLE

    /** For a page that nobody types into: no keyboard opens for it. */
    var noKeyboard = false

    override fun onCreateInputConnection(outAttrs: android.view.inputmethod.EditorInfo): android.view.inputmethod.InputConnection? =
        if (noKeyboard) null else super.onCreateInputConnection(outAttrs)

    private var touchedAt = -TOUCH_LASTS
    /** A person has just used the page. Making a file can take a moment after the tap. */
    val wasTouched get() = SystemClock.elapsedRealtime() - touchedAt < TOUCH_LASTS

    override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
        touchedAt = SystemClock.elapsedRealtime()
        return super.dispatchTouchEvent(event)
    }

    /** Taps like a finger. [x] and [y] are parts of the width and the height. */
    fun tapAt(x: Double, y: Double) {
        val at = SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to at, MotionEvent.ACTION_UP to at + 60)) {
            val event = MotionEvent.obtain(at, time, action, (x * width).toFloat(), (y * height).toFloat(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            dispatchTouchEvent(event)
            event.recycle()
        }
    }

    fun stayAwake(on: Boolean) {
        if (awake == on) return
        awake = on
        onWindowVisibilityChanged(window)
        use()
    }

    // ---- A page behind the chat would be drawn up to 120 times a second and keep the phone warm.

    /** The app's own screens are over the page. */
    var isCovered: () -> Boolean = { false }
    /** Nobody needs the page now. */
    var mayRest: () -> Boolean = { false }
    var isResting = false
        private set
    private var drawnAt = 0L
    private var drawsSoon = false

    private val drawNow = Runnable {
        drawsSoon = false
        drawnAt = SystemClock.uptimeMillis()
        super.postInvalidateOnAnimation()
    }

    private val rest = object : Runnable {
        override fun run() {
            if (awake) return
            if (!mayRest()) {
                postDelayed(this, REST_AFTER)
                return
            }
            isResting = true
            onPause()
            visibility = INVISIBLE
        }
    }

    /** Wakes the page up. It rests again when it was not used for a while. */
    fun use() {
        if (isResting) {
            isResting = false
            visibility = VISIBLE
            onResume()
        }
        removeCallbacks(rest)
        if (!awake) postDelayed(rest, REST_AFTER)
    }

    /** Sites need a picture now and then to go on, so a covered page still gets a few each second. */
    private fun drawsLater(): Boolean {
        // The first calls come before this object is complete.
        @Suppress("UNNECESSARY_SAFE_CALL", "USELESS_ELVIS")
        if (!(isCovered?.invoke() ?: false)) return false
        val wait = drawnAt + COVERED_FRAME - SystemClock.uptimeMillis()
        if (!drawsSoon && wait <= 0) {
            drawnAt = SystemClock.uptimeMillis()
            return false
        }
        if (!drawsSoon) {
            drawsSoon = true
            postDelayed(drawNow, wait)
        }
        return true
    }

    override fun invalidate() {
        if (!drawsLater()) super.invalidate()
    }

    override fun postInvalidateOnAnimation() {
        if (!drawsLater()) super.postInvalidateOnAnimation()
    }

    override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
        use()
        super.evaluateJavascript(script, resultCallback)
    }

    override fun loadUrl(url: String) {
        use()
        super.loadUrl(url)
    }

    override fun reload() {
        use()
        super.reload()
    }

    override fun destroy() {
        awake = true
        removeCallbacks(rest)
        removeCallbacks(drawNow)
        super.destroy()
    }

    override fun bringToFront() {
        super.bringToFront()
        use()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        window = visibility
        super.onWindowVisibilityChanged(if (awake) View.VISIBLE else visibility)
    }

    private companion object {
        const val TOUCH_LASTS = 180_000L
        const val REST_AFTER = 25_000L
        const val COVERED_FRAME = 250L
    }
}
