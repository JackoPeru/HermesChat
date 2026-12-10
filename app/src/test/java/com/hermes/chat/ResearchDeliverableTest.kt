package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Evento SSE `research.deliverable` (Ricerca profonda): arriva DOPO
 * assistant.completed e PRIMA di run.completed, con
 * {session_id, message_id, filename, media_id, media_url, size, mime_type}.
 *
 * Regola di prodotto testata qui: la card è un'AGGIUNTA al messaggio, il testo
 * del report resta il contenuto della risposta. Il replay attaccato di
 * /v1/runs/{id}/events può riconsegnare lo stesso evento: la card non deve
 * raddoppiare.
 */
class ResearchDeliverableTest {

    private fun ev(json: String) = requireNotNull(parseSseData(json)) { "parseSseData: $json" }

    private val deliverable =
        """{"type":"research.deliverable","session_id":"s-1","message_id":"m-1",
           "filename":"research-20261210-2311-a1b2c3d4.md","media_id":"md-77",
           "media_url":"/v1/media/md-77","size":18432,"mime_type":"text/markdown"}"""

    private fun settledChat(): ChatUiState {
        var s = ChatUiState()
        s = Reducer.apply(s, ev("""{"type":"run.started","run_id":"r-1"}"""))
        s = Reducer.apply(s, ev("""{"type":"message.started","message_id":"m-1","run_id":"r-1"}"""))
        s = Reducer.apply(s, ev("""{"type":"assistant.delta","message_id":"m-1","delta":"# Report\nfonte: x","run_id":"r-1"}"""))
        s = Reducer.apply(s, ev("""{"type":"assistant.completed","message_id":"m-1","run_id":"r-1"}"""))
        return s
    }

    @Test
    fun `deliverable payload parses exactly the gateway keys`() {
        val e = ev(deliverable)
        assertEquals("research.deliverable", e.type)
        val d = e.doc!!
        assertEquals("m-1", d.messageId)
        assertEquals("research-20261210-2311-a1b2c3d4.md", d.filename)
        assertEquals("/v1/media/md-77", d.mediaUrl)
        assertEquals("md-77", d.mediaId)
        assertEquals(18432L, d.size)
        assertEquals("text/markdown", d.mime)
    }

    @Test
    fun `doc without media_url is not parsed`() {
        // media_url è l'unico campo senza cui la card non ha nulla da aprire.
        assertNull(ev("""{"type":"research.deliverable","message_id":"m-1","filename":"x.md"}""").doc)
    }

    @Test
    fun `doc lands on the settled message and the text is untouched`() {
        var s = settledChat()
        val before = s.items.first { it.id == "m-1" }.text
        s = Reducer.apply(s, ev(deliverable))
        val msg = s.items.first { it.id == "m-1" }
        assertEquals(before, msg.text)
        assertEquals(1, msg.docs.size)
        assertEquals("/v1/media/md-77", msg.docs[0].mediaUrl)
        // run.completed non deve perdere la card: assesta gli stati, non i contenuti.
        s = Reducer.apply(s, ev("""{"type":"run.completed","run_id":"r-1"}"""))
        assertEquals(1, s.items.first { it.id == "m-1" }.docs.size)
    }

    @Test
    fun `replayed deliverable does not duplicate the card`() {
        var s = settledChat()
        s = Reducer.apply(s, ev(deliverable))
        s = Reducer.apply(s, ev(deliverable))
        assertEquals(1, s.items.first { it.id == "m-1" }.docs.size)
    }

    @Test
    fun `two different docs on one message both stay`() {
        var s = settledChat()
        s = Reducer.apply(s, ev(deliverable))
        s = Reducer.apply(s, ev("""{"type":"research.deliverable","message_id":"m-1",
            "filename":"appendice.md","media_id":"md-78","media_url":"/v1/media/md-78","size":512}"""))
        assertEquals(2, s.items.first { it.id == "m-1" }.docs.size)
    }

    @Test
    fun `unknown message id falls back to the last assistant message`() {
        // Un deliverable che arriva su un id non presente (riplay parziale) non va
        // perso: si aggancia all'ultima risposta, che è l'unica a cui appartiene.
        var s = settledChat()
        s = Reducer.apply(s, ev(deliverable.replace("\"m-1\"", "\"m-9\"")))
        assertEquals(1, s.items.last { it.role == "assistant" }.docs.size)
    }

    @Test
    fun `deliverable on an empty chat changes nothing`() {
        val s = Reducer.apply(ChatUiState(), ev(deliverable))
        assertTrue(s.items.isEmpty())
    }

    @Test
    fun `dedup key falls back to url then filename`() {
        assertEquals("md-77", DocRef("m", "f", "/v1/media/md-77", mediaId = "md-77").dedupKey())
        assertEquals("/v1/media/md-77", DocRef("m", "f", "/v1/media/md-77").dedupKey())
        assertEquals("f.md", DocRef("m", "f.md", "").dedupKey())
    }
}
