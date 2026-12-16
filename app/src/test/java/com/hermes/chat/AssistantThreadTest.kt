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

    // ------------------------- voce "Assistente" in cima al drawer (167) --
    // La chat continua del bot NON è una chat della lista: una voce di sezione sua,
    // ancorata in alto (stile "Dot"), con badge di non-letti. Le due regole che la
    // guida sono pure: `assistantEntryId` (voce solo se la discovery risponde) e
    // `hideBotChatSession` (mai in "Fissate", nemmeno se un gateway la elencasse).

    @Test
    fun `the drawer entry exists only when discovery answered`() {
        assertEquals("20260929_072229_7e18ab", assistantEntryId("20260929_072229_7e18ab"))
        // 404/401/id vuoto: la voce non c'è, e non c'è alcun errore da mostrare.
        assertNull(assistantEntryId(GatewayClient.botChatIdOf("""{"error":"not_found"}""")))
        assertNull(assistantEntryId(null))
        assertNull(assistantEntryId(""))
        assertNull(assistantEntryId("   "))
    }

    @Test
    fun `the bot chat is never a row of the list, not even a pinned one`() {
        val botChat = "20260929_072229_7e18ab"
        val rows = listOf(
            SessionRow(id = "chat-1", title = "Normale", message_count = 3, started_at = 1.0),
            // Anche se un gateway in futuro la elencasse pinned, "Fissate" non la prende:
            // il filtro è a monte della grouping per date.
            SessionRow(id = botChat, title = "Bot Chat", pinned = true, message_count = 40, started_at = 2.0),
        )
        assertTrue(rows.first { it.id == botChat }.visibleInHistory())
        val kept = hideBotChatSession(rows, botChat)
        assertEquals(listOf("chat-1"), kept.map { it.id })
        assertTrue(kept.none { it.pinned })
        // Discovery non risolta: la lista resta così com'è (nulla da nascondere).
        assertEquals(2, hideBotChatSession(rows, null).size)
        assertEquals(2, hideBotChatSession(rows, "").size)
    }

    // --------------------------------------- badge "non letti" (AssistantUnread) --

    private fun msg(id: Long, role: String, text: String, ts: Double = 0.0) =
        MsgRow(id = id, role = role, content = JsonPrimitive(text), timestamp = ts)

    private val window = listOf(
        msg(10, "user", "domanda mia"),
        msg(11, "assistant", "risposta già letta"),
        msg(12, "user", "[Cronjob \"muse-deliver\" is delivering a notice to the user]\nrecap"),
        msg(13, "assistant", "risposta nuova"),
        msg(14, "user", "[Cronjob \"watchdog\" output ...]\ngateway DOWN"),
        msg(15, "tool", "output di tool"),
    )

    @Test
    fun `unread is what the bot wrote above the watermark, never my own turns`() {
        val mark = ReadMark(lastId = 11)
        // 12 e 14 sono recap dei job di fondo (notice), 13 è dell'assistente: contano.
        assertEquals(3, AssistantUnread.count(window, mark))
        // 10 è un turno DELL'UTENTE: non è mai un non-letto, nemmeno senza watermark.
        assertEquals(4, AssistantUnread.count(window, ReadMark()))
        // tool/commentary non arrivano nella chat continua e non contano comunque.
        assertFalse(AssistantUnread.countsAsUnread(msg(15, "tool", "x")))
        assertFalse(AssistantUnread.countsAsUnread(msg(16, "commentary", "x")))
        assertFalse(AssistantUnread.countsAsUnread(msg(17, "user", "fatto?")))
        assertTrue(AssistantUnread.countsAsUnread(msg(18, "user", "[Cronjob \"x\"] recap")))
        assertTrue(AssistantUnread.countsAsUnread(msg(19, "assistant", "risposta")))
    }

    @Test
    fun `opening the thread at the bottom clears the badge`() {
        // Regola del "watermark = ultimo id letto": riapplicata alla stessa finestra
        // non resta nulla di più recente → badge 0 (il ViewModel la scrive in cache).
        val mark = AssistantUnread.watermarkOf(window)
        assertEquals(ReadMark(15L, 0.0), mark)
        assertEquals(0, AssistantUnread.count(window, mark))
    }

    @Test
    fun `watermark is the declared id, timestamp only when ids are missing`() {
        val w = listOf(msg(7, "assistant", "a", 100.0), msg(9, "assistant", "b", 120.0))
        assertEquals(ReadMark(9L, 120.0), AssistantUnread.watermarkOf(w))
        // Con gli id del gateway si confrontano gli id (monotoni), non gli orologi.
        assertTrue(AssistantUnread.isNewer(msg(10, "assistant", "c", 50.0), ReadMark(9, 120.0)))
        assertFalse(AssistantUnread.isNewer(msg(9, "assistant", "b", 130.0), ReadMark(9, 120.0)))
        // Gateway senza id: si passa al solo timestamp.
        assertTrue(AssistantUnread.isNewer(msg(0, "assistant", "x", 130.0), ReadMark(0, 120.0)))
        assertFalse(AssistantUnread.isNewer(msg(0, "assistant", "x", 90.0), ReadMark(0, 120.0)))
        // Finestra senza id né timestamp: nessun watermark scritto (mai "tutto non letto").
        assertTrue(AssistantUnread.watermarkOf(listOf(msg(0, "assistant", "senza id", 0.0))).isEmpty)
        assertTrue(ReadMark().isEmpty)
        assertFalse(ReadMark(lastId = 1).isEmpty)
    }

    @Test
    fun `badge text hides at zero and caps at 99 plus`() {
        assertEquals("", AssistantUnread.badgeText(0))
        assertEquals("", AssistantUnread.badgeText(-5))
        assertEquals("1", AssistantUnread.badgeText(1))
        assertEquals("99", AssistantUnread.badgeText(99))
        assertEquals("99+", AssistantUnread.badgeText(100))
        assertEquals("99+", AssistantUnread.badgeText(4211))
    }
}
