package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pannello deleghe: il run stream porta subagent.spawn_requested / .start /
 * .complete (forma verificata su api_server_runs._make_run_event_callback +
 * _SUBAGENT_EVENT_KEYS; task_index è 0-based). Il reducer costruisce una riga
 * per figlio con la chiave dichiarata (subagent_id) e la macchina a stati
 * queued → running → done/failed. I gateway più vecchi inviano solo
 * start/complete: la riga nasce direttamente come running, mai "queued"
 * inventata.
 */
class SubagentPanelTest {

    private fun ev(json: String) = requireNotNull(parseSseData(json)) { "parseSseData: $json" }

    @Test
    fun `spawn_requested frame parses goal and task ordinals`() {
        val e = ev("""{"event":"subagent.spawn_requested","run_id":"r1","seq":3,
            "preview":"Esegui un benchmark A/B","goal":"Esegui un benchmark A/B",
            "subagent_id":"sa-0-a1b2c3d4","task_index":0,"task_count":2,"depth":1}""")
        assertEquals("subagent.spawn_requested", e.type)
        assertNotNull(e.sub)
        assertEquals("sa-0-a1b2c3d4", e.sub!!.id)
        assertEquals("Esegui un benchmark A/B", e.sub!!.goal)
        assertEquals(0, e.sub!!.taskIndex)
        assertEquals(2, e.sub!!.taskCount)
    }

    @Test
    fun `lifecycle queued then running then done with declared duration`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"r1"}"""))
        state = Reducer.apply(state, ev("""{"event":"subagent.spawn_requested","run_id":"r1","seq":1,
            "goal":"tuning A","subagent_id":"sa-0-aa","task_index":0,"task_count":2}"""))
        state = Reducer.apply(state, ev("""{"event":"subagent.spawn_requested","run_id":"r1","seq":2,
            "goal":"tuning B","subagent_id":"sa-1-bb","task_index":1,"task_count":2}"""))
        assertEquals(listOf("queued", "queued"), state.subagents.map { it.status })

        state = Reducer.apply(state, ev("""{"event":"subagent.start","run_id":"r1","seq":3,
            "goal":"tuning A","subagent_id":"sa-0-aa","task_index":0,"task_count":2}"""))
        val a = state.subagents.first { it.key == "sa-0-aa" }
        assertEquals("running", a.status)
        assertTrue("cronometro live dichiarato", a.startedTs > 0L)
        // Il secondo figlio non è partito: resta in coda (il "Queued" del desktop).
        assertEquals("queued", state.subagents.first { it.key == "sa-1-bb" }.status)

        state = Reducer.apply(state, ev("""{"event":"subagent.complete","run_id":"r1","seq":4,
            "subagent_id":"sa-0-aa","task_index":0,"task_count":2,"status":"completed",
            "summary":"nessun OOM, -31m22s","duration_seconds":202.4}"""))
        val done = state.subagents.first { it.key == "sa-0-aa" }
        assertEquals("done", done.status)
        assertEquals(202.4, done.durationS!!, 0.001)
        assertEquals("nessun OOM, -31m22s", done.summary)
    }

    @Test
    fun `old gateway without spawn_requested starts the row at running`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"r1"}"""))
        state = Reducer.apply(state, ev("""{"event":"subagent.start","run_id":"r1","seq":1,
            "goal":"figlio senza coda","subagent_id":"sa-0-cc","task_index":0,"task_count":1}"""))
        assertEquals(1, state.subagents.size)
        assertEquals("running", state.subagents.single().status)
    }

    @Test
    fun `replayed spawn after start never downgrades the row`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"event":"subagent.start","run_id":"r1","seq":2,
            "goal":"x","subagent_id":"sa-0-dd","task_index":0,"task_count":1}"""))
        // Replay con seq più alto ma frame vecchio (successione reale del backlog).
        state = Reducer.apply(state, ev("""{"event":"subagent.spawn_requested","run_id":"r1","seq":9,
            "goal":"x","subagent_id":"sa-0-dd","task_index":0,"task_count":1}"""))
        assertEquals("running", state.subagents.single().status)
    }

    @Test
    fun `declared failed status lands on the row and terminal clears the panel`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"r1"}"""))
        state = Reducer.apply(state, ev("""{"event":"subagent.spawn_requested","run_id":"r1","seq":1,
            "goal":"y","subagent_id":"sa-0-ee","task_index":0,"task_count":1}"""))
        state = Reducer.apply(state, ev("""{"event":"subagent.complete","run_id":"r1","seq":2,
            "subagent_id":"sa-0-ee","task_index":0,"task_count":1,"status":"failed"}"""))
        assertEquals("failed", state.subagents.single().status)
        state = Reducer.apply(state, ev("""{"event":"run.completed","run_id":"r1","seq":3}"""))
        assertEquals(emptyList<SubagentRow>(), state.subagents)
    }

    @Test
    fun `missing subagent_id falls back to the task index key`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"event":"subagent.start","run_id":"r1","seq":1,
            "goal":"z","task_index":3,"task_count":4}"""))
        state = Reducer.apply(state, ev("""{"event":"subagent.complete","run_id":"r1","seq":2,
            "task_index":3,"task_count":4,"duration_seconds":9.0}"""))
        val row = state.subagents.single()
        assertEquals("task-3", row.key)
        assertEquals("done", row.status)
    }

    @Test
    fun `new run clears rows from the previous turn`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"event":"subagent.spawn_requested","run_id":"r1","seq":1,
            "goal":"vecchio","subagent_id":"sa-0-ff","task_index":0,"task_count":1}"""))
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"r2"}"""))
        assertNull("turno nuovo: pannello vuoto", state.subagents.firstOrNull())
    }

    @Test
    fun `duration labels are compact`() {
        assertEquals("49s", Reducer.formatDuration(49))
        assertEquals("3m22s", Reducer.formatDuration(202))
        assertEquals("1h04m", Reducer.formatDuration(3845))
    }

    // ------------------------------------------------------------- backfill --
    // GET /v1/runs/{id}/subagents (tabella run_subagents) semina lo stato già
    // dichiarato: aprire una chat con run attivo deve mostrare le righe anche se
    // i frame originali sono fuori dal backlog del replay.

    private val backfillJson = """{"run_id":"r9","subagents":[
        {"subagent_id":"sa-0-a","task_index":0,"task_count":2,"goal":"tuning A","status":"running",
         "started_at":1797300000.5,"ended_at":null,"duration_s":null,"summary":"","updated_at":1797300100.0},
        {"subagent_id":"sa-1-b","task_index":1,"task_count":2,"goal":"tuning B","status":"queued"},
        {"subagent_id":"sa-2-c","task_index":2,"task_count":3,"goal":"valida","status":"completed",
         "started_at":1797300000.0,"ended_at":1797300043.5,"duration_s":42.5,"summary":"ok","updated_at":1797300043.5}
    ]}"""

    @Test
    fun `backfill rows become rows with declared state and declared start`() {
        val events = subagentBackfillOf(ApiJson.json.parseToJsonElement(backfillJson))
        assertEquals(3, events.size)
        var state = Reducer.apply(ChatUiState(), ev("""{"type":"run.started","run_id":"r9"}"""))
        for (e in events) state = Reducer.apply(state, e)
        val running = state.subagents.first { it.key == "sa-0-a" }
        assertEquals("running", running.status)
        assertEquals("l orologio dichiarato dal server, non quello del seed",
            1797300000500L, running.startedTs)
        assertEquals("queued", state.subagents.first { it.key == "sa-1-b" }.status)
        val done = state.subagents.first { it.key == "sa-2-c" }
        assertEquals("done", done.status)
        assertEquals(42.5, done.durationS!!, 0.001)
        assertEquals("ok", done.summary)
    }

    @Test
    fun `replay run started of the same run keeps backfilled rows`() {
        var state = Reducer.apply(ChatUiState(), ev("""{"type":"run.started","run_id":"r9"}"""))
        for (e in subagentBackfillOf(ApiJson.json.parseToJsonElement(backfillJson))) {
            state = Reducer.apply(state, e)
        }
        // Il replay attaccato riporta il run.started del run stesso: non deve
        // cancellare le righe appena seminate.
        state = Reducer.apply(state, ev("""{"event":"run.started","run_id":"r9","seq":1}"""))
        assertEquals(3, state.subagents.size)
    }

    @Test
    fun `stale replay start cannot downgrade a backfilled done row`() {
        var state = Reducer.apply(ChatUiState(), ev("""{"type":"run.started","run_id":"r9"}"""))
        for (e in subagentBackfillOf(ApiJson.json.parseToJsonElement(backfillJson))) {
            state = Reducer.apply(state, e)
        }
        // Il backlog può ancora portare il subagent.start di sa-2-c: arriva dopo,
        // la riga resta done.
        state = Reducer.apply(state, ev("""{"event":"subagent.start","run_id":"r9","seq":4,
            "goal":"valida","subagent_id":"sa-2-c","task_index":2,"task_count":3}"""))
        val done = state.subagents.first { it.key == "sa-2-c" }
        assertEquals("done", done.status)
        // E un frame replay di spawn_requested non riapre una coda conclusa.
        state = Reducer.apply(state, ev("""{"event":"subagent.spawn_requested","run_id":"r9","seq":5,
            "goal":"valida","subagent_id":"sa-2-c","task_index":2,"task_count":3}"""))
        assertEquals("done", state.subagents.first { it.key == "sa-2-c" }.status)
    }

    @Test
    fun `backfill on a gateway without the route is an empty list`() {
        // Corpi malformati/assenti: il parser non inventa nulla.
        assertTrue(subagentBackfillOf(ApiJson.json.parseToJsonElement("""{"subagents":[]}""")).isEmpty())
        assertTrue(subagentBackfillOf(ApiJson.json.parseToJsonElement("""{}""")).isEmpty())
        assertTrue(subagentBackfillOf(ApiJson.json.parseToJsonElement("""{"subagents":[{"status":"running"}]}""")).isEmpty())
    }
}
