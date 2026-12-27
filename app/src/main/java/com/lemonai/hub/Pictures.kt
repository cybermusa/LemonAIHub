package com.lemonai.hub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.webkit.CookieManager
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Pictures from answers. They are kept on the phone, because the links on the AI sites stop working. */
object Pictures {
    private const val MAX_BYTES = 15 * 1024 * 1024
    private const val KEEP_BYTES = 3 * 1024 * 1024
    private const val MAX_SIDE = 2000
    private val name = Regex("[0-9a-f]{40}")
    private val inText = Regex("\\(pic:([0-9a-f]{40})")

    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val worker = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    private fun dir(context: Context) = File(context.filesDir, "pictures")

    fun file(context: Context, id: String): File? = if (name.matches(id)) File(dir(context), id).takeIf { it.exists() } else null

    /** Returns the name to use in the text, or null when [bytes] are not a picture. */
    fun save(context: Context, bytes: ByteArray): String? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        if (size.outWidth <= 0 || size.outHeight <= 0) return null
        val data = if (bytes.size <= KEEP_BYTES) bytes else {
            val small = decode(size, MAX_SIDE) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) } ?: return null
            ByteArrayOutputStream().also {
                small.compress(if (small.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, it)
            }.toByteArray()
        }
        val id = MessageDigest.getInstance("SHA-1").digest(data).joinToString("") { "%02x".format(it) }
        return try {
            dir(context).mkdirs()
            File(dir(context), id).writeBytes(data)
            id
        } catch (_: java.io.IOException) {
            null
        }
    }

    /** Gets a picture that the page could not hand over. Each site only ever sees its own cookies. */
    fun download(url: String, userAgent: String, referer: String): ByteArray? {
        var at = url
        return try {
            repeat(5) {
                if (!at.startsWith("https://")) return null
                val c = URL(at).openConnection() as HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 10_000
                    c.readTimeout = 15_000
                    c.setRequestProperty("User-Agent", userAgent)
                    c.setRequestProperty("Referer", referer)
                    c.setRequestProperty("Accept", "image/*")
                    CookieManager.getInstance().getCookie(at)?.let { cookies -> c.setRequestProperty("Cookie", cookies) }
                    if (c.responseCode in 300..399) {
                        at = URL(URL(at), c.getHeaderField("Location") ?: return null).toString()
                        return@repeat
                    }
                    if (c.responseCode != 200) return null
                    val out = ByteArrayOutputStream()
                    c.inputStream.use { input ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            if (out.size() > MAX_BYTES) return null
                        }
                    }
                    return out.toByteArray()
                } finally {
                    c.disconnect()
                }
            }
            null
        } catch (_: java.io.IOException) {
            null
        }
    }

    private fun decode(size: BitmapFactory.Options, side: Int, read: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
        var sample = 1
        while (maxOf(size.outWidth, size.outHeight) / (sample * 2) >= side) sample *= 2
        return try {
            read(BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    fun show(view: ImageView, id: String, side: Int) {
        val key = "$id/$side"
        view.tag = key
        cache.get(key)?.let {
            view.setImageBitmap(it)
            return
        }
        val file = file(view.context, id) ?: return
        worker.execute {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, size)
            val bitmap = decode(size, side) { BitmapFactory.decodeFile(file.path, it) } ?: return@execute
            cache.put(key, bitmap)
            main.post { if (view.tag == key) view.setImageBitmap(bitmap) }
        }
    }

    /** Deletes the pictures that no chat uses any more. New ones may not be in a chat yet. */
    fun prune(context: Context, texts: Sequence<String>) {
        val files = dir(context).listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }.orEmpty()
        if (files.isEmpty()) return
        val used = texts.flatMap { t -> inText.findAll(t).map { it.groupValues[1] } }.toSet()
        files.forEach { if (it.name !in used) it.delete() }
    }
}
