package com.lemonai.hub

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipInputStream

/**
 * Handles GitHub OAuth Device Flow login (code-based login without manual PAT creation),
 * repository listing, and atomic single-commit ZIP unzip + push using the GitHub Git Trees API.
 */
object GitHubSyncManager {

    private const val PREFS = "limeai_github_prefs"
    private const val KEY_CLIENT_ID = "oauth_client_id"
    private const val KEY_TOKEN = "access_token"
    private const val KEY_USERNAME = "username"
    private const val KEY_REPO = "selected_repo"
    private const val KEY_BRANCH = "selected_branch"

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

    data class PushResult(
        val success: Boolean,
        val message: String,
        val commitUrl: String = "",
        val fileCount: Int = 0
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

    fun logout(ctx: Context) {
        prefs(ctx).edit()
            .remove(KEY_TOKEN)
            .remove(KEY_USERNAME)
            .apply()
    }

    /** True for requests like "push it to GitHub", in English or Bengali. The caller still asks first. */
    fun isGitHubPushCommand(prompt: String): Boolean {
        val lower = prompt.lowercase()
        if (lower.length > 120 || GITHUB_WORDS.none { it in lower }) return false
        return PUSH_WORDS.any { it in lower }
    }

    private val GITHUB_WORDS = listOf("github", "git hub", "\u0997\u09BF\u099F\u09B9\u09BE\u09AC")

    private val PUSH_WORDS = listOf(
        "push", "upload", "update", "unzip", "deploy", "commit", "sync",
        "\u0986\u09AA\u09A1\u09C7\u099F", // update
        "\u0986\u09AA\u09B2\u09CB\u09A1", // upload
        "\u09AA\u09C1\u09B6", // push
        "\u0986\u09A8\u099C\u09BF\u09AA", // unzip
        "\u09AA\u09BE\u09A0\u09BE\u0993", // send
        "\u09A6\u09BE\u0993" // give, as in "do it for me"
    )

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

    /**
     * Unzips the local ZIP archive in memory and pushes all files to GitHub in ONE atomic commit.
     */
    suspend fun pushZipToGitHub(
        ctx: Context,
        zipFile: File,
        ownerRepo: String,
        branch: String,
        commitMessage: String,
        onProgress: (String) -> Unit
    ): PushResult = withContext(Dispatchers.IO) {
        val token = getToken(ctx)
        if (token.isBlank()) {
            return@withContext PushResult(false, "Connect your GitHub account first.")
        }
        if (!zipFile.exists()) {
            return@withContext PushResult(false, "${zipFile.name} is no longer on this phone.")
        }

        // Each step first checks for Stop, so a stopped push never reaches the branch.
        suspend fun step(text: String) {
            currentCoroutineContext().ensureActive()
            withContext(Dispatchers.Main) { onProgress(text) }
        }

        try {
            step("Opening the ZIP")
            val extractedFiles = extractZipEntries(zipFile)
            if (extractedFiles.isEmpty()) {
                return@withContext PushResult(false, "There are no files in the ZIP to push.")
            }

            val baseApi = "https://api.github.com/repos/$ownerRepo"

            // 1. Get latest commit SHA of target branch
            step("Checking branch $branch")
            val (refCode, refBody) = apiRequest("GET", "$baseApi/git/ref/heads/$branch", token)
            if (refCode !in 200..299) {
                return@withContext PushResult(
                    false,
                    "Could not open $ownerRepo, branch $branch (HTTP $refCode). The repository needs at least one file."
                )
            }
            val latestCommitSha = JSONObject(refBody).getJSONObject("object").getString("sha")

            // 2. Get base tree SHA
            val (commitCode, commitBody) = apiRequest("GET", "$baseApi/git/commits/$latestCommitSha", token)
            if (commitCode !in 200..299) {
                return@withContext PushResult(false, "Could not read the latest commit (HTTP $commitCode).")
            }
            val baseTreeSha = JSONObject(commitBody).getJSONObject("tree").getString("sha")

            // 3. Upload each file as a Git Blob
            val treeItems = JSONArray()
            val total = extractedFiles.size
            extractedFiles.forEachIndexed { idx, (relPath, bytes) ->
                step("Uploading ${idx + 1} of $total: $relPath")
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val blobPayload = JSONObject().apply {
                    put("content", b64)
                    put("encoding", "base64")
                }
                val (blobCode, blobBody) = apiRequest("POST", "$baseApi/git/blobs", token, blobPayload.toString())
                if (blobCode !in 200..299) {
                    return@withContext PushResult(false, "Could not upload $relPath (HTTP $blobCode).")
                }
                val blobSha = JSONObject(blobBody).getString("sha")
                treeItems.put(
                    JSONObject().apply {
                        put("path", relPath)
                        put("mode", "100644")
                        put("type", "blob")
                        put("sha", blobSha)
                    }
                )
            }

            // 4. Create new Tree on top of base_tree
            step("Putting the files together")
            val treePayload = JSONObject().apply {
                put("base_tree", baseTreeSha)
                put("tree", treeItems)
            }
            val (treeCode, treeBody) = apiRequest("POST", "$baseApi/git/trees", token, treePayload.toString())
            if (treeCode !in 200..299) {
                return@withContext PushResult(false, "GitHub did not accept the files (HTTP $treeCode).")
            }
            val newTreeSha = JSONObject(treeBody).getString("sha")

            // 5. Create atomic single commit
            step("Making the commit")
            val newCommitPayload = JSONObject().apply {
                put("message", commitMessage)
                put("tree", newTreeSha)
                put("parents", JSONArray().put(latestCommitSha))
            }
            val (ncCode, ncBody) = apiRequest("POST", "$baseApi/git/commits", token, newCommitPayload.toString())
            if (ncCode !in 200..299) {
                return@withContext PushResult(false, "Could not make the commit (HTTP $ncCode).")
            }
            val newCommitSha = JSONObject(ncBody).getString("sha")

            // 6. Fast-forward branch ref to new commit
            step("Updating branch $branch")
            val patchPayload = JSONObject().apply {
                put("sha", newCommitSha)
                put("force", false)
            }
            val (patchCode, _) = apiRequest("PATCH", "$baseApi/git/refs/heads/$branch", token, patchPayload.toString())
            if (patchCode !in 200..299) {
                return@withContext PushResult(false, "Could not update branch $branch (HTTP $patchCode).")
            }

            val commitUrl = "https://github.com/$ownerRepo/commit/$newCommitSha"
            PushResult(
                success = true,
                message = "Pushed ${if (total == 1) "1 file" else "$total files"} to $ownerRepo, branch $branch.",
                commitUrl = commitUrl,
                fileCount = total
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PushResult(false, "Could not push to GitHub: ${e.message ?: "unknown error"}")
        }
    }

    private fun extractZipEntries(zipFile: File): List<Pair<String, ByteArray>> {
        val rawEntries = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(FileInputStream(zipFile)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val cleanName = entry.name.replace("\\", "/").trimStart('/')
                if (!entry.isDirectory &&
                    cleanName.isNotBlank() &&
                    !cleanName.startsWith("__MACOSX/") &&
                    !cleanName.endsWith(".DS_Store") &&
                    !cleanName.contains("..") &&
                    cleanName != ZipPackager.RESPONSE_FILE
                ) {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var read: Int
                    while (zis.read(buf).also { read = it } != -1) {
                        out.write(buf, 0, read)
                    }
                    rawEntries.add(cleanName to out.toByteArray())
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        if (rawEntries.isEmpty()) return emptyList()

        // Strip redundant single wrapper directory (e.g. "MyProject/app/..." -> "app/...")
        // while keeping standard root folders like "app", "src", ".github" intact.
        val reservedRoots = setOf("app", "src", ".github", "res", "public", "lib", "components", "gradle")
        val firstSegments = rawEntries.mapNotNull { (path, _) ->
            val slash = path.indexOf('/')
            if (slash > 0) path.substring(0, slash) else null
        }.toSet()

        val allNested = rawEntries.all { (path, _) -> path.contains('/') }
        if (allNested && firstSegments.size == 1) {
            val topDir = firstSegments.first()
            if (topDir.lowercase() !in reservedRoots) {
                val prefix = "$topDir/"
                return rawEntries.map { (path, bytes) -> path.removePrefix(prefix) to bytes }
            }
        }
        return rawEntries
    }

    private fun apiRequest(
        method: String,
        urlStr: String,
        token: String,
        jsonBody: String? = null
    ): Pair<Int, String> {
        val headers = mutableMapOf(
            "Authorization" to "Bearer $token",
            "Accept" to "application/vnd.github+json",
            "X-GitHub-Api-Version" to "2022-11-28",
            "User-Agent" to "LimeAI-Android"
        )
        if (jsonBody != null) {
            headers["Content-Type"] = "application/json; charset=utf-8"
        }
        return httpRequest(method, urlStr, headers, jsonBody)
    }

    private fun httpRequest(
        method: String,
        urlStr: String,
        headers: Map<String, String>,
        body: String? = null
    ): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20000
            readTimeout = 30000
            doInput = true
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
            }
        }
        try {
            if (body != null) {
                conn.outputStream.use { os ->
                    os.write(body.toByteArray(Charsets.UTF_8))
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}
