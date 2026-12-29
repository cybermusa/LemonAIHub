package com.lemonai.hub

import android.annotation.SuppressLint
import android.app.Activity
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.lemonai.hub.databinding.DialogPreviewBinding
import org.json.JSONObject
import org.json.JSONTokener

/** Shows the code of an answer over the whole screen: what it makes, and the code itself. */
@SuppressLint("SetJavaScriptEnabled")
class PreviewScreen(
    private val activity: Activity, private val code: MarkdownText.Code, private val others: List<MarkdownText.Code>,
    private val name: String, light: Boolean, private val host: Host
) {
    interface Host {
        /** Lets the page hand files to the app while they are [wanted]. */
        fun watch(web: AwakeWebView, wanted: () -> Boolean)
        fun copy(text: String)
        fun saveCode(name: String, text: String)
        fun shareCode(name: String, text: String)
        fun pickFiles(callback: ValueCallback<Array<Uri>>): Boolean
        fun say(text: String)
        fun closed()
        /** A picture or video of the chat that the page uses by its name. */
        fun fileFor(name: String): Pair<java.io.File, String>?
    }

    private val dialog = ComponentDialog(activity, R.style.Theme_LimeAI)
    private val v = DialogPreviewBinding.inflate(activity.layoutInflater)
    private val kind = Preview.kindOf(code)
    private val isFilm = Film.KIT in code.body
    private var whole = false
    private var web: AwakeWebView? = null
    /** Counts the pictures, so that an old answer of the page is not taken for a new one. */
    private var waiting = 0
    private var making = false
    /** The last part of a picture can arrive after the page has said that it is done. */
    private var madeUntil = 0L

    init {
        v.tvPreviewName.text = name
        v.btnClosePreview.setOnClickListener { dialog.dismiss() }
        v.btnCopyAll.setOnClickListener { host.copy(code.body) }
        v.btnSharePreview.setOnClickListener { host.shareCode(name, code.body) }
        v.btnSaveCode.setOnClickListener { host.saveCode(name, code.body) }
        v.btnReload.setOnClickListener { load() }
        v.btnWholeScreen.setOnClickListener { wholeScreen(true) }
        if (isFilm) v.previewBox.setBackgroundColor(android.graphics.Color.BLACK)
        val back = dialog.onBackPressedDispatcher.addCallback(dialog) { if (whole) wholeScreen(false) else dialog.dismiss() }
        back.isEnabled = true
        v.btnSavePng.setOnClickListener { askWhatToSave() }
        v.tabPreview.setOnClickListener { show(preview = true) }
        v.tabCode.setOnClickListener { show(preview = false) }
        v.previewTabs.isVisible = kind != null
        v.btnSavePng.isVisible = kind != null
        v.tvAllCode.text = if (code.body.length > 200_000) code.body else MarkdownText.highlight(code.body, ContextCompat.getColor(activity, R.color.accent))
        dialog.setContentView(v.root)
        dialog.window?.let { w ->
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            // Twice as many pictures a second look the same here and make the phone hot.
            w.attributes = w.attributes.apply { preferredRefreshRate = 60f }
            WindowCompat.getInsetsController(w, v.root).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        dialog.setOnDismissListener {
            if (whole) wholeScreen(false)
            endWeb()
            host.closed()
        }
        show(preview = kind != null)
        dialog.show()
        if (kind != null) load()
    }

    fun close() = dialog.dismiss()

    /** A video over the whole screen, on its side when it is wide. The back gesture ends it. */
    private fun wholeScreen(on: Boolean) {
        if (whole == on) return
        whole = on
        activity.requestedOrientation = when {
            !on -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            Film.isTall(code.body) -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        listOf(v.previewTop, v.previewTabs, v.previewBottom).forEach { it.isVisible = !on }
        if (on) v.tvPreviewProblem.isVisible = false
        val window = dialog.window ?: return
        v.root.setBackgroundColor(if (on) android.graphics.Color.BLACK else ContextCompat.getColor(activity, R.color.bg))
        WindowCompat.getInsetsController(window, v.root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (on) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun endWeb() {
        waiting++
        val old = web ?: return
        web = null
        v.previewBox.removeView(old)
        old.destroy()
    }

    private fun show(preview: Boolean) {
        v.previewBox.isVisible = preview
        v.codeBox.isVisible = !preview
        // A tap on a video that is over starts it again.
        v.btnReload.isVisible = preview && !isFilm
        v.btnWholeScreen.isVisible = preview && isFilm
        listOf(v.tabPreview to preview, v.tabCode to !preview).forEach { (tab, on) ->
            tab.setBackgroundResource(if (on) R.drawable.bg_segment_on else 0)
            tab.setTextColor(ContextCompat.getColor(activity, if (on) R.color.ink else R.color.muted))
            tab.isSelected = on
        }
    }

    private fun load() {
        endWeb()
        v.tvPreviewProblem.isVisible = false
        v.btnSavePng.text = SAVE_PNG
        v.btnSavePng.isEnabled = true
        making = false
        val wv = AwakeWebView(activity)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            if (isFilm) textZoom = 100
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        if (isFilm) {
            // A video fits the screen, so there is nothing to scroll.
            wv.isVerticalScrollBarEnabled = false
            wv.isHorizontalScrollBarEnabled = false
        }
        host.watch(wv) { web === wv && (wv.wasTouched || making || SystemClock.elapsedRealtime() < madeUntil) }
        wv.webViewClient = object : WebViewClient() {
            /** Links open in the browser, and only when a person taps them. */
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url ?: return true
                if (!request.isForMainFrame) return false
                if (request.hasGesture() && url.scheme in setOf("https", "http", "mailto", "tel") && url.host != "preview.invalid") try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (_: ActivityNotFoundException) {
                    host.say("No app can open this link")
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): android.webkit.WebResourceResponse? {
                val url = request?.url ?: return null
                if (url.host != "preview.invalid") return null
                val (file, type) = host.fileFor(url.lastPathSegment ?: return null) ?: return null
                return try {
                    android.webkit.WebResourceResponse(type, null, 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), file.inputStream())
                } catch (_: java.io.IOException) {
                    null
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                endWeb()
                showProblem("This page needed too much memory and was stopped. Tap Start again to try once more.")
                return true
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage?): Boolean {
                if (message?.messageLevel() == ConsoleMessage.MessageLevel.ERROR && web === wv) showProblem(message.message().orEmpty())
                return true
            }

            override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean =
                callback != null && host.pickFiles(callback)
        }
        web = wv
        v.previewBox.addView(wv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        wv.loadDataWithBaseURL(Preview.ADDRESS, Preview.page(code, others), "text/html", "utf-8", null)
    }

    private fun showProblem(text: String) {
        if (text.isBlank()) return
        v.tvPreviewProblem.text = activity.getString(R.string.preview_problem, text.removePrefix("Uncaught ").take(300))
        v.tvPreviewProblem.isVisible = true
    }

    private fun askWhatToSave() {
        show(preview = true)
        snap(null) { answer ->
            val design = answer.optString("design")
            if (design.isEmpty()) return@snap save(whole = true)
            MaterialAlertDialogBuilder(activity)
                .setTitle("Save as PNG")
                .setItems(arrayOf("Only the design ($design)", "The whole page")) { _, which -> save(whole = which == 1) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun save(whole: Boolean) = snap(whole) {}

    /** Runs the script that makes the picture. The PNG itself comes to the app like every file of a page. */
    private fun snap(whole: Boolean?, then: (JSONObject) -> Unit) {
        val wv = web ?: return
        val mine = ++waiting
        v.btnSavePng.isEnabled = false
        making = whole != null
        if (whole != null) v.btnSavePng.text = activity.getString(R.string.making_png)
        fun end(problem: Boolean) {
            if (making) madeUntil = SystemClock.elapsedRealtime() + 10_000
            making = false
            v.btnSavePng.isEnabled = true
            v.btnSavePng.text = SAVE_PNG
            if (problem) host.say("This page could not be made into a picture. Take a screenshot instead.")
        }
        wv.evaluateJavascript("window.__limeSnap = null;" + JsOrchestratorEngine.buildSnapJs(whole, name.substringBeforeLast('.') + ".png"), null)
        fun look(tries: Int) {
            wv.postDelayed({
                if (mine != waiting || web !== wv) return@postDelayed
                wv.evaluateJavascript("window.__limeSnap") { raw ->
                    if (mine != waiting || web !== wv) return@evaluateJavascript
                    val answer = try {
                        (JSONTokener(raw ?: "null").nextValue() as? String)?.let(::JSONObject)
                    } catch (_: org.json.JSONException) {
                        null
                    }
                    when {
                        answer?.optString("state") == "OK" -> {
                            end(problem = false)
                            then(answer)
                        }
                        answer != null || tries > 200 -> end(problem = true)
                        else -> look(tries + 1)
                    }
                }
            }, 250)
        }
        look(0)
    }

    private companion object {
        const val SAVE_PNG = "Save as PNG"
    }
}
