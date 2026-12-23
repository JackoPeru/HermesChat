package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lista unificata di tutti i bot: merge, tag del profilo, chiavi e ordine.
 * Regole contratte: ogni riga sa da quale profilo arriva; lo stesso id su due
 * profili sono due righe distinte; l'ordine è per attività (come il server).
 */
class UnifiedSessionListTest {

    private fun row(id: String, at: Double, profile: String = "", title: String? = null) =
        SessionRow(id = id, title = title ?: "t-$id", started_at = at, botProfile = profile)

    @Test
    fun `righe di profili diversi finiscono in un unica lista ordinata per attivita`() {
        val merged = mergeSessionLists(
            mapOf(
                "" to listOf(row("a", 100.0), row("b", 300.0)),
                "penna" to listOf(row("c", 200.0)),
            )
        )
        assertEquals(listOf("b", "c", "a"), merged.map { it.id })
        assertEquals(listOf("", "penna", ""), merged.map { it.botProfile })
    }

    @Test
    fun `il tag del profilo viene applicato alle righe lette da quel profilo`() {
        // Il gateway non conosce botProfile: le righe grezze arrivano senza tag.
        val merged = mergeSessionLists(mapOf("scultore" to listOf(row("x", 1.0))))
        assertEquals("scultore", merged.single().botProfile)
    }

    @Test
    fun `lo stesso id su due profili resta distintivo e non collide`() {
        val merged = mergeSessionLists(
            mapOf(
                "" to listOf(row("same", 100.0)),
                "penna" to listOf(row("same", 100.0)),
            )
        )
        assertEquals(2, merged.size)
        val keys = merged.map { it.listKey() }
        assertEquals(2, keys.distinct().size)
        assertTrue("same" in keys && "penna/same" in keys)
    }

    @Test
    fun `righe con id vuoto non entrano nella lista`() {
        val merged = mergeSessionLists(mapOf("" to listOf(row("", 100.0)), "penna" to listOf(row("ok", 1.0))))
        assertEquals(listOf("ok"), merged.map { it.id })
    }

    @Test
    fun `last_active comanda l'ordine, lo started_at è il fallback`() {
        val old = SessionRow(id = "vecchia-la", started_at = 1.0, last_active = 900.0)
        val merged = mergeSessionLists(
            mapOf("" to listOf(row("b", 500.0)), "penna" to listOf(old))
        )
        assertEquals("vecchia-la", merged.first().id)
    }

    @Test
    fun `ridipingere una riga già taggata non cambia profilo`() {
        // Il refresh può ricostruire la mappa passando righe già taggate (kept):
        // il tag deve restare quello del profilo della mappa, non sovrascriversi.
        val tagged = row("k", 10.0, profile = "penna")
        val merged = mergeSessionLists(mapOf("penna" to listOf(tagged)))
        assertEquals("penna", merged.single().botProfile)
    }

    @Test
    fun `apertura di una chat standard usa il profilo della riga non il bot attivo`() {
        val rows = listOf(row("vecchia", 1.0), row("altra", 2.0, profile = "coder"))
        assertEquals("", sessionProfileFor(rows, "vecchia", explicitProfile = null, currentProfile = "coder"))
    }

    @Test
    fun `profilo esplicito vuoto distingue lo stesso id tra due bot`() {
        val rows = listOf(row("same", 1.0), row("same", 1.0, profile = "coder"))
        assertEquals("", sessionProfileFor(rows, "same", explicitProfile = "", currentProfile = "coder"))
        assertEquals("coder", sessionProfileFor(rows, "same", explicitProfile = "coder", currentProfile = ""))
    }

    @Test
    fun `senza riga nota si usa il bot attivo`() {
        assertEquals("coder", sessionProfileFor(emptyList(), "new", null, "coder"))
    }
}
