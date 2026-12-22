package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownExtensionsTest {
    @Test
    fun `ordered lists and quotes have explicit blocks`() {
        val blocks = parseMarkdown("1. primo\n2. secondo\n> citazione")
        val ordered = blocks.filterIsInstance<Blk.OrderedBullet>()
        assertEquals(listOf(1, 2), ordered.map { it.number })
        assertTrue(blocks.any { it is Blk.Quote })
    }

    @Test
    fun `strikethrough is parsed as a span style`() {
        val spans = parseInline("testo ~~vecchio~~")
        assertTrue(spans.any { SpanStyle.STRIKETHROUGH in it.styles && it.text == "vecchio" })
    }
}
