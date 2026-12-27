package com.lemonai.hub

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.zip.ZipInputStream

/** Uploads files to a repository, follows the build there and finds the APK it releases. */
class GitHubPublisher(context: Context) {

    /** Its message is written for the user. */
    class Problem(message: String) : Exception(message)

    data class Target(val repo: String, val branch: String)

    /** The newest commit of a branch. [modes] has every path with its file mode. */
    class Head(val sha: String, val treeSha: String, val modes: Map<String, String>) {
        val paths: Set<String> get() = modes.keys
    }

    class Upload(val sha: String, val url: String, val count: Int, val paths: Set<String>, val changed: Boolean)

    sealed interface Build {
        /** Nothing builds this repository. */
        data object None : Build
        data class Passed(val startedAt: String, val url: String) : Build
        data class Failed(val report: String, val url: String) : Build
        data class Cancelled(val url: String) : Build
        data class TooLong(val url: String) : Build
    }

    data class Release(val name: String, val url: String, val apkName: String, val apkUrl: String)

    private val token = GitHubSyncManager.getToken(context)

    /** Checks that the repository exists and accepts uploads from this account. */
    suspend fun open(repo: String, branch: String?): Target {
        val r = call("GET", "/repos/$repo")
        if (r.code == 404) throw Problem("GitHub has no repository $repo that this account can open.")
        val o = JSONObject(r.checked("open $repo"))
        val name = o.optString("full_name", repo)
        if (o.optJSONObject("permissions")?.optBoolean("push") == false) throw Problem("This GitHub account may not upload to $name.")
        if (o.optBoolean("archived")) throw Problem("$name is archived, so nothing can be uploaded to it.")
        return Target(name, branch ?: o.optString("default_branch", "main"))
    }

    /** Null for a repository without any commit. */
    suspend fun head(t: Target): Head? {
        val ref = call("GET", "/repos/${t.repo}/git/ref/heads/${path(t.branch)}")
        if (ref.code == 409) return null
        if (ref.code == 404) throw Problem("${t.repo} has no branch ${t.branch}.")
        val sha = JSONObject(ref.checked("open branch ${t.branch}")).getJSONObject("object").getString("sha")
        val commit = JSONObject(call("GET", "/repos/${t.repo}/git/commits/$sha").checked("read the latest commit"))
        val treeSha = commit.getJSONObject("tree").getString("sha")
        val tree = JSONObject(call("GET", "/repos/${t.repo}/git/trees/$treeSha?recursive=1").checked("read the file list")).getJSONArray("tree")
        val modes = (0 until tree.length()).map { tree.getJSONObject(it) }
            .filter { it.optString("type") == "blob" }.associate { it.getString("path") to it.optString("mode", "100644") }
        return Head(sha, treeSha, modes)
    }

    suspend fun readFile(t: Target, file: String): String? {
        val r = call("GET", "/repos/${t.repo}/contents/${path(file)}?ref=${GitHubSyncManager.enc(t.branch)}", accept = "application/vnd.github.raw+json")
        return if (r.code in 200..299) r.text else null
    }

    /** The whole project as one text for an AI, or null when it has no code yet. */
    suspend fun readProject(t: Target, head: Head): String? {
        if (head.paths.none { ProjectFiles.isReadable(it) && !it.endsWith(".md") && !it.endsWith(".txt") }) return null
        val r = call("GET", "/repos/${t.repo}/zipball/${head.sha}")
        if (r.code !in 200..299) throw Problem("Could not read the project in ${t.repo} (HTTP ${r.code}).")
        return withContext(Dispatchers.IO) {
            val files = mutableListOf<Pair<String, String>>()
            ZipInputStream(r.bytes.inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.substringAfter('/')
                    if (entry.isDirectory || !ProjectFiles.isReadable(name)) continue
                    files += name to zip.readBytes().toString(Charsets.UTF_8)
                }
            }
            buildString {
                append("Project ${t.repo}, branch ${t.branch}\n\nAll files:\n")
                head.paths.sorted().take(1500).forEach { append(it).append('\n') }
                // Small files first, so that one huge file cannot push out the rest.
                val (fits, skipped) = files.sortedBy { it.second.length }
                    .runningFold(Triple("", "", 0)) { sum, f -> Triple(f.first, f.second, sum.third + f.second.length) }
                    .drop(1).partition { it.third <= MAX_PROJECT_CHARS }
                fits.sortedBy { it.first }.forEach { append("\n===== ${it.first} =====\n").append(it.second.trimEnd()).append('\n') }
                if (skipped.isNotEmpty()) append("\nToo long to include: ${skipped.joinToString { it.first }}\n")
            }
        }
    }

    /** Adds all [files] as one commit on top of the branch. Nothing on the branch changes before the last step. */
    suspend fun upload(t: Target, files: Map<String, ByteArray>, message: String, note: (String) -> Unit): Upload {
        val api = "/repos/${t.repo}"
        note("Opening ${t.branch}")
        val head = head(t) ?: firstCommit(t)
        val all = files.toMutableMap()
        ProjectFiles.workflowFor(head.paths + files.keys)?.let { all["${ProjectFiles.WORKFLOWS}build.yml"] = it.toByteArray() }

        val items = JSONArray()
        all.entries.forEachIndexed { i, (file, bytes) ->
            note("${i + 1} of ${all.size}: $file")
            val blob = JSONObject().put("content", Base64.encodeToString(bytes, Base64.NO_WRAP)).put("encoding", "base64")
            val sha = JSONObject(call("POST", "$api/git/blobs", blob).checked("upload $file")).getString("sha")
            val mode = head.modes[file] ?: if (file.endsWith("gradlew")) "100755" else "100644"
            items.put(JSONObject().put("path", file).put("mode", mode).put("type", "blob").put("sha", sha))
        }
        note("Making the commit")
        val tree = JSONObject(
            call("POST", "$api/git/trees", JSONObject().put("base_tree", head.treeSha).put("tree", items)).checked("put the files together")
        ).getString("sha")
        val paths = head.paths + all.keys
        if (tree == head.treeSha) return Upload(head.sha, commitUrl(t, head.sha), all.size, paths, changed = false)

        val commit = JSONObject().put("message", message).put("tree", tree).put("parents", JSONArray().put(head.sha))
        val sha = JSONObject(call("POST", "$api/git/commits", commit).checked("make the commit")).getString("sha")
        call("PATCH", "$api/git/refs/heads/${path(t.branch)}", JSONObject().put("sha", sha).put("force", false))
            .checked("update branch ${t.branch}")
        return Upload(sha, commitUrl(t, sha), all.size, paths, changed = true)
    }

    /** GitHub takes the first file of an empty repository only this way. */
    private suspend fun firstCommit(t: Target): Head {
        val readme = Base64.encodeToString("# ${t.repo.substringAfter('/')}\n".toByteArray(), Base64.NO_WRAP)
        call("PUT", "/repos/${t.repo}/contents/README.md", JSONObject().put("message", "First commit").put("content", readme))
            .checked("start the empty repository")
        return head(t) ?: throw Problem("Could not start the empty repository ${t.repo}.")
    }

    /** Waits until every build of commit [sha] has ended. */
    suspend fun watch(t: Target, sha: String, note: (String) -> Unit): Build {
        var waited = 0
        var offline = 0
        var url = "https://github.com/${t.repo}/actions"
        while (waited < MAX_BUILD_SECONDS) {
            delay(POLL_SECONDS * 1000L)
            waited += POLL_SECONDS
            val r = try {
                call("GET", "/repos/${t.repo}/actions/runs?head_sha=$sha&per_page=30")
            } catch (e: Problem) {
                // A phone changes networks all the time, and the build goes on without it.
                if (++offline > 20) throw e
                note("Waiting for the internet")
                continue
            }
            offline = 0
            if (r.code == 401) r.checked("follow the build")
            val runs = if (r.code in 200..299) JSONObject(r.text).optJSONArray("workflow_runs") ?: JSONArray() else JSONArray()
            if (runs.length() == 0) {
                if (waited >= NO_BUILD_SECONDS) return Build.None
                note("Waiting for the build to start")
                continue
            }
            val list = (0 until runs.length()).map { runs.getJSONObject(it) }
            val open = list.firstOrNull { it.optString("status") != "completed" }
            url = (open ?: list[0]).optString("html_url", url)
            if (open != null) {
                note("${open.optString("name", "Build")}, ${waited / 60}:${"%02d".format(waited % 60)}")
                continue
            }
            val bad = list.filter { it.optString("conclusion") in FAILURES }
            if (bad.isNotEmpty()) return Build.Failed(bad.map { reportOf(t, it) }.joinToString("\n\n"), bad[0].optString("html_url", url))
            list.firstOrNull { it.optString("conclusion") == "cancelled" }?.let { return Build.Cancelled(it.optString("html_url", url)) }
            return Build.Passed(list.minOf { it.optString("created_at") }, url)
        }
        return Build.TooLong(url)
    }

    private suspend fun reportOf(t: Target, run: JSONObject): String {
        val name = run.optString("name", "Build")
        if (run.optString("conclusion") == "startup_failure") return "$name: GitHub could not read the workflow file ${run.optString("path")}."
        val jobs = JSONObject(call("GET", "/repos/${t.repo}/actions/runs/${run.getLong("id")}/jobs?per_page=50").checked("read the build")).getJSONArray("jobs")
        val failed = (0 until jobs.length()).map { jobs.getJSONObject(it) }.filter { it.optString("conclusion") in FAILURES }
        if (failed.isEmpty()) return "$name failed without a message. The workflow file is ${run.optString("path")}."
        return failed.take(3).map { job ->
            val steps = job.optJSONArray("steps") ?: JSONArray()
            val step = (0 until steps.length()).map { steps.getJSONObject(it) }.firstOrNull { it.optString("conclusion") == "failure" }?.optString("name")
            val log = call("GET", "/repos/${t.repo}/actions/jobs/${job.getLong("id")}/logs")
            val text = if (log.code in 200..299) BuildLog.summarize(log.text) else "GitHub did not give the log (HTTP ${log.code})."
            "$name, job ${job.optString("name")}${if (step == null) "" else ", step $step"}:\n$text"
        }.joinToString("\n\n")
    }

    /** The release with an APK that came out of a build started at [since]. */
    suspend fun findRelease(t: Target, since: String): Release? {
        repeat(4) { attempt ->
            if (attempt > 0) delay(5000)
            val r = call("GET", "/repos/${t.repo}/releases?per_page=10")
            if (r.code !in 200..299) return null
            val releases = JSONArray(r.text)
            for (i in 0 until releases.length()) {
                val o = releases.getJSONObject(i)
                if (o.optBoolean("draft")) continue
                val assets = o.optJSONArray("assets") ?: continue
                val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                    .firstOrNull { it.optString("name").endsWith(".apk", true) && it.optString("updated_at") >= since } ?: continue
                val name = o.optString("name").takeIf { it.isNotBlank() && it != "null" } ?: o.optString("tag_name")
                return Release(name, o.optString("html_url"), apk.optString("name"), apk.optString("browser_download_url"))
            }
        }
        return null
    }

    // ---------------------------------------------------------------- requests

    private fun commitUrl(t: Target, sha: String) = "https://github.com/${t.repo}/commit/$sha"

    private fun path(p: String) = p.split('/').joinToString("/") { GitHubSyncManager.enc(it).replace("+", "%20") }

    private fun GitHubSyncManager.Response.checked(what: String): String = when (code) {
        in 200..299 -> text
        401 -> throw Problem("The GitHub sign-in has expired. Disconnect GitHub in Settings and connect it again.")
        else -> {
            val reason = try { JSONObject(text).optString("message") } catch (_: org.json.JSONException) { "" }
            throw Problem("Could not $what (HTTP $code${if (reason.isEmpty()) "" else ", $reason"}).")
        }
    }

    /** Every request here can be repeated safely, so a short loss of the connection does not end the work. */
    private suspend fun call(
        method: String, path: String, body: JSONObject? = null, accept: String = "application/vnd.github+json"
    ): GitHubSyncManager.Response {
        var last: GitHubSyncManager.Response? = null
        repeat(3) { attempt ->
            if (attempt > 0) delay(2000L * attempt)
            last = try {
                val payload = body?.toString()
                withContext(Dispatchers.IO) { GitHubSyncManager.apiRequest(method, "https://api.github.com$path", token, payload, accept) }
            } catch (_: IOException) {
                null
            }
            last?.let { if (it.code < 500 && it.code != 429) return it }
        }
        return last ?: throw Problem("Could not reach GitHub. Check your internet connection.")
    }

    private companion object {
        const val POLL_SECONDS = 6
        const val NO_BUILD_SECONDS = 90
        const val MAX_BUILD_SECONDS = 45 * 60
        const val MAX_PROJECT_CHARS = 500_000
        val FAILURES = setOf("failure", "timed_out", "startup_failure")
    }
}
