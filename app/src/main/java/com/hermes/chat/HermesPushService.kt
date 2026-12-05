package com.hermes.chat

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Ricevitore push FCM. Il payload è opaco (chiavi n/s/p/sev, zero contenuto):
 * qui serve solo il segnale "c'è un avviso sull'hub", e si va a pescare dalla
 * inbox hub con lo stesso percorso del poll (idempotente grazie a read_at
 * server-side). Il contenuto non passa mai da Google.
 *
 * Niente goAsync: IntentService non è più risolvibile con compileSdk 36. Se il
 * processo venisse fermato a metà fetch non cambia nulla: il poll periodico di
 * HubPollWorker riprende la notifica non letta al giro dopo.
 */
class HermesPushService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        pushScope.launch { runCatching { PushRegistrar.uploadToken(applicationContext) } }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        pushScope.launch {
            val app = applicationContext as? HermesChatApp ?: return@launch
            val cfg = app.configStore.load()
            if (!cfg.configured || !app.configStore.loadSettings().hubNotices) return@launch
            runCatching { HubNotifier.pollAndNotify(applicationContext, GatewayClient(cfg)) }
        }
    }

    companion object {
        private val pushScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
