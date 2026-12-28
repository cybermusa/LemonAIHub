package com.lemonai.hub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ChatSession(
    val id: String = UUID.randomUUID().toString(),
    var title: String = "New Chat",
    /** [MODE_TEAM], or the engine index this chat talks to directly. */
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

object ChatSessionStore {
    private const val FILE_NAME = "limeai_sessions.json"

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

    fun loadAll(context: Context): MutableList<ChatSession> {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val list = mutableListOf<ChatSession>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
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
                            media = m.optString("media", "")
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

                list.add(
                    ChatSession(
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
                )
            }
            list.sortByDescending { it.updatedAt }
            list
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveAll(context: Context, sessions: List<ChatSession>) {
        try {
            val arr = JSONArray()
            // Chats that the user put somewhere stay, however old they are.
            val (kept, loose) = sessions.sortedByDescending { it.updatedAt }.partition { it.pinned || it.projectId.isNotEmpty() }
            (kept + loose.take(40)).forEach { s ->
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
                    msgArr.put(mo)
                }
                obj.put("messages", msgArr)

                val urlArr = JSONArray()
                s.engineUrls.forEach { urlArr.put(it) }
                obj.put("engineUrls", urlArr)
                arr.put(obj)
            }
            File(context.filesDir, FILE_NAME).writeText(arr.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }
}
