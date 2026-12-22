package com.hermes.chat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.net.toUri
import androidx.core.app.NotificationCompat

/**
 * Foreground service che tiene vivo il processo mentre un run SSE è attivo:
 * lo streaming (EventSource in ViewModel) sopravvive a schermo spento/app in
 * background, come ConversationStreamingService di ChatGPT. Al completamento
 * aggiorna la notifica e si ferma.
 *
 * minSdk = 28: niente rami SDK (startForegroundService esiste da 26).
 * startForeground è wrapped: un crash lì sarebbe un ANR dell'intera app, e la
 * foreground notification può fallire con policy di notifica dell'utente.
 */
class ChatService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DONE) {
            // Il segnale di fine run può RIAVVIARE un servizio già morto: chiamare
            // startForeground qui mostrerebbe per un istante la notifica fantasma
            // "Hermes sta rispondendo" per poi rimuoverla. Si notifica e basta.
            if (intent.getBooleanExtra(EXTRA_NOTIFY, true)) {
                postDone(this, intent.getStringExtra(EXTRA_TITLE), intent.getStringExtra(EXTRA_SESSION))
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (runCatching { startForeground(NOTIF_ID, runningNotification()) }.isFailure) {
            // startForeground fallito dopo startForegroundService: senza FGS il sistema
            // ammazza il processo con RemoteServiceException. Meglio fermarsi puliti.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+ (API 35): il tipo specialUse/dataSync ha un tetto di ore in FGS;
     * allo scadere il sistema chiama onTimeout e se non ci si ferma la notifica
     * sparisce e il processo viene ucciso. Qui il run è opzionale: si chiude puliti.
     */
    override fun onTimeout(timeoutId: Int) {
        stopSelf()
    }

    private fun runningNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_RUN)
            // smallIcon deve essere una silhouette monocromatica: ic_launcher nel
            // status bar diventa una macchia bianca. ic_mark è il logo vettoriale.
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle("Hermes sta rispondendo")
            .setContentText("Lo streaming continua anche con l'app in background.")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent(this, 0, null))
            .build()
    }

    companion object {
        private const val CHANNEL_RUN = "hermes_run"
        private const val CHANNEL_DONE = "hermes_done"
        private const val CHANNEL_APPROVAL = "hermes_approval"
        private const val NOTIF_ID = 42
        private const val DONE_NOTIF_ID = 43
        private const val ACTION_DONE = "com.hermes.chat.RUN_DONE"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SESSION = "session"
        private const val EXTRA_NOTIFY = "notify"

        fun ensureChannels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_RUN, "Sessione attiva", NotificationManager.IMPORTANCE_LOW),
            )
            ensureHighChannel(nm, CHANNEL_DONE, "Risposte completate", null)
            ensureHighChannel(nm, CHANNEL_APPROVAL, "Approvazioni richieste", null)
        }

        /**
         * Notifica "risposta completata". La sessione è nell'extra: il tap apre
         * diretta la chat completata (deep link hermeschat://session/<id>), non la home.
         */
        fun postDone(ctx: Context, title: String?, sessionId: String?) {
            // Con le notifiche disattivate notify() è un buco silenzioso.
            if (!androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
            val tag = sessionId ?: "done"
            val n = NotificationCompat.Builder(ctx, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_mark)
                .setContentTitle("Risposta completata")
                .setContentText(title ?: "Apri HermesChat per leggerla")
                .setAutoCancel(true)
                // id per sessione: un "finito" di un'altra run non ne schiaccia uno vivo.
                .setContentIntent(openAppIntent(ctx, tag.hashCode(), sessionId))
                .build()
            runCatching { ctx.getSystemService(NotificationManager::class.java).notify(tag.hashCode(), n) }
        }

        /** Notifica di approval con apertura diretta della chat che attende la scelta. */
        fun notifyApproval(ctx: Context, sessionId: String?, title: String?, detail: String?) {
            if (!androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
            ensureChannels(ctx)
            val tag = "approval_${sessionId.orEmpty()}"
            val n = NotificationCompat.Builder(ctx, CHANNEL_APPROVAL)
                .setSmallIcon(R.drawable.ic_mark)
                .setContentTitle("Approvazione richiesta")
                .setContentText(detail?.take(140) ?: title ?: "Hermes attende una tua scelta")
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail ?: title.orEmpty()))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openAppIntent(ctx, tag.hashCode(), sessionId))
                .build()
            runCatching { ctx.getSystemService(NotificationManager::class.java).notify(tag.hashCode(), n) }
        }

        private fun openAppIntent(ctx: Context, requestCode: Int, sessionId: String?): PendingIntent {
            val i = Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            // requestCode distinto: due PendingIntent con lo stesso code e
            // FLAG_UPDATE_CURRENT si sovrascrivono e il tap aprirebbe l'intenta sbagliata.
            if (sessionId != null) i.data = "hermeschat://session/$sessionId".toUri()
            return PendingIntent.getActivity(
                ctx, requestCode, i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        fun start(ctx: Context) {
            // Da background (Android 12+) startForegroundService può lanciare
            // ForegroundServiceStartNotAllowedException: è un degrado, non un crash.
            runCatching { ctx.startForegroundService(Intent(ctx, ChatService::class.java)) }
        }

        /**
         * Notifica "risposta completata" SENZA toccare il servizio: usata quando
         * restano altre run vive (il foreground service deve restare su, ma la
         * risposta appena finita non deve perdere la sua notifica).
         */
        fun notifyDone(ctx: Context, sessionId: String?, title: String?) {
            ensureChannels(ctx)
            postDone(ctx, title, sessionId)
        }

        fun finished(ctx: Context, sessionId: String?, title: String?, notify: Boolean = true) {
            val i = Intent(ctx, ChatService::class.java).setAction(ACTION_DONE)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_SESSION, sessionId)
                .putExtra(EXTRA_NOTIFY, notify)
            // Se il servizio non c'è più (timeout FGS di Android 15, uccisione di
            // sistema) startForegroundService può essere rifiutato da Android 12+:
            // la notifica di fine run non deve andarci persa, si posta diretta.
            if (runCatching { ctx.startForegroundService(i) }.isFailure) {
                if (notify) {
                    ensureChannels(ctx)
                    postDone(ctx, title, sessionId)
                }
            }
        }
    }
}

/**
 * L'importance di un canale esistente è immutabile (createNotificationChannel non
 * la aggiorna): sugli impianti creati quando il canale era DEFAULT va cancellato e
 * ricreato a HIGH una sola volta, altrimenti l'heads-up banner non esce mai e
 * l'utente sente solo la vibrazione. Se l'utente aveva silenziato il canale a mano
 * l'impostazione si perde: trade-off accettato, il toggle in-app resta autoritativo.
 */
internal fun ensureHighChannel(nm: NotificationManager, id: String, name: String, description: String?) {
    val existing = nm.getNotificationChannel(id)
    if (existing != null && existing.importance >= NotificationManager.IMPORTANCE_HIGH) return
    if (existing != null) nm.deleteNotificationChannel(id)
    nm.createNotificationChannel(
        NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH).apply {
            description?.let { this.description = it }
        },
    )
}

/**
 * Speculare a ensureHighChannel: l'importance di un canale esistente è immutabile,
 * quindi per rendere silenzioso un canale creato HIGH va cancellato e ricreato a
 * LOW una sola volta (LOW = nessuna testa-a-vista, nessun suono, solo tendina).
 * L'utente che voleva quel canale a HIGH perde l'impostazione: è la richiesta
 * esplicita ("non aprirmi l'app mentre uso il telefono"), non un trade-off.
 */
internal fun ensureQuietChannel(nm: NotificationManager, id: String, name: String, description: String?) {
    val existing = nm.getNotificationChannel(id)
    if (existing != null && existing.importance <= NotificationManager.IMPORTANCE_LOW) return
    if (existing != null) nm.deleteNotificationChannel(id)
    nm.createNotificationChannel(
        NotificationChannel(id, name, NotificationManager.IMPORTANCE_LOW).apply {
            description?.let { this.description = it }
        },
    )
}
