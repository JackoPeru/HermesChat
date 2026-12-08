package com.hermes.chat.link.transport.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Framing ADB host-side: round-trip CNXN (versione ADB 42) e AUTH, verifica dei
 * campi on-wire (magic 0x01000001, checksum somma di parole) e rifiuto di frame
 * corrotti/corti/oltre tetto.
 */
class AdbWireTest {

    private fun readWord(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or ((buf[off + 3].toInt() and 0xFF) shl 24)

    @Test
    fun cnxnVersion42RoundTrip() {
        val banner = "host::features=shell_v2,stat_v2".toByteArray()
        val msg = AdbMessage(AdbWire.CNXN, AdbWire.ADB_VERSION_42, 0x0010_0000, banner)
        val bytes = AdbWire.encode(msg)
        assertEquals(AdbWire.HEADER_BYTES + banner.size, bytes.size)
        // header on-wire: le 4 parole + checksum + magic costanti
        assertEquals(AdbWire.CNXN, readWord(bytes, 0))
        assertEquals(42, readWord(bytes, 4))
        assertEquals(banner.size, readWord(bytes, 12))
        assertEquals(
            AdbWire.checksum(AdbWire.CNXN, 42, 0x0010_0000, banner.size),
            readWord(bytes, 16),
        )
        assertEquals(AdbWire.MAGIC, readWord(bytes, 20))
        // e il decode ricostituisce tutto, banner compreso
        val back = AdbWire.decode(bytes)
        assertEquals(msg, back)
        assertEquals(42, back.arg0)
        assertEquals("host::features=shell_v2,stat_v2", AdbWire.payloadText(back))
    }

    @Test
    fun authMessageRoundTrip() {
        val token = "AUTH_TOKEN_1dcd9efc_test".toByteArray()
        val msg = AdbMessage(AdbWire.AUTH, 1 /* token */, 0, token)
        val back = AdbWire.decode(AdbWire.encode(msg))
        assertEquals(AdbWire.AUTH, back.command)
        assertEquals("AUTH_TOKEN_1dcd9efc_test", AdbWire.payloadText(back))
        assertArrayEquals(token, back.payload)
    }

    @Test
    fun commandEncodingRoundTrip() {
        for (name in listOf("CNXN", "AUTH", "OPEN", "OKAY", "WRTE", "CLSE")) {
            assertEquals(name, AdbWire.commandName(AdbWire.command(name)))
        }
        assertEquals("little-endian: primo carattere è il byte basso",
            'C'.code, AdbWire.CNXN and 0xFF)
        // READY è il frame ready: alias documentale di OKAY
        assertEquals(AdbWire.OKAY, AdbWire.READY)
    }

    @Test
    fun rejectsWrongMagic() {
        val bytes = AdbWire.encode(AdbMessage(AdbWire.CNXN, 42, 0))
        bytes[20] = (bytes[20].toInt() xor 0xFF).toByte()
        val e = assertThrows(AdbProtocolException::class.java) { AdbWire.decode(bytes) }
        assertTrue(e.message!!.contains("magic"))
    }

    @Test
    fun rejectsCorruptedChecksum() {
        val msg = AdbMessage(AdbWire.OPEN, 1, 0, "tcp:8647".toByteArray())
        val bytes = AdbWire.encode(msg)
        bytes[5] = (bytes[5].toInt() xor 0x01).toByte() // corrompe arg0 -> checksum atteso diverso
        val e = assertThrows(AdbProtocolException::class.java) { AdbWire.decode(bytes) }
        assertTrue(e.message!!.contains("checksum"))
    }

    @Test
    fun rejectsTruncatedFrame() {
        val bytes = AdbWire.encode(AdbMessage(AdbWire.WRTE, 3, 1, "payload".toByteArray()))
        assertThrows(AdbProtocolException::class.java) {
            AdbWire.decode(bytes.copyOf(bytes.size - 2))
        }
        assertThrows(AdbProtocolException::class.java) {
            AdbWire.decode(bytes.copyOf(10)) // più corto dell'header
        }
    }

    @Test
    fun rejectsPayloadBeyondCap() {
        val big = ByteArray(AdbWire.MAX_PAYLOAD_BYTES + 1)
        assertThrows(AdbProtocolException::class.java) {
            AdbWire.encode(AdbMessage(AdbWire.WRTE, 1, 1, big))
        }
        // e al decode: header che dichiara un payload impossibile
        val declared = ByteArray(AdbWire.HEADER_BYTES)
        val len = AdbWire.MAX_PAYLOAD_BYTES + 1
        declared[12] = (len and 0xFF).toByte()
        declared[13] = ((len ushr 8) and 0xFF).toByte()
        declared[14] = ((len ushr 16) and 0xFF).toByte()
        declared[16] = 0; declared[20] = 0x01; declared[23] = 0x01 // magic 0x01000001 LE
        assertThrows(AdbProtocolException::class.java) { AdbWire.decode(declared) }
    }

    @Test
    fun emptyPayloadIsValid() {
        val back = AdbWire.decode(AdbWire.encode(AdbMessage(AdbWire.OKAY, 5, 2)))
        assertEquals(AdbWire.OKAY, back.command)
        assertEquals(5, back.arg0)
        assertEquals(2, back.arg1)
        assertEquals(0, back.payload.size)
        assertNotEquals(AdbWire.MAGIC, 0)
    }
}
