package com.hermes.chat.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkExecutorStatusTest {
    private fun parse(raw: String): JsonObject = Json.parseToJsonElement(raw) as JsonObject

    @Test
    fun `null target_device_id is not read as the string null`() {
        val status = parse(
            """{"sessions":[{"sid":"ls-1","device_id":"android-x","target_device_id":null,
               "state":"ACTIVE","controller_connected":true,"executor_connected":false}]}""",
        )
        val (connected, target) = executorStatusFrom(status, "ls-1")!!
        assertEquals(false, connected)
        assertNull(target)
    }

    @Test
    fun `assigned target is returned with the executor flag`() {
        val status = parse(
            """{"sessions":[{"sid":"ls-2","target_device_id":"windows-pc","executor_connected":true}]}""",
        )
        assertEquals(true to "windows-pc", executorStatusFrom(status, "ls-2"))
    }

    @Test
    fun `other sessions and missing shapes are rejected`() {
        val status = parse("""{"sessions":[{"sid":"ls-other","executor_connected":true}]}""")
        assertNull(executorStatusFrom(status, "ls-1"))
        assertNull(executorStatusFrom(parse("""{"sessions":[]}"""), "ls-1"))
        assertNull(executorStatusFrom(parse("""{"sessions":[{"sid":"ls-1"}]}"""), "ls-1"))
        assertNull(executorStatusFrom(parse("""{}"""), "ls-1"))
    }
}
