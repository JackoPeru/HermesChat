package com.hermes.chat.link

import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkRelayServerTest {
    @Test
    fun pairingAndByteForwardingWork() {
        val upstreamPort = freePort()
        val relayPort = freePort()
        val pairingPort = freePort()
        val upstream = ServerSocket(upstreamPort)
        val upstreamThread = thread {
            upstream.accept().use { socket ->
                val input = socket.getInputStream()
                val output = socket.getOutputStream()
                val buffer = ByteArray(4)
                val count = input.read(buffer)
                if (count > 0) {
                    output.write(buffer, 0, count)
                    output.flush()
                }
            }
        }
        val relay = LinkRelayServer(
            gatewayUrl = "ws://127.0.0.1:$upstreamPort",
            key = "dk-test",
            relayPort = relayPort,
            pairingPort = pairingPort,
        )
        try {
            relay.start()
            relay.setPairing("ls-test")

            Socket("127.0.0.1", pairingPort).use { socket ->
                socket.getOutputStream().write(
                    "GET /v1/link/pairing HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray(),
                )
                val response = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(response.contains("ls-test"))
                assertTrue(response.contains("dk-test"))
            }

            Socket("127.0.0.1", relayPort).use { socket ->
                socket.getOutputStream().write("ping".toByteArray())
                socket.getOutputStream().flush()
                val response = ByteArray(4)
                var offset = 0
                while (offset < response.size) {
                    val count = socket.getInputStream().read(response, offset, response.size - offset)
                    if (count < 0) break
                    offset += count
                }
                assertEquals("ping", String(response, Charsets.UTF_8))
            }
        } finally {
            relay.close()
            upstream.close()
            upstreamThread.join(2_000)
        }
    }

    @Test
    fun activeEntryRegistrationTriggersPhoneConnection() {
        val entryPort = freePort()
        val pairingPort = freePort()
        val relayPort = freePort()
        val upstreamPort = freePort()
        val upstream = ServerSocket(upstreamPort)
        val listener = ServerSocket(entryPort)
        val triggered = CountDownLatch(1)
        val listenerThread = thread(isDaemon = true) {
            try {
                listener.accept().use { socket ->
                    if (socket.getInputStream().read() == 1) triggered.countDown()
                }
            } catch (_: Exception) {
            }
        }
        val relay = LinkRelayServer(
            gatewayUrl = "ws://127.0.0.1:$upstreamPort",
            key = "dk-test",
            relayPort = relayPort,
            pairingPort = pairingPort,
        )
        try {
            relay.start()
            relay.setPairing("ls-test")
            val body = """{"sid":"ls-test","key":"dk-test","port":$entryPort}"""
            Socket("127.0.0.1", pairingPort).use { socket ->
                val request = "POST /v1/link/pairing HTTP/1.1\r\nHost: localhost\r\n" +
                    "Content-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body"
                socket.getOutputStream().write(request.toByteArray())
                val response = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(response.contains("200 OK"))
                assertTrue(response.contains("\"ok\":true"))
            }
            assertTrue(triggered.await(3, TimeUnit.SECONDS))
        } finally {
            relay.close()
            listener.close()
            upstream.close()
            listenerThread.join(2_000)
        }
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }
}
