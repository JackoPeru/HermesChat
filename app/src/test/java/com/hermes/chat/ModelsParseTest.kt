package com.hermes.chat

import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixture = risposte reali del gateway (shape 2026-12-03). */
class ModelsParseTest {

    @Test
    fun `sessions list fixture parses with OpenAI-like envelope`() {
        val raw = requireNotNull(javaClass.classLoader?.getResourceAsStream("fixture_sessions.json")).reader().readText()
        val page = ApiJson.json.decodeFromString(SessionsPage.serializer(), raw)
        assertEquals(2, page.data.size)
        assertTrue(page.has_more)
        assertEquals("fixture-session-0", page.data[0].title)
    }

    @Test
    fun `messages fixture parses plain and multimodal content`() {
        val raw = requireNotNull(javaClass.classLoader?.getResourceAsStream("fixture_messages.json")).reader().readText()
        val page = ApiJson.json.decodeFromString(MessagesPage.serializer(), raw)
        val user = page.data.first { it.role == "user" }
        assertEquals("Rispondi esattamente: PONG", textOf(user.content))
        val last = page.data.last()
        assertEquals("PONG multimodale", textOf(last.content))
    }

    @Test
    fun `media file content parts stay visible to the markdown parser`() {
        val content = ApiJson.json.parseToJsonElement("""[
            {"type":"text","text":"File pronto"},
            {"type":"media_file","media_url":"/v1/media/report.json","filename":"report.json"}
        ]""")
        val blocks = parseMarkdown(textOf(content))
        val media = blocks.filterIsInstance<Blk.MediaRef>().single()
        assertEquals("/v1/media/report.json", media.path)
        assertEquals("report.json", media.filename)
    }

    @Test
    fun `create session response envelope parses`() {
        val raw = """{"object":"hermes.session","session":{"id":"api_1_x","title":"t","message_count":0,"started_at":1.0}}"""
        val resp = ApiJson.json.decodeFromString(SessionCreateResponse.serializer(), raw)
        assertEquals("api_1_x", resp.session?.id)
    }

    @Test
    fun `cache round-trips session list`() {
        val tmp = kotlin.io.path.createTempDirectory("hc-cache").toFile()
        val store = CacheStore(tmp)
        val rows = listOf(SessionRow(id = "s1", title = "ciao", started_at = 1.0, message_count = 2))
        store.saveSessions(rows)
        assertEquals(rows, store.loadSessions())
    }

    @Test
    fun `hub bots payload parses default and specialists`() {
        val json = """{"object":"list","items":[
            {"id":"default","profile":"default","display_name":"default","is_default":true},
            {"id":"penna","profile":"penna","display_name":"Penna","is_default":false},
            {"id":"osint","profile":"osint","display_name":"Osint","is_default":false,"hidden":true}]}"""
        val bots = botsOf(ApiJson.json.parseToJsonElement(json))
        assertEquals(3, bots.size)
        assertTrue(bots[0].isDefault)
        assertEquals("Penna", bots[1].displayName)
        assertTrue(bots[2].hidden)
    }

    @Test
    fun `project json round-trips and survives junk`() {
        val ps = listOf(Project("p1", "Studio"), Project("p2", "Personale"))
        assertEquals(ps, projectsFromJson(projectsToJson(ps)))
        val m = mapOf("s1" to "p1", "s2" to "p2")
        assertEquals(m, mapFromJson(mapToJson(m)))
        assertEquals(emptyList<Project>(), projectsFromJson("non-json"))
        assertEquals(emptyMap<String, String>(), mapFromJson("{oops"))
    }

    @Test
    fun `sse wire data parses the real event envelope`() {
        // Il canale SSE porta l'evento nel campo "data:" — il type è dentro il JSON,
        // non sulla riga "event:" (verificato su flusso reale del gateway).
        val ev = parseSseData("""{"type":"assistant.delta","delta":"ciao","message_id":"m1","request_id":"None"}""")!!
        assertEquals("assistant.delta", ev.type)
        assertEquals("ciao", ev.delta)
        assertEquals("m1", ev.messageId)
        assertEquals(null, ev.runId) // request_id "None" (Python str) non è un runId

        val done = parseSseData("""{"type":"assistant.completed","text":"full","interrupted":true}""")!!
        assertEquals("assistant.completed", done.type)
        assertEquals("full", done.text)
        assertTrue(done.interrupted)
    }

    @Test
    fun `sse wire data without type or malformed is dropped, not crashed`() {
        assertEquals(null, parseSseData(""))
        assertEquals(null, parseSseData("not json"))
        assertEquals(null, parseSseData("""{"delta":"senza type"}"""))
    }

    @Test
    fun `hub notices page parses the real watcher payload`() {
        // Forma reale di GET /v1/hub/notifications?unread=1 per i job cron
        // (payload flat scritto da cron_notify_watcher.py).
        val page = ApiJson.json.decodeFromString(
            NoticesPage.serializer(),
            """{"items":[{"id":"hub_notif_1","title":"Cron completato: night-hunt · hacker",
                "body":"Trovate 3 bounty.","created_at":1764898000.0,"severity":"info",
                "source":"cron-notify-watcher","automation_id":"d412377b4d61",
                "payload":{"session_id":"sess_abc","profile":"hacker","execution_id":"e1","status":"completed"}},
               {"id":"hub_notif_2","message":"senza payload","created_at":null}]}""",
        )
        assertEquals(2, page.items.size)
        val a = page.items[0]
        assertEquals("sess_abc", a.payload?.session_id)
        assertEquals("hacker", a.payload?.profile)
        assertEquals(1764898000.0, a.created_at!!, 0.001)
        // Item senza payload/creato null: defaults, niente crash.
        assertEquals(null, page.items[1].payload?.session_id)
        assertEquals(null, page.items[1].created_at)
    }

    @Test
    fun `model options payload parses providers capabilities pricing and current`() {
        // Forma reale (tronca) di GET /api/model/options del gateway.
        val d = ApiJson.json.decodeFromString(
            ModelOptionsResponse.serializer(),
            """{"providers":[{"slug":"custom","name":"Locale","is_current":true,"is_user_defined":true,
                "models":["qwen3.8-flash-next-iq3_s"],
                "capabilities":{"qwen3.8-flash-next-iq3_s":{"reasoning":true,"can_disable_reasoning":false,"fast":false}},
                "pricing":{}},
               {"slug":"nous","name":"Nous Portal","authenticated":true,"models":["anthropic/claude-sonnet-5.5"],
                "capabilities":{"anthropic/claude-sonnet-5.5":{"reasoning":true,"can_disable_reasoning":false}},
                "pricing":{"anthropic/claude-sonnet-5.5":{"input":"$2.00","output":"$10.00","free":false}},
                "plan_usage":{"x":1}},
               {"slug":"noauth","name":"Non autenticato","models":["a/b"]}],
             "model":"qwen3.8-flash-next-iq3_s","provider":"custom","limits":"ignored"}""",
        )
        assertEquals("custom", d.provider)
        assertEquals("qwen3.8-flash-next-iq3_s", d.model)
        assertEquals(3, d.providers.size)
        val cur = d.providers[0]
        assertEquals(true, cur.is_current)
        assertEquals(true, cur.capabilities["qwen3.8-flash-next-iq3_s"]!!.reasoning)
        assertEquals(false, cur.capabilities["qwen3.8-flash-next-iq3_s"]!!.can_disable_reasoning)
        assertEquals("$2.00", d.providers[1].pricing["anthropic/claude-sonnet-5.5"]!!.input)
        // Campi nuovi/ignoti (plan_usage, limits) e capability senza "fast": defaults.
        assertEquals(false, d.providers[1].capabilities["anthropic/claude-sonnet-5.5"]!!.fast)
        assertEquals(listOf("a/b"), d.providers[2].models)
    }

    @Test
    fun `model selection label is short and effort-labelled`() {
        assertEquals("Modello", modelShortLabel(null))
        assertEquals("claude-sonnet-5.5", modelShortLabel(ModelSel(model = "anthropic/claude-sonnet-5.5")))
        assertEquals("claude-sonnet-5.5 · alto",
            modelShortLabel(ModelSel(model = "anthropic/claude-sonnet-5.5", effort = "high")))
        assertEquals("Bot attivo · off", modelShortLabel(ModelSel(effort = "none")))
    }
}
