package com.hermes.chat.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TableLayoutTest {
    @Test
    fun `wide tables become cards only on narrow screens`() {
        assertTrue(tableUsesCards(5, 328))
        assertTrue(tableUsesCards(3, 400))
        assertFalse(tableUsesCards(5, 520))
        assertFalse(tableUsesCards(5, 600))
        assertFalse(tableUsesCards(2, 328))
    }
}
