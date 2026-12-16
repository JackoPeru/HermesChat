package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    // ---------------------------------- figli oltre il run padre + continuazione --
    // Il task in background vive sul gateway, non sul run padre: con un figlio
    // queued/running la sezione (chip + banner) resta anche dopo run.completed, e
    // l'app tiene aperta la porta alla ripresa dell'agente (active_run → attach del
    // fan-out). Regole pure in Reducer: qui si testa che non inventino nulla.

    private fun backfilled(): ChatUiState {
        var state = Reducer.apply(ChatUiState(), ev("""{"type":"run.started","run_id":"r9"}"""))
        for (e in subagentBackfillOf(ApiJson.json.parseToJsonElement(backfillJson))) {
            state = Reducer.apply(state, e)
        }
        return state
    }

    @Test
    fun `pending children survive the parent run completed`() {
        var state = backfilled()
        // sa-2-c già conclusa dal backfill; resta vivo sa-0-a (running) e sa-1-b (queued).
        state = Reducer.apply(state, ev("""{"event":"run.completed","run_id":"r9","seq":7}"""))
        assertEquals("la sezione deleghe non sparisce col run padre", 3, state.subagents.size)
        assertEquals("running", state.subagents.first { it.key == "sa-0-a" }.status)
        assertTrue(Reducer.hasPendingSubagents(state.subagents))
        // Il run è chiuso: banner/chip restano, lo stato "run in corso" no.
        assertFalse(state.running)
    }

    @Test
    fun `all children terminal removes the section`() {
        var state = backfilled()
        state = Reducer.apply(state, ev("""{"event":"subagent.complete","run_id":"r9","seq":8,
            "subagent_id":"sa-0-a","task_index":0,"task_count":2,"status":"completed","duration_seconds":12.0}"""))
        state = Reducer.apply(state, ev("""{"event":"subagent.complete","run_id":"r9","seq":9,
            "subagent_id":"sa-1-b","task_index":1,"task_count":2,"status":"completed","duration_seconds":3.0}"""))
        assertFalse("nessun figlio non terminale", Reducer.hasPendingSubagents(state.subagents))
        state = Reducer.apply(state, ev("""{"event":"run.completed","run_id":"r9","seq":10}"""))
        assertEquals(emptyList<SubagentRow>(), state.subagents)
        // Anche la regola chiamata a parte è d'accordo: nulla da mostrare.
        assertEquals(emptyList<SubagentRow>(), Reducer.subagentsOrEmpty(state.subagents))
    }

    @Test
    fun `no subagents never yields a banner nor a continuation poll`() {
        // Chat normale senza delegate_task: nemmeno un item, nemmeno un poll.
        val state = Reducer.apply(ChatUiState(), ev("""{"type":"run.started","run_id":"r1"}"""))
        assertFalse(Reducer.hasPendingSubagents(state.subagents))
        assertEquals(emptyList<SubagentRow>(), Reducer.subagentsOrEmpty(state.subagents))
        assertFalse(Reducer.shouldAttachContinuation(
            state.subagents, ActiveRunInfo("r1", "running"), streamOpen = false))
    }

    @Test
    fun `active_run with pending children and no stream is the attach door`() {
        val rows = backfilled().subagents
        val live = ActiveRunInfo("r10", "running", 1797300000.0)
        assertTrue(Reducer.shouldAttachContinuation(rows, live, streamOpen = false))
        // Stream già aperto su quella sessione: mai un secondo fan-out sullo stesso run.
        assertFalse(Reducer.shouldAttachContinuation(rows, live, streamOpen = true))
        // Figli tutti conclusi: niente poll di continuazione (la sezione è già via).
        val done = listOf(SubagentRow(key = "sa-x", taskIndex = 0, taskCount = 1, goal = "x", status = "done"))
        assertFalse(Reducer.shouldAttachContinuation(done, live, streamOpen = false))
    }

    @Test
    fun `session detail fixture decides what counts as a live run`() {
        // Fixture del dettaglio sessione (GET /api/sessions/{id}) con active_run vivo:
        // è la porta per l'attach, anche a chat appena riaperta (stato = history).
        val d = ApiJson.json.decodeFromString(
            SessionDetailResponse.serializer(),
            """{"session":{"id":"s1","active_run":{"run_id":"r10","status":"running","started_at":1797300000.0}}}""",
        )
        assertEquals("r10", Reducer.liveActiveRun(d.session!!.active_run)?.run_id)
        // Status terminativi: mai attaccarsi a un run chiuso.
        for (dead in listOf("completed", "failed", "cancelled", "interrupted", "stopped", "")) {
            val x = ApiJson.json.decodeFromString(
                SessionDetailResponse.serializer(),
                """{"session":{"id":"s1","active_run":{"run_id":"r10","status":"$dead"}}}""",
            )
            assertNull("$dead", Reducer.liveActiveRun(x.session!!.active_run))
        }
        // Run ancora vivo ma in attesa (l'utente rivede gli stati run/phase già usati).
        for (alive in listOf("queued", "running", "waiting_for_approval", "stopping")) {
            val x = ApiJson.json.decodeFromString(
                SessionDetailResponse.serializer(),
                """{"session":{"id":"s1","active_run":{"run_id":"r10","status":"$alive"}}}""",
            )
            assertEquals("$alive deve restare attaccabile", "r10", Reducer.liveActiveRun(x.session!!.active_run)?.run_id)
        }
        assertNull(Reducer.liveActiveRun(null))
    }
}
