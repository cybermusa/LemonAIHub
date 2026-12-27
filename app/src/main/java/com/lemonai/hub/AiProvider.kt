package com.lemonai.hub

import android.content.Context

data class AiProvider(
    val index: Int,
    var name: String,
    var url: String
)

object AiProviderStore {
    private const val PREFS_NAME = "lemon_ai_hub_prefs"

    val defaultProviders = listOf(
        AiProvider(0, "ChatGPT", "https://chatgpt.com"),
        AiProvider(1, "Claude", "https://claude.ai"),
        AiProvider(2, "Gemini", "https://gemini.google.com"),
        AiProvider(3, "DeepSeek", "https://chat.deepseek.com")
    )

    fun load(context: Context): MutableList<AiProvider> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return defaultProviders.map { def ->
            AiProvider(
                index = def.index,
                name = prefs.getString("name_${def.index}", def.name) ?: def.name,
                url = prefs.getString("url_${def.index}", def.url) ?: def.url
            )
        }.toMutableList()
    }

    fun save(context: Context, providers: List<AiProvider>) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        providers.forEach { p ->
            editor.putString("name_${p.index}", p.name.trim().ifEmpty { defaultProviders[p.index].name })
            editor.putString("url_${p.index}", p.url.trim().ifEmpty { defaultProviders[p.index].url })
        }
        editor.apply()
    }

    fun reset(context: Context): MutableList<AiProvider> {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
        return defaultProviders.map { it.copy() }.toMutableList()
    }
}
