package com.hermes.chat.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkTargetSelectionTest {
    private val phone = "android-phone"

    @Test
    fun blankTargetIsAutomaticAndDoesNotShowPhoneAsTarget() {
        assertTrue(automaticLinkTarget("", phone))
        assertEquals("in attesa del dispositivo", displayLinkTarget("", phone, null))
    }

    @Test
    fun phoneIdSavedAsTargetStillSelectsAutomaticMode() {
        assertTrue(automaticLinkTarget(phone, phone))
        assertEquals("in attesa del dispositivo", displayLinkTarget(phone, phone, null))
    }

    @Test
    fun attachedDeviceIdReplacesPendingLabel() {
        assertEquals("windows-pc", displayLinkTarget("", phone, "windows-pc"))
        assertEquals("tablet-7", displayLinkTarget("", phone, "tablet-7"))
    }

    @Test
    fun explicitExternalTargetIsNotAutomatic() {
        assertFalse(automaticLinkTarget("windows-pc", phone))
        assertEquals("windows-pc", displayLinkTarget("windows-pc", phone, null))
    }

    @Test
    fun automaticTargetDoesNotBlockSessionStartup() {
        assertFalse(shouldWaitForExecutor(true, null, phone))
    }

    @Test
    fun manualTargetStillWaitsForItsExecutor() {
        assertTrue(shouldWaitForExecutor(false, "windows-pc", phone))
        assertFalse(shouldWaitForExecutor(false, phone, phone))
    }
}
