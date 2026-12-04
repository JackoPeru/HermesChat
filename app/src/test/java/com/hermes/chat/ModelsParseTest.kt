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
}
