package com.hermes.chat.link.transport.adb

import java.nio.charset.StandardCharsets

/** Framing ADB host-side: header di 24 byte, payload con data_check e magic corretti. */
class AdbProtocolException(message: String) : Exception(message)

data class AdbMessage(
    val command: Int,
    val arg0: Int,
    val arg1: Int,
    val payload: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean = other is AdbMessage &&
        command == other.command && arg0 == other.arg0 && arg1 == other.arg1 &&
        payload.contentEquals(other.payload)

    override fun hashCode(): Int {
        var result = command
        result = 31 * result + arg0
        result = 31 * result + arg1
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

object AdbWire {
    const val HEADER_BYTES = 24
    const val MAX_PAYLOAD_BYTES = 256 * 1024
    const val ADB_VERSION: Int = 0x01000000

    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_RSAPUBLICKEY = 3

    fun command(name: String): Int {
        require(name.length == 4) { "un comando ADB è esattamente 4 caratteri: $name" }
        return name.foldIndexed(0) { index, acc, c -> acc or (c.code shl (8 * index)) }
    }

    fun commandName(code: Int): String =
        String(CharArray(4) { i -> ((code ushr (8 * i)) and 0xFF).toChar() })

    val CNXN = command("CNXN")
    val AUTH = command("AUTH")
    val OPEN = command("OPEN")
    val OKAY = command("OKAY")
    val READY = OKAY
    val WRTE = command("WRTE")
    val CLSE = command("CLSE")

    fun magic(command: Int): Int = command xor 0xFFFFFFFF.toInt()

    /** data_check = somma dei byte non firmati del payload. */
    fun checksum(payload: ByteArray): Int {
        var sum = 0L
        for (byte in payload) sum += byte.toInt() and 0xFF
        return sum.toInt()
    }

    fun encode(msg: AdbMessage): ByteArray {
        if (msg.payload.size > MAX_PAYLOAD_BYTES) {
            throw AdbProtocolException("payload ${msg.payload.size} oltre il tetto $MAX_PAYLOAD_BYTES")
        }
        val out = ByteArray(HEADER_BYTES + msg.payload.size)
        putWord(out, 0, msg.command)
        putWord(out, 4, msg.arg0)
        putWord(out, 8, msg.arg1)
        putWord(out, 12, msg.payload.size)
        putWord(out, 16, checksum(msg.payload))
        putWord(out, 20, magic(msg.command))
        msg.payload.copyInto(out, HEADER_BYTES)
        return out
    }

    fun decode(bytes: ByteArray): AdbMessage {
        if (bytes.size < HEADER_BYTES) {
            throw AdbProtocolException("buffer di ${bytes.size} byte < header di $HEADER_BYTES")
        }
        val command = readWord(bytes, 0)
        val arg0 = readWord(bytes, 4)
        val arg1 = readWord(bytes, 8)
        val len = readWord(bytes, 12)
        val sum = readWord(bytes, 16)
        val magic = readWord(bytes, 20)
        if (magic != magic(command)) {
            throw AdbProtocolException("magic ${magic.hexWord()} atteso ${magic(command).hexWord()}")
        }
        if (len < 0 || len > MAX_PAYLOAD_BYTES) {
            throw AdbProtocolException("payload dichiarato $len fuori dal tetto $MAX_PAYLOAD_BYTES")
        }
        if (bytes.size != HEADER_BYTES + len) {
            throw AdbProtocolException("frame di ${bytes.size} byte, header dichiara $len di payload")
        }
        val payload = bytes.copyOfRange(HEADER_BYTES, bytes.size)
        val expected = checksum(payload)
        if (sum != expected) {
            throw AdbProtocolException("checksum ${sum.hexWord()} atteso ${expected.hexWord()}")
        }
        return AdbMessage(command, arg0, arg1, payload)
    }

    fun payloadText(msg: AdbMessage): String =
        String(msg.payload, StandardCharsets.UTF_8).trimEnd('\u0000')

    private fun putWord(buf: ByteArray, off: Int, value: Int) {
        buf[off] = (value and 0xFF).toByte()
        buf[off + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[off + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[off + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun readWord(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or ((buf[off + 3].toInt() and 0xFF) shl 24)

    private fun Int.hexWord(): String = String.format("%08X", this)
}
