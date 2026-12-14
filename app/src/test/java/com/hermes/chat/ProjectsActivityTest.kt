package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/**
 * Contratto HERMES_HUB_WORKSPACES_V1 (projects) + feed attività.
 *
 * Il gateway che deve servire queste route non è ancora in esecuzione: le fixture
 * qui sotto sono il contratto scritto lato server (gateway/platforms/
 * hermes_hub_workspaces.py: payload projects + handle_activity in api_server.py),
 * riprodotto byte-per-byte nei campi che l'app legge. Se il server cambia forma,
 * questo test si rompe prima della release — è il suo scopo.
 */
class ProjectsActivityTest {

    private val projectsJson = """
        {"object":"hermes.projects.list","projects":[
          {"id":"prj_1a2b","title":"Ricerca fonti","instructions":"Cita sempre la fonte.",
           "color":"#4a72c4","created_at":1765000000.0,"updated_at":1765009000.0,
           "session_ids":["s-1","s-2"],
           "files":[{"id":"pf_9","name":"appunti.md","mime":"text/markdown","size":1536,
                     "media_url":"/v1/media/m-77","has_text":true}]},
          {"id":"prj_3c4d","title":"Senza colore","instructions":"",
           "session_ids":[],"files":[]}
        ]}
    """.trimIndent()

    @Test
    fun `projects list parses the contract shape`() {
        val list = ApiJson.json.decodeFromString(ProjectsList.serializer(), projectsJson)
        assertEquals(2, list.projects.size)
        val p = list.projects[0]
        assertEquals("prj_1a2b", p.id)
        assertEquals("Ricerca fonti", p.title)
        assertEquals("Cita sempre la fonte.", p.instructions)
        assertEquals("#4a72c4", p.color)
        assertEquals(listOf("s-1", "s-2"), p.session_ids)
        assertEquals("appunti.md", p.files[0].name)
        assertEquals("/v1/media/m-77", p.files[0].media_url)
        assertTrue(p.files[0].has_text)
        // Campo assente (color) → default vuoto, mai crash: la UI usa il tono neutro.
        assertEquals("", list.projects[1].color)
        assertEquals(emptyList<String>(), list.projects[1].session_ids)
    }

    @Test
    fun `session to project map is derived from session_ids only`() {
        val list = ApiJson.json.decodeFromString(ProjectsList.serializer(), projectsJson)
        val map = sessionProjectMap(list.projects)
        assertEquals(mapOf("s-1" to "prj_1a2b", "s-2" to "prj_1a2b"), map)
        assertEquals("prj_1a2b", projectOfSession(list.projects, "s-1"))
        // Una chat senza progetto non deve produrre un project_id nel body.
        assertNull(projectOfSession(list.projects, "s-9"))
        assertNull(projectOfSession(list.projects, null))
    }

    @Test
    fun `single project response parses`() {
        val json = """
            {"object":"hermes.project","project":
              {"id":"prj_x","title":"T","instructions":"I","color":"",
               "session_ids":["s-5"],"files":[]}}
        """.trimIndent()
        val p = ApiJson.json.decodeFromString(ProjectResponse.serializer(), json).project!!
        assertEquals("prj_x", p.id)
        assertEquals(listOf("s-5"), p.session_ids)
    }

    // ------------------------------------------------------------------ body --

    @Test
    fun `chat body omits project id and research when not set`() {
        val b = GatewayClient.chatBody(GatewayClient.jsonString("ciao"))
        assertTrue(b.startsWith("""{"message":"ciao","continue_on_disconnect":true,"ui":true"""))
        assertFalse("project_id vuoto/non impostato non deve comparire", b.contains("project_id"))
        assertFalse("research spenta non deve comparire", b.contains("research"))
    }

    @Test
    fun `blank project id is not sent`() {
        val b = GatewayClient.chatBody(GatewayClient.jsonString("x"), projectId = "   ")
        assertFalse(b.contains("project_id"))
    }

    @Test
    fun `chat body carries project id and research when set`() {
        val b = GatewayClient.chatBody(GatewayClient.jsonString("x"), projectId = "prj_1", research = true)
        assertTrue(b.contains(""""project_id":"prj_1""""))
        assertTrue(b.contains(""""research":true"""))
        assertTrue("la capability ui precede i campi opzionali", b.contains(""""ui":true,"project_id""""))
        // Il modello è del bot attivo: il campo model non deve mai esserci.
        assertFalse(b.contains("model"))
    }

    @Test
    fun `ui capability is declared on every chat body, normal chats included`() {
        // L'app renderizza SEMPRE i blocchi ```ui/```mermaid (MessageRender ->
        // UiWidgetView + WebBlocks): la capability non è un toggle dell'utente e
        // deve partire anche nella chat più banale, senza progetto e senza ricerca.
        val bodies = listOf(
            "chat normale" to GatewayClient.chatBody(GatewayClient.jsonString("ciao")),
            "solo ricerca" to GatewayClient.chatBody(GatewayClient.jsonString("x"), research = true),
            "solo progetto" to GatewayClient.chatBody(GatewayClient.jsonString("x"), projectId = "prj_1"),
            "progetto+ricerca" to GatewayClient.chatBody(
                GatewayClient.jsonString("x"), projectId = "prj_1", research = true),
        )
        for ((case, b) in bodies) {
            assertTrue("$case deve dichiarare ui: $b", b.contains(""""ui":true"""))
            assertTrue("$case mantiene continue_on_disconnect: $b",
                b.contains(""""continue_on_disconnect":true"""))
            assertFalse("$case non deve mai mandare model: $b", b.contains("model"))
        }
    }

    @Test
    fun `project id and message are escaped, never injected raw`() {
        val b = GatewayClient.chatBody(GatewayClient.jsonString("un \"progetto\""), projectId = "p\"1")
        assertTrue(b.contains(""""project_id":"p\"1""""))
    }

    // ------------------------------------------------------- model picker body --

    @Test
    fun `empty model selection sends no model fields at all`() {
        // ModelSel tutto vuoto = nessuna selezione: il modello resta del bot attivo.
        val b = GatewayClient.chatBody(GatewayClient.jsonString("x"), sel = ModelSel())
        assertFalse(b.contains("model"))
        assertFalse(b.contains("provider"))
    }

    @Test
    fun `model selection carries model provider and reasoning effort`() {
        val b = GatewayClient.chatBody(GatewayClient.jsonString("x"),
            sel = ModelSel(model = "anthropic/claude-sonnet-5.5", provider = "nous", effort = "high"))
        assertTrue(b.contains(""""model":"anthropic/claude-sonnet-5.5""""))
        assertTrue(b.contains(""""provider":"nous""""))
        assertTrue(b.contains(""""model_options":{"reasoning_effort":"high"}"""))
        // Il pin della sessione (colonna `model` scritta dal primo turno) batterebbe la scelta
        // per-request: senza require_model_lock il picker non cambiava modello (2026-12-14).
        assertTrue(b.contains(""""require_model_lock":true"""))
    }

    @Test
    fun `effort-only selection sends model_options without a model`() {
        // Effort sul modello del bot attivo: model_options sì, model no.
        val b = GatewayClient.chatBody(GatewayClient.jsonString("x"), sel = ModelSel(effort = "none"))
        assertFalse("""non deve mandare "model":""", b.contains(""""model""""))
        assertTrue(b.contains(""""model_options":{"reasoning_effort":"none"}"""))
    }

    @Test
    fun `model without provider omits the provider field`() {
        // Route alias del gateway (kreoda-agent): il provider lo risolve il route.
        val b = GatewayClient.chatBody(GatewayClient.jsonString("x"), sel = ModelSel(model = "kreoda-agent"))
        assertTrue(b.contains(""""model":"kreoda-agent""""))
        assertFalse(b.contains(""""provider""""))
    }

    // -------------------------------------------------------------- activity --

    private val activityJson = """
        {"object":"hermes.hub.activity","generated_at":1765010000.0,
         "runs":[{"run_id":"r-1","status":"running","session_id":"s-1",
                  "last_event":"assistant.delta","created_at":1765009990.0,"updated_at":1765010000.0}],
         "crons":[{"id":"ebe6f71474aa","name":"Omega Click Wiki Ingest","schedule":"0 22 * * 2,4",
                   "state":"scheduled","next_run_at":"2026-12-15T22:00:00+01:00",
                   "last_run_at":"2026-12-08T22:04:51+01:00","last_status":"error","running":false}],
         "gen_jobs":[{"job_id":"g-1","kind":"image","status":"running","progress":0.42,
                      "preset":"qwen-image-21"}],
         "engine":{"state":"ready","phase":"prefill","parallel":4,"running":1,
                   "prompt_read":40000,"prompt_total":66000,"prefill_tok_s_mean":2100.0,
                   "tok_s":0.0,"elapsed_s":18.2}}
    """.trimIndent()

    @Test
    fun `activity parses every section`() {
        val a = ApiJson.json.decodeFromString(ActivitySnapshot.serializer(), activityJson)
        assertEquals(1, a.runRows().size)
        assertEquals("r-1", a.runRows()[0].run_id)
        assertEquals("s-1", a.runRows()[0].session_id)
        assertEquals(1, a.cronRows().size)
        assertEquals("0 22 * * 2,4", a.cronRows()[0].schedule)
        assertEquals("error", a.cronRows()[0].last_status)
        assertEquals(1, a.genJobRows().size)
        assertEquals(0.42, a.genJobRows()[0].progress!!, 0.0001)
        val eng = a.engineSection()!!
        assertEquals("prefill", eng["phase"]?.let { (it as JsonPrimitive).content })
        assertEquals(4, eng["parallel"]?.let { (it as JsonPrimitive).content.toInt() })
    }

    @Test
    fun `unavailable sections are dropped, not rendered`() {
        val json = """
            {"object":"hermes.hub.activity","generated_at":1765010000.0,
             "runs":[],"runs_code":"runs_unavailable",
             "crons":[],"crons_code":"crons_unavailable",
             "gen_jobs":[],"gen_jobs_code":"gen_jobs_unavailable",
             "engine":{},"engine_code":"engine_unavailable"}
        """.trimIndent()
        val a = ApiJson.json.decodeFromString(ActivitySnapshot.serializer(), json)
        assertTrue(a.runRows().isEmpty())
        assertTrue(a.cronRows().isEmpty())
        assertTrue(a.genJobRows().isEmpty())
        // Un engine vuoto non è una sezione: nessuna chip, nessun numero.
        assertNull(a.engineSection())
    }

    @Test
    fun `missing sections parse to nothing without codes`() {
        val a = ApiJson.json.decodeFromString(ActivitySnapshot.serializer(),
            """{"object":"hermes.hub.activity","generated_at":0}""")
        assertTrue(a.runRows().isEmpty())
        assertTrue(a.cronRows().isEmpty())
        assertTrue(a.genJobRows().isEmpty())
        assertNull(a.engineSection())
    }

    @Test
    fun `engine chip reads the same normalized phase as the chat status line`() {
        val a = ApiJson.json.decodeFromString(ActivitySnapshot.serializer(), activityJson
            .replace("\"phase\":\"prefill\"", "\"phase\":\"reading the prompt\""))
        val e = EngineMetrics.activityEngine(a.engineSection())!!
        // Unica fonte dell'etichetta: EngineMetrics.normalizePhase, la stessa della chat.
        assertEquals("prefill", e.phase)
        assertEquals(4, e.parallel)
        assertEquals(40000, e.promptRead)
        assertEquals(66000, e.promptTotal)
        assertEquals(2100.0, e.prefillTokS!!, 1e-6)
    }

    @Test
    fun `no engine block means no engine section`() {
        assertNull(EngineMetrics.activityEngine(null))
        val a = ApiJson.json.decodeFromString(ActivitySnapshot.serializer(),
            """{"object":"hermes.hub.activity","engine":{}}""")
        assertNull(EngineMetrics.activityEngine(a.engineSection()))
    }
}
