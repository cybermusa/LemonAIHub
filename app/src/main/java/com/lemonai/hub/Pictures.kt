package com.lemonai.hub

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.webkit.CookieManager
import android.widget.ImageView
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Pictures from answers. They are kept on the phone, because the links on the AI sites stop working. */
object Pictures {
    private const val MAX_BYTES = 40 * 1024 * 1024
    /** Pictures are kept as they came, in full size. Only huge ones get smaller. */
    private const val KEEP_BYTES = 30 * 1024 * 1024
    const val OFFLINE = "no internet"
    private const val MAX_SIDE = 4096
    private val name = Regex("[0-9a-f]{40}")
    private val inText = Regex("\\((?:pic|vid):([0-9a-f]{40})")

    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).coerceIn(24L * 1024 * 1024, 96L * 1024 * 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val shapes = LruCache<String, Pair<Int, Int>>(300)
    private val worker = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun dir(context: Context) = File(context.filesDir, "pictures")

    fun file(context: Context, id: String): File? = if (name.matches(id)) File(dir(context), id).takeIf { it.exists() } else null

    fun typeOf(file: File): String = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
        BitmapFactory.decodeFile(file.path, this)
    }.outMimeType ?: "image/jpeg"

    /** Returns the name to use in the text, or null when [bytes] are not a picture. */
    fun save(context: Context, bytes: ByteArray): String? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        if (size.outWidth <= 0 || size.outHeight <= 0) return null
        val data = if (bytes.size <= KEEP_BYTES) bytes else {
            val small = decode(size, MAX_SIDE) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
                ?.let { upright(it) { ExifInterface(bytes.inputStream()) } } ?: return null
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

    /** Width and height, or null when it is not a picture. */
    fun size(bytes: ByteArray): Pair<Int, Int>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
    }

    /** The first line of a "Saved" message, or null when the phone does not let the app save by itself. */
    fun saveToGallery(context: Context, id: String): String? {
        val file = file(context, id) ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        val type = o.outMimeType ?: "image/png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "LimeAI-${id.take(8)}.${type.substringAfter('/').replace("jpeg", "jpg")}")
            put(MediaStore.Images.Media.MIME_TYPE, type)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/LimeAI")
        }
        return try {
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: return null
            "Saved to Pictures/LimeAI, ${o.outWidth} × ${o.outHeight}"
        } catch (_: Exception) {
            null
        }
    }

    /** Gets a picture that the page could not hand over. Each site only ever sees its own cookies. */
    fun download(url: String, userAgent: String, referer: String): ByteArray? = open(url, userAgent, referer, "image/*") { input, _ ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > MAX_BYTES) return@open null
        }
        out.toByteArray()
    }

    private val google = Regex("https://[\\w.-]+\\.(?:google|googleusercontent)\\.com/\\S+")
    private fun isGoogle(url: String) = google.matches(url)

    private fun InputStream.readBytes(most: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(2048)
        while (out.size() < most) {
            val n = read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toString("UTF-8")
    }

    /** Opens a link the way the page would and gives [read] its content and length. */
    fun <T> open(
        url: String, userAgent: String, referer: String, accept: String,
        from: Long = 0, onProblem: (String) -> Unit = {}, read: (InputStream, Long) -> T?
    ): T? {
        var at = url
        return try {
            repeat(6) {
                if (!at.startsWith("https://")) return null
                val c = URL(at).openConnection() as HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 10_000
                    c.readTimeout = 15_000
                    c.setRequestProperty("User-Agent", userAgent)
                    c.setRequestProperty("Referer", referer)
                    c.setRequestProperty("Accept", accept)
                    if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
                    CookieManager.getInstance().getCookie(at)?.let { cookies -> c.setRequestProperty("Cookie", cookies) }
                    if (c.responseCode in 300..399) {
                        at = URL(URL(at), c.getHeaderField("Location") ?: return null).toString()
                        return@repeat
                    }
                    if (c.responseCode != (if (from > 0) 206 else 200)) {
                        onProblem("link ${c.responseCode}")
                        return null
                    }
                    // Google answers with the address of the next step as plain text.
                    if (c.contentType.orEmpty().startsWith("text/plain") && isGoogle(at)) {
                        val next = c.inputStream.use { it.readBytes(8192) }.trim()
                        if (next == at || !isGoogle(next)) return null
                        at = next
                        return@repeat
                    }
                    return c.inputStream.use { read(it, c.contentLengthLong) }
                } finally {
                    c.disconnect()
                }
            }
            null
        } catch (e: java.io.IOException) {
            onProblem(if (e is java.net.UnknownHostException) OFFLINE else "link broke off")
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

    /** Width and height the way the picture is seen. Photos of a phone are often stored lying on the side. */
    fun shape(context: Context, id: String): Pair<Int, Int>? {
        shapes.get(id)?.let { return it }
        val file = file(context, id) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        val shape = if (turned(file) % 180 == 0) o.outWidth to o.outHeight else o.outHeight to o.outWidth
        shapes.put(id, shape)
        return shape
    }

    fun forget(id: String) {
        shapes.remove(id)
    }

    private fun turned(file: File) = turned { ExifInterface(file.path) }

    /** A new copy of a photo loses the note about how the phone was held, so it has to be turned itself. */
    fun upright(picture: Bitmap, exif: () -> ExifInterface): Bitmap {
        val turn = turned(exif)
        if (turn == 0) return picture
        return Bitmap.createBitmap(picture, 0, 0, picture.width, picture.height, Matrix().apply { postRotate(turn.toFloat()) }, true)
    }

    private fun turned(exif: () -> ExifInterface): Int = try {
        when (exif().getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
            3, 4 -> 180
            5, 6 -> 90
            7, 8 -> 270
            else -> 0
        }
    } catch (_: java.io.IOException) {
        0
    }

    /** How much smaller a picture of [w] x [h] has to be for a view of [width] x [height]. Never bigger than it is. */
    private fun scaleFor(w: Int, h: Int, width: Int, height: Int, fill: Boolean): Float {
        val x = width.toFloat() / w
        val y = height.toFloat() / h
        return minOf(1f, if (fill) maxOf(x, y) else minOf(x, y), MAX_SIDE.toFloat() / maxOf(w, h))
    }

    /** Exactly as many points as the view has, so that nothing is blurred by making it bigger or smaller again. */
    private fun sharp(file: File, width: Int, height: Int, fill: Boolean): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) sharp(ImageDecoder.createSource(file), width, height, fill) else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            val turn = turned(file)
            val (w, h) = if (turn % 180 == 0) o.outWidth to o.outHeight else o.outHeight to o.outWidth
            val scale = scaleFor(w, h, width, height, fill)
            val rough = decode(o, (maxOf(w, h) * scale).toInt().coerceAtLeast(1)) { BitmapFactory.decodeFile(file.path, it) }
            rough?.let {
                val more = maxOf(w, h) * scale / maxOf(it.width, it.height)
                val change = Matrix().apply { if (more < 1f) postScale(more, more); postRotate(turn.toFloat()) }
                Bitmap.createBitmap(it, 0, 0, it.width, it.height, change, true)
            }
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    @RequiresApi(28)
    private fun sharp(source: ImageDecoder.Source, width: Int, height: Int, fill: Boolean): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val scale = scaleFor(info.size.width, info.size.height, width, height, fill)
            if (scale < 1f) decoder.setTargetSize(maxOf(1, (info.size.width * scale).roundToInt()), maxOf(1, (info.size.height * scale).roundToInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

    /** Shows picture [id] in a view of [width] x [height] pixels: covering all of it, or with [fill] off as a whole. */
    fun show(view: ImageView, id: String, width: Int, height: Int, fill: Boolean = true) {
        val file = file(view.context, id) ?: return
        // A picture can get smaller to save room, or be loaded again.
        show(view, "$id/$width/$height/$fill/${file.length()}") { sharp(file, width, height, fill) }
    }

    /** Shows a photo or a video of the user that is not sent yet. */
    fun preview(view: ImageView, uri: Uri, video: Boolean, side: Int) {
        val context = view.context.applicationContext
        show(view, "$uri/$side") {
            try {
                if (video) {
                    val reader = MediaMetadataRetriever()
                    try {
                        reader.setDataSource(context, uri)
                        reader.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let {
                            val scale = scaleFor(it.width, it.height, side, side, true)
                            if (scale == 1f) it else Bitmap.createScaledBitmap(it, (it.width * scale).toInt(), (it.height * scale).toInt(), true)
                        }
                    } finally {
                        reader.release()
                    }
                } else if (Build.VERSION.SDK_INT >= 28) sharp(ImageDecoder.createSource(context.contentResolver, uri), side, side, true)
                else context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4 })
                }
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }

    private fun show(view: ImageView, key: String, read: () -> Bitmap?) {
        view.tag = key
        cache.get(key)?.let {
            view.setImageBitmap(it)
            return
        }
        worker.execute {
            val bitmap = read() ?: return@execute
            cache.put(key, bitmap)
            main.post { if (view.tag == key) view.setImageBitmap(bitmap) }
        }
    }

    /** Deletes the pictures that no chat uses any more. New ones may not be in a chat yet. */
    fun prune(context: Context, texts: Sequence<String>) {
        val files = dir(context).listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }.orEmpty()
        if (files.isEmpty()) return
        val used = texts.flatMap { t -> inText.findAll(t).map { it.groupValues[1] } }.toSet()
        files.forEach { if (it.name.substringBefore('.') !in used) it.delete() }
    }
}
