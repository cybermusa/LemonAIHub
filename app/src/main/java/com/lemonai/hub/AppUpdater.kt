package com.lemonai.hub

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageInstaller
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.LayoutInflater
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object AppUpdater {

    const val REPO = "cybermusa/LemonAIHub"
    const val FILE = "apk"
    private const val RELEASES_API = "https://api.github.com/repos/$REPO/releases/latest"

    private data class ReleaseInfo(
        val tagName: String,
        val buildNumber: Int,
        val notes: String,
        val apkUrl: String,
        val apkName: String,
        /** Empty for releases that name none. */
        val sha256: String
    )

    /** A release that waits until the user has allowed LimeAI to install apps. */
    private var waiting: ReleaseInfo? = null
    private var progress: androidx.appcompat.app.AlertDialog? = null

    fun checkForUpdate(
        activity: Activity,
        scope: CoroutineScope,
        showNoUpdateToast: Boolean = false
    ) {
        scope.launch {
            val latest = withContext(Dispatchers.IO) { fetchLatestRelease() }
            if (latest == null) {
                if (showNoUpdateToast) {
                    Toast.makeText(activity, "Could not check for updates.", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }

            val isNewer = if (latest.buildNumber > 0) {
                latest.buildNumber > BuildConfig.VERSION_CODE
            } else {
                latest.tagName != "v${BuildConfig.VERSION_NAME}"
            }

            if (!isNewer) {
                if (showNoUpdateToast) {
                    Toast.makeText(activity, "LimeAI is already up to date (${BuildConfig.VERSION_NAME})", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }

            if (activity.isFinishing || activity.isDestroyed) return@launch

            MaterialAlertDialogBuilder(activity)
                .setTitle("Update available (${latest.tagName})")
                .setMessage(latest.notes.ifBlank { "A newer version of LimeAI is ready to install." })
                .setCancelable(true)
                .setPositiveButton("Update") { _, _ -> start(activity, scope, latest) }
                .setNegativeButton("Later", null)
                .show()
        }
    }

    private fun fetchLatestRelease(): ReleaseInfo? {
        return try {
            val conn = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 10000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "LimeAI-Android")
            }
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "")
            val notes = json.optString("body", "")
            val assets = json.optJSONArray("assets") ?: return null

            var apkUrl = ""
            var apkName = "LimeAI-update.apk"
            var sha256 = ""
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url", "")
                    apkName = name
                    sha256 = asset.optString("digest").removePrefix("sha256:").takeIf { it.length == 64 }.orEmpty()
                    break
                }
            }
            if (apkUrl.isBlank()) return null

            val trailingNum = tag.split(".").lastOrNull()?.toIntOrNull() ?: 0
            ReleaseInfo(tag, trailingNum, notes, apkUrl, apkName, sha256)
        } catch (_: Exception) {
            null
        }
    }

    /** One tap: asks once to be allowed to install, then downloads and installs. */
    private fun start(activity: Activity, scope: CoroutineScope, release: ReleaseInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            waiting = release
            Toast.makeText(activity, "Turn on 'Allow from this source' once, then come back.", Toast.LENGTH_LONG).show()
            val page = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
            if (runCatching { activity.startActivity(page) }.isSuccess) return
        }
        downloadAndInstall(activity, scope, release)
    }

    /** The user is back from the page where installing is allowed. */
    fun resume(activity: Activity, scope: CoroutineScope) {
        val release = waiting ?: return
        waiting = null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.packageManager.canRequestPackageInstalls()) {
            downloadAndInstall(activity, scope, release)
        }
    }

    private fun downloadAndInstall(
        activity: Activity,
        scope: CoroutineScope,
        release: ReleaseInfo
    ) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_update_progress, null)
        val tvLabel = view.findViewById<TextView>(R.id.tvUpdateProgressLabel)
        val pb = view.findViewById<ProgressBar>(R.id.pbUpdateDownload)

        val progressDialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Updating LimeAI (${release.tagName})")
            .setView(view)
            .setCancelable(false)
            .create()
        progressDialog.show()
        progress = progressDialog

        scope.launch {
            val apkFile = withContext(Dispatchers.IO) {
                try {
                    val outDir = File(activity.cacheDir, "updates").apply { mkdirs() }
                    val dest = File(outDir, release.apkName)
                    if (dest.exists()) dest.delete()

                    val conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = true
                        connectTimeout = 15000
                        readTimeout = 30000
                        setRequestProperty("User-Agent", "LimeAI-Android")
                    }
                    if (conn.responseCode !in 200..299) return@withContext null

                    val total = conn.contentLengthLong
                    conn.inputStream.use { input ->
                        FileOutputStream(dest).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var downloaded = 0L
                            var lastPct = -1
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                if (total > 0) {
                                    val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        withContext(Dispatchers.Main) {
                                            pb.progress = pct
                                            tvLabel.text = "Downloading... $pct%"
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (release.sha256.isNotEmpty() && sha256(dest) != release.sha256) null else dest
                } catch (_: Exception) {
                    null
                }
            }

            if (apkFile == null || !apkFile.exists()) {
                closeProgress()
                Toast.makeText(activity, "Download failed. Please try again.", Toast.LENGTH_LONG).show()
                return@launch
            }

            // Android 12 and newer can replace an app by itself, without a second question.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                tvLabel.text = "Installing. LimeAI closes for a moment."
                progressDialog.setCancelable(true)
                val taken = withContext(Dispatchers.IO) { runCatching { install(activity.applicationContext, apkFile) }.isSuccess }
                if (taken) return@launch
            }
            closeProgress()
            launchApkInstaller(activity, apkFile)
        }
    }

    fun closeProgress() {
        progress?.let { if (it.isShowing) runCatching { it.dismiss() } }
        progress = null
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    fun install(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        // An earlier try that was never answered.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, file.length()).use { to ->
                file.inputStream().use { it.copyTo(to) }
                session.fsync(to)
            }
            val answer = Intent(context, InstallReceiver::class.java).putExtra(FILE, file.path)
            // Mutable: Android adds its answer to the intent.
            session.commit(PendingIntent.getBroadcast(context, id, answer, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE).intentSender)
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { from ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = from.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Android's own install screen, for older phones and for those that refuse the quiet way. */
    fun launchApkInstaller(activity: Context, apkFile: File) {
        if (activity is Activity && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(
                activity,
                "Allow 'Install unknown apps' for LimeAI, then tap Check for updates again.",
                Toast.LENGTH_LONG
            ).show()
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(settingsIntent)
            return
        }

        try {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apkFile)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(installIntent)
        } catch (e: Exception) {
            Toast.makeText(activity, "Could not launch installer: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
