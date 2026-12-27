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

    data class PackagedZip(val file: File, val fileCount: Int)

    private val codeBlockRegex = Regex("```([a-zA-Z0-9_+.-]*)\s*\n([\s\S]*?)```")
    private val fileHeaderRegex = Regex("(?m)^(?://|#|<!--|/\*)?\s*(?:FILE|FILENAME|PATH)\s*:\s*([^\n*]+)")

    /**
     * Extracts code blocks from AI output and bundles them into a downloadable ZIP file.
     * Also copies the ZIP to the public Downloads/LimeAI folder on Android 10+.
     */
    fun packageResponseToZip(context: Context, responseText: String): PackagedZip? {
        val matches = codeBlockRegex.findAll(responseText).toList()
        if (matches.isEmpty()) return null

        val extractedFiles = linkedMapOf<String, String>()
        matches.forEachIndexed { idx, match ->
            val lang = match.groupValues[1].trim().lowercase(Locale.US)
            val body = match.groupValues[2].trimEnd()
            if (body.isBlank()) return@forEachIndexed

            val headerMatch = fileHeaderRegex.find(body.lineSequence().take(3).joinToString("
"))
            val rawName = headerMatch?.groupValues?.get(1)?.trim()
                ?.removeSuffix("-->")
                ?.removeSuffix("*/")
                ?.trim()

            val fileName = if (!rawName.isNullOrBlank()) {
                sanitizePath(rawName)
            } else {
                val ext = extensionForLanguage(lang)
                "file_${idx + 1}.$ext"
            }

            val cleanBody = if (headerMatch != null) {
                body.replaceFirst(headerMatch.value, "").trimStart('
', '')
            } else {
                body
            }

            extractedFiles[fileName] = cleanBody
        }

        if (extractedFiles.isEmpty()) return null
        extractedFiles["README_RESPONSE.md"] = responseText

        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "LimeAI")
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val zipFile = File(dir, "LimeAI_Bundle_$stamp.zip")

        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            extractedFiles.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }

        copyToPublicDownloads(context, zipFile)
        return PackagedZip(zipFile, extractedFiles.size)
    }

    private fun copyToPublicDownloads(context: Context, sourceZip: File) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, sourceZip.name)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/LimeAI")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    sourceZip.inputStream().use { input -> input.copyTo(out) }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun sanitizePath(path: String): String {
        return path.replace("\", "/")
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
