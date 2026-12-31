package com.hermes.chat

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Parser markdown minimale, puro JVM (testabile): basta a heading, grassetto,
 * corsivo, code inline, code fence, elenchi puntati, tabelle GFM, link,
 * immagini markdown e righe MEDIA: del gateway. Non è CommonMark completo: è
 * sufficiente ai prompt e volutamente economico da riusare ad ogni batch di
 * delta in streaming.
 */
enum class SpanStyle { BOLD, ITALIC, CODE, LINK, STRIKETHROUGH }
enum class Align { LEFT, CENTER, RIGHT }

data class Span(val text: String, val styles: Set<SpanStyle> = emptySet(), val link: String? = null)

sealed interface Blk {
    data class Heading(val level: Int, val spans: List<Span>) : Blk
    data class Paragraph(val spans: List<Span>) : Blk
    data class Bullet(val depth: Int, val spans: List<Span>) : Blk
    data class OrderedBullet(val depth: Int, val number: Int, val spans: List<Span>) : Blk
    data class Quote(val spans: List<Span>) : Blk
    data class CodeBlock(val lang: String?, val body: String, val closed: Boolean = true) : Blk
    data class Image(val url: String, val alt: String) : Blk
    data class MediaRef(
        val path: String,
        val filename: String = "",
        val mimeType: String = "",
        val sizeBytes: Long = 0L,
        val caption: String = "",
    ) : Blk
    data class Table(
        val header: List<List<Span>>,
        val rows: List<List<List<Span>>>,
        val align: List<Align>,
    ) : Blk
}

/** Celle di una riga di tabella separate da '|' fuori dai code span. */
private fun splitTableRow(line: String): List<String> {
    var s = line.trim()
    if (s.startsWith("|")) s = s.substring(1)
    if (s.endsWith("|")) s = s.dropLast(1)
    val buf = StringBuilder()
    val out = mutableListOf<String>()
    var inCode = false
    var i = 0
    while (i < s.length) {
        val c = s[i]
        when {
            // \| è una pipe LITTORALE nelle tabelle markdown (la usano i modelli
            // per i comandi shell): spezzarla qui spezza le colonne e perde testo.
            c == '\\' && i + 1 < s.length && s[i + 1] == '|' -> { buf.append('|'); i += 2; continue }
            c == '`' -> { inCode = !inCode; buf.append(c) }
            c == '|' && !inCode -> { out.add(buf.toString()); buf.setLength(0) }
            else -> buf.append(c)
        }
        i++
    }
    out.add(buf.toString())
    return out.map { it.trim() }
}

/** Non-null solo se la riga è il separatore di una tabella (---|:--:|---:). */
private fun tableSeparator(line: String): List<Align>? {
    if (!line.contains('|') || !line.contains('-')) return null
    return splitTableRow(line).map { c ->
        if (!TSEP_CELL_RE.matches(c)) return null
        when {
            c.startsWith(":") && c.endsWith(":") -> Align.CENTER
            c.endsWith(":") -> Align.RIGHT
            else -> Align.LEFT
        }
    }
}

private val IMAGE_RE = Regex("^!\\[([^\\]]*)]\\(([^)]+)\\)\\s*$")
private val MEDIA_LINE_RE = Regex("^MEDIA:\\s*(.+)$")
private val MEDIA_URL_RE = Regex("^/v1/media/\\S+$")

/**
 * Il gateway può consegnare un artifact non-immagine come blocco JSON `media_file`
 * dentro il testo della risposta. Lo riconosciamo solo come oggetto completo e
 * standalone: il JSON dentro un fence resta codice e un oggetto incompleto durante
 * lo streaming resta testo fino al prossimo parse.
 */
private fun mediaFileBlock(lines: List<String>, start: Int): Pair<Blk.MediaRef, Int>? {
    if (start !in lines.indices || !lines[start].trimStart().startsWith("{")) return null
    val candidate = StringBuilder()
    var end = start
    while (end < lines.size && end < start + 40) {
        if (candidate.isNotEmpty()) candidate.append('\n')
        candidate.append(lines[end])
        end++
        if (!candidate.contains("\"media_file\"")) continue
        val obj = runCatching {
            ApiJson.json.parseToJsonElement(candidate.toString()) as? JsonObject
        }.getOrNull() ?: continue
        fun text(key: String): String? = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (text("type") != "media_file") return null
        val path = text("media_url")?.takeIf { it.isNotBlank() } ?: return null
        return Blk.MediaRef(
            path = path,
            filename = text("filename").orEmpty(),
            mimeType = text("mime_type").orEmpty(),
            sizeBytes = (obj["size_bytes"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L,
            caption = text("caption")?.takeIf { it.isNotBlank() } ?: text("alt").orEmpty(),
        ) to end
    }
    return null
}

/**
 * Link "[testo](url "titolo")" con parentesi bilanciate. Il vecchio regex si
 * fermava alla prima ")" e spezzava gli URL tipo .../A_(discography) — che
 * sono la forma normale di Wikipedia — e mangiava il titolo facoltativo che i
 * modelli emettono spesso.
 */
private class LinkHit(val start: Int, val end: Int, val text: String, val url: String)

private fun findLink(s: String): LinkHit? {
    var lb = 0
    while (true) {
        lb = s.indexOf('[', lb)
        if (lb < 0) return null
        val rb = s.indexOf(']', lb + 1)
        if (rb < 0) return null
        if (rb + 1 < s.length && s[rb + 1] == '(') {
            val sb = StringBuilder()
            var i = rb + 2
            var depth = 1
            var inQ = false
            var closed = false
            var prevIsSpace = false
            while (i < s.length) {
                val c = s[i]
                // Una quota apre il titolo SOLO dopo uno spazio: l'apostrofo nel
                // mezzo di una parola (L'Aquila, dell'oggetto) è testo letterale.
                when {
                    (c == '"' || c == '\'') && (inQ || prevIsSpace) -> { inQ = !inQ; sb.append(c) }
                    inQ -> sb.append(c)
                    c == '(' -> { depth++; sb.append(c) }
                    c == ')' -> { depth--; if (depth == 0) { closed = true; break }; sb.append(c) }
                    else -> sb.append(c)
                }
                prevIsSpace = c == ' '
                i++
            }
            if (closed) {
                // Il titolo facoltativo è il primo spazio fuori da parentesi/quotes.
                var raw = sb.toString()
                var d2 = 0
                var q2 = false
                var sp = -1
                for (k in raw.indices) {
                    val ch = raw[k]
                    if (ch == '"' || ch == '\'') q2 = !q2
                    else if (!q2) {
                        when (ch) {
                            '(' -> d2++
                            ')' -> d2--
                            else -> if (ch.isWhitespace() && d2 == 0) { sp = k }
                        }
                        if (sp >= 0) break
                    }
                }
                if (sp >= 0) raw = raw.substring(0, sp)
                return LinkHit(lb, i + 1, s.substring(lb + 1, rb), raw)
            }
        }
        lb = rb + 1
    }
}
// Hoisted: parseMarkdown rigira per intero a ogni token in streaming, le Regex
// ricompilate per riga costavano ~una compilazione per riga per delta.
private val HEADING_RE = Regex("^(#{1,6})\\s+(.*)$")
private val BULLET_RE = Regex("^(\\s*)[-*]\\s+(.*)$")
private val ORDERED_BULLET_RE = Regex("^(\\s*)(\\d+)[.)]\\s+(.*)$")
private val QUOTE_RE = Regex("^(\\s*)>\\s?(.*)$")

/** Apertura di un fence: indentura, numero di backtick, info string. */
private val FENCE_RE = Regex("^(\\s*)(`{3,})(.*)$")
private val TSEP_CELL_RE = Regex("^:?-+:?$")
// Solo questi scheme finiscono in un LinkAnnotation cliccabile (UriHandler Android
// apre intent con essi); tutto il resto resta testo letterale.
private val SAFE_LINK_SCHEMES = setOf("http", "https", "mailto")

fun parseMarkdown(src: String): List<Blk> {
    val blocks = mutableListOf<Blk>()
    var inCode = false
    var codeIndent = 0
    var codeTicks = 3
    var codeLang: String? = null
    val codeBuf = StringBuilder()
    val para = StringBuilder()

    fun flushPara() {
        if (para.isEmpty()) return
        val text = para.toString().trimEnd()
        para.setLength(0)
        if (text.isBlank()) return
        blocks.add(Blk.Paragraph(parseInline(text)))
    }

    fun flushCode(closed: Boolean) {
        blocks.add(Blk.CodeBlock(codeLang, codeBuf.toString().trimEnd('\n'), closed))
        codeBuf.setLength(0)
        codeLang = null
    }

    // Iterazione a indice: la tabella deve guardare avanti (riga separatore)
    // prima di decidere, e consuma tutte le righe successive.
    val lines = src.lines()
    var li = 0
    while (li < lines.size) {
        val raw = lines[li]
        li++
        val line = raw.trimEnd()
        // Il fence si chiude solo con lo stesso numero di backtick (o più) e con
        // indentura non maggiore: un blocco ````markdown che mostra un ```kotlin
        // non si chiude più a metà, e i rientri dentro un fence annidato non
        // perdono più i pezzi.
        val fence = FENCE_RE.matchEntire(line)
        if (fence != null) {
            val indent = fence.groupValues[1].length
            val ticks = fence.groupValues[2].length
            if (inCode && ticks >= codeTicks && indent <= codeIndent) {
                flushCode(true)
                inCode = false
                continue
            }
            if (!inCode) {
                flushPara()
                inCode = true
                codeIndent = indent
                codeTicks = ticks
                codeLang = fence.groupValues[3].trim().takeIf { it.isNotEmpty() }
                continue
            }
        }
        if (inCode) {
            codeBuf.append(raw).append('\n')
            continue
        }

        val artifact = if (line.trimStart().startsWith("{")) mediaFileBlock(lines, li - 1) else null
        if (artifact != null) {
            flushPara()
            blocks.add(artifact.first)
            li = artifact.second
            continue
        }
        if (MEDIA_LINE_RE.find(line)?.let { m ->
                flushPara()
                blocks.add(Blk.MediaRef(m.groupValues[1].trim()))
                true
            } == true
        ) {
            continue
        }
        val mediaUrl = line.trim()
        if (MEDIA_URL_RE.matches(mediaUrl)) {
            flushPara()
            blocks.add(Blk.MediaRef(mediaUrl, filename = mediaUrl.substringAfterLast('/')))
            continue
        }
        if (IMAGE_RE.find(line)?.let { m ->
                flushPara()
                blocks.add(Blk.Image(m.groupValues[2], m.groupValues[1]))
                true
            } == true
        ) {
            continue
        }

        val heading = HEADING_RE.find(line)
        if (heading != null) {
            flushPara()
            blocks.add(Blk.Heading(heading.groupValues[1].length, parseInline(heading.groupValues[2])))
            continue
        }

        val orderedBullet = ORDERED_BULLET_RE.find(line)
        if (orderedBullet != null) {
            flushPara()
            blocks.add(Blk.OrderedBullet(
                depth = orderedBullet.groupValues[1].length / 2,
                number = orderedBullet.groupValues[2].toInt(),
                spans = parseInline(orderedBullet.groupValues[3]),
            ))
            continue
        }

        val quote = QUOTE_RE.find(line)
        if (quote != null) {
            flushPara()
            blocks.add(Blk.Quote(parseInline(quote.groupValues[2])))
            continue
        }

        val bullet = BULLET_RE.find(line)
        if (bullet != null) {
            flushPara()
            blocks.add(Blk.Bullet(bullet.groupValues[1].length / 2, parseInline(bullet.groupValues[2])))
            continue
        }

        // Tabella GFM: riga con '|' seguita da riga separatore (---|:--:|---).
        // In streaming appare appena arriva il separatore: il parse è integrale
        // sul testo corrente, quindi l'header non "trabocca" nel paragrafo.
        if (line.contains('|') && li < lines.size) {
            val align = tableSeparator(lines[li].trim())
            if (align != null) {
                flushPara()
                val header = splitTableRow(line).map { parseInline(it) }
                val rows = mutableListOf<List<List<Span>>>()
                li++ // la riga separatore
                while (li < lines.size && lines[li].isNotBlank() && lines[li].contains('|')) {
                    rows.add(splitTableRow(lines[li]).map { parseInline(it) })
                    li++
                }
                blocks.add(Blk.Table(header, rows, align))
                continue
            }
        }

        if (line.isBlank()) {
            flushPara()
            continue
        }

        if (para.isNotEmpty()) para.append('\n')
        para.append(line)
    }
    if (inCode) flushCode(false) // fence non chiuso in streaming: mostra comunque il blocco parziale
    flushPara()
    return blocks
}

fun parseInline(src: String): List<Span> {
    val spans = mutableListOf<Span>()
    var rest = src
    while (rest.isNotEmpty()) {
        // link per primi: `codice` dentro un link non viene processata (limite accettato)
        val link = findLink(rest)
        val codeIdx = rest.indexOf('`')
        val boldIdx = rest.indexOf("**")
        val italicIdx = rest.indexOf('*')
        val strikeIdx = rest.indexOf("~~")

        val next = listOf(link?.start, codeIdx.takeIf { it >= 0 }, boldIdx.takeIf { it >= 0 }, italicIdx.takeIf { it >= 0 }, strikeIdx.takeIf { it >= 0 })
            .filterNotNull().minOrNull()
        if (next == null) {
            spans.add(Span(rest))
            break
        }
        if (next > 0) {
            spans.add(Span(rest.substring(0, next)))
            rest = rest.substring(next)
        }
        when {
            link != null && link.start == next -> {
                val scheme = link.url.substringBefore("://", link.url.substringBefore(':')).lowercase()
                if (scheme in SAFE_LINK_SCHEMES) {
                    spans.add(Span(link.text, setOf(SpanStyle.LINK), link.url))
                } else {
                    // Scheme non allowato (javascript:, data:): niente UriHandler, testo plain.
                    spans.add(Span(rest.substring(0, link.end - next)))
                }
                // il match è relativo alla stringa PRE trim del prefisso: conversione offset
                rest = rest.substring(link.end - next)
            }
            rest.startsWith("`") -> {
                val end = rest.indexOf('`', 1)
                if (end < 0) { spans.add(Span(rest)); break }
                spans.add(Span(rest.substring(1, end), setOf(SpanStyle.CODE)))
                rest = rest.substring(end + 1)
            }
            rest.startsWith("**") -> {
                val end = rest.indexOf("**", 2)
                if (end < 0) { spans.add(Span(rest)); break }
                spans.add(Span(rest.substring(2, end), setOf(SpanStyle.BOLD)))
                rest = rest.substring(end + 2)
            }
            rest.startsWith("~~") -> {
                val end = rest.indexOf("~~", 2)
                if (end < 0) { spans.add(Span(rest)); break }
                spans.add(Span(rest.substring(2, end), setOf(SpanStyle.STRIKETHROUGH)))
                rest = rest.substring(end + 2)
            }
            rest.startsWith("*") -> {
                val end = rest.indexOf('*', 1)
                if (end < 0) { spans.add(Span(rest)); break }
                spans.add(Span(rest.substring(1, end), setOf(SpanStyle.ITALIC)))
                rest = rest.substring(end + 1)
            }
            else -> { spans.add(Span(rest)); break }
        }
    }
    return spans.mergeAdjacentPlain()
}

private fun List<Span>.mergeAdjacentPlain(): List<Span> {
    val out = mutableListOf<Span>()
    for (s in this) {
        val last = out.lastOrNull()
        if (last != null && last.styles.isEmpty() && s.styles.isEmpty()) {
            out[out.size - 1] = Span(last.text + s.text)
        } else out.add(s)
    }
    return out.filter { it.text.isNotEmpty() }
}
