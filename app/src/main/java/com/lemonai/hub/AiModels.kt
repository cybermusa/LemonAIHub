package com.lemonai.hub

import android.content.Context
import java.io.File

data class AiEngineConfig(
    val index: Int,
    val name: String,
    var url: String
)

data class ChatMessage(
    val id: Long = System.nanoTime(),
    val isUser: Boolean,
    val senderLabel: String,
    val text: String,
    val zipFile: File? = null,
    val zipFileCount: Int = 0,
    val zipSaved: Boolean = false,
    /** One line about how the answer was made, for example "Gemini". */
    val summary: String = "",
    /** Longer notes shown when the summary is tapped. */
    val details: String = "",
    /** The AI that wrote this answer, or -1. */
    val engine: Int = -1,
    /** What the AI said about its work before the answer. */
    val steps: List<String> = emptyList(),
    /** One line of the AI about all of it, or blank. */
    val heading: String = "",
    /** Pictures and videos that the user sent with it, written like those in answers. */
    val media: String = "",
    /** The question that several AIs answered, as the number of its message, or 0. Only in a comparison. */
    val group: Long = 0,
    /** It was made for another AI that asked for it. */
    val helps: Boolean = false
) {
    companion object {
        /** Sender label of small grey notices. The older app versions used the other two. */
        const val STATUS = "LimeAI Status"
        /** Not a message. It stands in the list where the names of the AIs are shown over their answers. */
        const val TABS = "LimeAI Tabs"
        private val STATUS_LABELS = setOf(STATUS, "LimeAI Watchdog", "LimeAI")
    }

    val isTabs: Boolean get() = senderLabel == TABS
    val isStatus: Boolean get() = !isUser && zipFile == null && senderLabel in STATUS_LABELS
}

object EngineConfigStore {
    private const val PREFS = "lime_ai_v2_prefs"

    const val IDX_CHATGPT = 0
    const val IDX_GEMINI = 1
    const val IDX_CLAUDE = 2
    const val IDX_EXTRA = 3

    val defaults = listOf(
        AiEngineConfig(IDX_CHATGPT, "ChatGPT", "https://chatgpt.com"),
        AiEngineConfig(IDX_GEMINI, "Gemini", "https://gemini.google.com"),
        AiEngineConfig(IDX_CLAUDE, "Claude", "https://claude.ai"),
        AiEngineConfig(IDX_EXTRA, "Muse", "https://muse.ai/")
    )

    fun loadEngines(context: Context): MutableList<AiEngineConfig> {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return defaults.map { d ->
            AiEngineConfig(
                index = d.index,
                name = d.name,
                // Muse took the place of DeepSeek, whose address can still be saved.
                url = p.getString("url_${d.index}", null)?.takeIf { "deepseek" !in it } ?: d.url
            )
        }.toMutableList()
    }

    fun saveEngines(context: Context, list: List<AiEngineConfig>) {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        list.forEach { item ->
            e.putString("url_${item.index}", item.url.trim().ifEmpty { defaults[item.index].url })
        }
        e.apply()
    }

    /** Restores the default web addresses and leaves every other setting alone. */
    fun resetUrls(context: Context): MutableList<AiEngineConfig> {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        defaults.forEach { e.remove("url_${it.index}") }
        e.apply()
        return defaults.map { it.copy() }.toMutableList()
    }
}
