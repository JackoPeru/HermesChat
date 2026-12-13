package com.hermes.chat.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * La promessa dei grant automatici è tutta qui: finestra rispettata (mezzanotte
 * esclusa, wrap incluso), rinnovo sotto margine, e silenzio dopo un "no" manuale.
 */
class LinkAutoGrantTest {

    private val attack = LinkViewModel.ATTACK_SCOPES

    private fun profile(id: String, expiresInMs: Long, scopes: List<String> = attack) =
        LinkActiveProfile(id, scopes, System.currentTimeMillis() + expiresInMs)

    @Test
    fun `notturno 00-07 copre le ore giuste ed esclude il resto`() {
        val cfg = AutoGrantConfig(enabled = true, startHour = 0, endHour = 7)
        assertEquals(true, LinkAutoGrant.inWindow(0, cfg))
        assertEquals(true, LinkAutoGrant.inWindow(3, cfg))
        assertEquals(true, LinkAutoGrant.inWindow(6, cfg))
        assertEquals(false, LinkAutoGrant.inWindow(7, cfg))
        assertEquals(false, LinkAutoGrant.inWindow(23, cfg))
    }

    @Test
    fun `finestra che attraversa la mezzanotte`() {
        val cfg = AutoGrantConfig(enabled = true, startHour = 22, endHour = 6)
        assertEquals(true, LinkAutoGrant.inWindow(23, cfg))
        assertEquals(true, LinkAutoGrant.inWindow(0, cfg))
        assertEquals(true, LinkAutoGrant.inWindow(5, cfg))
        assertEquals(false, LinkAutoGrant.inWindow(6, cfg))
        assertEquals(false, LinkAutoGrant.inWindow(12, cfg))
    }

    @Test
    fun `sempre equivale a endHour 24 e spento non concede mai`() {
        assertEquals(true, LinkAutoGrant.inWindow(15, AutoGrantConfig(true, 0, 24)))
        assertEquals(false, LinkAutoGrant.inWindow(3, AutoGrantConfig(false, 0, 24)))
    }

    @Test
    fun `fuori finestra mai un grant, anche senza profili`() {
        val d = LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), hour = 12,
            nowMs = System.currentTimeMillis(), profiles = emptyList())
        assertEquals(LinkAutoGrant.Action.NONE, d.action)
    }

    @Test
    fun `nessun profilo attacco dentro la finestra concede uno nuovo`() {
        val d = LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), hour = 2,
            nowMs = System.currentTimeMillis(), profiles = emptyList())
        assertEquals(LinkAutoGrant.Action.GRANT, d.action)
    }

    @Test
    fun `profilo fresco non viene toccato, profilo in scadenza si rinnova`() {
        val now = System.currentTimeMillis()
        val fresh = listOf(LinkActiveProfile("ap-1", attack, now + 8 * 60_000))
        assertEquals(LinkAutoGrant.Action.NONE,
            LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), 2, now, fresh).action)
        val stale = listOf(LinkActiveProfile("ap-1", attack, now + 60_000))
        val d = LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), 2, now, stale)
        assertEquals(LinkAutoGrant.Action.RENEW, d.action)
        assertEquals("ap-1", d.profileId)
    }

    @Test
    fun `scope diversi dai nostri non sono di nostra competenza`() {
        val other = listOf(LinkActiveProfile("ap-9", listOf("network.read"),
            System.currentTimeMillis() + 60_000))
        assertEquals(LinkAutoGrant.Action.GRANT,
            LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), 2,
                System.currentTimeMillis(), other).action)
    }

    @Test
    fun `revoca manuale suppressa la renewed per il periodo di silenzio`() {
        val now = System.currentTimeMillis()
        val d = LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), hour = 2,
            nowMs = now, profiles = emptyList(), suppressedUntilMs = now + 10 * 60_000)
        assertEquals(LinkAutoGrant.Action.NONE, d.action)
        // …e riprende da sola quando il silenzio scade.
        assertEquals(LinkAutoGrant.Action.GRANT,
            LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), 2, now,
                emptyList(), suppressedUntilMs = now - 1000).action)
    }

    @Test
    fun `con più profili basta il più fresco a evitare duplicati`() {
        val now = System.currentTimeMillis()
        val profiles = listOf(
            LinkActiveProfile("ap-old", attack, now + 30_000),
            LinkActiveProfile("ap-new", attack, now + 9 * 60_000),
        )
        assertEquals(LinkAutoGrant.Action.NONE,
            LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), 2, now, profiles).action)
    }

    @Test
    fun `dopo un 428 nessun grant e nessun renew finche non c'e consenso nuovo`() {
        val now = System.currentTimeMillis()
        val d = LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), 2, now,
            profiles = emptyList(), consentRequired = true)
        assertEquals(LinkAutoGrant.Action.NONE, d.action)
        val stale = listOf(LinkActiveProfile("ap-1", attack, now + 60_000))
        assertEquals(LinkAutoGrant.Action.NONE,
            LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), 2, now, stale,
                consentRequired = true).action)
    }

    @Test
    fun `il 428 si riconosce dal codice http o dall hint del transport`() {
        assertTrue(LinkAutoGrant.isConsentRequired(428, null))
        assertTrue(LinkAutoGrant.isConsentRequired(0, "approval_required"))
        assertEquals(false, LinkAutoGrant.isConsentRequired(500, null))
        assertEquals(false, LinkAutoGrant.isConsentRequired(500, "device_unreachable"))
    }

    @Test
    fun `profilo con rinnovi esauriti non viene rinnovato, tocca un nuovo consenso`() {
        val now = System.currentTimeMillis()
        val exhausted = listOf(LinkActiveProfile("ap-1", attack, now + 60_000,
            renewals = PROFILE_MAX_RENEWALS))
        val d = LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), 2, now, exhausted)
        assertEquals(LinkAutoGrant.Action.NONE, d.action)
        assertEquals("ap-1", d.profileId) // segnala QUALE profilo è a esaurimento
        // Con rinnovi ancora disponibili il renew normale vale.
        val ok = listOf(LinkActiveProfile("ap-2", attack, now + 60_000, renewals = 0))
        assertEquals(LinkAutoGrant.Action.RENEW,
            LinkAutoGrant.decide(AutoGrantConfig(true, 0, 7), 2, now, ok).action)
    }

    @Test
    fun `renewalsRemaining e null quando il gateway non lo dichiara`() {
        assertEquals(1, LinkActiveProfile("a", attack, 0L, renewals = 1).renewalsRemaining())
        assertEquals(0, LinkActiveProfile("a", attack, 0L, renewals = 5).renewalsRemaining())
        assertEquals(null, LinkActiveProfile("a", attack, 0L).renewalsRemaining())
    }
}
