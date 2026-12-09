package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixture per le decorazioni post-run (gateway slimming, 2026-12-09):
 * run.completed trasporta `sources` [{url,title}]; il payload di
 * /v1/runs/{id}/followups è {followups:[...]}.
 */
class SourcesFollowupsTest {

    @Test
    fun `run completed event carries sources`() {
        val raw = """{"type":"run.completed","run_id":"r-42","output":"fatto",
            |"sources":[{"url":"https://a.dev/x","title":"Pagina X"},
            |{"url":"https://b.dev/y","title":""},
            |{"nope":1}]}""".trimMargin()
        val ev = parseSseData(raw)!!
        assertEquals("r-42", ev.runId)
        assertEquals(2, ev.sources.size)
        assertEquals("https://a.dev/x", ev.sources[0].url)
        assertEquals("Pagina X", ev.sources[0].title)
        // title vuoto → fallback all'URL, mai stringa vuota in UI
        assertEquals("https://b.dev/y", ev.sources[1].title)
    }

    @Test
    fun `events without sources parse to empty list`() {
        val ev = parseSseData("""{"type":"run.completed","run_id":"r-1"}""")!!
        assertTrue(ev.sources.isEmpty())
    }

    @Test
    fun `sources array capped at 8`() {
        val items = (1..12).joinToString(",") { """{"url":"https://s.dev/$it","title":"s$it"}""" }
        val ev = parseSseData("""{"type":"run.completed","sources":[$items]}""")!!
        assertEquals(8, ev.sources.size)
    }

    @Test
    fun `followups payload parses and caps at 3`() {
        val el = ApiJson.json.parseToJsonElement(
            """{"followups":["Prova A","","  ",  "Prova B","Prova C","Prova D"]}""")
        val got = followupsOf(el)
        assertEquals(listOf("Prova A", "Prova B", "Prova C"), got)
    }

    @Test
    fun `followups of malformed payload is empty`() {
        assertTrue(followupsOf(ApiJson.json.parseToJsonElement("""{"followups":"no"}""")).isEmpty())
        assertTrue(followupsOf(null).isEmpty())
    }
}
