package com.hermes.chat.link

import android.app.Application
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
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

/** Profilo attack attivo: nasce dal grant del gateway; la scadenza è assolutizzata
 *  localmente al momento della risposta (now + expires_in_s), mai inventata. */
data class LinkActiveProfile(
    val id: String,
    val scopes: List<String>,
    val expiresAtMs: Long,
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
    /** Profili attack dichiarati attivi dal gateway (fonte: grant/list Profiles). */
    val attackProfiles: List<LinkActiveProfile> = emptyList(),
    /** Ultimo payload status/capabilities dal gateway (JsonObject grezzo). */
    val status: JsonObject? = null,
    val capabilities: JsonObject? = null,
    /** Stato del gate locale per lo sblocco remoto (SharedPreferences locali,
     *  mai il PIN): TRUE solo se salvato/abilitato davvero nell'app. */
    val pinStored: Boolean = false,
    val unlockAllowed: Boolean = false,
    /** Grant automatici del profilo attacco (finestra oraria, no secret). */
    val autoGrant: AutoGrantConfig = AutoGrantConfig(),
    val lastAutoGrantMs: Long = 0L,
    val lastError: String? = null,
) {
    /** Il pulsante Emergency Stop è sempre visibile ma utile solo qui. */
    val canEmergencyStop: Boolean
        get() = session == LinkSessionState.PAIRING || session == LinkSessionState.ACTIVE ||
            session == LinkSessionState.ERROR
    val canConnect: Boolean get() = session == LinkSessionState.IDLE || session == LinkSessionState.ERROR
    val canDisconnect: Boolean get() = session == LinkSessionState.ACTIVE

    /** Profili non ancora scaduti secondo l'orologio locale: la UI mostra solo
     *  questi; la revoca vera la decide il gateway. */
    fun liveAttackProfiles(nowMs: Long = System.currentTimeMillis()): List<LinkActiveProfile> =
        attackProfiles.filter { it.expiresAtMs > nowMs }
}

class LinkViewModel(app: Application) : AndroidViewModel(app) {

    private val repo: LinkRepository = LinkRepository(app) { repo.linkKey() }
    private val machine = LinkStateMachine()
    /** Ricreato a ogni connect: il sid arriva dal gateway, non dal client. */
    private var client: LinkClient? = null

    private val _ui = MutableStateFlow(
        LinkUiState(
            gatewayUrl = repo.linkUrl(),
            pinStored = LinkPinStore.hasPin(getApplication()),
            unlockAllowed = LinkPinStore.isUnlockAllowed(getApplication()),
        ),
    )
    val ui: StateFlow<LinkUiState> = _ui.asStateFlow()

    init {
        // La pill Stop della patina esegue la stessa disconnessione del pulsante UI.
        LinkVeil.onStopPressed = { disconnect() }
        // Grant automatici: loop sempre presente, decide LinkAutoGrant (puro).
        val appCtx = getApplication<Application>()
        _ui.update { s -> s.copy(autoGrant = LinkAutoGrant.load(appCtx),
                                 lastAutoGrantMs = LinkAutoGrant.lastRunMs(appCtx)) }
        viewModelScope.launch {
            while (true) {
                delay(AUTO_GRANT_TICK_MS)
                autoGrantTick()
            }
        }
    }

    /** Un tick di grant automatico: legge i profili dal gateway (fonte di
     *  verità), poi applica la decisione pura. Nessun effetto se spento/fuori
     *  finestra/sessione non attiva: il costo è un GET ogni minuto, solo qui. */
    private suspend fun autoGrantTick() {
        val ctx = getApplication<Application>()
        val cfg = LinkAutoGrant.load(ctx)
        if (!cfg.enabled) return
        val sid = client?.sessionId ?: return
        if (machine.state != LinkSessionState.ACTIVE) return
        val nowMs = System.currentTimeMillis()
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val profiles = runCatching { repo.profiles(sid) }.getOrNull() ?: return
        val d = LinkAutoGrant.decide(cfg, hour, nowMs, profiles,
                                     LinkAutoGrant.suppressedUntilMs(ctx))
        when (d.action) {
            LinkAutoGrant.Action.NONE -> Unit
            LinkAutoGrant.Action.GRANT -> runCatching {
                repo.grantProfile(sid, ATTACK_SCOPES, ATTACK_TTL_S)
            }.onSuccess { p ->
                LinkAutoGrant.markRun(ctx)
                _ui.update { s ->
                    s.copy(attackProfiles = s.attackProfiles.filterNot { it.id == p.id } + p,
                           lastAutoGrantMs = System.currentTimeMillis())
                }
                timeline(LinkTimelineKind.SESSION,
                    "grant automatico ${p.id} (finestra ${cfg.startHour}:00–${cfg.endHour}:00)")
            }
            LinkAutoGrant.Action.RENEW -> runCatching {
                repo.renewProfile(sid, d.profileId!!)
            }.onSuccess { p ->
                LinkAutoGrant.markRun(ctx)
                _ui.update { s ->
                    s.copy(attackProfiles = s.attackProfiles.map { if (it.id == p.id) p else it },
                           lastAutoGrantMs = System.currentTimeMillis())
                }
                timeline(LinkTimelineKind.SESSION, "rinnovo automatico ${p.id}")
            }
        }
    }

    fun setAutoGrant(cfg: AutoGrantConfig) {
        val ctx = getApplication<Application>()
        LinkAutoGrant.save(ctx, cfg)
        _ui.update { s -> s.copy(autoGrant = cfg, lastError = null) }
        if (cfg.enabled) viewModelScope.launch { autoGrantTick() }
    }

    override fun onCleared() {
        LinkVeil.onStopPressed = null
        LinkVeil.cancel()
        super.onCleared()
    }

    /** True tra una closeCleanly avviata e il suo onSessionEnded: distinguere
     *  la disconnessione utente da una caduta del transport. */
    @Volatile private var localCloseInFlight = false

    val deviceId: String = "android-" + (
        Settings.Secure.getString(getApplication<Application>().contentResolver, Settings.Secure.ANDROID_ID)
            ?: "unknown"
        )

    private suspend fun linkKey(): String = repo.linkKey()

    // ------------------------------------------------------------ azioni UI --

    fun saveUrl(url: String) {
        runCatching { repo.saveLinkUrl(url) }
            .onSuccess { _ui.update { s -> s.copy(gatewayUrl = repo.linkUrl(), lastError = null) } }
            .onFailure { e -> banner(e.message ?: "URL non valido") }
    }

    fun saveKey(key: String) {
        repo.saveLinkKey(key)
        _ui.update { s -> s.copy(lastError = null) }
    }

    /** Unica via di riattivazione dopo un errore: richiesta utente esplicita.
     *  Flusso reale HLK/0.1: sessione creata dal gateway, transizioni dichiarate
     *  dal telefono (punto di mediazione), transport WS con il sid del gateway. */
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
        val key = linkKey()
        if (key.isBlank()) {
            banner("chiave del gateway Link non configurata: impostarla qui nella sezione Link")
            return@launch
        }
        machine.apply(LinkEvent.ConnectRequested)
        publish()
        val sid = runCatching { repo.createSession(deviceId, DEFAULT_LEVEL) }
            .getOrElse { e ->
                applyEvent(LinkEvent.TransportFailed(HlkErrorCode.BAD_REQUEST, e.message))
                banner("creazione sessione: ${e.message}")
                return@launch
            }
        // Il consenso locale è già avvenuto: è l'utente che ha premuto Connect.
        // (La sessione nasce IDLE nel gateway: la prima transizione legale è PAIRING.)
        runCatching { repo.transition(sid, "PAIRING") }
            .onFailure { e -> banner("transizione pairing: ${e.message}") }
        runCatching { repo.transition(sid, "AWAITING_CONSENT") }
            .onFailure { e -> banner("transizione consenso: ${e.message}") }
        runCatching { repo.transition(sid, "CONNECTING") }
            .onFailure { e -> banner("transizione connecting: ${e.message}") }
        timeline(LinkTimelineKind.CONNECT, "sessione $sid creata dal gateway, trasporto in corso")
        LinkService.start(getApplication())
        val c = LinkClient(
            scope = viewModelScope,
            gatewaySid = sid,
            ops = PhoneOps(getApplication()),
        )
        client = c
        runCatching { c.connect(url, deviceId, key, handler) }
            .onFailure { e ->
                applyEvent(LinkEvent.TransportFailed(HlkErrorCode.BAD_REQUEST, e.message))
            }
    }

    /** Disconnessione volontaria: NON è una revoca, si torna a IDLE. */
    fun disconnect() = viewModelScope.launch {
        if (!machine.canApply(LinkEvent.DisconnectRequested)) return@launch
        val c = client
        if (c == null) {
            applyEvent(LinkEvent.DisconnectRequested)
            return@launch
        }
        localCloseInFlight = true
        c.closeCleanly(deviceId) // onSessionEnded completerà la transizione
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
            client?.revoke("emergency stop")
            LinkService.stop(getApplication())
            _ui.update { s -> s.copy(approvals = emptyList(), attackProfiles = emptyList()) }
            timeline(LinkTimelineKind.STOP, "EMERGENCY STOP: sessione revocata")
            runCatching { repo.disconnect() }
                .onFailure { e -> banner("disconnect HTTP non riuscito: ${e.message}") }
        }
    }

    fun approve(approvalId: String) = resolveApproval(approvalId, approved = true)
    fun deny(approvalId: String) = resolveApproval(approvalId, approved = false)

    private fun resolveApproval(approvalId: String, approved: Boolean) = viewModelScope.launch {
        val approval = _ui.value.approvals.firstOrNull { it.id == approvalId } ?: return@launch
        runCatching { repo.resolveApproval(approval.id, approved) }
            .onSuccess {
                _ui.update { s -> s.copy(approvals = s.approvals.filterNot { it.id == approvalId }) }
                timeline(
                    LinkTimelineKind.APPROVAL,
                    if (approved) "approvata ${approval.op} (${approval.id})" else "rifiutata ${approval.op} (${approval.id})",
                )
            }
            .onFailure { e -> banner("approvazione non registrata: ${e.message}") }
    }

    /** Card dispositivo + capacità + pending approvals: sempre dal gateway reale. */
    fun refresh() = viewModelScope.launch {
        runCatching { repo.status() }
            .onSuccess { status -> _ui.update { s -> s.copy(status = status, lastError = null) } }
            .onFailure { e -> banner("status: ${e.message}") }
        runCatching { repo.capabilities() }
            .onSuccess { caps -> _ui.update { s -> s.copy(capabilities = caps) } }
            .onFailure { e -> banner("capabilities: ${e.message}") }
        runCatching { repo.pendingApprovals() }
            .onSuccess { pending ->
                val now = System.currentTimeMillis()
                _ui.update { s ->
                    val known = s.approvals.associateBy { it.id }
                    s.copy(approvals = (pending.map { p ->
                        known[p.id] ?: LinkApproval(p.id, p.op, p.argsHash, p.expiresAt, now)
                    } + s.approvals.filter { a -> pending.none { it.id == a.id } })
                        .sortedBy { it.receivedAtMs })
                }
            }
            .onFailure { e -> banner("approvals: ${e.message}") }
        // profili attack: mai vita locale inventata — se il sid non c'è più, vuoti.
        val sid = client?.sessionId
        if (sid != null && machine.state == LinkSessionState.ACTIVE) {
            runCatching { repo.profiles(sid) }
                .onSuccess { list -> _ui.update { s -> s.copy(attackProfiles = list) } }
                .onFailure { e -> banner("profili attack: ${e.message}") }
        } else {
            _ui.update { s -> s.copy(attackProfiles = emptyList()) }
        }
    }

    fun dismissBanner() = _ui.update { s -> s.copy(lastError = null) }

    // ------------------------------------------------ accesso remoto locale --

    /** Salva il PIN nell'archivio cifrato Keystore: mai in chiaro, mai leggibile
     *  da fuori. Il gate resta chiuso finché l'utente non abilita l'opt-in. */
    fun savePin(pin: String) {
        if (!LinkPinStore.isValidPin(pin)) {
            banner("il PIN deve essere 4-16 cifre")
            return
        }
        runCatching { LinkPinStore.savePin(getApplication(), pin) }
            .onSuccess {
                _ui.update { s -> s.copy(pinStored = true, unlockAllowed = LinkPinStore.isUnlockAllowed(getApplication()), lastError = null) }
                timeline(LinkTimelineKind.SESSION, "PIN salvato nell'archivio cifrato")
            }
            .onFailure { e -> banner("PIN non salvato: ${e.message}") }
    }

    fun clearPin() {
        LinkPinStore.clearPin(getApplication())
        _ui.update { s -> s.copy(pinStored = false, unlockAllowed = false) }
        timeline(LinkTimelineKind.SESSION, "PIN rimosso: sblocco remoto disabilitato")
    }

    @Suppress("UNUSED_PARAMETER")
    fun setUnlockAllowed(allowed: Boolean) {
        if (allowed && !LinkPinStore.hasPin(getApplication())) {
            banner("serva prima salvare il PIN")
            return
        }
        LinkPinStore.setUnlockAllowed(getApplication(), allowed)
        _ui.update { s -> s.copy(unlockAllowed = allowed) }
        timeline(LinkTimelineKind.SESSION, if (allowed) "sblocco remoto abilitato" else "sblocco remoto disabilitato")
    }

    /** Prova locale dello sblocco (stessa via dell'op `unlock`): serve a vedere
     *  l'esito vero senza passare da un agente. */
    fun testUnlock() = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        runCatching { LinkUnlock.unlock(getApplication()) }
            .onSuccess {
                timeline(LinkTimelineKind.SESSION, "sblocco riuscito (metodo: ${(it["method"] as? JsonPrimitive)?.content ?: "?"})")
            }
            .onFailure { e -> banner("sblocco: ${e.message ?: "fallito"}") }
    }

    // ------------------------------------------------- modalità attacco --

    /**
     * Grant pre-autorizzato per la modalità attacco: UN solo consenso esplicito
     * (la UI mostra scope e TTL prima di chiamare qui), zero dialoghi per op
     * finché il profilo copre l'op. Richiede sessione ACTIVE: mai profili su
     * sessioni non eseguibili.
     */
    fun startAttack() = viewModelScope.launch {
        val sid = client?.sessionId
        if (sid == null || machine.state != LinkSessionState.ACTIVE) {
            banner("serva una sessione Link attiva prima di avviare l'attacco")
            return@launch
        }
        runCatching { repo.grantProfile(sid, ATTACK_SCOPES, ATTACK_TTL_S) }
            .onSuccess { p ->
                _ui.update { s ->
                    s.copy(attackProfiles = s.attackProfiles.filterNot { it.id == p.id } + p,
                           lastError = null)
                }
                timeline(LinkTimelineKind.SESSION,
                    "profilo attacco ${p.id} concesso: ${p.scopes.joinToString()}",)
            }
            .onFailure { e -> banner("grant profilo: ${e.message}") }
    }

    /** Renew esplicito (mai automatico): il limite durevole anti perenne-yes. */
    fun renewAttack(profileId: String) = viewModelScope.launch {
        val sid = client?.sessionId ?: return@launch
        runCatching { repo.renewProfile(sid, profileId) }
            .onSuccess { p ->
                _ui.update { s ->
                    s.copy(attackProfiles = s.attackProfiles.map {
                        if (it.id == p.id) p else it })
                }
                timeline(LinkTimelineKind.SESSION, "profilo attacco $profileId rinnovato")
            }
            .onFailure { e -> banner("rinnovo profilo: ${e.message}") }
    }

    /** Revoca: locale è immediata, ma l'esito vero è quello che conferma il gateway. */
    fun revokeAttack(profileId: String) = viewModelScope.launch {
        val sid = client?.sessionId ?: return@launch
        runCatching { repo.revokeProfile(sid, profileId) }
            .onSuccess { ok ->
                _ui.update { s -> s.copy(attackProfiles = s.attackProfiles.filterNot { it.id == profileId }) }
                // Una revoca manuale è un "no" esplicito: l'autonomia si fa da
                // parte per mezz'ora (LinkAutoGrant.suppressUntil).
                LinkAutoGrant.suppressUntil(getApplication())
                timeline(LinkTimelineKind.STOP,
                    if (ok) "profilo attacco $profileId revocato" else "profilo $profileId già terminale")
            }
            .onFailure { e -> banner("revoca profilo: ${e.message}") }
    }

    // -------------------------------------------------- transport handler --

    private val handler = object : LinkClient.Handler {
        override fun onOpen() {
            applyEvent(LinkEvent.SessionEstablished)
            timeline(LinkTimelineKind.SESSION, "trasporto aperto, negoziazione capacità")
            // Il telefono dichiara le transizioni finali (reason=phone): senza
            // queste la sessione resterebbe CONNECTING e gli op sarebbero rifiutati.
            viewModelScope.launch {
                val sid = client?.sessionId ?: return@launch
                runCatching { repo.transition(sid, "NEGOTIATING_CAPABILITIES") }
                    .onFailure { e -> banner("transizione negotiating: ${e.message}") }
                runCatching { repo.transition(sid, "ACTIVE") }
                    .onSuccess { timeline(LinkTimelineKind.SESSION, "sessione attiva sid=$sid") }
                    .onFailure { e -> banner("transizione active: ${e.message}") }
            }
        }

        override fun onServerFrame(env: HlkEnvelope) {
            when (env.type) {
                HlkType.EVT -> {
                    // approval.requested arriva qui (contratto gateway): la lista
                    // live si popola anche dal poll REST in refresh().
                    if (env.reason == "approval.requested") {
                        val res = env.result as? JsonObject ?: return
                        val id = (res["approval_id"] as? JsonPrimitive)?.content ?: return
                        val op = (res["op"] as? JsonPrimitive)?.content ?: "unknown"
                        val argsHash = (res["args_hash"] as? JsonPrimitive)?.content ?: ""
                        val expiresAt = (res["expires_at"] as? JsonPrimitive)?.doubleOrNull
                        _ui.update { s ->
                            if (s.approvals.any { it.id == id }) s else s.copy(
                                approvals = s.approvals + LinkApproval(id, op, argsHash, expiresAt, System.currentTimeMillis()),
                            )
                        }
                        timeline(LinkTimelineKind.APPROVAL, "richiesta approvazione: $op ($id)")
                    } else if (env.reason == "attack.completed") {
                        // attività remota sul telefono: patina anche per le run
                        // che non eseguono op sul dispositivo.
                        LinkVeil.pulse(getApplication())
                        // esito attack run pushato dal gateway: solo fatti dal payload.
                        val res = env.result as? JsonObject
                        val kind = res?.get("kind")?.jsonPrimitive?.content ?: "?"
                        val lines = (res?.get("lines") as? JsonArray)?.size ?: 0
                        val trunc = res?.get("truncated")?.jsonPrimitive?.content == "true"
                        timeline(LinkTimelineKind.SESSION,
                            "attack $kind: $lines risultati" + if (trunc) " (troncati a 200)" else "")
                    } else {
                        timeline(LinkTimelineKind.SESSION, "evt ${env.reason ?: env.op?.wire ?: "senza op"} seq=${env.seq}")
                    }
                }
                HlkType.ACK -> Unit // conferma hb: il dettaglio non interessa la UI
                else -> Unit
            }
        }

        override fun onServerRequest(env: HlkEnvelope) {
            LinkVeil.pulse(getApplication()) // l'agente sta interagendo col telefono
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
            LinkVeil.cancel() // nessuna patina residua dopo la fine della sessione
            LinkService.stop(getApplication())
            // nessuna vita residua dichiarata dopo la fine della sessione
            _ui.update { s -> s.copy(attackProfiles = emptyList()) }
        }
        publish()
    }

    private fun publish() {
        _ui.update { s ->
            s.copy(
                session = machine.state,
                sessionId = client?.sessionId ?: "",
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
        /** Level richiesto dal telefono: il più permissivo dei soli-read; le
         * ops sensibili restano dietro approvazione (default-deny del gateway). */
        private const val DEFAULT_LEVEL = "diagnostics"
        /** Scope minimi dell'attacco: run server-side + shell sul telefono, senza
         * scrittura file. Sono ESATTAMENTE quelli mostrati nel dialogo di conferma. */
        val ATTACK_SCOPES: List<String> = listOf("network.read", "terminal.execute")
        const val ATTACK_TTL_S = 600
        /** Frequenza del loop di grant automatico (decisione pura a ogni giro). */
        const val AUTO_GRANT_TICK_MS = 60_000L
    }
}
