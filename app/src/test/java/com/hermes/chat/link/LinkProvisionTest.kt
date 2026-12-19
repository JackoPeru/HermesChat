package com.hermes.chat.link

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkProvisionTest {
    @Test
    fun mapsHubPortToLinkRelay() {
        assertEquals("http://hermes.tail85940c.ts.net:8648/",
            deriveLinkBaseUrl("http://hermes.tail85940c.ts.net:8642/"))
        assertEquals("http://192.168.1.6:8648/",
            deriveLinkBaseUrl("http://192.168.1.6:8642"))
        assertEquals("http://hermes.tail85940c.ts.net:8648/",
            deriveLinkBaseUrl("http://hermes.tail85940c.ts.net:8647/ignored?x=1#f"))
    }

    @Test
    fun alreadyLinkUrlOrReverseProxyKeepsOrigin() {
        assertEquals("http://hermes.tail85940c.ts.net:8648/",
            deriveLinkBaseUrl("http://hermes.tail85940c.ts.net:8648/"))
        assertEquals("https://hub.example.test/",
            deriveLinkBaseUrl("https://hub.example.test/"))
    }
}
