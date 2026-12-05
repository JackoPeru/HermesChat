// Hub inbox: le notifiche che i bot/cron pubblicano sul gateway (/v1/hub/notifications)
// arrivano come notification Android in tempo reale, e il tap apre la chat del run.
//
// Due vie, entrambe idempotenti perché la lettura è MARCATA SERVER-SIDE (read_at):
//  - loop a 60 s dentro il ChatViewModel quando l'app è viva (notifiche in tempo);
//  - PeriodicWorkRequest a 15 min quando l'app è chiusa (la coda del gateway è
//    persistente: un job notificato alle 21:28 arriva alla riapertura del telefono).
package com.hermes.chat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Un item della inbox hub (GET /v1/hub/notifications). */
data class HubNotice(
    val id: String,
    val title: String,
    val message: String,
    val createdAt: Double,
    val sessionId: String,
    val profile: String,
    val severity: String,
)

object HubNotifier {
    private const val CHANNEL_ID = "hermes_hub"
    private const val WORK_NAME = "hub-inbox-poll"

    /** Retrodata: più vecchio di così è rumore di fondo, si marca letto in silenzio. */
    private const val MAX_AGE_MS = 48L * 3600_000L

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Avvisi dei bot",
                    NotificationManager.IMPORTANCE_DEFAULT, // cron e avvisi degli specialisti
                ).apply { description = "Notifiche dei cron e dei bot in esecuzione sul server." },
            )
        }
    }

    /** Pianifica il poll quando l'app è chiusa (idempotente: unique KEEP). */
    fun schedule(context: Context) {
        ensureChannels(context)
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            androidx.work.ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<HubPollWorker>(15, TimeUnit.MINUTES)
                .setConstraints(
                    androidx.work.Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build(),
        )
    }

    /**
     * Scarica gli item non letti e notifica quelli nuovi. Il client viene fornito
     * dal chiamante: runtime condiviso per il loop in-app, client proprio per il worker.
     */
    suspend fun pollAndNotify(context: Context, client: GatewayClient): Int {
        val items = runCatching { client.hubNotices() }.getOrNull() ?: return 0
        val now = System.currentTimeMillis()
        var posted = 0
        for (n in items) {
            if (now - n.createdAt > MAX_AGE_MS) {
                // Vecchio: si marca letto senza svegliare l'utente.
                runCatching { client.markHubNoticeRead(n.id) }
                continue
            }
            post(context, n)
            posted++
            // Marcare subito = nessun doppione tra loop in-app e worker.
            runCatching { client.markHubNoticeRead(n.id) }
        }
        return posted
    }

    private fun post(context: Context, n: HubNotice) {
        ensureChannels(context)
        val pm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Tap: apri l'app sulla chat del run del cron (nessun messaggio precompilato).
        // Il profilo nel deep link fa selezionare il bot giusto PRIMA di aprire la
        // sessione: sessioni di altri profili lette col client sbagliato = chat vuota.
        val launch = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = if (n.sessionId.isNotBlank()) {
                // Il profilo nel deep link fa selezionare il bot giusto PRIMA di aprire
                // la sessione: sessioni di altri profili lette col client sbagliato =
                // chat vuota.
                val q = n.profile.takeUnless { it.isBlank() || it == "default" }
                    ?.let { "?p=$it" } ?: ""
                android.net.Uri.parse("hermeschat://session/${n.sessionId}$q")
            } else {
                android.net.Uri.parse("hermeschat://new")
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pending = PendingIntent.getActivity(
            context, n.id.hashCode(), launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val nB = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle(n.title)
            .setContentText(n.message.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(n.message))
            .setAutoCancel(true)
            .setContentIntent(pending)
        if (n.severity == "error") nB.setPriority(NotificationCompat.PRIORITY_HIGH)
        pm.notify(n.id.hashCode(), nB.build())
    }
}

class HubPollWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as? HermesChatApp ?: return@withContext Result.retry()
        val config = app.configStore.load()
        if (!config.configured || !app.configStore.loadSettings().hubNotices) return@withContext Result.success()
        val client = GatewayClient(config)
        HubNotifier.pollAndNotify(applicationContext, client)
        Result.success()
    }
}
