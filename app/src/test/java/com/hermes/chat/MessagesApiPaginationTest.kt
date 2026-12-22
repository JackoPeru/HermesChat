package com.hermes.chat

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesApiPaginationTest {
    @Test
    fun `history follows cursors and keeps chronological order`() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody(
                """{"data":[{"id":3,"role":"user","content":"c","timestamp":3},{"id":4,"role":"assistant","content":"d","timestamp":4}],"pagination":{"has_more":true,"next_cursor":"cursor-1"}}""",
            ))
            server.enqueue(MockResponse().setBody(
                """{"data":[{"id":1,"role":"user","content":"a","timestamp":1},{"id":2,"role":"assistant","content":"b","timestamp":2},{"id":3,"role":"user","content":"c","timestamp":3}],"pagination":{"has_more":false}}""",
            ))
            val client = GatewayClient(AppConfig(server.url("/").toString(), "token"))
            val rows = runBlocking { client.listMessages("sid", limit = 2, maxMessages = 10) }
            assertEquals(listOf(1L, 2L, 3L, 4L), rows.map { it.id })
            val first = server.takeRequest()
            assertTrue(!first.path.orEmpty().contains("before_cursor"))
            val second = server.takeRequest()
            assertTrue(second.path.orEmpty().contains("before_cursor=cursor-1"))
        } finally {
            server.shutdown()
        }
    }
}
