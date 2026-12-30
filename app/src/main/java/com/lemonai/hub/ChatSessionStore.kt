package com.lemonai.hub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ChatSession(
    val id: String = UUID.randomUUID().toString(),
    var title: String = "New Chat",
    /** [MODE_TEAM], [MODE_PUBLISH], [MODE_COMPARE] of older chats, or the engine index this chat talks to directly. */
    var mode: Int = MODE_TEAM,
    var updatedAt: Long = System.currentTimeMillis(),
    val messages: MutableList<ChatMessage> = mutableListOf(),
    val engineUrls: MutableList<String> = mutableListOf(
        "https://chatgpt.com",
        "https://gemini.google.com/app",
        "https://claude.ai/new",
        "https://muse.ai/"
    ),
    /** Where files made in this chat go, or blank when they stay on the phone. */
    var pushRepo: String = "",
    var pushBranch: String = "",
    /** The newest commit that the AIs of this chat know about. */
    var pushSha: String = "",
    /** Who does what in this chat, as the user said it. See [TeamOrder]. */
    var team: String = "",
    /** The project this chat belongs to, or blank. */
    var projectId: String = "",
    /** Which AIs already know the project, and which version of it. */
    var projectSeen: String = "",
    var pinned: Boolean = false,
    /** The chats in the user's accounts that belong to this one, by number of the AI. Only what LimeAI saw itself. */
    val accountChats: MutableMap<Int, String> = mutableMapOf(),
    /** The user gave this chat its name. */
    var named: Boolean = false
)

/** All AIs work together. */
const val MODE_TEAM = -1

/** Several AIs answer the same question, each on its own. */
const val MODE_COMPARE = -2
/** The chat that posts finished videos on the Facebook page. */
const val MODE_PUBLISH = -3

object ChatSessionStore {
    private const val OLD_FILE = "limeai_sessions.json"

    fun freshEngineUrls(engines: List<AiEngineConfig>): MutableList<String> {
        return engines.mapIndexed { idx, eng ->
            val base = eng.url.trimEnd('/')
            when (idx) {
                EngineConfigStore.IDX_GEMINI -> if (base.contains("gemini.google.com")) "https://gemini.google.com/app" else base
                EngineConfigStore.IDX_CLAUDE -> if (base.contains("claude.ai")) "https://claude.ai/new" else base
                else -> base
            }
        }.toMutableList()
    }

    /** Every chat is a file of its own, so that a broken file is never more than one chat. */
    fun dir(context: Context) = File(context.filesDir, "chats")

    /** What is in the files now, so that only changed chats are written. */
    private val written = HashMap<String, Int>()

    /** False when a chat could not be read. Then nothing that it may need is cleaned up. */
    var allRead = true
        private set

    private fun file(context: Context, id: String) = File(dir(context), id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(80).ifEmpty { "chat" } + ".json")

    fun loadAll(context: Context): MutableList<ChatSession> {
        moveOldFile(context)
        allRead = true
        val files = dir(context).listFiles().orEmpty().filter { it.name.endsWith(".json") || it.name.endsWith(".json.bak") }
            .map { File(it.path.removeSuffix(".bak")) }.distinct()
        // All at once, because reading many chats one after the other would hold up the start.
        val chats = files.parallelStream().map { f -> f to SafeFile.read(f) { chatOf(JSONObject(it)) } }.toArray().map {
            @Suppress("UNCHECKED_CAST")
            it as Pair<File, ChatSession?>
        }
        val list = mutableListOf<ChatSession>()
        for ((f, chat) in chats) {
            if (chat == null) {
                allRead = false
                // Not known any more, so that saving does not take it for a deleted chat.
                written.remove(f.path)
                continue
            }
            written[f.path] = chat.hashCode()
            list.add(chat)
        }
        list.sortByDescending { it.updatedAt }
        return list
    }

    /** Adds a chat of a backup, unless the one here is as new. ZIP files of it are in [zips] now. */
    fun add(context: Context, chat: JSONObject, zips: File): Boolean {
        val f = file(context, chat.optString("id").ifEmpty { return false })
        val there = SafeFile.read(f) { JSONObject(it).optLong("updatedAt") }
        if (there != null && there >= chat.optLong("updatedAt")) return false
        val messages = chat.optJSONArray("messages") ?: JSONArray()
        for (i in 0 until messages.length()) messages.getJSONObject(i).let { m ->
            val name = m.optString("zipPath").substringAfterLast('/')
            if (name.isNotEmpty()) m.put("zipPath", File(zips, name).path)
        }
        return SafeFile.write(f, chat.toString())
    }

    /** Older versions had all chats in one file. It goes only when every chat has its new file. */
    private fun moveOldFile(context: Context) {
        val old = File(context.filesDir, OLD_FILE)
        if (!old.exists()) return
        val moved = SafeFile.read(old) { text ->
            val all = JSONArray(text)
            (0 until all.length()).map { all.getJSONObject(it) }.all { o ->
                if (o.optString("id").isEmpty()) o.put("id", UUID.randomUUID().toString())
                val f = file(context, o.getString("id"))
                val there = SafeFile.read(f) { JSONObject(it).optLong("updatedAt") }
                there != null && there >= o.optLong("updatedAt") || SafeFile.write(f, o.toString())
            }
        }
        if (moved == true) old.delete()
        // A file that nobody can read stays, but is not tried again each time.
        else if (moved == null) old.renameTo(File(context.filesDir, "$OLD_FILE.broken"))
    }

    fun chatOf(obj: JSONObject): ChatSession {
        val msgs = mutableListOf<ChatMessage>()
        val msgArr = obj.optJSONArray("messages") ?: JSONArray()
        for (j in 0 until msgArr.length()) {
            val m = msgArr.getJSONObject(j)
            val zipPath = m.optString("zipPath", "")
            val zipFile = if (zipPath.isNotBlank()) File(zipPath).takeIf { it.exists() } else null
            msgs.add(
                ChatMessage(
                    id = m.optLong("id", System.nanoTime()),
                    isUser = m.optBoolean("isUser", false),
                    senderLabel = m.optString("senderLabel", "LimeAI"),
                    text = m.optString("text", ""),
                    zipFile = zipFile,
                    zipFileCount = m.optInt("zipFileCount", 0),
                    zipSaved = m.optBoolean("zipSaved", false),
                    summary = m.optString("summary", ""),
                    details = m.optString("details", ""),
                    engine = m.optInt("engine", -1),
                    steps = (m.optJSONArray("steps") ?: JSONArray()).let { a -> (0 until a.length()).map { a.getString(it) } },
                    heading = m.optString("heading", ""),
                    media = m.optString("media", ""),
                    group = m.optLong("group"),
                    helps = m.optBoolean("helps")
                )
            )
        }
        val urls = mutableListOf<String>()
        val urlArr = obj.optJSONArray("engineUrls") ?: JSONArray()
        for (k in 0 until urlArr.length()) {
            // DeepSeek had the place that Muse has now.
            urls.add(urlArr.optString(k, "").takeUnless { "deepseek" in it }.orEmpty())
        }
        while (urls.size < 4) urls.add(EngineConfigStore.defaults[urls.size].url)

        return ChatSession(
            id = obj.optString("id", UUID.randomUUID().toString()),
            title = obj.optString("title", "New Chat"),
            mode = obj.optInt("mode", MODE_TEAM),
            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
            messages = msgs,
            engineUrls = urls,
            pushRepo = obj.optString("pushRepo"),
            pushBranch = obj.optString("pushBranch"),
            pushSha = obj.optString("pushSha"),
            team = obj.optString("team"),
            projectId = obj.optString("projectId"),
            projectSeen = obj.optString("projectSeen"),
            pinned = obj.optBoolean("pinned"),
            accountChats = (obj.optJSONObject("accountChats") ?: JSONObject()).let { o ->
                o.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { it to o.getString(k) } }.toMap(mutableMapOf())
            },
            named = obj.optBoolean("named")
        )
    }

    fun jsonOf(s: ChatSession): JSONObject {
        val obj = JSONObject()
        obj.put("id", s.id)
        obj.put("title", s.title)
        obj.put("mode", s.mode)
        obj.put("updatedAt", s.updatedAt)
        obj.put("pushRepo", s.pushRepo)
        obj.put("pushBranch", s.pushBranch)
        obj.put("pushSha", s.pushSha)
        obj.put("team", s.team)
        obj.put("projectId", s.projectId)
        obj.put("projectSeen", s.projectSeen)
        obj.put("pinned", s.pinned)
        obj.put("accountChats", JSONObject().apply { s.accountChats.forEach { (k, v) -> put(k.toString(), v) } })
        obj.put("named", s.named)

        val msgArr = JSONArray()
        s.messages.forEach { m ->
            val mo = JSONObject()
            mo.put("id", m.id)
            mo.put("isUser", m.isUser)
            mo.put("senderLabel", m.senderLabel)
            mo.put("text", m.text)
            mo.put("zipPath", m.zipFile?.absolutePath ?: "")
            mo.put("zipFileCount", m.zipFileCount)
            mo.put("zipSaved", m.zipSaved)
            mo.put("summary", m.summary)
            mo.put("details", m.details)
            mo.put("engine", m.engine)
            if (m.steps.isNotEmpty()) mo.put("steps", JSONArray(m.steps))
            if (m.heading.isNotEmpty()) mo.put("heading", m.heading)
            if (m.media.isNotEmpty()) mo.put("media", m.media)
            if (m.group != 0L) mo.put("group", m.group)
            if (m.helps) mo.put("helps", true)
            msgArr.put(mo)
        }
        obj.put("messages", msgArr)

        val urlArr = JSONArray()
        s.engineUrls.forEach { urlArr.put(it) }
        obj.put("engineUrls", urlArr)
        return obj
    }

    /** Returns false when a chat could not be saved, such as on a full phone. */
    fun saveAll(context: Context, sessions: List<ChatSession>): Boolean {
        val now = sessions.associateBy { file(context, it.id).path }
        var good = true
        for ((path, chat) in now) {
            val stamp = chat.hashCode()
            if (written[path] == stamp) continue
            if (SafeFile.write(File(path), jsonOf(chat).toString())) written[path] = stamp else good = false
        }
        // Only chats that were here and are gone from the list. A file that could not be read stays.
        val here = dir(context).path + File.separator
        written.keys.filter { it.startsWith(here) && it !in now }.forEach {
            SafeFile.delete(File(it))
            written.remove(it)
        }
        return good
    }
}
