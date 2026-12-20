package com.hermes.chat.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
