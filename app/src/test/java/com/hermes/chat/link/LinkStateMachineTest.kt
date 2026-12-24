package com.hermes.chat.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Macchina a stati del client Link: transizioni valide, transizioni illegali,
 * `revoked` non riattivabile, riconnessione solo su richiesta utente (mai dal
 * transport: qui l'unico modo di uscire da ERROR è ConnectRequested esplicito).
 */
class LinkStateMachineTest {

    @Test
    fun happyPathConnectActiveDisconnect() {
        val m = LinkStateMachine()
        assertEquals(LinkSessionState.IDLE, m.state)
        m.apply(LinkEvent.ConnectRequested)
        assertEquals(LinkSessionState.PAIRING, m.state)
        m.apply(LinkEvent.SessionEstablished)
        assertEquals(LinkSessionState.ACTIVE, m.state)
        m.apply(LinkEvent.DisconnectRequested) // disconnessione volontaria
        assertEquals(LinkSessionState.IDLE, m.state)
    }

    @Test
    fun errorAllowsRetryOnlyViaConnectRequested() {
        val m = LinkStateMachine()
        m.apply(LinkEvent.ConnectRequested)
        m.apply(LinkEvent.TransportFailed(HlkErrorCode.DEVICE_UNREACHABLE, "cabla caduto"))
        assertEquals(LinkSessionState.ERROR, m.state)
        // nessun percorso SessionEstablished diretto da ERROR (niente auto-reconnect)
        assertThrows(LinkTransitionException::class.java) { m.apply(LinkEvent.SessionEstablished) }
        m.apply(LinkEvent.ConnectRequested) // richiesta utente esplicita
        assertEquals(LinkSessionState.PAIRING, m.state)
    }

    @Test
    fun revokedIsTerminalFromEveryLiveState() {
        for (path in listOf(
            listOf(LinkEvent.ConnectRequested),
            listOf(LinkEvent.ConnectRequested, LinkEvent.SessionEstablished),
            listOf(LinkEvent.ConnectRequested,
                LinkEvent.TransportFailed(HlkErrorCode.SESSION_EXPIRED, "lease")),
            emptyList<LinkEvent>(),
        )) {
            val m = LinkStateMachine()
            path.forEach { m.apply(it) }
            m.apply(LinkEvent.Revoked("emergency stop"))
            assertEquals(LinkSessionState.REVOKED, m.state)
            // da REVOKED si riparte solo con una nuova sessione esplicita
            m.apply(LinkEvent.ConnectRequested)
            assertEquals(LinkSessionState.PAIRING, m.state)
            assertThrows(LinkTransitionException::class.java) { m.apply(LinkEvent.DisconnectRequested) }
            m.apply(LinkEvent.Revoked("di nuovo"))
            assertEquals(LinkSessionState.REVOKED, m.state)
            assertThrows(LinkTransitionException::class.java) { m.apply(LinkEvent.SessionEstablished) }
            assertThrows(LinkTransitionException::class.java) {
                m.apply(LinkEvent.TransportFailed(HlkErrorCode.INTERNAL, "tardo"))
            }
        }
    }

    @Test
    fun rejectsInvalidTransitions() {
        val idle = LinkStateMachine()
        assertThrows(LinkTransitionException::class.java) { idle.apply(LinkEvent.SessionEstablished) }
        assertThrows(LinkTransitionException::class.java) {
            idle.apply(LinkEvent.TransportFailed(HlkErrorCode.TIMEOUT, null))
        }
        assertThrows(LinkTransitionException::class.java) { idle.apply(LinkEvent.DisconnectRequested) }

        val active = LinkStateMachine()
        active.apply(LinkEvent.ConnectRequested)
        active.apply(LinkEvent.SessionEstablished)
        // da ACTIVE non si "ri-connette": sarebbe una seconda sessione sovrapposta
        assertThrows(LinkTransitionException::class.java) { active.apply(LinkEvent.ConnectRequested) }
        assertThrows(LinkTransitionException::class.java) { active.apply(LinkEvent.SessionEstablished) }
        // e da ACTIVE un TransportFailed porta a ERROR, non a IDLE
        active.apply(LinkEvent.TransportFailed(HlkErrorCode.DEVICE_UNREACHABLE, "usb detach"))
        assertEquals(LinkSessionState.ERROR, active.state)
    }

    @Test
    fun pairingCanAlsoBeRevokedMidFlight() {
        val m = LinkStateMachine()
        m.apply(LinkEvent.ConnectRequested)
        m.apply(LinkEvent.Revoked("revoca durante il pairing"))
        assertEquals(LinkSessionState.REVOKED, m.state)
    }

    @Test
    fun canApplyMatchesApply() {
        val m = LinkStateMachine()
        assertTrue(m.canApply(LinkEvent.ConnectRequested))
        assertFalse(m.canApply(LinkEvent.SessionEstablished))
        assertFalse(m.canApply(LinkEvent.DisconnectRequested))
        m.apply(LinkEvent.ConnectRequested)
        m.apply(LinkEvent.SessionEstablished)
        assertTrue(m.canApply(LinkEvent.DisconnectRequested))
        assertTrue(m.canApply(LinkEvent.Revoked(null)))
        // canApply non deve mutare lo stato (sondaggio, non applicazione)
        m.canApply(LinkEvent.Revoked(null))
        assertEquals(LinkSessionState.ACTIVE, m.state)
    }
}
