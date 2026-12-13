package com.hermes.chat.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parsing list_profiles: la regola è "mostrare solo ciò che il gateway attesta
 * attivo". nowMs è iniettato: nessun orologio reale nel test.
 */
class LinkProfileParseTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun obj(s: String) = json.parseToJsonElement(s) as JsonObject

    @Test
    fun `profili attivi diventano scadenze assolutizzate`() {
        val payload = obj(
            """{"profiles":[
               {"profile_id":"ap-1","scopes":["network.read","terminal.execute"],
                "expires_in_s":420.5,"renewals":1},
               {"profile_id":"ap-2","scopes":["screen.read"],"expires_in_s":9.0,"renewals":0}]}""",
        )
        val out = parseProfiles(payload, nowMs = 1_000_000L)
        assertEquals(2, out.size)
        assertEquals("ap-1", out[0].id)
        assertEquals(listOf("network.read", "terminal.execute"), out[0].scopes)
        // 1_000_000 + 420.5s in ms = 1_420_500
        assertEquals(1_420_500L, out[0].expiresAtMs)
    }

    @Test
    fun `profili gia scaduti o senza id non si mostrano`() {
        val payload = obj(
            """{"profiles":[
               {"profile_id":"ap-ok","scopes":[],"expires_in_s":12.0},
               {"profile_id":"ap-zero","scopes":["x"],"expires_in_s":0.0},
               {"profile_id":"ap-neg","scopes":["x"],"expires_in_s":-3.0},
               {"scopes":["orfano"],"expires_in_s":30.0}]}""",
        )
        val out = parseProfiles(payload, nowMs = 5_000L)
        assertEquals(listOf("ap-ok"), out.map { it.id })
    }

    @Test
    fun `renewals arriva dal gateway quando c'e, altrove e null non zero`() {
        val payload = obj(
            """{"profiles":[
               {"profile_id":"ap-a","scopes":["network.read"],"expires_in_s":300.0,"renewals":2},
               {"profile_id":"ap-b","scopes":["network.read"],"expires_in_s":300.0}]}""",
        )
        val out = parseProfiles(payload, nowMs = 0L)
        assertEquals(2, out[0].renewals)
        assertEquals(null, out[1].renewals) // non dichiarato: la UI dirà "non dichiarato"
        assertEquals(0, out[0].renewalsRemaining())
    }

    @Test
    fun `payload vuoto o malformato produce lista vuota, mai errori`() {
        assertTrue(parseProfiles(obj("""{"profiles":[]}"""), 0L).isEmpty())
        assertTrue(parseProfiles(obj("""{}"""), 0L).isEmpty())
        assertTrue(parseProfiles(obj("""{"profiles":[{"expires_in_s":5}]}"""), 0L).isEmpty())
    }

    @Test
    fun `liveAttackProfiles filtra solo la scadenza locale`() {
        val state = LinkUiState(attackProfiles = listOf(
            LinkActiveProfile("vivo", listOf("a"), 10_000L),
            LinkActiveProfile("morto", listOf("b"), 9_000L),
        ))
        assertEquals(listOf("vivo"), state.liveAttackProfiles(nowMs = 9_500L).map { it.id })
        assertTrue(state.liveAttackProfiles(nowMs = 20_000L).isEmpty())
    }
}
