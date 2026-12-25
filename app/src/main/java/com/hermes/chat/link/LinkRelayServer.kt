package com.hermes.chat.link

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import javax.net.ssl.SSLSocketFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.concurrent.thread

/**
 * Access point locale del telefono per un executor collegato via USB tether/LAN.
 * Il pairing HTTP espone solo SID e chiave device-scoped; il proxy forwarding
 * preserva l'handshake WebSocket e le credenziali già presenti nel frame.
 */
class LinkRelayServer(
    private val gatewayUrl: String,
    private val key: String,
    private val relayPort: Int = 8649,
    private val pairingPort: Int = 8650,
) {
    @Volatile private var sid: String = ""
    @Volatile private var closed: Boolean = false
    @Volatile private var entryInFlight: Boolean = false
    private val entryLock = Any()
    private var relayServer: ServerSocket? = null
    private var pairingServer: ServerSocket? = null
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()

    fun setPairing(sessionId: String) {
        sid = sessionId
        synchronized(entryLock) { entryInFlight = false }
    }

    fun start() {
        if (closed) return
        val gateway = URI(gatewayUrl)
        require(!gateway.host.isNullOrBlank()) { "gateway URL senza host" }
        try {
            relayServer = ServerSocket(relayPort)
            pairingServer = ServerSocket(pairingPort)
        } catch (t: Throwable) {
            close()
            throw t
        }
        val relay = relayServer!!
        val pairing = pairingServer!!
        thread(name = "hlk-relay-accept", isDaemon = true) { acceptLoop(relay, gateway) }
        thread(name = "hlk-pairing-accept", isDaemon = true) { acceptLoop(pairing, null) }
    }

    fun close() {
        closed = true
        closeQuietly(relayServer)
        closeQuietly(pairingServer)
        relayServer = null
        pairingServer = null
        for (socket in sockets) closeQuietly(socket)
        sockets.clear()
    }

    private fun acceptLoop(server: ServerSocket, gateway: URI?) {
        while (!closed) {
            val socket = try {
                server.accept()
            } catch (_: Exception) {
                if (closed) break else continue
            }
            sockets += socket
            thread(isDaemon = true) {
                try {
                    if (gateway == null) handlePairing(socket) else handleRelay(socket, gateway)
                } catch (_: Exception) {
                    // Una connessione malformata non deve fermare il relay.
                } finally {
                    sockets.remove(socket)
                    closeQuietly(socket)
                }
            }
        }
    }

    private fun handleRelay(client: Socket, gateway: URI) {
        val upstream = openUpstream(gateway)
        sockets += upstream
        val latch = CountDownLatch(2)
        fun pump(input: InputStream, output: OutputStream) {
            try {
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    output.flush()
                }
            } catch (_: Exception) {
                // Chiusura del peer: chiudiamo entrambi i lati per sbloccare l'altro pump.
            } finally {
                closeQuietly(client)
                closeQuietly(upstream)
                latch.countDown()
            }
        }
        thread(isDaemon = true) { pump(client.getInputStream(), upstream.getOutputStream()) }
        thread(isDaemon = true) { pump(upstream.getInputStream(), client.getOutputStream()) }
        latch.await()
    }

    private fun openUpstream(gateway: URI): Socket {
        val host = requireNotNull(gateway.host)
        val port = if (gateway.port >= 0) gateway.port else if (gateway.scheme == "https") 443 else 80
        val socket = if (gateway.scheme == "https") {
            SSLSocketFactory.getDefault().createSocket(host, port)
        } else {
            Socket(host, port)
        }
        socket.tcpNoDelay = true
        return socket
    }

    private fun handlePairing(socket: Socket) {
        socket.soTimeout = 2_000
        val header = ByteArrayOutputStream()
        val input = socket.getInputStream()
        while (header.size() < 8_192) {
            val value = input.read()
            if (value < 0) break
            header.write(value)
            val bytes = header.toByteArray()
            val n = bytes.size
            if (n >= 4 && bytes[n - 4] == 13.toByte() && bytes[n - 3] == 10.toByte() &&
                bytes[n - 2] == 13.toByte() && bytes[n - 1] == 10.toByte()
            ) break
        }
        val request = header.toString("ISO-8859-1")
        val parts = request.lineSequence().firstOrNull().orEmpty().split(' ')
        val method = parts.getOrElse(0) { "" }
        val path = parts.getOrElse(1) { "" }.substringBefore('?')
        val contentLength = request.lineSequence().drop(1).firstOrNull {
            it.startsWith("Content-Length:", ignoreCase = true)
        }?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
        val requestBody = if (contentLength in 1..8_192) {
            val bytes = ByteArray(contentLength)
            var offset = 0
            while (offset < bytes.size) {
                val count = input.read(bytes, offset, bytes.size - offset)
                if (count < 0) break
                offset += count
            }
            if (offset == bytes.size) String(bytes, Charsets.UTF_8) else ""
        } else ""
        val (status, responseBody) = when {
            path != "/v1/link/pairing" ->
                "404 Not Found" to buildJsonObject { put("error", "not found") }.toString()
            method == "POST" -> registerEntry(socket, requestBody)
            sid.isBlank() ->
                "503 Service Unavailable" to buildJsonObject { put("error", "no active session") }.toString()
            else -> "200 OK" to buildJsonObject {
                put("sid", sid)
                put("key", key)
                put("relay_port", relayPort)
                put("pairing_port", pairingPort)
            }.toString()
        }
        writeHttp(socket.getOutputStream(), status, responseBody)
    }

    private fun registerEntry(socket: Socket, requestBody: String): Pair<String, String> {
        if (sid.isBlank()) {
            return "503 Service Unavailable" to buildJsonObject { put("error", "no active session") }.toString()
        }
        val registration = runCatching { Json.parseToJsonElement(requestBody).jsonObject }.getOrNull()
            ?: return "400 Bad Request" to buildJsonObject { put("error", "invalid registration") }.toString()
        val registrationSid = (registration["sid"] as? JsonPrimitive)?.content
        val registrationKey = (registration["key"] as? JsonPrimitive)?.content
        val entryPort = (registration["port"] as? JsonPrimitive)?.content?.toIntOrNull()
            ?: return "403 Forbidden" to buildJsonObject { put("error", "invalid registration") }.toString()
        if (registrationSid != sid || registrationKey != key || entryPort !in 1..65_535) {
            return "403 Forbidden" to buildJsonObject { put("error", "invalid registration") }.toString()
        }
        val shouldTrigger = synchronized(entryLock) {
            if (entryInFlight) false else {
                entryInFlight = true
                true
            }
        }
        if (!shouldTrigger) {
            return "409 Conflict" to buildJsonObject { put("error", "entry already in progress") }.toString()
        }
        val host = socket.inetAddress?.hostAddress
            ?: return "400 Bad Request" to buildJsonObject { put("error", "invalid registration") }.toString()
        thread(name = "hlk-active-entry", isDaemon = true) {
            try {
                triggerExecutor(host, entryPort)
            } finally {
                synchronized(entryLock) { entryInFlight = false }
            }
        }
        return "200 OK" to buildJsonObject { put("ok", true) }.toString()
    }

    private fun triggerExecutor(host: String, port: Int) {
        if (closed) return
        val socket = Socket()
        sockets += socket
        try {
            socket.connect(InetSocketAddress(host, port), 2_500)
            socket.getOutputStream().write(1)
            socket.getOutputStream().flush()
        } catch (_: Exception) {
            // Il fallback outbound dell'helper resta disponibile.
        } finally {
            sockets.remove(socket)
            closeQuietly(socket)
        }
    }

    private fun writeHttp(output: OutputStream, status: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status\r\n" +
            "Content-Type: application/json\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        output.write(bytes)
        output.flush()
    }

    private fun closeQuietly(closeable: Closeable?) {
        try {
            closeable?.close()
        } catch (_: Exception) {
        }
    }
}
