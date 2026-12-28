package com.lemonai.hub

import android.annotation.SuppressLint
import android.content.Context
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

    fun stayAwake(on: Boolean) {
        if (awake == on) return
        awake = on
        onWindowVisibilityChanged(window)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        window = visibility
        super.onWindowVisibilityChanged(if (awake) View.VISIBLE else visibility)
    }
}
