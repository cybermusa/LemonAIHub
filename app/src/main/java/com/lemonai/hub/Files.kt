package com.lemonai.hub

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale

/** Files that the AIs make, such as a PDF or a table. The ones of an answer stay in the app until the chat is deleted. */
object Files {
    const val MAX_ONE = 60L * 1024 * 1024
    private val number = Regex("[0-9a-f]{40}")
    private val inText = Regex("<LimeFile\\b[^>\\n]* id=\"([0-9a-f]{40})\"")
    /** The usual types, because phones do not all know the same ones. */
    private val types = mapOf(
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp", "gif" to "image/gif", "svg" to "image/svg+xml",
        "pdf" to "application/pdf", "zip" to "application/zip", "html" to "text/html", "htm" to "text/html", "txt" to "text/plain", "md" to "text/markdown",
        "csv" to "text/csv", "tsv" to "text/tab-separated-values", "json" to "application/json", "ipynb" to "application/x-ipynb+json", "js" to "text/javascript",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "mp3" to "audio/mpeg", "wav" to "audio/wav", "mp4" to "video/mp4", "webm" to "video/webm", "srt" to "application/x-subrip"
    )

    fun dir(context: Context) = File(context.filesDir, "files").apply { mkdirs() }

    fun file(context: Context, id: String): File? = if (number.matches(id)) File(dir(context), id).takeIf { it.exists() } else null

    fun extension(name: String) = name.substringAfterLast('.', "").lowercase(Locale.US).takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) }.orEmpty()

    fun typeOf(name: String, otherwise: String = ""): String {
        val ext = extension(name)
        return types[ext] ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: otherwise.substringBefore(';').trim().ifEmpty { "application/octet-stream" }
    }

    /** A name that can be a file on the phone, whatever a page says. It gets an ending if it has none. */
    fun safeName(name: String, type: String = ""): String {
        val clean = name.replace('\\', '/').substringAfterLast('/').replace(Regex("[\\p{Cntrl}\\p{Cf}:*?\"<>|]"), "").trim().trimStart('.').ifBlank { "LimeAI file" }
        val ending = extension(clean).let { if (it.isNotEmpty()) ".$it" else "" }
        val base = (if (ending.isEmpty()) clean else clean.dropLast(ending.length)).take(90).trim().ifEmpty { "LimeAI file" }
        if (ending.isNotEmpty()) return base + ending
        val plain = type.substringBefore(';').trim()
        val more = types.entries.firstOrNull { it.value == plain }?.key ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(plain)
        return if (more == null || plain == "application/octet-stream") base else "$base.$more"
    }

    /** Keeps a file of an answer in the app and returns its number. */
    fun keep(context: Context, bytes: ByteArray, id: String = Videos.newId()): String? {
        if (bytes.isEmpty() || bytes.size > MAX_ONE) return null
        val part = File(dir(context), "$id.part")
        return try {
            part.writeBytes(bytes)
            if (part.renameTo(File(dir(context), id))) id else null
        } catch (_: IOException) {
            null
        } finally {
            part.delete()
        }
    }

    /** Puts a copy where the phone shows it. Returns what to tell, or null when the phone does not let the app save by itself. */
    fun saveToPhone(context: Context, file: File, name: String, given: String = ""): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val type = typeOf(name, given)
        // Only what every gallery can show. The rest are files.
        val picture = type in setOf("image/png", "image/jpeg", "image/webp", "image/gif")
        val folder = (if (picture) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS) + "/LimeAI"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        }
        val uri = try {
            resolver.insert(if (picture) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            "$name saved to $folder"
        } catch (_: Exception) {
            resolver.delete(uri, null, null)
            null
        }
    }

    /** Deletes the files that no chat uses any more. New ones may not be in a chat yet. */
    fun prune(context: Context, texts: Sequence<String>) {
        val old = dir(context).listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }.orEmpty()
        if (old.isEmpty()) return
        val used = texts.flatMap { t -> inText.findAll(t).map { it.groupValues[1] } }.toSet()
        old.forEach { if (it.name !in used) it.delete() }
    }

    /**
     * Puts files together that a page hands over in parts, such as the PNG that an artifact makes.
     * Only for one thread at a time.
     */
    class Inbox(private val dir: File) {
        class Arrived(val file: File, val name: String, val type: String)
        private class Open(val file: File, val name: String, val type: String, val size: Long, val since: Long) { var done = 0L }
        private val open = linkedMapOf<String, Open>()

        /** Returns the file when [message] was its last part. */
        fun take(message: String): Arrived? {
            val o = try {
                JSONObject(message)
            } catch (_: JSONException) {
                return null
            }
            val id = o.optString("id").take(40)
            val at = o.optLong("at", -1)
            if (at == 0L) {
                val size = o.optLong("size")
                val now = System.currentTimeMillis()
                open.entries.filter { now - it.value.since > 120_000 }.map { it.key }.forEach(::drop)
                if (size <= 0 || size > MAX_ONE || open.size >= 4 || id in open) return null
                dir.mkdirs()
                val type = o.optString("type").take(100)
                open[id] = Open(File.createTempFile("page", ".part", dir), safeName(o.optString("name"), type), type, size, now)
            }
            val f = open[id] ?: return null
            val bytes = try {
                Base64.decode(o.optString("data"), Base64.DEFAULT)
            } catch (_: IllegalArgumentException) {
                ByteArray(0)
            }
            if (at != f.done || bytes.isEmpty() || f.done + bytes.size > f.size) {
                drop(id)
                return null
            }
            try {
                FileOutputStream(f.file, true).use { it.write(bytes) }
            } catch (_: IOException) {
                drop(id)
                return null
            }
            f.done += bytes.size
            if (f.done < f.size) return null
            open.remove(id)
            return Arrived(f.file, f.name, f.type)
        }

        private fun drop(id: String) {
            open.remove(id)?.file?.delete()
        }
    }
}
