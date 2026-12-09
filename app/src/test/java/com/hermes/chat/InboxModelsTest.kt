package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixture = risposte REALI del gateway v1.0.0 (catturate live il 2026-12-09):
 * GET /p/<profile>/api/jobs e GET /v1/hub/notifications. Se il gateway cambia
 * shape, questo test si rompe PRIMA della release.
 */
class InboxModelsTest {

    @Test
    fun jobsPageParsesRealGatewayShape() {
        // Item reale: job "Omega Click Wiki Ingest" (in errore con streak 1).
        val json = """
            {"jobs": [
              {"id": "ebe6f71474aa", "name": "Omega Click Wiki Ingest", "enabled": true,
               "state": "scheduled", "schedule_display": "0 22 * * 2,4",
               "model": "qwen3.8-flash-next-autonomous", "last_status": "error",
               "last_run_at": "2026-12-08T22:04:51.268349+01:00",
               "next_run_at": "2026-12-10T22:00:00+01:00", "failure_streak": 1,
               "last_error": "Agent completed but produced empty response (model error, timeout, or misconfiguration)"},
              {"id": "3787c3974565", "name": "hacker-watch-0400", "enabled": true,
               "state": "scheduled", "last_status": "ok", "failure_streak": 0}
            ]}
        """.trimIndent()
        val page = ApiJson.json.decodeFromString(JobsPage.serializer(), json)
        assertEquals(2, page.jobs.size)
        val first = page.jobs[0]
        assertEquals("ebe6f71474aa", first.id)
        assertEquals("0 22 * * 2,4", first.schedule_display)
        assertEquals("error", first.last_status)
        assertEquals(1, first.failure_streak)
        assertEquals(2026, first.last_run_at?.take(4)?.toInt())
        // Campo assente nel secondo item → default, mai crash.
        assertNull(page.jobs[1].next_run_at)
        // La regola della badge drawer deve vedere esattamente il job in errore.
        val alerts = page.jobs.count { it.last_status == "error" || it.failure_streak > 0 }
        assertEquals(1, alerts)
    }

    @Test
    fun noticePageParsesRealGatewayShape() {
        // Shape reale: wrapper "items", lettura = read_at epoch; gli item vecchi
        // hanno il boolean legacy "read".
        val json = """
            {"items": [
              {"title": "⚠️ Business Research Error", "message": "Error: missing web_search tool or research failed",
               "severity": "error", "id": "hub_notif_1783112459223", "created_at": 1783112459.2236376,
               "read": true},
              {"id": "hub_notif_1782406408735", "created_at": 1782406408.735399, "read_at": null,
               "title": "Avviso Spegnimento (UPS)", "message": "Spegnimento automatico del server.",
               "severity": "critical", "category": "Sistema"},
              {"id": "n_with_session", "created_at": 1782231243.3,
               "title": "Report cron", "message": "fatto", "severity": "info",
               "payload": {"session_id": "20261209_abc", "profile": "hacker"}}
            ]}
        """.trimIndent()
        val page = ApiJson.json.decodeFromString(NoticesPage.serializer(), json)
        assertEquals(3, page.items.size)
        assertTrue(page.items[0].read == true)
        assertNull(page.items[1].read)
        assertNull(page.items[1].read_at)
        assertEquals("20261209_abc", page.items[2].payload?.session_id)
        assertEquals("hacker", page.items[2].payload?.profile)
    }
}
