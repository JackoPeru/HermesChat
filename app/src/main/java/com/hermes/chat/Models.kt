package com.hermes.chat

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * DTO del gateway Hermes (api_server.py). Forme reale catturata da fixture live
 * (2026-12-03): lista sessioni {object,data,has_more}, messaggi
 * {object,session_id,data,pagination}, SSE con `event:` + `data:` (payload duplicato
 * al top level). ignoreUnknownKeys per robustezza su campi aggiunti lato server.
 */
object ApiJson {
    // ignoreUnknownKeys + isLenient + coerceInputValues: campi extra, numeri
    // stringificati o null su campi con default non devono far fallire il parse
    // dell'intera lista sessioni.
    val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
}

@Serializable
data class SessionRow(
    val id: String = "",
    val title: String? = null,
    val preview: String? = null,
    val source: String? = null,
    val model: String? = null,
    val message_count: Int = 0,
    val pinned: Boolean = false,
    val started_at: Double = 0.0,
    val last_active: Double? = null,
    // Presente SOLO nel dettaglio sessione (GET /api/sessions/{id}) quando un run è
    // vivo su quella sessione: è la porta per l'attach multi-device.
    val active_run: ActiveRunInfo? = null,
    // Tag CLIENT-side, mai nel payload del gateway: profilo da cui la riga è stata
    // letta ("" = bot standard). La lista del drawer è unificata su tutti i bot,
    // quindi ogni riga deve sapere dove aprire/agire (route /p/<profile>).
    val botProfile: String = "",
)

/** Chiave unica nella lista unificata: lo stesso id può esistere su due profili. */
fun SessionRow.listKey(): String = if (botProfile.isBlank()) id else "$botProfile/$id"

/**
 * Fusione delle liste di più bot in un'unica lista: ogni riga viene taggata col
 * profilo da cui è arrivata, dedup per (profilo,id), ordinamento per attività
 * (last_active, come il server). Pura e testata: i profili in errore li decide
 * il chiamante (può riusare le righe già mostrate).
 */
fun mergeSessionLists(byProfile: Map<String, List<SessionRow>>): List<SessionRow> {
    val seen = HashSet<String>()
    return byProfile.flatMap { (profile, rows) ->
        rows.map { if (it.botProfile == profile) it else it.copy(botProfile = profile) }
    }.filter { it.id.isNotBlank() && seen.add(it.listKey()) }
        .sortedByDescending { maxOf(it.last_active ?: it.started_at, it.started_at) }
}

/**
 * Profilo da usare per aprire una sessione della lista unificata. Il profilo
 * esplicito (anche "" per lo standard) vince; senza, si usa la riga letta dal
 * gateway, non il bot attualmente attivo.
 */
fun sessionProfileFor(
    rows: List<SessionRow>,
    id: String,
    explicitProfile: String?,
    currentProfile: String,
): String {
    val row = rows.firstOrNull {
        it.id == id && (explicitProfile == null || it.botProfile == explicitProfile)
    }
    return explicitProfile ?: row?.botProfile ?: currentProfile
}

/**
 * Sessioni visibili nella cronologia. I run dei job di fondo (source="cron":
 * muse-*, watchdog, ecc.) sono sessioni di servizio — girano comunque, ma non
 * sono chat dell'utente; così come le sessioni vuote (run crashati o di
 * housekeeping, message_count=0). La chat continua del bot passa invece da
 * `hideBotChatSession`: non è una chat della lista, ha una voce sua nel drawer.
 */
fun SessionRow.visibleInHistory(): Boolean =
    !isFollowupHelperSession() && (pinned || (source != "cron" && message_count > 0))

/**
 * Sessioni "helper" create dal gateway per i chip di follow-up (GET
 * /v1/runs/<id>/followups chiama /v1/chat/completions e apre una sessione API
 * col prompt "You suggest follow-up messages. Given this…"). Non sono chat
 * dell'utente: la cronologia non le mostra mai, nemmeno se pinned.
 */
fun SessionRow.isFollowupHelperSession(): Boolean =
    (title ?: "").trimStart().startsWith("You suggest follow-up", ignoreCase = true)

/**
 * La chat continua del bot NON è una chat della lista: dal release 167 ha una
 * voce di sezione propria in cima al drawer (stile "Dot" di ChatGPT). Va tolta da
 * qualsiasi lista di sessioni, così non può finire nel gruppo "Fissate" nemmeno
 * se un gateway in futuro la elencasse in /api/sessions (oggi è hidden: non
 * arriva dalla lista). Regola pura, testata in AssistantThreadTest.
 */
fun hideBotChatSession(rows: List<SessionRow>, botChatId: String?): List<SessionRow> =
    if (botChatId.isNullOrBlank()) rows else rows.filterNot { it.id == botChatId }

/**
 * La voce Assistente nel drawer esiste solo se la discovery GET /v1/hub/bot_chat
 * ha risposto: 404/401/id vuoto → null → nessuna voce, nessun errore in UI.
 */
fun assistantEntryId(botChatId: String?): String? = botChatId?.takeIf { it.isNotBlank() }

/** Run vivo sulla sessione: status non terminale (queued/running/…= vivo). */
@Serializable
data class ActiveRunInfo(val run_id: String = "", val status: String = "", val started_at: Double = 0.0)

@Serializable
data class SessionDetailResponse(val session: SessionRow? = null)

@Serializable
data class SessionsPage(val data: List<SessionRow> = emptyList(), val has_more: Boolean = false)

@Serializable
data class SessionCreateResponse(val session: SessionRow? = null)

@Serializable
data class MsgRow(
    val id: Long = 0,
    val role: String = "",
    val content: JsonElement? = null,
    val tool_name: String? = null,
    val timestamp: Double = 0.0,
    // Il gateway persista il reasoning del turno (chiavi verificate su /api/sessions/<id>/messages):
    // senza questo la riapertura di una chat perde il blocco "Ragionamento".
    val reasoning_content: String? = null,
    val reasoning: String? = null,
)

/**
 * Finestra messaggi echoed dal gateway (shape reale letta su
 * api_server_store.read_session_messages_response, 2026-12-13): `has_more` e
 * `next_cursor` compaiono SOLO con order=latest/before_cursor — la finestra a
 * ritroso che usa l'app. Tipizzato per non dover inventare parametri: `until` e
 * `before` qui non esistono perché il server non li accetta.
 */
@Serializable
data class MessagesPagination(
    val limit: Int = 0,
    val offset: Int = 0,
    val order: String = "",
    val returned: Int = 0,
    val has_more: Boolean? = null,
    val next_cursor: String? = null,
)

@Serializable
data class MessagesPage(
    val data: List<MsgRow> = emptyList(),
    val pagination: MessagesPagination? = null,
)

// Catalogo comandi slash per il menu "/" del composer (GET /api/commands).
// kind: "skill" = invocazione skill del gateway, "control" = comando hub (/model…).
@Serializable
data class SlashRow(val name: String = "", val description: String = "", val kind: String = "")

@Serializable
data class SlashCatalog(val commands: List<SlashRow> = emptyList())

// Inbox hub (/v1/hub/notifications): forma reale di GET ?unread=1 (items + payload
// flat scritto dal watcher cron: session_id + profile del run).
@Serializable
data class NoticePayload(
    val session_id: String? = null,
    val profile: String? = null,
    val kind: String? = null,
    val category: String? = null,
    val automation_id: String? = null,
    val run_id: String? = null,
)

@Serializable
data class NoticeRow(
    val id: String = "",
    val title: String? = null,
    val body: String? = null,
    val message: String? = null,
    val created_at: Double? = null,
    val severity: String? = null,
    val payload: NoticePayload? = null,
    // Lettura shared con il desktop: il gateway normalizza read_at (epoch), i vecchi
    // item hanno il boolean legacy "read". Lo storico inbox li mostra entrambi.
    val read: Boolean? = null,
    val read_at: Double? = null,
    val kind: String? = null,
    val category: String? = null,
    val automation_id: String? = null,
    val run_id: String? = null,
)

@Serializable
data class NoticesPage(val items: List<NoticeRow> = emptyList())

/**
 * Regola di routing delle notifiche (pura, testata in AssistantThreadTest): le
 * attività dell'assistente — recap dei job muse-*, bot-chat, notice "assistant" —
 * appartengono al thread "Assistente", non alla sessione di servizio del run
 * (che la lista nasconde con visibleInHistory()). Il match guarda id+titolo: gli
 * item del watcher hub hanno titoli tipo 'muse-proactive-watch · Dec 16 11:30'.
 */
fun noticeConcernsAssistant(n: HubNotice): Boolean {
    val hay = listOf(n.id, n.title).joinToString(" ").lowercase()
    return hay.contains("muse-") || hay.contains("bot chat") || hay.contains("bot-chat") ||
        hay.contains("assistant")
}

/**
 * URI del tap-notifica. La forma è lo stesso meccanismo di deep link per profilo
 * del release 115 (hermeschat://session/<id>?p=...), con in più il ramo
 * Assistente: `hermeschat://assistant` (l'id si risolve all'apertura via
 * /v1/hub/bot_chat) + `?s=<sessionId>` come fallback nel caso la discovery non
 * sia viva (404) — così il tap non resta mai senza destinazione.
 */
fun noticeDeepLinkUri(n: HubNotice): String {
    val prof = n.profile.takeUnless { it.isNullOrBlank() || it == "default" }
    if (noticeConcernsAssistant(n)) {
        val q = listOfNotNull(
            n.sessionId.takeIf { it.isNotBlank() }?.let { "s=$it" },
            prof?.let { "p=$it" },
        )
        return "hermeschat://assistant" + if (q.isEmpty()) "" else "?" + q.joinToString("&")
    }
    if (n.sessionId.isNotBlank()) {
        return "hermeschat://session/${n.sessionId}" + (prof?.let { "?p=$it" } ?: "")
    }
    return "hermeschat://new"
}

// --- Cron jobs (GET/POST /api/jobs) ---------------------------------------
// Shape verificata sul gateway v1.0.0 live (2026-12-09): le route sono sotto
// /p/<profile>/api/jobs come tutte le route chat. I campi tempo sono ISO string;
// ApiJson è isLenient, quindi anche un eventuale epoch numerico deserializza.

@Serializable
data class JobRow(
    val id: String = "",
    val name: String = "",
    val enabled: Boolean = true,
    val state: String = "",
    val schedule_display: String? = null,
    val prompt: String = "",
    val deliver: String = "local",
    val skills: List<String> = emptyList(),
    val timezone: String? = null,
    val repeat: Int? = null,
    val model: String? = null,
    val last_status: String? = null,
    val last_run_at: String? = null,
    val next_run_at: String? = null,
    val failure_streak: Int = 0,
    val last_error: String? = null,
)

@Serializable
data class JobsPage(val jobs: List<JobRow> = emptyList())

/**
 * Estrae testo da content plain o multimodale (array di parti {type:text}).
 */
fun textOf(el: JsonElement?): String = when (el) {
    null -> ""
    is JsonPrimitive -> el.content
    is JsonArray -> el.mapNotNull { part ->
        when {
            part is JsonPrimitive && part.isString -> part.content
            part is JsonObject && primText(part["type"]) == "media_file" -> part.toString()
            part is JsonObject -> primText(part["text"])
            else -> null
        }
    }.joinToString("\n")
    is JsonObject -> if (primText(el["type"]) == "media_file") el.toString() else primText(el["text"]) ?: ""
    else -> ""
}

private fun primText(el: JsonElement?): String? = (el as? JsonPrimitive)?.let {
    if (it.isString || it.content != "null") it.content else null
}

/**
 * Data URL per SOLE immagini animate (GIF, WebP animato, APNG): pass-through
 * byte-per-byte della codifica originale, con mime dedotto dalla FIRMA dei byte
 * (il picker può mentire sul tipo). Non-animazione -> null: il chiamante usa la
 * pipeline foto (EXIF + ricompressione JPEG), che distrugge l'animazione.
 */
fun animatedImageToDataUrl(bytes: ByteArray): String? {
    if (bytes.size < 16) return null
    val head = String(bytes.copyOfRange(0, 16), Charsets.ISO_8859_1)
    val gif = head.startsWith("GIF87a") || head.startsWith("GIF89a")
    val webpAnim = head.regionMatches(0, "RIFF", 0, 4) &&
        String(bytes.copyOfRange(8, 12), Charsets.ISO_8859_1) == "WEBP" &&
        indexOfAscii(bytes, "ANMF") >= 0
    val apng = String(bytes.copyOfRange(1, 4), Charsets.ISO_8859_1) == "PNG" &&
        indexOfAscii(bytes, "acTL") >= 0
    val mime = when {
        gif -> "image/gif"
        webpAnim -> "image/webp"
        apng -> "image/png"
        else -> return null
    }
    return "data:" + mime + ";base64," + java.util.Base64.getEncoder().encodeToString(bytes)
}

private fun indexOfAscii(bytes: ByteArray, needle: String): Int {
    val n = needle.toByteArray(Charsets.ISO_8859_1)
    outer@ for (i in 0..bytes.size - n.size) {
        for (j in n.indices) if (bytes[i + j] != n[j]) continue@outer
        return i
    }
    return -1
}

/**
 * Estrae immagini dalle parti multimodali {type:"image_url",image_url:{url}}
 * (la forma che il gateway persiste per gli invii da HermesChat).
 */
fun imagesOf(el: JsonElement?): List<String> = when (el) {
    is JsonArray -> el.mapNotNull { part ->
        if (part !is JsonObject) return@mapNotNull null
        when (primText(part["type"])) {
            "image_url" -> (part["image_url"] as? JsonObject)?.let { primText(it["url"]) }
            "image" -> primText(part["url"])
            else -> null
        }
    }
    else -> emptyList()
}

/**
 * Immagini dei tool, con fallback sui argomenti quando il gateway non ha ancora
 * il resolver `images`: il client sa già trasformare un path assoluto in un URL
 * del media proxy. Il campo dichiarato dal server ha la precedenza, così non
 * duplicazione tra URL risolto e path grezzo.
 */
fun toolImagesOf(obj: JsonObject): List<String> {
    fun clean(values: List<String>): List<String> = values
        .map { it.trim() }.filter { it.isNotBlank() }.distinct().take(4)
    val declared = clean((obj["images"] as? JsonArray)?.mapNotNull { primText(it) }.orEmpty())
    if (declared.isNotEmpty()) return declared
    val args = obj["args"] as? JsonObject ?: obj["arguments"] as? JsonObject ?: return emptyList()
    val refs = mutableListOf<String>()
    for (key in listOf("image_url", "image_path")) {
        primText(args[key])?.let(refs::add)
    }
    (args["images"] as? JsonArray)?.forEach { primText(it)?.let(refs::add) }
    val tasks = args["tasks"] as? JsonArray
    if (tasks != null) {
        for (task in tasks) {
            val taskObj = task as? JsonObject ?: continue
            (taskObj["images"] as? JsonArray)?.forEach { primText(it)?.let(refs::add) }
        }
    }
    return clean(refs)
}

/**
 * Evento SSE del stream chat. Il payload è duplicato al top level del `data:` JSON
 * (verificato su fixture reale): leggiamo solo il top level.
 */
data class ApprovalRequest(
    val runId: String = "",
    val requestId: String = "",
    val approvalId: String = "",
    val executionGeneration: Int? = null,
    val command: String = "",
    val description: String = "",
    val choices: List<String> = emptyList(),
)

fun approvalFromJson(el: JsonElement?): ApprovalRequest? {
    val obj = el as? JsonObject ?: return null
    if (primText(obj["kind"])?.let { it != "approval" } == true) return null
    val requestId = primText(obj["request_id"])
        ?: primText(obj["prompt_id"])
        ?: primText(obj["approval_id"])
        ?: primText(obj["id"])
        ?: return null
    if (requestId.isBlank()) return null
    val generation = (obj["execution_generation"] as? JsonPrimitive)?.content?.toIntOrNull()
    val choices = (obj["choices"] as? JsonArray)?.mapNotNull { primText(it) }
        ?.map { it.trim() }?.filter { it.isNotBlank() }?.distinct().orEmpty()
    return ApprovalRequest(
        runId = primText(obj["run_id"]).orEmpty(),
        requestId = requestId,
        approvalId = primText(obj["approval_id"])?.takeIf { it.isNotBlank() } ?: requestId,
        executionGeneration = generation,
        command = primText(obj["command"]).orEmpty(),
        description = primText(obj["description"])?.ifBlank { primText(obj["prompt"]).orEmpty() }.orEmpty(),
        choices = choices,
    )
}

data class StreamEvent(
    val type: String,
    val delta: String? = null,
    val text: String? = null,
    val content: String? = null,
    val messageId: String? = null,
    val runId: String? = null,
    val toolName: String? = null,
    val toolCallId: String? = null,
    val preview: String? = null,
    // immagini dichiarate dal gateway negli eventi tool.*: le immagini che gli argomenti
    // del tool puntano (vision_analyze, I2I, images di delegate_task), già risolte in URL
    // recuperabili (/v1/media/... relative o http). È ciò che l'agente sta guardando.
    val images: List<String> = emptyList(),
    val interrupted: Boolean = false,
    // Fonti web del turno: il gateway le raccoglie dai tool web_search/web_extract
    // e le allega all'evento run.completed (forma verificata gateway ≥ slimming).
    val sources: List<SourceRef> = emptyList(),
    // Numero progressivo del frame: il gateway lo stampiglia su chat/stream e lo porta
    // sul replay di /v1/runs/{id}/events. Chiave di dedup del reducer (i buchi di seq
    // sono normali: il backlog è limitato).
    val seq: Long? = null,
    // Nome della fase da "run.phase" (nota: "prefill") e token prompt approssimativi
    // dichiarati (chars/4 della storia ricostruita: onesti se etichettati come approx).
    val phase: String? = null,
    val promptTokensApprox: Int? = null,
    // Documento dichiarato da "research.deliverable" (turno di ricerca profonda):
    // arriva dopo assistant.completed e prima di run.completed.
    val doc: DocRef? = null,
    // Ciclo di vita dei figli di delegate_task (eventi subagent.*). Il gateway li
    // mette sul run stream con gli stessi campi per tutti e tre i frame:
    // spawn_requested (figlio accodato/avviato), start (sta girando), complete
    // (status/summary/duration_seconds). task_index sul filo è 0-based.
    val sub: SubagentInfo? = null,
    val approval: ApprovalRequest? = null,
)

/**
 * Payload di un evento subagent.* (verificato su api_server_runs._SUBAGENT_EVENT_KEYS:
 * goal, task_count, task_index, subagent_id, child_session_id, delegation_id,
 * parent_id, depth, status, summary, duration_seconds).
 */
data class SubagentInfo(
    val id: String?,
    val parentId: String?,
    val goal: String,
    val taskIndex: Int,
    val taskCount: Int,
    val status: String?,
    val summary: String?,
    val durationS: Double?,
    /** ms epoch dell'avvio dichiarato (solo backfill /v1/runs/{id}/subagents;
     *  null = non dichiarato: il reducer usa il proprio orologio). */
    val startedTs: Long? = null,
)

/** Fonte citabile allegata dal gateway al run terminato. */
data class SourceRef(val url: String, val title: String)

fun followupsOf(el: JsonElement?): List<String> =
    ((el as? JsonObject)?.get("followups") as? JsonArray)?.mapNotNull { primText(it) }
        ?.filter { it.isNotBlank() }?.take(3) ?: emptyList()

/**
 * Righe di backfill da GET /v1/runs/{id}/subagents (tabella run_subagents del
 * gateway, popolata dai frame live) -> eventi subagent.* sintetici: stessa via
 * del riduttore, nessun secondo stato parallelo. Il server dichiara solo ciò
 * che ha affermato: queued | running | completed/failed/interrupted.
 * started_at (epoch secondi) finisce in startedTs (ms): il cronometro della
 * riga usa il tempo dichiarato dal server, non l'ora del seed.
 */
fun subagentBackfillOf(el: JsonElement?): List<StreamEvent> {
    val rows = (el as? JsonObject)?.get("subagents") as? JsonArray ?: return emptyList()
    return rows.mapNotNull { rowEl ->
        val row = rowEl as? JsonObject ?: return@mapNotNull null
        val id = primText(row["subagent_id"]) ?: return@mapNotNull null
        val status = primText(row["status"]) ?: return@mapNotNull null
        val info = SubagentInfo(
            id = id,
            parentId = null,
            goal = primText(row["goal"]) ?: "",
            taskIndex = (row["task_index"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
            taskCount = (row["task_count"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 1,
            status = status,
            summary = primText(row["summary"]),
            durationS = (row["duration_s"] as? JsonPrimitive)?.content?.toDoubleOrNull(),
            startedTs = (row["started_at"] as? JsonPrimitive)?.content?.toDoubleOrNull()
                ?.let { (it * 1000).toLong() },
        )
        val type = when (status) {
            "queued" -> "subagent.spawn_requested"
            "running" -> "subagent.start"
            else -> "subagent.complete"
        }
        StreamEvent(type = type, sub = info)
    }
}

fun parseSseData(raw: String): StreamEvent? {
    val obj = runCatching { ApiJson.json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
    fun str(key: String): String? = primText(obj[key])
    // Il nome dell'evento: chat/stream lo mette nel campo "type", il replay attaccato
    // (/v1/runs/{id}/events) nel campo "event". "None" è il frame terminale: si scarta.
    val type = str("type") ?: str("event") ?: return null
    if (type == "None") return null
    return StreamEvent(
        type = type,
        delta = str("delta"),
        text = str("text"),
        content = str("content"),
        // message.started reale porta l'id NESTO in {"message":{"id":…}}; i delta
        // lo portano top-level. Senza il fallback il message.started è un no-op.
        messageId = str("message_id")
            ?: (obj["message"] as? JsonObject)?.let { primText(it["id"]) }?.takeIf { it.isNotBlank() },
        runId = str("run_id") ?: str("request_id")?.takeIf { it != "None" },
        toolName = str("tool_name") ?: str("name"),
        toolCallId = str("tool_call_id") ?: str("toolCallId"),
        preview = str("preview") ?: str("detail") ?: str("status"),
        images = toolImagesOf(obj),
        interrupted = (obj["interrupted"] as? JsonPrimitive)?.booleanOrNull == true,
        seq = (obj["seq"] as? JsonPrimitive)?.content?.toLongOrNull(),
        phase = str("phase"),
        promptTokensApprox = (obj["prompt_tokens_approx"] as? JsonPrimitive)?.content?.toIntOrNull(),
        sources = (obj["sources"] as? JsonArray)?.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val u = primText(o["url"]) ?: return@mapNotNull null
            // title vuoto (stringa o mancante) → fallback URL: il chip non resta mai senza testo.
            SourceRef(u, primText(o["title"])?.takeIf { it.isNotBlank() } ?: u)
        }?.take(8).orEmpty(),
        doc = if (type == "research.deliverable") docOf(obj, str("message_id").orEmpty()) else null,
        sub = if (type.startsWith("subagent.")) subagentOf(obj) else null,
        approval = if (type.contains("approval", ignoreCase = true)) approvalFromJson(obj) else null,
    )
}

/**
 * Frame subagent.* del run stream. `goal` arriva sia nel campo goal sia come
 * preview (redatti); l'identificatore stabile (subagent_id/delegation_id) è
 * deciso dal reducer, che usa task_index come chiave di riserva.
 */
private fun subagentOf(obj: JsonObject): SubagentInfo {
    fun num(key: String): Int? = (obj[key] as? JsonPrimitive)?.content?.toIntOrNull()
    return SubagentInfo(
        id = primText(obj["subagent_id"]) ?: primText(obj["delegation_id"]),
        parentId = primText(obj["parent_id"]),
        goal = primText(obj["goal"]) ?: primText(obj["preview"]) ?: "",
        taskIndex = num("task_index") ?: 0,
        taskCount = num("task_count") ?: 1,
        status = primText(obj["status"]),
        summary = primText(obj["summary"]),
        durationS = (obj["duration_seconds"] as? JsonPrimitive)?.content?.toDoubleOrNull(),
    )
}

/**
 * Payload di "research.deliverable" (verificato su hermes_hub_workspaces.save_research_deliverable):
 * filename + media_url relativa /v1/media/... + size + mime. Senza media_url non c'è
 * nulla da aprire: l'evento viene ignorato (nessuna card inventata).
 */
private fun docOf(obj: JsonObject, messageId: String): DocRef? {
    val url = primText(obj["media_url"]) ?: return null
    if (url.isBlank()) return null
    return DocRef(
        messageId = messageId,
        filename = primText(obj["filename"])?.takeIf { it.isNotBlank() } ?: "report.md",
        mediaUrl = url,
        mediaId = primText(obj["media_id"]).orEmpty(),
        size = (obj["size"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L,
        mime = primText(obj["mime_type"]) ?: "text/markdown",
    )
}

// ------------------------------------------------------------- hub bots --

/**
 * Bot di Hermes dal registro hub (GET /v1/hub/bots). Il profilo `default` è la chat
 * standard; gli altri si raggiungono con lo stesso client sotto /p/<profile>/.
 */
data class BotInfo(val profile: String, val displayName: String, val isDefault: Boolean, val hidden: Boolean)

fun botsOf(el: JsonElement?): List<BotInfo> =
    ((el as? JsonObject)?.get("items") as? JsonArray)?.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val p = primText(o["profile"]) ?: return@mapNotNull null
        BotInfo(
            profile = p,
            displayName = primText(o["display_name"])?.takeIf { it.isNotBlank() } ?: p,
            isDefault = (o["is_default"] as? JsonPrimitive)?.booleanOrNull == true,
            hidden = (o["hidden"] as? JsonPrimitive)?.booleanOrNull == true,
        )
    } ?: emptyList()

// --------------------------------------------------- progetti (HERMES_HUB_WORKSPACES_V1) --
//
// Da ora i progetti vivono sul gateway: GET/POST /api/projects e
// /api/projects/{id}[/sessions|/files] (contratto verificato su
// gateway/platforms/hermes_hub_workspaces.py, 2026-12-10). La mappa
// sessione→progetto NON è più dell'app: si costruisce qui dai session_ids dei
// progetti, che restano l'unica fonte.

@Serializable
data class ProjectFile(
    val id: String = "",
    val name: String = "",
    val mime: String = "",
    val size: Long = 0,
    val media_url: String = "",
    val has_text: Boolean = false,
)

@Serializable
data class ProjectDto(
    val id: String = "",
    val title: String = "",
    val instructions: String = "",
    val color: String = "",
    val created_at: Double = 0.0,
    val updated_at: Double = 0.0,
    val session_ids: List<String> = emptyList(),
    val files: List<ProjectFile> = emptyList(),
)

@Serializable
data class ProjectsList(val projects: List<ProjectDto> = emptyList())

@Serializable
data class ProjectResponse(val project: ProjectDto? = null)

/** Mappa sessione→progetto derivata dai progetti (mai un archivio locale). */
fun sessionProjectMap(projects: List<ProjectDto>): Map<String, String> =
    projects.flatMap { p -> p.session_ids.filter { it.isNotBlank() }.map { it to p.id } }.toMap()

/** Id del progetto di una sessione, o null (il body chat/stream omette project_id). */
fun projectOfSession(projects: List<ProjectDto>, sessionId: String?): String? =
    sessionId?.let { sid -> projects.firstOrNull { sid in it.session_ids }?.id }

// ------------------------------------------------------------------ attività --
//
// GET /api/activity: un solo feed di ciò che il lato agent sta facendo (run vive,
// cron, gen-job del GPU manager, fase del motore). Ogni sezione è best-effort: se
// la fonte non c'è il gateway risponde [] + <sezione>_code = "<sezione>_unavailable"
// (o proprio non la manda), e l'UI non disegna nulla — mai un valore inventato.

@Serializable
data class ActivityRun(
    val run_id: String = "",
    val status: String = "",
    val session_id: String = "",
    val last_event: String? = null,
    val created_at: Double = 0.0,
    val updated_at: Double = 0.0,
)

@Serializable
data class ActivityCron(
    val id: String = "",
    val name: String = "",
    val schedule: String? = null,
    val state: String = "",
    val next_run_at: String? = null,
    val last_run_at: String? = null,
    val last_status: String? = null,
    val running: Boolean = false,
)

@Serializable
data class ActivityGenJob(
    val job_id: String = "",
    val kind: String = "",
    val status: String = "",
    val progress: Double? = null,
    val preset: String = "",
)

@Serializable
data class ActivitySnapshot(
    // L'involucro ha "object":"hermes.hub.activity": chiave ignorata (non serve
    // alla UI), e `object` è una parola riservata in Kotlin.
    val generated_at: Double = 0.0,
    // null = sezione non arrivata (fonte non disponibile); [] = arrivata ed è vuota.
    // In entrambi i casi la schermata non disegna la sezione.
    val runs: List<ActivityRun>? = null,
    val runs_code: String? = null,
    val crons: List<ActivityCron>? = null,
    val crons_code: String? = null,
    val gen_jobs: List<ActivityGenJob>? = null,
    val gen_jobs_code: String? = null,
    val engine: JsonObject? = null,
    val engine_code: String? = null,
)

/* Righe della sezione: lista assente, codice "_unavailable" o vuota diventano
   tutti "niente sezione" (l'UI non disegna nulla, nessun valore inventato). */
fun ActivitySnapshot.runRows(): List<ActivityRun> =
    if (runs_code != null) emptyList() else runs.orEmpty()

fun ActivitySnapshot.cronRows(): List<ActivityCron> =
    if (crons_code != null) emptyList() else crons.orEmpty()

fun ActivitySnapshot.genJobRows(): List<ActivityGenJob> =
    if (gen_jobs_code != null) emptyList() else gen_jobs.orEmpty()

/** Un engine privo di `live` arriva come `{}`: nessuna sezione, nessun numero. */
fun ActivitySnapshot.engineSection(): JsonObject? =
    if (engine_code != null) null else engine?.takeIf { it.isNotEmpty() }

// ------------------------------------------------- allegati documento (ricerca) --

/**
 * Documento prodotto da un turno (report di "Ricerca profonda"): arriva DOPO
 * assistant.completed con l'evento research.deliverable ed è un artifact reale
 * servito dal proxy media del gateway. La card si aggiunge al testo del
 * messaggio, non lo sostituisce.
 */
data class DocRef(
    val messageId: String,
    val filename: String,
    val mediaUrl: String,
    val mediaId: String = "",
    val size: Long = 0,
    val mime: String = "text/markdown",
)

/** Chiave di dedup: lo stesso deliverable non deve comparire due volte (replay). */
fun DocRef.dedupKey(): String = mediaId.ifBlank { mediaUrl.ifBlank { filename } }

// ------------------------------------------------------------- projects (legacy) --

/**
 * Progetto solo locale: era l'unico modello prima di HERMES_HUB_WORKSPACES_V1.
 * Resta qui SOLO per la migrazione una-volta-delle-chat-vecchie sul gateway.
 */
data class Project(val id: String, val name: String)

fun projectsToJson(list: List<Project>): String =
    list.joinToString(",", "[", "]") {
        """{"id":${GatewayClient.jsonString(it.id)},"name":${GatewayClient.jsonString(it.name)}}"""
    }.ifEmpty { "[]" }

fun projectsFromJson(s: String): List<Project> =
    (runCatching { ApiJson.json.parseToJsonElement(s) }.getOrNull() as? JsonArray)
        ?.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = primText(o["id"]) ?: return@mapNotNull null
            val name = primText(o["name"]) ?: return@mapNotNull null
            if (id.isEmpty() || name.isEmpty()) null else Project(id, name)
        } ?: emptyList()

fun mapToJson(map: Map<String, String>): String =
    map.entries.joinToString(",", "{", "}") {
        "${GatewayClient.jsonString(it.key)}:${GatewayClient.jsonString(it.value)}"
    }

fun mapFromJson(s: String): Map<String, String> =
    (runCatching { ApiJson.json.parseToJsonElement(s) }.getOrNull() as? JsonObject)
        ?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.content?.let { k to it } }
        ?.toMap() ?: emptyMap()

// ------------------------------------------------------- model picker (HERMESCHAT_MODEL_PICKER) --

/**
 * Selezione modello + effort PER SESSIONE fatta dal selettore del composer.
 * Finisce nel body di chat/stream SOLO se valorizzata: "model"/"provider" solo
 * con un modello, "model_options" solo con un effort. Il gateway applica questi
 * campi al solo turno che li invia (verificato live 2026-12-13: senza
 * require_model_lock nulla resta persistito lato server) — per questo la
 * selezione vive qui, ri-inviata a ogni turno, e toglierla è possibile.
 *
 * effort: "" = non mandare model_options (default del modello), "none" =
 * reasoning disattivato, poi minimal/low/medium/high/xhigh (vocabolario
 * _REASONING_EFFORTS del gateway).
 */
@Serializable
data class ModelSel(
    val model: String = "",
    val provider: String = "",
    val effort: String = "",
) {
    val isEmpty: Boolean get() = model.isEmpty() && provider.isEmpty() && effort.isEmpty()
}

/** Etichetta corta per il chip del composer: l'ultima parte dell'id modello. */
fun modelShortLabel(sel: ModelSel?): String {
    if (sel == null || sel.isEmpty) return "Modello"
    val m = if (sel.model.isEmpty()) "Bot attivo" else sel.model.substringAfterLast('/')
    val e = effortLabel(sel.effort)
    return if (e.isEmpty()) m else "$m · $e"
}

fun effortLabel(effort: String): String = when (effort) {
    "" -> ""
    "none" -> "off"
    "minimal" -> "min"
    "low" -> "basso"
    "medium" -> "medio"
    "high" -> "alto"
    "xhigh" -> "molto alto"
    else -> effort
}

/** GET /api/model/options: catalogo provider/modelli del gateway per il picker. */
@Serializable
data class ModelOptionsResponse(
    val providers: List<CatalogProvider> = emptyList(),
    val model: String = "",
    val provider: String = "",
)

@Serializable
data class CatalogProvider(
    val slug: String = "",
    val name: String = "",
    val is_current: Boolean = false,
    val is_user_defined: Boolean = false,
    val authenticated: Boolean = false,
    val models: List<String> = emptyList(),
    val capabilities: Map<String, ModelCap> = emptyMap(),
    val pricing: Map<String, ModelPrice> = emptyMap(),
)

@Serializable
data class ModelCap(
    val reasoning: Boolean = false,
    val can_disable_reasoning: Boolean = false,
    val fast: Boolean = false,
)

@Serializable
data class ModelPrice(
    val input: String = "",
    val output: String = "",
    val free: Boolean = false,
)
