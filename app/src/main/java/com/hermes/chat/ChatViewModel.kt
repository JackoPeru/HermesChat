package com.hermes.chat

import android.app.Application
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.sse.EventSource
import java.io.File

/** Riga della vista Attività: una run seguita dall'app (LiveRun) proiettata per la UI. */
data class ActivityRow(
    val sid: String,
    val title: String,
    val runId: String?,
    /** epoch ms dell'ultimo segnale della run. */
    val startedAt: Long,
    val tool: String?,
)

data class ChatScreenState(
    val sessionId: String? = null,
    val sessionTitle: String? = null,
    val chat: ChatUiState = ChatUiState(),
    val loading: Boolean = false,
    val banner: String? = null,
)

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    private val hermesApp = app as HermesChatApp

    private val _sessions = MutableStateFlow<List<SessionRow>>(emptyList())
    val sessions: StateFlow<List<SessionRow>> = _sessions.asStateFlow()

    // Chat continua del bot ("Bot Chat"): il suo id viene dalla discovery
    // GET /v1/hub/bot_chat (mirror profilato incluso). La sessione è reale ma
    // hidden: NON arriva da /api/sessions e NON è una chat della lista — dal
    // release 167 ha una voce di sezione propria in cima al drawer (stile "Dot").
    // Gateway senza rotta (404/401): null → nessuna voce, nessun errore (contratto
    // dell'agente gateway, 2026-12-16).
    private val _botChatId = MutableStateFlow<String?>(null)
    val botChatId: StateFlow<String?> = _botChatId.asStateFlow()

    // Non-letti del thread Assistente: badge della voce in cima al drawer. Contato
    // client-side sull'ultima finestra di messaggi, contro il watermark persistito in
    // CacheStore (chiave = id della sessione del bot).
    private val _assistantUnread = MutableStateFlow(0)
    val assistantUnread: StateFlow<Int> = _assistantUnread.asStateFlow()

    /** Watermark di lettura in memoria (caricati alla discovery, riscritti su IO). */
    private val _readMarks = HashMap<String, ReadMark>()
    private var badgeInFlight = false

    /**
     * true solo quando la lista della chat APERTA è ancorata in fondo (lo riporta la
     * UI: il ViewModel non può saperlo). È la condizione reale di "l'utente ha
     * letto fino all'ultimo messaggio": con la chat aperta ma scrollata in alto i
     * messaggi nuovi restano non-letti.
     */
    @Volatile private var openChatAtBottom = false


    private val _ui = MutableStateFlow(ChatScreenState())
    val ui: StateFlow<ChatScreenState> = _ui.asStateFlow()


    /** Testo da precaricare nel composer (azione "Modifica" su un messaggio). */
    private val _prefill = MutableStateFlow<String?>(null)
    val prefill: StateFlow<String?> = _prefill.asStateFlow()

    /** Testo dettato dal microfono da aggiungere al composer. */
    private val _dictation = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val dictation: SharedFlow<String> = _dictation

    /** Messaggio in lettura ad alta voce (id UiMsg) o null. */
    private val _ttsPlaying = MutableStateFlow<String?>(null)
    val ttsPlaying: StateFlow<String?> = _ttsPlaying.asStateFlow()

    // Run vive: una per sessione con stream aperto (NON una sola). Il vecchio slot
    // unico bgChat era la causa di "se cambio chat muore la run prima di quella
    // nuova": aprendo una seconda chat lo SSE della prima veniva chiuso e la run
    // uccisa. Ogni run possiede stream, watchdog e stato; la UI proietta solo
    // quella della chat aperta, le altre continuano a vivere in `live`.
    private data class QueuedRun(val runId: String, val client: GatewayClient)

    private class LiveRun(val sid: String, val client: GatewayClient) {
        val bus = MutableSharedFlow<StreamEvent>(extraBufferCapacity = 65536)
        var source: EventSource? = null
        var chat: ChatUiState = ChatUiState()
        var watchdog: Job? = null
        var collector: Job? = null
        // Vista attività: ultimo tool in esecuzione nella run (solo display).
        @Volatile var currentTool: String? = null
        /**
         * Epoch di inizio di QUESTA run: la telemetria engine è un log globale del
         * motore, l'unica cosa che lega una entry al turno è l'orario. Con due run
         * live e un solo contatore globale i numeri finivano sulla run sbagliata.
         */
        var startEpochSec: Double = 0.0
    }
    private val live = HashMap<String, LiveRun>()
    private val queuedRuns = HashMap<String, java.util.ArrayDeque<QueuedRun>>()

    /** Snapshot delle run seguite dall'app (vista Attività). Aggiornato sugli eventi. */
    private val _activity = MutableStateFlow<List<ActivityRow>>(emptyList())
    val activity: StateFlow<List<ActivityRow>> = _activity.asStateFlow()

    private fun publishActivity() {
        val sessionsNow = _sessions.value
        _activity.value = live.values.map { r ->
            ActivityRow(
                sid = r.sid,
                title = _ui.value.let { st ->
                    if (st.sessionId == r.sid) st.sessionTitle else null
                } ?: sessionsNow.firstOrNull { it.id == r.sid }?.title ?: "chat",
                runId = r.chat.runId,
                startedAt = r.chat.lastActivityTs,
                tool = r.currentTool,
            )
        }.sortedByDescending { it.startedAt }
    }

    /** Stop di una run da la vista Attività (non per forza la chat aperta). */
    fun stopActivity(sid: String) {
        val run = live[sid] ?: return
        val runId = run.chat.runId
        if (runId == null) {
            // run.started non ancora arrivato: stesso fallback dello stop in chat,
            // altrimenti da Attività il tap è un no-op silenzioso.
            run.source?.cancel()
            settleRun(run, null, userStopped = true)
            requestRemoteStop(sid)
            return
        }
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { c.stopRun(runId) }
                .onFailure { e -> _ui.update { it.copy(banner = "Stop fallito: ${errorText(e)}") } }
        }
    }

    /** Job del bot attivo in errore/falliti ripetuti: alimenta la badge nel drawer. */
    private val _jobAlerts = MutableStateFlow(0)
    val jobAlerts: StateFlow<Int> = _jobAlerts.asStateFlow()
    // Riconciliazioni per sessione: un job unico aveva cancellato il refresh di
    // un'altra sessione quando due run si chiudevano entro 400 ms (le run live
    // parallele qui sono progettate, non accidentali).
    private val refreshJobs = HashMap<String, Job>()
    private var player: MediaPlayer? = null
    private var ttsFile: File? = null
    // Invio fallito PRIMA della partenza della run: il composer è già stato
    // svuotato dall'UI; il testo torna qui (l'UI lo rimette dentro se è ancora vuoto).
    private val _restoreDraft = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, List<ChatAttachment>>>(extraBufferCapacity = 4)
    val restoreDraft: kotlinx.coroutines.flow.SharedFlow<Pair<String, List<ChatAttachment>>> = _restoreDraft.asSharedFlow()
    val pendingShare: StateFlow<SharedContent?> = hermesApp.pendingShare
    fun consumePendingShare() = hermesApp.consumeShare()
    // Doppio tap su chat vuota: createSession non si chiama due volte.
    private var creatingSession = false
    private var ttsFocusReq: android.media.AudioFocusRequest? = null
    // Epoch della lista sessioni: un fetch partito con un bot/config vecchio non deve
    // sovrascrivere la lista del bot corrente (race observable → drawer che cambia da solo).
    private var sessionsEpoch = 0

    // Telemetria engine (contatori reali da /v1/engine/metrics): null = niente numeri.
    // Il JOB di polling è uno solo perché il canvas live segue la chat aperta; ciò che
    // è per-run è l'epoch di inizio (LiveRun.startEpochSec), unico legame con il log.
    private var telemetryJob: Job? = null
    private val _liveGen = MutableStateFlow<LiveGen?>(null)
    val liveGen: StateFlow<LiveGen?> = _liveGen.asStateFlow()

    // Sorveglianza dei job media: la run finisce PRIMA della generazione, quindi il
    // canvas non può dipendere dalla telemetria del turno (job separato, si spegne
    // da solo quando il GPU manager non ha più nulla in coda).
    private var genWatchJob: Job? = null
    // Un solo sync in volo per la chat aperta (polling leggero di riallineamento).
    private var syncInFlight = false

    // Job di generazione media attivi sul GPU manager: canvas con progresso reale (dal job store).
    private val _genJobs = MutableStateFlow<List<GenJob>>(emptyList())
    val genJobs: StateFlow<List<GenJob>> = _genJobs.asStateFlow()

    // Il chip modello mostra il motore REALE (engine.model da /metrics), non etichette configurate.
    private val _engine = MutableStateFlow<EngineInfo?>(null)
    val engine: StateFlow<EngineInfo?> = _engine.asStateFlow()

    // Bot: default (Hermes standard) + specialisti dell'hub (/p/<profile>).
    private val _bots = MutableStateFlow<List<BotInfo>>(emptyList())
    val bots: StateFlow<List<BotInfo>> = _bots.asStateFlow()
    private val _bot = MutableStateFlow("")
    val bot: StateFlow<String> = _bot.asStateFlow()

    // Comandi slash (menu "/" del composer): catalogo dell'hub, Scoped al bot attivo
    // (le skill cambiano per profilo → si azzera su setBot, come le sessioni).
    private val _slashCommands = MutableStateFlow<List<SlashRow>>(emptyList())
    val slashCommands: StateFlow<List<SlashRow>> = _slashCommands.asStateFlow()
    private var slashLoading = false

    // Progetti: ora vivono sul gateway (GET/POST /api/projects). La mappa
    // sessione→progetto è derivata dai loro session_ids: nessun archivio locale.
    private val _projects = MutableStateFlow<List<ProjectDto>>(emptyList())
    val projects: StateFlow<List<ProjectDto>> = _projects.asStateFlow()

    // -------------------------------------------------- model picker (per-chat) --

    /**
     * Selezione modello+effort PER sessione (HERMESCHAT_MODEL_PICKER). Chiave =
     * sessionId; NEW_CHAT_KEY = la chat corrente NON ancora creata sul gateway
     * (la selezione viene ri-chiavata al createSession di send()).
     * La selezione è ri-inviata nel body di ogni turno: il gateway NON la
     * persiste (scelta deliberata: l'override confermato require_model_lock non
     * è rimuovibile dal client, verificato live 2026-12-13), quindi "togli
     * selezione" nel picker è davvero un togli.
     */
    private val _modelSels = MutableStateFlow(emptyMap<String, ModelSel>())
    val modelSels: StateFlow<Map<String, ModelSel>> = _modelSels.asStateFlow()

    fun modelSelFor(sessionId: String?): ModelSel? = _modelSels.value[sessionId ?: NEW_CHAT_KEY]

    fun setModelSel(sessionId: String?, sel: ModelSel?) {
        val key = sessionId ?: NEW_CHAT_KEY
        val hadPick = _modelSels.value[key] != null
        val cleared = sel == null || sel.isEmpty
        _modelSels.update { m ->
            val n = m.toMutableMap()
            if (cleared) n.remove(key) else n[key] = sel
            n
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { hermesApp.cacheStore.saveModelSels(_modelSels.value) }
        }
        // "Predefinito" deve annullare DAVVERO la scelta: il modello usato dall'ultimo turno
        // resta scritto sulla sessione (pin), quindi va azzerato sul server — non basta
        // smettere di inviarlo nel body del turno successivo.
        if (cleared && hadPick && sessionId != null) {
            val c = client() ?: return
            viewModelScope.launch {
                runCatching { c.clearSessionModel(sessionId) }
                    .onFailure { e -> _ui.update { it.copy(banner = "Modello di default non ripristinato: ${errorText(e)}") } }
            }
        }
    }

    /**
     * Il gateway ha rifiutato la scelta (modello/provider sconosciuto o non collegato):
     * il chip non deve continuare a mostrare un modello che il server non userà. Si
     * toglie la selezione per questa chat e si spiega il motivo nel banner.
     */
    fun dropModelSel(sessionId: String?, reason: String) {
        setModelSel(sessionId, null)
        _ui.update { it.copy(banner = reason) }
    }

    /** Il catalogo modelli del gateway: si carica solo all'apertura del picker. */
    suspend fun loadModelCatalog(): ModelOptionsResponse {
        val c = client() ?: throw GatewayException(0, "Gateway non configurato")
        return c.modelOptions()
    }

    companion object {
        /** Chiave delle selezioni fatte su una chat NON ancora creata sul gateway. */
        const val NEW_CHAT_KEY = "__new__"

        /** Finestra di messaggi letta dal poll del badge (non-letti Assistente). */
        private const val BADGE_WINDOW = 30

        /** Frasi con cui il gateway spiega un pick rifiutato (400): vedi _model_pick_error. */
        private val MODEL_PICK_ERRORS = listOf(
            "non è disponibile su", "modello '", "provider '", "indica il provider",
        )
    }

    private val _projMap = MutableStateFlow<Map<String, String>>(emptyMap())
    val projMap: StateFlow<Map<String, String>> = _projMap.asStateFlow()
    private val _projectFilter = MutableStateFlow<String?>(null)
    val projectFilter: StateFlow<String?> = _projectFilter.asStateFlow()
    private var pendingProject: String? = null
    private var projectsLoading = false

    /** Il progetto a cui appartiene una sessione (nil = chat libera). */
    fun projectOf(sessionId: String?): String? = projectOfSession(_projects.value, sessionId)

    /** Unica via che scrive i progetti: la mappa deriva sempre dalla stessa lista. */
    private fun setProjects(list: List<ProjectDto>) {
        _projects.value = list
        _projMap.value = sessionProjectMap(list)
        viewModelScope.launch { hermesApp.configStore.saveProjectsCache(list) }
    }

    /** Applica alla lista la risposta del gateway (upsert per id). */
    private fun upsertProject(p: ProjectDto) {
        val cur = _projects.value
        setProjects(if (cur.any { it.id == p.id }) cur.map { if (it.id == p.id) p else it } else listOf(p) + cur)
    }

    // Feed attività globale (GET /api/activity): lo chiede la schermata, con il suo
    // polling; qui vive l'ultimo snapshot (mai un valore ricostruito a mano).
    private val _activityFeed = MutableStateFlow<ActivitySnapshot?>(null)
    val activitySnapshot: StateFlow<ActivitySnapshot?> = _activityFeed.asStateFlow()
    // Toggle "Ricerca profonda" del composer: stato del SINGOLO turno, spento di
    // default. Viene catturata DENTRO send() con snapshotAndClear(), non passata
    // dalla UI: così nessuna call-site può dimenticarla e il toggle si rispegne a
    // ogni avvio di run, qualunque esito la run abbia (fallita/interrotta inclusa).
    private val researchTurn = TurnToggle()
    val research: StateFlow<Boolean> = researchTurn.state

    fun toggleResearch() = researchTurn.toggle()

    private val _activityError = MutableStateFlow<String?>(null)
    val activityError: StateFlow<String?> = _activityError.asStateFlow()

    /** Un giro di polling (5 s) della schermata Attività. Ritorna l'errore, se c'è. */
    suspend fun refreshActivity(): String? {
        val c = client() ?: return "Gateway non configurato."
        val r = runCatching { withContext(Dispatchers.IO) { c.activity() } }
        if (r.isSuccess) {
            _activityFeed.value = r.getOrThrow()
            _activityError.value = null
            return null
        }
        val msg = errorText(r.exceptionOrNull() ?: RuntimeException("activity non riuscita"))
        _activityError.value = msg
        return msg
    }

    /** Stop di una run vista nel feed attività (run_id del gateway, non dell'app). */
    fun stopRunById(runId: String) {
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { c.stopRun(runId) } }
                .onFailure { e -> _ui.update { it.copy(banner = "Stop fallito: ${errorText(e)}") } }
            refreshActivity()
        }
    }

    private val approvalInFlight = mutableSetOf<String>()
    private val notifiedApprovals = mutableSetOf<String>()
    private var steerInFlight = false

    fun resolveApproval(approval: ApprovalRequest, choice: String) {
        val run = live.values.firstOrNull { it.chat.runId == approval.runId } ?: run {
            _ui.update { it.copy(banner = "Run non più disponibile per questa approval.") }
            return
        }
        val key = "${approval.runId}:${approval.requestId}"
        if (!approvalInFlight.add(key)) return
        viewModelScope.launch {
            try {
                runCatching {
                    run.client.approveRun(
                        runId = approval.runId,
                        requestId = approval.requestId,
                        choice = choice,
                        executionGeneration = approval.executionGeneration,
                    )
                }.onSuccess {
                    run.chat = run.chat.copy(approval = null)
                    if (_ui.value.sessionId == run.sid) _ui.update { it.copy(chat = run.chat) }
                }.onFailure { e ->
                    _ui.update { it.copy(banner = "Approval fallita: ${errorText(e)}") }
                }
            } finally {
                approvalInFlight.remove(key)
            }
        }
    }

    fun steer(text: String) {
        val run = live[_ui.value.sessionId] ?: return
        val runId = run.chat.runId ?: return
        val clean = text.trim()
        if (clean.isEmpty() || steerInFlight) return
        steerInFlight = true
        viewModelScope.launch {
            try {
                runCatching { run.client.steerRun(runId, clean) }
                    .onFailure { e -> _ui.update { it.copy(banner = "Steer fallito: ${errorText(e)}") } }
            } finally {
                steerInFlight = false
            }
        }
    }

    // Preferenze utente live (dalla schermata Impostazioni).
    val settings = hermesApp.settings

    init {
        // Niente collettore globale: ogni LiveRun ha il proprio collettore (startCollector)
        // che riduce sugli eventi dello stream di QUELLA sessione. È ciò che permette a
        // più run in corso su chat diverse di vivere contemporaneamente.
        restoreCacheThenSync()
        // Stato bot e progetti: il bot si ripristina dall'AppRuntime (config); i
        // progetti partono dalla cache dell'ultima risposta del gateway e vengono
        // subito riletti (la cache è il primo paint, mai la fonte).
        viewModelScope.launch {
            hermesApp.runtime.collect { rt -> _bot.value = rt?.config?.botProfile ?: "" }
        }
        viewModelScope.launch {
            _projects.value = hermesApp.configStore.loadProjectsCache()
            _projMap.value = sessionProjectMap(_projects.value)
        }
        // Selezioni modello per-chat: la cache è il primo paint; il body di ogni
        // turno le ri-invia, quindi sopravvivono a riavvii e cambio dispositivo.
        viewModelScope.launch {
            _modelSels.value = withContext(Dispatchers.IO) { hermesApp.cacheStore.loadModelSels() }
        }
        // J: si esce quando il TRIO ha risposto una volta, non appena l'engine c'è:
        // con l'hub che sale a pezzi (engine pronto, route hub ancora giù) uscire
        // presto lasciava bot e progetti finché l'avvio successivo.
        viewModelScope.launch {
            repeat(12) {
                if (client() != null && bootstrapOnce()) return@launch
                delay(2_000)
            }
        }
        // Inbox hub: mentre l'app è viva gli avvisi di cron/bot arrivano in <1 minuto
        // (a app chiusa copre il worker a 15 min). read_at è server-side, quindi
        // loop e worker non consegnano mai doppioni.
        // I: il loop gira SOLO con l'Owner almeno STARTED — un Service/ViewModel vivo
        // ma senza UI visibile non deve tenere sveglio il radio per due richieste al
        // minuto per sempre: la copertura in background è di HubPollWorker (15 min).
        viewModelScope.launch {
            delay(10_000)
            while (true) {
                if (isUiForeground() && hermesApp.settings.value.hubNotices) {
                    client()?.let { c ->
                        HubNotifier.pollAndNotify(hermesApp, c)
                        // Badge Inbox: cron del bot attivo in errore o con streak di
                        // fallimenti. Un fetch da 40 righe al minuto non pesa nulla;
                        // se fallisce (bot senza route jobs) lascia l'ultimo valore.
                        runCatching { c.listJobs() }.onSuccess { jobs ->
                            _jobAlerts.value = jobs.count {
                                it.last_status == "error" || it.failure_streak > 0
                            }
                        }
                    }
                }
                delay(60_000)
            }
        }
        // Niente poll di riallineamento qui: il poll da 3 s sulla chat aperta
        // vive nella composizione (LaunchedEffect sulla sessione in ChatUi), unico
        // posto che sa quando una chat è davvero visibile. syncOpenSession tiene
        // tutte le guardie: solo foreground, mai con run attiva, mai reseed cieco.
        // Badge non-letti della voce Assistente: quando la chat NON è aperta (e l'app
        // è in foreground) una GET /messages?limit=30 leggera conta le righe sopra il
        // watermark persistito. Finestra di 30: il badge non può salire oltre, e il
        // poll non pesa sulla rete.
        viewModelScope.launch {
            while (true) {
                delay(5_000)
                val id = _botChatId.value ?: continue
                if (_ui.value.sessionId == id) continue
                if (_ui.value.chat.running || live.containsKey(id)) continue
                if (!isUiForeground()) continue
                refreshAssistantBadge(id)
            }
        }
        // Ripresa dopo un task in background (figli di delegate_task): mentre la chat
        // aperta ha figli non terminali l'app legge il dettaglio sessione e, se
        // compare un active_run senza stream aperto, ci si attacca — la continuazione
        // dell'agente arriva così in streaming, con gli stessi stati run/phase già
        // usati. 4 s: abbastanza rapido da sembrare vivo, abbastanza lento da non
        // sembrare un secondo stream.
        viewModelScope.launch {
            while (true) {
                delay(4_000)
                if (!isUiForeground()) continue
                pollSessionContinuation()
            }
        }
    }

    /** true se c'è una UI dell'app visibile (stessa condizione usata da settleRun). */
    private fun isUiForeground(): Boolean = try {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    } catch (_: Throwable) {
        // ProcessLifecycleOwner non ancora inizializzato (processo in avvio): meglio
        // non polling che un crash nell'init del ViewModel.
        false
    }

    /**
     * Un giro di avvio: engine + bot + progetti letti insieme. true solo se hanno
     * risposto TUTTI e tre (il boot loop si ferma lì). I valori null lasciano in UI
     * l'ultimo buono/cached: mai sovrascrivere con un vuoto.
     */
    private suspend fun bootstrapOnce(): Boolean {
        val c = client() ?: return false
        val engine = runCatching { EngineMetrics.engineInfo(c.engineMetrics()) }.getOrNull()
        val bots = runCatching { c.hubBots() }.getOrNull()
        val projects = runCatching { c.listProjects() }.getOrNull()
        if (engine != null) _engine.value = engine
        if (bots != null && _bots.value.isEmpty()) _bots.value = bots
        if (projects != null) {
            val valid = projects.filter { it.id.isNotBlank() }
            setProjects(valid)
            migrateLegacyProjects()
        }
        return engine != null && bots != null && projects != null
    }

    /** Riduce gli eventi della run sul suo stato; aggiorna la UI solo se è la chat aperta. */
    private fun startCollector(run: LiveRun) {
        run.collector = viewModelScope.launch {
            run.bus.collect { ev ->
                // Meta per la vista Attività: tool corrente della run (display only).
                when (ev.type) {
                    "tool.started" -> { run.currentTool = ev.toolName; publishActivity() }
                    "run.completed", "run.failed", "run.cancelled" -> run.currentTool = null
                }
                run.chat = Reducer.apply(run.chat, ev)
                if (ev.type == "approval.request") {
                    val approval = ev.approval
                    val key = "${ev.runId ?: run.chat.runId}:${approval?.requestId}"
                    if (approval != null && hermesApp.settings.value.notifyApprovals && notifiedApprovals.add(key)) {
                        ChatService.notifyApproval(
                            getApplication(),
                            run.sid,
                            _ui.value.sessionTitle,
                            approval.command.ifBlank { approval.description },
                        )
                    }
                }
                if (ev.type == "run.started") publishActivity()
                if (_ui.value.sessionId != run.sid) {
                    if (ev.type == "run.completed") storeRunFollowups(run, ev.runId ?: run.chat.runId)
                    return@collect
                }
                _ui.update { it.copy(chat = run.chat) }
                if (ev.type == "run.completed" || ev.type == "run.failed" || ev.type == "run.cancelled") {
                    telemetryJob?.cancel()
                    _liveGen.value = null
                    // Il job media può sopravvivere al turno: canvas al watcher, così il
                    // file compare in chat da solo appena il manager lo dichiara pronto.
                    startGenWatch()
                    attachRunMetrics(run)
                    if (ev.type == "run.failed") {
                        _ui.update { it.copy(banner = it.chat.error ?: "Il run è fallito sul server.") }
                    }
                    if (ev.type == "run.completed") {
                        maybeAutoSpeak()
                        // Fonti + follow-up only on the successful turn (same timing
                        // discipline as metrics: after the 400ms history resync).
                        attachRunDecorations(run, ev.runId ?: run.chat.runId, ev.sources)
                    }
                }
            }
        }
    }

    /** Backfill periodico delle approval: il replay SSE può arrivare dopo il run.started. */
    private fun startApprovalPoll(run: LiveRun) {
        viewModelScope.launch {
            while (live[run.sid] === run && run.chat.running) {
                val runId = run.chat.runId
                if (!runId.isNullOrBlank()) {
                    val result = runCatching { run.client.runPendingApprovals(runId) }
                    if (result.isSuccess) {
                        val approval = result.getOrDefault(emptyList()).firstOrNull()
                        if (approval != null && live[run.sid] === run) {
                            run.chat = run.chat.copy(approval = approval)
                            val key = "${runId}:${approval.requestId}"
                            if (hermesApp.settings.value.notifyApprovals && notifiedApprovals.add(key)) {
                                ChatService.notifyApproval(
                                    getApplication(),
                                    run.sid,
                                    _ui.value.sessionTitle,
                                    approval.command.ifBlank { approval.description },
                                )
                            }
                            if (_ui.value.sessionId == run.sid) _ui.update { it.copy(chat = run.chat) }
                        }
                    }
                }
                delay(2_000)
            }
        }
    }

    /**
     * Lo stream di una run è finito (normale o errore): assesta lo stato, libera la
     * run, riconcilia la storia e notifica. Se la run è stata SOSTITUITA (nuovo
     * invio sulla stessa sessione) la callback è obsoleta e va ignorata.
     */
    private fun settleRun(run: LiveRun, err: Throwable?, userStopped: Boolean = false) {
        val current = live[run.sid]
        if (current != null && current !== run) return
        // Già assestata (es. stop locale followed by onClosed): una seconda passata
        // sarebbe un doppio refresh + la notifica "completata" di una run fermata.
        if (current == null && !run.chat.running) return
        run.watchdog?.cancel()
        run.watchdog = null
        run.source = null
        if (current === run) live.remove(run.sid)
        publishActivity()
        run.chat = if (!run.chat.running) run.chat else run.chat.copy(
            items = run.chat.items.map {
                if (it.state == "streaming" && it.text.isBlank()) it.copy(state = "failed") else it
            },
            running = false,
        )
        val settled = run.chat
        run.collector?.cancel()
        run.collector = null
        val attached = _ui.value.sessionId == run.sid
        if (attached) {
            if (err != null) {
                // Il gateway rifiuta un pick non valido con un 400 parlante (modello
                // sconosciuto / provider non collegato / ambiguo): il chip non deve
                // restare su un modello che il server non userà, quindi la selezione
                // per questa chat viene tolta e il motivo finisce nel banner.
                val gx = err as? GatewayException
                val pickRejected = gx?.code == 400 && MODEL_PICK_ERRORS.any {
                    gx.message.orEmpty().contains(it, ignoreCase = true)
                }
                if (pickRejected) dropModelSel(run.sid, errorText(err) + " — chat riportata al modello del bot.")
                else _ui.update { it.copy(banner = errorText(err)) }
            }
            _ui.update { it.copy(chat = settled) }
        }
        // Il run può essere continuato in background: storia e title cambiano lato server.
        refreshJobs.remove(run.sid)?.cancel()
        refreshJobs[run.sid] = viewModelScope.launch {
            delay(400)
            refreshJobs.remove(run.sid)
            if (attached) resyncMessages() else refreshCachedMessages(run.sid)
            refreshSessions()
        }
        val notify = hermesApp.settings.value.notifyDone && err == null && settled.error == null &&
            !userStopped &&
            // Notifica "completata" solo se il run è davvero andato a buon fine
            // (con errore o run.failed è fuorviante: c'è già il banner) e solo se
            // l'utente NON sta guardando quella chat: app in background oppure
            // stream in background mentre l'utente è su un'altra sessione.
            !(attached && ProcessLifecycleOwner.get().lifecycle.currentState
                .isAtLeast(Lifecycle.State.STARTED))
        val title = _ui.value.let { st ->
            if (st.sessionId == run.sid) st.sessionTitle else null
        } ?: settled.items.lastOrNull { it.role == "assistant" }?.text?.take(80)
        // Il servizio foreground (e la sua notifica ongoing) rappresenta LE run vive,
        // non la singola: `finished` a ogni settleRun fermava il servizio e sparava la
        // notifica di fine run mentre un'altra chat stava ancora streamando.
        if (live.isEmpty()) {
            ChatService.finished(getApplication(), run.sid, title, notify = notify)
        } else {
            ChatService.start(getApplication())
            if (notify) ChatService.notifyDone(getApplication(), run.sid, title)
        }
        attachNextQueued(run.sid)
    }

    /**
     * Chiusura netta di una run (stop utente, nuovo invio sulla stessa sessione,
     * cambio bot, cancellazione sessione, onCleared): a differenza di settleRun non
     * c'è un esito da notificare, ma se non resta nessuna run viva il servizio
     * foreground va spento — altrimenti la notifica "Hermes sta rispondendo" resta
     * ongoing per sempre (watchdog, setBot, deleteSession, onCleared).
     */
    /**
     * Ferma il run ANCHE sul gateway quando l'id non è mai arrivato in locale
     * (run.started in volo): senza POST /stop il run continua a bruciare token,
     * riappare nel feed Attività al poll successivo e openSession lo ri-attacca.
     */
    private fun requestRemoteStop(sid: String) {
        val c = client() ?: return
        val known = live[sid]?.chat?.runId
        viewModelScope.launch {
            val rid = known
                ?: runCatching { withContext(Dispatchers.IO) { c.sessionDetail(sid) } }.getOrNull()?.active_run?.run_id
            if (!rid.isNullOrBlank()) runCatching { withContext(Dispatchers.IO) { c.stopRun(rid) } }
        }
    }

    private fun closeRun(run: LiveRun) {
        if (live[run.sid] === run) live.remove(run.sid)
        lastSyncSig.remove(run.sid)
        publishActivity()
        // Un refresh già programmato a +400 ms non deve riscrivere la cache di una
        // sessione che sta per essere eliminata (deleteSession/closeRun la puliscono).
        refreshJobs.remove(run.sid)?.cancel()
        run.watchdog?.cancel()
        run.collector?.cancel()
        run.source?.cancel()
        if (live.isEmpty()) {
            ChatService.finished(getApplication(), null, null, notify = false)
        }
    }

    private fun closeAllRuns() {
        live.values.toList().forEach { closeRun(it) }
    }

    /**
     * Polling del motore mentre il run è in corso: tok/s live reale (niente stime).
     * Il job è uno solo perché il canvas segue la chat aperta; l'epoch resta della
     * run passata e si scrive UNA volta sola (riattaccare la stessa run non deve
     * spostare la finestra di ricerca delle sue metriche).
     */
    private fun startTelemetry(run: LiveRun) {
        telemetryJob?.cancel()
        if (run.startEpochSec == 0.0) run.startEpochSec = System.currentTimeMillis() / 1000.0
        telemetryJob = viewModelScope.launch {
            while (_ui.value.chat.running) {
                val c = client() ?: break
                try {
                    val m = c.engineMetrics()
                    _liveGen.value = EngineMetrics.live(m)
                    EngineMetrics.engineInfo(m)?.let { _engine.value = it }
                } catch (_: Exception) {
                    _liveGen.value = null
                }
                try {
                    _genJobs.value = EngineMetrics.genJobs(c.genJobs())
                } catch (_: Exception) {
                    // Hub senza /v1/engine/gen-jobs: canvas spento, telemetria intatta.
                    _genJobs.value = emptyList()
                }
                delay(1_200)
            }
            _liveGen.value = null
            // Fine turno ≠ fine generazione: il job resta sotto osservazione.
            startGenWatch()
        }
    }

    /**
     * Il canvas della generazione media segue il GPU manager, NON il turno: quando
     * l'agente chiude la run (il file arriva dal watcher, senza LLM) il job può essere
     * ancora queued/running. Questo watcher lo tiene a schermo con il progresso vero e,
     * appena il manager lo dichiara terminale, riallinea la chat aperta: così l'immagine
     * o il video compaiono da soli appena il file è pronto.
     */
    private fun startGenWatch() {
        if (genWatchJob?.isActive == true) return
        genWatchJob = viewModelScope.launch {
            var idle = 0
            var wasActive = _genJobs.value.any { it.status in GEN_ACTIVE_STATUSES }
            while (true) {
                val c = client() ?: break
                val jobs = withContext(Dispatchers.IO) {
                    runCatching { EngineMetrics.genJobs(c.genJobs()) }.getOrNull()
                }
                if (jobs == null) {
                    // Hub senza /v1/engine/gen-jobs (o rete giù): nessun canvas inventato.
                    if (!wasActive) _genJobs.value = emptyList()
                    break
                }
                _genJobs.value = jobs
                if (jobs.any { it.status in GEN_ACTIVE_STATUSES }) {
                    wasActive = true
                    idle = 0
                } else {
                    idle++
                    if (wasActive) {
                        // Attivo → terminale: il file esiste sul server. Si riallinea
                        // subito, senza aspettare un turno LLM o un gesto dell'utente.
                        wasActive = false
                        syncOpenSession()
                    }
                    if (idle >= 4) break // ultimo frame ~8 s, poi il canvas sparisce
                }
                delay(2_000)
            }
            _genJobs.value = emptyList()
            genWatchJob = null
        }
    }

    /**
     * Riallinea la chat APERTA ai messaggi del server quando nessuna run è in corso:
     * è la via con cui compaiono in chat i file recapitati da
     * `POST /api/sessions/{id}/media` (watcher media, nessun turno LLM) e i messaggi
     * scritti da un altro device. Riscrive solo se il set è davvero cambiato, e
     * riporta le decorazioni (fonti, contatori, follow-up) sugli item nuovi.
     */
    private val lastSyncSig = HashMap<String, String>()

    fun syncOpenSession() {
        val id = _ui.value.sessionId ?: return
        val st = _ui.value
        if (st.chat.running || st.loading || syncInFlight) return
        if (!isUiForeground()) return
        val c = client() ?: return
        syncInFlight = true
        viewModelScope.launch {
            try {
                val rows = withContext(Dispatchers.IO) {
                    runCatching { c.listMessages(id) }.getOrNull()
                } ?: return@launch
                // Con il poll da 3 s si salva solo se il set è cambiato: senza,
                // la chat ferma rilegge e scrive l'intero file di cache ogni 3 s
                // (500 righe, data URL degli allegati comprese).
                // Badge/watermark: SEMPRE, non solo quando il set cambia — è
                // questo percorso che azzera i "non letti" quando l'utente torna
                // in fondo senza messaggi nuovi.
                noteAssistantRows(id, rows)
                val last = rows.lastOrNull()
                val sig = rows.size.toString() + ":" + (last?.id ?: 0L) + ":" + (last?.content?.toString()?.hashCode() ?: 0)
                if (lastSyncSig[id] == sig) return@launch
                lastSyncSig[id] = sig
                withContext(Dispatchers.IO) { hermesApp.cacheStore.saveMessages(id, rows) }
                val fresh = Reducer.historyItems(rows)
                _ui.update { cur ->
                    if (cur.sessionId != id || cur.chat.running) cur
                    else {
                        val now = cur.chat.items
                        val same = now.size == fresh.size &&
                            (fresh.isEmpty() || now.lastOrNull()?.text == fresh.last().text)
                        if (same) cur
                        else cur.copy(chat = cur.chat.copy(items = Reducer.mergeDecorations(fresh, now)))
                    }
                }
                // Stessa finestra letta = anche il watermark/badge del thread
                // Assistente si aggiornano qui (zero non-letti se la lista è in fondo).
                noteAssistantRows(id, rows)
            } finally {
                syncInFlight = false
            }
        }
    }

    /**
     * Un giro del poll di continuazione (4 s, solo foreground): la chat aperta ha
     * figli di delegate_task NON terminali. Si riallinea lo stato dei figli dalla
     * tabella del gateway (`GET /v1/runs/{runId}/subagents` → stessi eventi sintetici
     * del backfill, mai uno stato inventato) e, se il dettaglio sessione dichiara un
     * active_run e non c'è nessuno stream aperto su quella sessione, ci si attacca:
     * è così che la ripresa dell'agente dopo la fine dei sub arriva in chat in
     * streaming. Figli tutti conclusi e nessun active_run → banner/chip via.
     */
    private var continuationInFlight = false
    private fun pollSessionContinuation() {
        val id = _ui.value.sessionId ?: return
        if (!Reducer.hasPendingSubagents(_ui.value.chat.subagents)) return
        val c = client() ?: return
        val runId = _ui.value.chat.runId
        if (continuationInFlight) return
        continuationInFlight = true
        viewModelScope.launch {
            try {
                if (_ui.value.sessionId != id) return@launch
                // 1) stato reale dei figli dalla fonte (il replay può non averli più).
                if (runId != null) {
                    val events = withContext(Dispatchers.IO) {
                        runCatching { c.runSubagentEvents(runId) }.getOrDefault(emptyList())
                    }
                    if (events.isNotEmpty() && _ui.value.sessionId == id) {
                        _ui.update { st ->
                            if (st.sessionId != id) st
                            else st.copy(chat = events.fold(st.chat) { acc, ev -> Reducer.apply(acc, ev) })
                        }
                    }
                }
                if (_ui.value.sessionId != id) return@launch
                // 2) il run di continuazione esiste? (mai attaccarsi a uno terminale)
                val detail = withContext(Dispatchers.IO) {
                    runCatching { c.sessionDetail(id) }.getOrNull()
                }
                val ar = Reducer.liveActiveRun(detail?.active_run)
                if (ar != null && Reducer.shouldAttachContinuation(
                        _ui.value.chat.subagents, ar, live.containsKey(id))
                ) {
                    attachActiveRun(c, id, ar.run_id)
                    return@launch
                }
                // 3) nessun run vivo e nessun figlio in corso: la sezione si toglie,
                //    come fa il desktop quando il task in background finisce.
                _ui.update { st ->
                    if (st.sessionId != id || st.chat.running || live.containsKey(id)) st
                    else st.copy(chat = st.chat.copy(subagents = Reducer.subagentsOrEmpty(st.chat.subagents)))
                }
            } finally {
                continuationInFlight = false
            }
        }
    }

    /** Attacca i contatori misurati della chiamata-risposta all'ultimo messaggio assistant. */
    private fun attachRunMetrics(run: LiveRun) = viewModelScope.launch {
        delay(500) // il motore scrive nel log di richiesta a fine chiamata
        val c = client() ?: return@launch
        try {
            val gen = EngineMetrics.lastRunMetrics(c.engineMetrics(), run.startEpochSec) ?: return@launch
            _ui.update { st ->
                val idx = st.chat.items.indexOfLast { it.role == "assistant" && it.state != "streaming" }
                if (idx < 0) st else {
                    val updated = st.chat.items.toMutableList()
                    updated[idx] = updated[idx].copy(gen = gen)
                    st.copy(chat = st.chat.copy(items = updated))
                }
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Decorazioni post-risposta in stile ChatGPT: fonti web del turno (già nel
     * run.completed) + chip follow-up (GET /v1/runs/{id}/followups). Stessa
     * disciplina temporale di attachRunMetrics: dopo il resync a 400ms, così le
     * decorazioni sopravvivono al refresh della storia. Se nel frattempo l'utente
     * ha già rilanciato (chat.running) o cambiato chat, non si applica nulla.
     */
    private fun attachRunDecorations(run: LiveRun, runId: String?, sources: List<SourceRef>) = viewModelScope.launch {
        delay(600)
        fun decorate(update: (UiMsg) -> UiMsg): Boolean {
            if (_ui.value.sessionId != run.sid) return false
            var applied = false
            _ui.update { st ->
                if (st.chat.running) return@update st
                val idx = st.chat.items.indexOfLast { it.role == "assistant" && it.state != "streaming" }
                if (idx < 0) st else {
                    applied = true
                    val updated = st.chat.items.toMutableList()
                    updated[idx] = update(updated[idx])
                    st.copy(chat = st.chat.copy(items = updated))
                }
            }
            return applied
        }
        if (sources.isNotEmpty()) decorate { m -> if (m.sources.isEmpty()) m.copy(sources = sources) else m }
        val rid = runId ?: return@launch
        val c = client() ?: return@launch
        try {
            val list = c.runFollowups(rid)
            if (list.isNotEmpty() && decorate { m -> m.copy(followups = list) }) {
                // Persistiti per sessione: chiusura app e cambio chat non li perdono
                // più; si cancellano al prossimo prompt/chip (send()).
                val text = _ui.value.chat.items
                    .lastOrNull { it.role == "assistant" && it.state != "streaming" }?.text.orEmpty()
                if (text.isNotBlank()) withContext(Dispatchers.IO) {
                    hermesApp.cacheStore.saveFollowup(
                        run.sid, FollowupAnchor(Reducer.followupAnchorText(text), list),
                    )
                }
            }
        } catch (_: Exception) {
            // Hub senza route followups (gateway vecchio): niente chip, resto intatto.
        }
    }

    /** Followup di una run chiusa in background (chat non aperta): salvati lo stesso,
     *  così tornando nella chat i chip dell'ultima risposta ci sono. */
    private fun storeRunFollowups(run: LiveRun, runId: String?) {
        if (runId.isNullOrBlank()) return
        viewModelScope.launch {
            val list = runCatching { run.client.runFollowups(runId) }.getOrDefault(emptyList())
            if (list.isEmpty()) return@launch
            val text = run.chat.items
                .lastOrNull { it.role == "assistant" && it.state != "streaming" && it.text.isNotBlank() }
                ?.text ?: return@launch
            withContext(Dispatchers.IO) {
                hermesApp.cacheStore.saveFollowup(
                    run.sid, FollowupAnchor(Reducer.followupAnchorText(text), list),
                )
            }
        }
    }

    /** Il prompt inviato (o il chip scelto) consuma i followup del turno precedente. */
    private fun clearStoredFollowups(sid: String?) {
        val s = sid ?: return
        viewModelScope.launch { withContext(Dispatchers.IO) { hermesApp.cacheStore.clearFollowup(s) } }
    }

    private fun client(): GatewayClient? = hermesApp.runtime.value?.client

    /**
     * Client per un profilo specifico: lo stesso del bot attivo se coincide,
     * altrimenti un GatewayClient identico ma scoped su /p/<profile>. Le connessioni
     * HTTP stanno nel pool condiviso del transport: un client per profilo non costa
     * thread né socket extra.
     */
    private fun clientFor(profile: String): GatewayClient? =
        hermesApp.runtime.value?.let { rt ->
            if (profile == rt.config.botProfile) rt.client
            else GatewayClient(rt.config.copy(botProfile = profile))
        }

    /** Profilo a cui appartiene una riga mostrata nella lista unificata. */
    private fun rowProfile(id: String): String {
        val rows = _sessions.value.filter { it.id == id }
        return rows.firstOrNull { it.botProfile == _bot.value }?.botProfile
            ?: rows.firstOrNull()?.botProfile
            ?: _bot.value
    }

    fun restoreCacheThenSync() {
        // SharedPreferences + JSON sulla Main: con liste grandi è jank/ANR a freddo.
        viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) { hermesApp.cacheStore.loadSessions() }
            // Il cache può contenere liste prese da versioni senza filtro: ripulito anche qui
            // (visibilità storia) e senza la chat continua del bot (voce sua nel drawer).
            cached?.let {
                _sessions.value = hideBotChatSession(
                    it.filter { r -> r.visibleInHistory() }, _botChatId.value,
                )
            }
            refreshSessions()
            loadBots()
        }
    }

    /**
     * Lista UNIFICATA di tutti i bot dell'hub: registro via GET /v1/hub/bots e
     * lettura parallela di /p/<profile>/api/sessions per ogni specialista (la
     * standard sta senza prefisso). I bot nascosti (non-Hermes) non si leggono;
     * un profilo che risponde errore (es. chiave diversa → 401) non rompe la
     * lista: le sue righe restano quelle dell'ultimo giro riuscito, se c'erano.
     */
    fun refreshSessions(titleFilter: String? = null) {
        val rt = hermesApp.runtime.value ?: return
        val ep = sessionsEpoch
        viewModelScope.launch {
            val c = rt.client
            // Registro bot: serve una volta sola per sapere quali profili leggere.
            val bots = _bots.value.ifEmpty {
                runCatching { c.hubBots() }.getOrDefault(emptyList()).also { if (it.isNotEmpty()) _bots.value = it }
            }
            val profiles = buildList {
                add("") // il bot standard non ha prefisso
                for (b in bots) {
                    if (b.hidden || b.isDefault || b.profile.isBlank()) continue
                    if (b.profile != rt.config.botProfile) add(b.profile)
                }
                if (rt.config.botProfile.isNotBlank() && rt.config.botProfile !in this) add(rt.config.botProfile)
            }
            val results = profiles.map { p ->
                async(Dispatchers.IO) {
                    val cl = if (p == rt.config.botProfile) c else GatewayClient(rt.config.copy(botProfile = p))
                    p to runCatching { cl.listSessions(titleFilter = titleFilter) }.getOrNull()
                }
            }.awaitAll()
            // Risposta obsoleta (bot cambiato nel frattempo): scarta.
            if (ep != sessionsEpoch) return@launch
            val ok = results.filter { it.second != null }.associate { it.first to it.second!! }
            // Profilo temporaneamente irraggiungibile: le sue righe non spariscono.
            val kept = results.filter { it.second == null }.associate { (p, _) ->
                p to _sessions.value.filter { it.botProfile == p }
            }
            val merged = mergeSessionLists(ok + kept)
            val valid = hideBotChatSession(merged.filter { it.id.isNotBlank() }, _botChatId.value)
            _sessions.value = valid
            withContext(Dispatchers.IO) { hermesApp.cacheStore.saveSessions(valid) }
            // Discovery bot_chat: la lista è il momento giusto (una GET in
            // più, best-effort). Se la rotta non c'è la voce Assistente
            // semplicemente non appare; si ritenta a ogni refresh.
            if (_botChatId.value == null) refreshAssistantDiscovery()
        }
    }

    /**
     * Risolve la chat continua del bot attivo (GET /v1/hub/bot_chat, contract
     * {"session_id": "..."}): 404/401/shape errata → null, nessuna voce nel drawer
     * e nessun crash. Con l'id la voce di sezione in cima al drawer compare (non è
     * una chat della lista: `hideBotChatSession` la tiene fuori da "Fissate").
     */
    private fun refreshAssistantDiscovery() {
        val c = client() ?: return
        val ep = sessionsEpoch
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) { runCatching { c.hubBotChatId() }.getOrNull() }
            if (ep != sessionsEpoch) return@launch // bot cambiato: id di un altro bot
            if (id == null) return@launch
            _botChatId.value = id
            _sessions.update { hideBotChatSession(it, id) }
            // Watermark persistito (per id sessione) e primo conteggio del badge.
            // La mappa vive sul thread del ViewModel: si legge su IO, si scrive qui.
            val marks = withContext(Dispatchers.IO) { hermesApp.cacheStore.loadReadMarks() }
            _readMarks.putAll(marks)
            refreshAssistantBadge(id)
        }
    }

    /**
     * Giro del badge: legge l'ultima finestra di messaggi della chat continua e
     * conta ciò che sta sopra il watermark. Un errore di rete NON scrive mai uno
     * zero: resta l'ultimo conteggio (il giro dopo riprova).
     */
    private fun refreshAssistantBadge(id: String) {
        val c = client() ?: return
        if (badgeInFlight) return
        badgeInFlight = true
        viewModelScope.launch {
            try {
                val rows = withContext(Dispatchers.IO) {
                    runCatching { c.listMessages(id, BADGE_WINDOW) }.getOrNull()
                } ?: return@launch
                if (id != _botChatId.value) return@launch // bot cambiato: finestra di un altro bot
                noteAssistantRows(id, rows)
            } finally {
                badgeInFlight = false
            }
        }
    }

    /**
     * Watermark/badge dai messaggi appena letti della chat continua del bot.
     * - chat APERTA e lista ancorata in fondo → l'utente ha visto tutto: watermark =
     *   ultimo id dell'ultima finestra, badge a 0 (persistito, vale anche dopo il
     *   riavvio dell'app).
     * - chat chiusa, o aperta ma scrollata in alto → badge = righe dell'assistente
     *   più recenti del watermark (mai i turni dell'utente: AssistantUnread).
     * - nessun watermark ancora scritto (prima installazione) → si semina adesso: il
     *   pregresso non è "non letto", da qui in poi sì.
     */
    private fun noteAssistantRows(id: String, rows: List<MsgRow>) {
        if (id != _botChatId.value) return
        val seen = AssistantUnread.watermarkOf(rows)
        if (seen.isEmpty) return
        val stored = _readMarks[id]
        val open = _ui.value.sessionId == id
        if ((open && openChatAtBottom) || stored == null) {
            _readMarks[id] = seen
            if (open && openChatAtBottom) _assistantUnread.value = 0
            viewModelScope.launch {
                withContext(Dispatchers.IO) { hermesApp.cacheStore.saveReadMark(id, seen) }
            }
            return
        }
        _assistantUnread.value = AssistantUnread.count(rows, stored)
    }

    /**
     * La UI dice se la lista della chat aperta è in fondo (reverseLayout: indice 0).
     * Segnale reale, non presunto: è così che "arrivato in fondo" diventa il
     * watermark, e uno scroll in alto riporta i messaggi nuovi tra i non-letti.
     */
    fun setOpenChatAtBottom(atBottom: Boolean) {
        if (_ui.value.sessionId != _botChatId.value) return
        if (atBottom == openChatAtBottom) return
        openChatAtBottom = atBottom
    }

    /**
     * Apre il thread "Assistente". L'id viene dalla discovery; se non è ancora
     * risolta si prova una sola risoluzione col client del bot target e, se la
     * rotta non risponde (404/401), si apre la sessione portata dalla notifica
     * (fallback ?s=) o non si fa nulla: mai un crash.
     */
    fun openAssistant(fallbackSessionId: String? = null, profile: String? = null) {
        if (!profile.isNullOrBlank() && profile != _bot.value) setBot(profile)
        val target = profile?.takeIf { it.isNotBlank() } ?: _bot.value
        _botChatId.value?.takeIf { _bot.value == target }?.let { openSession(it); return }
        viewModelScope.launch {
            val c = withTimeoutOrNull(5_000) {
                hermesApp.runtime.first { it != null && it.config.botProfile == target }?.client
            }
            val sid = c?.let {
                withContext(Dispatchers.IO) { runCatching { it.hubBotChatId() }.getOrNull() }
            }
            if (sid != null && _bot.value == target) {
                _botChatId.value = sid
                _sessions.update { hideBotChatSession(it, sid) }
                _readMarks.putAll(withContext(Dispatchers.IO) { hermesApp.cacheStore.loadReadMarks() })
            }
            val pick = sid ?: fallbackSessionId?.takeIf { it.isNotBlank() }
            if (pick != null) openSession(pick, profile)
        }
    }

    /** L'identità che il motore riporta di sé (engine.model via GET /v1/engine/metrics). */
    fun refreshEngine() {
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { EngineMetrics.engineInfo(c.engineMetrics()) }.onSuccess { _engine.value = it }
        }
    }

    /** Registro bot hub (GET /v1/hub/bots): standard + specialisti per il picker. */
    private var botsLoading = false
    fun loadBots() {
        val c = client() ?: return
        if (_bots.value.isNotEmpty() || botsLoading) return
        botsLoading = true
        viewModelScope.launch {
            try { runCatching { c.hubBots() }.onSuccess { _bots.value = it } }
            finally { botsLoading = false }
        }
    }

    /** Catalogo comandi slash per il menu "/" del composer (per-bot, come le skill). */
    fun refreshCommands() {
        val c = client() ?: return
        if (_slashCommands.value.isNotEmpty() || slashLoading) return
        slashLoading = true
        viewModelScope.launch {
            try { runCatching { c.listCommands() }.onSuccess { _slashCommands.value = it } }
            finally { slashLoading = false }
        }
    }

    /**
     * Cambia il bot con cui si parla: ricostruisce il client scoped (/p/<profile>)
     * e mostra le sessioni di quel bot. "" = Hermes standard.
     */
    fun setBot(profile: String) {
        if (profile == _bot.value) return
        _bot.value = profile
        sessionsEpoch++
        // La lista chat è unificata su tutti i bot: il cambio bot NON la svuota
        // più; al massimo cambiano le righe del profilo al prossimo refresh.
        // La chat continua è per-bot: l'id del bot vecchio non vale col nuovo client
        // (verrà ririsolto dal refreshSessions qui sotto). Idem il badge: zero fino a
        // quando la discovery del nuovo bot non ha risposto (voce nascosta).
        _botChatId.value = null
        _assistantUnread.value = 0
        openChatAtBottom = false
        // Catalogo comandi e skill cambiano col bot: si ricaricherà col nuovo client.
        _slashCommands.value = emptyList()
        _projectFilter.value = null
        // Il client corrente cambia: gli stream dei run vecchi non hanno più un client
        // valido a cui appartenere, si chiudono tutti (nuovo bot = nuovo contesto).
        // Con un id noto si ferma anche il run sul gateway (stessa lezione del
        // deleteSession: continue_on_disconnect lascia la run viva).
        live.values.forEach { r -> if (!r.chat.runId.isNullOrBlank()) requestRemoteStop(r.sid) }
        closeAllRuns()
        newChat()
        viewModelScope.launch {
            hermesApp.saveBot(profile)
            loadBots()
            refreshSessions()
        }
    }

    fun openSession(id: String, profile: String? = null) {
        // La lista unificata contiene chat di tutti i bot: il profilo della riga
        // (anche "" per lo standard) deve scegliere il client, non il bot attivo.
        val target = sessionProfileFor(_sessions.value, id, profile, _bot.value)
        if (target != _bot.value) setBot(target)
        val row = _sessions.value.firstOrNull { it.id == id && it.botProfile == target }
        // Se la sessione ha una run LIVE (in streaming anche mentre eri su un'altra
        // chat) lo stato — running + risposta parziale + reasoning + runId — vive nel
        // suo LiveRun: si riaggancia tutto e la rete non deve sovrascriverlo (gli
        // eventi live battono lo snapshot server).
        val run = live[id]
        _ui.value = ChatScreenState(
            sessionId = id, sessionTitle = row?.title,
            chat = run?.chat ?: ChatUiState(), loading = run == null,
        )
        // Il thread Assistente si apre ANCORATO in fondo (reverseLayout: l'indice 0 è
        // l'ultimo messaggio): da qui in poi è la UI a dire se l'utente si scosta,
        // con setOpenChatAtBottom. Per le altre chat il flag non viene mai usato.
        openChatAtBottom = id == _botChatId.value
        // La telemetria generazione segue la chat aperta: se ha una run in corso si
        // riattacca, altrimenti si azzera (altrimenti mostra i numeri di un'altra run).
        if (run != null && run.chat.running) {
            startTelemetry(run)
        } else {
            telemetryJob?.cancel()
            _liveGen.value = null
            _genJobs.value = emptyList()
        }
        viewModelScope.launch {
            // L: niente fallback sul client vecchio. Se il runtime del bot richiesto
            // non arriva, leggere con `client()` significherebbe interrogare l'altro
            // bot: la sessione non esiste lì → 404 o, peggio, una chat fantasma.
            val c = withTimeoutOrNull(5_000) {
                hermesApp.runtime.first { it != null && it.config.botProfile == target }?.client
            } ?: run {
                // Niente lettura col bot sbagliato, ma la UI non resta a guardare
                // uno spinner per sempre: si ferma e dice cosa non è pronto.
                _ui.update {
                    if (it.sessionId == id) it.copy(
                        loading = false,
                        banner = "Il bot \"${target.ifBlank { "Hermes" }}\" non è pronto: riprova tra un secondo.",
                    ) else it
                }
                return@launch
            }
            // Cache letta su IO (file potenzialmente grandi): prima paint, poi rete.
            val cached = withContext(Dispatchers.IO) { hermesApp.cacheStore.loadMessages(id) }
            // Chip follow-up dell'ultimo turno salvati su disco: si riattaccano alla
            // risposta dell'agente se è ancora l'ultimo messaggio della chat.
            val anchor = withContext(Dispatchers.IO) { hermesApp.cacheStore.loadFollowup(id) }
            if (cached != null) {
                _ui.update { if (it.sessionId == id && it.chat.items.isEmpty() && live[id] == null) it.copy(chat = Reducer.applyStoredFollowups(Reducer.seeded(cached), anchor)) else it }
            }
            runCatching { c.listMessages(id) }
                .onSuccess { rows ->
                    withContext(Dispatchers.IO) { hermesApp.cacheStore.saveMessages(id, rows) }
                    _ui.update {
                        if (it.sessionId == id) {
                            it.copy(
                                chat = if (it.chat.running || live[id] != null) it.chat
                                       else Reducer.applyStoredFollowups(Reducer.seeded(rows), anchor),
                                loading = false,
                            )
                        } else it
                    }
                    // Apertura del thread Assistente = l'utente è arrivato in fondo:
                    // watermark all'ultimo messaggio e badge a 0 (notaAssistantRows
                    // applica la regola, che per le altre chat è un niente).
                    noteAssistantRows(id, rows)
                }
                .onFailure { e ->
                    _ui.update { if (it.sessionId == id) it.copy(loading = false, banner = if (cached != null) "Storia dal server non aggiornata: ${errorText(e)}" else errorText(e)) else it }
                }
            // Multi-device: la sessione può avere un run vivo avviato su un altro
            // device. Con i messaggi già a schermo, si legge il dettaglio sessione:
            // se c'è un active_run non terminale si marca chat.running, si ricorda
            // il suo runId (lo Stop funziona anche da qui) e si apre lo stream dei
            // suoi eventi con replay completo — lo stesso dispatcher dei run locali.
            // Coda media ancora viva sul GPU manager: il canvas deve comparire anche se
            // la run che l'ha avviata è già chiusa (il file arriva dal watcher).
            if (live[id] == null && _ui.value.sessionId == id) startGenWatch()
            if (_ui.value.sessionId == id && live[id] == null) {
                runCatching { c.sessionDetail(id) }.onSuccess { detail ->
                    // Lettura anche qui: se il run è vivo (status non terminale) si
                    // attacca, così la ripresa dell'agente dopo i task in background
                    // arriva in streaming invece di restare solo la history.
                    val ar = Reducer.liveActiveRun(detail.active_run) ?: return@onSuccess
                    attachActiveRun(c, id, ar.run_id)
                }
            }
        }
    }

    fun deleteSession(id: String) {
        // Lista unificata: la riga può appartenere a un altro bot → client scoped.
        val prof = rowProfile(id)
        val c = clientFor(prof) ?: return
        // Se la sessione aveva una run live, il suo stream va chiuso: la sessione
        // non esiste più e la UI non la riaprirà mai più.
        // "continue_on_disconnect" è sempre true: senza stop esplicito il run
        // continua sul server sopra una sessione che non esiste più, e resta
        // visibile nel feed Attività come run "orfana".
        requestRemoteStop(id)
        live[id]?.let { closeRun(it) }
        if (_ui.value.sessionId == id) newChat()
        _sessions.update { rows -> rows.filterNot { it.id == id && it.botProfile == prof } }
        if (_projMap.value.containsKey(id)) assignProject(id, null)
        viewModelScope.launch {
            runCatching { c.deleteSession(id) }
                .onSuccess {
                    // La cache messaggi della sessione cancellata NON si ricicla:
                    // senza clearMessages resterebbe per sempre su disco (e un id
                    // futuro potrebbe riusare quel file).
                    withContext(Dispatchers.IO) {
                        hermesApp.cacheStore.clearMessages(id)
                        hermesApp.cacheStore.clearFollowup(id)
                        hermesApp.cacheStore.saveSessions(_sessions.value)
                    }
                }
                .onFailure { e -> _ui.update { it.copy(banner = "Eliminazione fallita: ${errorText(e)}") }; refreshSessions() }
        }
    }

    /** Rinomina e/o fissa una sessione (PATCH sul gateway: vale anche da desktop). */
    fun updateSession(id: String, title: String? = null, pinned: Boolean? = null) {
        // Lista unificata: agisci sul profilo della riga, non su quello attivo.
        val prof = rowProfile(id)
        val c = clientFor(prof) ?: return
        viewModelScope.launch {
            runCatching { c.updateSession(id, title, pinned) }
                .onSuccess {
                    _sessions.update { rows ->
                        rows.map { if (it.id == id && it.botProfile == prof) it.copy(title = title ?: it.title, pinned = pinned ?: it.pinned) else it }
                    }
                    // SharedPreferences + JSON sulla Main: con la lista lunga è jank
                    // (stessa correzione già applicata in refreshSessions).
                    withContext(Dispatchers.IO) { hermesApp.cacheStore.saveSessions(_sessions.value) }
                    if (_ui.value.sessionId == id) _ui.update { it.copy(sessionTitle = title ?: it.sessionTitle) }
                }
                .onFailure { e -> _ui.update { it.copy(banner = "Aggiornamento sessione fallito: ${errorText(e)}") }; refreshSessions() }
        }
    }

    /** Banner per errori generati fuori dalle coroutine di run (export, ecc.). */
    fun banner(text: String) { _ui.update { it.copy(banner = text) } }

    /** Testo esportabile/condivisibile di una sessione. */
    suspend fun exportText(id: String): String? {
        val c = clientFor(rowProfile(id)) ?: return null
        return runCatching {
            val rows = c.listMessages(id)
            val body = rows.filter { it.role == "user" || it.role == "assistant" }
                .joinToString("\n\n") { m ->
                    val who = if (m.role == "user") "TU" else "HERMES"
                    "$who:\n${textOf(m.content)}"
                }
            // listMessages segue i cursor fino a 5.000 righe; oltre quel tetto il
            // transcript è esplicitamente parziale.
            val note = if (rows.size >= 5_000)
                "\n\n⚠ Transcript limitato a 5.000 messaggi."
            else ""
            body + note
        }.getOrNull()
    }

    /** "TTS automatico": a run completato legge l'ultima risposta se l'opzione è attiva. */
    private fun maybeAutoSpeak() {
        if (!hermesApp.settings.value.autoSpeak) return
        val last = _ui.value.chat.items.lastOrNull { it.role == "assistant" && it.state != "streaming" } ?: return
        if (last.text.isNotBlank()) speak(last.id, last.text)
    }

    /** Elimina TUTTE le chat del bot corrente (il gateway non ha una route bulk). */
    fun deleteAllSessions() {
        val cur = hermesApp.runtime.value?.config?.botProfile ?: return
        val c = client() ?: return
        // La riga "Assistente" è la chat continua del bot: "elimina tutte le chat"
        // non deve cancellare la sessione di servizio del server.
        // La lista è unificata: si cancellano solo le righe del bot corrente.
        val ids = _sessions.value.filter { it.botProfile == cur && it.id != _botChatId.value }.map { it.id }
        if (ids.isEmpty()) return
        if (_ui.value.sessionId != null) newChat()
        _sessions.update { rows -> rows.filterNot { it.botProfile == cur } }
        // continue_on_disconnect è sempre true: senza stop resterebbero N run
        // orfani sul gateway su sessioni che stanno per essere cancellate.
        live.values.forEach { r -> if (!r.chat.runId.isNullOrBlank()) requestRemoteStop(r.sid) }
        closeAllRuns()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { hermesApp.cacheStore.saveSessions(_sessions.value) }
            val failed = ids.count { id -> runCatching { c.deleteSession(id) }.isFailure }
            if (failed > 0) {
                _ui.update { it.copy(banner = "$failed di ${ids.size} chat non eliminate (il resto sì): lista ricaricata dal server.") }
            }
            refreshSessions()
            // Le chat cancellate escono anche dai progetti: è il gateway la fonte della
            // mappa, quindi si rilegge dopo il bulk delete.
            refreshProjects()
        }
    }

    fun newChat(inProject: String? = null) {
        pendingProject = inProject ?: _projectFilter.value
        // NON si tocca nulla che riguardi le run: gli stream delle chat già avviate
        // restano aperti e continuano ad accumulare stato nei loro LiveRun.
        // "Nuova chat" non deve poter uccidere nessuna run: era il bug segnalato.
        telemetryJob?.cancel()
        genWatchJob?.cancel()
        genWatchJob = null
        _liveGen.value = null
        _genJobs.value = emptyList()
        stopTts()
        _ui.value = ChatScreenState()
    }

    /** Rifresca la cache messaggi di una sessione NON aperta (stream in background chiuso). */
    private fun refreshCachedMessages(sid: String) {
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { c.listMessages(sid) } }
                .onSuccess { rows -> withContext(Dispatchers.IO) { hermesApp.cacheStore.saveMessages(sid, rows) } }
        }
    }

    // ------------------------------------------------------------ progetti --

    fun setProjectFilter(id: String?) { _projectFilter.value = id }

    /**
     * GET /api/projects. La lista è globale (store hub), non del bot: si legge una
     * sola volta per runtime. In caso di errore resta l'ultima lista buona (o la
     * cache del gateway letta all'avvio): un hub spento non cancella i progetti.
     */
    fun refreshProjects() {
        val c = client() ?: return
        if (projectsLoading) return
        projectsLoading = true
        viewModelScope.launch {
            try {
                runCatching { withContext(Dispatchers.IO) { c.listProjects() } }
                    .onSuccess { rows ->
                        val valid = rows.filter { it.id.isNotBlank() }
                        setProjects(valid)
                        migrateLegacyProjects()
                    }
            } finally {
                projectsLoading = false
            }
        }
    }

    /**
     * I progetti creati nell'app prima degli endpoint progetti esistono solo nel
     * DataStore: una volta sola (flag) vengono creati sul gateway e le loro chat
     * riagganciate. Solo se il gateway non ha ancora progetti, per non creare
     * doppioni con quelli già presenti sul server.
     */
    private suspend fun migrateLegacyProjects() {
        val store = hermesApp.configStore
        if (store.projectsMigrationDone()) return
        val (legacy, legacyMap) = withContext(Dispatchers.IO) { store.loadLegacyProjects() }
        if (legacy.isEmpty()) return
        // Il flag si mette DOPO: scritto prima, un tentativo a rete giù bruciava la
        // migrazione per sempre (i progetti locali sparivano e basta). I retry non
        // duplicano: la creazione viene saltata se il titolo esiste già sul gateway.
        val c = client() ?: return
        // I nomi già presentati al gateway (migrati O rifiutati) non si ritentano:
        // senza questa memoria un rifiuto fisso riaccendeva il banner a ogni
        // refresh, e un progetto migrato poi cancellato/rinominato dall'utente
        // risorgeva identico al giro successivo.
        val marks = withContext(Dispatchers.IO) { store.migratedMarks() }
        val created = ArrayList<ProjectDto>()
        var failed = 0
        for (lp in legacy) {
            // Dedup per titolo (server + già creati in questo giro): è la guardia
            // che rende ritentabile una migrazione interrotta senza doppioni.
            if (lp.name in marks ||
                _projects.value.any { it.title.equals(lp.name, ignoreCase = true) } ||
                created.any { it.title.equals(lp.name, ignoreCase = true) }) continue
            val attempt = runCatching { withContext(Dispatchers.IO) { c.createProject(lp.name, "", null) } }
            val p = attempt.getOrNull()
            if (p == null) {
                failed++
                // Solo il guasto di rete è ritentabile: una risposta del gateway
                // (4xx/5xx) è una decisione, segnarla evita il loop del banner.
                if (attempt.exceptionOrNull() !is java.io.IOException) {
                    runCatching { store.markMigrated(lp.name) }
                }
                continue
            }
            runCatching { store.markMigrated(lp.name) }
            created += p
            for (sid in legacyMap.entries.filter { it.value == lp.id }.map { it.key }) {
                runCatching { withContext(Dispatchers.IO) { c.linkProjectSession(p.id, sid) } }
                    .onSuccess { i -> created.replaceAll { if (i.id == p.id) i else it } }
            }
        }
        if (created.isNotEmpty()) setProjects(_projects.value + created)
        if (failed > 0) {
            _ui.update { it.copy(banner = "$failed progetti locali non migrati sul gateway.") }
        } else {
            store.markProjectsMigrationDone()
        }
    }

    /** Crea un progetto sul gateway (titolo + istruzioni, colore opzionale). */
    fun createProject(title: String, instructions: String = "", color: String? = null) {
        val t = title.trim()
        if (t.isEmpty()) return
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { c.createProject(t, instructions.trim(), color?.takeIf { it.isNotBlank() }) } }
                .onSuccess { p -> upsertProject(p) }
                .onFailure { e -> _ui.update { it.copy(banner = "Creazione progetto fallita: ${errorText(e)}") } }
        }
    }

    /**PATCH /api/projects/{id}: aggiorna solo i campi passati. */
    fun updateProject(
        id: String,
        title: String? = null,
        instructions: String? = null,
        color: String? = null,
    ) {
        val c = client() ?: return
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    c.updateProject(
                        id,
                        title?.trim(),
                        instructions?.trim(),
                        color?.takeIf { it.isNotBlank() },
                    )
                }
            }
                .onSuccess { p -> upsertProject(p) }
                .onFailure { e -> _ui.update { it.copy(banner = "Aggiornamento progetto fallito: ${errorText(e)}") }; refreshProjects() }
        }
    }

    fun deleteProject(id: String) {
        val c = client() ?: return
        if (_projectFilter.value == id) _projectFilter.value = null
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { c.deleteProject(id) } }
                .onSuccess { _projects.update { ps -> ps.filterNot { it.id == id } }; setProjects(_projects.value) }
                .onFailure { e -> _ui.update { it.copy(banner = "Eliminazione progetto fallita: ${errorText(e)}") }; refreshProjects() }
        }
    }

    /** Assegna (projectId = null: rimuove) una sessione a un progetto sul gateway. */
    fun assignProject(sessionId: String, projectId: String?) {
        val c = client() ?: return
        val current = _projMap.value[sessionId]
        if (current == projectId) return
        viewModelScope.launch {
            // Dopo unlink/link si rilegge la lista: la mappa sessione→progetto è
            // sempre quella del gateway, mai una scrittura locale.
            runCatching {
                withContext(Dispatchers.IO) {
                    if (current != null) c.unlinkProjectSession(current, sessionId)
                    if (projectId != null) c.linkProjectSession(projectId, sessionId)
                    c.listProjects()
                }
            }.onSuccess { rows -> setProjects(rows.filter { it.id.isNotBlank() }) }
                .onFailure { e ->
                    // Un link fallito a metà (unlink riuscito, link no) lascierebbe la
                    // mappa locale più avanti del gateway: si rilegge, come per le altre
                    // scritture fallite.
                    _ui.update { it.copy(banner = "Spostamento chat fallito: ${errorText(e)}") }
                    refreshProjects()
                }
        }
    }

    /**
     * Upload di un file di testo scelto da SAF. Il corpo viaggia come `data_url`
     * base64: è la forma che il gateway si aspetta (stessa dei media allegati), e
     * la codifica sta qui, non nella UI.
     */
    fun uploadProjectFile(projectId: String, filename: String, mime: String, bytes: ByteArray) {
        val c = client() ?: return
        val dataUrl = "data:$mime;base64," +
            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { c.uploadProjectFile(projectId, filename, mime, dataUrl) } }
                .onSuccess { p -> upsertProject(p) }
                .onFailure { e -> _ui.update { it.copy(banner = "Caricamento file fallito: ${errorText(e)}") } }
        }
    }

    fun deleteProjectFile(projectId: String, fileId: String) {
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { c.deleteProjectFile(projectId, fileId) } }
                .onSuccess { p -> upsertProject(p) }
                .onFailure { e -> _ui.update { it.copy(banner = "Eliminazione file fallita: ${errorText(e)}") } }
        }
    }

    /**
     * Invio. attachments sono data URL image/jpeg già compressi: il gateway li
     * accetta come parti multimodali native (verificato su _normalize_multimodal_content).
     *
     * research = il toggle "Ricerca profonda" del composer, catturato qui all'invio
     * (del SINGOLO turno: si rispegne subito, anche se la run poi fallisce).
     * project_id: la chat di un progetto parla SEMPRE col progetto — l'id si prende
     * dalla mappa derivata dai session_ids del gateway, mai da archivi locali.
     */
    fun send(text: String, attachments: List<ChatAttachment> = emptyList()) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachments.isEmpty()) return
        // La risposta precedente non deve essere letta sopra la run appena partita.
        stopTts()
        viewModelScope.launch {
            // sid letto DENTRO il coroutine: se l'utente ha cambiato sessione mentre
            // lo start era in coda, si scrive in quella giusta.
            var sid = _ui.value.sessionId
            // La chat aperta può appartenere a un altro profilo della lista
            // unificata: anche l'invio deve usare il client di QUELLA riga.
            val c = clientFor(sid?.let { rowProfile(it) } ?: _bot.value) ?: run {
                _ui.update { it.copy(banner = "Gateway non configurato.") }
                _restoreDraft.tryEmit(text to attachments)
                return@launch
            }
            var projectId: String? = null
            // Snapshot della chat COM'ERA all'invio: se l'utente cambia sessione
            // mentre createSession è in rete, _ui appartiene già all'altra chat e
            // non va toccata (la run prosegue con il suo seed, in background).
            val baseChat = _ui.value.chat
            if (sid == null) {
                if (creatingSession) {
                    _ui.update { it.copy(banner = "La nuova chat si sta già avviando: attendi.") }
                    _restoreDraft.tryEmit(text to attachments)
                    return@launch
                }
                creatingSession = true
                runCatching { c.createSession(trimmed.ifEmpty { "Chat da HermesChat" }.take(48)).also { row ->
                    _sessions.update { listOf(row) + it.filterNot { s -> s.id == row.id } }
                    // La selezione fatta sul picker nella chat nuova (chiave
                    // NEW_CHAT_KEY) passa alla sessione appena creata.
                    _modelSels.value[NEW_CHAT_KEY]?.let { s ->
                        _modelSels.update { m ->
                            m.toMutableMap().apply { remove(NEW_CHAT_KEY); put(row.id, s) }
                        }
                    }
                } }.onFailure { e ->
                    creatingSession = false
                    _ui.update { it.copy(banner = "Creazione sessione fallita: ${errorText(e)}") }
                    _restoreDraft.tryEmit(text to attachments)
                    return@launch
                }.onSuccess { sid = it.id }
                creatingSession = false
                if (_ui.value.sessionId == null) {
                    // Solo se siamo ancora sulla chat vuota da cui è partito l'invio:
                    // se nel frattempo si è aperta un'altra sessione, _ui è sua e
                    // scriverci sposterebbe messaggi/contesto nella chat sbagliata.
                    _ui.update { it.copy(sessionId = sid, sessionTitle = trimmed.take(48)) }
                }
                // Chat avviata da un progetto: la nuova sessione ci finisce dentro,
                // E il progetto parla al turno stesso (project_id nel body).
                pendingProject?.let { pid ->
                    sid?.let { s ->
                        projectId = pid
                        assignProject(s, pid)
                    }
                    pendingProject = null
                }
            } else {
                projectId = projectOf(sid)
            }
            val imageAttachments = attachments.filter { it.isImage }
            val fileAttachments = attachments.filterNot { it.isImage }
            val uploadedFiles = runCatching {
                fileAttachments.map { file ->
                    c.uploadMedia(
                        filename = file.filename.ifBlank { "allegato" },
                        mimeType = file.mimeType.ifBlank { mimeTypeFromDataUrl(file.url) },
                        dataUrl = file.url,
                    )
                }
            }
            if (uploadedFiles.isFailure) {
                _ui.update { it.copy(banner = "Upload allegato fallito: ${errorText(uploadedFiles.exceptionOrNull() ?: IllegalStateException("upload fallito"))}") }
                _restoreDraft.tryEmit(text to attachments)
                return@launch
            }
            val effectiveText = buildString {
                append(trimmed)
                uploadedFiles.getOrThrow().forEach { uploaded ->
                    val target = uploaded.path.ifBlank { uploaded.mediaUrl }
                    if (target.isBlank()) return@forEach
                    if (isNotEmpty()) append("\n\n")
                    append("MEDIA:").append(target)
                }
            }.toString()
            val currentRun = live[sid]
            if (currentRun?.chat?.running == true) {
                val uploadedImages = runCatching {
                    imageAttachments.map { image ->
                        c.uploadMedia(
                            filename = image.filename.ifBlank { "immagine" },
                            mimeType = image.mimeType.ifBlank { mimeTypeFromDataUrl(image.url) },
                            dataUrl = image.url,
                        )
                    }
                }
                if (uploadedImages.isFailure) {
                    _ui.update { it.copy(banner = "Upload immagine fallito: ${errorText(uploadedImages.exceptionOrNull() ?: IllegalStateException("upload fallito"))}") }
                    _restoreDraft.tryEmit(text to attachments)
                    return@launch
                }
                val queuedText = buildString {
                    append(effectiveText)
                    uploadedImages.getOrThrow().forEach { uploaded ->
                        val target = uploaded.path.ifBlank { uploaded.mediaUrl }
                        if (target.isBlank()) return@forEach
                        if (isNotEmpty()) append("\n\n")
                        append("MEDIA:").append(target)
                    }
                }.toString()
                val queuedRun = runCatching { c.queueRun(sid!!, queuedText) }
                if (queuedRun.isFailure) {
                    _ui.update { it.copy(banner = "Coda fallita: ${errorText(queuedRun.exceptionOrNull() ?: IllegalStateException("queue fallita"))}") }
                    _restoreDraft.tryEmit(text to attachments)
                    return@launch
                }
                currentRun.chat = Reducer.appendUser(currentRun.chat, queuedText, emptyList())
                clearStoredFollowups(sid)
                if (_ui.value.sessionId == sid) _ui.update { it.copy(chat = currentRun.chat, banner = null) }
                queuedRuns.getOrPut(sid!!) { java.util.ArrayDeque() }.addLast(QueuedRun(queuedRun.getOrThrow(), c))
                return@launch
            }
            val updatedChat = Reducer.appendUser(
                baseChat,
                effectiveText,
                imageAttachments.map { it.url },
            )
            clearStoredFollowups(sid)
            if (_ui.value.sessionId == sid) {
                _ui.update { it.copy(chat = updatedChat, banner = null) }
            }
            // Seed della run = chat con l'append dell'utente, CALCOLATO LOCALE:
            // se l'utente ha cambiato chat durante la rete, la UI non viene
            // toccata e la run parte comunque con il contesto giusto (in background).
            val seed = updatedChat
            val messageJson = if (imageAttachments.isEmpty()) {
                GatewayClient.jsonString(effectiveText)
            } else {
                buildString {
                    // La virgola va tra le parti, non dopo la parentesi: il check di
                    // isNotEmpty() sul builder non deve produrre "[,{...}".
                    append('[')
                    var part = false
                    if (effectiveText.isNotEmpty()) {
                        append("""{"type":"text","text":""").append(GatewayClient.jsonString(effectiveText)).append('}')
                        part = true
                    }
                    for (a in imageAttachments) {
                        if (part) append(',')
                        append("""{"type":"image_url","image_url":{"url":""").append(GatewayClient.jsonString(a.url)).append("}}")
                        part = true
                    }
                    append(']')
                }
            }
            // Al massimo una RUN per sessione: se esiste, si sostituisce solo quella
            // della STESSA sessione. Le run live su altre chat restano nei loro stream:
            // closeStream() incondizionato di prima era il "se cambio chat mi killa
            // l'altra avviata prima" (mollava la run in background a ogni nuovo invio).
            live[sid]?.let { closeRun(it) }
            // Snapshot PRIMA di startRun: da qui il toggle è spento per definizione,
            // qualunque esito abbia la run (fallita/interrotta compresa).
            val research = researchTurn.snapshotAndClear()
            startRun(c, sid!!, messageJson, seed, projectId, research, modelSelFor(sid))
        }
    }

    /**
     * Avvia lo stream di una run. Lo stato della conversazione vive nel LiveRun
     * (chat iniziale = stato attuale della sessione, con l'utente appena aggiunto);
     * la UI è solo una proiezione del LiveRun della chat aperta.
     *
     * projectId/research finiscono nel body di chat/stream SOLO se valorizzati
     * (GatewayClient.chatBody): la chat di un progetto passa sempre il suo progetto,
     * la ricerca profonda è solo del turno in cui l'utente l'ha accesa.
     */
    private fun startRun(
        c: GatewayClient,
        sid: String,
        messageJson: String,
        seed: ChatUiState,
        projectId: String? = null,
        research: Boolean = false,
        sel: ModelSel? = null,
    ) {
        val run = LiveRun(sid, c)
        run.chat = seed
        live[sid] = run
        publishActivity()
        startCollector(run)
        startApprovalPoll(run)
        run.watchdog = startWatchdog(run)
        ChatService.start(getApplication())
        startTelemetry(run)
        run.source = c.chatStream(sid, messageJson,
            onEvent = { ev -> run.bus.tryEmit(ev) },
            // A: `onClosed` arriva dal thread OkHttp (dispatcher SSE), ma settleRun
            // legge e muta `live`, `run.chat` e `_ui` — tutto stato scritto anche
            // dalla Main. Senza marshalling la HashMap si corrompe sotto race
            // (run perse/notifica ongoing che non si spegne).
            onClosed = { err ->
                viewModelScope.launch(Dispatchers.Main.immediate) { settleRun(run, err) }
            },
            projectId = projectId,
            research = research,
            sel = sel)
    }

    /** Attacca il prossimo turn accodato quando la run precedente si è conclusa. */
    private fun attachNextQueued(sid: String) {
        val queue = queuedRuns[sid] ?: return
        if (queue.isEmpty()) {
            queuedRuns.remove(sid)
            return
        }
        if (live[sid] != null) return
        val next = queue.removeFirst()
        viewModelScope.launch {
            repeat(8) {
                if (live[sid] != null) {
                    queue.addFirst(next)
                    return@launch
                }
                val detail = runCatching {
                    withContext(Dispatchers.IO) { next.client.sessionDetail(sid) }
                }.getOrNull()
                val active = detail?.active_run?.run_id
                if (active == next.runId) {
                    attachActiveRun(next.client, sid, next.runId)
                    return@launch
                }
                if (!active.isNullOrBlank()) {
                    queue.addFirst(next)
                    return@launch
                }
                delay(1_000)
            }
            if (live[sid] == null) attachActiveRun(next.client, sid, next.runId)
        }
    }

    /**
     * Attach di un run avviato su un altro device (active_run del dettaglio sessione):
     * il LiveRun è seminato con la storia già a schermo (mostrata subito), marcato
     * running=true con quel runId — lo Stop passa da POST /v1/runs/{id}/stop e funziona
     * anche da qui — e alimentato dallo stream eventi del run con replay completo
     * (lastSeq=-1). Il dedup per seq gestisce la sovrapposizione storia/replay; a
     * stream chiuso settleRun fa il solito giro: running=false e ricarica dalla
     * sessione.
     */
    private fun attachActiveRun(c: GatewayClient, sid: String, runId: String) {
        if (live[sid] != null) return // run già seguito da quest'app (locale o attaccato)
        val seed = _ui.value.chat.copy(
            running = true, runEnded = false, runId = runId,
            lastActivityTs = System.currentTimeMillis(),
            firstToken = false, runEventSeen = false,
        )
        val run = LiveRun(sid, c)
        run.chat = seed
        live[sid] = run
        publishActivity()
        startCollector(run)
        startApprovalPoll(run)
        run.watchdog = startWatchdog(run)
        ChatService.start(getApplication())
        startTelemetry(run)
        if (_ui.value.sessionId == sid) _ui.update { it.copy(chat = seed, loading = false) }
        // Backfill deleghe: il pannello si popola con ciò che il gateway ha già
        // affermato su questo run (tabella run_subagents), non solo con i frame
        // ancora nel backlog del replay. Gli eventi sintetici passano dallo stesso
        // bus: il riduttore ha le guardie, nessun doppione né degradazione.
        viewModelScope.launch(Dispatchers.IO) {
            val backfilled = runCatching { c.runSubagentEvents(runId) }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) {
                // `live` si tocca solo sulla Main: se il run è già terminato/riaperto,
                // i semi tardivi non servono.
                if (live[sid] === run) backfilled.forEach { run.bus.tryEmit(it) }
            }
        }
        run.source = c.attachRun(runId, -1,
            onEvent = { ev -> run.bus.tryEmit(ev) },
            onClosed = { err ->
                // Come in startRun: la callback arriva dal thread OkHttp, settleRun
                // tocca `live`/`_ui` che vivono sulla Main.
                val mapped = if ((err as? GatewayException)?.code == 404) null else err
                viewModelScope.launch(Dispatchers.Main.immediate) { settleRun(run, mapped) }
                // Un run finito tra il dettaglio sessione e l'attach risponde 404: non
                // c'è più un run da aspettare. Non è un errore da mostrare: si
                // riconcilia la storia senza banner (settleRun con err=null).
            })
    }

    /** "Rigenera": nuovo turno con istruzione esplicita (il gateway non fa branching). */
    fun regenerate() {
        if (_ui.value.chat.running) return
        send("Rigenera completamente la tua ultima risposta, senza ripetere la mia richiesta.")
    }

    /** "Modifica": riporta il testo di un messaggio utente nel composer. */
    fun editMessage(text: String) {
        _prefill.value = text
    }

    fun consumePrefill() { _prefill.value = null }

    /** Riconcilia la UI con la storia del server dopo uno stream chiuso/interrotto.
     *  Retry con backoff ~40s: un riavvio hub (drain+boot) dura ~30s e il banner
     *  al primo errore connessione era solo rumore — l'hub torna da solo, la
     *  riconciliazione deve aspettare lui, non il contrario. */
    fun resyncMessages() {
        val id = _ui.value.sessionId ?: return
        if (_ui.value.chat.running) return
        val c = client() ?: return
        viewModelScope.launch {
            var last: Throwable? = null
            for (delayMs in longArrayOf(0, 3_000, 7_000, 12_000, 20_000)) {
                if (delayMs > 0) delay(delayMs)
                if (_ui.value.sessionId != id || _ui.value.chat.running) return@launch
                val attempt = runCatching { withContext(Dispatchers.IO) { c.listMessages(id) } }
                if (attempt.isSuccess) {
                    val rows = attempt.getOrThrow()
                    withContext(Dispatchers.IO) { hermesApp.cacheStore.saveMessages(id, rows) }
                    // D: `seeded(rows)` ricostruisce gli item DA ZERO e porta via le
                    // decorazioni che esistono solo sul filo (docs di ricerca, fonti,
                    // follow-up, contatori). Si rimergiano sugli item nuovi prima di
                    // sostituire la chat.
                    _ui.update {
                        if (it.sessionId == id && !it.chat.running) {
                            it.copy(
                                chat = Reducer.mergeDecorations(Reducer.seeded(rows), it.chat).copy(
                                    // `seeded` ricostruisce lo stato da zero: le deleghe
                                    // ancora in corso (queued/running) si riportano — è la
                                    // visibilità del task in background che l'utente ha sul
                                    // desktop, e il banner deve restare finché un figlio è
                                    // vivo. Tutte concluse = niente sezione.
                                    subagents = Reducer.subagentsOrEmpty(it.chat.subagents),
                                    runId = it.chat.runId,
                                ),
                                banner = null,
                            )
                        } else it
                    }
                    return@launch
                }
                last = attempt.exceptionOrNull()
            }
            // Silenziare del tutto lasciava la UI divergente dal server senza spiegazioni.
            _ui.update { if (it.sessionId == id) it.copy(banner = "Riconciliazione storia fallita: ${errorText(last ?: RuntimeException("sync non riuscita"))}") else it }
        }
    }

    /**
     * Watchdog SSE: con readTimeout=0 un TCP mezzo morto (wi-fi che crolla, sleep
     * profondo) può non produrre mai onFailure → la UI resta "in esecuzione" per
     * sempre. Se non arriva NESSUN evento per 15 MINUTI, chiude lo stream, assesta
     * lo stato e riconcilia dalla storia.
     *
     * 15min e non 90s: l'hub tiene viva la connessione con commenti SSE
     * (": keepalive"), che okhttp EventSource non riporta a onEvent — durante un
     * tool lungo o una compattazione il canale è sano ma per l'app è silenzio, e
     * 90s tagliava turni perfettamente vivi (raptus del 2026-12-05). Un hub
     * davvero morto chiude il TCP e arriva subito via onFailure; il watchdog resta
     * solo la rete di sicurezza per TCP a metà.
     */
    /** Watchdog di inattività per QUELLA run: se non arrivano eventi da 15 minuti,
     *  si chiude solo il suo stream (le altre run live non vengono toccate). */
    private fun startWatchdog(run: LiveRun): Job = viewModelScope.launch {
        while (true) {
            delay(5_000)
            if (live[run.sid] !== run) break
            val st = run.chat
            if (!st.running) break
            if (System.currentTimeMillis() - st.lastActivityTs > 900_000) {
                closeRun(run)
                run.chat = st.copy(
                    items = st.items.map { if (it.state == "streaming") it.copy(state = "failed") else it },
                    running = false,
                )
                if (_ui.value.sessionId == run.sid) {
                    _ui.update { s -> s.copy(
                        banner = "Nessun aggiornamento dal server: stream chiuso. Riapro la storia dal server.",
                        chat = run.chat) }
                    resyncMessages()
                }
                refreshSessions()
                break
            }
        }
    }

    /** Lettura ad alta voce via /v1/audio/speech del gateway (Kokoro, it). */
    private var ttsJob: kotlinx.coroutines.Job? = null

    fun speak(msgId: String, text: String) {
        if (_ttsPlaying.value == msgId) { stopTts(); return }
        stopTts()
        val c = client() ?: return
        val ctx = getApplication<Application>()
        _ttsPlaying.value = msgId
        ttsJob = viewModelScope.launch {
            var f: File? = null
            var mp: MediaPlayer? = null
            runCatching {
                val wav = c.speechBytes(text)
                // Se l'utente ha premuto stop durante il download, si muore qui:
                // senza questa guardia parte audio con la UI che dice "fermo".
                ensureActive()
                // File unico per riproduzione: niente race sul file fisso tra stop e nuova play.
                f = File(ctx.cacheDir, "tts-${System.nanoTime()}.wav").also { it.writeBytes(wav) }
                ttsFile = f
                // Focus + attributi: senza, la lettura parla sopra la musica di
                // un'altra app e non si ferma per una chiamata in arrivo.
                runCatching {
                    val am = getApplication<Application>().getSystemService(android.media.AudioManager::class.java)
                    val attrs = android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    val req = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs).build()
                    if (am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) ttsFocusReq = req
                }
                mp = MediaPlayer().apply {
                    setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    setDataSource(f!!.absolutePath)
                    // Il callback rilascia il PROPRIO MediaPlayer: releaseTts sul campo globale
                    // avrebbe rilasciato il player di una riproduzione successiva.
                    setOnCompletionListener { releaseTts(it, f!!) }
                    setOnErrorListener { p, _, _ -> releaseTts(p, f!!); true }
                    prepare()
                    start()
                }
                player = mp
            }.onFailure { e ->
                // prepare()/start() può fallire dopo la creazione: player e file non vanno persi.
                runCatching { mp?.release() }
                f?.delete()
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (_ttsPlaying.value == msgId) _ttsPlaying.value = null
                _ui.update { it.copy(banner = "Lettura non disponibile: ${errorText(e)}") }
            }
        }
    }

    private fun releaseTts(mp: MediaPlayer, f: File) {
        abandonTtsFocus()
        runCatching { mp.release() }
        if (player === mp) player = null
        if (ttsFile === f) {
            ttsFile = null
            _ttsPlaying.value = null
        }
        f.delete()
    }

    fun stopTts() {
        abandonTtsFocus()
        ttsJob?.cancel()
        ttsJob = null
        runCatching { player?.takeIf { it.isPlaying }?.stop() }
        runCatching { player?.release() }
        player = null
        ttsFile?.delete()
        ttsFile = null
        _ttsPlaying.value = null
    }

    private fun abandonTtsFocus() {
        val req = ttsFocusReq ?: return
        ttsFocusReq = null
        runCatching {
            getApplication<Application>().getSystemService(android.media.AudioManager::class.java)
                .abandonAudioFocusRequest(req)
        }
    }

    /** Trascrizione audio dettato (STT on-gateway) → flusso dictation per il composer. */
    fun transcribe(wav: ByteArray) {
        val c = client() ?: return
        if (wav.size < 4_000) {
            _ui.update { it.copy(banner = "Dettatura troppo breve: tieni premuto il microfono e parla.") }
            return
        }
        viewModelScope.launch {
            runCatching { c.transcribe(wav) }
                .onSuccess { text -> if (text.isNotBlank()) _dictation.tryEmit(text.trim()) }
                .onFailure { e -> _ui.update { it.copy(banner = "Dettatura fallita: ${errorText(e)}") } }
        }
    }

    fun stop() {
        // runId copre anche i run attaccati da un altro device: openSession lo scrive
        // nello stato insieme ad active_run (POST /v1/runs/{id}/stop li ferma comunque).
        val runId = _ui.value.chat.runId
        if (runId == null) {
            // run.started non è ancora arrivato (hub freddo / rete lenta): senza
            // fallback lo Stop è un no-op silenzioso mentre la UI dice "in esecuzione".
            // Non c'è un id da POSTare: assestiamo localmente la nostra run viva.
            val sid = _ui.value.sessionId ?: return
            // closeRun da sola non basta: senza cancel() l'SSE resta aperto e il
            // server continua a emettere frame su una run che per l'utente è ferma.
            live[sid]?.let { it.source?.cancel(); settleRun(it, null, userStopped = true) }
            requestRemoteStop(sid)
            return
        }
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { c.stopRun(runId) }.onFailure { e -> _ui.update { it.copy(banner = "Stop fallito: ${errorText(e)}") } }
        }
    }

    override fun onCleared() {
        closeAllRuns()
        genWatchJob?.cancel()
        stopTts()
    }
}

fun errorText(t: Throwable): String = when (t) {
    is GatewayException -> when (t.code) {
        401, 403 -> "Token non valido (HTTP ${t.code}): ricontrolla la chiave nelle impostazioni."
        -1 -> "Connessione al gateway fallita: verifica Tailscale e URL (${t.message})."
        else -> "Errore gateway HTTP ${t.code}: ${t.message}"
    }
    else -> t.message ?: "errore sconosciuto"
}

/**
 * Toggle di un SINGOLO turno (oggi: "Ricerca profonda"). spento di default;
 * `snapshotAndClear()` lo legge e lo spegne nello stesso punto in cui la run
 * parte: il toggle non può restare acceso dopo un invio, e nessuna UI può
 * "dimenticarsi" di passarlo (la regola del turno vive qui, nei test).
 */
internal class TurnToggle(initial: Boolean = false) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<Boolean> = _state.asStateFlow()

    fun toggle() { _state.value = !_state.value }

    fun snapshotAndClear(): Boolean {
        val v = _state.value
        if (v) _state.value = false
        return v
    }
}

// Status terminativi di un run: ora in Reducer.liveActiveRun (usati anche dal
// poll di continuazione, che deve restare una regola pura e testata).
