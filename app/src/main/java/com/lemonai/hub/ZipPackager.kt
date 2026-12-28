package com.lemonai.hub

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object ZipPackager {

    /** The full answer, kept next to the files. It is not part of the project itself. */
    const val RESPONSE_FILE = "README_RESPONSE.md"
    private const val EDIT_SUFFIX = ".edit.txt"

    data class PackagedZip(val file: File, val fileCount: Int)

    /** Puts every code block of [responseText] into one ZIP. Returns null when there is no code. */
    fun packageResponseToZip(context: Context, responseText: String, title: String, pictures: Map<String, File> = emptyMap()): PackagedZip? {
        val blocks = MarkdownText.parse(responseText).filterIsInstance<MarkdownText.Code>().filter { !it.isWriting }
        val extractedFiles = linkedMapOf<String, String>()
        blocks.forEachIndexed { idx, block ->
            if (block.body.isBlank()) return@forEachIndexed
            var name = block.fileName?.let(::sanitizePath)
                ?: "file_${idx + 1}.${extensionForLanguage(block.lang)}"
            // Changes to a file must not look like the file itself.
            if (ProjectFiles.isEdit(block.body)) name += EDIT_SUFFIX
            extractedFiles[name] = extractedFiles[name]?.takeIf { name.endsWith(EDIT_SUFFIX) }?.let { "$it\n${block.body}" } ?: block.body
        }

        if (extractedFiles.isEmpty()) return null
        val more = picturesFor(extractedFiles, pictures)
        extractedFiles[RESPONSE_FILE] = MarkdownText.readable(responseText)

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
            more.forEach { (name, file) ->
                zos.putNextEntry(ZipEntry(name))
                file.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }

        return PackagedZip(zipFile, extractedFiles.size + more.size)
    }

    /** The pictures that the code uses, at the places where it looks for them. */
    fun picturesFor(code: Map<String, String>, pictures: Map<String, File>): Map<String, File> {
        val out = linkedMapOf<String, File>()
        for ((name, file) in pictures) code.entries.firstOrNull { name in it.value }?.let { (path, text) ->
            val folder = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            val place = folder + Crew.placeOf(name, text)
            if (place !in code) out[place] = file
        }
        return out
    }

    /** The files in a ZIP, ready to upload. */
    fun readZip(input: InputStream): List<ProjectFiles.Change> {
        val out = mutableListOf<ProjectFiles.Change>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.replace('\\', '/').trimStart('/')
                if (entry.isDirectory || name.isBlank() || name == RESPONSE_FILE || name.startsWith("__MACOSX/") ||
                    name.endsWith(".DS_Store") || name.split('/').any { it == ".." || it == ".git" }
                ) continue
                val isEdit = name.endsWith(EDIT_SUFFIX)
                out += ProjectFiles.Change(name.removeSuffix(EDIT_SUFFIX), zip.readBytes(), fromAi = isEdit)
            }
        }
        return out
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

    fun sanitizePath(path: String): String {
        return path.replace('\\', '/')
            .split("/")
            .filter { it.isNotBlank() && it != "." && it != ".." }
            .joinToString("/")
            .ifBlank { "output.txt" }
    }

    fun extensionForLanguage(lang: String): String = when (lang) {
        "kotlin", "kt" -> "kt"
        "java" -> "java"
        "python", "py" -> "py"
        "javascript", "js" -> "js"
        "typescript", "ts" -> "ts"
        "html", "htm" -> "html"
        "jsx", "react" -> "jsx"
        "tsx" -> "tsx"
        "svg", "csv", "tsv", "php", "swift", "dart", "lua", "scss" -> lang
        "markdown", "md" -> "md"
        "go", "golang" -> "go"
        "rust", "rs" -> "rs"
        "ruby", "rb" -> "rb"
        "csharp", "cs", "c#" -> "cs"
        "mermaid", "mmd" -> "mmd"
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
