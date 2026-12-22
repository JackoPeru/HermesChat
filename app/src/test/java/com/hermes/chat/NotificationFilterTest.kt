package com.hermes.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationFilterTest {
    private fun notice(
        kind: String? = null,
        category: String? = null,
        automationId: String? = null,
        title: String = "Aggiornamento",
    ) = HubNotice(
        id = "n1",
        title = title,
        message = "messaggio",
        createdAt = 0.0,
        sessionId = "s1",
        profile = "",
        severity = "info",
        kind = kind,
        category = category,
        automationId = automationId,
    )

    @Test
    fun `approval is detected from gateway fields`() {
        assertTrue(HubNotifier.isApproval(notice(kind = "approval")))
        assertTrue(HubNotifier.isApproval(notice(category = "Approvazioni")))
        assertFalse(HubNotifier.isApproval(notice()))
    }

    @Test
    fun `automation is detected without relying on title`() {
        assertTrue(HubNotifier.isAutomation(notice(automationId = "job-1")))
        assertTrue(HubNotifier.isAutomation(notice(kind = "cron")))
        assertFalse(HubNotifier.isAutomation(notice()))
    }
}
