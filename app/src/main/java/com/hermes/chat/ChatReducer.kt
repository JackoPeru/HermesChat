package com.hermes.chat

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/**
 * Riduttore puro dello stato di chat (JVM, testabile): alimenta la UI a partire
 * dagli eventi SSE verificati su fixture reale:
 * run.started → message.started → run.phase → (assistant.reasoning | assistant.delta)* →
 * assistant.completed → run.completed → done. Gli eventi tool.* diventano righe
 * compatte separate. Gli stessi frame arrivano anche dal stream attaccato di un run
 * aperto su un altro device (/v1/runs/{id}/events, replay con seq): il reducer li
 * deduplica per seq per-run e tiene la fase dichiarata (run.phase) per la status line.
 */
// Tipo stabile per Compose: tutti i campi sono val su tipi immutabili; senza
// annotazione ogni recomposition di una LazyColumn riscrive i parametri dei figli.
@Immutable
data class UiMsg(
    val id: String,
    val role: String, // user | assistant | commentary | tool | notice
    val text: String,
    /** Titolo della notice "notice" (job dei cron nella chat del bot). Altrimenti vuoto. */
    val title: String = "",
    val state: String = "done", // streaming | done | failed
    val ts: Double = 0.0,
    val attachments: List<String> = emptyList(), // data URL / http URL di immagini
    val gen: MsgGen? = null, // contatori reali del motore per questa risposta
    val reasoning: String = "", // catena dei delta assistant.reasoning (pensiero live)
    // Decorazioni post-run (arrivano dopo il settle: stessa via di gen): fonti web
    // del turno e chip di follow-up suggeriti dal gateway.
    val sources: List<SourceRef> = emptyList(),
    val followups: List<String> = emptyList(),
    // Documenti dichiarati dal turno (report di "Ricerca profonda"): card AGGIUNTA al
    // testo del messaggio, mai in sostituzione.
    val docs: List<DocRef> = emptyList(),
    /** tool_call_id del gateway: distingue tool paralleli con lo stesso nome. */
    val toolCallId: String? = null,
)

data class ChatUiState(
    val items: List<UiMsg> = emptyList(),
    val running: Boolean = false,
    // True DOPO il frame terminale del run (completed/failed). Serve a distinguare
    // una coda orfana (delta dopo la fine: da ignorare) da un backlog tagliato a
    // metà run (delta senza run.started: la run è viva, l'item va creato).
    val runEnded: Boolean = false,
    val runId: String? = null,
    val approval: ApprovalRequest? = null,
    val error: String? = null,
    /** ms epoch dell'ultimo segnale utile (invio o evento SSE): alimenta lo status. */
    val lastActivityTs: Long = 0L,
    /** true appena arriva il primo delta di corpo: distingue "genera" dal resto. */
    val firstToken: Boolean = false,
    /** true al primo evento del run ricevuto: distingue la CONNESSIONE reale (prima di
     * qualsiasi frame) da un run già partito che non ha ancora una fase nota. */
    val runEventSeen: Boolean = false,
    /** Fase dichiarata dal run (evento run.phase): "prefill" | null. La macchina a stati
     * della status line non guessa: etichetta solo ciò che un evento ha affermato. */
    val phase: String? = null,
    /** ms epoch dell'evento run.phase: cronometro della fase (secondi mostrati). */
    val phaseTs: Long = 0L,
    /** Token prompt approssimativi dichiarati da run.phase prefill. */
    val promptTokensApprox: Int? = null,
    /** Tool avviato e non ancora chiuso (tool.started → tool.completed/failed): il nome
     * mostrato dalla status line. */
    val activeTool: String? = null,
    /** true finché arrivano delta assistant.reasoning senza corpo visibile: la fase
     * "ragionamento" della status line (firstToken è riservato al primo token di corpo). */
    val reasoningSeen: Boolean = false,
    /** Dedup per run: seq massimo già applicato per run_id. Il replay attaccato
     * (/v1/runs/{id}/events) può riconsegnare frame già visti; i buchi di seq sono
     * normali (backlog limitato), si controlla solo la monotonicità per-run. */
    val seqMarks: Map<String, Long> = emptyMap(),
    /** Figli di delegate_task del run corrente (eventi subagent.*): il pannello
     * "Subagent / Coda" identico al desktop. Si azzera a fine turno. */
    val subagents: List<SubagentRow> = emptyList(),
    // Chiavi figlie estromesse dal cap: un replay (il poll di continuazione
    // ri-applica gli eventi ogni 4 s) non deve reinserirle scambiando un'altra
    // riga ogni giro.
    val subagentEvicted: Set<String> = emptySet(),
)

/**
 * Chip follow-up dell'ultimo turno persistiti su disco (CacheStore): sopravvivono
 * a riavvio dell'app e cambio chat. `text` = prefisso della risposta dell'agente
 * a cui appartengono; alla riapertura si riattaccano solo se l'ultimo messaggio
 * della chat è ancora quella risposta.
 */
@Serializable
data class FollowupAnchor(val text: String = "", val followups: List<String> = emptyList())

/**
 * Una riga del pannello deleghe. `key` è la chiave stabile del figlio:
 * subagent_id dichiarato dal gateway, in fallback task-<task_index> (il filo
 * porta sempre entrambi su gateway ≥ subagent-spawn-forward).
 * Status: queued (spawn_requested, in attesa sulla pool) | running | done |
 * failed | interrupted. taskIndex è 0-based sul filo; il badge mostra +1 solo
 * quando la delegazione ha più task.
 */
data class SubagentRow(
    val key: String,
    val taskIndex: Int,
    val taskCount: Int,
    val goal: String,
    val status: String,
    /** ms epoch del subagent.start: cronometro live della riga (0 se non avviato). */
    val startedTs: Long = 0L,
    /** Durata dichiarata da subagent.complete (duration_seconds); null = mai dichiarata. */
    val durationS: Double? = null,
    val summary: String = "",
)

object Reducer {

    /** Storia dal server → items UI. I tool-message restano fuori dalla MVP. */
    fun seeded(msgs: List<MsgRow>): ChatUiState = ChatUiState(items = historyItems(msgs))

    // ------------------------------------------------ deleghe in background --
    /**
     * Stati NON terminali di un figlio di delegate_task: sono gli unici che
     * tengono in vita chip "N Subagent", banner "Riprenderò quando il task in
     * background sarà finito" e il poll di continuazione. Gli stati sono solo
     * quelli dichiarati dal gateway (subagent.* / tabella run_subagents): qui non
     * si aggiunge nulla.
     */
    private val PENDING_SUBAGENT_STATUSES = setOf("queued", "running")

    fun isPendingSubagent(row: SubagentRow): Boolean = row.status in PENDING_SUBAGENT_STATUSES

    fun hasPendingSubagents(rows: List<SubagentRow>): Boolean = rows.any { isPendingSubagent(it) }

    /**
     * Cosa resta delle righe deleghe quando il run PADRE finisce o la storia viene
     * rilettura da zero: se c'è ancora un figlio in coda/in esecuzione le righe
     * restano (è la visibilità del task in background che l'utente ha sul desktop),
     * se sono tutte concluse la lista si svuota e in UI non c'è più banner/chip.
     */
    fun subagentsOrEmpty(rows: List<SubagentRow>): List<SubagentRow> =
        if (hasPendingSubagents(rows)) rows else emptyList()

    /**
     * Status terminativi di un run (stesso set di `_session_active_run` del
     * gateway): con qualunque altro status (queued/running/waiting_for_approval/
     * stopping…) il run è vivo e un secondo client può attaccarvisi.
     */
    private val ACTIVE_RUN_TERMINAL_STATUSES =
        setOf("completed", "failed", "cancelled", "interrupted", "stopped", "unknown", "")

    /** Il run vivo dichiarato dal dettaglio sessione: null se non c'è/è terminale. */
    fun liveActiveRun(ar: ActiveRunInfo?): ActiveRunInfo? =
        ar?.takeIf { it.run_id.isNotBlank() && it.status !in ACTIVE_RUN_TERMINAL_STATUSES }

    /**
     * Regola del poll di continuazione (pura, testata): con figli non terminali e
     * NESSUNO stream aperto su quella sessione, un active_run va attaccato — è così
     * che la ripresa dell'agente dopo la fine dei sub arriva in chat in streaming.
     * Con lo stream già aperto non si fa nulla (mai due stream sulla stessa run).
     */
    fun shouldAttachContinuation(
        rows: List<SubagentRow>,
        activeRun: ActiveRunInfo?,
        streamOpen: Boolean,
    ): Boolean =
        hasPendingSubagents(rows) && !streamOpen && liveActiveRun(activeRun) != null

    /**
     * Mappa per-riga preservando il role reale del server (testo + immagini).
     * Fanno eccezione le righe role=user scritte da un job di fondo nella chat
     * continua del bot: il gateway le marca `[Cronjob "..."]` + testo — non è un
     * turno dell'utente, diventano una notice compatta (titolo = rigo header).
     */
    fun historyItems(msgs: List<MsgRow>): List<UiMsg> =
        msgs.filter { it.role == "user" || it.role == "assistant" }
            .mapIndexed { i, row ->
                val text = textOf(row.content)
                val notice = if (row.role == "user") cronjobNoticeOf(text) else null
                UiMsg(
                    // Suffisso d'indice: se il gateway omette/duplica l'id, la chiave UI resta unica.
                    // Il prefisso è la chiave letta da mergeDecorations (id del server): non cambiarlo
                    // senza aggiornare lì.
                    id = "$HIST_PREFIX${row.id}-$i",
                    role = if (notice != null) "notice" else row.role,
                    text = notice?.second ?: text,
                    title = notice?.first.orEmpty(),
                    ts = row.timestamp, attachments = imagesOf(row.content),
                    reasoning = (row.reasoning_content ?: row.reasoning).orEmpty(),
                )
            }
            .filter { it.text.isNotBlank() || it.attachments.isNotEmpty() || it.title.isNotBlank() }

    /**
     * Riconosce una riga bot-initiated della chat continua del bot: il prefisso
     * è `[Cronjob "<job>" ...]` (verificato sul gateway: i recap di muse-* e dei
     * cron arrivano come role=user con questo header). Ritorna (titolo, corpo):
     * titolo = header senza parentesi, corpo = tutto ciò che segue. Testo normale
     * o header senza chiusura: null (resta una riga user).
     */
    fun cronjobNoticeOf(text: String): Pair<String, String>? {
        val t = text.trim()
        if (!t.startsWith("[Cronjob")) return null
        val close = t.indexOf(']')
        if (close < 0) return null
        val title = t.substring(1, close).trim()
        if (title.isEmpty()) return null
        return Pair(title, t.substring(close + 1).trim())
    }

    // ------------------------------------------------------------ decorazioni --
    /**
     * Merge delle decorazioni che esistono SOLO sul filo SSE (docs di
     * research.deliverable, sources di run.completed, followups, contatori `gen`)
     * su una storia rilettura dal server. Il resync dopo un run ricostruisce gli
     * item da zero (`seeded`) e li perde: qui si riportano sugli item nuovi.
     *
     * L'identificatore NON è allineabile in modo banale: gli item da SSE hanno
     * l'id dichiarato dal stream (`msg_<uuid>`, sintetico), quelli da historyItems
     * hanno `hist-<rowId>-<i>`. Quindi:
     *  1. match per id-messaggio del server quando entrambi lo portano (resync
     *     successivi: le decorazioni sopravvivono di già agli stati seme);
     *  2. match per testo uguale (il turno appena streamato è lo stesso riga);
     *  3. match per prefisso comune (stream parziale vs testo persistito).
     * Una decorazione esiste una volta sola: non viene duplicata su due righe.
     * Puro: nessuna IO, testabile su JVM.
     */
    fun mergeDecorations(next: List<UiMsg>, previous: List<UiMsg>): List<UiMsg> {
        if (next.isEmpty() || previous.isEmpty()) return next
        val byServerId = HashMap<String, UiMsg>()
        for (p in previous) {
            if (!hasDecorations(p)) continue
            serverIdOf(p.id)?.let { byServerId[it] = p }
        }
        val loose = previous.filter { it.role == "assistant" && hasDecorations(it) && it.text.isNotBlank() }.asReversed()
        val used = HashSet<String>()
        return next.map { n ->
            val src = serverIdOf(n.id)?.let { byServerId[it] }
                ?: loose.firstOrNull { it.id !in used && it.text == n.text }
                ?: loose.firstOrNull {
                    it.id !in used && n.text.isNotBlank() &&
                        (it.text.startsWith(n.text) || n.text.startsWith(it.text))
                }
            if (src == null) n else {
                used += src.id
                n.copy(
                    gen = n.gen ?: src.gen,
                    sources = if (n.sources.isEmpty()) src.sources else n.sources,
                    followups = if (n.followups.isEmpty()) src.followups else src.followups,
                    docs = if (n.docs.isEmpty()) src.docs else src.docs,
                    // Il reasoning arriva anche persistito: si prende solo se il
                    // server non lo ha (server più vecchio del client).
                    reasoning = if (n.reasoning.isBlank()) src.reasoning else n.reasoning,
                )
            }
        }
    }

    fun mergeDecorations(next: ChatUiState, previous: ChatUiState): ChatUiState =
        next.copy(items = mergeDecorations(next.items, previous.items))

    /** Prefisso degli id UI costruiti da historyItems (vedi `historyItems`). */
    private const val HIST_PREFIX = "hist-"

    /** Id stabile del messaggio lato server contenuto in un id UI, se c'è. */
    private fun serverIdOf(itemId: String): String? = itemId
        .takeIf { it.startsWith(HIST_PREFIX) }
        ?.substring(HIST_PREFIX.length)
        ?.substringBefore('-')
        ?.takeIf { it.isNotBlank() }

    private fun hasDecorations(m: UiMsg) =
        m.gen != null || m.sources.isNotEmpty() || m.followups.isNotEmpty() || m.docs.isNotEmpty()

    // ------------------------------------------------ followup persistiti --
    /** Lunghezza del prefisso di risposta salvato come ancora dei chip. */
    const val FOLLOWUP_ANCHOR_CHARS = 1000

    fun followupAnchorText(text: String): String = text.trim().take(FOLLOWUP_ANCHOR_CHARS)

    /**
     * Riattacca i chip salvati su disco alla chat riaperta (riavvio app, cambio
     * chat): SOLO se l'ultimo messaggio della chat è dell'agente ed è la stessa
     * risposta per cui erano stati generati (prefisso uguale). Con un messaggio
     * utente o una notice dopo la risposta, o con un'altra risposta, i chip
     * restano fuori.
     */
    fun applyStoredFollowups(state: ChatUiState, anchor: FollowupAnchor?): ChatUiState {
        val list = anchor?.followups.orEmpty()
        if (list.isEmpty() || anchor == null) return state
        val idx = state.items.indexOfLast {
            it.role == "user" || it.role == "assistant" || it.role == "notice"
        }
        if (idx < 0) return state
        val last = state.items[idx]
        if (last.role != "assistant" || last.followups.isNotEmpty()) return state
        val a = anchor.text.trim()
        val b = last.text.trim()
        if (a.isEmpty() || b.isEmpty() || !b.startsWith(a)) return state
        val updated = state.items.toMutableList()
        updated[idx] = last.copy(followups = list)
        return state.copy(items = updated)
    }

    fun appendUser(state: ChatUiState, text: String, attachments: List<String> = emptyList()): ChatUiState =
        state.copy(
            // Un nuovo prompt dell'utente invalida i chip del turno precedente: via
            // subito dagli item (la copia persistita la pulisce il ViewModel al send).
            items = state.items.map { if (it.followups.isEmpty()) it else it.copy(followups = emptyList()) } + UiMsg(
                id = "local-user-${state.items.size}", role = "user", text = text, attachments = attachments,
            ),
            error = null, running = true, runEnded = false, approval = null,
            lastActivityTs = System.currentTimeMillis(), firstToken = false,
        )

    fun apply(state: ChatUiState, ev: StreamEvent): ChatUiState {
        // Dedup del replay attaccato: un frame con seq già applicato sullo STESSO run è
        // vecchio e non va riapplicato (doppi delta, message.started ripetute…). Non è
        // un segnale nuovo per il riduttore ma è traffico vivo: aggiorna solo il
        // cronometro del watchdog. Seq assenti (server vecchio) o buchi: normali.
        val seq = ev.seq
        var st = state
        if (seq != null) {
            val key = ev.runId ?: state.runId
            if (key != null) {
                val seen = st.seqMarks[key]
                if (seen != null && seq <= seen) return st.copy(lastActivityTs = System.currentTimeMillis())
                st = st.copy(seqMarks = st.seqMarks + (key to seq))
            }
        }
        val base = st.copy(lastActivityTs = System.currentTimeMillis(), runEventSeen = true)
        return applyInner(base, ev)
    }

    private fun applyInner(state: ChatUiState, ev: StreamEvent): ChatUiState = when (ev.type) {
        "run.started" -> state.copy(
            running = true, runEnded = false, runId = ev.runId ?: state.runId, error = null, approval = null,
            // Turno nuovo: nessuna fase nota, nessun tool attivo, nessun pensiero.
            // Le deleghe si azzerano solo per un run DIVERSO da quello già seguito:
            // il replay attaccato riporta il run.started del run corrente e non deve
            // cancellare le righe appena seminate dal backfill (poi il replay
            // riapplica ciò che è ancora nel backlog, con le guardie di stato).
            phase = null, phaseTs = 0L, promptTokensApprox = null, activeTool = null, reasoningSeen = false,
            subagents = if (ev.runId != null && ev.runId == state.runId) state.subagents else emptyList(),
            subagentEvicted = if (ev.runId != null && ev.runId == state.runId) state.subagentEvicted else emptySet(),
        )

        // La fase vera sul filo: durante il prefill l'SSE è muto per progetto, il client
        // non deve guessare "connessione". Fasi sconosciute: l'evento resta un segnale
        // (lastActivityTs/runEventSeen già aggiornati in apply) senza etichetta.
        "run.phase" -> if (ev.phase == "prefill") state.copy(
            phase = "prefill",
            phaseTs = System.currentTimeMillis(),
            promptTokensApprox = ev.promptTokensApprox,
        ) else state

        "message.started" -> {
            val id = ev.messageId ?: return state
            if (state.items.any { it.id == id }) state
            else state.copy(items = state.items + UiMsg(id = id, role = "assistant", text = "", state = "streaming"))
        }

        "assistant.delta" -> {
            val delta = ev.delta ?: return state
            val targetId = ev.messageId
            // Target PER ID prima che per stato: un delta su un messaggio già
            // assestato (replay del backlog, coda dopo assistant.completed) deve
            // finire su QUELLA riga. Cercare solo tra gli "streaming" creava un
            // secondo item con lo stesso id = chiave duplicata = crash schermata.
            // Con un id dichiarato l'unica riga ammissibile è QUELLA: un id nuovo
     // while un'altra è ancora streaming (backlog tagliato tra due messaggi) means
     // new message, not merge. Lo streaming "qualsiasi" è ammesso solo senza id
     // (canale /chat/stream sintetico).
            var idx = if (targetId != null) state.items.indexOfLast { it.role == "assistant" && it.id == targetId } else -1
            if (idx < 0 && targetId == null) idx = state.items.indexOfLast { it.role == "assistant" && it.state == "streaming" }
            val next = if (idx < 0) {
                if (state.runEnded) state // coda orfana DOPO il frame terminale: niente shimmer eterno
                else state.copy(items = state.items + UiMsg(id = targetId ?: "assistant-live-${state.items.size}", role = "assistant", text = delta, state = "streaming"))
            } else {
                val updated = state.items.toMutableList()
                updated[idx] = updated[idx].let { it.copy(text = it.text + delta) }
                state.copy(items = updated)
            }
            // Il primo token di corpo apre la generazione: la fase dichiarata (prefill)
            // è superata e il pensiero non è più l'ultima cosa vista.
            if (delta.isNotEmpty()) next.copy(firstToken = true, phase = null, reasoningSeen = false) else next
        }

        "assistant.reasoning" -> {
            // Delta del pensiero in streaming: si accodano al reasoning del messaggio
            // assistant streaming (stesso target di assistant.delta). Non si crea una
            // riga nuova: reasoning senza risposta non ha appoggio in UI.
            val delta = ev.delta ?: return state
            if (delta.isEmpty()) return state
            val targetId = ev.messageId
            // Stessa ricerca per id del delta: nel replay di una run avviata altrove
            // il backlog parte DOPO message.started e senza id non si trova appoggio
            // → il ragionamento dell'intero turno spariva.
            var idx = if (targetId != null) state.items.indexOfLast { it.role == "assistant" && it.id == targetId } else -1
            if (idx < 0 && targetId == null) idx = state.items.indexOfLast { it.role == "assistant" && it.state == "streaming" }
            if (idx < 0) {
                // Con id noto e run viva l'appoggio nasce qui (come per il corpo);
                // reasoning senza id né appoggio resta scartato: non ha dove stare.
                if (targetId == null || state.runEnded) return state
                val updated = state.items.toMutableList()
                updated.add(UiMsg(id = targetId, role = "assistant", text = "", reasoning = delta, state = "streaming"))
                return state.copy(items = updated, reasoningSeen = true, phase = null)
            }
            val updated = state.items.toMutableList()
            updated[idx] = updated[idx].let { it.copy(reasoning = it.reasoning + delta) }
            // Un delta di pensiero è un token reale: la fase prefill è superata e la
            // status line esce da "avvio/attesa" con reasoningSeen (firstToken resta
            // riservato al primo token di corpo visibile).
            state.copy(items = updated, reasoningSeen = true, phase = null)
        }

        "assistant.commentary" -> {
            val text = ev.text ?: return state
            if (text.isBlank()) state
            else state.copy(items = state.items + UiMsg(id = "commentary-${state.items.size}", role = "commentary", text = text))
        }

        "reasoning.available" -> {
            // Forma legacy (run-events): preview del pensiero a fine fase, cap 500
            // char. Con i delta assistant.reasoning sarebbe una duplicazione: la
            // usiamo solo se nessun delta è arrivato (server vecchio).
            val preview = ev.text ?: ev.delta
            val idx = state.items.indexOfLast { it.role == "assistant" && it.state == "streaming" }
            if (idx < 0 || preview.isNullOrEmpty() || state.items[idx].reasoning.isNotBlank()) state
            else {
                val updated = state.items.toMutableList()
                updated[idx] = updated[idx].copy(reasoning = preview)
                state.copy(items = updated)
            }
        }

        "tool.started" -> state.copy(
            // Il tool attivo è la fase corrente: la status line lo nomina (era il buco
            // in cui un tool lungo sembrava un guasto di connessione).
            activeTool = ev.toolName ?: "tool", phase = null, reasoningSeen = false,
            items = state.items + UiMsg(
                id = "tool-${state.items.size}", role = "tool",
                state = "streaming",
                text = ((ev.toolName ?: "tool") + (ev.preview?.let { " · ${it.take(120)}" } ?: "")).trim(),
                // L'immagine che il tool ha sotto gli occhi (evento gateway "images"):
                // riusa il canale attachments dei bubble, la card tool la disegna.
                attachments = ev.images,
                toolCallId = ev.toolCallId,
            ),
        )

        // Chiusura del tool: la fase "tool in esecuzione" finisce (prima l'evento era
        // ignorato: la status line sarebbe rimasta appesa al nome del tool).
        "tool.completed" -> state.copy(
            activeTool = null,
            items = closeOpenToolRow(state.items, "done", ev.toolName, ev.images, ev.toolCallId),
        )

        "tool.progress" -> {
            // Un ``reasoning.available`` di fine fase arriva come tool.progress "_thinking".
            // Con i delta assistant.reasoning è una duplicazione: lo usiamo come fallback
            // solo se nessun delta è arrivato (server vecchio), riempiendo il reasoning
            // del messaggio streaming invece di creare una riga tool finta.
            if (ev.toolName == "_thinking") {
                val idx = state.items.indexOfLast { it.role == "assistant" && it.state == "streaming" }
                val preview = ev.preview ?: ev.delta
                if (idx < 0 || preview.isNullOrEmpty() || state.items[idx].reasoning.isNotBlank()) state
                else {
                    val updated = state.items.toMutableList()
                    updated[idx] = updated[idx].copy(reasoning = preview)
                    state.copy(items = updated)
                }
            } else {
                val idx = state.items.indexOfLast { it.role == "tool" && it.state == "streaming" }
                if (idx < 0 || ev.preview == null) state
                else {
                    val updated = state.items.toMutableList()
                    updated[idx] = updated[idx].copy(text = updated[idx].text + " · " + ev.preview.take(120))
                    state.copy(items = updated)
                }
            }
        }

        "tool.failed" -> state.copy(
            activeTool = null,
            items = closeOpenToolRow(state.items, "failed", ev.toolName, ev.images, ev.toolCallId),
        )

        // ------------------------------------------------------- subagent.* --
        // Ciclo di vita dei figli di delegate_task (gateway ≥ subagent-spawn-forward
        // invia tutti e tre i frame; gateway più vecchi inviano solo start/complete:
        // in quel caso la riga nasce direttamente come running, mai inventata queued).
        "subagent.spawn_requested" -> upsertSubagent(state, ev) { row ->
            // Un ri-arrival (replay) non deve degradare una riga già partita.
            if (row.status == "queued") row else row.copy(goal = ev.sub?.goal?.takeIf { it.isNotBlank() } ?: row.goal)
        }

        "subagent.start" -> upsertSubagent(state, ev) { row ->
            if (row.status == "running" || row.status == "queued") {
                // startedTs: prima il tempo dichiarato (backfill), poi l'orologio locale.
                row.copy(status = "running", startedTs = if (row.startedTs > 0) row.startedTs
                else ev.sub?.startedTs ?: System.currentTimeMillis())
            } else row
        }

        "subagent.complete" -> upsertSubagent(state, ev) { row ->
            val declared = ev.sub?.status
            val status = when {
                declared == "failed" || declared == "error" -> "failed"
                declared == "interrupted" || declared == "cancelled" || declared == "stopped" -> "interrupted"
                else -> "done"
            }
            row.copy(
                status = status,
                durationS = ev.sub?.durationS ?: row.durationS,
                summary = ev.sub?.summary?.takeIf { it.isNotBlank() } ?: row.summary,
            )
        }

        "assistant.completed" -> {
            val id = ev.messageId
            val full = ev.content
            val idx = state.items.indexOfFirst { id != null && it.id == id }
                .takeIf { it >= 0 }
                ?: state.items.indexOfLast { it.role == "assistant" && it.state == "streaming" }
            if (idx < 0) {
                if (!full.isNullOrBlank()) state.copy(items = state.items + UiMsg(id = id ?: "assistant-done-${state.items.size}", role = "assistant", text = full)) else state
            } else {
                val updated = state.items.toMutableList()
                val cur = updated[idx]
                updated[idx] = cur.copy(text = full ?: cur.text, state = if (ev.interrupted) "failed" else "done")
                state.copy(items = updated)
            }
        }

        // Documento del turno di ricerca profonda: il gateway lo dichiara DOPO
        // assistant.completed (il testo è già assestato) e PRIMA di run.completed.
        // È un'aggiunta al messaggio con quello message_id: il testo resta quello.
        // Il replay attaccato (/v1/runs/{id}/events) può riconsegnarlo: dedup per
        // media_id, la card non deve raddoppiare.
        "research.deliverable" -> {
            val doc = ev.doc ?: return state
            val id = doc.messageId
            val idx = state.items.indexOfFirst { it.id == id }
                .takeIf { it >= 0 }
                ?: state.items.indexOfLast { it.role == "assistant" }
            if (idx < 0) state else {
                val cur = state.items[idx]
                if (cur.docs.any { it.dedupKey() == doc.dedupKey() }) state else {
                    val updated = state.items.toMutableList()
                    updated[idx] = cur.copy(docs = cur.docs + doc)
                    state.copy(items = updated)
                }
            }
        }

        "approval.request" -> ev.approval?.let { approval ->
            state.copy(approval = approval, running = true)
        } ?: state

        "approval.settled", "approval.responded" -> state.copy(approval = null)

        "run.completed" -> {
            val settled = state.items.map { if (it.state == "streaming") it.copy(state = if (it.text.isBlank()) "failed" else "done") else it }
            // Fine del run PADRE: i figli ancora in coda/in esecuzione RESTANO —
            // sono il task in background che l'utente vede anche sul desktop, e la
            // chat deve continuare a dire che riprenderà. Tutte concluse = si toglie
            // tutto (banner/chip), come fa il desktop quando la sezione sparisce.
            state.copy(items = settled, running = false, runEnded = true, phase = null, activeTool = null, approval = null,
                reasoningSeen = false, subagents = subagentsOrEmpty(state.subagents))
        }

        // Run interrotto/fallito dal server: assesta lo stato, tiene il partial. Senza questo
        // la UI resta "in esecuzione" per sempre (l'utente deve chiudere e riaprire la chat).
        "run.failed", "run.cancelled" -> {
            val settled = state.items.map {
                if (it.state == "streaming") it.copy(state = "failed") else it
            }
            state.copy(items = settled, running = false, runEnded = true, phase = null, activeTool = null, approval = null, reasoningSeen = false,
                subagents = subagentsOrEmpty(state.subagents),
                error = if (ev.type == "run.failed") ev.text ?: ev.preview ?: "run fallito" else state.error)
        }

        "error" -> state.copy(error = ev.text ?: ev.preview ?: "errore dal server")

        // "done" senza run.completed: assesta comunque gli item streaming, altrimenti
        // il bubble resta in shimmer per sempre e blocca metrics/auto-TTS.
        "done" -> state.copy(
            items = state.items.map {
                if (it.state == "streaming") it.copy(state = if (it.text.isBlank()) "failed" else "done") else it
            },
            running = false, runEnded = true, phase = null, activeTool = null, reasoningSeen = false,
            subagents = subagentsOrEmpty(state.subagents),
        )

        else -> state
    }

    // ------------------------------------------------------------ subagenti --
    /**
     * Upsert di una riga delega: la chiave è l'identificatore dichiarato dal
     * gateway (subagent_id/delegation_id); senza quello il task_index, che la
     * pool alloca comunque monotonico per delegazione. Cap 12 righe: una
     * delegazione più larga resta visibile nei totali del tool, non in 50 righe.
     */
    private fun upsertSubagent(
        state: ChatUiState,
        ev: StreamEvent,
        transform: (SubagentRow) -> SubagentRow,
    ): ChatUiState {
        val info = ev.sub ?: return state
        val key = info.id?.takeIf { it.isNotBlank() } ?: "task-${info.taskIndex}"
        val existing = state.subagents.indexOfFirst { it.key == key }
        val row = if (existing >= 0) {
            transform(state.subagents[existing])
        } else {
            transform(
                SubagentRow(
                    key = key, taskIndex = info.taskIndex, taskCount = info.taskCount,
                    goal = info.goal, status = "queued",
                )
            )
        }
        val rows = if (existing >= 0) {
            state.subagents.toMutableList().also { it[existing] = row }
        } else if (state.subagents.size >= 12) {
            // A cap: si sostituisce una riga già conclusa, non si scarta il nuovo
            // figlio. Scartarlo rendeva hasPendingSubagents falso anche con figli
            // ancora running: banner spento e ripresa dell'agente mai attaccata.
            if (key in state.subagentEvicted) return state // replay: già valutata ed estromessa
            val evict = state.subagents.indexOfLast { !isPendingSubagent(it) }
            if (evict >= 0) {
                val dropped = state.subagents[evict].key
                return state.copy(
                    subagents = state.subagents.toMutableList().also { it[evict] = row },
                    subagentEvicted = state.subagentEvicted + dropped,
                )
            }
            return state
        } else {
            state.subagents + row
        }
        return state.copy(subagents = rows)
    }

    /** Chiude la riga tool ancora aperta (l'ultima con state=streaming), non
     *  "l'ultimo item in assoluto": dopo tool.started il modello può riprendere a
     *  emettere testo e l'evento di fine tool arriverebbe su una riga assistant. */
    private fun closeOpenToolRow(
        items: List<UiMsg>,
        newState: String,
        toolName: String? = null,
        images: List<String> = emptyList(),
        toolCallId: String? = null,
    ): List<UiMsg> {
        // Con tool paralleli (call multiple, delegate) il tool_call_id è la chiave
        // principale; nome e ultima riga aperta sono fallback per i gateway legacy.
        var idx = if (!toolCallId.isNullOrBlank())
            items.indexOfLast {
                it.role == "tool" && it.state == "streaming" && it.toolCallId == toolCallId
            }
        else -1
        if (idx < 0) {
            if (!toolName.isNullOrBlank()) {
                idx = items.indexOfLast {
                    it.role == "tool" && it.state == "streaming" && it.text.startsWith(toolName)
                }
            }
            if (idx < 0) idx = items.indexOfLast { it.role == "tool" && it.state == "streaming" }
        }
        if (idx < 0) return items
        val updated = items.toMutableList()
        val current = updated[idx]
        updated[idx] = current.copy(
            state = newState,
            attachments = (current.attachments + images).distinct(),
        )
        return updated
    }

    /** "49s" / "3m22s" / "1h04m": l'etichetta di durata del pannello deleghe. */
    fun formatDuration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        return when {
            s < 60 -> "${s}s"
            s < 3600 -> "${s / 60}m%02ds".format(s % 60)
            else -> "${s / 3600}h%02dm".format((s % 3600) / 60)
        }
    }
}
