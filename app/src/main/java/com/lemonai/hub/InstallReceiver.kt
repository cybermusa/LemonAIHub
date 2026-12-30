package com.lemonai.hub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast
import androidx.core.content.IntentCompat
import java.io.File

/** What Android says about an update that [AppUpdater] handed to it, and that the new version is here. */
class InstallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // The downloaded file has done its work.
            val folder = File(context.cacheDir, "updates")
            if (!folder.exists()) return
            folder.deleteRecursively()
            // Android does not let an app open itself from here, so a note brings the user back.
            TaskService.tell(context, "LimeAI is updated", "Version ${BuildConfig.VERSION_NAME}. Tap to open.", "update")
            return
        }
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> Unit
            // Some phones ask all the same.
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                AppUpdater.closeProgress()
                val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                runCatching { context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            else -> {
                AppUpdater.closeProgress()
                if (status == PackageInstaller.STATUS_FAILURE_ABORTED) return
                val file = intent.getStringExtra(AppUpdater.FILE)?.let(::File)
                if (file?.exists() == true) AppUpdater.launchApkInstaller(context, file)
                else Toast.makeText(context, "The update could not be installed.", Toast.LENGTH_LONG).show()
            }
        }
    }
}
