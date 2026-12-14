package com.hermes.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Contatori di generazione MISURATI dal motore di inference (TabbyAPI/exllamav3 via
 * /v1/engine/metrics). Qui non si stima nulla: i valori esistono solo se il motore
 * li ha davvero prodotti; altrimenti ritorno null e l'UI non mostra numeri.
 */
data class MsgGen(
    val tokS: Double, // decode_tok_s del motore
    val outTokens: Int,
    val hitRate: Double? = null, // acceptance rate drafts_accepted/drafts_offered
    val offered: Int = 0,
    val accepted: Int = 0,
)

/** Telemetria live del motore mentre un run è in corso (contatori reali del blocco live). */
data class LiveGen(
    val tokS: Double?,
    /** Fase normalizzata: "prefill" | "generating" | raw sconosciuto | null. */
    val phase: String?,
    val drafting: String?,
    val promptRead: Int?,
    val promptTotal: Int?,
    /** Velocità di prefill MISURATA dal motore (live.prefill_tok_s_mean): si aggiorna
     * durante la lettura, non è una media storica. */
    val prefillTokS: Double? = null,
    /** Token totali del prompt corrente (live.prompt_tokens): conteggio reale del motore. */
    val promptTokens: Int? = null,
    /** Token di prompt già in cache KV (live.reused): explains why prefill is fast. */
    val reused: Int? = null,
    /** Secondi nel fase corrente, misurati dal motore (live.elapsed_s). */
    val phaseElapsedS: Double? = null,
)

/** What the inference engine reports about itself: the real model serving requests. */
data class EngineInfo(val model: String, val drafting: String?)

/** Un job di generazione media ACTIVE sul GPU manager (dal job store, non stimato). */
data class GenJob(val kind: String, val status: String, val progress: Double)

/**
 * Stati con cui un job media sta ancora producendo: finché ce n'è uno il turno NON è
 * "silenzioso" (il server sta lavorando, il file arriverà da solo) e il canvas resta.
 */
val GEN_ACTIVE_STATUSES = setOf("queued", "running", "pending", "starting", "preparing", "retrying")

/** Motore come lo vede il feed attività (GET /api/activity → "engine"): stessi campi
 *  `live` del /metrics, letti con la STESSA normalizzazione della telemetria chat. */
data class ActivityEngine(
    val state: String?,
    /** Fase normalizzata: "prefill" | "generating" | raw sconosciuto | null. */
    val phase: String?,
    val parallel: Int?,
    val running: Int?,
    val promptRead: Int?,
    val promptTotal: Int?,
    val prefillTokS: Double?,
    val tokS: Double?,
    val elapsedS: Double?,
)

object EngineMetrics {

    private fun JsonObject.num(key: String): Double? =
        (this[key] as? JsonPrimitive)?.let { if (it.isString) it.content.toDoubleOrNull() else it.content.toDoubleOrNull() }

    private fun JsonObject.int(key: String): Int? = num(key)?.toInt()

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /**
     * Fase del motore: stringhe OBSERVATE sul motore reale (exllamav3 0.1.67, probe live
     * del 2026-12-10): "reading the prompt" durante il prefill, "thinking" in decodifica.
     * Unica fonte dell'etichetta per chat E attività: normalizzare in due punti diversi
     * vorrebbe dire due schermature che si contraddicono.
     */
    private fun normalizePhase(raw: String?): String? = when {
        raw == null -> null
        raw.contains("prompt") || raw.contains("reading") -> "prefill"
        raw.contains("thinking") || raw.contains("generating") -> "generating"
        else -> raw
    }

    /** Telemetria live (null se il motore non la espone). */
    fun live(m: JsonObject): LiveGen {
        val live = m["live"] as? JsonObject
        val eng = m["engine"] as? JsonObject
        // Note dal probe: tok_s è null DURANTE il prefill (la velocità di lettura è in
        // prefill_tok_s_mean), prompt_read/total compaiono solo a pipeline partita
        // (prefill a 2 stage), prompt_tokens e reused sono presenti da subito.
        return LiveGen(
            tokS = live?.num("tok_s"),
            phase = normalizePhase(live?.str("phase")),
            drafting = eng?.str("drafting"),
            promptRead = live?.int("prompt_read"),
            promptTotal = live?.int("prompt_total"),
            prefillTokS = live?.num("prefill_tok_s_mean"),
            promptTokens = live?.int("prompt_tokens"),
            reused = live?.int("reused"),
            phaseElapsedS = live?.num("elapsed_s"),
        )
    }

    /**
     * Blocco "engine" del feed attività: è già l'oggetto `live` filtrato dal gateway
     * (state/phase/parallel/running/prompt_read/prompt_total/prefill_tok_s_mean/tok_s/
     * elapsed_s), non annidato. Vuoto o assente → null: la schermata non disegna la
     * sezione, e nessun numero viene inventato.
     */
    fun activityEngine(engine: JsonObject?): ActivityEngine? {
        val live = engine ?: return null
        if (live.isEmpty()) return null
        return ActivityEngine(
            state = live.str("state"),
            phase = normalizePhase(live.str("phase")),
            parallel = live.int("parallel"),
            running = live.int("running"),
            promptRead = live.int("prompt_read"),
            promptTotal = live.int("prompt_total"),
            prefillTokS = live.num("prefill_tok_s_mean"),
            tokS = live.num("tok_s"),
            elapsedS = live.num("elapsed_s"),
        )
    }

    /** L'identità che il MOTORE riporta di sé: il modello davvero in servizio (mai etichette). */
    fun engineInfo(m: JsonObject): EngineInfo? {
        val eng = m["engine"] as? JsonObject ?: return null
        val model = eng.str("model") ?: return null
        return EngineInfo(model = model, drafting = eng.str("drafting"))
    }

    /** Job di generazione attivi (canvas con %): il gateway filtra già solo queued/running. */
    fun genJobs(m: JsonObject): List<GenJob> =
        (m["jobs"] as? JsonArray)?.filterIsInstance<JsonObject>()?.map {
            GenJob(
                kind = it.str("kind") ?: "image",
                status = it.str("status") ?: "queued",
                progress = (it.num("progress") ?: 0.0).coerceIn(0.0, 1.0),
            )
        } ?: emptyList()

    /**
     * Metriche della chiamata che ha prodotto l'ultima risposta del run: l'entry più
     * recente del log motore con time >= inizio run. Se il motore non ha log o la
     * finestra è vuota → null (nessun numero inventato).
     */
    fun lastRunMetrics(m: JsonObject, sinceEpochSec: Double): MsgGen? {
        val reqs = (m["requests"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: return null
        val last = reqs.filter { (it.num("time") ?: 0.0) >= sinceEpochSec - 2 }
            .maxByOrNull { it.num("time") ?: 0.0 } ?: return null
        val tokS = last.num("decode_tok_s") ?: return null
        return MsgGen(
            tokS = tokS,
            outTokens = last.int("output_tokens") ?: 0,
            hitRate = last.num("hit_rate"),
            offered = last.int("drafts_offered") ?: 0,
            accepted = last.int("drafts_accepted") ?: 0,
        )
    }
}
