package com.lemonai.hub

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.util.Locale

/** Runs the page of a video behind the chat, looks for mistakes and takes pictures of its scenes. */
class Screening(private val activity: Activity, private val box: ViewGroup, private val files: Map<String, File>) {

    class Result(val problems: List<String>, val sheets: List<File>)

    private class Shot(val picture: Bitmap, val label: String)

    /**
     * Pictures go into [folder] when it is given, those of the scenes in [only] or of all.
     * Returns null when the page does not run at all or has no moments to show.
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun run(page: String, folder: File? = null, only: Set<String> = emptySet()): Result? {
        val mistakes = linkedSetOf<String>()
        var gone = false
        val wv = AwakeWebView(activity)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            // The size of the letters is part of the picture.
            textZoom = 100
            offscreenPreRaster = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? = beside(request, files)
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                gone = true
                return true
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage?): Boolean {
                if (message?.messageLevel() == ConsoleMessage.MessageLevel.ERROR && mistakes.size < 8) mistakes += message.message().orEmpty().take(300)
                return true
            }
        }
        try {
            box.addView(wv, 0, FrameLayout.LayoutParams(LONG, SHORT))
            wv.stayAwake(true)
            wv.loadDataWithBaseURL(Preview.ADDRESS, page, "text/html", "utf-8", null)
            withTimeoutOrNull(LOADING) {
                while (!gone && ask(wv, READY)?.optBoolean("ready") != true) delay(250)
            } ?: return null
            if (gone) return null
            val report = ask(wv, REPORT) ?: return null
            // The kit reports its mistakes itself.
            val problems = if (report.optBoolean("kit")) report.strings("problems").map { withLine(it, page) } else mistakes.toList()
            if (folder == null) return Result(problems, emptyList())
            val tall = report.optInt("height") > report.optInt("width")
            if (tall) {
                wv.layoutParams = FrameLayout.LayoutParams(SHORT, LONG)
                delay(400)
            }
            val shots = shoot(wv, report, only, if (tall) SHORT else LONG, if (tall) LONG else SHORT) { gone }
            return Result(problems, withContext(Dispatchers.IO) { sheets(shots, tall, folder) })
        } finally {
            box.removeView(wv)
            wv.destroy()
        }
    }

    private suspend fun shoot(wv: WebView, report: JSONObject, only: Set<String>, width: Int, height: Int, gone: () -> Boolean): List<Shot> {
        val scenes = report.optJSONArray("scenes")
        fun sceneAt(t: Double) = (0 until (scenes?.length() ?: 0)).map { scenes!!.getJSONObject(it) }.lastOrNull { it.optDouble("start") <= t }?.optString("name").orEmpty()
        val times = report.optJSONArray("shots")?.let { a -> (0 until a.length()).map { a.optDouble(it) } }.orEmpty().filter { only.isEmpty() || sceneAt(it) in only }
        // With very many scenes the later picture of each, on which everything has arrived, is enough.
        val chosen = if (times.size > MOST) times.filterIndexed { i, _ -> i % 2 == 1 }.take(MOST) else times
        val out = mutableListOf<Shot>()
        for (t in chosen) {
            if (gone()) return emptyList()
            ask(wv, "(() => { try { window.renderAt($t); } catch (e) {} return '{}'; })()")
            drawn(wv)
            val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            wv.draw(Canvas(picture))
            out += Shot(picture, listOf(sceneAt(t), String.format(Locale.US, "%.1f s", t)).filter { it.isNotEmpty() }.joinToString(", "))
        }
        // A page that was not drawn gives the same empty picture each time, and that would only mislead.
        return if (out.size > 1 && out.drop(1).all { it.picture.sameAs(out[0].picture) } || out.size == 1 && isEmpty(out[0].picture)) emptyList() else out
    }

    private fun isEmpty(b: Bitmap): Boolean {
        val first = b.getPixel(0, 0)
        return (0 until 400).all { b.getPixel((it % 20) * (b.width - 1) / 19, (it / 20) * (b.height - 1) / 19) == first }
    }

    /** Waits until the newest state of the page would be drawn. */
    private suspend fun drawn(wv: WebView) {
        val done = CompletableDeferred<Unit>()
        wv.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                done.complete(Unit)
            }
        })
        withTimeoutOrNull(1_500) { done.await() }
        delay(40)
    }

    private fun sheets(shots: List<Shot>, tall: Boolean, folder: File): List<File> {
        val across = if (tall) 4 else 2
        val down = if (tall) 2 else 3
        val w = if (tall) 380 else 780
        val h = if (tall) 676 else 439
        val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f; color = Color.WHITE }
        val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
        folder.mkdirs()
        return shots.chunked(across * down).mapIndexed { n, part ->
            val rows = (part.size + across - 1) / across
            val sheet = Bitmap.createBitmap(across * w, rows * (h + LABEL), Bitmap.Config.ARGB_8888)
            val c = Canvas(sheet)
            c.drawColor(0xFF33363D.toInt())
            part.forEachIndexed { i, shot ->
                val x = i % across * w
                val y = i / across * (h + LABEL)
                c.drawText(shot.label, x + 10f, y + 29f, words)
                c.drawBitmap(shot.picture, null, Rect(x + 3, y + LABEL, x + w - 3, y + LABEL + h - 3), smooth)
            }
            File(folder, "scenes-${n + 1}.jpg").also { f -> f.outputStream().use { sheet.compress(Bitmap.CompressFormat.JPEG, 88, it) } }
        }
    }

    private suspend fun ask(wv: WebView, script: String): JSONObject? {
        val answer = CompletableDeferred<String?>()
        wv.evaluateJavascript(script) { answer.complete(it) }
        return try {
            (JSONTokener(withTimeoutOrNull(10_000) { answer.await() } ?: return null).nextValue() as? String)?.let(::JSONObject)
        } catch (_: JSONException) {
            null
        }
    }

    /** The AI does not know the lines of the page, so it gets to read the one with the mistake. */
    private fun withLine(problem: String, page: String): String {
        val n = Regex("\\(line (\\d+)\\)$").find(problem) ?: return problem
        val line = page.lines().getOrNull(n.groupValues[1].toInt() - 1)?.trim().orEmpty()
        return if (line.isEmpty()) problem else problem.removeRange(n.range).trimEnd() + ", in this line: " + line.take(160)
    }

    private fun JSONObject.strings(key: String) = optJSONArray(key).let { a -> (0 until (a?.length() ?: 0)).map { a!!.optString(it) } }

    companion object {
        private const val LONG = 960
        private const val SHORT = 540
        private const val LABEL = 40
        private const val MOST = 18
        private const val LOADING = 20_000L

        const val READY = "(() => JSON.stringify({ ready: window.Lime ? !!window.limeReady : document.readyState === 'complete' && typeof window.renderAt === 'function' }))()"
        const val REPORT = "(() => { if (window.Lime && Lime.report) return JSON.stringify(Object.assign({ kit: true }, Lime.report())); " +
            "const d = +window.duration || 0; return JSON.stringify({ width: innerWidth, height: innerHeight, shots: d > 0 ? Array.from({ length: 12 }, (_, i) => +((i + .6) * d / 12).toFixed(2)) : [], scenes: [], problems: [] }); })()"

        /** Gives a page the files that lie beside it. */
        fun beside(request: WebResourceRequest?, files: Map<String, File>): WebResourceResponse? {
            val url = request?.url?.takeIf { it.host == "preview.invalid" } ?: return null
            val name = url.lastPathSegment ?: return null
            val file = files[name] ?: return null
            return try {
                WebResourceResponse(typeOf(name, file), null, 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), file.inputStream())
            } catch (_: java.io.IOException) {
                null
            }
        }

        fun typeOf(name: String, file: File): String = when {
            name.endsWith(".js") -> "text/javascript"
            Files.typeOf(name).startsWith("image/") -> Pictures.typeOf(file)
            else -> Files.typeOf(name)
        }
    }
}
