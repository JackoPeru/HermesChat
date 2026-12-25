package com.hermes.chat.link.transport.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbWireTest {
    private fun readWord(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or ((buf[off + 3].toInt() and 0xFF) shl 24)

    @Test
    fun cnxnRoundTripUsesAdbHeader() {
        val banner = "host::features=shell_v2,stat_v2\u0000".toByteArray()
        val msg = AdbMessage(AdbWire.CNXN, AdbWire.ADB_VERSION, AdbWire.MAX_PAYLOAD_BYTES, banner)
        val bytes = AdbWire.encode(msg)
        assertEquals(AdbWire.HEADER_BYTES + banner.size, bytes.size)
        assertEquals(AdbWire.CNXN, readWord(bytes, 0))
        assertEquals(AdbWire.ADB_VERSION, readWord(bytes, 4))
        assertEquals(banner.size, readWord(bytes, 12))
        assertEquals(AdbWire.checksum(banner), readWord(bytes, 16))
        assertEquals(AdbWire.magic(AdbWire.CNXN), readWord(bytes, 20))
        val back = AdbWire.decode(bytes)
        assertEquals(msg, back)
        assertEquals("host::features=shell_v2,stat_v2", AdbWire.payloadText(back))
    }

    @Test
    fun authMessageRoundTrip() {
        val token = ByteArray(20) { it.toByte() }
        val msg = AdbMessage(AdbWire.AUTH, AdbWire.AUTH_TOKEN, 0, token)
        val back = AdbWire.decode(AdbWire.encode(msg))
        assertEquals(AdbWire.AUTH, back.command)
        assertArrayEquals(token, back.payload)
    }

    @Test
    fun commandEncodingIsLittleEndian() {
        for (name in listOf("CNXN", "AUTH", "OPEN", "OKAY", "WRTE", "CLSE")) {
            assertEquals(name, AdbWire.commandName(AdbWire.command(name)))
        }
        assertEquals(0x4E584E43, AdbWire.CNXN)
        assertEquals('C'.code, AdbWire.CNXN and 0xFF)
        assertEquals(AdbWire.OKAY, AdbWire.READY)
    }

    @Test
    fun rejectsWrongMagic() {
        val bytes = AdbWire.encode(AdbMessage(AdbWire.CNXN, AdbWire.ADB_VERSION, 0))
        bytes[20] = (bytes[20].toInt() xor 0xFF).toByte()
        val error = assertThrows(AdbProtocolException::class.java) { AdbWire.decode(bytes) }
        assertTrue(error.message!!.contains("magic"))
    }

    @Test
    fun rejectsCorruptedPayloadChecksum() {
        val bytes = AdbWire.encode(AdbMessage(AdbWire.OPEN, 1, 0, "tcp:8647".toByteArray()))
        bytes[AdbWire.HEADER_BYTES] = (bytes[AdbWire.HEADER_BYTES].toInt() xor 0x01).toByte()
        val error = assertThrows(AdbProtocolException::class.java) { AdbWire.decode(bytes) }
        assertTrue(error.message!!.contains("checksum"))
    }

    @Test
    fun rejectsTruncatedFrame() {
        val bytes = AdbWire.encode(AdbMessage(AdbWire.WRTE, 3, 1, "payload".toByteArray()))
        assertThrows(AdbProtocolException::class.java) { AdbWire.decode(bytes.copyOf(bytes.size - 2)) }
        assertThrows(AdbProtocolException::class.java) { AdbWire.decode(bytes.copyOf(10)) }
    }

    @Test
    fun rejectsPayloadBeyondCap() {
        val big = ByteArray(AdbWire.MAX_PAYLOAD_BYTES + 1)
        assertThrows(AdbProtocolException::class.java) {
            AdbWire.encode(AdbMessage(AdbWire.WRTE, 1, 1, big))
        }
        val declared = AdbWire.encode(AdbMessage(AdbWire.WRTE, 1, 1))
        val len = AdbWire.MAX_PAYLOAD_BYTES + 1
        declared[12] = (len and 0xFF).toByte()
        declared[13] = ((len ushr 8) and 0xFF).toByte()
        declared[14] = ((len ushr 16) and 0xFF).toByte()
        declared[15] = ((len ushr 24) and 0xFF).toByte()
        assertThrows(AdbProtocolException::class.java) { AdbWire.decode(declared) }
    }

    @Test
    fun emptyPayloadIsValid() {
        val back = AdbWire.decode(AdbWire.encode(AdbMessage(AdbWire.OKAY, 5, 2)))
        assertEquals(AdbWire.OKAY, back.command)
        assertEquals(5, back.arg0)
        assertEquals(2, back.arg1)
        assertEquals(0, back.payload.size)
        assertNotEquals(0, AdbWire.magic(AdbWire.OKAY))
    }

    @Test
    fun hostBannerDoesNotAdvertiseShellV2() {
        // Il client legge i WRTE come stdout legacy: con shell_v2 annunciato
        // adbd incapsula l'output nel shell protocol (header a 5 byte).
        assertTrue(AdbUsbClient.HOST_BANNER.startsWith("host::"))
        assertTrue(!AdbUsbClient.HOST_BANNER.contains("shell_v2"))
    }
}
