package com.hermes.chat.link

import android.hardware.usb.UsbDevice
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.hermes.chat.link.transport.adb.AdbHostManager
import com.hermes.chat.link.transport.adb.AdbUsbClient
import org.junit.Assert.assertTrue
import org.junit.Test

/** E2E reale sul percorso di produzione: UsbManager -> AdbUsbClient -> shell victim. */
class AdbHostUsbE2eTest {
    @Test
    fun handshakeOverPhysicalCable() {
        val log = "AdbHostUsbE2e"
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = AdbHostManager(ctx)
        assertTrue("feature usb.host assente", manager.isHostCapable())
        val device = waitForCandidate(manager, log, 15_000)
        assertTrue("nessun candidato ADB sul bus", device != null)
        ensurePermission(manager, device!!, log)

        val result = AdbUsbClient(ctx).shell(
            "echo HLK-PING; getprop ro.build.version.release",
            timeoutMs = 25_000,
        )
        Log.i(log, "SHELL_OUT=${result.output.trim()} complete=${result.complete}")
        assertTrue("shell ADB incompleta", result.complete)
        assertTrue("echo mancante: '${result.output}'", result.output.contains("HLK-PING"))
        val version = result.output.lines().map { it.trim() }.firstOrNull { it.matches(Regex("\\d+")) }
        assertTrue("getprop non ha restituito una versione: '${result.output}'", version != null)
    }

    private fun waitForCandidate(manager: AdbHostManager, log: String, windowMs: Long): UsbDevice? {
        val end = System.currentTimeMillis() + windowMs
        while (System.currentTimeMillis() < end) {
            val candidate = manager.findAdbCandidates().firstOrNull()
            if (candidate != null) {
                Log.i(log, "candidate ${candidate.deviceName} vid=${candidate.vendorId} pid=${candidate.productId}")
                return candidate
            }
            Thread.sleep(500)
        }
        return null
    }

    private fun ensurePermission(manager: AdbHostManager, device: UsbDevice, log: String) {
        if (manager.hasPermission(device)) return
        Log.i(log, "REQUEST_PERMISSION: approva il dialogo USB sul telefono")
        manager.requestPermission(device) { }
        val deadline = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < deadline) {
            if (manager.hasPermission(device)) {
                Log.i(log, "permesso USB concesso")
                return
            }
            Thread.sleep(500)
        }
        assertTrue("permesso USB negato", manager.hasPermission(device))
    }
}
