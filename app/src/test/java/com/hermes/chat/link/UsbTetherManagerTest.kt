package com.hermes.chat.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbTetherManagerTest {
    @Test
    fun duplicateRequestMeansTetheringAlreadyActive() {
        assertNull(tetheringFailure(18))
    }

    @Test
    fun otherErrorsRemainVisible() {
        assertEquals("codice 15", tetheringFailure(15))
    }

    @Test
    fun usbTetherInterfacesAreSelectedWithoutMatchingWifi() {
        assertTrue(isUsbTetherInterfaceName("rndis0"))
        assertTrue(isUsbTetherInterfaceName("usb0"))
        assertTrue(isUsbTetherInterfaceName("eth1"))
        assertFalse(isUsbTetherInterfaceName("wlan0"))
        assertFalse(isUsbTetherInterfaceName("lo"))
    }
}
