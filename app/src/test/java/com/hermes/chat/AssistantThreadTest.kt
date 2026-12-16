package com.hermes.chat

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Thread "Assistente" (chat continua del bot):
 * - discovery GET /v1/hub/bot_chat → {"session_id": "..."}: fixture IN-FILE (la
 *   rotta non è ancora viva sul gateway; runtime 404 → niente pin, nessun crash);
 * - routing deep link notifiche (assistant, muse-*, bot-chat → Assistente, con
 *   fallback ?s= sulla sessione del run);
 * - righe "[Cronjob \"...\"]" della chat continua: notice compatta, non bubble user.
 */
class AssistantThreadTest {

    // ------------------------------------------------ bot_chat discovery --

    @Test
    fun `bot_chat discovery yields the session id`() {
        // Fixture della forma reale del contratto discovery (id della sessione live
        // "Bot Chat" verificato sul gateway :8642 il 2026-12-16).
        assertEquals(
            "20260929_072229_7e18ab",
            GatewayClient.botChatIdOf("""{"session_id":"20260929_072229_7e18ab"}"""),
        )
    }

    @Test
    fun `empty or malformed discovery means no pin, never a crash`() {
        assertNull(GatewayClient.botChatIdOf("""{"session_id":""}"""))
        assertNull(GatewayClient.botChatIdOf("{}"))
        assertNull(GatewayClient.botChatIdOf("""{"session_id":null}"""))
        assertNull(GatewayClient.botChatIdOf("""{"error":"not_found"}"""))
        assertNull(GatewayClient.botChatIdOf("<html>404 Not Found</html>"))
        assertNull(GatewayClient.botChatIdOf(""))
    }

    // ------------------------------------------------ deep link routing --

    private fun notice(id: String, title: String, sid: String = "", profile: String = "") =
        HubNotice(id = id, title = title, message = "corpo", createdAt = 0.0,
            sessionId = sid, profile = profile, severity = "info")

    @Test
    fun `muse notice opens the assistant thread with the session fallback`() {
        val n = notice("n-muse-1", "muse-proactive-watch · Dec 16 11:30",
            sid = "20261216_113000_ab12cd", profile = "muse")
        assertTrue(noticeConcernsAssistant(n))
        val uri = noticeDeepLinkUri(n)
        assertTrue(uri, uri.startsWith("hermeschat://assistant?"))
        // Fallback: se /v1/hub/bot_chat risponde 404 il tap apre la sessione del run.
        assertTrue(uri, uri.contains("s=20261216_113000_ab12cd"))
        assertTrue(uri, uri.contains("p=muse"))
    }

    @Test
    fun `assistant and bot-chat notices route to the assistant thread too`() {
        assertTrue(noticeConcernsAssistant(notice("n1", "Avviso dall'assistant")))
        assertTrue(noticeConcernsAssistant(notice("bot-chat-1", "Recap")))
        assertEquals("hermeschat://assistant", noticeDeepLinkUri(notice("n2", "assistant: done")))
    }

    @Test
    fun `unrelated notice keeps the per-profile session deep link (release 115)`() {
        val n = notice("n3", "Backup del database fallito", sid = "sess-9", profile = "default")
        assertFalse(noticeConcernsAssistant(n))
        assertEquals("hermeschat://session/sess-9", noticeDeepLinkUri(n))
        val other = notice("n4", "Job sync in errore", sid = "sess-8", profile = "studium")
        assertEquals("hermeschat://session/sess-8?p=studium", noticeDeepLinkUri(other))
    }

    @Test
    fun `notice without a session opens a new chat`() {
        assertEquals("hermeschat://new", noticeDeepLinkUri(notice("n5", "Avviso")))
    }

    // ---------------------------------------- "[Cronjob ...]" rendering --

    @Test
    fun `cronjob header splits into notice title and body`() {
        val (title, body) = Reducer.cronjobNoticeOf(
            "[Cronjob \"muse-deliver · Dec 16 11:30\" is delivering a notice to the user]\n" +
                "Il watchdog dice che il gateway è DOWN.",
        )!!
        assertEquals("Cronjob \"muse-deliver · Dec 16 11:30\" is delivering a notice to the user", title)
        assertEquals("Il watchdog dice che il gateway è DOWN.", body)
    }

    @Test
    fun `header and body on the same line still split`() {
        val (title, body) = Reducer.cronjobNoticeOf("[Cronjob \"watchdog\" output ...] tutto ok")!!
        assertEquals("Cronjob \"watchdog\" output ...", title)
        assertEquals("tutto ok", body)
    }

    @Test
    fun `plain text is not a cronjob notice`() {
        assertNull(Reducer.cronjobNoticeOf("Ciao Hermes, come stai?"))
        assertNull(Reducer.cronjobNoticeOf("[Cronjob senza chiusura"))
        assertNull(Reducer.cronjobNoticeOf(""))
    }

    @Test
    fun `history maps cronjob rows to notice, real turns keep their role`() {
        val items = Reducer.historyItems(listOf(
            MsgRow(id = 10, role = "user", content = JsonPrimitive(
                "[Cronjob \"muse-proactive-watch\" output ...]\navviso del bot")),
            MsgRow(id = 11, role = "user", content = JsonPrimitive("domanda dell'utente")),
            MsgRow(id = 12, role = "assistant", content = JsonPrimitive("risposta")),
        ))
        assertEquals(3, items.size)
        assertEquals("notice", items[0].role)
        assertEquals("Cronjob \"muse-proactive-watch\" output ...", items[0].title)
        assertEquals("avviso del bot", items[0].text)
        // L'id resta della famiglia hist-: mergeDecorations continua a riconoscere
        // il messaggio del server (nessuna degradazione al re-poll).
        assertTrue(items[0].id.startsWith("hist-10-"))
        assertEquals("user", items[1].role)
        assertEquals("assistant", items[2].role)
    }

    @Test
    fun `notice re-poll keeps its decorations via merge, never a blind reseed`() {
        val first = Reducer.historyItems(listOf(
            MsgRow(id = 20, role = "assistant", content = JsonPrimitive("risposta")),
        ))
        val decorated = first.map { it.copy(followups = listOf("continua")) }
        val fresh = Reducer.historyItems(listOf(
            MsgRow(id = 20, role = "assistant", content = JsonPrimitive("risposta")),
            MsgRow(id = 21, role = "user", content = JsonPrimitive("[Cronjob \"x\"] nuova notice")),
        ))
        val merged = Reducer.mergeDecorations(fresh, decorated)
        assertEquals(2, merged.size)
        assertEquals(listOf("continua"), merged.first { it.id.startsWith("hist-20-") }.followups)
        assertEquals("notice", merged.last().role)
    }
}
