package com.lemonai.hub

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * The chats and projects, and the pictures and videos if wanted, in one ZIP file that the user keeps where they want.
 * The sign-ins at the AIs and at GitHub are never in it.
 */
object Backup {
    private const val INFO = "limeai-backup.json"
    private const val FORMAT = 1
    private const val PROJECTS = "projects.json"
    private val MEDIA = Regex("(pictures|videos|files|zips)/([^/\\\\]+)")
    private val PROJECT_FILE = Regex("projects/([^/\\\\]+)/([^/\\\\]+)/([^/\\\\]+)")

    data class Info(val chats: Int, val projects: Int, val created: Long)
    data class Result(val chats: Int, val projects: Int)

    /** Not a backup of LimeAI, or one of a newer version. */
    class NotABackup(message: String) : IOException(message)

    private fun mediaDirs(context: Context) = mapOf(
        "pictures" to Pictures.dir(context), "videos" to Videos.dir(context), "files" to Files.dir(context), "zips" to Storage.zipDir(context)
    )

    private fun done(f: File) = f.isFile && f.extension !in setOf("part", "new", "bak")

    private fun chats(context: Context) = ChatSessionStore.dir(context).listFiles().orEmpty().filter { it.name.endsWith(".json") }

    private fun media(context: Context) = mediaDirs(context).flatMap { (name, dir) -> dir.listFiles().orEmpty().filter(::done).map { "$name/${it.name}" to it } }

    /** About how big a backup is without and with pictures and videos. Text gets much smaller in a ZIP file. */
    fun sizes(context: Context): Pair<Long, Long> {
        val small = chats(context).sumOf { it.length() } / 3 + ProjectStore.load(context).sumOf { p -> p.files.sumOf { it.size } }
        return small to small + media(context).sumOf { it.second.length() }
    }

    /** Writes everything into [out], pictures, videos and files only [withMedia]. [progress] gets numbers from 0 to 100. */
    fun write(context: Context, out: OutputStream, withMedia: Boolean, progress: (Int) -> Unit): Info {
        val chats = chats(context)
        val projects = ProjectStore.load(context)
        val media = if (withMedia) media(context) else emptyList()
        val owned = projects.flatMap { p -> p.files.map { "projects/${p.id}/${it.id}/${ProjectStore.file(context, p, it).name}" to ProjectStore.file(context, p, it) } }.filter { it.second.isFile }
        val total = maxOf(1L, (chats + media.map { it.second } + owned.map { it.second }).sumOf { it.length() })
        var sum = 0L
        var said = -1
        val buffer = ByteArray(64 * 1024)
        val info = Info(chats.size, projects.size, System.currentTimeMillis())
        ZipOutputStream(out.buffered()).use { zip ->
            fun put(name: String, source: InputStream) {
                zip.putNextEntry(ZipEntry(name))
                source.use {
                    while (true) {
                        val n = it.read(buffer)
                        if (n < 0) break
                        zip.write(buffer, 0, n)
                        sum += n
                        val now = (sum * 100 / total).toInt().coerceAtMost(100)
                        if (now != said) progress(now)
                        said = now
                    }
                }
                zip.closeEntry()
            }
            val settings = Settings(context)
            put(
                INFO, JSONObject().put("format", FORMAT).put("app", BuildConfig.VERSION_NAME).put("created", info.created)
                    .put("chats", info.chats).put("projects", info.projects).put("settings", settings.forBackup()).toString().byteInputStream()
            )
            put(PROJECTS, ProjectStore.text(projects).byteInputStream())
            chats.forEach { put("chats/${it.name}", it.inputStream()) }
            // Pictures and videos are small already. Trying again only takes time.
            zip.setLevel(Deflater.NO_COMPRESSION)
            (owned + media).forEach { (name, f) -> put(name, f.inputStream()) }
        }
        return info
    }

    private fun check(text: String): JSONObject = try {
        JSONObject(text)
    } catch (_: org.json.JSONException) {
        throw NotABackup("This is not a backup of LimeAI")
    }.also { if (it.optInt("format") > FORMAT) throw NotABackup("This backup is from a newer version. Update LimeAI first.") }

    /** What is in the backup, without taking anything from it. */
    fun look(input: InputStream): Info = ZipInputStream(input.buffered()).use { zip ->
        // The description is always the first file.
        if (zip.nextEntry?.name != INFO) throw NotABackup("This is not a backup of LimeAI")
        val o = check(textOf(zip))
        Info(o.optInt("chats"), o.optInt("projects"), o.optLong("created"))
    }

    private fun textOf(zip: ZipInputStream) = zip.readBytes().toString(Charsets.UTF_8)

    /** Adds what is in the backup. Of a chat that is on the phone as well, the newer one stays. */
    fun restore(context: Context, input: InputStream, size: Long, progress: (Int) -> Unit): Result {
        var sum = 0L
        var said = -1
        val counted = object : FilterInputStream(input) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also {
                if (it > 0) sum += it
                val now = if (size > 0) (sum * 100 / size).toInt().coerceIn(0, 100) else 0
                if (now != said) progress(now)
                said = now
            }
        }
        val dirs = mediaDirs(context)
        val here = ProjectStore.load(context)
        var projects = emptyList<Project>()
        var settings: JSONObject? = null
        val chats = mutableListOf<JSONObject>()
        ZipInputStream(counted.buffered()).use { zip ->
            var first = true
            while (true) {
                val name = (zip.nextEntry ?: break).name
                if (first && name != INFO) throw NotABackup("This is not a backup of LimeAI")
                first = false
                when {
                    name == INFO -> settings = check(textOf(zip)).optJSONObject("settings")
                    name == PROJECTS -> projects = ProjectStore.parse(textOf(zip))
                    name.startsWith("chats/") -> chats += JSONObject(textOf(zip))
                    else -> {
                        // Only names that this app makes itself, so that no file can get to another place.
                        val target = MEDIA.matchEntire(name)?.destructured?.let { (dir, file) -> file.takeIf(::plain)?.let { File(dirs.getValue(dir), it) } }
                            ?: PROJECT_FILE.matchEntire(name)?.destructured?.let { (p, id, file) ->
                                if (listOf(p, id, file).all(::plain)) File(File(File(File(context.filesDir, "projects"), p), id), file) else null
                            } ?: continue
                        if (!target.exists()) keep(zip, target)
                    }
                }
            }
            if (first) throw NotABackup("This is not a backup of LimeAI")
        }
        // Last, so that a backup that ends in the middle leaves no chats without their pictures.
        val newer = projects.filter { p -> here.none { it.id == p.id && it.updatedAt >= p.updatedAt } }
        if (newer.isNotEmpty()) ProjectStore.save(context, here.filter { h -> newer.none { it.id == h.id } } + newer)
        val zips = dirs.getValue("zips")
        val added = chats.count { ChatSessionStore.add(context, it, zips) }
        settings?.let { Settings(context).fromBackup(it) }
        return Result(added, newer.size)
    }

    private fun plain(name: String) = name != "." && name != ".." && name.none { it.isISOControl() }

    private fun keep(input: InputStream, target: File) {
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        try {
            part.outputStream().use { input.copyTo(it) }
            if (!part.renameTo(target)) throw IOException("The file could not be saved")
        } finally {
            part.delete()
        }
    }
}
