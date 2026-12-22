package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAttachmentsTest {
    @Test
    fun `data URL mime is read without trusting the filename`() {
        assertEquals("image/gif", mimeTypeFromDataUrl("data:image/gif;base64,R0lG"))
        assertEquals("application/pdf", mimeTypeFromDataUrl("data:application/pdf;base64,AA=="))
        assertEquals("application/octet-stream", mimeTypeFromDataUrl("not-a-data-url"))
    }

    @Test
    fun `images and generic files take different upload paths`() {
        val image = ChatAttachment("data:image/png;base64,AA==", "photo.png", "image/png")
        val document = ChatAttachment("data:application/pdf;base64,AA==", "report.pdf", "application/pdf")
        assertTrue(image.isImage)
        assertFalse(document.isImage)
    }

    @Test
    fun `filename fallback keeps document mime explicit`() {
        assertEquals("text/markdown", mimeTypeFromFilename("appunti.md"))
        assertEquals("application/zip", mimeTypeFromFilename("archivio.zip"))
        assertEquals("application/octet-stream", mimeTypeFromFilename("sconosciuto.bin"))
    }
}
