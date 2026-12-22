package com.hermes.chat

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JobsApiTest {
    @Test
    fun `cron CRUD uses the gateway contract`() {
        val server = MockWebServer()
        server.start()
        try {
            repeat(3) { server.enqueue(MockResponse().setBody("""{"ok":true}""")) }
            server.enqueue(MockResponse().setBody("""{"jobs":[]}"""))
            val client = GatewayClient(AppConfig(server.url("/").toString(), "token"))
            runBlocking {
                client.createJob("Test", "0 9 * * *", "prompt", "local", listOf("skill-a"))
                client.updateJob("job-1", name = "Test 2", enabled = false)
                client.deleteJob("job-1")
                client.listJobs(includeDisabled = true)
            }
            val create = server.takeRequest()
            assertEquals("POST", create.method)
            val createBody = create.body.readUtf8()
            assertTrue(createBody.contains("\"schedule\":\"0 9 * * *\""))
            assertTrue(createBody.contains("\"skills\":[\"skill-a\"]"))
            val update = server.takeRequest()
            assertEquals("PATCH", update.method)
            assertTrue(update.body.readUtf8().contains("\"enabled\":false"))
            assertEquals("DELETE", server.takeRequest().method)
            val list = server.takeRequest()
            assertEquals("GET", list.method)
            assertTrue(list.path.orEmpty().contains("include_disabled=1"))
        } finally {
            server.shutdown()
        }
    }
}
