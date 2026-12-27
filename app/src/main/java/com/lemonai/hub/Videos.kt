package com.lemonai.hub

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Videos from answers. The still and the links are kept with the pictures. The video itself is in
 * the cache, which has a limit, so that videos never fill the phone.
 */
object Videos {
    const val MAX_TOTAL = 300L * 1024 * 1024
    private const val MAX_ONE = 200L * 1024 * 1024
    private const val STILL_SIDE = 1280
    private val name = Regex("[0-9a-f]{40}")
    private val types = mapOf("mp4" to "video/mp4", "webm" to "video/webm", "mov" to "video/quicktime")

    private fun dir(context: Context) = File(context.cacheDir, "videos").apply { mkdirs() }

    private fun linksFile(context: Context, id: String) = File(Pictures.dir(context).apply { mkdirs() }, "$id.links")

    fun newId() = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "").take(40)

    /** The video, if it is still on the phone. */
    fun file(context: Context, id: String): File? =
        if (!name.matches(id)) null else types.keys.map { File(dir(context), "$id.$it") }.firstOrNull { it.exists() }

    fun typeOf(file: File) = types[file.extension] ?: "video/mp4"

    /** Keeps what is needed to show the video and to get it again later. The first line is the page. */
    fun remember(context: Context, id: String, page: String, links: List<String>, still: ByteArray?) {
        try {
            linksFile(context, id).writeText((listOf(page) + links).joinToString("\n"))
            if (still != null) File(Pictures.dir(context), id).writeBytes(still)
        } catch (_: java.io.IOException) {
            // Without them there is only no still, and the video cannot be loaded a second time.
        }
    }

    fun hasLinks(context: Context, id: String) = linksFile(context, id).let { it.exists() && it.readLines().size > 1 }

    /** Loads the video from its links. [onPart] gets the percentage, or -1, and ends it by throwing. */
    fun download(context: Context, id: String, userAgent: String, onPart: (Int) -> Unit): File? {
        val lines = linksFile(context, id).takeIf { it.exists() }?.readLines().orEmpty()
        return lines.drop(1).firstNotNullOfOrNull { link ->
            Pictures.open(link, userAgent, lines[0], "video/*,*/*;q=0.8") { input, length ->
                if (length > MAX_ONE) null else save(context, id, input, length, onPart)
            }
        }
    }

    /** Returns null, and keeps nothing, when [input] is not a video or ends too early. */
    fun save(context: Context, id: String, input: InputStream, length: Long = -1, onPart: (Int) -> Unit = {}): File? {
        val part = File(dir(context), "$id.part")
        var done = 0L
        var head = ByteArray(0)
        try {
            part.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (head.size < 12) {
                        head += buffer.copyOf(minOf(n, 12))
                        if (head.size >= 12 && kind(head) == null) return null
                    }
                    out.write(buffer, 0, n)
                    done += n
                    if (done > MAX_ONE) return null
                    onPart(if (length > 0) (done * 100 / length).toInt() else -1)
                }
            }
            val kind = kind(head) ?: return null
            if (length > 0 && done < length) return null
            val file = File(dir(context), "$id.$kind")
            if (!part.renameTo(file)) return null
            takeStill(context, id, file)
            limit(dir(context), MAX_TOTAL, file)
            return file
        } finally {
            part.delete()
        }
    }

    private fun kind(head: ByteArray): String? = when {
        head.size < 12 -> null
        String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> if (String(head, 8, 2, Charsets.ISO_8859_1) == "qt") "mov" else "mp4"
        head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() -> "webm"
        else -> null
    }

    /** A sharp still from the video itself, because the page only has a small one. */
    private fun takeStill(context: Context, id: String, file: File) {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.path)
            val frame = reader.getFrameAtTime(200_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return
            val scale = minOf(1f, STILL_SIDE.toFloat() / maxOf(frame.width, frame.height))
            val still = if (scale == 1f) frame else Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt(), (frame.height * scale).toInt(), true)
            File(Pictures.dir(context).apply { mkdirs() }, id).outputStream().use { still.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        } catch (_: Exception) {
            // The still of the page stays.
        } finally {
            reader.release()
        }
    }

    /** The ones that were not played for the longest time go first. */
    internal fun limit(dir: File, most: Long, keep: File? = null) {
        val files = dir.listFiles()?.sortedBy { it.lastModified() }.orEmpty()
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= most) return
            if (f == keep) continue
            total -= f.length()
            f.delete()
        }
    }

    /** Deletes the videos that no chat uses any more. New ones may not be in a chat yet. */
    fun prune(context: Context, texts: Sequence<String>) {
        val files = dir(context).listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }.orEmpty()
        if (files.isEmpty()) return
        val used = texts.flatMap { t -> inText.findAll(t).map { it.groupValues[1] } }.toSet()
        files.forEach { if (it.name.substringBefore('.') !in used) it.delete() }
    }
    private val inText = Regex("\\(vid:([0-9a-f]{40})")

    /** The text to show when it is saved, or null when the phone does not let the app save by itself. */
    fun saveToGallery(context: Context, file: File): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "LimeAI-${file.name.take(8)}.${file.extension}")
            put(MediaStore.Video.Media.MIME_TYPE, typeOf(file))
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/LimeAI")
        }
        val uri = try {
            resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            "Saved to Movies/LimeAI"
        } catch (_: Exception) {
            resolver.delete(uri, null, null)
            null
        }
    }
}
