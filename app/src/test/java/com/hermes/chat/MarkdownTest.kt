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
    fun `plain media url becomes a downloadable artifact`() {
        val blocks = parseMarkdown("Scarica qui:\n\n/v1/media/ciao_test_20261231.txt")
        val media = blocks.filterIsInstance<Blk.MediaRef>().single()
        assertEquals("/v1/media/ciao_test_20261231.txt", media.path)
        assertEquals("ciao_test_20261231.txt", media.filename)
    }

    @Test
    fun `media file json becomes a downloadable artifact`() {
        val blocks = parseMarkdown("""Prima

{
  "type": "media_file",
  "media_url": "/v1/media/report.json",
  "media_kind": "document",
  "mime_type": "application/json",
  "filename": "report.json",
  "size_bytes": 646091,
  "caption": "Report JSON"
}

Dopo""")
        val media = blocks.filterIsInstance<Blk.MediaRef>().single()
        assertEquals("/v1/media/report.json", media.path)
        assertEquals("report.json", media.filename)
        assertEquals("application/json", media.mimeType)
        assertEquals(646091L, media.sizeBytes)
        assertEquals("Report JSON", media.caption)
        assertTrue(blocks.filterIsInstance<Blk.Paragraph>().none { p ->
            p.spans.any { it.text.contains("\"type\"") }
        })
    }

    @Test
    fun `media file null metadata does not become literal text`() {
        val blocks = parseMarkdown("""{
          "type": "media_file",
          "media_url": "/v1/media/report.json",
          "filename": null,
          "caption": null,
          "alt": "Report alternativo"
        }""")
        val media = blocks.filterIsInstance<Blk.MediaRef>().single()
        assertEquals("", media.filename)
        assertEquals("Report alternativo", media.caption)
        val withoutUrl = parseMarkdown("""{"type":"media_file","media_url":null}""")
        assertTrue(withoutUrl.filterIsInstance<Blk.MediaRef>().isEmpty())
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

    @Test
    fun `gfm table becomes Table block with cells`() {
        val md = "Ecco:\n\n| Nome | Stato |\n|---|---|\n| alpha | ok |\n| beta | ko |\n\ndopo"
        val t = parseMarkdown(md).filterIsInstance<Blk.Table>().single()
        assertEquals(2, t.header.size)
        assertEquals("Nome", t.header[0].joinToString("") { it.text })
        assertEquals(2, t.rows.size)
        assertEquals("alpha", t.rows[0][0].joinToString("") { it.text })
        assertEquals("ko", t.rows[1][1].joinToString("") { it.text })
        // niente paragrafo con le pipe crude in giro
        assertTrue(parseMarkdown(md).filterIsInstance<Blk.Paragraph>()
            .none { p -> p.spans.any { it.text.contains("|") } })
    }

    @Test
    fun `table alignment markers and pipes inside code spans`() {
        val md = "| a | b |\n|:---:|---:|\n| `x|y` | 5 |"
        val t = parseMarkdown(md).filterIsInstance<Blk.Table>().single()
        assertEquals(Align.CENTER, t.align[0])
        assertEquals(Align.RIGHT, t.align[1])
        // il pipe dentro il code span non divide la cella
        assertEquals("x|y", t.rows[0][0].joinToString("") { it.text })
        assertEquals(2, t.rows[0].size)
    }

    @Test
    fun `partial table renders while streaming once separator arrived`() {
        val md = "| Col1 | Col2 |\n|---|---|\n| uno | d"
        val t = parseMarkdown(md).filterIsInstance<Blk.Table>().single()
        assertEquals(1, t.rows.size)
        assertEquals("d", t.rows[0][1].joinToString("") { it.text })
    }

    @Test
    fun `plain text with a pipe is not a table`() {
        val md = "uso il pipe | nel testo normale\ne continuo qui"
        assertTrue(parseMarkdown(md).none { it is Blk.Table })
    }

    @Test
    fun `closed ui and mermaid fences are CodeBlocks with closed=true`() {
        val blocks = parseMarkdown("Guarda:\n\n```ui\n<button>x</button>\n```\n\n```mermaid\ngraph TD; a-->b;\n```")
        val ui = blocks.filterIsInstance<Blk.CodeBlock>().first { it.lang == "ui" }
        assertTrue("il fence chiuso deve essere closed", ui.closed)
        assertEquals("<button>x</button>", ui.body)
        val mmd = blocks.filterIsInstance<Blk.CodeBlock>().first { it.lang == "mermaid" }
        assertTrue(mmd.closed)
    }

    @Test
    fun `open ui fence during streaming is closed=false`() {
        val blocks = parseMarkdown("Guarda:\n\n```ui\n<button>parz")
        val ui = blocks.filterIsInstance<Blk.CodeBlock>().single()
        assertEquals("ui", ui.lang)
        assertTrue("fence non chiuso in streaming", !ui.closed)
    }

    @Test
    fun `four backtick fence keeps the nested three backtick block inside`() {
        // I modelli mostrano markdown dentro markdown: con la chiusura a 3 il
        // blocco si chiudeva a metà e perdeva i pezzi rientrati.
        val blocks = parseMarkdown("````markdown\n```kotlin\nfun x() = 1\n```\n````")
        val code = blocks.filterIsInstance<Blk.CodeBlock>()
        assertEquals(1, code.size)
        assertEquals("markdown", code.first().lang)
        assertEquals(true, code.first().closed)
        assertTrue(code.first().body.contains("```kotlin"))
        assertTrue(code.first().body.contains("fun x() = 1"))
    }

    @Test
    fun `link with balanced parens and a title keeps the whole url`() {
        // .../A_(b) è la forma normale degli URL Wikipedia: il vecchio regex si
        // fermava alla prima parentesi e il link puntava a metà.
        val spans = parseInline("[Obama](https://it.wikipedia.org/wiki/A_(b) \"titolo\") fine")
        val link = spans.first { it.styles.contains(SpanStyle.LINK) }
        assertEquals("Obama", link.text)
        assertEquals("https://it.wikipedia.org/wiki/A_(b)", link.link)
    }

    @Test
    fun `apostrophe inside a url does not swallow the link`() {
        // Regressione del parser parentesi-bilanciate: l'apostrofo nel mezzo di
        // una parola (L'Aquila, dell'oggetto) NON apre una quota.
        val spans = parseInline("[L](https://it.wikipedia.org/wiki/L'Aquila) fine")
        val link = spans.firstOrNull { it.styles.contains(SpanStyle.LINK) }
        check(link != null) { "link perso: $spans" }
        assertEquals("https://it.wikipedia.org/wiki/L'Aquila", link.link)
    }

    @Test
    fun `escaped pipe stays inside the table cell`() {
        val blocks = parseMarkdown("| cmd | out |\n|---|---|\n| a \\| b | ok |")
        val table = blocks.filterIsInstance<Blk.Table>().first()
        assertEquals(2, table.header.size)
        assertEquals(2, table.rows.first().size)
    }
}
