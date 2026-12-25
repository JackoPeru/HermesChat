package com.hermes.chat.link

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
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

    @Test
    fun arpParserKeepsOnlyCompleteUsbNeighbors() {
        val entry = parseArpEntry("10.26.58.217 0x1 0x2 02:00:00:00:00:01 00 rndis0")!!
        assertEquals("10.26.58.217", entry["ip"]?.toString()?.trim('"'))
        assertEquals("02:00:00:00:00:01", entry["mac"]?.toString()?.trim('"'))
        assertNull(parseArpEntry("10.26.58.218 0x1 0x0 00:00:00:00:00:00 00 rndis0"))
        assertNull(parseArpEntry("192.168.1.2 0x1 0x2 02:00:00:00:00:02 00 wlan0"))
    }

    @Test
    fun tetheringNeedsAndroid12AndWriteSettings() {
        assertTrue(tetheringPreconditionError(30, true)!!.contains("Android 12"))
        assertTrue(tetheringPreconditionError(31, false)!!.contains("Modifica impostazioni"))
        assertNull(tetheringPreconditionError(31, true))
    }

    @Test
    fun arpReadFailureIsReportedInsteadOfSilentEmpty() {
        val ok = buildTetherInspection(JsonArray(emptyList()), emptyList())
        assertNull(ok["neighbors_error"])
        assertEquals("[]", ok["neighbors"].toString())
        val denied = buildTetherInspection(
            JsonArray(emptyList()), emptyList(),
            "FileNotFoundException: /proc/net/arp: open failed: EACCES (Permission denied)",
        )
        assertEquals(
            "FileNotFoundException: /proc/net/arp: open failed: EACCES (Permission denied)",
            (denied["neighbors_error"] as? JsonPrimitive)?.content,
        )
    }
}
