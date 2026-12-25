package com.hermes.chat.link

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkClientCloseTest {
    @Test
    fun `remote revoke close 4401 maps to terminal revoked not retryable error`() {
        assertEquals(HlkErrorCode.CANCELLED to "revoked", closeEndFor(false, 4401))
    }

    @Test
    fun `other remote closes stay transport failures`() {
        assertEquals(HlkErrorCode.DEVICE_UNREACHABLE to "chiusura remota code=1006",
            closeEndFor(false, 1006))
    }

    @Test
    fun `local close is never a revoke`() {
        assertEquals(HlkErrorCode.CANCELLED to "chiusura locale", closeEndFor(true, 1000))
    }
}
