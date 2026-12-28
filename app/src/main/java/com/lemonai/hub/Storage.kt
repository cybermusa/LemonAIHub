package com.lemonai.hub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.os.Environment
import java.io.ByteArrayOutputStream
import java.io.File

/** Keeps the pictures, videos and ZIP files in the app below a limit. The text of chats always stays. */
object Storage {
    const val LIMIT = 300_000_000L
    /** Sides of a picture that had to get smaller, and how many bytes are small enough. */
    private val steps = listOf(2048 to 900_000L, 1440 to 380_000L)

    data class Use(val pictures: Long, val videos: Long, val zips: Long, val files: Long, val sites: Long, val chats: Long) {
        val media get() = pictures + videos + zips + files
    }

    private fun pictures(context: Context) = Pictures.dir(context).listFiles().orEmpty().toList()
    private fun videos(context: Context) = Videos.dir(context).listFiles().orEmpty().toList()
    fun zipDir(context: Context) = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "LimeAI")

    private fun zips(context: Context) = zipDir(context).listFiles().orEmpty().toList()

    private fun files(context: Context) = Files.dir(context).listFiles().orEmpty().toList()

    private fun sizeOf(file: File): Long = file.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    fun measure(context: Context): Use {
        val videos = videos(context).sumOf { it.length() }
        val web = context.dataDir.listFiles { f -> f.name.startsWith("app_webview") }.orEmpty().sumOf(::sizeOf)
        return Use(
            pictures(context).sumOf { it.length() }, videos, zips(context).sumOf { it.length() }, files(context).sumOf { it.length() },
            web + sizeOf(context.cacheDir),
            context.filesDir.listFiles { f -> f.isFile }.orEmpty().sumOf { it.length() } + sizeOf(ChatSessionStore.dir(context))
        )
    }

    /**
     * Makes room until everything fits into [limit], the oldest first: pictures get smaller, and
     * videos and ZIP files go. Of the ZIP files only those in [spare] go, because the others are nowhere else.
     * Files that an AI made only go when all that is not enough.
     */
    @Synchronized
    fun tidy(context: Context, spare: Set<String>, limit: Long = LIMIT, keep: File? = null) {
        val pictures = pictures(context)
        val videos = videos(context)
        val zips = zips(context)
        val files = files(context)
        var total = (pictures + videos + zips + files).sumOf { it.length() }
        if (total <= limit) return
        val gone = videos.filter { it != keep && it.extension != "part" } + zips.filter { it.path in spare }
        for (step in steps.indices) {
            val (side, enough) = steps[step]
            val work = (if (step == 0) gone else emptyList()) + pictures.filter { it.extension.isEmpty() && it.length() > enough }
            for (f in work.sortedBy { it.lastModified() }) {
                if (total <= limit) return
                val was = f.length()
                if (f in gone) f.delete() else shrink(f, side)
                total -= was - f.length()
            }
        }
        for (f in files.filter { it != keep && it.extension != "part" }.sortedBy { it.lastModified() }) {
            if (total <= limit) return
            total -= f.length()
            f.delete()
        }
    }

    private fun shrink(file: File, side: Int) {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        val big = maxOf(o.outWidth, o.outHeight)
        if (big <= 0) return
        var sample = 1
        while (big / (sample * 2) >= side) sample *= 2
        try {
            val picture = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return
            val scale = minOf(1f, side.toFloat() / maxOf(picture.width, picture.height))
            val fitting = if (scale == 1f) picture
            else Bitmap.createScaledBitmap(picture, maxOf(1, (picture.width * scale).toInt()), maxOf(1, (picture.height * scale).toInt()), true)
            val small = Pictures.upright(fitting) { ExifInterface(file.path) }
            val out = ByteArrayOutputStream()
            // WEBP keeps see-through parts and is small. The newer names of it need Android 11.
            @Suppress("DEPRECATION")
            small.compress(if (small.hasAlpha()) Bitmap.CompressFormat.WEBP else Bitmap.CompressFormat.JPEG, 90, out)
            if (out.size() == 0 || out.size() >= file.length()) return
            val time = file.lastModified()
            Pictures.forget(file.name)
            val part = File(file.path + ".part")
            part.writeBytes(out.toByteArray())
            if (part.renameTo(file)) file.setLastModified(time) else part.delete()
        } catch (_: OutOfMemoryError) {
            // The picture stays as it is.
        } catch (_: java.io.IOException) {
            // The same when the phone is full.
        }
    }

    /** The phone had no room left when [problem] happened. */
    fun isFull(problem: Throwable): Boolean = generateSequence(problem) { it.cause }.take(5).any { (it as? android.system.ErrnoException)?.errno == android.system.OsConstants.ENOSPC }

    fun text(bytes: Long): String = if (bytes < 950_000) "${maxOf(bytes / 1000, 0)} KB" else "${(bytes + 500_000) / 1_000_000} MB"
}
