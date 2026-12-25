package com.hermes.chat.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.hermes.chat.MainActivity
import com.hermes.chat.R

/**
 * Foreground service che tiene viva la sessione Link mentre il transport WS è
 * attivo (manifest: foregroundServiceType="connectedDevice"). Notifica su canale
 * DIVERSO da quello della chat ("hermes_link") e con id DIVERSO da 42/43
 * (quelli sono di ChatService): nessuna collisione tra le due notifiche ongoing.
 * Si ferma da solo alla disconnect/revoca della sessione.
 */
class LinkService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (runCatching { startForeground(NOTIF_ID, sessionNotification()) }.isFailure) {
            // Come ChatService: senza FGS il sistema ammazza il processo, meglio
            // fermarsi puliti che provocare un RemoteServiceException.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun sessionNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_LINK)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle("Hermes Link attivo")
            .setContentText("Sessione verso il gateway Link in corso.")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, REQ_OPEN,
                    Intent(this, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()

    companion object {
        private const val CHANNEL_LINK = "hermes_link"
        /** NON 42/43: those belong to ChatService (run + done). */
        private const val NOTIF_ID = 44
        private const val REQ_OPEN = 44
        private const val ACTION_STOP = "com.hermes.chat.link.STOP"

        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val existing = nm.getNotificationChannel(CHANNEL_LINK)
            if (existing == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_LINK, "Sessione Hermes Link", NotificationManager.IMPORTANCE_LOW),
                )
            }
        }

        fun start(ctx: Context) {
            // Da background (Android 12+) può essere rifiutato: è un degrado
            // (la sessione WS resta), non un crash.
            runCatching { ctx.startForegroundService(Intent(ctx, LinkService::class.java)) }
        }

        fun stop(ctx: Context) {
            // stopService non chiede il permesso di avvio FGS: da background
            // (Android 12+) startForegroundService(ACTION_STOP) può essere
            // rifiutato e la notifica "Hermes Link attivo" resterebbe appesa.
            runCatching { ctx.stopService(Intent(ctx, LinkService::class.java)) }
        }
    }
}
