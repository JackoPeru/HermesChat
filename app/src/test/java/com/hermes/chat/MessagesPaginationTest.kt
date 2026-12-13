package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * G: la pagina messaggi del gateway ha una sua envelope di paginazione, letta qui
 * per non inventare parametri. Il JSON è la risposta REALE di
 * GET /api/sessions/<id>/messages?limit=2&order=latest (hub locale, 2026-12-13):
 * `order=latest` + `next_cursor` sono l'unica finestra a ritroso che il server
 * offre; `until`/`before` non esistono.
 */
class MessagesPaginationTest {

    private val realLatestPage = """
        {"object":"list","session_id":"local-7626cedc","data":[
          {"id":161225,"role":"tool","content":"ciao","timestamp":1797174415.2536645},
          {"id":161252,"role":"assistant","content":"ciao","timestamp":1797174595.5626488}],
         "pagination":{"limit":2,"offset":0,"order":"latest","returned":2,
           "has_more":true,
           "next_cursor":"WyJtMSIsMTYxMjI1LDE2MTIyNSwiYWN0aXZlIiwiMmMxODY1M2YzOTkwNjJkZjgwMjBmZDZiYjYyNmM1NTgiXQ"}}
    """.trimIndent()

    @Test
    fun `real latest-page payload exposes has_more and the backward cursor`() {
        val page = ApiJson.json.decodeFromString(MessagesPage.serializer(), realLatestPage)
        assertEquals(2, page.data.size)
        assertEquals(161225L, page.data.first().id)
        val p = requireNotNull(page.pagination)
        assertEquals("latest", p.order)
        assertEquals(2, p.returned)
        assertTrue(p.has_more == true)
        assertTrue((p.next_cursor ?: "").isNotBlank())
    }

    /** Un gateway senza envelope di paginazione (build più vecchia) non si rompe. */
    @Test
    fun `a page without pagination still parses`() {
        val page = ApiJson.json.decodeFromString(
            MessagesPage.serializer(),
            """{"object":"list","data":[{"id":7,"role":"user","content":"ciao"}]}""",
        )
        assertEquals(1, page.data.size)
        assertNull(page.pagination)
    }

    /** La sessione lista è l'altra route paginata: `has_more` guida il loop di offset. */
    @Test
    fun `sessions page drives the offset loop`() {
        val page = ApiJson.json.decodeFromString(
            SessionsPage.serializer(),
            """{"object":"list","data":[{"id":"s1","title":"t","message_count":3,"started_at":1.0}],"has_more":true}""",
        )
        assertTrue(page.has_more)
        assertEquals(1, page.data.filter { it.visibleInHistory() }.size)
    }
}
