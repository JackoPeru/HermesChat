package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Reasoning streaming: l'hub emette `assistant.reasoning` con delta per token
 * (come assistant.delta). Il reducer li accumula SUL messaggio assistant in
 * streaming, senza creare righe separate. Il vecchio `reasoning.available`
 * (preview a fine turno) resta accettato SOLO come fallback se nessun delta è
 * arrivato — mai due volte.
 */
class ReasoningStreamTest {

    private fun ev(json: String) = requireNotNull(parseSseData(json)) { "parseSseData: $json" }

    @Test
    fun `reasoning deltas accumulate on the streaming assistant message`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"run_1","message_id":"m1"}"""))
        state = Reducer.apply(state, ev("""{"type":"message.started","message_id":"m1"}"""))
        for (d in listOf("Pe", "nso ", "alla ")) {
            state = Reducer.apply(state, ev("""{"type":"assistant.reasoning","message_id":"m1","delta":"$d"}"""))
        }
        // body: niente ancora
        var a = state.items.last { it.role == "assistant" }
        assertEquals("", a.text)
        assertEquals("Penso alla ", a.reasoning)
        assertEquals("streaming", a.state)
        state = Reducer.apply(state, ev("""{"type":"assistant.reasoning","message_id":"m1","delta":"risposta."}"""))
        state = Reducer.apply(state, ev("""{"type":"assistant.delta","message_id":"m1","delta":"Ecco."}"""))
        a = state.items.last { it.role == "assistant" }
        assertEquals("Penso alla risposta.", a.reasoning)
        assertEquals("Ecco.", a.text)
    }

    @Test
    fun `reasoning available is a fallback only when no deltas arrived`() {
        // Server vecchio: solo la preview a fine turno.
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"run_1","message_id":"m1"}"""))
        state = Reducer.apply(state, ev("""{"type":"message.started","message_id":"m1"}"""))
        state = Reducer.apply(state, ev("""{"type":"reasoning.available","text":"preview breve"}"""))
        var a = state.items.last { it.role == "assistant" }
        assertEquals("preview breve", a.reasoning)

        // Server nuovo: con i delta la preview NON deve duplicare.
        var s2 = ChatUiState()
        s2 = Reducer.apply(s2, ev("""{"type":"run.started","run_id":"run_1","message_id":"m1"}"""))
        s2 = Reducer.apply(s2, ev("""{"type":"message.started","message_id":"m1"}"""))
        s2 = Reducer.apply(s2, ev("""{"type":"assistant.reasoning","message_id":"m1","delta":"delta reale"}"""))
        s2 = Reducer.apply(s2, ev("""{"type":"reasoning.available","text":"delta reale (trascina oltre il taglio)"}"""))
        a = s2.items.last { it.role == "assistant" }
        assertEquals("delta reale", a.reasoning)
    }

    @Test
    fun `history rows expose persisted reasoning to the UI`() {
        val rows = listOf(
            MsgRow(role = "user", content = kotlinx.serialization.json.JsonPrimitive("ciao")),
            MsgRow(role = "assistant", content = kotlinx.serialization.json.JsonPrimitive("risposta"),
                reasoning_content = "pensiero persistito"),
        )
        val items = Reducer.historyItems(rows)
        assertEquals("pensiero persistito", items[1].reasoning)
        assertEquals("risposta", items[1].text)
    }
}
