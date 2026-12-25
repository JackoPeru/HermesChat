package com.hermes.chat.link

import android.app.Application
import android.content.Context
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hermes.chat.HermesChatApp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Stato client della sessione Link: macchina a stati ([LinkStateMachine]),
 * approvazioni ricevute dal gateway via req `request_permission` (lista live,
 * approve/deny via HTTP), timeline operazioni (in-memory, non persistita: dopo
 * un kill dell'app riparte vuota, dichiarato e basta), emergency stop = POST
 * /v1/link/disconnect immediato + revoca locale.
 *
 * Modalità Attacco (il telefono è solo CONTROLLER): le run girano sul gateway,
 * qui arrivano le righe via HTTP aggregato e/o via frame `attack.partial` /
 * `attack.completed` correlati per `run_id`. I risultati vivono in una sezione
 * propria ([LinkUiState.attackResults], cronologia persistita), NON nella
 * timeline degli eventi di sessione.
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

/**
 * Limite durevole dei rinnovi: è PROFILE_MAX_RENEWALS del gateway
 * (permissions.py), duplicato qui perché è il numero mostrato sul pulsante.
 * Se il gateway lo cambiasse, il renew risponderebbe 428 e il banner lo direbbe.
 */
const val PROFILE_MAX_RENEWALS = 2

/** Profilo attack attivo: nasce dal grant del gateway; la scadenza è assolutizzata
 *  localmente al momento della risposta (now + expires_in_s), mai inventata. */
data class LinkActiveProfile(
    val id: String,
    val scopes: List<String>,
    val expiresAtMs: Long,
    /** Rinnovi GIÀ usati secondo il gateway; null = non dichiarato dal payload
     *  (in quel caso la UI dice "non dichiarato", mai "0"). */
    val renewals: Int? = null,
) {
    /** Rinnovi residui: null quando il gateway non li dichiara. */
    fun renewalsRemaining(): Int? =
        renewals?.let { (PROFILE_MAX_RENEWALS - it).coerceAtLeast(0) }
}

enum class LinkTimelineKind { CONNECT, SESSION, APPROVAL, ERROR, STOP, RESULT }

data class LinkTimelineEvent(val tsMs: Long, val kind: LinkTimelineKind, val text: String)

data class LinkUiState(
    val session: LinkSessionState = LinkSessionState.IDLE,
    val gatewayUrl: String = "",
    /** True solo se URL e chiave Link sono entrambi salvati; mai esporre la chiave. */
    val linkConfigured: Boolean = false,
    /** Enrollment automatico in corso: il pulsante principale resta disabilitato. */
    val provisioning: Boolean = false,
    val sessionId: String = "",
    val conversationId: String = "",
    val deviceId: String = "",
    /** Target mostrato: pending finché il gateway non assegna l'executor. */
    val displayTarget: String = "",
    val approvals: List<LinkApproval> = emptyList(),
    val timeline: List<LinkTimelineEvent> = emptyList(),
    /** Profili attack dichiarati attivi dal gateway (fonte: grant/list Profiles). */
    val attackProfiles: List<LinkActiveProfile> = emptyList(),
    /** Run d'attacco, dalla più vecchia: card per runId (max [ATTACK_MAX_RUNS]).
     *  Include la cronologia riletta da SharedPreferences all'avvio. */
    val attackResults: List<LinkAttackResult> = emptyList(),
    /** run_id delle run ancora in volo: indicatore "in esecuzione…". */
    val runningRunIds: Set<String> = emptySet(),
    /** Note sulle singole run (frame non correlati, cap, errori di parse): stanno
     *  nella sezione risultati, NON nella timeline di sessione. */
    val attackNotes: List<LinkTimelineEvent> = emptyList(),
    /** True dopo un 428 `approval_required`: i grant automatici tacciono finché
     *  l'utente non dà un consenso nuovo (grant manuale o nuova configurazione). */
    val consentRequired: Boolean = false,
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
    val canConnect: Boolean get() = session == LinkSessionState.IDLE || session == LinkSessionState.ERROR ||
        session == LinkSessionState.REVOKED
    val canDisconnect: Boolean get() = session == LinkSessionState.ACTIVE

    /** Profili non ancora scaduti secondo l'orologio locale: la UI mostra solo
     *  questi; la revoca vera la decide il gateway. */
    fun liveAttackProfiles(nowMs: Long = System.currentTimeMillis()): List<LinkActiveProfile> =
        attackProfiles.filter { it.expiresAtMs > nowMs }

    /** La command bar dell'attacco lavora solo con sessione eseguibile E profilo
     *  live: senza quello il gateway risponderebbe capability_denied a scan/probe. */
    fun canRunAttacks(nowMs: Long = System.currentTimeMillis()): Boolean =
        session == LinkSessionState.ACTIVE && liveAttackProfiles(nowMs).isNotEmpty()
}

internal fun automaticLinkTarget(configuredTarget: String, phoneDeviceId: String): Boolean =
    configuredTarget.isBlank() || configuredTarget == phoneDeviceId

internal fun shouldWaitForExecutor(
    autoTarget: Boolean,
    target: String?,
    phoneDeviceId: String,
): Boolean = !autoTarget && target != null && target != phoneDeviceId

internal fun displayLinkTarget(
    configuredTarget: String,
    phoneDeviceId: String,
    activeTarget: String?,
): String = activeTarget ?: if (automaticLinkTarget(configuredTarget, phoneDeviceId)) {
    "in attesa del dispositivo"
} else {
    configuredTarget
}

/**
 * Legge da `/v1/link/status` il flag `executor_connected` e il `target_device_id`
 * della sessione [sid]. Il target può essere JSON `null` finché il gateway non
 * assegna l'executor: JsonNull È un JsonPrimitive con content "null", quindi va
 * letto solo se è una stringa (altrimenti la UI mostrerebbe "Target id: null").
 */
internal fun executorStatusFrom(status: JsonObject, sid: String): Pair<Boolean, String?>? {
    val sessions = status["sessions"] as? JsonArray ?: return null
    val row = sessions.firstOrNull { element ->
        val obj = element as? JsonObject
        (obj?.get("sid") as? JsonPrimitive)?.let { it.isString && it.content == sid } == true
    } as? JsonObject ?: return null
    val connected = (row["executor_connected"] as? JsonPrimitive)?.booleanOrNull ?: return null
    return connected to row.fieldOrNull("target_device_id")
}

/**
 * Vero quando la fine del transport è una chiusura LOCALE su una sessione già
 * terminale: dopo emergency stop (REVOKED) o dopo un errore già applicato dal
 * chiamante (ERROR). L'evento di chiusura non è un secondo errore e non deve
 * diventare un banner "evento scartato".
 */
internal fun isLocalCloseAlreadyHandled(state: LinkSessionState, code: HlkErrorCode): Boolean =
    code == HlkErrorCode.CANCELLED &&
        (state == LinkSessionState.REVOKED || state == LinkSessionState.ERROR)

/**
 * Stati in cui la sessione è finita per il client: patina, foreground service
 * e run in volo vanno chiusi (ERROR compreso: da lì si esce solo con un nuovo
 * ConnectRequested, quindi il servizio non deve restare acceso a dichiarare
 * una sessione che non c'è più).
 */
internal fun isSessionOver(state: LinkSessionState): Boolean =
    state == LinkSessionState.IDLE || state == LinkSessionState.ERROR ||
        state == LinkSessionState.REVOKED

/**
 * Un TransportFailed scartato in REVOKED/ERROR è il secondo esito della stessa
 * fine sessione (es. connect()/onOpen in volo quando l'utente preme EMERGENCY
 * STOP): non è un nuovo errore e non deve diventare un banner "evento scartato".
 */
internal fun isDiscardedFailureNoise(state: LinkSessionState): Boolean =
    state == LinkSessionState.REVOKED || state == LinkSessionState.ERROR

/**
 * La lista che il gateway dichiara PENDING è la fonte di verità: un'approvazione
 * scaduta o risolta non deve restare in UI (prima l'unione con lo stato locale
 * la teneva viva per sempre). I metadati già noti (receivedAtMs) si conservano.
 */
internal fun mergePendingApprovals(
    existing: List<LinkApproval>,
    pending: List<LinkRepository.LinkApprovalDto>,
    nowMs: Long,
): List<LinkApproval> {
    val known = existing.associateBy { it.id }
    return pending.map { p -> known[p.id] ?: LinkApproval(p.id, p.op, p.argsHash, p.expiresAt, nowMs) }
        .sortedBy { it.receivedAtMs }
}

class LinkViewModel(app: Application) : AndroidViewModel(app) {

    private val repo: LinkRepository = LinkRepository(app) { repo.linkKey() }
    private val phoneOps: PhoneOps by lazy { PhoneOps(app) }
    private val machine = LinkStateMachine()
    /** Ricreato a ogni connect: il sid arriva dal gateway, non dal client. */
    private var client: LinkClient? = null
    @Volatile private var creationSid: String? = null
    private var relayServer: LinkRelayServer? = null

    /** Id stabile del device Link: usato per sessioni e enrollment automatico. */
    val deviceId: String = "android-" + (
        Settings.Secure.getString(getApplication<Application>().contentResolver, Settings.Secure.ANDROID_ID)
            ?: "unknown"
        )

    /** Target esterno opzionale; vuoto o uguale al telefono = target automatico. */
    val targetDeviceId: String get() = repo.targetDeviceId()
    @Volatile private var activeTargetDeviceId: String? = null
    private var targetWatchJob: Job? = null
    private var connectJob: Job? = null
    @Volatile private var connectGeneration: Long = 0
    val displayTargetDeviceId: String
        get() = displayLinkTarget(targetDeviceId, deviceId, activeTargetDeviceId)

    private fun setActiveTarget(value: String?) {
        activeTargetDeviceId = value
        _ui.update { s ->
            s.copy(displayTarget = displayLinkTarget(targetDeviceId, deviceId, value))
        }
    }

    fun saveTargetDeviceId(target: String): Boolean = runCatching {
        repo.saveTargetDeviceId(target)
    }.onFailure { e ->
        banner(e.message ?: "target device id non valido")
    }.onSuccess {
        _ui.update { s ->
            s.copy(displayTarget = displayLinkTarget(repo.targetDeviceId(), deviceId, activeTargetDeviceId))
        }
    }.isSuccess

    private val _ui = MutableStateFlow(
        LinkUiState(
            gatewayUrl = repo.linkUrl(),
            displayTarget = displayLinkTarget(repo.targetDeviceId(), deviceId, null),
            linkConfigured = repo.linkUrl().isNotBlank() && repo.linkKey().isNotBlank(),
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
                                 lastAutoGrantMs = LinkAutoGrant.lastRunMs(appCtx),
                                 consentRequired = LinkAutoGrant.consentRequired(appCtx),
                                 attackResults = loadAttackHistory(appCtx)) }
        viewModelScope.launch {
            while (true) {
                delay(AUTO_GRANT_TICK_MS)
                autoGrantTick()
            }
        }
        provisionIfNeeded()
    }

    /**
     * Alla prima apertura (o dopo upgrade da configurazione legacy) chiede al
     * gateway la credenziale device-scoped usando il token hub già nell'app.
     * Nessun token hub viene mostrato o salvato nelle preferenze Link.
     */
    private fun provisionIfNeeded() {
        if (!repo.provisioningNeeded()) {
            _ui.update { s ->
                s.copy(
                    provisioning = false,
                    gatewayUrl = repo.linkUrl(),
                    linkConfigured = repo.linkUrl().isNotBlank() && repo.linkKey().isNotBlank(),
                )
            }
            return
        }
        _ui.update { s -> s.copy(provisioning = true, lastError = null) }
        viewModelScope.launch {
            val app = getApplication<HermesChatApp>()
            try {
                val cfg = app.configStore.load()
                if (cfg.baseUrl.isBlank() || cfg.token.isBlank()) {
                    _ui.update { s ->
                        s.copy(provisioning = false, lastError = "configurazione hub assente")
                    }
                    return@launch
                }
                val changed = repo.ensureProvisioned(cfg.baseUrl, cfg.token, deviceId)
                _ui.update { s ->
                    s.copy(
                        provisioning = false,
                        gatewayUrl = repo.linkUrl(),
                        linkConfigured = repo.linkUrl().isNotBlank() && repo.linkKey().isNotBlank(),
                    )
                }
                if (changed) timeline(LinkTimelineKind.SESSION, "configurazione Link automatica pronta")
            } catch (e: Exception) {
                _ui.update { s ->
                    val ready = repo.linkUrl().isNotBlank() && repo.linkKey().isNotBlank()
                    s.copy(
                        provisioning = false,
                        gatewayUrl = repo.linkUrl(),
                        linkConfigured = ready,
                        lastError = if (ready) s.lastError
                        else "configurazione automatica Link: ${e.message ?: "non riuscita"}",
                    )
                }
            }
        }
    }

    /**
     * Un tick di grant automatico: legge i profili dal gateway (fonte di
     *  verità), poi applica la decisione pura. Nessun effetto se spento/fuori
     *  finestra/sessione non attiva/consentito esaurito: il costo è un GET ogni
     *  minuto, solo qui.
     */
    private suspend fun autoGrantTick() {
        val ctx = getApplication<Application>()
        val cfg = LinkAutoGrant.load(ctx)
        if (!cfg.enabled) return
        val sid = client?.sessionId ?: return
        if (machine.state != LinkSessionState.ACTIVE) return
        // Dopo un 428 l'autonomia è esaurita: nessun retry finché non c'è un
        // consenso nuovo (grant manuale dal pulsante o ri-configurazione).
        val consentRequired = LinkAutoGrant.consentRequired(ctx)
        if (consentRequired) return
        val nowMs = System.currentTimeMillis()
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val profiles = runCatching { repo.profiles(sid) }
            .onFailure { e -> reportGrantFailure("grant automatici: profili non letti", e) }
            .getOrNull() ?: return
        val d = LinkAutoGrant.decide(cfg, hour, nowMs, profiles,
                                     LinkAutoGrant.suppressedUntilMs(ctx), consentRequired)
        when (d.action) {
            LinkAutoGrant.Action.NONE -> {
                // NONE con profileId = rinnovi esauriti: il renew sarebbe un 428
                // certo. Meglio dirlo una volta che errore ogni minuto.
                if (d.profileId != null) markConsentNeeded()
            }
            LinkAutoGrant.Action.GRANT -> runCatching {
                grantProfilePreferringTransport(sid, ATTACK_SCOPES, ATTACK_TTL_S)
            }.onSuccess { p ->
                LinkAutoGrant.markRun(ctx)
                _ui.update { s ->
                    s.copy(attackProfiles = s.attackProfiles.filterNot { it.id == p.id } + p,
                           lastAutoGrantMs = System.currentTimeMillis())
                }
                timeline(LinkTimelineKind.SESSION,
                    "grant automatico ${p.id} (finestra ${cfg.startHour}:00–${cfg.endHour}:00)")
            }.onFailure { e -> reportGrantFailure("grant automatico", e) }
            LinkAutoGrant.Action.RENEW -> runCatching {
                repo.renewProfile(
                    sid, d.profileId!!,
                    // Scope dallo STATO (fonte gateway), mai da una cache: con
                    // scope vuoti il profilo rinnovato non copriva più nulla e
                    // il tick successivo chiedeva un SECONDO grant.
                    scopesForRenew(_ui.value.attackProfiles, d.profileId!!, ATTACK_SCOPES),
                )
            }.onSuccess { p ->
                LinkAutoGrant.markRun(ctx)
                _ui.update { s ->
                    s.copy(attackProfiles = s.attackProfiles.map { if (it.id == p.id) p else it },
                           lastAutoGrantMs = System.currentTimeMillis())
                }
                timeline(LinkTimelineKind.SESSION, "rinnovo automatico ${p.id}")
            }.onFailure { e -> reportGrantFailure("rinnovo automatico", e) }
        }
    }

    /** Un 428 `approval_required` non è un errore da ritentare: è consenso nuovo. */
    private fun reportGrantFailure(what: String, e: Throwable) {
        val http = (e as? LinkRepository.LinkApiException)?.httpCode ?: 0
        val hint = (e as? HlkException)?.code?.wire
        if (LinkAutoGrant.isConsentRequired(http, hint ?: e.message)) {
            markConsentNeeded()
        } else {
            banner("$what: ${e.message ?: "fallito"}")
        }
    }

    /** Bandiera "serve un nuovo consenso": azzera i retry automatici (puro stato,
     *  persistito: vale anche dopo un riavvio dell'app). */
    private fun markConsentNeeded() {
        val ctx = getApplication<Application>()
        if (LinkAutoGrant.consentRequired(ctx) && _ui.value.consentRequired) {
            banner(CONSENT_REQUIRED_BANNER) // già segnalata: nessun doppio stato
            return
        }
        LinkAutoGrant.markConsentRequired(ctx)
        _ui.update { s -> s.copy(consentRequired = true) }
        banner(CONSENT_REQUIRED_BANNER)
    }

    fun setAutoGrant(cfg: AutoGrantConfig) {
        val ctx = getApplication<Application>()
        LinkAutoGrant.save(ctx, cfg)
        // Toccare interruttori/orari È un consenso esplicito: si riparte puliti.
        LinkAutoGrant.clearConsentRequired(ctx)
        _ui.update { s -> s.copy(autoGrant = cfg, lastError = null, consentRequired = false) }
        if (cfg.enabled) viewModelScope.launch { autoGrantTick() }
    }

    override fun onCleared() {
        connectJob?.cancel()
        connectJob = null
        connectGeneration++
        LinkVeil.onStopPressed = null
        LinkVeil.cancel()
        // La ViewModel muore con l'Activity: se la sessione è ACTIVE il socket
        // resterebbe aperto su un gateway che manda op a un client che non c'è
        // più. Chiude in modo pulito (frame disconnect) e ferma il servizio.
        if (machine.state == LinkSessionState.ACTIVE ||
            machine.state == LinkSessionState.PAIRING ||
            machine.state == LinkSessionState.ERROR) {
            val clearedSid = client?.sessionId ?: creationSid
            if (!clearedSid.isNullOrBlank()) {
                runCatching {
                    runBlocking { withTimeout(1_500) { repo.disconnect(clearedSid) } }
                }.onFailure { e -> Log.w(TAG, "disconnect su onCleared non riuscita: ${e.message}") }
            }
            runCatching { client?.closeCleanly(deviceId) }
                .onFailure { e -> Log.w(TAG, "closeCleanly su onCleared non riuscita: ${e.message}") }
            LinkService.stop(getApplication())
        }
        stopRelay()
        super.onCleared()
    }

    /** True tra una closeCleanly avviata e il suo onSessionEnded: distinguere
     *  la disconnessione utente da una caduta del transport. */
    @Volatile private var localCloseInFlight = false

    private suspend fun linkKey(): String = repo.linkKey()

    private fun startRelay(url: String, key: String) {
        stopRelay()
        relayServer = runCatching {
            LinkRelayServer(url, key).also { it.start() }
        }.onFailure { e ->
            Log.w(TAG, "relay locale non avviato: ${e.message}")
        }.getOrNull()
    }

    private fun stopRelay() {
        relayServer?.close()
        relayServer = null
    }

    // ------------------------------------------------------------ azioni UI --

    fun saveUrl(url: String): Boolean {
        return runCatching { repo.saveLinkUrl(url) }
            .onSuccess {
                _ui.update { s ->
                    s.copy(
                        gatewayUrl = repo.linkUrl(),
                        linkConfigured = repo.linkUrl().isNotBlank() && repo.linkKey().isNotBlank(),
                        lastError = null,
                    )
                }
            }
            .onFailure { e -> banner(e.message ?: "URL non valido") }
            .isSuccess
    }

    fun saveKey(key: String) {
        repo.saveLinkKey(key)
        _ui.update { s ->
            s.copy(
                linkConfigured = repo.linkUrl().isNotBlank() && repo.linkKey().isNotBlank(),
                lastError = null,
            )
        }
    }

    /** Unica via di riattivazione dopo un errore: richiesta utente esplicita.
     *  Flusso reale HLK/0.1: sessione creata dal gateway, transizioni dichiarate
     *  dal telefono (punto di mediazione), transport WS con il sid del gateway. */
    fun connect() {
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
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
        startRelay(url, key)
        val generation = ++connectGeneration
        val configuredTarget = targetDeviceId
        val autoTarget = automaticLinkTarget(configuredTarget, deviceId)
        val targetId = if (autoTarget) deviceId else configuredTarget
        setActiveTarget(null)
        machine.apply(LinkEvent.ConnectRequested)
        publish()
        targetWatchJob?.cancel()
        targetWatchJob = null
        val previousSid = client?.sessionId ?: creationSid
        client?.revoke("new session")
        client = null
        localCloseInFlight = false
        creationSid = null
        if (!previousSid.isNullOrBlank()) {
            runCatching { withContext(NonCancellable) { repo.disconnect(previousSid) } }
        }
        val (sessionResult, tetherError) = withContext(NonCancellable) {
            coroutineScope {
                val session = async {
                    runCatching {
                        repo.createSession(
                            deviceId,
                            DEFAULT_LEVEL,
                            targetDeviceId = if (autoTarget) null else configuredTarget,
                        )
                    }
                }
                val tether = async(Dispatchers.IO) { UsbTetherManager(getApplication()).start() }
                Pair(session.await(), tether.await())
            }
        }
        if (tetherError == null) {
            timeline(LinkTimelineKind.CONNECT, "tethering USB attivo")
        } else {
            timeline(LinkTimelineKind.CONNECT, "tethering USB: $tetherError")
        }
        val sid = sessionResult.getOrElse { e ->
            stopRelay()
            applyEvent(LinkEvent.TransportFailed(HlkErrorCode.BAD_REQUEST, e.message))
            // Se nel frattempo l'utente ha premuto EMERGENCY STOP (REVOKED) il
            // fallimento della create è solo il secondo esito della stessa fine.
            if (machine.state != LinkSessionState.REVOKED) banner("creazione sessione: ${e.message}")
            return@launch
        }
        creationSid = sid
        relayServer?.setPairing(sid)
        if (generation != connectGeneration || machine.state == LinkSessionState.REVOKED) {
            stopRelay()
            runCatching { withContext(NonCancellable) { repo.disconnect(sid) } }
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
        if (generation != connectGeneration || machine.state == LinkSessionState.REVOKED) {
            stopRelay()
            runCatching { withContext(NonCancellable) { repo.disconnect(sid) } }
            return@launch
        }
        val c = LinkClient(
            scope = viewModelScope,
            gatewaySid = sid,
            // Il gateway instrada sul controller solo unlock e terminal usb_adb;
            // le altre op vanno all'executor esterno.
            ops = phoneOps,
        )
        client = c
        setActiveTarget(if (autoTarget) null else targetId)
        runCatching { c.connect(url, deviceId, key, newHandler(c, autoTarget)) }
            .onFailure { e ->
                stopRelay()
                applyEvent(LinkEvent.TransportFailed(HlkErrorCode.BAD_REQUEST, e.message))
                runCatching { repo.disconnect(c.sessionId) }
                LinkService.stop(getApplication())
                c.revoke("connection failed")
            }
    }
    }

    /** Disconnessione volontaria: NON è una revoca, si torna a IDLE. */
    fun disconnect() = viewModelScope.launch {
        if (!machine.canApply(LinkEvent.DisconnectRequested)) return@launch
        val c = client
        if (c == null) {
            stopRelay()
            applyEvent(LinkEvent.DisconnectRequested)
            return@launch
        }
        localCloseInFlight = true
        runCatching { repo.disconnect(c.sessionId) }
            .onFailure { e -> banner("disconnect HTTP non riuscito: ${e.message}") }
        c.closeCleanly(deviceId) // onSessionEnded completerà la transizione
        stopRelay()
        timeline(LinkTimelineKind.SESSION, "disconnessione richiesta")
    }

    /**
     * Emergency stop: POST disconnect IMMANCABILE e immediato (non si aspetta
     * il WS), revoca locale della sessione, servizio fermato. revoked è
     * terminale: si riparte solo da una nuova sessione/pairing.
     */
    fun emergencyStop() {
        if (machine.state == LinkSessionState.REVOKED) return
        connectJob?.cancel()
        connectJob = null
        connectGeneration++
        val stopSid = client?.sessionId ?: creationSid
        viewModelScope.launch {
            applyEvent(LinkEvent.Revoked("emergency stop"))
            client?.revoke("emergency stop")
            stopRelay()
            LinkService.stop(getApplication())
            // Le run ancora in volo sono INTERROTTE: non le mostriamo come se
            // avessero finito da sole. Se il gateway le completerà comunque, la
            // card resta marcata (lo dice il testo, non un dato inventato).
            _ui.update { s -> s.copy(
                approvals = emptyList(),
                attackProfiles = emptyList(),
                runningRunIds = emptySet(),
                attackResults = s.attackResults.map {
                    if (it.runId in s.runningRunIds) it.copy(finished = true, interrupted = true) else it
                },
            ) }
            persistAttackHistory()
            timeline(LinkTimelineKind.STOP, "EMERGENCY STOP: sessione revocata")
            if (!stopSid.isNullOrBlank()) {
                runCatching { repo.disconnect(stopSid) }
                    .onFailure { e -> banner("disconnect HTTP non riuscito: ${e.message}") }
            }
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
        coroutineScope {
            val status = async { runCatching { repo.status() } }
            val capabilities = async { runCatching { repo.capabilities() } }
            val approvals = async { runCatching { repo.pendingApprovals() } }
            status.await()
                .onSuccess { value -> _ui.update { s -> s.copy(status = value, lastError = null) } }
                .onFailure { e -> banner("status: ${e.message}") }
            capabilities.await()
                .onSuccess { value -> _ui.update { s -> s.copy(capabilities = value) } }
                .onFailure { e ->
                    // 404 = nessuna sessione per questa conversazione: non è un
                    // errore da banner (in IDLE "aggiorna stato" è normale).
                    if ((e as? LinkRepository.LinkApiException)?.httpCode != 404) {
                        banner("capabilities: ${e.message}")
                    }
                }
            approvals.await()
                .onSuccess { pending ->
                    _ui.update { s -> s.copy(approvals = mergePendingApprovals(s.approvals, pending, System.currentTimeMillis())) }
                }
                .onFailure { e ->
                    if ((e as? LinkRepository.LinkApiException)?.httpCode == 404) {
                        _ui.update { s -> s.copy(approvals = emptyList()) }
                    } else {
                        banner("approvals: ${e.message}")
                    }
                }
        }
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
            banner("serve prima salvare il PIN")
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
     *
     * Il grant manuale È il consenso nuovo: azzera la bandiera 428.
     */
    fun startAttack() = viewModelScope.launch {
        val sid = client?.sessionId
        if (sid == null || machine.state != LinkSessionState.ACTIVE) {
            banner("serve una sessione Link attiva prima di avviare l'attacco")
            return@launch
        }
        LinkAutoGrant.clearConsentRequired(getApplication())
        _ui.update { s -> s.copy(consentRequired = false) }
        runCatching { grantProfilePreferringTransport(sid, ATTACK_SCOPES, ATTACK_TTL_S) }
            .onSuccess { p ->
                _ui.update { s ->
                    s.copy(attackProfiles = s.attackProfiles.filterNot { it.id == p.id } + p,
                           lastError = null)
                }
                timeline(LinkTimelineKind.SESSION,
                    "profilo attacco ${p.id} concesso: ${p.scopes.joinToString()}",)
            }
            .onFailure { e -> reportGrantFailure("grant profilo", e) }
    }

    /**
     * Grant del profilo: con il transport WS ACTIVE passa da lì (un round-trip
     * in meno, ed è il percorso che il protocollo si aspetta dal punto di
     * mediazione); altrimenti la route REST invariata. Esce comunque un
     * [LinkActiveProfile] dichiarato dal gateway, mai costruito a mano.
     */
    private suspend fun grantProfilePreferringTransport(
        sid: String,
        scopes: List<String>,
        ttlS: Int,
    ): LinkActiveProfile {
        val c = client
        if (c != null && machine.state == LinkSessionState.ACTIVE) {
            runCatching {
                val reply = c.request(
                    deviceId, HlkOp.PROFILE_GRANT,
                    buildJsonObject {
                        // Il profilo nasce qui: il gateway accetta un profile_id
                        // del client (parse_profile_grant), e il pattern è quello
                        // HLK degli id.
                        put("profile_id", JsonPrimitive(newProfileId()))
                        put("scopes", JsonArray(scopes.map { JsonPrimitive(it) }))
                        put("ttl_s", JsonPrimitive(ttlS))
                    },
                )
                val res = reply.result as? JsonObject
                    ?: throw HlkException(HlkErrorCode.INTERNAL, "profile_grant senza result dal gateway")
                val pid = (res["profile_id"] as? JsonPrimitive)?.content
                    ?: throw HlkException(HlkErrorCode.INTERNAL, "profile_grant senza profile_id")
                val granted = (res["scopes"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
                    ?: scopes
                val remaining = (res["expires_in_s"] as? JsonPrimitive)?.doubleOrNull ?: ttlS.toDouble()
                LinkActiveProfile(pid, granted, System.currentTimeMillis() + (remaining * 1000).toLong(), 0)
            }.onSuccess { return it }.onFailure { e ->
                // Fallback dichiarato, non silenzioso: la route REST è la stessa
                // concessione, solo un RTT in più.
                timeline(LinkTimelineKind.SESSION,
                    "grant su WS non riuscito (${e.message ?: "errore"}): passo alla route REST")
            }
        }
        return repo.grantProfile(sid, scopes, ttlS)
    }

    /** Revoca del profilo: WS se la sessione è ACTIVE, altrimenti REST (idempotente). */
    private suspend fun revokeProfilePreferringTransport(sid: String, profileId: String): Boolean {
        val c = client
        if (c != null && machine.state == LinkSessionState.ACTIVE) {
            runCatching {
                val reply = c.request(
                    deviceId, HlkOp.PROFILE_REVOKE,
                    buildJsonObject { put("profile_id", JsonPrimitive(profileId)) },
                )
                ((reply.result as? JsonObject)?.get("revoked") as? JsonPrimitive)?.booleanOrNull ?: false
            }.onSuccess { return it }.onFailure { e ->
                timeline(LinkTimelineKind.SESSION,
                    "revoca su WS non riuscita (${e.message ?: "errore"}): passo alla route REST")
            }
        }
        return repo.revokeProfile(sid, profileId)
    }

    /**
     * Renew esplicito (mai automatico): il limite durevole anti perenne-yes.
     * Gli scope li porta lo stato corrente — vedi [scopesForRenew] — e i rinnovi
     * residui sono quelli dichiarati dal gateway, mostrati sul pulsante.
     */
    fun renewAttack(profileId: String) = viewModelScope.launch {
        val sid = client?.sessionId
        if (sid == null) {
            banner("nessuna sessione: il rinnovo di un profilo non ha destinazione")
            return@launch
        }
        runCatching {
            repo.renewProfile(sid, profileId, scopesForRenew(_ui.value.attackProfiles, profileId, ATTACK_SCOPES))
        }.onSuccess { p ->
            _ui.update { s ->
                s.copy(attackProfiles = s.attackProfiles.map { if (it.id == p.id) p else it })
            }
            timeline(LinkTimelineKind.SESSION, "profilo attacco $profileId rinnovato")
        }.onFailure { e -> reportGrantFailure("rinnovo profilo", e) }
    }

    /** Revoca: locale è immediata, ma l'esito vero è quello che conferma il gateway. */
    fun revokeAttack(profileId: String) = viewModelScope.launch {
        val sid = client?.sessionId
        if (sid == null) {
            banner("nessuna sessione: la revoca non ha destinazione")
            return@launch
        }
        runCatching { revokeProfilePreferringTransport(sid, profileId) }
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

    // ----------------------------------------- attack run (controller) --

    /**
     * UNA run d'attacco: la card appare subito (in esecuzione), le righe arrivano
     * dall'HTTP aggregato e/o dai frame `attack.partial` correlati per run_id.
     */
    fun launchAttack(kind: String, target: String, args: Map<String, String>) =
        viewModelScope.launch { runAttack(kind, target.trim(), args) }

    /**
     * Batch: le run sono HTTP INDIPENDENTI una per target — girano in parallelo
     * con al più [ATTACK_MAX_CONCURRENCY] in volo (il gateway esegue una run per
     * chiamata e ha un suo limite di lavoro; 3 tiene basso l'impatto su nmap).
     * Una card per target, nessuna aggregazione finta tra i risultati.
     */
    fun launchAttacks(kind: String, targets: List<String>, args: Map<String, String>) {
        val clean = targets.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) {
            banner("attacco: nessun target da eseguire")
            return
        }
        viewModelScope.launch {
            coroutineScope {
                val sem = Semaphore(ATTACK_MAX_CONCURRENCY)
                clean.forEach { target ->
                    launch { sem.withPermit { runAttack(kind, target, args) } }
                }
            }
        }
    }

    /** Corpo di una run (sospeso): usato sia dal singolo sia dal batch. */
    private suspend fun runAttack(kind: String, target: String, args: Map<String, String>) {
        val sid = client?.sessionId
        if (sid == null || machine.state != LinkSessionState.ACTIVE) {
            banner("serve una sessione Link attiva per eseguire un attacco")
            return
        }
        if (_ui.value.liveAttackProfiles().isEmpty()) {
            banner("nessun profilo attacco attivo: senza concessione il gateway rifiuta la run")
            return
        }
        validateAttackRequest(kind, target, args)?.let { reason ->
            banner("attacco: $reason")
            return
        }
        val runId = newAttackRunId()
        val startTs = System.currentTimeMillis()
        _ui.update { s ->
            s.copy(
                attackResults = upsertRun(s.attackResults, LinkAttackResult(runId, kind, target, startTs)),
                runningRunIds = s.runningRunIds + runId,
            )
        }
        val outcome = runCatching { repo.attackRun(sid, kind, target, args, runId, startTs) }
        val settled = outcome.getOrElse { e ->
            val http = (e as? LinkRepository.LinkApiException)?.httpCode ?: 0
            val hint = (e as? HlkException)?.code?.wire
            val message = if (LinkAutoGrant.isConsentRequired(http, hint ?: e.message)) {
                markConsentNeeded()
                CONSENT_REQUIRED_BANNER
            } else {
                e.message ?: "run non eseguita (nessun dettaglio dal gateway)"
            }
            LinkAttackResult(runId, kind, target, startTs, error = message, finished = true)
        }
        // Il gateway può emettere attack.completed PRIMA di rispondere HTTP:
        // se il frame ha già chiuso la card, la nota la emette lì e questa
        // via unisce e tace (merge idempotente).
        val alreadySettledByFrame = _ui.value.attackResults
            .firstOrNull { it.runId == runId }?.finished == true
        _ui.update { s ->
            s.copy(
                attackResults = mergeAttackCompleted(s.attackResults, settled),
                runningRunIds = s.runningRunIds - runId,
            )
        }
        persistAttackHistory()
        if (settled.error != null) {
            attackNote("attack $kind su $target: ${settled.error}")
        } else if (!alreadySettledByFrame) {
            attackNote(
                "attack $kind su $target: ${settled.lines.size} righe" +
                    (if (settled.truncated) " (troncate a $ATTACK_MAX_LINES)" else "") +
                    (settled.durationMs?.let { " · $it ms" } ?: ""),
            )
        }
    }

    /** Rilegge la cronologia persistita (solo all'avvio della ViewModel). */
    private fun loadAttackHistory(ctx: Context): List<LinkAttackResult> = runCatching {
        decodeAttackHistory(
            ctx.getSharedPreferences(ATTACK_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ATTACK_HISTORY, "") ?: "",
        )
    }.getOrElse { e ->
        Log.w(TAG, "cronologia attacchi non letta: ${e.message}")
        emptyList()
    }

    /**
     * Cronologia degli ultimi [ATTACK_MAX_RUNS] run in SharedPreferences: è una
     * comodità di lavoro, NON un backup (documentato in encodeAttackHistory).
     */
    private fun persistAttackHistory() {
        val ctx = getApplication<Application>()
        runCatching {
            ctx.getSharedPreferences(ATTACK_PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_ATTACK_HISTORY, encodeAttackHistory(_ui.value.attackResults))
                .apply()
        }.onFailure { e -> Log.w(TAG, "cronologia attacchi non salvata: ${e.message}") }
    }

    // -------------------------------------------------- transport handler --

    private suspend fun executorStatus(sid: String): Pair<Boolean, String?>? = runCatching {
        executorStatusFrom(repo.status(), sid)
    }.getOrNull()

    private suspend fun executorConnected(sid: String): Boolean? = executorStatus(sid)?.first

    private suspend fun waitForExecutor(sid: String, timeoutMs: Long = 10_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (executorConnected(sid) == true) return true
            delay(250)
        }
        return false
    }

    private fun watchExecutor(source: LinkClient, sid: String, failOnDisconnect: Boolean) {
        val watched = source
        targetWatchJob?.cancel()
        targetWatchJob = viewModelScope.launch {
            var failures = 0
            while (machine.state == LinkSessionState.ACTIVE && client === watched) {
                delay(2_000)
                if (machine.state != LinkSessionState.ACTIVE || client !== watched) break
                val status = executorStatus(sid)
                // Il target mostrato segue lo status del gateway: se l'executor
                // sparisce (target_device_id null) non resta appeso l'id vecchio.
                if (status != null) setActiveTarget(status.second?.takeIf { it.isNotBlank() })
                if (status?.first == true) failures = 0 else failures++
                if (failures >= 3) {
                    if (!failOnDisconnect) {
                        // Target automatico: il PC può collegarsi anche dopo l'avvio
                        // della sessione, quindi non chiudiamo il controller.
                        failures = 0
                    } else {
                        if (machine.state != LinkSessionState.ACTIVE || client !== watched) break
                        applyEvent(LinkEvent.TransportFailed(
                            HlkErrorCode.DEVICE_UNREACHABLE, "executor disconnected",
                        ))
                        runCatching { repo.disconnect(sid) }
                        LinkService.stop(getApplication())
                        watched.revoke("executor disconnected")
                        break
                    }
                }
            }
        }
    }

    private fun newHandler(source: LinkClient, autoTarget: Boolean) = object : LinkClient.Handler {
        override fun onOpen() {
            if (client !== source) return
            val openedClient = source
            val sid = openedClient.sessionId
            val target = activeTargetDeviceId
            timeline(LinkTimelineKind.SESSION, "trasporto aperto, negoziazione capacità")
            viewModelScope.launch {
                // Dopo EMERGENCY STOP (REVOKED) questo flusso è morto anche se
                // `client` è ancora lo stesso oggetto: niente transizioni né banner.
                fun stale() = client !== source || machine.state == LinkSessionState.REVOKED
                if (stale()) return@launch
                runCatching { repo.transition(sid, "NEGOTIATING_CAPABILITIES") }
                    .onFailure { e -> if (!stale()) banner("transizione negotiating: ${e.message}") }
                if (stale()) return@launch
                val active = runCatching { repo.transition(sid, "ACTIVE") }
                if (stale()) return@launch
                if (active.isFailure) {
                    applyEvent(LinkEvent.TransportFailed(
                        HlkErrorCode.BAD_REQUEST, active.exceptionOrNull()?.message,
                    ))
                    runCatching { repo.disconnect(sid) }
                    LinkService.stop(getApplication())
                    openedClient.revoke("connection failed")
                    return@launch
                }
                if (shouldWaitForExecutor(autoTarget, target, deviceId)) {
                    val ready = waitForExecutor(sid)
                    if (stale()) return@launch
                    if (!ready) {
                        applyEvent(LinkEvent.TransportFailed(
                            HlkErrorCode.DEVICE_UNREACHABLE, "executor non connesso",
                        ))
                        runCatching { repo.disconnect(sid) }
                        LinkService.stop(getApplication())
                        openedClient.revoke("executor unavailable")
                        return@launch
                    }
                }
                if (autoTarget) {
                    executorStatus(sid)?.second?.takeIf { it.isNotBlank() }?.let {
                        setActiveTarget(it)
                    }
                }
                if (stale()) return@launch
                applyEvent(LinkEvent.SessionEstablished)
                timeline(LinkTimelineKind.SESSION, "sessione attiva sid=$sid")
                if (autoTarget || (target != null && target != deviceId)) {
                    watchExecutor(source, sid, failOnDisconnect = !autoTarget)
                }
            }
        }

        override fun onServerFrame(env: HlkEnvelope) {
            if (client !== source) return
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
                    } else if (env.reason == "attack.partial") {
                        // Pagina progressiva: si applica SOLO se il run_id è uno
                        // dei nostri. Un frame che non correla non diventa mai
                        // una card con dati inventati: diventa una riga onesta.
                        val res = env.result as? JsonObject
                        val runId = res?.strOrNull("run_id")
                        val lines = (res?.get("lines") as? JsonArray)?.toList() ?: emptyList()
                        val seq = (res?.get("seq") as? JsonPrimitive)?.longOrNull
                        val (merged, correlated) = mergeAttackPartial(
                            _ui.value.attackResults, runId, seq, lines,
                        )
                        if (!correlated) {
                            attackNote("attack partial scartato: run non correlata " +
                                "(${runId ?: "senza run_id"}) — nessun dato aggiunto")
                        } else {
                            _ui.update { s -> s.copy(attackResults = merged) }
                        }
                    } else if (env.reason == "attack.completed") {
                        // attività remota sul telefono: patina anche per le run
                        // che non eseguono op sul dispositivo.
                        LinkVeil.pulse(getApplication())
                        settleRunFromFrame(env.result as? JsonObject)
                    } else {
                        timeline(LinkTimelineKind.SESSION, "evt ${env.reason ?: env.op?.wire ?: "senza op"} seq=${env.seq}")
                    }
                }
                HlkType.ACK -> Unit // conferma hb: il dettaglio non interessa la UI
                else -> Unit
            }
        }

        override fun onServerRequest(env: HlkEnvelope) {
            if (client !== source) return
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
            if (client !== source) return
            val sid = source.sessionId
            if (localCloseInFlight && client === source) {
                localCloseInFlight = false
                applyEvent(LinkEvent.DisconnectRequested)
                LinkService.stop(getApplication())
                return
            }
            if (code == HlkErrorCode.CANCELLED && reason == "revoked") {
                applyEvent(LinkEvent.Revoked(reason))
                LinkService.stop(getApplication())
                viewModelScope.launch { runCatching { repo.disconnect(sid) } }
                return
            }
            // Chiusura locale già gestita dal chiamante (emergency stop o
            // TransportFailed applicato prima del revoke): non è un secondo
            // errore e non deve produrre il banner "evento scartato".
            if (isLocalCloseAlreadyHandled(machine.state, code)) return
            applyEvent(LinkEvent.TransportFailed(code, reason))
            viewModelScope.launch { runCatching { repo.disconnect(sid) } }
        }
    }

    // ------------------------------------------------------------- interno --

    private fun applyEvent(event: LinkEvent) {
        try {
            machine.apply(event)
        } catch (_: LinkTransitionException) {
            // Stato già coerente (es. TransportFailed dopo una revoca): nessuna
            // transizione inventata, al massimo un banner — mai per un secondo
            // esito di una sessione già chiusa da REVOKED/ERROR.
            if (event is LinkEvent.TransportFailed && !isDiscardedFailureNoise(machine.state)) {
                banner("evento scartato (${event.code.wire}): ${event.reason}")
            }
        }
        if (machine.state == LinkSessionState.IDLE ||
            machine.state == LinkSessionState.ERROR ||
            machine.state == LinkSessionState.REVOKED) {
            setActiveTarget(null)
            targetWatchJob?.cancel()
            targetWatchJob = null
            stopRelay()
        }
        if (isSessionOver(machine.state)) {
            LinkVeil.cancel() // nessuna patina residua dopo la fine della sessione
            LinkService.stop(getApplication())
            // nessuna vita residua dichiarata dopo la fine della sessione: le run
            // ancora in volo sono interrotte, non "in attesa per sempre".
            _ui.update { s -> s.copy(
                attackProfiles = emptyList(),
                runningRunIds = emptySet(),
                attackResults = s.attackResults.map {
                    if (it.runId in s.runningRunIds) it.copy(finished = true, interrupted = true) else it
                },
            ) }
            persistAttackHistory()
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
                linkConfigured = repo.linkUrl().isNotBlank() && repo.linkKey().isNotBlank(),
            )
        }
    }

    private fun banner(message: String) = _ui.update { s -> s.copy(lastError = message) }

    /**
     * Chiusura di una run dal frame `attack.completed` del gateway: identico al
     * payload HTTP (più `duration_ms` quando il gateway lo emette). Se il run_id
     * non correla nessuna nostra card, la riga lo dice: non inventiamo una card
     * per una run che non abbiamo chiesto.
     */
    private fun settleRunFromFrame(res: JsonObject?) {
        val runId = res?.strOrNull("run_id")
        val existing = runId?.let { id -> _ui.value.attackResults.firstOrNull { it.runId == id } }
        if (res == null || existing == null) {
            attackNote("attack completed scartato: run non correlata " +
                "(${runId ?: "senza run_id"}) — nessun dato aggiunto")
            return
        }
        // Se l'HTTP ha già chiuso la stessa run il frame è ridondante: unire è
        // idempotente (mergeAttackCompleted), ma la nota la emette UNA sola via.
        val alreadySettled = existing.finished
        val settled = parseAttackResult(res, existing.runId, existing.kind, existing.target, existing.startTs)
        _ui.update { s ->
            s.copy(
                attackResults = mergeAttackCompleted(s.attackResults, settled),
                runningRunIds = s.runningRunIds - existing.runId,
            )
        }
        persistAttackHistory()
        if (!alreadySettled) attackNote(
            "attack ${settled.kind} su ${settled.target}: ${settled.lines.size} righe (da evt)" +
                (settled.durationMs?.let { " · $it ms" } ?: ""),
        )
    }

    /**
     * Nota su UNA run (frame non correlato, cap righe, esito): finisce nella
     * sezione risultati, mai nella timeline di sessione — che con [TIMELINE_MAX]
     * deve restare leggibile per gli eventi di sessione/approvazioni.
     */
    private fun attackNote(text: String) = _ui.update { s ->
        s.copy(
            attackNotes = (s.attackNotes +
                LinkTimelineEvent(System.currentTimeMillis(), LinkTimelineKind.RESULT, text))
                .takeLast(ATTACK_NOTES_MAX),
        )
    }

    /** Eventi di sessione/approvazioni. I kind legato a una run va in attackNote. */
    private fun timeline(kind: LinkTimelineKind, text: String) {
        if (kind == LinkTimelineKind.RESULT) {
            attackNote(text)
            return
        }
        _ui.update { s ->
            s.copy(timeline = (s.timeline + LinkTimelineEvent(System.currentTimeMillis(), kind, text)).takeLast(TIMELINE_MAX))
        }
    }

    private fun JsonObject.strOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        private const val TAG = "LinkViewModel" // mai la chiave nei log
        private const val TIMELINE_MAX = 200
        /** Note sulle run mostrate nella sezione risultati (transitorie). */
        private const val ATTACK_NOTES_MAX = 20
        private const val ATTACK_PREFS = "link_attack_history"
        private const val KEY_ATTACK_HISTORY = "runs_v1"
        /** Banner unico per il 428: una sola formulazione, sempre la stessa. */
        private const val CONSENT_REQUIRED_BANNER =
            "serve un nuovo consenso: il gateway ha esaurito i rinnovi (428 approval_required). " +
                "Riaccendi il profilo attacco dal pulsante per concederlo di nuovo; nel frattempo " +
                "i grant automatici restano fermi."
        /** Accesso completo richiesto al tap Connetti: tutte le capability per la sessione. */
        private const val DEFAULT_LEVEL = "maintenance"
        /** Scope minimi dell'attacco: run server-side + shell sul telefono, senza
         * scrittura file. Sono ESATTAMENTE quelli mostrati nel dialogo di conferma. */
        val ATTACK_SCOPES: List<String> = listOf("network.read", "terminal.execute")
        const val ATTACK_TTL_S = 600
        /** Frequenza del loop di grant automatico (decisione pura a ogni giro). */
        const val AUTO_GRANT_TICK_MS = 60_000L
    }
}
