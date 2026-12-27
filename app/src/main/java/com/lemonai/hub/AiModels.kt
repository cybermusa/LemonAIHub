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
    val zipFileCount: Int = 0
)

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
        AiEngineConfig(IDX_EXTRA, "DeepSeek", "https://chat.deepseek.com")
    )

    fun loadEngines(context: Context): MutableList<AiEngineConfig> {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return defaults.map { d ->
            AiEngineConfig(
                index = d.index,
                name = d.name,
                url = p.getString("url_${d.index}", d.url) ?: d.url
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

    fun loadGeminiModelKeyword(context: Context): String {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return p.getString("gemini_model_keyword", "Neon") ?: "Neon"
    }

    fun saveGeminiModelKeyword(context: Context, keyword: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("gemini_model_keyword", keyword.trim().ifEmpty { "Neon" })
            .apply()
    }

    fun resetAll(context: Context): MutableList<AiEngineConfig> {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        return defaults.map { it.copy() }.toMutableList()
    }
}
