package com.lemonai.hub

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ProjectFile(val id: String, val name: String, val mimeType: String, val size: Long)

/** A place for chats that belong together. Every AI in them gets the instructions and the files. */
data class Project(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    var description: String = "",
    var instructions: String = "",
    val files: MutableList<ProjectFile> = mutableListOf(),
    var starred: Boolean = false,
    var archived: Boolean = false,
    var updatedAt: Long = System.currentTimeMillis()
) {
    /** Changes when an AI has to be told about the project again. */
    fun version(): String = listOf(name, description, instructions, files.joinToString { it.id }).hashCode().toString(16)

    val hasKnowledge: Boolean get() = instructions.isNotBlank() || description.isNotBlank() || files.isNotEmpty()

    fun note(): String = ProjectFiles.NOTE_START + buildString {
        append("This chat belongs to the user's project \"$name\".")
        if (description.isNotBlank()) append("\nAbout the project: ").append(description)
        if (instructions.isNotBlank()) append("\nFollow these instructions of the user in the whole chat:\n").append(instructions)
        if (files.isNotEmpty()) append("\nThe files of the project are attached. Use them whenever they help.")
    }
}

object ProjectStore {
    private const val FILE_NAME = "limeai_projects.json"
    const val MAX_FILE = 20L * 1024 * 1024

    private fun dir(context: Context, project: Project) = File(File(context.filesDir, "projects"), project.id)

    fun file(context: Context, project: Project, file: ProjectFile) = File(File(dir(context, project), file.id), safe(file.name))

    private fun safe(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim('.', ' ').takeLast(100).ifEmpty { "file" }

    fun load(context: Context): MutableList<Project> = try {
        val a = JSONArray(File(context.filesDir, FILE_NAME).takeIf { it.exists() }?.readText() ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val f = o.optJSONArray("files") ?: JSONArray()
            Project(
                o.getString("id"), o.optString("name"), o.optString("description"), o.optString("instructions"),
                (0 until f.length()).map { f.getJSONObject(it) }
                    .map { ProjectFile(it.getString("id"), it.getString("name"), it.optString("mime"), it.optLong("size")) }.toMutableList(),
                o.optBoolean("starred"), o.optBoolean("archived"), o.optLong("updatedAt")
            )
        }.toMutableList()
    } catch (_: org.json.JSONException) {
        mutableListOf()
    }

    fun save(context: Context, projects: List<Project>) {
        val a = JSONArray()
        projects.forEach { p ->
            val files = JSONArray()
            p.files.forEach { files.put(JSONObject().put("id", it.id).put("name", it.name).put("mime", it.mimeType).put("size", it.size)) }
            a.put(
                JSONObject().put("id", p.id).put("name", p.name).put("description", p.description).put("instructions", p.instructions)
                    .put("files", files).put("starred", p.starred).put("archived", p.archived).put("updatedAt", p.updatedAt)
            )
        }
        try {
            // Written beside the old file first, so that a full disk cannot lose the projects.
            val next = File(context.filesDir, "$FILE_NAME.new")
            next.writeText(a.toString())
            next.renameTo(File(context.filesDir, FILE_NAME))
        } catch (_: java.io.IOException) {
        }
    }

    /** Copies a file into the project. Returns null when it cannot be read or is over [MAX_FILE]. */
    fun add(context: Context, project: Project, uri: Uri, name: String, mimeType: String): ProjectFile? = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            store(context, project, name, mimeType) { out ->
                val buffer = ByteArray(64 * 1024)
                var size = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    if (size > MAX_FILE) return@store false
                    out.write(buffer, 0, n)
                }
                size > 0
            }
        }
    } catch (_: java.io.IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    fun addText(context: Context, project: Project, title: String, text: String): ProjectFile? = try {
        val name = safe(title).let { if (Regex("\\.\\w{1,8}$").containsMatchIn(it)) it else "$it.txt" }
        store(context, project, name, "text/plain") { it.write(text.toByteArray()); true }
    } catch (_: java.io.IOException) {
        null
    }

    private fun store(context: Context, project: Project, name: String, mimeType: String, write: (java.io.OutputStream) -> Boolean): ProjectFile? {
        val added = ProjectFile(UUID.randomUUID().toString(), name, mimeType, 0)
        val target = file(context, project, added)
        target.parentFile?.mkdirs()
        val good = target.outputStream().use(write)
        if (good) return added.copy(size = target.length())
        target.parentFile?.deleteRecursively()
        return null
    }

    fun remove(context: Context, project: Project, file: ProjectFile) {
        file(context, project, file).parentFile?.deleteRecursively()
    }

    fun delete(context: Context, project: Project) {
        dir(context, project).deleteRecursively()
    }

    /**
     * The files to attach to a message. AI sites take only a few files at a time, so everything
     * that is text goes into one file. [skipped] files did not fit.
     */
    class Knowledge(val files: List<Triple<File, String, String>>, val skipped: List<String>)

    fun knowledge(context: Context, project: Project): Knowledge {
        val (texts, others) = project.files.partition { isText(it) }
        val out = mutableListOf<Triple<File, String, String>>()
        val skipped = mutableListOf<String>()
        if (texts.size == 1) out += Triple(file(context, project, texts[0]), texts[0].name, "text/plain")
        else if (texts.isNotEmpty()) {
            val all = File(context.cacheDir, "project-files.md")
            all.bufferedWriter().use { w ->
                texts.forEach { f ->
                    w.write("\n\n===== FILE: ${f.name} =====\n\n")
                    val source = file(context, project, f)
                    if (source.exists()) source.bufferedReader().use { it.copyTo(w) }
                }
            }
            out += Triple(all, all.name, "text/markdown")
        }
        others.forEachIndexed { i, f ->
            if (i < 9) out += Triple(file(context, project, f), f.name, f.mimeType) else skipped += f.name
        }
        return Knowledge(out.filter { it.first.exists() }, skipped)
    }

    private fun isText(f: ProjectFile) =
        f.mimeType.startsWith("text/") || f.mimeType == "application/json" || f.mimeType == "application/xml" || ProjectFiles.isReadable(f.name)
}
