package com.lemonai.hub

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ZipPackager {

    /** The full answer, kept next to the files. It is not part of the project itself. */
    const val RESPONSE_FILE = "README_RESPONSE.md"

    data class PackagedZip(val file: File, val fileCount: Int)

    /** Puts every code block of [responseText] into one ZIP. Returns null when there is no code. */
    fun packageResponseToZip(context: Context, responseText: String, title: String): PackagedZip? {
        val blocks = MarkdownText.parse(responseText).filterIsInstance<MarkdownText.Code>()
        val extractedFiles = linkedMapOf<String, String>()
        blocks.forEachIndexed { idx, block ->
            if (block.body.isBlank()) return@forEachIndexed
            val name = block.fileName?.let(::sanitizePath)
                ?: "file_${idx + 1}.${extensionForLanguage(block.lang)}"
            extractedFiles[name] = block.body
        }

        if (extractedFiles.isEmpty()) return null
        extractedFiles[RESPONSE_FILE] = responseText

        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "LimeAI")
        dir.mkdirs()
        val stamp = SimpleDateFormat("MMdd-HHmmss", Locale.US).format(Date())
        val zipFile = File(dir, "${baseName(title)}-$stamp.zip")

        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            extractedFiles.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }

        return PackagedZip(zipFile, extractedFiles.size)
    }

    /** Copies the ZIP to Downloads/LimeAI. Android 9 and older are not supported. */
    fun saveToDownloads(context: Context, sourceZip: File): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, sourceZip.name)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/LimeAI")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
            resolver.openOutputStream(uri)?.use { out ->
                sourceZip.inputStream().use { input -> input.copyTo(out) }
            } != null
        } catch (_: Exception) {
            false
        }
    }

    /** Turns "Build me a calculator!" into "Build-me-a-calculator". Works for every script. */
    private fun baseName(title: String): String =
        title.replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), "-").trim('-').take(32).trimEnd('-').ifBlank { "LimeAI" }

    private fun sanitizePath(path: String): String {
        return path.replace('\\', '/')
            .split("/")
            .filter { it.isNotBlank() && it != "." && it != ".." }
            .joinToString("/")
            .ifBlank { "output.txt" }
    }

    private fun extensionForLanguage(lang: String): String = when (lang) {
        "kotlin", "kt" -> "kt"
        "java" -> "java"
        "python", "py" -> "py"
        "javascript", "js" -> "js"
        "typescript", "ts" -> "ts"
        "html" -> "html"
        "css" -> "css"
        "xml" -> "xml"
        "json" -> "json"
        "yaml", "yml" -> "yml"
        "bash", "sh" -> "sh"
        "sql" -> "sql"
        "cpp", "c++" -> "cpp"
        "c" -> "c"
        else -> "txt"
    }
}
