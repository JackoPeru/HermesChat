package com.hermes.chat

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Chip follow-up persistenti: sopravvivono a riavvio app e cambio chat finché
 * l'ultimo messaggio è dell'agente; spariscono al primo prompt dell'utente.
 */
class FollowupPersistenceTest {

    private val anchor = FollowupAnchor(
        text = "Ecco la risposta",
        followups = listOf("Approfondisci", "Fammi un esempio", "Riassumi"),
    )

    private fun history(vararg pairs: Pair<Long, Pair<String, String>>): ChatUiState =
        Reducer.seeded(pairs.map { (id, r) ->
            MsgRow(id = id, role = r.first, content = JsonPrimitive(r.second), timestamp = id.toDouble())
        })

    @Test
    fun `stored followups are reattached to the last agent reply`() {
        val chat = history(
            1L to ("user" to "spiega X"),
            2L to ("assistant" to "Ecco la risposta completa del turno"),
        )
        val got = Reducer.applyStoredFollowups(chat, anchor)
        assertEquals(anchor.followups, got.items.last().followups)
        assertTrue("il messaggio utente resta senza chip", got.items.first().followups.isEmpty())
    }

    @Test
    fun `no chip when the last message is the user`() {
        val chat = history(
            1L to ("assistant" to "Ecco la risposta"),
            2L to ("user" to "nuovo prompt"),
        )
        val got = Reducer.applyStoredFollowups(chat, anchor)
        assertTrue(got.items.all { it.followups.isEmpty() })
    }

    @Test
    fun `no chip when the last agent reply is a different one`() {
        val chat = history(
            1L to ("user" to "altra domanda"),
            2L to ("assistant" to "Risposta nuova, tutt'altra cosa"),
        )
        val got = Reducer.applyStoredFollowups(chat, anchor)
        assertTrue(got.items.all { it.followups.isEmpty() })
    }

    @Test
    fun `no chip when a notice follows the answer`() {
        val chat = history(
            1L to ("assistant" to "Ecco la risposta"),
            2L to ("user" to "[Cronjob \"recap\"] riepilogo automatico"),
        )
        val got = Reducer.applyStoredFollowups(chat, anchor)
        assertTrue(got.items.all { it.followups.isEmpty() })
    }

    @Test
    fun `sending a prompt clears the chips of the previous turn`() {
        val chat = Reducer.applyStoredFollowups(
            history(1L to ("assistant" to "Ecco la risposta")), anchor,
        )
        val sent = Reducer.appendUser(chat, "nuova domanda")
        assertTrue(sent.items.all { it.followups.isEmpty() })
    }

    @Test
    fun `followup anchor roundtrips through the cache store`() {
        val store = CacheStore(kotlin.io.path.createTempDirectory("hc-fu").toFile())
        assertNull(store.loadFollowup("s1"))
        store.saveFollowup("s1", anchor)
        assertEquals(anchor, store.loadFollowup("s1"))
        store.clearFollowup("s1")
        assertNull(store.loadFollowup("s1"))
    }
}
