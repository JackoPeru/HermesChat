package com.hermes.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Il parser legge SOLO contatori misurati dal motore (forma reale di /metrics). */
class EngineMetricsTest {

    private val fixture = """
    {"engine":{"model":"qwen3.8-flash-next-iq3_s","drafting":"dflash2"},
     "live":{"phase":"decode","tok_s":63.4},
     "requests":[
       {"time":100.0,"output_tokens":50,"decode_tok_s":40.0,"hit_rate":0.5,"drafts_offered":10,"drafts_accepted":5},
       {"time":300.0,"output_tokens":396,"decode_tok_s":63.4,"hit_rate":0.875,"drafts_offered":440,"drafts_accepted":259},
       {"time":200.0,"output_tokens":80,"decode_tok_s":55.0,"hit_rate":null,"drafts_offered":0,"drafts_accepted":0}
     ]}
    """.trimIndent()

    private val json get() = Json.parseToJsonElement(fixture) as JsonObject

    @Test
    fun `takes the newest request inside the run window`() {
        val gen = EngineMetrics.lastRunMetrics(json, 250.0)!!
        assertEquals(63.4, gen.tokS, 1e-6)
        assertEquals(396, gen.outTokens)
        assertEquals(0.875, gen.hitRate!!, 1e-9)
        assertEquals(440, gen.offered)
        assertEquals(259, gen.accepted)
    }

    @Test
    fun `no request in window means no numbers, never invented ones`() {
        assertNull(EngineMetrics.lastRunMetrics(json, 1_000.0))
    }

    @Test
    fun `live exposes measured tok_s phase and drafting`() {
        val live = EngineMetrics.live(json)
        assertEquals(63.4, live.tokS!!, 1e-6)
        assertEquals("decode", live.phase)
        assertEquals("dflash2", live.drafting)
    }

    @Test
    fun `engine identity comes from what the engine reports about itself`() {
        val info = EngineMetrics.engineInfo(json)!!
        assertEquals("qwen3.8-flash-next-iq3_s", info.model)
        assertEquals("dflash2", info.drafting)
    }
}
