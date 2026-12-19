package com.hermes.chat.link

import android.hardware.usb.UsbDevice
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.hermes.chat.link.transport.adb.AdbAuth
import com.hermes.chat.link.transport.adb.AdbHostManager
import com.hermes.chat.link.transport.adb.AdbMessage
import com.hermes.chat.link.transport.adb.AdbWire
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * E2E reale del trasporto ADB host-side su CAVO (fase USB fisica HLK/0.1).
 *
 * Dimostra: enumerazione del target OTG, permesso USB, claim interfaccia ADB,
 * handshake CNXN/AUTH -> CNXN, canale shell reale con output echo.
 *
 * Logica "fresh attach": un claim su un target gia' configurato da tempo puo'
 * dare silenzio (data-toggle desync). Se l'handshake non arriva, il test
 * ri-enumerA il bus e ritenta: l'operatore stacca/riattacca il cavo quando
 * viene richiesto (attacco pulito = condizione in cui l'adbd reale risponde).
 *
 * NON simulato: senza device il test fallisce con errore esplicito.
 */
class AdbHostUsbE2eTest {

    private val auth by lazy { AdbAuth() }

    @Test
    fun handshakeOverPhysicalCable() {
        val log = "AdbHostUsbE2e"
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val mgr = AdbHostManager(ctx)
        assertTrue("feature usb.host assente", mgr.isHostCapable())

        var attempt = 0
        var done = false
        var lastError = "nessun tentativo eseguito"
        val overall = System.currentTimeMillis() + 240_000
        while (System.currentTimeMillis() < overall && !done) {
            attempt++
            Log.i(log, "ATTEMPT $attempt")
            val dev = waitForCandidate(mgr, log, if (attempt == 1) 10_000 else 90_000)
            if (dev == null) {
                lastError = "nessun candidato ADB sul bus"
                if (attempt == 1) assertTrue(lastError, false)
                continue
            }
            ensurePermission(mgr, dev, log)
            val h = mgr.open(dev)
            if (h == null) {
                lastError = "open fallito su ${dev.deviceName}"
                Log.w(log, lastError)
                Thread.sleep(2000)
                continue
            }
            try {
                done = runWithWatchdog(h, log)
            } finally {
                h.close()
            }
            if (!done) {
                lastError = "handshake non arrivato sull'attempt $attempt"
                Log.i(log, "RETRY: stacca e riattacca il cavo del target ORA (nuovo attempt tra poco)")
                Thread.sleep(2000)
            }
        }
        assertTrue("handshake ADB mai completato sul cavo ($lastError, attempts=$attempt)", done)
    }

    private fun waitForCandidate(mgr: AdbHostManager, log: String, windowMs: Long): UsbDevice? {
        val end = System.currentTimeMillis() + windowMs
        while (System.currentTimeMillis() < end) {
            val c = mgr.findAdbCandidates()
            if (c.isNotEmpty()) {
                Log.i(log, "candidate ${c.first().deviceName} vid=${c.first().vendorId} pid=${c.first().productId}")
                return c.first()
            }
            Thread.sleep(1000)
        }
        return null
    }

    private fun ensurePermission(mgr: AdbHostManager, dev: UsbDevice, log: String) {
        if (mgr.hasPermission(dev)) { Log.i(log, "permesso gia' presente"); return }
        Log.i(log, "REQUEST_PERMISSION: dialogo permesso sul telefono host (tap automatico dell'automazione)")
        val latch = CountDownLatch(1)
        val g = BooleanArray(1)
        mgr.requestPermission(dev) { ok -> g[0] = ok; latch.countDown() }
        assertTrue("permesso USB non concesso entro 120s", latch.await(120, TimeUnit.SECONDS))
        assertTrue("permesso USB negato", g[0])
    }

    /**
     * Esegue l'handshake in un thread separato con watchdog: se bulkTransfer si
     * blocca (timeout a volte ignorato dallo stack host), la close() dalla thread
     * principale sblocca la lettura e il tentativo termina in tempo.
     */
    private fun runWithWatchdog(h: AdbHostManager.UsbHandle, log: String): Boolean {
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val t = Thread {
            try {
                ok.set(handshakeAndShell(h, log))
            } catch (e: Throwable) {
                Log.w(log, "handshake thread: ${e.message}")
            }
        }
        t.isDaemon = true
        t.start()
        t.join(50_000)
        if (t.isAlive) {
            Log.i(log, "WATCHDOG: lettura bloccata, interrompo il tentativo")
            h.close()
            t.join(5_000)
        }
        return ok.get()
    }

    private fun handshakeAndShell(h: AdbHostManager.UsbHandle, log: String): Boolean {
        val connect = AdbWire.connectMessage()
        val cnxnOk = h.bulkWrite(AdbWire.encode(connect))
        Log.i(log, "CNXN sent=$cnxnOk version=${connect.arg0.toString(16)} maxdata=${connect.arg1}")
        var gotCnxn = false
        var sawAuth = false
        var signatureSent = false
        var publicKeySent = false
        var tries = 0
        val deadline = System.currentTimeMillis() + 45_000
        while (System.currentTimeMillis() < deadline && !gotCnxn) {
            val msg = readFrame(h)
            if (msg == null) {
                if (++tries % 10 == 0) Log.i(log, "waiting rx tries=$tries")
                continue
            }
            Log.i(log, "rx ${AdbWire.commandName(msg.command)} arg0=${msg.arg0} arg1=${msg.arg1} payload=${AdbWire.payloadText(msg).take(80)}")
            when (msg.command) {
                AdbWire.AUTH -> {
                    sawAuth = true
                    if (msg.arg0 != AdbWire.AUTH_TOKEN) {
                        Log.w(log, "AUTH tipo ${msg.arg0} non gestito")
                        return false
                    }
                    when {
                        !signatureSent -> {
                            val signature = auth.signToken(msg.payload)
                            val sent = h.bulkWrite(AdbWire.encode(AdbMessage(
                                AdbWire.AUTH, AdbWire.AUTH_SIGNATURE, 0, signature,
                            )))
                            if (!sent) return false
                            signatureSent = true
                            Log.i(log, "AUTH SIGNATURE inviata (${signature.size} byte)")
                        }
                        !publicKeySent -> {
                            val sent = h.bulkWrite(AdbWire.encode(AdbMessage(
                                AdbWire.AUTH, AdbWire.AUTH_RSAPUBLICKEY, 0, auth.publicKeyMessage(),
                            )))
                            if (!sent) return false
                            publicKeySent = true
                            Log.i(log, "AUTH RSAPUBLICKEY inviata: approva il debug USB sul TARGET")
                        }
                        else -> {
                            Log.w(log, "target ha richiesto un altro token dopo la chiave pubblica")
                            return false
                        }
                    }
                }
                AdbWire.CNXN -> {
                    Log.i(log, "CNXN dal target: ${AdbWire.payloadText(msg).take(120)}")
                    gotCnxn = true
                }
                else -> Unit // fuori sequenza in handshake
            }
        }
        if (!gotCnxn) return false
        Log.i(log, "HANDSHAKE OK (auth_seen=$sawAuth)")

        // Canale shell reale: OPEN -> OKAY/READY -> WRTE echo -> output -> CLSE
        val localId = 1
        h.bulkWrite(AdbWire.encode(AdbMessage(AdbWire.OPEN, localId, 0, "shell:echo HLK-PING\n\u0000".toByteArray())))
        var closed = false
        val out = StringBuilder()
        val d2 = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < d2 && !closed) {
            val m = readFrame(h) ?: continue
            when (m.command) {
                AdbWire.OKAY -> if (m.arg1 == localId) {
                    // OKAY(response): local-id = il nostro id, remote-id = quello del target.
                    h.bulkWrite(AdbWire.encode(AdbMessage(AdbWire.OKAY, localId, m.arg0)))
                }
                AdbWire.WRTE -> if (m.arg1 == localId) {
                    out.append(AdbWire.payloadText(m))
                    h.bulkWrite(AdbWire.encode(AdbMessage(AdbWire.OKAY, localId, m.arg0)))
                }
                AdbWire.CLSE -> closed = true
                else -> Unit
            }
        }
        Log.i(log, "SHELL_OUT=${out.toString().trim()}")
        assertTrue("handshake ok ma shell echo mancante: '$out'", out.contains("HLK-PING"))
        return true
    }

    /** Legge un frame ADB completo (24B header + payload dichiarato) dai bulk transfer. */
    private fun readFrame(h: AdbHostManager.UsbHandle): AdbMessage? {
        val buf = ByteArrayOutputStream(AdbWire.HEADER_BYTES + 1024)
        while (buf.size() < AdbWire.HEADER_BYTES) {
            val chunk = h.bulkRead(AdbWire.HEADER_BYTES - buf.size())
            if (chunk.isEmpty()) {
                // device staccato o nessuna risposta: niente busy-loop (allagherebbe logcat)
                Thread.sleep(20)
                return null
            }
            buf.write(chunk)
        }
        val head = buf.toByteArray()
        val len = (head[12].toInt() and 0xFF) or ((head[13].toInt() and 0xFF) shl 8) or
            ((head[14].toInt() and 0xFF) shl 16) or ((head[15].toInt() and 0xFF) shl 24)
        while (buf.size() < AdbWire.HEADER_BYTES + len) {
            val chunk = h.bulkRead(AdbWire.HEADER_BYTES + len - buf.size())
            if (chunk.isEmpty()) break
            buf.write(chunk)
        }
        return AdbWire.decode(buf.toByteArray().copyOfRange(0, AdbWire.HEADER_BYTES + len))
    }
}
