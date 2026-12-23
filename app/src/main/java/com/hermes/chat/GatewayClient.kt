package com.hermes.chat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.util.concurrent.TimeUnit

class GatewayException(val code: Int, message: String) : Exception(message)

data class UploadedMedia(val path: String, val mediaUrl: String)

/**
 * Client HTTP verso il gateway Hermes (porta 8642). Contratto verificato su
 * fixture live 2026-12-03. Auth Bearer su tutto tranne /v1/health.
 * Il client SSE è separato (readTimeout = 0: i run lunghi possono durare minuti).
 */
class GatewayClient(config: AppConfig) {
    private val root = config.baseUrl
    // Bot diverso da standard: tutte le route chat/sessione si ripetono sotto
    // /p/<profile>/ (route mirror del gateway); host-level route restano su root.
    // I segmenti si aggiungono via HttpUrl (addPathSegment) così un profilo con
    // "/" o "%" non sposta/scompone le route.
    private val profileSegs = config.botProfile.takeIf { it.isNotBlank() }?.let { listOf("p", it) } ?: emptyList()
    private val token = config.token

    // Pool e thread appartengono al transport, non alla configurazione del bot:
    // client per istanza (refreshRuntime, HubPollWorker, PushRegistrar, setup)
    // lasciavano connessioni idle e thread pool vivi per tutta la vita del processo.
    private val api: OkHttpClient = sharedApi
    private val stream: OkHttpClient = sharedStream
    private val speech: OkHttpClient = sharedSpeech

    private fun url(path: String, query: Map<String, String> = emptyMap()) =
        root.toHttpUrl().newBuilder().apply {
            profileSegs.forEach { addPathSegment(it) }
            path.split('/').forEach { addPathSegment(it) }
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()

    private fun urlRoot(path: String, query: Map<String, String> = emptyMap()): HttpUrl {
        // I chiamanti parity passano spesso "/v1/...": senza trimStart il
        // concatenamento produrrebbe "//v1/..." e il gateway risponderebbe 404.
        val builder = (root + path.trimStart('/')).toHttpUrl().newBuilder()
        query.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return builder.build()
    }

    private fun authed(builder: Request.Builder) =
        builder.header("Authorization", "Bearer $token")

    private fun execute(req: Request): String = api.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) throw GatewayException(resp.code, errorText(resp))
        resp.body?.string().orEmpty()
    }

    private fun errorText(resp: Response): String = runCatching<String?> {
        resp.body?.string()?.take(300)?.let { body ->
            (ApiJson.json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject)
                ?.get("error")?.toString()?.take(180) ?: body
        }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}"

    /** GET /v1/health — usata dal setup per validare la connessione. */
    suspend fun health(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            api.newCall(Request.Builder().url(url("v1/health")).build()).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    /**
     * GET /api/sessions — lista COMPLETA, non la prima pagina. Il gateway pagina
     * (limit cappato a 200 lato server, verificato su api_server.py
     * `_parse_nonnegative_int(..., maximum=200)`) e risponde `has_more`: senza loop
     * le chat oltre le prime 100 spariscono dal drawer. Cap duro a 5.000 righe: oltre è un hub con cron che non sono chat dell'utente,
     * e il drawer non le mostrerebbe comunque tutte.
     */
    suspend fun listSessions(
        limit: Int = 100,
        maxTotal: Int = 5_000,
        titleFilter: String? = null,
    ): List<SessionRow> = withContext(Dispatchers.IO) {
        val perPage = limit.coerceIn(1, 200)
        val out = ArrayList<SessionRow>()
        val seen = HashSet<String>()
        var offset = 0
        var pages = 0
        while (out.size < maxTotal && pages < 30) {
            pages++
            val page = runCatching {
                val query = mutableMapOf(
                    "limit" to perPage.toString(),
                    "offset" to offset.toString(),
                    "include_children" to "false",
                )
                titleFilter?.takeIf { it.isNotBlank() }?.let { query["title"] = it }
                val body = execute(authed(Request.Builder().url(url("api/sessions", query))).build())
                ApiJson.json.decodeFromString(SessionsPage.serializer(), body)
            }.getOrElse { if (out.isEmpty()) throw it else return@withContext out }
            // Il hub non ha un exclude_sources: le sessioni di servizio (cron, vuote)
            // si scartano qui. Il filtro è visibleInHistory() in Models.kt.
            // Dedup per id: una sessione creata/eliminata tra una pagina e l'altra
            // ricade in due finestre; senza filtro la LazyColumn vede chiavi duplicate.
            val fresh = page.data.count { it.id.isNotBlank() && it.id !in seen }
            if (fresh == 0 && out.isNotEmpty()) break // pagina sola di duplicati: la coda non porta più nulla
            out += page.data.filter { it.id.isNotBlank() && seen.add(it.id) && it.visibleInHistory() }
            // Offset avanzato sulle righe GREZZE: il filtro locale non sposta la
            // finestra del server (altrimenti si ripete la stessa pagina).
            if (!page.has_more || page.data.isEmpty()) break
            offset += page.data.size
        }
        out
    }

    /**
     * I titoli delle sessioni sono UNICI sul gateway (400 invalid_title "already
     * in use", verificato live 2026-12-13): due chat che aprono con la stessa
     * frase sono legittime, quindi un retry con suffisso numerico corto. Il titolo
     * visibile in UI resta la prima frase.
     */
    suspend fun createSession(title: String): SessionRow = withContext(Dispatchers.IO) {
        runCatching { createSessionRaw(title) }
            .recoverCatching { e ->
                if (e is GatewayException && e.message?.contains("already in use") == true) {
                    createSessionRaw("$title ${System.currentTimeMillis() % 100_000}")
                } else throw e
            }.getOrThrow()
    }

    private fun createSessionRaw(title: String): SessionRow {
        val req = authed(Request.Builder()
            .url(url("api/sessions"))
            .post("""{"title":${jsonString(title)}}""".toRequestBody(JSON))).build()
        val parsed = ApiJson.json.decodeFromString(SessionCreateResponse.serializer(), execute(req))
        return parsed.session ?: throw GatewayException(0, "Il gateway non ha restituito la sessione creata")
    }

    /**
     * GET /api/model/options: catalogo provider/modelli per il selettore (con
     * capabilities reasoning per modello). Il payload è grande (50+ provider):
     * si carica ALL'APERTURA del picker, mai all'avvio dell'app.
     */
    suspend fun modelOptions(): ModelOptionsResponse = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("api/model/options")).get()).build()
        ApiJson.json.decodeFromString(ModelOptionsResponse.serializer(), execute(req))
    }

    /**
     * POST /api/sessions/{id}/model {"clear": true} — toglie il modello scelto per questa chat.
     * Il gateway azzera il runtime lock e il pin della riga sessione: i turni successivi tornano
     * al modello del bot attivo. Senza questa chiamata "Predefinito" non poteva annullare la
     * scelta: il lock vive sul server, non nel body del singolo turno.
     */
    suspend fun clearSessionModel(sessionId: String) = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("api/sessions/$sessionId/model"))
            .post("""{"clear":true}""".toRequestBody(JSON))).build()
        execute(req)
        Unit
    }

    suspend fun approveRun(runId: String, requestId: String?, choice: String, executionGeneration: Int?) =
        withContext(Dispatchers.IO) {
            val fields = buildList {
                add("\"choice\":${jsonString(choice)}")
                requestId?.takeIf { it.isNotBlank() }?.let { add("\"request_id\":${jsonString(it)}") }
                executionGeneration?.let { add("\"execution_generation\":$it") }
            }
            val req = authed(Request.Builder().url(url("v1/runs/$runId/approval"))
                .post(fields.joinToString(",", "{", "}").toRequestBody(JSON))).build()
            execute(req)
            Unit
        }

    suspend fun steerRun(runId: String, text: String) = withContext(Dispatchers.IO) {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "Testo steer obbligatorio." }
        val req = authed(Request.Builder().url(url("v1/runs/$runId/steer"))
            .post("{\"text\":${jsonString(clean)}}".toRequestBody(JSON))).build()
        execute(req)
        Unit
    }

    suspend fun queueRun(sessionId: String, input: String): String = withContext(Dispatchers.IO) {
        val body = "{\"session_id\":${jsonString(sessionId)},\"input\":${jsonString(input)}}"
        val req = authed(Request.Builder().url(url("v1/runs"))
            .header("Idempotency-Key", java.util.UUID.randomUUID().toString())
            .post(body.toRequestBody(JSON))).build()
        val root = ApiJson.json.parseToJsonElement(execute(req))
            as? kotlinx.serialization.json.JsonObject
            ?: throw GatewayException(0, "Risposta run non valida")
        val runId = (root["run_id"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: (root["id"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
        require(!runId.isNullOrBlank()) { "Run id assente nella risposta" }
        runId
    }

    /** Backfill delle approval pendenti: utile dopo il replay o un riaggancio multi-device. */
    suspend fun runPendingApprovals(runId: String): List<ApprovalRequest> = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("v1/runs/$runId")).get()).build()
        val root = ApiJson.json.parseToJsonElement(execute(req))
            as? kotlinx.serialization.json.JsonObject
            ?: return@withContext emptyList()
        val controls = root["pending_controls"] as? kotlinx.serialization.json.JsonArray
            ?: return@withContext emptyList()
        controls.mapNotNull { approvalFromJson(it)?.copy(runId = runId) }
    }

    suspend fun deleteSession(sessionId: String) = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("api/sessions/$sessionId")).delete()).build()
        execute(req)
        Unit
    }

    /**
     * GET /api/sessions/{id}/messages — finestra a ritroso (le ULTIME `limit`).
     *
     * Contratto riletto sul gateway reale (api_server_store.read_session_messages_response,
     * 2026-12-13): i parametri accettati sono `limit` (cappato a 500 dal server,
     * `min(requested_limit, 500)`), `offset`, `order=oldest|latest`,
     * `before_cursor` (il cursor opaco di pagination.next_cursor, solo con
     * order=latest) e `include_compacted`. `until`/`before` NON esistono: inventarli
     * avrebbe dato una finestra silenziosamente sbagliata.
     *
     * Il default del server con un `limit` esplicito è `order=oldest`: su una
     * sessione con più di 500 messaggi l'app mostrava le prime 500 in assoluto,
     * NON l'ultimo turno. `order=latest` chiede l'ultima pagina; le righe arrivano
     * comunque in ordine crescente, quindi la UI non inverte nulla.
     */
    suspend fun listMessagesPage(
        sessionId: String,
        limit: Int = 500,
        beforeCursor: String? = null,
    ): MessagesPage = withContext(Dispatchers.IO) {
        val query = mutableMapOf(
            "limit" to limit.coerceIn(1, 500).toString(),
            "order" to "latest",
        )
        beforeCursor?.takeIf { it.isNotBlank() }?.let { query["before_cursor"] = it }
        val req = authed(Request.Builder().url(url("api/sessions/$sessionId/messages", query)).get()).build()
        ApiJson.json.decodeFromString(MessagesPage.serializer(), execute(req))
    }

    /** Legge lo storico completo a pagine, con dedup e ordine cronologico preservato. */
    suspend fun listMessages(
        sessionId: String,
        limit: Int = 500,
        maxMessages: Int = 5_000,
    ): List<MsgRow> = withContext(Dispatchers.IO) {
        val output = mutableListOf<MsgRow>()
        val seenRows = HashSet<String>()
        val seenCursors = HashSet<String>()
        fun key(row: MsgRow): String = if (row.id > 0) "id:${row.id}"
        else "tmp:${row.timestamp}:${row.content?.toString()?.hashCode()}"
        var cursor: String? = null
        while (output.size < maxMessages) {
            val page = listMessagesPage(sessionId, limit, cursor)
            val fresh = page.data.filter { seenRows.add(key(it)) }
            if (fresh.isEmpty()) break
            val merged = (fresh + output).distinctBy { key(it) }.takeLast(maxMessages)
            output.clear()
            output.addAll(merged)
            val pagination = page.pagination ?: break
            if (pagination.has_more != true) break
            val next = pagination.next_cursor?.takeIf { it.isNotBlank() } ?: break
            if (!seenCursors.add(next)) break
            cursor = next
        }
        output
    }

    suspend fun stopRun(runId: String) = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("v1/runs/$runId/stop"))
            .post("{}".toRequestBody(JSON))).build()
        execute(req)
        Unit
    }

    /** GET /api/sessions/{id} — dettaglio sessione: contiene "active_run" (run_id,
     * status, started_at) quando un run su quella sessione è ancora vivo. È la porta
     * con cui un secondo device trova il run non avviato da lui e si attacca. */
    suspend fun sessionDetail(sessionId: String): SessionRow = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("api/sessions/$sessionId")).get()).build()
        ApiJson.json.decodeFromString(SessionDetailResponse.serializer(), execute(req)).session
            ?: throw GatewayException(0, "Il gateway non ha restituito la sessione letta")
    }

    /**
     * GET /v1/runs/{runId}/events: si attacca a un run già vivo sul server (multi-
     * device). SSE con replay: Last-Event-ID / ?last_seq dicono da quale seq ripartire
     * (-1 = tutto; il backlog è limitato a 1000 eventi, i seq possono avere buchi).
     * I payload `data:` sono la stessa forma di chat/stream (nome in "event", seq
     * stampigliato): stesso parser, stesso dispatcher del riduttore.
     */
    fun attachRun(
        runId: String,
        lastSeq: Long,
        onEvent: (StreamEvent) -> Unit,
        onClosed: (Throwable?) -> Unit,
    ): EventSource {
        val query = if (lastSeq >= 0) mapOf("last_seq" to lastSeq.toString()) else emptyMap()
        val builder = authed(Request.Builder()
            .url(url("v1/runs/$runId/events", query))
            .header("Accept", "text/event-stream"))
        if (lastSeq >= 0) builder.header("Last-Event-ID", lastSeq.toString())
        return EventSources.createFactory(stream).newEventSource(builder.build(), object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                parseSseData(data)?.let(onEvent)
            }

            override fun onClosed(eventSource: EventSource) = onClosed(null)

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                val msg = if (response != null) "HTTP ${response.code}: ${errorText(response)}"
                else t?.message ?: "connessione interrotta"
                onClosed(GatewayException(response?.code ?: -1, msg))
            }
        })
    }

    /** GET /api/commands — catalogo dei comandi slash per il menu "/" del composer. */
    suspend fun listCommands(): List<SlashRow> = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("api/commands"))).build()
        ApiJson.json.decodeFromString(SlashCatalog.serializer(), execute(req)).commands
    }

    /**
     * POST /api/sessions/{id}/chat/stream con continue_on_disconnect=true: il run
     * completa lato server anche se l'app si disconnette; riaprendo la sessione la
     * storia dal server contiene la risposta completa.
     * messageJson è il valore JSON già codificato di "message" (stringa o array di
     * parti multimodali OpenAI-shape). Il modello è del bot attivo FINCHÉ l'utente
     * non sceglie un ModelSel nel selettore: in quel caso il body porta
     * model/provider/model_options per il solo turno inviato (vedi chatBody).
     *
     * project_id/research sono i due campi opzionali del gateway (HERMES_HUB_
     * WORKSPACES_V1): si aggiungono SOLO se valorizzati — un project_id vuoto o
     * "research":false non deve comparire nel body.
     *
     * "ui": true è invece SEMPRE presente: è la capability con cui il gateway sa che
     * chi scrive rende i ```ui / ```mermaid, e inietta le istruzioni per i widget solo
     * a chi le dichiara. L'app li renderizza sempre (MessageRender -> UiWidgetView +
     * WebBlocks), quindi la dichiarazione non è un toggle dell'utente.
     */
    fun chatStream(
        sessionId: String,
        messageJson: String,
        onEvent: (StreamEvent) -> Unit,
        onClosed: (Throwable?) -> Unit,
        projectId: String? = null,
        research: Boolean = false,
        sel: ModelSel? = null,
    ): EventSource {
        val payload = chatBody(messageJson, projectId, research, sel)
        val req = authed(Request.Builder()
            .url(url("api/sessions/$sessionId/chat/stream"))
            .header("Accept", "text/event-stream")
            .post(payload.toRequestBody(JSON))).build()
        return EventSources.createFactory(stream).newEventSource(req, object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                parseSseData(data)?.let(onEvent)
            }

            override fun onClosed(eventSource: EventSource) = onClosed(null)

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                val msg = if (response != null) "HTTP ${response.code}: ${errorText(response)}"
                else t?.message ?: "connessione interrotta"
                onClosed(GatewayException(response?.code ?: -1, msg))
            }
        })
    }

    // ------------------------------------------------ progetti (HERMES_HUB_WORKSPACES_V1) --

    /** GET /api/projects -> lista completa (ordinata dal gateway per updated_at). */
    suspend fun listProjects(): List<ProjectDto> = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("api/projects")).get()).build()
        ApiJson.json.decodeFromString(ProjectsList.serializer(), execute(req)).projects
    }

    private fun projectResponse(body: String): ProjectDto =
        ApiJson.json.decodeFromString(ProjectResponse.serializer(), body).project
            ?: throw GatewayException(0, "Il gateway non ha restituito il progetto")

    /** POST /api/projects {title, instructions, color?} -> 201 project. */
    suspend fun createProject(title: String, instructions: String, color: String?): ProjectDto =
        withContext(Dispatchers.IO) {
            val fields = buildList {
                add("\"title\":${jsonString(title)}")
                add("\"instructions\":${jsonString(instructions)}")
                if (!color.isNullOrBlank()) add("\"color\":${jsonString(color)}")
            }
            val req = authed(Request.Builder().url(url("api/projects"))
                .post("{${fields.joinToString(",")}}".toRequestBody(JSON))).build()
            projectResponse(execute(req))
        }

    /** PATCH /api/projects/{id}: solo i campi passati (title/instructions/color). */
    suspend fun updateProject(id: String, title: String? = null, instructions: String? = null, color: String? = null): ProjectDto =
        withContext(Dispatchers.IO) {
            val fields = buildList {
                title?.let { add("\"title\":${jsonString(it)}") }
                instructions?.let { add("\"instructions\":${jsonString(it)}") }
                color?.let { add("\"color\":${jsonString(it)}") }
            }
            val req = authed(Request.Builder().url(url("api/projects/$id"))
                .patch("{${fields.joinToString(",")}}".toRequestBody(JSON))).build()
            projectResponse(execute(req))
        }

    suspend fun deleteProject(id: String) = withContext(Dispatchers.IO) {
        execute(authed(Request.Builder().url(url("api/projects/$id")).delete()).build())
        Unit
    }

    /** Collega/stacca una sessione: il gateway risponde il progetto aggiornato. */
    suspend fun linkProjectSession(projectId: String, sessionId: String): ProjectDto =
        withContext(Dispatchers.IO) {
            val req = authed(Request.Builder().url(url("api/projects/$projectId/sessions"))
                .post("""{"session_id":${jsonString(sessionId)}}""".toRequestBody(JSON))).build()
            projectResponse(execute(req))
        }

    suspend fun unlinkProjectSession(projectId: String, sessionId: String) = withContext(Dispatchers.IO) {
        execute(authed(Request.Builder().url(url("api/projects/$projectId/sessions/$sessionId")).delete()).build())
        Unit
    }

    /**
     * POST /api/projects/{id}/files {filename, mime, data_url}: il gateway passa il
     * file dallo stesso upload path degli allegati chat, quindi il file è servito dal
     * proxy media (/v1/media/...) che l'app già usa.
     */
    suspend fun uploadProjectFile(projectId: String, filename: String, mime: String, dataUrl: String): ProjectDto =
        withContext(Dispatchers.IO) {
            val body = """{"filename":${jsonString(filename)},"mime":${jsonString(mime)},"data_url":${jsonString(dataUrl)}}"""
            val req = authed(Request.Builder().url(url("api/projects/$projectId/files"))
                .post(body.toRequestBody(JSON))).build()
            projectResponse(execute(req))
        }

    suspend fun deleteProjectFile(projectId: String, fileId: String): ProjectDto =
        withContext(Dispatchers.IO) {
            projectResponse(execute(authed(Request.Builder()
                .url(url("api/projects/$projectId/files/$fileId")).delete()).build()))
        }

    /** GET /api/activity: run vive + cron + gen-job + fase motore (sezioni best-effort). */
    suspend fun activity(): ActivitySnapshot = withContext(Dispatchers.IO) {
        // Root host: l'attività è globale (cron e motore dell'istanza), non del bot.
        val req = authed(Request.Builder().url(urlRoot("api/activity")).get()).build()
        ApiJson.json.decodeFromString(ActivitySnapshot.serializer(), execute(req))
    }

    /** GET /v1/engine/metrics →JsonObject del motore di inferenza (contatori grezzi, pass-through). */
    suspend fun engineMetrics(): kotlinx.serialization.json.JsonObject = withContext(Dispatchers.IO) {
        val body = execute(authed(Request.Builder().url(urlRoot("v1/engine/metrics"))).build())
        ApiJson.json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject
            ?: throw GatewayException(-1, "metrics: risposta non valida")
    }

    /** GET /v1/engine/gen-jobs → job di generazione media attivi sul GPU manager ({} → lista vuota lato UI). */
    suspend fun genJobs(): kotlinx.serialization.json.JsonObject = withContext(Dispatchers.IO) {
        val body = execute(authed(Request.Builder().url(urlRoot("v1/engine/gen-jobs"))).build())
        ApiJson.json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject
            ?: throw GatewayException(-1, "gen-jobs: risposta non valida")
    }

    /** GET /v1/hub/bots → registro bot dell'hub (default + specialisti). */
    suspend fun hubBots(): List<BotInfo> = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(urlRoot("v1/hub/bots"))).build()
        botsOf(ApiJson.json.parseToJsonElement(execute(req)))
    }

    /**
     * GET /v1/hub/bot_chat → id della chat continua del bot ("Bot Chat": sessione
     * reale ma hidden, NON listata da /api/sessions; letta/scritta per id). La
     * rotta è mirrorata anche sotto /p/<profile> e `url()` applica il profilo del
     * client: ogni bot risolve la SUA chat. Gateway senza discovery (404) o token
     * cattivo (401): null — il pin "Assistente" semplicemente non compare, nessun
     * errore in UI. Contratto dell'agente gateway: {"session_id": "..."}.
     */
    suspend fun hubBotChatId(): String? = withContext(Dispatchers.IO) {
        runCatching {
            botChatIdOf(execute(authed(Request.Builder().url(url("v1/hub/bot_chat")).get()).build()))
        }.getOrNull()
    }

    /** PATCH /api/sessions/{id}: rinomina e/o fissa. Campi non toccati omessi. */
    suspend fun updateSession(sessionId: String, title: String? = null, pinned: Boolean? = null) =
        withContext(Dispatchers.IO) {
            val fields = buildList {
                title?.let { add("\"title\":${jsonString(it)}") }
                pinned?.let { add("\"pinned\":$it") }
            }
            val req = authed(Request.Builder().url(url("api/sessions/$sessionId"))
                .patch("{${fields.joinToString(",")}}".toRequestBody(JSON))).build()
            execute(req)
            Unit
        }

    /**
     * Inbox hub (GET /v1/hub/notifications): gli item NON letti e non archiviati,
     * con la sessione del run nel payload (payload.profile.session_id).
     */
    suspend fun hubNotices(): List<HubNotice> = withContext(Dispatchers.IO) {
        // Root host: la inbox hub non è mai profilata (come il media proxy).
        // unread=1: solo gli item non letti/archivati (read_at è shared col desktop).
        val req = authed(Request.Builder().url(urlRoot("v1/hub/notifications?unread=1")).get()).build()
        val body = execute(req)
        runCatching { ApiJson.json.decodeFromString(NoticesPage.serializer(), body).items }
            .getOrNull()
            ?.map {
                HubNotice(
                    id = it.id,
                    title = it.title ?: "Avviso",
                    message = it.body ?: it.message ?: "",
                    createdAt = it.created_at ?: (System.currentTimeMillis() / 1000.0), // epoch SECONDS, come il hub
                    // Payload flat del watcher cron: session_id + profile del run.
                    sessionId = it.payload?.session_id ?: "",
                    // Il profilo alimenta il deep link che seleziona il bot giusto
                    // PRIMA di aprire la sessione.
                    profile = it.payload?.profile ?: "",
                    severity = it.severity ?: "info",
                    kind = it.kind,
                    category = it.category,
                    automationId = it.automation_id,
                    runId = it.run_id,
                )
            } ?: emptyList()
    }

    /** Marca letta una notifica hub: la lettura è shared, nessun doppione app/worker. */
    suspend fun markHubNoticeRead(id: String) = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(urlRoot("v1/hub/notifications/$id"))
            .patch("""{"read":true}""".toRequestBody(JSON))).build()
        execute(req)
        Unit
    }

    /** Storico inbox (anche già letti): la badge unread resta al poller, qui si consultano. */
    suspend fun hubNoticeHistory(limit: Int = 60): List<NoticeRow> = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(urlRoot("v1/hub/notifications?limit=$limit")).get()).build()
        runCatching { ApiJson.json.decodeFromString(NoticesPage.serializer(), execute(req)).items }
            .getOrDefault(emptyList())
    }

    private fun jobBody(fields: Map<String, String>): String = fields.entries.joinToString(",", "{", "}") {
        "${jsonString(it.key)}:${it.value}"
    }

    /** GET /api/jobs: i cron del bot ATTIVO (route profilata, come le chat). */
    suspend fun listJobs(includeDisabled: Boolean = false): List<JobRow> = withContext(Dispatchers.IO) {
        val query = if (includeDisabled) mapOf("include_disabled" to "1") else emptyMap()
        val req = authed(Request.Builder().url(url("api/jobs", query)).get()).build()
        runCatching { ApiJson.json.decodeFromString(JobsPage.serializer(), execute(req)).jobs }
            .getOrDefault(emptyList())
    }

    /** POST /api/jobs/{id}/<action>, action in run|pause|resume. */
    suspend fun jobAction(id: String, action: String) = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("api/jobs/$id/$action"))
            .post("{}".toRequestBody(JSON))).build()
        execute(req)
        Unit
    }

    suspend fun createJob(
        name: String,
        schedule: String,
        prompt: String = "",
        deliver: String = "local",
        skills: List<String> = emptyList(),
        timezone: String? = null,
        repeat: Int? = null,
    ) = withContext(Dispatchers.IO) {
        val fields = linkedMapOf(
            "name" to jsonString(name),
            "schedule" to jsonString(schedule),
            "prompt" to jsonString(prompt),
            "deliver" to jsonString(deliver),
        )
        if (skills.isNotEmpty()) fields["skills"] = skills.joinToString(",", "[", "]") { jsonString(it) }
        timezone?.takeIf { it.isNotBlank() }?.let { fields["timezone"] = jsonString(it) }
        repeat?.let { fields["repeat"] = it.toString() }
        val req = authed(Request.Builder().url(url("api/jobs"))
            .post(jobBody(fields).toRequestBody(JSON))).build()
        execute(req)
        Unit
    }

    suspend fun updateJob(
        id: String,
        name: String? = null,
        schedule: String? = null,
        prompt: String? = null,
        deliver: String? = null,
        skills: List<String>? = null,
        enabled: Boolean? = null,
        timezone: String? = null,
    ) = withContext(Dispatchers.IO) {
        val fields = linkedMapOf<String, String>()
        name?.let { fields["name"] = jsonString(it) }
        schedule?.let { fields["schedule"] = jsonString(it) }
        prompt?.let { fields["prompt"] = jsonString(it) }
        deliver?.let { fields["deliver"] = jsonString(it) }
        skills?.let { fields["skills"] = it.joinToString(",", "[", "]") { skill -> jsonString(skill) } }
        enabled?.let { fields["enabled"] = it.toString() }
        timezone?.let { fields["timezone"] = jsonString(it) }
        val req = authed(Request.Builder().url(url("api/jobs/$id"))
            .patch(jobBody(fields).toRequestBody(JSON))).build()
        execute(req)
        Unit
    }

    suspend fun deleteJob(id: String) = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("api/jobs/$id")).delete()).build()
        execute(req)
        Unit
    }

    /** GET /v1/runs/{id}/followups: chip suggeriti per l'ultimo turno (best-effort,
     * il gateway risponde [] se non può generare — mai un errore per il client). */
    suspend fun runFollowups(runId: String): List<String> = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("v1/runs/$runId/followups")).get()).build()
        runCatching { followupsOf(ApiJson.json.parseToJsonElement(execute(req))) }
            .getOrDefault(emptyList())
    }

    /** GET /v1/runs/{id}/subagents: backfill del pannello deleghe (gateway ≥
     * run-subagents-backfill). Ritorna eventi subagent.* sintetici già nella forma
     * del riduttore: si seminano prima/insieme al replay, le guardie di stato
     * impediscono qualsiasi degradazione. Gateway senza rotta (404): lista vuota,
     * nessun errore mostrato. */
    suspend fun runSubagentEvents(runId: String): List<StreamEvent> = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(url("v1/runs/$runId/subagents")).get()).build()
        runCatching { subagentBackfillOf(ApiJson.json.parseToJsonElement(execute(req))) }
            .getOrDefault(emptyList())
    }

    /** GET /v1/hub/push-config → true se il server ha FCM configurato. */
    suspend fun hubPushConfigured(): Boolean = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(urlRoot("v1/hub/push-config")).get()).build()
        val root = runCatching {
            ApiJson.json.parseToJsonElement(execute(req)) as? kotlinx.serialization.json.JsonObject
        }.getOrNull()
        (root?.get("configured") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBooleanStrictOrNull() == true
    }

    /**
     * POST /v1/hub/devices/register. 409 = già registrata: non è un errore, il
     * chiamante carica comunque il token (potenza dell'endpoint: idempotente).
     */
    suspend fun hubDeviceRegister(deviceId: String, publicKeyPem: String, label: String) = withContext(Dispatchers.IO) {
        val body = "{\"device_id\":${jsonString(deviceId)},\"public_key\":${jsonString(publicKeyPem)},\"label\":${jsonString(label)}}"
        val req = authed(Request.Builder().url(urlRoot("v1/hub/devices/register"))
            .post(body.toRequestBody(JSON))).build()
        try {
            execute(req)
        } catch (e: GatewayException) {
            if (e.code != 409) throw e
        }
        Unit
    }

    /** POST /v1/hub/devices/{id}/token: carica/ruota il token FCM del device. */
    suspend fun hubDevicePushToken(deviceId: String, token: String) = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(urlRoot("v1/hub/devices/$deviceId/token"))
            .post("{\"fcm_token\":${jsonString(token)}}".toRequestBody(JSON))).build()
        execute(req)
        Unit
    }

    /** Upload di un allegato arbitrario: il gateway restituisce path servibile e media URL. */
    suspend fun uploadMedia(filename: String, mimeType: String, dataUrl: String): UploadedMedia =
        withContext(Dispatchers.IO) {
            val body = """{"filename":${jsonString(filename)},"mime_type":${jsonString(mimeType)},"data_url":${jsonString(dataUrl)}}"""
            val req = authed(Request.Builder().url(urlRoot("v1/media/upload"))
                .post(body.toRequestBody(JSON))).build()
            val root = ApiJson.json.parseToJsonElement(execute(req))
                as? kotlinx.serialization.json.JsonObject
                ?: throw GatewayException(0, "Risposta upload non valida")
            fun text(vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
                (root[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            }.orEmpty()
            val path = text("path", "server_path")
            val mediaUrl = text("media_url", "url")
            require(path.isNotBlank() || mediaUrl.isNotBlank()) { "Upload senza path o media_url" }
            UploadedMedia(path, mediaUrl)
        }

    private suspend fun parityRequest(
        method: String,
        path: String,
        body: String? = null,
        query: Map<String, String> = emptyMap(),
        root: Boolean = false,
    ): kotlinx.serialization.json.JsonObject = withContext(Dispatchers.IO) {
        val url = if (root) urlRoot(path, query) else url(path, query)
        val builder = authed(Request.Builder().url(url))
        val payload = (body ?: "{}").toRequestBody(JSON)
        when (method.uppercase()) {
            "GET" -> builder.get()
            "POST" -> builder.post(payload)
            "PUT" -> builder.put(payload)
            "PATCH" -> builder.patch(payload)
            "DELETE" -> builder.delete(payload)
            else -> throw IllegalArgumentException("Metodo HTTP non supportato: $method")
        }
        val response = execute(builder.build())
        ApiJson.json.parseToJsonElement(response) as? kotlinx.serialization.json.JsonObject
            ?: throw GatewayException(0, "Risposta parity non valida")
    }

    suspend fun parityGet(
        path: String,
        query: Map<String, String> = emptyMap(),
        root: Boolean = false,
    ) = parityRequest("GET", path, query = query, root = root)

    suspend fun parityMutation(
        method: String,
        path: String,
        body: String = "{}",
        root: Boolean = false,
    ) = parityRequest(method, path, body = body, root = root)

    /** POST /v1/audio/speech → WAV (Kokoro on-gateway, lang it di default). */
    suspend fun speechBytes(text: String): ByteArray = withContext(Dispatchers.IO) {
        val req = authed(Request.Builder().url(urlRoot("v1/audio/speech"))
            .post("""{"input":${jsonString(text)},"lang":"it"}""".toRequestBody(JSON))).build()
        speech.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw GatewayException(resp.code, errorText(resp))
            resp.body?.bytes() ?: ByteArray(0)
        }
    }

    /** POST /v1/audio/transcriptions (multipart file.wav) → testo riconosciuto. */
    suspend fun transcribe(wav: ByteArray): String = withContext(Dispatchers.IO) {
        val body = okhttp3.MultipartBody.Builder()
            .setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .build()
        val req = authed(Request.Builder().url(urlRoot("v1/audio/transcriptions")).post(body)).build()
        val raw = execute(req)
        val root = ApiJson.json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject
        (root?.get("text") as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
    }


    /** URL assoluto per il media proxy del gateway (host-level: MAI sotto /p/<profile>). */
    fun mediaUrl(rawPath: String): String {
        val trimmed = rawPath.trim()
        // data: URLs are pixels inline: no network, no host, nothing to resolve.
        if (trimmed.startsWith("data:")) return trimmed
        if (trimmed.startsWith("/v1/media/")) return root + trimmed.removePrefix("/")
        if (trimmed.startsWith("http")) {
            // A media URL saved while on another network (LAN IP, Tailscale IP, proxy loopback)
            // freezes a host that dies with that network. The media id is host-independent:
            // re-anchor any /v1/media/ URL onto the CURRENT base before loading it.
            val marker = trimmed.indexOf("/v1/media/")
            if (marker >= 0) return root + trimmed.substring(marker)
            return trimmed
        }
        // MEDIA:/abs/path → /v1/media/<basename>?root=<dir> (risoluzione roots del gateway).
        val path = trimmed.removePrefix("file://")
        val slash = path.lastIndexOf('/')
        val name = if (slash >= 0) path.substring(slash + 1) else path
        val parent = if (slash > 0) path.substring(0, slash) else ""
        if (name.isEmpty()) return root
        // Segmento aggiunto via HttpUrl: un basename con '#', '?' o '%' non deve
        // frammentare la URL (l'immagine verrebbe chiesta con il path sbagliato).
        val builder = urlRoot("v1/media/").newBuilder().addPathSegment(name)
        if (parent.isNotEmpty()) builder.addQueryParameter("root", parent)
        return builder.toString()
    }

    /** Header per il caricamento immagini (Coil interceptor). */
    fun authHeaderValue(): String = "Bearer $token"

    /**
     * Media URL APRIBILE FUORI DALL'APP (browser, condividi): /v1/media chiede
     * l'auth, e il gateway accetta la chiave anche via query `?token=` (verificato
     * sul gateway live il 2026-12-11: senza header né token → 401). Il Bearer
     * header non esiste fuori dall'app, quindi il link aperto dalla card report
     * porta il token: un link che apre è meglio di un link che fa 401.
     */
    fun mediaUrlWithToken(rawPath: String): String {
        val u = mediaUrl(rawPath)
        if (u.startsWith("data:") || token.isBlank()) return u
        // addQueryParameter codifica: il token non deve rompere la query (e non
        // resta nudo in cronologia/condivisione più di quanto già non faccia).
        return u.toHttpUrl().newBuilder().addQueryParameter("token", token).build().toString()
    }

    companion object {
        private val JSON = "application/json".toMediaType()

        private val sharedApi: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                // Upload reali (trascrizioni WAV, base64 di progetto): senza writeTimeout
                // il default OkHttp (10 s) li ammazza su rete mobile.
                .writeTimeout(120, TimeUnit.SECONDS)
                .build()
        }
        private val sharedSpeech: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                // TTS locale: la sintesi di una risposta lunga può superare i 45 s
                // dell'api client; qui l'attesa è legittima, non un bug.
                .readTimeout(180, TimeUnit.SECONDS)
                .build()
        }
        private val sharedStream: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.SECONDS)
                .build()
        }

        /**
         * Parse di GET /v1/hub/bot_chat → {"session_id": "..."} (contratto discovery).
         * Forma vuota, id vuoto o corpo non-JSON (pagina di errore): null — mai un
         * crash del chiamante. Pura, testata su fixture in AssistantThreadTest.
         */
        fun botChatIdOf(body: String): String? = runCatching {
            (ApiJson.json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject)
                ?.get("session_id")
                // contentOrNull: JsonNull ESTENDE JsonPrimitive (content = "null"),
                // il cast nudo restituiva la stringa "null" come id.
                ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }
        }.getOrNull()?.takeIf { it.isNotBlank() }

        /**
         * Body di chat/stream, costruito qui (e testato qui) perché è il punto in cui
         * l'app decide COSA arriva al gateway: message + continue_on_disconnect sempre,
         * "ui":true sempre (l'app rende sempre i ```ui / ```mermaid: è la capability che
         * fa iniettare al gateway le istruzioni widget), project_id/research solo se
         * valorizzati. Il campo model NON c'è mai di default (il modello è del bot
         * attivo): compare SOLO se l'utente ha scelto un modello nel selettore (ModelSel),
         * e il picker ri-invia la selezione a ogni messaggio. La scelta viaggia con
         * `require_model_lock`: senza, la riga `model` della sessione (scritta dal primo
         * turno) vince e il modello scelto viene ignorato — misurato sul gateway live il
         * 2026-12-14. Il lock server si annulla con `POST /api/sessions/{id}/model
         * {"clear":true}` (clearSessionModel), che è ciò che fa "Predefinito".
         */
        fun chatBody(
            messageJson: String, projectId: String? = null, research: Boolean = false,
            sel: ModelSel? = null,
        ): String =
            buildString {
                append("{\"message\":")
                append(messageJson)
                append(",\"continue_on_disconnect\":true")
                append(",\"ui\":true")
                if (!projectId.isNullOrBlank()) append(",\"project_id\":").append(jsonString(projectId))
                if (research) append(",\"research\":true")
                if (sel != null && !sel.isEmpty) {
                    if (sel.model.isNotEmpty()) {
                        append(",\"model\":").append(jsonString(sel.model))
                        if (sel.provider.isNotEmpty()) append(",\"provider\":").append(jsonString(sel.provider))
                        // Il modello scelto deve VINCERE sulla riga `model` della sessione (che
                        // il primo turno scrive sempre): `require_model_lock` è la via che il
                        // gateway applica davvero — verificato live il 2026-12-14, senza di
                        // esso il turno girava sul modello globale ignorando la scelta.
                        append(",\"require_model_lock\":true")
                    }
                    if (sel.effort.isNotEmpty())
                        append(",\"model_options\":{\"reasoning_effort\":")
                            .append(jsonString(sel.effort)).append('}')
                }
                append('}')
            }

        fun jsonString(s: String): String {
            val sb = StringBuilder("\"")
            for (c in s) when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
            return sb.append('"').toString()
        }
    }
}