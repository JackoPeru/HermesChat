package com.hermes.chat.link.transport.adb

import java.nio.charset.StandardCharsets

/**
 * Framing ADB lato host (telefono -> target USB).
 *
 * Header = 6 parole u32 little-endian (24 byte): command, arg0, arg1,
 * payload_len, payload_checksum, magic. Il magic NON è una costante: è
 * command XOR 0xffffffff. Il checksum è la somma non firmata dei byte del
 * payload; con A_VERSION_SKIP_CHECKSUM può essere zero.
 */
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
        var r = command
        r = 31 * r + arg0
        r = 31 * r + arg1
        r = 31 * r + payload.contentHashCode()
        return r
    }
}

object AdbWire {
    const val HEADER_BYTES = 24
    /** Tetto usato dal client per i frame; CNXN/AUTH iniziali restano sotto 4 KiB. */
    const val MAX_PAYLOAD_BYTES = 256 * 1024

    // Valori AOSP: 0x01000000 richiede il checksum, 0x01000001 lo salta.
    const val ADB_VERSION_MIN: Int = 0x01000000
    const val ADB_VERSION_SKIP_CHECKSUM: Int = 0x01000001
    // La versione minima massimizza la compatibilità con i target Android più vecchi.
    const val ADB_VERSION: Int = ADB_VERSION_MIN

    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_RSAPUBLICKEY = 3

    // Comandi 4-char codificati little-endian (primo carattere = byte basso).
    fun command(name: String): Int {
        require(name.length == 4) { "un comando ADB è esattamente 4 caratteri: $name" }
        return name.foldRight(0) { c, acc -> (acc shl 8) or c.code }
    }

    fun commandName(code: Int): String {
        val chars = CharArray(4) { i -> ((code ushr (8 * i)) and 0xFF).toChar() }
        return String(chars)
    }

    val CNXN = command("CNXN")
    val AUTH = command("AUTH")
    val OPEN = command("OPEN")
    val OKAY = command("OKAY")
    /** READY è lo stesso comando OKAY sul wire ADB. */
    val READY = OKAY
    val WRTE = command("WRTE")
    val CLSE = command("CLSE")

    /** Magic AOSP: command XOR 0xffffffff, diverso per ogni comando. */
    fun magic(command: Int): Int = command xor -1

    /** Somma dei byte non firmati, con overflow a 32 bit come in AOSP. */
    fun payloadChecksum(payload: ByteArray): Int {
        var sum = 0L
        for (b in payload) sum += b.toInt() and 0xFF
        return sum.toInt()
    }

    /** CNXN con banner NUL-terminated e maxdata realistico. */
    fun connectMessage(
        identity: String = "host::features=shell_v2,stat_v2",
        version: Int = ADB_VERSION,
        maxData: Int = MAX_PAYLOAD_BYTES,
    ): AdbMessage {
        require(version == ADB_VERSION_MIN || version == ADB_VERSION_SKIP_CHECKSUM) {
            "versione ADB non supportata: ${version.toString(16)}"
        }
        require(maxData in 4096..MAX_PAYLOAD_BYTES) { "maxdata fuori intervallo: $maxData" }
        require(!identity.contains('\u0000')) { "il banner non può contenere NUL" }
        val banner = identity.toByteArray(StandardCharsets.UTF_8) + byteArrayOf(0)
        return AdbMessage(CNXN, version, maxData, banner)
    }

    fun encode(msg: AdbMessage, skipChecksum: Boolean = false): ByteArray {
        if (msg.payload.size > MAX_PAYLOAD_BYTES) {
            throw AdbProtocolException("payload ${msg.payload.size} oltre il tetto $MAX_PAYLOAD_BYTES")
        }
        val out = ByteArray(HEADER_BYTES + msg.payload.size)
        putWord(out, 0, msg.command)
        putWord(out, 4, msg.arg0)
        putWord(out, 8, msg.arg1)
        putWord(out, 12, msg.payload.size)
        putWord(out, 16, if (skipChecksum) 0 else payloadChecksum(msg.payload))
        putWord(out, 20, magic(msg.command))
        msg.payload.copyInto(out, HEADER_BYTES)
        return out
    }

    /**
     * Decode da un buffer che contiene esattamente un messaggio.
     *
     * Un checksum nonzero deve combaciare con il payload. Zero è accettato
     * perché ADB 0x01000001 lo usa per disattivare il checksum; il magic e la
     * lunghezza restano sempre verificati.
     */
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
        val expectedMagic = magic(command)
        if (magic != expectedMagic) {
            throw AdbProtocolException(
                "magic ${magic.hexWord()} atteso ${expectedMagic.hexWord()} per ${commandName(command)}"
            )
        }
        if (len < 0 || len > MAX_PAYLOAD_BYTES) {
            throw AdbProtocolException("payload dichiarato $len fuori dal tetto $MAX_PAYLOAD_BYTES")
        }
        if (bytes.size != HEADER_BYTES + len) {
            throw AdbProtocolException("frame di ${bytes.size} byte, header dichiara $len di payload")
        }
        val payload = bytes.copyOfRange(HEADER_BYTES, bytes.size)
        val expected = payloadChecksum(payload)
        if (sum != 0 && sum != expected) {
            throw AdbProtocolException(
                "checksum ${sum.hexWord()} atteso ${expected.hexWord()} o 0 (checksum saltato)"
            )
        }
        return AdbMessage(command, arg0, arg1, payload)
    }

    /** payload come testo UTF-8 (banner CNXN, stringhe OPEN). */
    fun payloadText(msg: AdbMessage): String = String(msg.payload, StandardCharsets.UTF_8)

    private fun putWord(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
        buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun readWord(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or ((buf[off + 3].toInt() and 0xFF) shl 24)

    private fun Int.hexWord(): String = String.format("%08X", this)
}
