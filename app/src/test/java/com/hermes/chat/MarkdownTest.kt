package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    @Test
    fun `headings paragraphs and bullets split into blocks`() {
        val blocks = parseMarkdown("# Titolo\n\nTesto semplice\n\n- punto uno\n- punto due")
        assertTrue(blocks[0] is Blk.Heading && (blocks[0] as Blk.Heading).level == 1)
        assertTrue(blocks.any { it is Blk.Bullet })
    }

    @Test
    fun `unterminated code fence still renders in streaming`() {
        val blocks = parseMarkdown("```kotlin\nfun x() = 1\nmore")
        val code = blocks.filterIsInstance<Blk.CodeBlock>().single()
        assertEquals("kotlin", code.lang)
        assertEquals("fun x() = 1\nmore", code.body)
    }

    @Test
    fun `media line becomes MediaRef`() {
        val blocks = parseMarkdown("Ecco:\nMEDIA:/home/matteo/video/prova.mp4")
        val media = blocks.filterIsInstance<Blk.MediaRef>().single()
        assertEquals("/home/matteo/video/prova.mp4", media.path)
    }

    @Test
    fun `standalone image line becomes Image block`() {
        val blocks = parseMarkdown("![alt](https://example.org/a.png)")
        val img = blocks.filterIsInstance<Blk.Image>().single()
        assertEquals("https://example.org/a.png", img.url)
    }

    @Test
    fun `inline styles parse bold code and link`() {
        val spans = parseInline("normale **grassetto** `codice` [link](https://x.y)")
        assertTrue(spans.any { SpanStyle.BOLD in it.styles })
        assertTrue(spans.any { SpanStyle.CODE in it.styles })
        assertTrue(spans.any { it.link == "https://x.y" })
    }

    @Test
    fun `only safe link schemes become clickable, others stay literal`() {
        val spans = parseInline("[clic](javascript:void0) e [ok](mailto:a@b.c) e [no](data:text/x,y)")
        assertTrue("javascript:/data: non devono diventare link",
            spans.none { it.link != null && (it.link.startsWith("javascript") || it.link.startsWith("data")) })
        assertTrue(spans.any { it.link == "mailto:a@b.c" })
        assertTrue(spans.any { it.text.contains("javascript:void0") })
    }
}
