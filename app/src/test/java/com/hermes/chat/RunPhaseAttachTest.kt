package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Run aperti su un altro device: il replay di /v1/runs/{id}/events porta il nome
 * dell'evento nel campo "event" e un seq stampigliato (backlog limitato: buchi
 * normali). Il reducer deve (a) accettare quella forma, (b) scartare i frame già
 * applicati con lo stesso seq sullo stesso run, (c) registrare la fase dichiarata
 * run.phase (prefill con token approx) e (d) leggere l'active_run del dettaglio
 * sessione. Forma verificata su api_server.py 0.6.356+ (fan-out HERMES_HUB_RUN_FANOUT_V1).
 */
class RunPhaseAttachTest {

    private fun ev(json: String) = requireNotNull(parseSseData(json)) { "parseSseData: $json" }

    @Test
    fun `attached frame parses via the event field and carries seq and phase`() {
        val e = ev("""{"event":"run.phase","phase":"prefill","prompt_tokens_approx":66000,
            "session_id":"s1","run_id":"r1","seq":3,"ts":1765000000.0}""")
        assertEquals("run.phase", e.type)
        assertEquals("prefill", e.phase)
        assertEquals(66000, e.promptTokensApprox)
        assertEquals(3L, e.seq)
    }

    @Test
    fun `terminal None frame is dropped not applied`() {
        // Il terminale del fan-out è un frame None: lo stream si chiude, non è un evento.
        assertEquals(null, parseSseData("""{"event":"None"}"""))
    }

    @Test
    fun `run phase records the declared prefill and the first delta closes it`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"r1"}"""))
        assertEquals(true, state.runEventSeen)
        state = Reducer.apply(state, ev("""{"event":"run.phase","phase":"prefill","prompt_tokens_approx":120,"run_id":"r1","seq":2}"""))
        assertEquals("prefill", state.phase)
        assertEquals(120, state.promptTokensApprox)
        // Il primo token di corpo supera la fase: la status line torna alla generazione.
        state = Reducer.apply(state, ev("""{"event":"assistant.delta","delta":"ciao","message_id":"m1","run_id":"r1","seq":9}"""))
        assertNull(state.phase)
        assertEquals(true, state.firstToken)
    }

    @Test
    fun `duplicate seq on the same run is ignored gaps are fine`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"type":"message.started","message_id":"m1","run_id":"r1","seq":5}"""))
        state = Reducer.apply(state, ev("""{"event":"assistant.delta","delta":"par","message_id":"m1","run_id":"r1","seq":7}"""))
        // Sovrapposizione di replay: stesso seq già applicato → nulla riapplicato.
        state = Reducer.apply(state, ev("""{"event":"assistant.delta","delta":"par","message_id":"m1","run_id":"r1","seq":7}"""))
        assertEquals("par", state.items.last { it.role == "assistant" }.text)
        // Buchi normali (backlog tagliato): il seq più alto passa comunque.
        state = Reducer.apply(state, ev("""{"event":"assistant.delta","delta":"te","message_id":"m1","run_id":"r1","seq":400}"""))
        assertEquals("parte", state.items.last { it.role == "assistant" }.text)
    }

    @Test
    fun `seq watermark is per run a new turn is never blocked by the old one`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"event":"assistant.delta","delta":"uno","message_id":"m1","run_id":"r1","seq":999}"""))
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"r2"}"""))
        state = Reducer.apply(state, ev("""{"event":"assistant.delta","delta":"due","message_id":"m2","run_id":"r2","seq":1}"""))
        assertEquals(2, state.items.count { it.role == "assistant" })
        assertEquals(listOf("uno", "due"), state.items.filter { it.role == "assistant" }.map { it.text })
    }

    @Test
    fun `reasoning sets its own phase flag not firstToken`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"r1"}"""))
        state = Reducer.apply(state, ev("""{"type":"message.started","message_id":"m1","run_id":"r1","seq":1}"""))
        state = Reducer.apply(state, ev("""{"type":"run.phase","phase":"prefill","prompt_tokens_approx":50,"run_id":"r1","seq":2}"""))
        state = Reducer.apply(state, ev("""{"event":"assistant.reasoning","delta":"penso","message_id":"m1","run_id":"r1","seq":3}"""))
        assertEquals(true, state.reasoningSeen)
        assertEquals(false, state.firstToken) // il corpo non è ancora iniziato
        assertNull(state.phase) // il pensiero supera il prefill
    }

    @Test
    fun `tool started marks the active tool completed removes it`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"r1"}"""))
        state = Reducer.apply(state, ev("""{"event":"tool.started","tool_name":"terminal","run_id":"r1","seq":1}"""))
        assertEquals("terminal", state.activeTool)
        state = Reducer.apply(state, ev("""{"event":"tool.completed","tool_name":"terminal","run_id":"r1","seq":2}"""))
        assertNull(state.activeTool)
    }

    @Test
    fun `session detail exposes the active run to the second device`() {
        // Forma reale di GET /api/sessions/{id} (payload della sessione con active_run annidato).
        val raw = """{"object":"hermes.session","session":{"id":"s1","title":"t","message_count":3,
            "started_at":1.0,"active_run":{"run_id":"run_1","status":"running","started_at":2.0}}}"""
        val d = ApiJson.json.decodeFromString(SessionDetailResponse.serializer(), raw)
        assertEquals("run_1", d.session?.active_run?.run_id)
        assertEquals("running", d.session?.active_run?.status)
        // Senza run vivo il campo è semplicemente assente: null, non crash.
        val plain = ApiJson.json.decodeFromString(SessionDetailResponse.serializer(),
            """{"object":"hermes.session","session":{"id":"s2","started_at":1.0}}""")
        assertNull(plain.session?.active_run)
    }
}
