package com.lemonai.hub

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Handles GitHub OAuth Device Flow login (code-based login without manual PAT creation),
 * repository listing and the requests to GitHub. [GitHubPublisher] uploads files.
 */
object GitHubSyncManager {

    private const val PREFS = "limeai_github_prefs"
    private const val KEY_CLIENT_ID = "oauth_client_id"
    private const val KEY_TOKEN = "access_token"
    private const val KEY_USERNAME = "username"
    private const val KEY_REPO = "selected_repo"
    private const val KEY_BRANCH = "selected_branch"
    private const val KEY_ALWAYS = "always_allowed"

    data class DeviceCodeResponse(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val expiresIn: Int,
        val interval: Int
    )

    data class RepoInfo(
        val fullName: String,
        val defaultBranch: String,
        val isPrivate: Boolean
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getClientId(ctx: Context): String = prefs(ctx).getString(KEY_CLIENT_ID, "").orEmpty()
    fun saveClientId(ctx: Context, clientId: String) {
        prefs(ctx).edit().putString(KEY_CLIENT_ID, clientId.trim()).apply()
    }

    fun getToken(ctx: Context): String = prefs(ctx).getString(KEY_TOKEN, "").orEmpty()
    fun getUsername(ctx: Context): String = prefs(ctx).getString(KEY_USERNAME, "").orEmpty()
    fun getSelectedRepo(ctx: Context): String =
        prefs(ctx).getString(KEY_REPO, "cybermusa/LemonAIHub").orEmpty().ifBlank { "cybermusa/LemonAIHub" }
    fun getSelectedBranch(ctx: Context): String =
        prefs(ctx).getString(KEY_BRANCH, "main").orEmpty().ifBlank { "main" }

    fun isConnected(ctx: Context): Boolean = getToken(ctx).isNotBlank()

    fun saveSession(ctx: Context, token: String, username: String) {
        prefs(ctx).edit()
            .putString(KEY_TOKEN, token.trim())
            .putString(KEY_USERNAME, username.trim())
            .apply()
    }

    fun saveRepoSelection(ctx: Context, repoFullName: String, branch: String) {
        prefs(ctx).edit()
            .putString(KEY_REPO, repoFullName.trim())
            .putString(KEY_BRANCH, branch.trim().ifBlank { "main" })
            .apply()
    }

    /** Repositories that get uploads without asking each time. */
    fun alwaysAllowed(ctx: Context): Set<String> = prefs(ctx).getStringSet(KEY_ALWAYS, emptySet()).orEmpty().toSet()
    fun allowAlways(ctx: Context, repo: String) {
        prefs(ctx).edit().putStringSet(KEY_ALWAYS, alwaysAllowed(ctx) + repo).apply()
    }
    fun askAgain(ctx: Context) = prefs(ctx).edit().remove(KEY_ALWAYS).apply()

    fun logout(ctx: Context) {
        prefs(ctx).edit()
            .remove(KEY_TOKEN)
            .remove(KEY_USERNAME)
            .remove(KEY_ALWAYS)
            .apply()
    }

    suspend fun requestDeviceCode(clientId: String): DeviceCodeResponse = withContext(Dispatchers.IO) {
        val form = "client_id=${enc(clientId.trim())}&scope=${enc("repo workflow")}"
        val (code, body) = httpRequest(
            method = "POST",
            urlStr = "https://github.com/login/device/code",
            headers = mapOf(
                "Accept" to "application/json",
                "Content-Type" to "application/x-www-form-urlencoded",
                "User-Agent" to "LimeAI-Android"
            ),
            body = form
        )
        if (code !in 200..299) {
            throw IllegalStateException("GitHub Device Flow error (HTTP $code): $body")
        }
        val json = JSONObject(body)
        if (json.has("error")) {
            val desc = json.optString("error_description", json.optString("error"))
            throw IllegalStateException(desc)
        }
        DeviceCodeResponse(
            deviceCode = json.getString("device_code"),
            userCode = json.getString("user_code"),
            verificationUri = json.optString("verification_uri", "https://github.com/login/device"),
            expiresIn = json.optInt("expires_in", 900),
            interval = json.optInt("interval", 5).coerceAtLeast(5)
        )
    }

    suspend fun pollAccessToken(
        clientId: String,
        deviceCode: String,
        intervalSec: Int,
        expiresInSec: Int
    ): String = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + expiresInSec * 1000L
        var pollDelayMs = intervalSec.coerceAtLeast(5) * 1000L

        while (System.currentTimeMillis() < deadline) {
            delay(pollDelayMs)
            val form = "client_id=${enc(clientId.trim())}" +
                "&device_code=${enc(deviceCode)}" +
                "&grant_type=${enc("urn:ietf:params:oauth:grant-type:device_code")}"
            // The phone often loses its connection for a moment while the browser is in front.
            val (code, body) = try {
                httpRequest(
                    method = "POST",
                    urlStr = "https://github.com/login/oauth/access_token",
                    headers = mapOf(
                        "Accept" to "application/json",
                        "Content-Type" to "application/x-www-form-urlencoded",
                        "User-Agent" to "LimeAI-Android"
                    ),
                    body = form
                )
            } catch (_: IOException) {
                continue
            }
            if (code !in 200..299) continue
            val json = JSONObject(body)
            val token = json.optString("access_token", "")
            if (token.isNotBlank()) return@withContext token

            when (json.optString("error", "")) {
                "authorization_pending" -> continue
                "slow_down" -> {
                    pollDelayMs += 5000L
                    continue
                }
                "expired_token" -> throw IllegalStateException("This code has expired. Get a new one.")
                "access_denied" -> throw IllegalStateException("The GitHub sign-in was cancelled.")
                else -> {
                    val desc = json.optString("error_description", json.optString("error", "Unknown error"))
                    throw IllegalStateException(desc)
                }
            }
        }
        throw IllegalStateException("This code has expired. Get a new one.")
    }

    suspend fun fetchAuthenticatedUser(token: String): String = withContext(Dispatchers.IO) {
        val (code, body) = apiRequest("GET", "https://api.github.com/user", token)
        if (code !in 200..299) {
            throw IllegalStateException("Could not read your GitHub account (HTTP $code)")
        }
        JSONObject(body).optString("login", "GitHubUser")
    }

    suspend fun fetchUserRepos(token: String): List<RepoInfo> = withContext(Dispatchers.IO) {
        val (code, body) = apiRequest(
            "GET",
            "https://api.github.com/user/repos?sort=updated&per_page=100&affiliation=owner,collaborator",
            token
        )
        if (code !in 200..299) {
            throw IllegalStateException("Could not load your repositories (HTTP $code)")
        }
        val arr = JSONArray(body)
        val out = mutableListOf<RepoInfo>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            out.add(
                RepoInfo(
                    fullName = obj.getString("full_name"),
                    defaultBranch = obj.optString("default_branch", "main"),
                    isPrivate = obj.optBoolean("private", false)
                )
            )
        }
        out
    }

    class Response(val code: Int, val bytes: ByteArray) {
        val text: String get() = String(bytes, Charsets.UTF_8)
        operator fun component1() = code
        operator fun component2() = text
    }

    fun apiRequest(
        method: String,
        urlStr: String,
        token: String,
        jsonBody: String? = null,
        accept: String = "application/vnd.github+json"
    ): Response {
        val headers = mutableMapOf(
            "Authorization" to "Bearer $token",
            "Accept" to accept,
            "X-GitHub-Api-Version" to "2022-11-28",
            "User-Agent" to "LimeAI-Android"
        )
        if (jsonBody != null) {
            headers["Content-Type"] = "application/json; charset=utf-8"
        }
        return httpRequest(method, urlStr, headers, jsonBody)
    }

    /** Sends one request. Tests put their own GitHub here. */
    internal var transport: (method: String, url: String, headers: Map<String, String>, body: String?) -> Response = ::send

    private fun httpRequest(method: String, urlStr: String, headers: Map<String, String>, body: String? = null): Response =
        transport(method, urlStr, headers, body)

    private fun send(method: String, urlStr: String, headers: Map<String, String>, body: String?): Response {
        var url = URL(urlStr)
        var sent = headers
        repeat(5) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 20000
                readTimeout = 60000
                instanceFollowRedirects = false
                sent.forEach { (k, v) -> setRequestProperty(k, v) }
                if (body != null) doOutput = true
            }
            try {
                if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val next = conn.getHeaderField("Location")
                if (code in setOf(301, 302, 307, 308) && next != null) {
                    val target = URL(url, next)
                    // Logs and archives live on other servers, which must not get the token.
                    if (target.host != url.host) sent = sent - "Authorization"
                    url = target
                } else {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    return Response(code, stream?.use { it.readBytes() } ?: ByteArray(0))
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}
