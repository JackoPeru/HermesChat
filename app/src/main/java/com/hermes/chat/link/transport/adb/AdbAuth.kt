package com.hermes.chat.link.transport.adb

import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import javax.crypto.Cipher

/** Chiave RSA e firma del token ADB secondo il formato Android. */
object AdbAuth {
    private val TWO_32: BigInteger = BigInteger.ONE.shiftLeft(32)
    private val SHA1_DIGEST_INFO = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2B, 0x0E,
        0x03, 0x02, 0x1A, 0x05, 0x00, 0x04, 0x14,
    )

    fun generateKeyPair() = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    /** Blob ADB di 524 byte: modulus, Montgomery params ed esponente little-endian. */
    fun publicKeyBlob(key: RSAPublicKey): ByteArray {
        val modulus = key.modulus
        val size = (modulus.bitLength() + 7) / 8
        require(size == 256) { "chiave RSA attesa a 2048 bit, ottenuti $size byte" }
        val out = ByteArray(524)
        put32(out, 0, 64)
        val n0inv = BigInteger.ZERO.subtract(modulus.mod(TWO_32).modInverse(TWO_32)).mod(TWO_32)
        put32(out, 4, n0inv.toLong().toInt())
        littleEndian(modulus, size).copyInto(out, 8)
        littleEndian(BigInteger.ONE.shiftLeft(4096).mod(modulus), size).copyInto(out, 8 + size)
        put32(out, 8 + 2 * size, key.publicExponent.toLong().toInt())
        return out
    }

    /** RSA raw con EMSA-PKCS1-v1_5 sul token già trattato come digest SHA-1. */
    fun signToken(privateKey: PrivateKey, token: ByteArray): ByteArray {
        val rsaPrivate = privateKey as? RSAPrivateKey
            ?: throw IllegalArgumentException("chiave privata RSA richiesta")
        val size = (rsaPrivate.modulus.bitLength() + 7) / 8
        require(token.size == 20) { "token ADB atteso a 20 byte, ottenuti ${token.size}" }
        val encoded = ByteArray(size)
        encoded[0] = 0x00
        encoded[1] = 0x01
        val paddingEnd = size - SHA1_DIGEST_INFO.size - token.size - 1
        for (i in 2 until paddingEnd) encoded[i] = 0xFF.toByte()
        encoded[paddingEnd] = 0x00
        SHA1_DIGEST_INFO.copyInto(encoded, paddingEnd + 1)
        token.copyInto(encoded, paddingEnd + 1 + SHA1_DIGEST_INFO.size)
        return Cipher.getInstance("RSA/ECB/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, privateKey)
            doFinal(encoded)
        }
    }

    private fun littleEndian(value: BigInteger, size: Int): ByteArray {
        val bigEndian = value.toByteArray()
        val out = ByteArray(size)
        val count = minOf(size, bigEndian.size)
        for (i in 0 until count) out[i] = bigEndian[bigEndian.size - 1 - i]
        return out
    }

    private fun put32(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        out[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
