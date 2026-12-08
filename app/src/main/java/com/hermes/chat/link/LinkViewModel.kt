package com.hermes.chat.link

import android.app.Application
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hermes.chat.HermesChatApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Stato client della sessione Link: macchina a stati ([LinkStateMachine]),
 * approvazioni ricevute dal gateway via req `request_permission` (lista live,
 * approve/deny via HTTP), timeline operazioni (in-memory, non persistita: dopo
 * un kill dell'app riparte vuota, dichiarato e basta), emergency stop = POST
 * /v1/link/disconnect immediato + revoca locale.
 *
 * La chiave Bearer è quella della config gateway dell'app: non viene mai messa
 * nello stato esposto né nei log/timeline.
 */

data class LinkApproval(
    val id: String,
    val op: String,
    val argsHash: String,
    val expiresAtEpochSec: Double?,
    val receivedAtMs: Long,
)

enum class LinkTimelineKind { CONNECT, SESSION, APPROVAL, ERROR, STOP }

data class LinkTimelineEvent(val tsMs: Long, val kind: LinkTimelineKind, val text: String)

data class LinkUiState(
    val session: LinkSessionState = LinkSessionState.IDLE,
    val gatewayUrl: String = "",
    val sessionId: String = "",
    val conversationId: String = "",
    val deviceId: String = "",
    val approvals: List<LinkApproval> = emptyList(),
    val timeline: List<LinkTimelineEvent> = emptyList(),
    /** Ultimo payload status/capabilities dal gateway (JsonObject grezzo). */
    val status: JsonObject? = null,
    val capabilities: JsonObject? = null,
    val lastError: String? = null,
) {
    /** Il pulsante Emergency Stop è sempre visibile ma utile solo qui. */
    val canEmergencyStop: Boolean
        get() = session == LinkSessionState.PAIRING || session == LinkSessionState.ACTIVE ||
            session == LinkSessionState.ERROR
    val canConnect: Boolean get() = session == LinkSessionState.IDLE || session == LinkSessionState.ERROR
    val canDisconnect: Boolean get() = session == LinkSessionState.ACTIVE
}

class LinkViewModel(app: Application) : AndroidViewModel(app) {

    private val hermesApp = app as HermesChatApp
    private val repo = LinkRepository(app) { gatewayToken() }
    private val machine = LinkStateMachine()
    private val client = LinkClient(viewModelScope)

    private val _ui = MutableStateFlow(LinkUiState(gatewayUrl = repo.linkUrl()))
    val ui: StateFlow<LinkUiState> = _ui.asStateFlow()

    /** True tra una closeCleanly avviata e il suo onSessionEnded: distinguere
     *  la disconnessione utente da una caduta del transport. */
    @Volatile private var localCloseInFlight = false

    val deviceId: String = "android-" + (
        Settings.Secure.getString(getApplication<Application>().contentResolver, Settings.Secure.ANDROID_ID)
            ?: "unknown"
        )

    private suspend fun gatewayToken(): String = hermesApp.configStore.load().token

    // ------------------------------------------------------------ azioni UI --

    fun saveUrl(url: String) {
        runCatching { repo.saveLinkUrl(url) }
            .onSuccess { _ui.update { s -> s.copy(gatewayUrl = repo.linkUrl(), lastError = null) } }
            .onFailure { e -> banner(e.message ?: "URL non valido") }
    }

    /** Unica via di riattivazione dopo un errore: richiesta utente esplicita. */
    fun connect() = viewModelScope.launch {
        if (!machine.canApply(LinkEvent.ConnectRequested)) {
            banner("connessione non possibile dallo stato ${machine.state}")
            return@launch
        }
        val url = repo.linkUrl()
        if (url.isBlank()) {
            banner("URL gateway Link non configurato")
            return@launch
        }
        val token = gatewayToken()
        if (token.isBlank()) {
            banner("chiave gateway non configurata: impostarla in Impostazioni")
            return@launch
        }
        machine.apply(LinkEvent.ConnectRequested)
        publish()
        timeline(LinkTimelineKind.CONNECT, "connessione a $url (${client.sessionId})")
        LinkService.start(getApplication())
        runCatching { client.connect(url, deviceId, token, handler) }
            .onFailure { e ->
                applyEvent(LinkEvent.TransportFailed(HlkErrorCode.BAD_REQUEST, e.message))
            }
    }

    /** Disconnessione volontaria: NON è una revoca, si torna a IDLE. */
    fun disconnect() = viewModelScope.launch {
        if (!machine.canApply(LinkEvent.DisconnectRequested)) return@launch
        localCloseInFlight = true
        client.closeCleanly(deviceId) // onSessionEnded completerà la transizione
        timeline(LinkTimelineKind.SESSION, "disconnessione richiesta")
    }

    /**
     * Emergency stop: POST disconnect IMMANCABILE e immediato (non si aspetta
     * il WS), revoca locale della sessione, servizio fermato. revoked è
     * terminale: si riparte solo da una nuova sessione/pairing.
     */
    fun emergencyStop() {
        if (machine.state == LinkSessionState.REVOKED) return
        viewModelScope.launch {
            applyEvent(LinkEvent.Revoked("emergency stop"))
            client.revoke("emergency stop")
            LinkService.stop(getApplication())
            _ui.update { s -> s.copy(approvals = emptyList()) }
            timeline(LinkTimelineKind.STOP, "EMERGENCY STOP: sessione revocata")
            runCatching { repo.disconnect() }
                .onFailure { e -> banner("disconnect HTTP non riuscito: ${e.message}") }
        }
    }

    fun approve(approvalId: String) = resolveApproval(approvalId, approved = true)
    fun deny(approvalId: String) = resolveApproval(approvalId, approved = false)

    private fun resolveApproval(approvalId: String, approved: Boolean) = viewModelScope.launch {
        val approval = _ui.value.approvals.firstOrNull { it.id == approvalId } ?: return@launch
        runCatching { repo.approval(approval.op, null, approved) }
            .onSuccess {
                _ui.update { s -> s.copy(approvals = s.approvals.filterNot { it.id == approvalId }) }
                timeline(
                    LinkTimelineKind.APPROVAL,
                    if (approved) "approvata ${approval.op} (${approval.id})" else "rifiutata ${approval.op} (${approval.id})",
                )
            }
            .onFailure { e -> banner("approvazione non registrata: ${e.message}") }
    }

    /** Aggiorna card dispositivo + capacità via HTTP (mai simulati). */
    fun refresh() = viewModelScope.launch {
        runCatching { repo.status() }
            .onSuccess { status -> _ui.update { s -> s.copy(status = status, lastError = null) } }
            .onFailure { e -> banner("status: ${e.message}") }
        runCatching { repo.capabilities() }
            .onSuccess { caps -> _ui.update { s -> s.copy(capabilities = caps) } }
            .onFailure { e -> banner("capabilities: ${e.message}") }
    }

    fun dismissBanner() = _ui.update { s -> s.copy(lastError = null) }

    // -------------------------------------------------- transport handler --

    private val handler = object : LinkClient.Handler {
        override fun onOpen() {
            applyEvent(LinkEvent.SessionEstablished)
            timeline(LinkTimelineKind.SESSION, "sessione attiva sid=${client.sessionId}")
        }

        override fun onServerFrame(env: HlkEnvelope) {
            when (env.type) {
                HlkType.EVT -> timeline(LinkTimelineKind.SESSION, "evt ${env.op?.wire ?: "senza op"} seq=${env.seq}")
                HlkType.ACK -> Unit // conferma hb: il dettaglio non interessa la UI
                else -> Unit
            }
        }

        override fun onServerRequest(env: HlkEnvelope) {
            if (env.op != HlkOp.REQUEST_PERMISSION) {
                timeline(LinkTimelineKind.ERROR, "req non supportata: ${env.op?.wire}")
                return
            }
            val args = env.args ?: return
            val id = args.strOrNull("id") ?: env.cid
            val op = args.strOrNull("op") ?: "unknown"
            val argsHash = args.strOrNull("args_hash") ?: ""
            val expiresAt = args["expires_at"]?.jsonPrimitive?.doubleOrNull
            _ui.update { s ->
                if (s.approvals.any { it.id == id }) s else s.copy(
                    approvals = s.approvals + LinkApproval(id, op, argsHash, expiresAt, System.currentTimeMillis()),
                )
            }
            timeline(LinkTimelineKind.APPROVAL, "richiesta approvazione: $op ($id)")
        }

        override fun onSessionEnded(code: HlkErrorCode, reason: String?) {
            if (localCloseInFlight) {
                localCloseInFlight = false
                applyEvent(LinkEvent.DisconnectRequested)
                LinkService.stop(getApplication())
                return
            }
            if (code == HlkErrorCode.CANCELLED && reason == "revoked") {
                applyEvent(LinkEvent.Revoked(reason))
                LinkService.stop(getApplication())
                return
            }
            applyEvent(LinkEvent.TransportFailed(code, reason))
        }
    }

    // ------------------------------------------------------------- interno --

    private fun applyEvent(event: LinkEvent) {
        try {
            machine.apply(event)
        } catch (_: LinkTransitionException) {
            // Stato già coerente (es. TransportFailed dopo una revoca): nessuna
            // transizione inventata, al massimo un banner.
            if (event is LinkEvent.TransportFailed) banner("evento scartato (${event.code.wire}): ${event.reason}")
        }
        if (machine.state == LinkSessionState.REVOKED || machine.state == LinkSessionState.IDLE) {
            LinkService.stop(getApplication())
        }
        publish()
    }

    private fun publish() {
        _ui.update { s ->
            s.copy(
                session = machine.state,
                sessionId = client.sessionId,
                conversationId = repo.conversationId(),
                deviceId = deviceId,
            )
        }
    }

    private fun banner(message: String) = _ui.update { s -> s.copy(lastError = message) }

    private fun timeline(kind: LinkTimelineKind, text: String) = _ui.update { s ->
        s.copy(timeline = (s.timeline + LinkTimelineEvent(System.currentTimeMillis(), kind, text)).takeLast(TIMELINE_MAX))
    }

    private fun JsonObject.strOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        private const val TIMELINE_MAX = 200
    }
}
