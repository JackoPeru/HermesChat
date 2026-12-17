package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Il reducer deve chiudere il giro su una trace SSE REALE del gateway
 * (catturata 2026-12-03 da /api/sessions/{id}/chat/stream, messaggio "PONG").
 */
class StreamReducerTest {

    private fun loadStream(): List<Pair<String, String>> {
        val raw = requireNotNull(javaClass.classLoader?.getResourceAsStream("stream_ping.sse"))
            .reader().readText()
        return raw.split("\n\n").mapNotNull { block ->
            var event: String? = null
            var data: String? = null
            for (line in block.lineSequence()) {
                if (line.startsWith("event: ")) event = line.removePrefix("event: ").trim()
                if (line.startsWith("data: ")) data = line.removePrefix("data: ").trim()
            }
            if (event != null && data != null) event to data else null
        }
    }

    @Test
    fun `replay real ping stream yields complete PONG answer`() {
        var state = ChatUiState()
        val events = loadStream().mapNotNull { (_, data) -> parseSseData(data) }
        assertTrue("nessun evento parsato", events.isNotEmpty())
        for (ev in events) state = Reducer.apply(state, ev)

        assertFalse("run deve chiudersi", state.running)
        val assistant = state.items.last { it.role == "assistant" }
        assertEquals("PONG", assistant.text)
        assertEquals("done", assistant.state)
        assertEquals("id reale da message.started annidato", "msg_1332fbfd8d354e67b060de997ed7ea76", assistant.id)
        assertEquals("run_id catturato", "run_82eee5a8d154449e9e95031024919195", state.runId)
    }

    @Test
    fun `duplicate message start without seq yields exactly one assistant row`() {
        // Il canale /chat/stream non ha seq: l'unica difesa contro un replay è la
        // guardia di dedup su message_id nel reducer. Senza, la LazyColumn vede
        // due item con la stessa chiave e crasha.
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "run.started", runId = "r1"))
        repeat(2) { state = Reducer.apply(state, StreamEvent(type = "message.started", messageId = "m1")) }
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "ciao", messageId = "m1"))
        val assistants = state.items.filter { it.role == "assistant" }
        assertEquals(1, assistants.size)
        assertEquals("ciao", assistants.first().text)
    }

    @Test
    fun `real message start with nested message id parses the id`() {
        // Il gateway (catturato in stream_ping.sse) mette l'id in message.id, non
        // in message_id: senza il fallback l'evento è un no-op sul traffico reale.
        val ev = parseSseData("{\"type\":\"message.started\",\"message\":{\"id\":\"msg_nested_1\",\"role\":\"assistant\"},\"run_id\":\"r1\"}")
        assertEquals("msg_nested_1", ev?.messageId)
    }

    @Test
    fun `tool events become rows and failures are marked`() {
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "run.started", runId = "r1"))
        state = Reducer.apply(state, StreamEvent(type = "message.started", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "tool.started", toolName = "terminal", preview = "ls -la"))
        state = Reducer.apply(state, StreamEvent(type = "tool.progress", preview = "3 file"))
        state = Reducer.apply(state, StreamEvent(type = "tool.failed"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "fatto", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "run.completed"))

        val tool = state.items.first { it.role == "tool" }
        assertEquals("terminal · ls -la · 3 file", tool.text)
        assertEquals("failed", tool.state)
        assertEquals("fatto", state.items.first { it.role == "assistant" }.text)
    }

    @Test
    fun `user attachments stay visible and history extracts images`() {
        var state = ChatUiState()
        state = Reducer.appendUser(state, "guarda questa foto", listOf("data:image/jpeg;base64,AAA"))
        val sent = state.items.last()
        assertEquals(listOf("data:image/jpeg;base64,AAA"), sent.attachments)
        assertTrue("appendUser deve marcare il run attivo", state.running)

        val content = kotlinx.serialization.json.Json.parseToJsonElement(
            """[{"type":"text","text":"guarda"},{"type":"image_url","image_url":{"url":"https://x/f.png"}}]""",
        )
        val items = Reducer.historyItems(listOf(MsgRow(id = 7, role = "user", content = content)))
        assertEquals(1, items.size)
        assertEquals("guarda", items.first().text)
        assertEquals(listOf("https://x/f.png"), items.first().attachments)
    }

    @Test
    fun `commentary is kept separate from the answer`() {
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "assistant.commentary", text = "sto cercando…"))
        state = Reducer.apply(state, StreamEvent(type = "message.started", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "risposta", messageId = "m1"))
        assertEquals(2, state.items.size)
        assertEquals("sto cercando…", state.items[0].text)
        assertEquals("risposta", state.items[1].text)
    }

    @Test
    fun `interrupted run marks streaming message failed, keeps partial text`() {
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "metà", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.completed", messageId = "m1", content = "metà", interrupted = true))
        val msg = state.items.first { it.role == "assistant" }
        assertEquals("failed", msg.state)
        assertEquals("metà", msg.text)
    }

    @Test
    fun `run failed settles streaming message as failed and surfaces the error`() {
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "run.started", runId = "r9"))
        state = Reducer.apply(state, StreamEvent(type = "message.started", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "metà", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "run.failed", text = "model load error"))

        assertFalse("run.failed deve chiudere il run", state.running)
        val msg = state.items.first { it.role == "assistant" }
        assertEquals("failed", msg.state)
        assertEquals("metà", msg.text)
        assertEquals("model load error", state.error)
    }

    @Test
    fun `run cancelled stops running, keeps partial, invents no error`() {
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "run.started", runId = "r10"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "parity", messageId = "m2"))
        state = Reducer.apply(state, StreamEvent(type = "run.cancelled"))

        assertFalse(state.running)
        val msg = state.items.first { it.role == "assistant" }
        assertEquals("failed", msg.state)
        assertEquals("parity", msg.text)
        assertEquals(null, state.error)
    }

    @Test
    fun `done settles streaming items even without run completed`() {
        // Fixture reale: alcuni run chiudono con done senza run.completed. Se il
        // reducer setta solo running=false il bubble resta in shimmer per sempre.
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "run.started", runId = "r11"))
        state = Reducer.apply(state, StreamEvent(type = "message.started", messageId = "m3"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "finito", messageId = "m3"))
        state = Reducer.apply(state, StreamEvent(type = "done"))

        assertFalse(state.running)
        val msg = state.items.first { it.role == "assistant" }
        assertEquals("done", msg.state)
        assertEquals("finito", msg.text)
    }

    @Test
    fun `delta on a completed message lands on the same row`() {
        // Coda che arriva dopo assistant.completed (capita sul canale /chat/stream
        // senza seq): il delta deve finire sulla riga già assestata. Cercare solo
        // tra gli "streaming" creava un secondo item con lo stesso message_id =
        // chiave duplicata nella LazyColumn = crash della schermata chat.
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "run.started", runId = "r1"))
        state = Reducer.apply(state, StreamEvent(type = "message.started", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "ciao", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.completed", messageId = "m1", content = "ciao"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "!", messageId = "m1"))
        val assistants = state.items.filter { it.role == "assistant" }
        assertEquals(1, assistants.size)
        assertEquals("ciao!", assistants.first().text)
    }

    @Test
    fun `orphan delta after run completed does not open a shimmer row`() {
        // Frame in ritardo oltre la fine della run: senza guardia nasce una riga
        // in shimmer per sempre (running=false non chiuderà più nulla).
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "run.started", runId = "r1"))
        state = Reducer.apply(state, StreamEvent(type = "message.started", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "ciao", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "run.completed", runId = "r1"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "coda", messageId = "m2"))
        assertEquals(0, state.items.count { it.state == "streaming" })
        assertEquals(1, state.items.count { it.role == "assistant" })
    }

    @Test
    fun `new user message after run completed reopens the door for its reply`() {
        // appendUser deve azzerare runEnded: la reply del nuovo turno non è una
        // coda orfana. Con lo sporco lasciato da run.completed, un replay del
        // backlog senza run.started perdeva la risposta del tutto.
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "run.started", runId = "r1"))
        state = Reducer.apply(state, StreamEvent(type = "message.started", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "ciao", messageId = "m1"))
        state = Reducer.apply(state, StreamEvent(type = "run.completed", runId = "r1"))
        state = Reducer.appendUser(state, "e adesso?")
        state = Reducer.apply(state, StreamEvent(type = "assistant.delta", delta = "risposta", messageId = "m2"))
        val a = state.items.first { it.role == "assistant" && it.id == "m2" }
        assertEquals("risposta", a.text)
    }

    @Test
    fun `tool completed closes the row of the SAME tool, not the last open one`() {
        // delegate_task/call multipli: due tool in parallelo. Chiudere "l'ultima
        // streaming" assestava B mentre A era ancora in esecuzione.
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "run.started", runId = "r1"))
        state = Reducer.apply(state, StreamEvent(type = "tool.started", toolName = "web_search", preview = "q"))
        state = Reducer.apply(state, StreamEvent(type = "tool.started", toolName = "terminal", preview = "ls"))
        state = Reducer.apply(state, StreamEvent(type = "tool.completed", toolName = "web_search"))
        val tools = state.items.filter { it.role == "tool" }
        assertEquals(2, tools.size)
        assertEquals("done", tools.first { it.text.startsWith("web_search") }.state)
        assertEquals("streaming", tools.first { it.text.startsWith("terminal") }.state)
    }

    @Test
    fun `re-applied subagent events do not swap rows every pass`() {
        // Il poll di continuazione ri-applica gli eventi ogni 4 s: una riga
        // estromessa dal cap non deve rientrare scambiandone un'altra ogni giro.
        fun ev(i: Int) = requireNotNull(parseSseData(
            """{"event":"subagent.spawn_requested","run_id":"r1","goal":"g$i",""" +
            """"subagent_id":"s$i","task_index":${i - 1},"task_count":13}""",
        ))
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "run.started", runId = "r1"))
        for (i in 1..13) state = Reducer.apply(state, ev(i))
        assertEquals(12, state.subagents.size)
        val snapshot = state.subagents.map { it.key }
        // secondo passaggio identico (stessi 13 frame): la selezione NON cambia.
        for (i in 1..13) state = Reducer.apply(state, ev(i))
        assertEquals(snapshot, state.subagents.map { it.key })
    }

    @Test
    fun `reasoning with known id and no started frame still lands on the run`() {
        // Replay del backlog: parte DOPO message.started. Il reasoning deve creare
        // l'appoggio (id noto, run viva) invece di sparire.
        var state = ChatUiState()
        state = Reducer.apply(state, StreamEvent(type = "run.started", runId = "r1"))
        state = Reducer.apply(state, StreamEvent(type = "assistant.reasoning", delta = "penso", messageId = "m9"))
        val a = state.items.first { it.role == "assistant" }
        assertEquals("penso", a.reasoning)
        assertEquals("m9", a.id)
    }
}
