package com.hermes.chat.link.transport.adb

import java.nio.charset.StandardCharsets

/**
 * Framing del protocollo ADB lato host (lato telefono), puro JVM: nessuna
 * dipendenza Android così incapsula il BulkTransfer di AdbHostManager ed è
 * testabile senza hardware. Header = 6 parole u32 little-endian (24 byte):
 * command, arg0, arg1, payload_len, checksum, magic.
 *
 * Contratto (verificato nel test round-trip): magic = 0x01000001 costante di
 * framing; checksum = somma (mod 2^32) delle 4 parole che la precedono;
 * CNXN arg0 = versione ADB (42 nel test, vedi test JVM).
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
    /** Magic costante dell'header di framing (dal protocollo verificato nel task). */
    const val MAGIC: Int = 0x01000001
    const val HEADER_BYTES = 24
    /** Tetto hard: su USB bulk un pacchetto vale 512B; 256KiB è il massimo utile. */
    const val MAX_PAYLOAD_BYTES = 256 * 1024

    // Versione ADB dichiarata nella CNXN del test round-trip.
    const val ADB_VERSION_42 = 42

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
    /** OKAY è il frame "ready" (pronto-a-scrivere/letto): READY == OKAY. */
    val OKAY = command("OKAY")
    val READY = OKAY
    val WRTE = command("WRTE")
    val CLSE = command("CLSE")

    /** checksum = somma mod 2^32 delle 4 parole precedenti l'header. */
    fun checksum(command: Int, arg0: Int, arg1: Int, payloadLen: Int): Int =
        ((command.toLong() and 0xFFFFFFFFL) + (arg0.toLong() and 0xFFFFFFFFL) +
            (arg1.toLong() and 0xFFFFFFFFL) + (payloadLen.toLong() and 0xFFFFFFFFL))
            .toInt()

    fun encode(msg: AdbMessage): ByteArray {
        if (msg.payload.size > MAX_PAYLOAD_BYTES) {
            throw AdbProtocolException("payload ${msg.payload.size} oltre il tetto $MAX_PAYLOAD_BYTES")
        }
        val out = ByteArray(HEADER_BYTES + msg.payload.size)
        putWord(out, 0, msg.command)
        putWord(out, 4, msg.arg0)
        putWord(out, 8, msg.arg1)
        putWord(out, 12, msg.payload.size)
        putWord(out, 16, checksum(msg.command, msg.arg0, msg.arg1, msg.payload.size))
        putWord(out, 20, MAGIC)
        msg.payload.copyInto(out, HEADER_BYTES)
        return out
    }

    /**
     * Decode da un buffer che contiene esattamente un messaggio. Richiama i tipi
     * chiusi del framing: magic errato, checksum errato, lunghezza incoerente o
     * payload oltre tetto -> [AdbProtocolException] (mai repair silenzioso).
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
        if (magic != MAGIC) {
            throw AdbProtocolException(
                "magic ${magic.hexWord()} atteso ${MAGIC.hexWord()}"
            )
        }
        if (len < 0 || len > MAX_PAYLOAD_BYTES) {
            throw AdbProtocolException("payload dichiarato $len fuori dal tetto $MAX_PAYLOAD_BYTES")
        }
        if (bytes.size != HEADER_BYTES + len) {
            throw AdbProtocolException("frame di ${bytes.size} byte, header dichiara $len di payload")
        }
        val expected = checksum(command, arg0, arg1, len)
        if (sum != expected) {
            throw AdbProtocolException("checksum ${sum.hexWord()} atteso ${expected.hexWord()}")
        }
        return AdbMessage(command, arg0, arg1, bytes.copyOfRange(HEADER_BYTES, bytes.size))
    }

    /** payload come testo UTF-8 (banner CNXN, token AUTH, stringhe OPEN). */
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
