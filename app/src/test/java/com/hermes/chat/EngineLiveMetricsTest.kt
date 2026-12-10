package com.hermes.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Telemetria live del motore REALE in servizio (exllamav3 0.1.67 su :8000). Fixture =
 * blocchi "live" catturati con probe diretto su /metrics durante un prefill reale del
 * 2026-12-10 (campione a metà lettura, con prompt_read comparso solo dopo lo stage 1).
 * Il parser deve normalizzare le stringhe di fase osservate ("reading the prompt" /
 * "thinking") e portare i numeri di prefill: il campo tok_s è null PER PROGETTO durante
 * la lettura, la velocità di lettura è in prefill_tok_s_mean.
 */
class EngineLiveMetricsTest {

    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test
    fun `real prefill sample maps phase and measured read counters`() {
        val m = obj(
            """{"live":{"state":"reading","phase":"reading the prompt","prompt_tokens":25487,
               "prompt_read":24656,"prompt_total":25487,"reused":16464,"tok_s":null,
               "prefill_tok_s_mean":2029.1,"elapsed_s":4.0,"parallel":3,"running":1}}"""
        )
        val l = EngineMetrics.live(m)
        assertEquals("prefill", l.phase)
        assertEquals(24656, l.promptRead)
        assertEquals(25487, l.promptTotal)
        assertEquals(25487, l.promptTokens)
        assertEquals(16464, l.reused)
        assertEquals(2029.1, l.prefillTokS!!, 0.001)
        assertEquals(4.0, l.phaseElapsedS!!, 0.001)
        assertNull(l.tokS) // e non va mai inventato
    }

    @Test
    fun `early prefill sample has no read counters yet`() {
        val m = obj(
            """{"live":{"state":"reading","phase":"reading the prompt","prompt_tokens":25487,
               "prompt_read":null,"prompt_total":null,"reused":16464,"tok_s":null,
               "prefill_tok_s_mean":143.5,"elapsed_s":0.3}}"""
        )
        val l = EngineMetrics.live(m)
        assertEquals("prefill", l.phase)
        assertNull(l.promptRead)
        assertEquals(25487, l.promptTokens)
        assertEquals(143.5, l.prefillTokS!!, 0.001)
    }

    @Test
    fun `decode phase maps to generating and keeps decode rate`() {
        val m = obj(
            """{"live":{"state":"generating","phase":"thinking","prompt_tokens":25487,
               "prompt_read":null,"prompt_total":null,"reused":16464,"tok_s":4.0,
               "prefill_tok_s_mean":1782.8,"elapsed_s":5.1}}"""
        )
        val l = EngineMetrics.live(m)
        assertEquals("generating", l.phase)
        assertEquals(4.0, l.tokS!!, 0.001)
    }

    @Test
    fun `idle engine yields no phase and no numbers`() {
        val m = obj("""{"live":{"state":"idle","phase":null,"prompt_tokens":null,"tok_s":null}}""")
        val l = EngineMetrics.live(m)
        assertNull(l.phase)
        assertNull(l.tokS)
        assertNull(l.prefillTokS)
    }
}
