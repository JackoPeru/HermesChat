package com.hermes.chat.link.transport.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.Cipher

class AdbAuthTest {

    private companion object {
        val pair = KeyPairGenerator.getInstance("RSA").run {
            initialize(2048)
            generateKeyPair()
        }
        val auth = AdbAuth(pair)
    }

    @Test
    fun signsTokenAsAospDigestNotAsAPlainMessage() {
        val token = ByteArray(20) { it.toByte() }
        val signature = auth.signToken(token)
        assertEquals(256, signature.size)

        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, pair.public)
        val encoded = cipher.doFinal(signature)
        assertEquals(0, encoded[0].toInt())
        assertEquals(1, encoded[1].toInt())
        val digestInfo = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2B, 0x0E,
            0x03, 0x02, 0x1A, 0x05, 0x00, 0x04, 0x14,
        ) + token
        assertArrayEquals(digestInfo, encoded.copyOfRange(encoded.size - digestInfo.size, encoded.size))
        assertTrue(encoded.copyOfRange(2, encoded.size - digestInfo.size - 1).all { it == 0xFF.toByte() })
    }

    @Test
    fun publicKeyMessageUsesAndroid524ByteLayout() {
        val message = auth.publicKeyMessage()
        val text = String(message, Charsets.US_ASCII)
        val space = text.indexOf(' ')
        assertTrue(space > 0)
        assertTrue(text.endsWith(" hermes-link@android\u0000"))
        val blob = Base64.getDecoder().decode(text.substring(0, space))
        assertEquals(524, blob.size)

        val buffer = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, buffer.getInt())
        val n0inv = buffer.getInt()
        val modulusBytes = ByteArray(256)
        buffer.get(modulusBytes)
        val rrBytes = ByteArray(256)
        buffer.get(rrBytes)
        val exponent = buffer.getInt()
        assertEquals(65537, exponent)

        val n = BigInteger(1, modulusBytes.reversedArray())
        assertEquals((pair.public as RSAPublicKey).modulus, n)
        val expectedN0inv = BigInteger.ONE.shiftLeft(32).subtract(n.mod(BigInteger.ONE.shiftLeft(32)).modInverse(BigInteger.ONE.shiftLeft(32)))
        assertEquals(expectedN0inv.toInt(), n0inv)
        val rr = BigInteger(1, rrBytes.reversedArray())
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(n), rr)
    }

    @Test
    fun rejectsInvalidTokenLength() {
        assertThrows(IllegalArgumentException::class.java) { auth.signToken(ByteArray(19)) }
    }
}
