package com.hermes.chat.link.transport.adb

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.Cipher

/**
 * Autenticazione host ADB: il token viene trattato come digest SHA-1 gia'
 * calcolato, come in RSA_sign(NID_sha1, token, 20) di AOSP.
 */
class AdbAuth @JvmOverloads constructor(
    private val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").run {
        initialize(2048)
        generateKeyPair()
    },
) {
    fun signToken(token: ByteArray): ByteArray {
        require(token.size == TOKEN_BYTES) { "token ADB deve essere di 20 byte" }
        val digestInfo = SHA1_DIGEST_INFO + token
        val modulusBytes = (keyPair.public as RSAPublicKey).modulus.bitLength().let { (it + 7) / 8 }
        require(modulusBytes == RSA_MODULUS_BYTES) { "serve una chiave RSA-2048" }

        // EMSA-PKCS1-v1_5: 00 01 FF...FF 00 DigestInfo(SHA-1) || token.
        val encoded = ByteArray(RSA_MODULUS_BYTES)
        encoded[1] = 1
        val separator = encoded.size - digestInfo.size - 1
        require(separator >= 11) { "blocco RSA troppo corto" }
        for (i in 2 until separator) encoded[i] = 0xFF.toByte()
        digestInfo.copyInto(encoded, separator + 1)
        return Cipher.getInstance("RSA/ECB/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, keyPair.private)
            doFinal(encoded)
        }
    }

    /** Chiave pubblica AOSP (524 byte), Base64, nome e NUL per adbd. */
    fun publicKeyMessage(comment: String = "hermes-link@android"): ByteArray {
        require(comment.none { it == '\u0000' }) { "commento senza NUL" }
        val rsa = keyPair.public as RSAPublicKey
        val n = rsa.modulus
        require(n.bitLength() == 2048) { "serve un modulo RSA-2048" }
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(n.mod(r32).modInverse(r32))
        val rr = BigInteger.ONE.shiftLeft(2 * 2048).mod(n)
        val blob = ByteBuffer.allocate(ANDROID_PUBLIC_KEY_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                putInt(MODULUS_WORDS)
                putInt(n0inv.toInt())
                put(littleEndian(n, RSA_MODULUS_BYTES))
                put(littleEndian(rr, RSA_MODULUS_BYTES))
                putInt(rsa.publicExponent.toInt())
            }.array()
        val suffix = " $comment\u0000".toByteArray(Charsets.UTF_8)
        return Base64.getEncoder().encode(blob) + suffix
    }

    private fun littleEndian(value: BigInteger, size: Int): ByteArray {
        require(value.signum() >= 0 && value.bitLength() <= size * 8) {
            "valore troppo grande per il campo ADB"
        }
        val bigEndian = value.toByteArray()
        return ByteArray(size) { i ->
            val source = bigEndian.size - 1 - i
            if (source >= 0) bigEndian[source] else 0
        }
    }

    companion object {
        private const val TOKEN_BYTES = 20
        private const val RSA_MODULUS_BYTES = 256
        private const val MODULUS_WORDS = RSA_MODULUS_BYTES / 4
        private const val ANDROID_PUBLIC_KEY_BYTES = 524
        private val SHA1_DIGEST_INFO = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2B, 0x0E,
            0x03, 0x02, 0x1A, 0x05, 0x00, 0x04, 0x14,
        )
    }
}
