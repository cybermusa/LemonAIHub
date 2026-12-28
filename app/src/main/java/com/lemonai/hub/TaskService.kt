package com.lemonai.hub

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Keeps the app alive while AIs work in its chats, so that the user can leave and gets told when they are done. */
class TaskService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android ends an app that does not do this, even when the work is over already.
        val shown = workNote(this)
        try {
            ServiceCompat.startForeground(this, WORK_ID, shown, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: RuntimeException) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (!wanted) stopSelf()
        else if (wakeLock == null) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LimeAI:work").apply { acquire(2 * 60 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        running = false
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val QUIET = "github_work"
        private const val RESULT = "github_result"
        private const val WORK_ID = 1
        private const val RESULT_ID = 2
        /** The number of the chat that a notification is about. */
        const val CHAT = "chat"
        /** How many chats are working. */
        private var chats = 0
        private var wanted = false
        private var running = false

        fun start(context: Context, working: Int) {
            val changed = chats != working
            chats = working
            if (wanted) {
                if (changed && running && canNotify(context)) try {
                    NotificationManagerCompat.from(context).notify(WORK_ID, workNote(context))
                } catch (_: SecurityException) {
                }
                return
            }
            wanted = true
            try {
                ContextCompat.startForegroundService(context, Intent(context, TaskService::class.java))
            } catch (_: RuntimeException) {
                // Not allowed from the background. The work still goes on while the app is open.
                wanted = false
            }
        }

        fun stop(context: Context) {
            wanted = false
            if (running) context.stopService(Intent(context, TaskService::class.java))
        }

        fun canNotify(context: Context) =
            android.os.Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        fun tell(context: Context, title: String, text: String, chat: String) {
            if (!canNotify(context)) return
            try {
                NotificationManagerCompat.from(context).notify(chat, RESULT_ID, notification(context, title, text, RESULT, chat))
            } catch (_: SecurityException) {
            }
        }

        fun clear(context: Context) = NotificationManagerCompat.from(context).cancelAll()

        private fun workNote(context: Context) = notification(
            context, if (chats > 1) "LimeAI is working in $chats chats" else "LimeAI is working",
            "You can use other apps in the meantime.", QUIET
        )

        private fun notification(context: Context, title: String, text: String, channel: String, chat: String = ""): Notification {
            val quiet = channel == QUIET
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    channel,
                    if (quiet) "Work in progress" else "Answers and results",
                    if (quiet) NotificationManager.IMPORTANCE_LOW else NotificationManager.IMPORTANCE_HIGH
                )
            )
            val open = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(CHAT, chat)
            return NotificationCompat.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(context, chat.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .setOngoing(quiet)
                .setAutoCancel(!quiet)
                .build()
        }
    }
}
