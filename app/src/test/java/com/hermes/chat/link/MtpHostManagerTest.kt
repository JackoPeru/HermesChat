package com.hermes.chat.link

import android.hardware.usb.UsbConstants
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MtpHostManagerTest {
    @Test
    fun stillImageInterfaceIsMtpCandidate() {
        assertTrue(isMtpInterface(UsbConstants.USB_CLASS_STILL_IMAGE, 1, 1))
    }

    @Test
    fun canonicalAdbInterfaceIsExcluded() {
        assertFalse(isMtpInterface(UsbConstants.USB_CLASS_VENDOR_SPEC, 0x42, 0x01))
    }
}
