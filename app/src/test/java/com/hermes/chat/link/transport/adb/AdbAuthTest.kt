package com.hermes.chat.link.transport.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.interfaces.RSAPublicKey
import javax.crypto.Cipher

class AdbAuthTest {
    @Test
    fun keyBlobAndRawSignatureAreWellFormed() {
        val pair = AdbAuth.generateKeyPair()
        val blob = AdbAuth.publicKeyBlob(pair.public as RSAPublicKey)
        assertEquals(524, blob.size)
        assertEquals(64, blob[0].toInt() and 0xFF)

        val token = ByteArray(20) { (it * 7).toByte() }
        val signature = AdbAuth.signToken(pair.private, token)
        assertEquals(256, signature.size)
        val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, pair.public)
        val encoded = cipher.doFinal(signature)
        assertEquals(0x01, encoded[1].toInt() and 0xFF)
        assertTrue(encoded.copyOfRange(encoded.size - token.size, encoded.size).contentEquals(token))
    }
}
