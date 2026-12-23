package com.hermes.chat

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class ParityUrlTest {
    @Test
    fun `root parity paths non producono doppia slash`() {
        val server = MockWebServer()
        server.start()
        try {
            repeat(2) { server.enqueue(MockResponse().setBody("""{"items":[]}""")) }
            val client = GatewayClient(AppConfig(server.url("/").toString(), "token"))
            runBlocking {
                client.parityGet("/v1/hub/bot-groups", root = true)
                client.parityGet("/v1/hub/notifications?unread=1", root = true)
            }
            assertEquals("/v1/hub/bot-groups", server.takeRequest().path)
            assertEquals("/v1/hub/notifications?unread=1", server.takeRequest().path)
        } finally {
            server.shutdown()
        }
    }
}
