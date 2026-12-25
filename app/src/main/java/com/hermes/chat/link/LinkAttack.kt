package com.hermes.chat.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import java.security.SecureRandom

/**
 * Modalità Attacco lato telefono: il telefono è solo CONTROLLER. Le run
 * (scan_ports / http_probe / decode) girano sul gateway (attack_runs.py), qui
 * arrivano solo pagine di righe JSONL da mostrare.
 *
 * Tutto in questo file è PURO (nessuna dipendenza Android): è il punto dove la
 * semantica del contratto attack_run — risposta HTTP aggregata + frame WS
 * `attack.partial`/`attack.completed` — viene interpretata, ed è testata nel
 * source set unit test con fixture in-file, mai chiamate live.
 *
 * Regola di onestà che governa tutto qui sotto: un dato che non arriva dal
 * gateway non esiste. run_id sconosciuto ⇒ riga "run non correlata", non una
 * card inventata; durata assente ⇒ null, non zero.
 */
data class LinkAttackResult(
    val runId: String,
    val kind: String,
    val target: String,
    /** epoch ms in cui LA run è partita (locale: il gateway non dichiara un start_ts). */
    val startTs: Long,
    /** Righe grezze del payload `lines` del gateway: mai rielaborate qui. */
    val lines: List<JsonElement> = emptyList(),
    val truncated: Boolean = false,
    /** Presente solo se il gateway lo invia (la versione attuale lo omette). */
    val durationMs: Long? = null,
    /** Errore attestato dal gateway o dal transport (timeout incluso). */
    val error: String? = null,
    /** True quando la run è conclusa (HTTP risposto o attack.completed arrivato). */
    val finished: Boolean = false,
    /** True quando l'utente ha premuto EMERGENCY STOP mentre era in corso. */
    val interrupted: Boolean = false,
    /** `seq` dei frame attack.partial già applicati: serve SOLO a deduplicare. */
    val appliedSeqs: List<Long> = emptyList(),
) {
    /** Indicatore UI "in esecuzione…": card aperta, senza esito. */
    val isRunning: Boolean get() = !finished && error == null && !interrupted
}

// Limiti dichiarati (il cap righe rispecchia MAX_LINES del gateway).
const val ATTACK_MAX_RUNS = 50
const val ATTACK_MAX_LINES = 200
/** Concorrenza batch: run HTTP indipendenti, 3 alla volta. */
const val ATTACK_MAX_CONCURRENCY = 3
/** Budget della cronologia persistita: oltre, si tengono solo i run più recenti. */
const val ATTACK_HISTORY_MAX_CHARS = 200_000

/** Kind accettati dal gateway (attack_runs.KINDS). */
val ATTACK_KINDS: Set<String> = setOf("scan_ports", "http_probe", "decode")
/** Format del decoder `decode` (attack_runs.decode). */
val ATTACK_DECODE_FMTS: Set<String> = setOf("auto", "jwt", "base64", "hex", "rot13")

/**
 * Stesse espressioni del gateway (attack_runs.py:29-30): la validazione locale
 * serve a non far partire run che il gateway respingerebbe con 400, non a
 * sostituire l'enforcement lato server.
 */
internal val ATTACK_TARGET_RE = Regex("""^[A-Za-z0-9._\-\[\]:]+$""")
internal val ATTACK_URL_RE = Regex("""^https?://[^/?#@:]+(:\d{1,5})?(/[^?#]*)?(\?[^#]*)?$""")
internal val ATTACK_PORTS_RE = Regex("""^[0-9,\-]{1,64}$""")
/** run_id conforme al pattern id HLK (Hlk.ID_RE). */
internal val ATTACK_RUN_ID_RE = Regex("""^[A-Za-z0-9._:-]{1,128}$""")

/**
 * Ritorna null se la richiesta è ammissibile, altrimenti il MOTIVO in italiano
 * (va nel banner, non in una card). Identi criteri del gateway: target nudo per
 * scan, URL senza credenziali per probe, value non vuoto ≤16 KiB per decode.
 */
internal fun validateAttackRequest(
    kind: String,
    target: String,
    args: Map<String, String>,
): String? {
    if (kind !in ATTACK_KINDS) return "kind sconosciuto: $kind (validi: ${ATTACK_KINDS.joinToString(", ")})"
    if (target.isBlank()) return "il target è vuoto"
    when (kind) {
        "scan_ports" -> {
            if (target.length > 255 || !ATTACK_TARGET_RE.matches(target)) {
                return "per scan_ports il target deve essere un host o un IP nudo (no URL, no spazi)"
            }
            val ports = args["ports"]?.takeIf { it.isNotBlank() } ?: "-"
            if (!ATTACK_PORTS_RE.matches(ports)) return "spec porte non valida: usa numeri, virgole e range (es. 22-80,443)"
        }
        "http_probe" -> {
            if (target.length > 2048 || !ATTACK_URL_RE.matches(target)) {
                return "per http_probe serve un URL http(s) senza credenziali e senza query complessa"
            }
        }
        "decode" -> {
            if (target.length > 16 * 1024) return "il valore da decodificare supera 16 KiB"
            val fmt = args["fmt"]?.takeIf { it.isNotBlank() } ?: "auto"
            if (fmt !in ATTACK_DECODE_FMTS) return "fmt sconosciuto: $fmt (validi: ${ATTACK_DECODE_FMTS.joinToString(", ")})"
        }
    }
    return null
}

/** run_id generato dal client: conforme a [A-Za-z0-9._:-]{1,128}, correlazione locale. */
internal fun newAttackRunId(): String {
    val bytes = ByteArray(8)
    SecureRandom().nextBytes(bytes)
    return "ar-" + bytes.joinToString("") { "%02x".format(it) }
}

/**
 * profile_id per il `profile_grant` sul transport: quando la richiesta parte dal
 * telefono il gateway non genera lui l'id (parse_profile_grant lo chiede), quindi
 * lo generiamo qui nello stesso pattern HLK degli id. La route REST continua a
 * ricevere un id dal gateway: due percorsi, stessa validazione.
 */
internal fun newProfileId(): String {
    val bytes = ByteArray(6)
    SecureRandom().nextBytes(bytes)
    return "ap-" + bytes.joinToString("") { "%02x".format(it) }
}

internal fun JsonObject.fieldOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * Parsing PURA della risposta aggregata (e del payload di attack.completed):
 * `{ok, run_id, kind, target, lines[], truncated, duration_ms?}` oppure
 * `{error:{code,message}}` (errore del gateway). `duration_ms` è opzionale per
 * contratto: assente ⇒ null, mai 0.
 *
 * `runId`/`startTs` restano quelli del client: sono l'ancora di correlazione,
 * il gateway si limita a ripetere il run_id che gli abbiamo dato.
 */
internal fun parseAttackResult(
    payload: JsonObject,
    runId: String,
    kind: String,
    target: String,
    startTs: Long,
): LinkAttackResult {
    val error = gatewayErrorOrNull(payload)
    val incoming = (payload["lines"] as? JsonArray)?.toList() ?: emptyList()
    val (capped, overflowed) = capLines(emptyList(), incoming)
    val declaredTruncated = (payload["truncated"] as? JsonPrimitive)?.booleanOrNull == true
    return LinkAttackResult(
        runId = runId,
        kind = payload.fieldOrNull("kind") ?: kind,
        target = payload.fieldOrNull("target") ?: target,
        startTs = startTs,
        lines = capped,
        truncated = declaredTruncated || overflowed,
        durationMs = (payload["duration_ms"] as? JsonPrimitive)?.longOrNull,
        error = error,
        finished = true,
    )
}

/** Errore attestato dal payload, o null se la risposta è ok. */
private fun gatewayErrorOrNull(payload: JsonObject): String? {
    when (val e = payload["error"]) {
        is JsonObject -> {
            val code = e.fieldOrNull("code")
            val message = e.fieldOrNull("message") ?: "errore del gateway"
            return if (code != null) "$code: $message" else message
        }
        is JsonPrimitive -> if (e.isString) return e.content
        null -> Unit
        else -> return "errore non interpretabile dal gateway"
    }
    val ok = payload["ok"] as? JsonPrimitive
    if (ok != null && ok.booleanOrNull == false) return "risposta non ok dal gateway"
    return null
}

/** Cap di 200 righe per run: se ne tagliamo, lo dichiariamo con truncated. */
private fun capLines(existing: List<JsonElement>, incoming: List<JsonElement>): Pair<List<JsonElement>, Boolean> {
    val merged = existing + incoming
    if (merged.size <= ATTACK_MAX_LINES) return merged to false
    return merged.take(ATTACK_MAX_LINES) to true
}

/**
 * Frame `attack.partial` → `{run_id, seq, lines[]}` progressivo.
 *
 * Ritorna la nuova lista (cap 50 run, più recenti) e se il run_id era noto:
 * `false` è il caso "run non correlata", dove il chiamante DEVE mostrare una
 * riga e non può aggiungere dati. Dedup per `seq`: un frame ripetuto non duplica
 * le righe; una consegna fuori ordine è applicata comunque (l'ordine di arrivo è
 * quello mostrato, dichiarato). Una run già conclusa non viene riaperta.
 */
internal fun mergeAttackPartial(
    runs: List<LinkAttackResult>,
    runId: String?,
    seq: Long?,
    lines: List<JsonElement>,
): Pair<List<LinkAttackResult>, Boolean> {
    val existing = runId?.let { id -> runs.firstOrNull { it.runId == id } }
    if (existing == null) return runs to false
    if (existing.finished || existing.interrupted) return runs to true
    if (seq != null && existing.appliedSeqs.contains(seq)) return runs to true
    val (capped, overflowed) = capLines(existing.lines, lines)
    val updated = existing.copy(
        lines = capped,
        truncated = existing.truncated || overflowed,
        appliedSeqs = if (seq != null) existing.appliedSeqs + seq else existing.appliedSeqs,
    )
    return upsertRun(runs, updated) to true
}

/**
 * Esito finale (HTTP aggregato o `attack.completed`): la run si chiude con le
 * righe del payload finale, che sono la pagina completa e quindi sostituiscono
 * quelle parziali. `duration_ms` arriva qui, quando c'è.
 */
internal fun mergeAttackCompleted(
    runs: List<LinkAttackResult>,
    completed: LinkAttackResult,
): List<LinkAttackResult> {
    val existing = runs.firstOrNull { it.runId == completed.runId } ?: return upsertRun(runs, completed)
    return upsertRun(
        runs,
        existing.copy(
            kind = completed.kind.takeIf { it.isNotBlank() } ?: existing.kind,
            target = completed.target.ifBlank { existing.target },
            lines = completed.lines.ifEmpty { existing.lines },
            truncated = completed.truncated || existing.truncated,
            durationMs = completed.durationMs ?: existing.durationMs,
            error = completed.error ?: existing.error,
            finished = true,
            appliedSeqs = existing.appliedSeqs,
        ),
    )
}

/** Sostituisce per runId (mai append dupplicato) e taglia ai [ATTACK_MAX_RUNS] più recenti. */
internal fun upsertRun(runs: List<LinkAttackResult>, run: LinkAttackResult): List<LinkAttackResult> {
    val kept = runs.filterNot { it.runId == run.runId } + run
    return kept.takeLast(ATTACK_MAX_RUNS)
}

/**
 * Cronologia persistita (SharedPreferences "link_attack_history"): JSON compatto
 * degli ultimi [ATTACK_MAX_RUNS] run, dal più recente al più vecchio, finché
 * sta in [ATTACK_HISTORY_MAX_CHARS] caratteri.
 *
 * Limite onesto: oltre il budget cadono i run MENO recenti (i più vecchi), non
 * le righe dei run tenuti — una card mezza piena sarebbe un dato falso. Dopo un
 * wipe dell'app la cronologia riparte vuota: non è un backup, è una sessione
 * lunga di lavoro.
 */
internal fun encodeAttackHistory(
    runs: List<LinkAttackResult>,
    maxChars: Int = ATTACK_HISTORY_MAX_CHARS,
): String {
    val newestFirst = runs.asReversed()
    val parts = ArrayList<JsonElement>()
    var size = 2 // "[]"
    for (r in newestFirst) {
        val obj = runToJson(r)
        size += obj.toString().length + if (parts.isEmpty()) 0 else 1
        if (size > maxChars) break
        parts += obj
    }
    return JsonArray(parts.reversed()).toString()
}

internal fun decodeAttackHistory(raw: String): List<LinkAttackResult> {
    if (raw.isBlank()) return emptyList()
    val parsed = runCatching { Json { ignoreUnknownKeys = true }.parseToJsonElement(raw) }.getOrNull()
    val arr = parsed as? JsonArray ?: return emptyList()
    return arr.mapNotNull { e -> jsonToRun(e as? JsonObject ?: return@mapNotNull null) }
}

private fun runToJson(r: LinkAttackResult): JsonObject = buildJsonObject {
    put("run_id", JsonPrimitive(r.runId))
    put("kind", JsonPrimitive(r.kind))
    put("target", JsonPrimitive(r.target))
    put("start_ts", JsonPrimitive(r.startTs))
    put("lines", buildJsonArray { r.lines.forEach { add(it) } })
    put("truncated", JsonPrimitive(r.truncated))
    r.durationMs?.let { put("duration_ms", JsonPrimitive(it)) }
    r.error?.let { put("error", JsonPrimitive(it)) }
    put("finished", JsonPrimitive(r.finished))
    put("interrupted", JsonPrimitive(r.interrupted))
    put("applied_seqs", buildJsonArray { r.appliedSeqs.forEach { add(JsonPrimitive(it)) } })
}

private fun jsonToRun(o: JsonObject): LinkAttackResult? {
    val runId = o.fieldOrNull("run_id") ?: return null
    if (!ATTACK_RUN_ID_RE.matches(runId)) return null
    return LinkAttackResult(
        runId = runId,
        kind = o.fieldOrNull("kind") ?: "unknown",
        target = o.fieldOrNull("target") ?: "",
        startTs = (o["start_ts"] as? JsonPrimitive)?.longOrNull ?: 0L,
        lines = (o["lines"] as? JsonArray)?.toList() ?: emptyList(),
        truncated = (o["truncated"] as? JsonPrimitive)?.booleanOrNull == true,
        durationMs = (o["duration_ms"] as? JsonPrimitive)?.longOrNull,
        error = o.fieldOrNull("error"),
        finished = (o["finished"] as? JsonPrimitive)?.booleanOrNull ?: true,
        interrupted = (o["interrupted"] as? JsonPrimitive)?.booleanOrNull == true,
        appliedSeqs = (o["applied_seqs"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.longOrNull } ?: emptyList(),
    )
}

/**
 * Scope da ri-portare nel renew: vengono dallo STATO (i profili che il gateway
 * ha attestato su questa sessione), mai da una cache interna del repository —
 * era lì il bug: renew con scope vuoti ⇒ il profilo non copriva più le op ⇒
 * secondo grant con doppio consenso.
 */
internal fun scopesForRenew(
    profiles: List<LinkActiveProfile>,
    profileId: String,
    fallback: List<String>,
): List<String> = profiles.firstOrNull { it.id == profileId }?.scopes?.takeIf { it.isNotEmpty() } ?: fallback
