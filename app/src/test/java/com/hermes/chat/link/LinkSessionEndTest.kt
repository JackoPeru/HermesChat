package com.hermes.chat.link

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkSessionEndTest {
    @Test
    fun `cancelled close after emergency stop is already handled`() {
        assertTrue(isLocalCloseAlreadyHandled(LinkSessionState.REVOKED, HlkErrorCode.CANCELLED))
    }

    @Test
    fun `cancelled close after caller applied transport failure is already handled`() {
        assertTrue(isLocalCloseAlreadyHandled(LinkSessionState.ERROR, HlkErrorCode.CANCELLED))
    }

    @Test
    fun `cancelled close on a live or pairing session is still a transport failure`() {
        assertFalse(isLocalCloseAlreadyHandled(LinkSessionState.ACTIVE, HlkErrorCode.CANCELLED))
        assertFalse(isLocalCloseAlreadyHandled(LinkSessionState.PAIRING, HlkErrorCode.CANCELLED))
    }

    @Test
    fun `non cancelled closes are never swallowed`() {
        assertFalse(isLocalCloseAlreadyHandled(LinkSessionState.REVOKED, HlkErrorCode.DEVICE_UNREACHABLE))
        assertFalse(isLocalCloseAlreadyHandled(LinkSessionState.ERROR, HlkErrorCode.INTERNAL))
    }

    @Test
    fun `session over includes error so the foreground service is stopped`() {
        assertTrue(isSessionOver(LinkSessionState.IDLE))
        assertTrue(isSessionOver(LinkSessionState.ERROR))
        assertTrue(isSessionOver(LinkSessionState.REVOKED))
        assertFalse(isSessionOver(LinkSessionState.PAIRING))
        assertFalse(isSessionOver(LinkSessionState.ACTIVE))
    }

    @Test
    fun `discarded transport failure is noise only on a closed session`() {
        assertTrue(isDiscardedFailureNoise(LinkSessionState.REVOKED))
        assertTrue(isDiscardedFailureNoise(LinkSessionState.ERROR))
        assertFalse(isDiscardedFailureNoise(LinkSessionState.IDLE))
        assertFalse(isDiscardedFailureNoise(LinkSessionState.PAIRING))
        assertFalse(isDiscardedFailureNoise(LinkSessionState.ACTIVE))
    }
}
