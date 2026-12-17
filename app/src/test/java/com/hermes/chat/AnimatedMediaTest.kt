package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L'invio di immagini animate deve passare byte-per-byte (l'alternativa attuale
 * le ritaglia in JPEG fermo). Lo sniffing guarda la FIRMA dei byte, non il mime
 * dichiarato dal picker.
 */
class AnimatedMediaTest {

    private fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun `gif passes through with its mime`() {
        val gif = ascii("GIF89a") + ByteArray(32) { it.toByte() }
        val url = animatedImageToDataUrl(gif)!!
        assertTrue(url.startsWith("data:image/gif;base64,"))
        // Pass-through byte-per-byte: il decode deve ridare gli stessi byte.
        val back = java.util.Base64.getDecoder().decode(url.removePrefix("data:image/gif;base64,"))
        assertEquals(gif.toList(), back.toList())
    }

    @Test
    fun `animated webp passes as webp, static webp does not`() {
        val header = ascii("RIFF") + byteArrayOf(9, 0, 0, 0) + ascii("WEBP")
        val anim = animatedImageToDataUrl(header + ascii("ANMFxxxx"))!!
        assertTrue(anim.startsWith("data:image/webp;base64,"))
        assertNull(animatedImageToDataUrl(header + ascii("VP8 xxxxx")))
    }

    @Test
    fun `apng passes as png, plain png does not`() {
        val png = byteArrayOf(0x89.toByte()) + ascii("PNG\r\n\n") + ascii("IHDR")
        assertNull(animatedImageToDataUrl(png + ByteArray(16)))
        val apng = animatedImageToDataUrl(png + ascii("acTL") + ByteArray(16))!!
        assertTrue(apng.startsWith("data:image/png;base64,"))
    }

    @Test
    fun `jpeg and short garbage are not animations`() {
        assertNull(animatedImageToDataUrl(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(20)))
        assertNull(animatedImageToDataUrl(ascii("GIF8")))
    }
}
