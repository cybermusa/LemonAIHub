package com.lemonai.hub

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import com.lemonai.hub.databinding.DialogWebBinding

/**
 * A web page over the whole screen. The user is signed in here just as on the pages of the AIs, so
 * pages that an AI made for this user open too. Another browser would only ask for a login.
 */
@SuppressLint("SetJavaScriptEnabled")
class WebScreen(private val activity: Activity, url: String, private val title: String, light: Boolean, userAgent: String, private val host: Host) {
    interface Host {
        /** Lets the page hand files to the app while they are [wanted]. */
        fun watch(web: AwakeWebView, wanted: () -> Boolean)
        fun download(web: WebView, url: String, userAgent: String, disposition: String?, mimeType: String?)
        fun pickFiles(callback: ValueCallback<Array<Uri>>): Boolean
        fun say(text: String)
        fun closed()
    }

    private val dialog = Dialog(activity, R.style.Theme_LimeAI)
    private val v = DialogWebBinding.inflate(activity.layoutInflater)
    private var web: AwakeWebView? = AwakeWebView(activity)
    /** A video that a page shows over the whole screen. */
    private var wide: View? = null
    private var wideEnd: WebChromeClient.CustomViewCallback? = null

    init {
        val wv = web!!
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = userAgent
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(wv, true)
        }
        host.watch(wv) { web === wv && wv.wasTouched }
        wv.setDownloadListener { from, agent, disposition, type, _ -> host.download(wv, from, agent, disposition, type) }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val to = request?.url ?: return true
                if (to.scheme.orEmpty().lowercase() in setOf("http", "https", "about", "blob", "data")) return false
                if (request.isForMainFrame && request.hasGesture() && to.scheme in setOf("mailto", "tel")) outside(to)
                return true
            }

            override fun doUpdateVisitedHistory(view: WebView?, now: String?, isReload: Boolean) = showName(view)
            override fun onPageFinished(view: WebView?, now: String?) = showName(view)

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                host.say("This page needed too much memory and was closed")
                dialog.dismiss()
                return true
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, progress: Int) {
                v.webProgress.progress = progress
                v.webProgress.isInvisible = progress >= 100
            }

            override fun onReceivedTitle(view: WebView?, name: String?) = showName(view)

            override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean =
                callback != null && host.pickFiles(callback)

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null || wide != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                wide = view
                wideEnd = callback
                wv.isVisible = false
                v.webBox.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }

            override fun onHideCustomView() = endWide()
        }
        v.webBox.addView(wv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        v.btnCloseWeb.setOnClickListener { dialog.dismiss() }
        v.btnReloadWeb.setOnClickListener { web?.reload() }
        v.btnOutside.setOnClickListener { outside(Uri.parse(web?.url?.takeIf { it.startsWith("http") } ?: url)) }
        v.tvWebName.text = title.ifEmpty { placeOf(url) }
        v.tvWebPlace.text = placeOf(url)
        dialog.setContentView(v.root)
        @Suppress("DEPRECATION")
        dialog.window?.let { w ->
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            WindowCompat.getInsetsController(w, v.root).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        dialog.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
            val now = web
            when {
                wide != null -> if (event.action == KeyEvent.ACTION_UP) endWide()
                now?.canGoBack() == true -> if (event.action == KeyEvent.ACTION_UP) now.goBack()
                else -> return@setOnKeyListener false
            }
            true
        }
        dialog.setOnDismissListener {
            endWide()
            web?.let {
                web = null
                v.webBox.removeView(it)
                it.destroy()
            }
            host.closed()
        }
        dialog.show()
        wv.loadUrl(url)
    }

    fun close() = dialog.dismiss()

    /** Puts the screen aside and keeps the page as it is. */
    fun hide() = dialog.hide()
    fun show() = dialog.show()

    /** The page, while the screen is open. */
    val page: AwakeWebView? get() = web

    /** Whether the page is still one of [place]. */
    fun holds(place: String) = placeOf(web?.url.orEmpty()).let { it == place || it.endsWith(".$place") }

    /** A picture of what the page shows. */
    fun shot(): android.graphics.Bitmap? {
        val wv = web?.takeIf { it.width > 0 && it.height > 0 } ?: return null
        return try {
            android.graphics.Bitmap.createBitmap(wv.width, wv.height, android.graphics.Bitmap.Config.ARGB_8888).also { wv.draw(android.graphics.Canvas(it)) }
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun endWide() {
        val view = wide ?: return
        wide = null
        v.webBox.removeView(view)
        web?.isVisible = true
        wideEnd?.onCustomViewHidden()
        wideEnd = null
    }

    private fun placeOf(url: String) = Uri.parse(url).host.orEmpty().removePrefix("www.")

    private fun showName(view: WebView?) {
        val now = view?.takeIf { it === web } ?: return
        val place = placeOf(now.url.orEmpty())
        if (place.isNotEmpty()) v.tvWebPlace.text = place
        val name = now.title.orEmpty()
        if (name.isNotBlank() && !name.startsWith("http") && name != "about:blank") v.tvWebName.text = name
    }

    private fun outside(url: Uri) = try {
        activity.startActivity(Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        host.say("No app can open this link")
    }
}
