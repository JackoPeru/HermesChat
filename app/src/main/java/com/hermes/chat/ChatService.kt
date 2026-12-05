package com.hermes.chat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Foreground service che tiene vivo il processo mentre un run SSE è attivo:
 * lo streaming (EventSource in ViewModel) sopravvive a schermo spento/app in
 * background, come ConversationStreamingService di ChatGPT. Al completamento
 * aggiorna la notifica e si ferma.
 */
class ChatService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_RUN, "Sessione attiva", NotificationManager.IMPORTANCE_LOW),
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_DONE, "Risposte completate", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, runningNotification())
        if (intent?.action == ACTION_DONE) {
            if (intent.getBooleanExtra(EXTRA_NOTIFY, true)) notifyDone(intent.getStringExtra(EXTRA_TITLE))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun runningNotification(): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_RUN)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Hermes sta rispondendo")
            .setContentText("Lo streaming continua anche con l'app in background.")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent())
        return builder.build()
    }

    private fun notifyDone(title: String?) {
        val n = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Risposta completata")
            .setContentText(title ?: "Apri HermesChat per leggerla")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(DONE_NOTIF_ID, n)
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val CHANNEL_RUN = "hermes_run"
        private const val CHANNEL_DONE = "hermes_done"
        private const val NOTIF_ID = 42
        private const val DONE_NOTIF_ID = 43
        private const val ACTION_DONE = "com.hermes.chat.RUN_DONE"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_NOTIFY = "notify"

        fun start(ctx: Context) {
            val i = Intent(ctx, ChatService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun finished(ctx: Context, title: String?, notify: Boolean = true) {
            val i = Intent(ctx, ChatService::class.java).setAction(ACTION_DONE)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_NOTIFY, notify)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}
