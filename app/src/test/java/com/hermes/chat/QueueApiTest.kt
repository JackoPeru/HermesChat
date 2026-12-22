package com.hermes.chat

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueApiTest {
    @Test
    fun `queue run uses durable FIFO and idempotency`() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"run_id":"run-queue-1"}"""))
            val client = GatewayClient(AppConfig(server.url("/").toString(), "token"))
            val runId = runBlocking { client.queueRun("session-1", "messaggio in coda") }
            assertEquals("run-queue-1", runId)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/v1/runs", request.path)
            assertTrue(request.getHeader("Idempotency-Key").orEmpty().isNotBlank())
            val body = request.body.readUtf8()
            assertTrue(body.contains("\"session_id\":\"session-1\""))
            assertTrue(body.contains("messaggio in coda"))
        } finally {
            server.shutdown()
        }
    }
}
