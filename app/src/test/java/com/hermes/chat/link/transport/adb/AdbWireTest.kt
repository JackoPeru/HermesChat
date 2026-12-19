package com.hermes.chat.link.transport.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vettori on-wire e reject-only del framing ADB, senza hardware. */
class AdbWireTest {

    private fun readWord(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or ((buf[off + 3].toInt() and 0xFF) shl 24)

    private fun ByteArray.hex(): String =
        joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    @Test
    fun cnxnMatchesAospWireVector() {
        val msg = AdbWire.connectMessage()
        val bytes = AdbWire.encode(msg)
        // Generato indipendentemente con struct.pack("<6I", ...), banner + NUL.
        assertEquals(
            "434e584e000000010000040020000000dc0b0000bcb1a7b1" +
                "686f73743a3a66656174757265733d7368656c6c5f76322c737461745f763200",
            bytes.hex(),
        )
        assertEquals(AdbWire.ADB_VERSION_MIN, readWord(bytes, 4))
        assertEquals(AdbWire.MAX_PAYLOAD_BYTES, readWord(bytes, 8))
        assertEquals(AdbWire.magic(AdbWire.CNXN), readWord(bytes, 20))
        assertEquals(0, msg.payload.last().toInt())
        assertEquals(msg, AdbWire.decode(bytes))
    }

    @Test
    fun okayMatchesAospWireVector() {
        val bytes = AdbWire.encode(AdbMessage(AdbWire.OKAY, 5, 2))
        assertEquals("4f4b415905000000020000000000000000000000b0b4bea6", bytes.hex())
        assertEquals(AdbMessage(AdbWire.OKAY, 5, 2), AdbWire.decode(bytes))
    }

    @Test
    fun magicIsDerivedFromEachCommand() {
        val cnxn = AdbWire.encode(AdbMessage(AdbWire.CNXN, 1, 2))
        val okay = AdbWire.encode(AdbMessage(AdbWire.OKAY, 1, 2))
        assertEquals(AdbWire.CNXN xor -1, readWord(cnxn, 20))
        assertEquals(AdbWire.OKAY xor -1, readWord(okay, 20))
        assertNotEquals(readWord(cnxn, 20), readWord(okay, 20))
    }

    @Test
    fun checksumUsesUnsignedPayloadBytes() {
        val payload = byteArrayOf(0, 127, 0x80.toByte(), 0xFF.toByte())
        val bytes = AdbWire.encode(AdbMessage(AdbWire.WRTE, 3, 1, payload))
        assertEquals(510, readWord(bytes, 16))
        assertEquals(
            "57525445030000000100000004000000fe010000a8adabba007f80ff",
            bytes.hex(),
        )
        assertArrayEquals(payload, AdbWire.decode(bytes).payload)
    }

    @Test
    fun authMessageRoundTrip() {
        val token = byteArrayOf(1, 2, 3, 0xFF.toByte())
        val msg = AdbMessage(AdbWire.AUTH, AdbWire.AUTH_TOKEN, 0, token)
        val back = AdbWire.decode(AdbWire.encode(msg))
        assertEquals(msg, back)
        assertArrayEquals(token, back.payload)
    }

    @Test
    fun commandEncodingRoundTrip() {
        for (name in listOf("CNXN", "AUTH", "OPEN", "OKAY", "WRTE", "CLSE")) {
            assertEquals(name, AdbWire.commandName(AdbWire.command(name)))
        }
        assertEquals('C'.code, AdbWire.CNXN and 0xFF)
        assertEquals(AdbWire.OKAY, AdbWire.READY)
    }

    @Test
    fun rejectsWrongMagic() {
        val bytes = AdbWire.encode(AdbMessage(AdbWire.CNXN, 1, 2))
        bytes[20] = (bytes[20].toInt() xor 0xFF).toByte()
        val e = assertThrows(AdbProtocolException::class.java) { AdbWire.decode(bytes) }
        assertTrue(e.message!!.contains("magic"))
    }

    @Test
    fun rejectsCorruptedPayloadChecksum() {
        val bytes = AdbWire.encode(AdbMessage(AdbWire.WRTE, 3, 1, "payload".toByteArray()))
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0x01).toByte()
        val e = assertThrows(AdbProtocolException::class.java) { AdbWire.decode(bytes) }
        assertTrue(e.message!!.contains("checksum"))
    }

    @Test
    fun acceptsSkippedChecksum() {
        val msg = AdbMessage(AdbWire.WRTE, 3, 1, "payload".toByteArray())
        val bytes = AdbWire.encode(msg, skipChecksum = true)
        assertEquals(0, readWord(bytes, 16))
        assertEquals(msg, AdbWire.decode(bytes))
    }

    @Test
    fun rejectsTruncatedFrame() {
        val bytes = AdbWire.encode(AdbMessage(AdbWire.WRTE, 3, 1, "payload".toByteArray()))
        assertThrows(AdbProtocolException::class.java) {
            AdbWire.decode(bytes.copyOf(bytes.size - 2))
        }
        assertThrows(AdbProtocolException::class.java) {
            AdbWire.decode(bytes.copyOf(10))
        }
    }

    @Test
    fun rejectsPayloadBeyondCap() {
        val big = ByteArray(AdbWire.MAX_PAYLOAD_BYTES + 1)
        assertThrows(AdbProtocolException::class.java) {
            AdbWire.encode(AdbMessage(AdbWire.WRTE, 1, 1, big))
        }
        val declared = AdbWire.encode(AdbMessage(AdbWire.WRTE, 1, 1, byteArrayOf(1)))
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
    }
}
