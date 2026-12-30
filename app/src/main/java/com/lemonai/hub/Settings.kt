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

/** A chat in the user's own account at one of the AIs. */
data class AccountChat(val id: String, val title: String, val url: String)

/** Everything the user can choose, remembered between launches. */
class Settings(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("lime_ai_v2_prefs", Context.MODE_PRIVATE)

    var nightMode: Int
        get() = prefs.getInt("night_mode", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        set(v) = prefs.edit().putInt("night_mode", v).apply()

    /** [MODE_TEAM], [MODE_COMPARE] or an engine index. */
    var mode: Int
        get() = prefs.getInt("work_mode", MODE_TEAM)
        set(v) = prefs.edit().putInt("work_mode", v).apply()

    /** The AI that "Single AI" returns to. */
    var lastSingle: Int
        get() = prefs.getInt("last_single", EngineConfigStore.IDX_GEMINI)
        set(v) = prefs.edit().putInt("last_single", v).apply()

    /** Every video gets the next number, and with it another arrangement of the designs. */
    fun nextFilm(): Int = (prefs.getInt("film_number", (0..17).random()) + 1).also { prefs.edit().putInt("film_number", it).apply() }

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

    /** The page that videos are posted on, by its name on Facebook. */
    var facebookPage: String
        get() = prefs.getString("facebook_page", "").orEmpty()
        set(v) = prefs.edit().putString("facebook_page", v.trim()).apply()

    /** Reels say on Facebook that they were made with AI. */
    var aiLabel: Boolean
        get() = prefs.getBoolean("facebook_ai_label", false)
        set(v) = prefs.edit().putBoolean("facebook_ai_label", v).apply()

    /** The question for notifications comes only once. */
    var askedToNotify: Boolean
        get() = prefs.getBoolean("asked_notify", false)
        set(v) = prefs.edit().putBoolean("asked_notify", v).apply()

    /** The language that the microphone listens to, or empty for the one of the phone. */
    var voiceLanguage: String
        get() = prefs.getString("voice_language", "bn-BD").orEmpty()
        set(v) = prefs.edit().putString("voice_language", v).apply()

    /** The user agreed that ChatGPT writes down recordings, because the phone has no speech service. */
    var voiceByChatGpt: Boolean
        get() = prefs.getBoolean("voice_chatgpt", false)
        set(v) = prefs.edit().putBoolean("voice_chatgpt", v).apply()

    /** How big the text in the chats is, compared to the rest of the app. */
    var textSize: Float
        get() = prefs.getFloat("text_size", 1f)
        set(v) = prefs.edit().putFloat("text_size", v).apply()

    /** Texts that the user sends often. */
    var prompts: List<String>
        get() = try {
            JSONArray(prefs.getString("prompts", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } }
        } catch (_: org.json.JSONException) {
            emptyList()
        }
        set(v) = prefs.edit().putString("prompts", JSONArray(v).toString()).apply()

    /** The AIs that answer in a comparison. */
    var compareWith: List<Int>
        get() = prefs.getString("compare_with", null)?.split(',')?.mapNotNull { it.toIntOrNull() }?.filter { it in 0..EngineConfigStore.IDX_EXTRA }?.takeIf { it.size > 1 }
            ?: EngineConfigStore.defaults.map { it.index }
        set(v) = prefs.edit().putString("compare_with", v.sorted().joinToString(",")).apply()

    var teams: List<Team>
        get() = try {
            prefs.getString("teams", null)?.let { Team.current(Team.decode(JSONArray(it))) } ?: Team.READY
        } catch (_: org.json.JSONException) {
            Team.READY
        }
        set(v) = prefs.edit().putString("teams", Team.encode(v).toString()).apply()

    /** What went wrong at an AI the last time, until it answers again. */
    fun trouble(engine: Int): String =
        if (System.currentTimeMillis() - prefs.getLong("trouble_at_$engine", 0) > 24 * 3600_000L) "" else prefs.getString("trouble_$engine", "").orEmpty()

    fun setTrouble(engine: Int, what: String) =
        prefs.edit().putString("trouble_$engine", what).putLong("trouble_at_$engine", System.currentTimeMillis()).apply()

    /** What is worth taking to another phone. Never a sign-in. */
    fun forBackup(): JSONObject = JSONObject().put("name", userName).put("geminiModel", geminiModel).put("voiceLanguage", voiceLanguage).put("saveZip", autoSaveZip)
        .put("prompts", JSONArray(prompts)).put("teams", Team.encode(teams))

    fun fromBackup(o: JSONObject) {
        if (userName.isEmpty()) userName = o.optString("name")
        if (o.has("geminiModel")) geminiModel = o.getString("geminiModel")
        if (o.has("voiceLanguage")) voiceLanguage = o.getString("voiceLanguage")
        autoSaveZip = o.optBoolean("saveZip", autoSaveZip)
        o.optJSONArray("teams")?.let { a -> teams = (teams + Team.decode(a)).distinctBy { it.name } }
        o.optJSONArray("prompts")?.let { a -> prompts = (prompts + (0 until a.length()).map { a.getString(it) }).distinct() }
    }

    private fun chatsKey(engine: Int) = if (engine == EngineConfigStore.IDX_GEMINI) "gemini_recent" else "recent_$engine"

    /** The newest chats of an account, as they were when the list was read last. */
    fun recentChats(engine: Int): List<AccountChat> = try {
        val arr = JSONArray(prefs.getString(chatsKey(engine), "[]"))
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            AccountChat(o.getString("id"), o.getString("title"), o.getString("url"))
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun saveRecentChats(engine: Int, chats: List<AccountChat>) {
        val arr = JSONArray()
        chats.forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title).put("url", it.url)) }
        prefs.edit().putString(chatsKey(engine), arr.toString()).apply()
    }
}
