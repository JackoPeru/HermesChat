package com.hermes.chat

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RunControlsTest {
    @Test
    fun `approval event keeps server choice and generation`() {
        val event = parseSseData(
            """{"event":"approval.request","run_id":"run-1","request_id":"req-1","execution_generation":7,"command":"rm -rf build","choices":["once","deny"]}""",
        )!!
        val approval = event.approval!!
        assertEquals("run-1", approval.runId)
        assertEquals("req-1", approval.requestId)
        assertEquals(7, approval.executionGeneration)
        assertEquals(listOf("once", "deny"), approval.choices)

        val running = Reducer.apply(ChatUiState(runId = "run-1", running = true), event)
        assertEquals("req-1", running.approval?.requestId)
        val settled = Reducer.apply(running, StreamEvent(type = "approval.settled"))
        assertNull(settled.approval)
    }

    @Test
    fun `pending controls backfill uses prompt id`() {
        val obj = ApiJson.json.parseToJsonElement(
            """{"kind":"approval","prompt_id":"prompt-9","execution_generation":3,"description":"Permesso","choices":["once","session","deny"]}""",
        ) as JsonObject
        val approval = approvalFromJson(obj)!!
        assertEquals("prompt-9", approval.requestId)
        assertEquals(3, approval.executionGeneration)
        assertEquals(listOf("once", "session", "deny"), approval.choices)
    }
}
