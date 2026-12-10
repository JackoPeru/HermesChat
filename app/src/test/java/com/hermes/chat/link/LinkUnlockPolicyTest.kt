package com.hermes.chat.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Policy pura dello sblocco remoto: validazione PIN (nulla di Android) e
 * codec HLK per l'op `unlock`. Il flusso keyguard vero è verificato solo on
 * device (instrumented / E2E reale), dichiarato e basta.
 */
class LinkUnlockPolicyTest {

    @Test
    fun `pin valido solo se 4-16 cifre`() {
        assertTrue(LinkPinStore.isValidPin("1234"))
        assertTrue(LinkPinStore.isValidPin("1".repeat(16)))
        assertFalse(LinkPinStore.isValidPin(null))
        assertFalse(LinkPinStore.isValidPin(""))
        assertFalse(LinkPinStore.isValidPin("123"))
        assertFalse(LinkPinStore.isValidPin("1".repeat(17)))
        assertFalse(LinkPinStore.isValidPin("12a4"))
        assertFalse(LinkPinStore.isValidPin("12 45"))
    }

    @Test
    fun `op unlock round-trip nel codec`() {
        val env = HlkEnvelope(
            type = HlkType.REQ, sid = "s-1", cid = "c-1", did = "d-1",
            ts = 1.0, deadlineMs = 10_000, op = HlkOp.UNLOCK,
        )
        val decoded = Hlk.decode(Hlk.encode(env))
        assertEquals(HlkOp.UNLOCK, decoded.op)
        assertEquals(10_000L, decoded.deadlineMs)
    }

    @Test
    fun `unlock e' op connessa ma sconosciuta ai livelli precedenti`() {
        // Il wire name deve coincidere esattamente con quello del gateway.
        assertEquals("unlock", HlkOp.UNLOCK.wire)
        assertEquals(HlkOp.UNLOCK, Hlk.decode(
            """{"v":"hlk/0.1","type":"req","sid":"s","cid":"c","did":"d","ts":1.0,"op":"unlock"}""".trimMargin(),
        ).op)
    }
}
