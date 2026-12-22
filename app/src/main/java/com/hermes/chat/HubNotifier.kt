// Hub inbox: le notifiche che i bot/cron pubblicano sul gateway (/v1/hub/notifications)
// arrivano come notification Android in tempo reale, e il tap apre la chat del run.
// Rumore: gli avvisi routine (severity info) stanno in tendina SENZA banner né suono
// (Matteo: l'app "si apre" mentre usa il telefono per fatti suoi). Solo error/critical/
// warning ottengono il banner (canale separato a HIGH, non modificabile in-place).
//
// Due vie, entrambe idempotenti perché la lettura è MARCATA SERVER-SIDE (read_at):
//  - loop a 60 s dentro il ChatViewModel quando l'app è viva (notifiche in tempo);
//  - PeriodicWorkRequest a 15 min quando l'app è chiusa (la coda del gateway è
//    persistente: un job notificato alle 21:28 arriva alla riapertura del telefono).
package com.hermes.chat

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
    val kind: String? = null,
    val category: String? = null,
    val automationId: String? = null,
    val runId: String? = null,
)

object HubNotifier {
    private const val CHANNEL_ID = "hermes_hub"
    private const val ALERT_CHANNEL_ID = "hermes_hub_alert"
    private const val WORK_NAME = "hub-inbox-poll"
    private val CRITICAL_SEVERITIES = setOf("error", "critical", "warning")

    /** Retrodata: più vecchio di così è rumore di fondo, si marca letto in silenzio.
     *  createdAt è epoch SECONDS (le notice del hub arrivano così, vedi InboxScreen):
     *  confrontare con ora-in-millis rendeva il test sempre vero = nessun avviso
     *     sarebbe mai arrivato. */
    private const val MAX_AGE_S = 48 * 3600.0

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // LOW = solo tendina, niente banner/suono: un avviso di cron non deve
        // interrompere ciò che l'utente sta facendo sul telefono.
        ensureQuietChannel(nm, CHANNEL_ID, "Avvisi dei bot", "Notifiche dei cron e dei bot in esecuzione sul server: solo in tendina, senza banner.")
        // I banner sono riservati alle severity critiche.
        ensureHighChannel(nm, ALERT_CHANNEL_ID, "Avvisi critici dei bot", "Solo errori dei cron e dei bot: questi sì che fanno banner.")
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

    /** Annulla il poll a app chiusa (toggle "Avvisi dei bot" spento). */
    fun cancel(context: Context) {
        runCatching { WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME) }
    }

    /**
     * Scarica gli item non letti e notifica quelli nuovi. Il client viene fornito
     * dal chiamante: runtime condiviso per il loop in-app, client proprio per il worker.
     */
    suspend fun pollAndNotify(context: Context, client: GatewayClient): Int {
        val items = runCatching { client.hubNotices() }.getOrNull() ?: return 0
        val now = System.currentTimeMillis() / 1000.0
        var posted = 0
        for (n in items) {
            if (now - n.createdAt > MAX_AGE_S) {
                // Vecchio: si marca letto senza svegliare l'utente.
                runCatching { client.markHubNoticeRead(n.id) }
                continue
            }
            // Solo ciò che è stato davvero postato diventa "letto": con le
            // notifiche disattivate la notice verrebbe consumata invisibilmente
            // per sempre. Se l'utente riattiva, le non-lette riappaiono (MAX_AGE_S).
            if (post(context, n)) {
                posted++
                // Marcare subito = nessun doppione tra loop in-app e worker.
                runCatching { client.markHubNoticeRead(n.id) }
            }
        }
        return posted
    }

    internal fun isApproval(n: HubNotice): Boolean {
        val kind = n.kind.orEmpty().lowercase()
        val category = n.category.orEmpty().lowercase()
        val title = n.title.lowercase()
        return kind == "approval" || category.contains("approv") ||
            title.contains("approv") || title.contains("permesso")
    }

    internal fun isAutomation(n: HubNotice): Boolean =
        !n.automationId.isNullOrBlank() || n.kind in setOf("cron", "automation", "scheduled")

    private fun post(context: Context, n: HubNotice): Boolean {
        if (!androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled())
            return false
        val settings = (context.applicationContext as? HermesChatApp)?.settings?.value
        if (settings?.notifyApprovals == false && isApproval(n)) return false
        if (settings?.notifyAutomations == false && isAutomation(n)) return false
        ensureChannels(context)
        val pm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Tap: la rotazione è la regola pura noticeDeepLinkUri (Models.kt): le
        // attività assistant/muse-*/bot-chat aprono il thread Assistente (con la
        // sessione del run come fallback ?s=), le altre aprono la chat del run.
        // Il profilo nel deep link fa selezionare il bot giusto PRIMA di aprire la
        // sessione: sessioni di altri profili lette col client sbagliato = chat vuota.
        val launch = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = android.net.Uri.parse(noticeDeepLinkUri(n))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pending = PendingIntent.getActivity(
            context, n.id.hashCode(), launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val nB = NotificationCompat.Builder(
            context,
            // Banner solo per severity critiche: il canale LOW non fa né suono né heads-up.
            if (n.severity.lowercase() in CRITICAL_SEVERITIES) ALERT_CHANNEL_ID else CHANNEL_ID,
        )
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle(n.title)
            .setContentText(n.message.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(n.message))
            .setAutoCancel(true)
            .setContentIntent(pending)
        if (n.severity.lowercase() in CRITICAL_SEVERITIES) nB.setPriority(NotificationCompat.PRIORITY_HIGH)
        return runCatching { pm.notify(n.id.hashCode(), nB.build()) }.isSuccess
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
