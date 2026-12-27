package com.lemonai.hub

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import org.json.JSONArray
import org.json.JSONObject

class LimeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppCompatDelegate.setDefaultNightMode(Settings(this).nightMode)
    }
}

data class GeminiChat(val id: String, val title: String, val url: String)

/** Everything the user can choose, remembered between launches. */
class Settings(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("lime_ai_v2_prefs", Context.MODE_PRIVATE)

    var nightMode: Int
        get() = prefs.getInt("night_mode", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        set(v) = prefs.edit().putInt("night_mode", v).apply()

    /** [MODE_TEAM] or an engine index. */
    var mode: Int
        get() = prefs.getInt("work_mode", MODE_TEAM)
        set(v) = prefs.edit().putInt("work_mode", v).apply()

    /** The AI that "Single AI" returns to. */
    var lastSingle: Int
        get() = prefs.getInt("last_single", EngineConfigStore.IDX_GEMINI)
        set(v) = prefs.edit().putInt("last_single", v).apply()

    var userName: String
        get() = prefs.getString("user_name", "").orEmpty()
        set(v) = prefs.edit().putString("user_name", v.trim()).apply()

    var autoSaveZip: Boolean
        get() = prefs.getBoolean("auto_save_zip", true)
        set(v) = prefs.edit().putBoolean("auto_save_zip", v).apply()

    /** Blank means "leave Gemini's own model choice alone". */
    var geminiModel: String
        get() = prefs.getString("gemini_model_keyword", "Neon").orEmpty()
        set(v) = prefs.edit().putString("gemini_model_keyword", v.trim()).apply()

    var recentGeminiChats: List<GeminiChat>
        get() = try {
            val arr = JSONArray(prefs.getString("gemini_recent", "[]"))
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                GeminiChat(o.getString("id"), o.getString("title"), o.getString("url"))
            }
        } catch (_: Exception) {
            emptyList()
        }
        set(v) {
            val arr = JSONArray()
            v.forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title).put("url", it.url)) }
            prefs.edit().putString("gemini_recent", arr.toString()).apply()
        }
}
