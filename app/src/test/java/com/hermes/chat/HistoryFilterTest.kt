package com.hermes.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * La cronologia non deve mostrare i run dei job di fondo (muse-*, watchdog:
 * source="cron") né le sessioni vuote; le pinned restano sempre.
 */
class HistoryFilterTest {

    @Test
    fun `user chat is visible`() {
        val row = SessionRow(id = "s1", source = "api_server", message_count = 12)
        assertTrue(row.visibleInHistory())
    }

    @Test
    fun `cron run session is hidden even with messages`() {
        val row = SessionRow(id = "s2", title = "muse-proactive-watch · Dec 11 23:31",
            source = "cron", message_count = 37)
        assertFalse(row.visibleInHistory())
    }

    @Test
    fun `zero-message session is hidden`() {
        assertFalse(SessionRow(id = "s3", source = "cron", message_count = 0).visibleInHistory())
        assertFalse(SessionRow(id = "s4", source = "api_server", message_count = 0).visibleInHistory())
    }

    @Test
    fun `pinned bot chat stays visible even when empty`() {
        val bot = SessionRow(id = "bot", title = "Bot Chat", source = "api_server",
            pinned = true, message_count = 0)
        assertTrue(bot.visibleInHistory())
    }

    @Test
    fun `followup helper session is never in history, even pinned`() {
        val helper = SessionRow(id = "f1", title = "You suggest follow-up messages. Given this… #12",
            source = "api_server", message_count = 3)
        assertFalse(helper.visibleInHistory())
        assertFalse(helper.copy(pinned = true).visibleInHistory())
    }

    @Test
    fun `null source does not crash and follows the message count`() {
        assertTrue(SessionRow(id = "s5", message_count = 3).visibleInHistory())
        assertFalse(SessionRow(id = "s6", message_count = 0).visibleInHistory())
    }
}
