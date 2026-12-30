package com.lemonai.hub

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

/**
 * Videos from answers. The still and the links are kept with the pictures. The videos are in
 * their own folder, and [Storage] sees to it that videos never fill the phone.
 */
object Videos {
    private const val MAX_ONE = 200L * 1024 * 1024
    private const val STILL_SIDE = 2048
    private val name = Regex("[0-9a-f]{40}")
    private val types = mapOf("mp4" to "video/mp4", "webm" to "video/webm", "mov" to "video/quicktime")

    /** Not in the cache, because Android empties that when it wants. */
    @Synchronized
    fun dir(context: Context): File {
        val dir = File(context.filesDir, "videos").apply { mkdirs() }
        val old = File(context.cacheDir, "videos")
        if (old.exists()) {
            old.listFiles().orEmpty().forEach { it.renameTo(File(dir, it.name)) }
            old.delete()
        }
        return dir
    }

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

    /** Keeps a video that the user sends, so that it can be played in the chat. Returns its number and size, or null. */
    fun keepSent(context: Context, input: InputStream): Triple<String, Int, Int>? {
        val id = newId()
        save(context, id, input) ?: return null
        val size = Pictures.shape(context, id) ?: (16 to 9)
        return Triple(id, size.first, size.second)
    }

    fun hasLinks(context: Context, id: String) = linksFile(context, id).let { it.exists() && it.readLines().size > 1 }

    /** Loads the video from its links, and goes on where it stopped when the connection breaks. [onPart] gets the percentage, or -1. */
    fun download(context: Context, id: String, userAgent: String, onPart: (Int) -> Unit): File? {
        val lines = linksFile(context, id).takeIf { it.exists() }?.readLines().orEmpty()
        val part = File(dir(context), "$id.part")
        try {
            for (link in lines.drop(1)) {
                part.delete()
                for (round in 0 until 4) {
                    val from = part.length()
                    val end = Pictures.open(link, userAgent, lines[0], "video/*,*/*;q=0.8", from, { why[id] = it }) { input, length ->
                        copy(part, input, from, length, onPart)
                    }
                    if (end == End.WHOLE) keep(context, id, part)?.let { return it }
                    if (end == End.WRONG || (end == null && from == 0L)) break
                    if (end == null) part.delete()
                    why[id] = "link broke off"
                }
            }
            return null
        } finally {
            part.delete()
        }
    }

    /** What went wrong the last time, in a few words for a screenshot. */
    val why = java.util.concurrent.ConcurrentHashMap<String, String>()

    private enum class End { WHOLE, CUT, WRONG }

    /** Returns null, and keeps nothing, when [input] is not a video or ends too early. */
    fun save(context: Context, id: String, input: InputStream, length: Long = -1): File? {
        val part = File(dir(context), "$id.part")
        part.delete()
        try {
            return if (copy(part, input, 0, length) {} == End.WHOLE) keep(context, id, part) else null
        } finally {
            part.delete()
        }
    }

    /** Adds [input] to [part], which has [from] bytes already. [length] is what is still to come, or -1. */
    private fun copy(part: File, input: InputStream, from: Long, length: Long, onPart: (Int) -> Unit): End {
        if (from + length > MAX_ONE) return End.WRONG
        var done = 0L
        var head = ByteArray(0)
        FileOutputStream(part, from > 0).use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = try {
                    input.read(buffer)
                } catch (_: java.io.IOException) {
                    return End.CUT
                }
                if (n < 0) break
                if (from == 0L && head.size < 12) {
                    head += buffer.copyOf(minOf(n, 12))
                    if (head.size >= 12 && kind(head) == null) return End.WRONG
                }
                out.write(buffer, 0, n)
                done += n
                if (from + done > MAX_ONE) return End.WRONG
                onPart(if (length > 0) ((from + done) * 100 / (from + length)).toInt() else -1)
            }
        }
        return if (length > 0 && done < length) End.CUT else End.WHOLE
    }

    private fun keep(context: Context, id: String, part: File): File? {
        val head = ByteArray(12)
        val kind = part.inputStream().use { if (it.read(head) < 12) null else kind(head) } ?: return null
        val file = File(dir(context), "$id.$kind")
        if (!part.renameTo(file)) return null
        takeStill(context, id, file)
        why.remove(id)
        return file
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
            File(Pictures.dir(context).apply { mkdirs() }, id).outputStream().use { still.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        } catch (_: Exception) {
            // The still of the page stays.
        } finally {
            reader.release()
        }
    }

    /** [count] clear moments from all over the video, for an AI that has to know what it looks like. */
    fun frames(file: File, count: Int = 4, side: Int = 1280): List<Bitmap> {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.path)
            val length = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return emptyList()
            return (0 until count).mapNotNull { n ->
                // Two looks at each stretch. A black or blurred moment has little contrast.
                listOf(0.35, 0.7).mapNotNull { at -> reader.getFrameAtTime((length * 1000 * (n + at) / count).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC) }
                    .maxByOrNull(::contrast)
            }.map { frame ->
                val scale = minOf(1f, side.toFloat() / maxOf(frame.width, frame.height))
                if (scale == 1f) frame else Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt(), (frame.height * scale).toInt(), true)
            }
        } catch (_: Exception) {
            return emptyList()
        } finally {
            reader.release()
        }
    }

    private fun contrast(frame: Bitmap): Double {
        val small = Bitmap.createScaledBitmap(frame, 24, 24, true)
        val light = (0 until 576).map { small.getPixel(it % 24, it / 24).let { c -> (android.graphics.Color.red(c) * 3 + android.graphics.Color.green(c) * 6 + android.graphics.Color.blue(c)) / 10.0 } }
        val mean = light.average()
        return light.sumOf { (it - mean) * (it - mean) }
    }

    /** Deletes the videos that no chat uses any more. New ones may not be in a chat yet. */
    fun prune(context: Context, texts: Sequence<String>) {
        val files = dir(context).listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }.orEmpty()
        if (files.isEmpty()) return
        val used = texts.flatMap { t -> inText.findAll(t).map { it.groupValues[1] } }.toSet()
        files.forEach { if (it.name.substringBefore('.') !in used) it.delete() }
    }
    private val inText = Regex("\\(vid:([0-9a-f]{40})")

    /** The copy that [saveToGallery] made of this video, if the phone still has it. */
    fun inGallery(context: Context, id: String): android.net.Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !name.matches(id)) return null
        return try {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Video.Media._ID),
                "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?", arrayOf("LimeAI-${id.take(8)}%"), null
            )?.use { if (it.moveToFirst()) android.content.ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, it.getLong(0)) else null }
        } catch (_: Exception) {
            null
        }
    }

    /** Takes the video back into the app from the gallery. */
    fun fromGallery(context: Context, id: String): File? = try {
        inGallery(context, id)?.let { uri -> context.contentResolver.openInputStream(uri)?.use { save(context, id, it) } }
    } catch (_: Exception) {
        null
    }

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
