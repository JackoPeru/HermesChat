package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Due difetti reali della "Ricerca profunda" scoperti nell'audit di b1e16bf,
 * ora bloccati qui:
 *
 * 1) il toggle era passata PER PARAMETRO dalla UI: la chip si accendeva ma
 *    vm.send() la riceveva falsa (body senza "research", toggle mai più spento).
 *    La regola del turno vive in TurnToggle, che send() legge da sé.
 * 2) la card del report apriva/condivideva un URL /v1/media/ che FUORI dall'app
 *    è protetto da auth (401). Il gateway accetta la chiave via ?token= — il
 *    link della card deve portarlo.
 */
class ResearchTurnTest {

    // ------------------------------------------------------------ turn toggle --

    @Test
    fun `research is off by default and a send without toggle sends nothing`() {
        val t = TurnToggle()
        assertFalse(t.state.value)
        assertFalse(t.snapshotAndClear())
        assertFalse(t.state.value)
    }

    @Test
    fun `a send with research ON captures it and turns it OFF immediately`() {
        val t = TurnToggle()
        t.toggle()
        assertTrue(t.state.value)
        // Lo snapshot si prende PRIMA di avviare la run: da qui il toggle è spento
        // qualunque esito la run abbia (fallita, interrotta, stream che non parte).
        assertTrue(t.snapshotAndClear())
        assertFalse(t.state.value)
        // Il turno dopo non eredita nulla.
        assertFalse(t.snapshotAndClear())
    }

    @Test
    fun `user turning the chip off again stays off`() {
        val t = TurnToggle()
        t.toggle(); t.toggle()
        assertFalse(t.snapshotAndClear())
    }

    // ------------------------------------------------------- openable media --

    private val c = GatewayClient(AppConfig("http://h.example:8642/", "tk-42", ""))

    @Test
    fun `doc card url carries the token so a browser can open it`() {
        assertEquals(
            "http://h.example:8642/v1/media/md-77?token=tk-42",
            c.mediaUrlWithToken("/v1/media/md-77"),
        )
    }

    @Test
    fun `query params are appended not clobbered, data urls untouched`() {
        // Forma "percorso assoluto del gateway": nome + root query, come fa mediaUrl.
        val withRoot = c.mediaUrlWithToken("/srv/appunti/x.md")
        assertTrue(withRoot.startsWith("http://h.example:8642/v1/media/x.md?root="))
        assertTrue(withRoot.contains("&token=tk-42"))
        val data = "data:image/jpeg;base64,AAAA"
        assertEquals(data, c.mediaUrlWithToken(data))
        val noToken = GatewayClient(AppConfig("http://h.example:8642/", "", ""))
        assertEquals("http://h.example:8642/v1/media/m", noToken.mediaUrlWithToken("/v1/media/m"))
    }
}
