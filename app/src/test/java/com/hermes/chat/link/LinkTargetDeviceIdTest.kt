package com.hermes.chat.link

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkTargetDeviceIdTest {
    @Test
    fun `empty target keeps phone as executor`() {
        assertTrue(isValidLinkTargetDeviceId(""))
    }

    @Test
    fun `accepts protocol target ids`() {
        for (id in listOf("win-foreign", "windows_1", "pc:01")) {
            assertTrue(id, isValidLinkTargetDeviceId(id))
        }
    }

    @Test
    fun `rejects spaces slashes unicode and overlong ids`() {
        for (id in listOf("non valido", "pc/windows", "é", "x".repeat(129))) {
            assertFalse(id, isValidLinkTargetDeviceId(id))
        }
    }
}
