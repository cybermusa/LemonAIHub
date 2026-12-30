package com.lemonai.hub

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * A page that works behind the chat. It has the size of the screen, so that it looks as it would in
 * front, but nothing of it is seen, no keyboard opens for it, and only the app touches it.
 */
@SuppressLint("SetJavaScriptEnabled")
class BackPage(activity: Activity, private val holder: ViewGroup, url: String, userAgent: String, val tag: String, desktop: Set<String> = emptySet()) {

    /** The file that the page gets when it asks for one. */
    var file: Uri? = null
    var given = false
        private set
    /** Files to hand over by their names, for a page that asks for more than one. */
    var files: Map<String, Uri> = emptyMap()

    fun hand(what: String) {
        file = files[what] ?: return
        given = false
    }

    var web: AwakeWebView? = AwakeWebView(activity)
        private set
    val open get() = web != null

    /** Fingers on the screen are not meant for this page. The app's own taps go to the page itself. */
    private class Untouched(context: Context) : FrameLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent?) = false
    }

    private val box = Untouched(activity)

    init {
        val wv = web!!
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            loadWithOverviewMode = true
            useWideViewPort = true
            // A page that zooms into the box it writes in is hard to press and to show.
            setSupportZoom(false)
            builtInZoomControls = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = userAgent
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(wv, true)
        }
        if (desktop.isNotEmpty()) DesktopMode.use(wv, activity, desktop)
        wv.noKeyboard = true
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                request?.url?.scheme.orEmpty().lowercase() !in setOf("http", "https", "about", "blob", "data")

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                close()
                return true
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean {
                val give = file ?: return false
                if (callback == null) return false
                file = null
                given = true
                callback.onReceiveValue(arrayOf(give))
                return true
            }
        }
        // Not quite zero: a page that is not drawn at all stands still.
        box.alpha = 0.01f
        box.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        box.addView(wv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        holder.addView(box, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wv.stayAwake(true)
        wv.loadUrl(url)
    }

    /** A picture of what the page shows. */
    fun shot(): Bitmap? {
        val wv = web?.takeIf { it.width > 0 && it.height > 0 } ?: return null
        return try {
            Bitmap.createBitmap(wv.width, wv.height, Bitmap.Config.ARGB_8888).also {
                // Without the shift, the picture shows the top of the page and not what is in view.
                wv.draw(Canvas(it).apply { translate(-wv.scrollX.toFloat(), -wv.scrollY.toFloat()) })
            }
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    fun close() {
        val wv = web ?: return
        web = null
        box.removeView(wv)
        holder.removeView(box)
        wv.stayAwake(false)
        wv.destroy()
    }
}
