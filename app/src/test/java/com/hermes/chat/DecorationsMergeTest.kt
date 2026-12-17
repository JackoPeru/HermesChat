package com.hermes.chat

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D: il resync dopo un run ricostruisce la chat da `Reducer.seeded(...)` e perdeva
 * le decorazioni arrivate SOLO sul filo SSE (card docs di "Ricerca profonda",
 * fonti, chip follow-up, contatori del motore). Qui c'è la regola del merge.
 */
class DecorationsMergeTest {

    private fun doc(messageId: String) =
        DocRef(messageId = messageId, filename = "report.md", mediaUrl = "/v1/media/abc")

    private fun rows(vararg pairs: Pair<Long, Pair<String, String>>): List<MsgRow> = pairs.map { (id, r) ->
        MsgRow(id = id, role = r.first, content = JsonPrimitive(r.second), timestamp = id.toDouble())
    }

    private fun seeded(vararg pairs: Pair<Long, Pair<String, String>>) = Reducer.seeded(rows(*pairs))

    @Test
    fun `same text twice, a decoration appears on exactly one row`() {
        // "Una decorazione esiste una sola volta" (ChatReducer.kt:201). Due righe
        // con lo STESSO testo (retry, PONG, recap ripetuti) senza il set `used`
        // prenderebbero la card del report due volte.
        val streamed = ChatUiState(items = listOf(
            UiMsg(id = "local-a", role = "assistant", text = "PONG"),
            UiMsg(id = "local-b", role = "assistant", text = "PONG", docs = listOf(doc("local-b"))),
        ))
        val merged = Reducer.mergeDecorations(
            seeded(1L to ("assistant" to "PONG"), 2L to ("assistant" to "PONG")),
            streamed,
        )
        assertEquals(1, merged.items.sumOf { it.docs.size })
    }

    @Test
    fun `sse doc survives the server resync`() {
        val streamed = ChatUiState(items = listOf(
            UiMsg(id = "local-user-0", role = "user", text = "fammi una ricerca"),
            UiMsg(id = "msg_deadbeef", role = "assistant", text = "Ecco il report.", docs = listOf(doc("msg_deadbeef"))),
        ))
        val merged = Reducer.mergeDecorations(
            seeded(
                101L to ("user" to "fammi una ricerca"),
                102L to ("assistant" to "Ecco il report."),
            ),
            streamed,
        )
        assertEquals(1, merged.items.last().docs.size)
        assertEquals("report.md", merged.items.last().docs.first().filename)
    }

    /**
     * Secondo resync: gli item-portatori hanno già l'id del server (`hist-<id>-<i>`),
     * quindi la decorazione si riattacca per id e NON dipende più dal testo: così
     * sopravvive a un riordino della lista o a una rename del titolo.
     */
    @Test
    fun `carried decorations survive a second resync by server id`() {
        val streamed = ChatUiState(items = listOf(
            UiMsg(id = "msg_x", role = "assistant", text = "Risposta", gen = MsgGen(tokS = 31.0, outTokens = 40)),
        ))
        val first = Reducer.mergeDecorations(seeded(202L to ("assistant" to "Risposta")), streamed)
        val second = Reducer.mergeDecorations(seeded(202L to ("assistant" to "Risposta")), first)
        assertEquals(31.0, second.items.last().gen?.tokS ?: 0.0, 0.001)
        assertEquals(40, second.items.last().gen?.outTokens)
    }

    @Test
    fun `sources and followups move onto the matching row only`() {
        val streamed = ChatUiState(items = listOf(
            UiMsg(id = "msg_a", role = "assistant", text = "prima", sources = listOf(SourceRef("https://x", "X"))),
            UiMsg(id = "msg_b", role = "assistant", text = "seconda", followups = listOf("segui")),
        ))
        val merged = Reducer.mergeDecorations(
            seeded(
                301L to ("assistant" to "prima"),
                302L to ("assistant" to "seconda"),
                303L to ("assistant" to "terza, non decorata"),
            ),
            streamed,
        )
        assertEquals(listOf("X"), merged.items[0].sources.map { it.title })
        assertEquals(listOf("segui"), merged.items[1].followups)
        assertTrue(merged.items[2].sources.isEmpty() && merged.items[2].followups.isEmpty())
    }

    /** Lo stream parziale e il testo persistito non sono sempre identici char-per-char. */
    @Test
    fun `partial streamed text still matches the persisted row`() {
        val streamed = ChatUiState(items = listOf(
            UiMsg(id = "msg_p", role = "assistant", text = "Inizio risposta", followups = listOf("a")),
        ))
        val merged = Reducer.mergeDecorations(
            seeded(401L to ("assistant" to "Inizio risposta con coda aggiunta dal server")),
            streamed,
        )
        assertEquals(listOf("a"), merged.items.last().followups)
    }

    @Test
    fun `nothing to merge leaves the seeded state untouched`() {
        val seededState = seeded(501L to ("assistant" to "ciao"))
        assertEquals(seededState.items, Reducer.mergeDecorations(seededState, ChatUiState()).items)
        assertEquals(seededState.items, Reducer.mergeDecorations(seededState, seededState).items)
    }
}
