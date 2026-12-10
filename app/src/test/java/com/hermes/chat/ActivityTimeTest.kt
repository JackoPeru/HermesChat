package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.GregorianCalendar

/**
 * Tempi del feed attività: il gateway EMETTE offset espliciti diversi anche nella
 * stessa risposta (verificato su GET /api/activity live 2026-12-11: cron attivi a
 * "+01:00", un paused a "+00:00", microsecondi su last_run_at). L'etichetta
 * "prossimo tra N h" deve nascere dall'istante ASSOLUTO, non dall'orologio del
 * telefono: questi casi fallivano con il parser che scartava l'offset.
 */
class ActivityTimeTest {

    @Test
    fun `same instant with different offsets parses equal`() {
        val a = isoToMillis("2026-12-15T22:00:00+01:00")
        val b = isoToMillis("2026-12-15T21:00:00Z")
        val c = isoToMillis("2026-12-15T21:00:00+00:00")
        assertNotNull(a); assertEquals(a, b); assertEquals(a, c)
    }

    @Test
    fun `compact offset is accepted`() {
        assertEquals(isoToMillis("2026-12-15T22:00:00+01:00"), isoToMillis("2026-12-15T22:00:00+0100"))
    }

    @Test
    fun `fractional seconds do not break the parse and are truncated to the minute`() {
        // Forma reale del campo last_run_at.
        assertEquals(
            isoToMillis("2026-12-11T00:30:00+01:00"),
            isoToMillis("2026-12-11T00:30:41.526879+01:00"),
        )
    }

    @Test
    fun `relative labels follow the absolute instant whatever the device timezone`() {
        val now = isoToMillis("2026-12-15T20:00:00Z")!!
        // 22:00+01:00 = 21:00Z → 1 h, NON 2 h (l'offset ignorato darebbe 2).
        assertEquals("tra 1 h", relFuture("2026-12-15T22:00:00+01:00", now))
        // 22:00+00:00 = 22:00Z → 2 h veri.
        assertEquals("tra 2 h", relFuture("2026-12-15T22:00:00+00:00", now))
        // Passato: nessuna etichetta.
        assertNull(relFuture("2026-12-15T19:00:00Z", now))
        val last = isoToMillis("2026-12-11T00:30:00+01:00")!!
        assertEquals("10 min fa", relPast("2026-12-11T00:30:41.526879+01:00", last + 10 * 60_000))
    }

    @Test
    fun `timestamp without offset stays device-local`() {
        val expected = GregorianCalendar(2026, 11, 15, 22, 0).time.time
        assertEquals(expected, isoToMillis("2026-12-15T22:00"))
    }

    @Test
    fun `unpredictable shapes give no label, never a guess`() {
        assertNull(isoToMillis(null))
        assertNull(isoToMillis(""))
        assertNull(isoToMillis("ciao"))
        assertNull(isoToMillis("2026-12-15 22:00"))
        assertNull(isoToMillis("2026-12-15T22:00:00+01000"))
        assertNull(relFuture("ciao", System.currentTimeMillis()))
    }
}
