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

/** Telemetria live del motore mentre un run è in corso (live.tok_s reale, fase reale). */
data class LiveGen(val tokS: Double?, val phase: String?, val drafting: String?)

object EngineMetrics {

    private fun JsonObject.num(key: String): Double? =
        (this[key] as? JsonPrimitive)?.let { if (it.isString) it.content.toDoubleOrNull() else it.content.toDoubleOrNull() }

    private fun JsonObject.int(key: String): Int? = num(key)?.toInt()

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Telemetria live (null se il motore non la espone). */
    fun live(m: JsonObject): LiveGen {
        val live = m["live"] as? JsonObject
        val eng = m["engine"] as? JsonObject
        return LiveGen(
            tokS = live?.num("tok_s"),
            phase = live?.str("phase"),
            drafting = eng?.str("drafting"),
        )
    }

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
