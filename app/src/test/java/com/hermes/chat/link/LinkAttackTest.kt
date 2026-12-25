package com.hermes.chat.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * La semantica del contratto attack_run interpretata lato telefono: risposta
 * aggregata, frame partiali con dedup per seq, cap dichiarati, cronologia
 * persistita. Tutto puro: fixture in-file, mai chiamate live. La regola che
 * attraversa tutto: ciò che il gateway non attesta non esiste.
 */
class LinkAttackTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun obj(s: String) = json.parseToJsonElement(s) as JsonObject

    private fun linesOf(vararg vals: String): JsonObject =
        obj("""{"lines":[${vals.joinToString(",") { "\"$it\"" }}]}""")

    private fun linesPayload(vararg vals: String) =
        linesOf(*vals)["lines"] as List<JsonElement>

    private fun run(id: String, finished: Boolean = false, lines: List<JsonElement> = emptyList()) =
        LinkAttackResult(id, "scan_ports", "10.0.0.1", 1_000L, lines = lines, finished = finished)

    // ------------------------------------------------------- validazione --

    @Test
    fun `target validi per ciascun kind passano`() {
        assertNull(validateAttackRequest("scan_ports", "192.168.1.6", emptyMap()))
        assertNull(validateAttackRequest("scan_ports", "hermes.tail85940c.ts.net", mapOf("ports" to "22-80,443")))
        // Il gateway accetta l'hyphen (attack_runs._TARGET_RE): l'app non deve divergere.
        assertNull(validateAttackRequest("scan_ports", "my-host.local", emptyMap()))
        assertNull(validateAttackRequest("http_probe", "https://example.org/a?b=1", emptyMap()))
        assertNull(validateAttackRequest("decode", "eyJhbGci", mapOf("fmt" to "jwt")))
    }

    @Test
    fun `target malformati vengono rifiutati con un motivo, mai silenziosamente`() {
        assertNotNull(validateAttackRequest("scan_ports", "https://x.example", emptyMap()))
        assertNotNull(validateAttackRequest("scan_ports", "", emptyMap()))
        assertNotNull(validateAttackRequest("scan_ports", "host name", emptyMap()))
        assertNotNull(validateAttackRequest("scan_ports", "host", mapOf("ports" to "22;80")))
        assertNotNull(validateAttackRequest("http_probe", "ftp://example.org", emptyMap()))
        assertNotNull(validateAttackRequest("decode", "abc", mapOf("fmt" to "klingon")))
        assertNotNull(validateAttackRequest("mystery", "x", emptyMap()))
        val long = "x".repeat(16 * 1024 + 1)
        assertNotNull(validateAttackRequest("decode", long, emptyMap()))
    }

    @Test
    fun `gli id generati rispettano il pattern HLK`() {
        val rid = newAttackRunId()
        assertTrue(rid, ATTACK_RUN_ID_RE.matches(rid) && rid.startsWith("ar-"))
        val pid = newProfileId()
        assertTrue(pid, ATTACK_RUN_ID_RE.matches(pid) && pid.startsWith("ap-"))
    }

    // -------------------------------------------------- risposta aggregata --

    @Test
    fun `risposta ok diventa una card conclusa con i dati del gateway`() {
        val payload = obj(
            """{"ok":true,"run_id":"ar-srv","kind":"scan_ports","target":"10.0.0.1",
               "lines":[{"port":22},{"port":80}],"truncated":false,"duration_ms":49}""",
        )
        val r = parseAttackResult(payload, "ar-cli", "scan_ports", "10.0.0.1", startTs = 5_000L)
        assertTrue(r.finished)
        assertEquals(2, r.lines.size)
        assertEquals(49L, r.durationMs)
        assertEquals(null, r.error)
        // L'ancora di correlazione resta quella del client: il gateway la ripete.
        assertEquals("ar-cli", r.runId)
    }

    @Test
    fun `duration_ms assente resta null, mai zero`() {
        val r = parseAttackResult(linesOf("a"), "ar-1", "decode", "v", 1L)
        assertNull(r.durationMs)
        assertTrue(r.finished)
    }

    @Test
    fun `l'errore del gateway viene attestato con il suo codice`() {
        val r = parseAttackResult(
            obj("""{"error":{"code":"rate_limited","message":"too many runs"}}"""),
            "ar-1", "scan_ports", "h", 1L,
        )
        assertEquals("rate_limited: too many runs", r.error)
        assertTrue(r.finished)
        val r2 = parseAttackResult(obj("""{"ok":false}"""), "ar-2", "scan_ports", "h", 1L)
        assertNotNull(r2.error)
    }

    @Test
    fun `il cap di 200 righe è dichiarato come truncated`() {
        val many = (1..250).map { "l$it" }.toTypedArray()
        val r = parseAttackResult(
            obj("""{"ok":true,"lines":[${(1..250).joinToString(",") { "\"l$it\"" }}]}"""),
            "ar-1", "scan_ports", "h", 1L,
        )
        assertEquals(ATTACK_MAX_LINES, r.lines.size)
        assertTrue(r.truncated)
    }

    // --------------------------------------------------------- partiali --

    @Test
    fun `le partiali si applicano in ordine di arrivo con dedup per seq`() {
        var runs = upsertRun(emptyList(), run("ar-1"))
        var (next, known) = mergeAttackPartial(runs, "ar-1", 0, linesPayload("a"))
        assertTrue(known)
        next = mergeAttackPartial(next, "ar-1", 0, linesPayload("a")).first // ripetuto
        next = mergeAttackPartial(next, "ar-1", 2, linesPayload("c")).first  // fuori ordine: ok
        val (final, k2) = mergeAttackPartial(next, "ar-1", 1, linesPayload("b"))
        assertTrue(k2)
        assertEquals(listOf("a", "c", "b"), final.single().lines.map { (it as kotlinx.serialization.json.JsonPrimitive).content })
        runs = final
    }

    @Test
    fun `run_id sconosciuto non crea mai una card`() {
        val runs = upsertRun(emptyList(), run("ar-1"))
        val (after, known) = mergeAttackPartial(runs, "ar-altro", 0, linesPayload("x"))
        assertEquals(false, known)
        assertEquals(1, after.size) // nessuna aggiunta
    }

    @Test
    fun `una run conclusa o interrotta non viene riaperta dalle partiali`() {
        val closed = upsertRun(emptyList(), run("ar-1", finished = true, lines = linesPayload("a")))
        val (after, known) = mergeAttackPartial(closed, "ar-1", 5, linesPayload("b"))
        assertTrue(known)
        assertEquals(1, after.single().lines.size)
        val stopped = upsertRun(emptyList(), run("ar-2").copy(interrupted = true))
        val after2 = mergeAttackPartial(stopped, "ar-2", 1, linesPayload("b")).first
        assertTrue(after2.single().lines.isEmpty())
    }

    @Test
    fun `il completamento sostituisce le righe parziali e unisce il resto`() {
        var runs = upsertRun(emptyList(), run("ar-1", lines = linesPayload("partial")))
        runs = mergeAttackPartial(runs, "ar-1", 0, linesPayload("p2")).first
        val completed = parseAttackResult(
            obj("""{"ok":true,"lines":["finale"],"duration_ms":10}"""),
            "ar-1", "scan_ports", "10.0.0.1", 1_000L,
        )
        val done = mergeAttackCompleted(runs, completed).single()
        assertEquals(listOf("finale"), done.lines.map { (it as kotlinx.serialization.json.JsonPrimitive).content })
        assertEquals(10L, done.durationMs)
        assertTrue(done.finished)
    }

    @Test
    fun `attack completed per una run non nota la aggiunge, e il cap tiene i piu recenti`() {
        val c = parseAttackResult(obj("""{"ok":true,"lines":["x"]}"""), "ar-new", "decode", "v", 9L)
        val runs = mergeAttackCompleted(emptyList(), c)
        assertEquals(1, runs.size)
        var many: List<LinkAttackResult> = emptyList()
        for (i in 1..(ATTACK_MAX_RUNS + 10)) many = upsertRun(many, run("ar-$i"))
        assertEquals(ATTACK_MAX_RUNS, many.size)
        assertEquals("ar-${ATTACK_MAX_RUNS + 10}", many.last().runId)
        assertTrue(many.none { it.runId == "ar-1" })
    }

    // --------------------------------------------------- cronologia persistita --

    @Test
    fun `la cronologia fa round-trip e all'overflow cadono i piu vecchi`() {
        val runs = (1..3).map { i ->
            LinkAttackResult(
                "ar-$i", "scan_ports", "h$i", i * 1_000L,
                lines = linesPayload("r".repeat(50)), truncated = false,
                durationMs = i.toLong(), finished = true, appliedSeqs = listOf(0L),
            )
        }
        val full = decodeAttackHistory(encodeAttackHistory(runs))
        assertEquals(3, full.size)
        assertEquals("ar-3", full.last().runId) // ordine cronologico preservato
        assertEquals(3L, full.last().durationMs)
        assertEquals(listOf(0L), full.last().appliedSeqs)

        val tight = decodeAttackHistory(encodeAttackHistory(runs, maxChars = 500))
        assertTrue("qualcosa deve cadere", tight.size < 3)
        assertTrue("cadono i MENO recenti", tight.none { it.runId == "ar-1" })
        assertTrue(tight.any { it.runId == "ar-3" })
    }

    @Test
    fun `cronologia corrotta o con id non conformi riparte vuota o monca, mai crash`() {
        assertTrue(decodeAttackHistory("").isEmpty())
        assertTrue(decodeAttackHistory("non-json").isEmpty())
        assertTrue(decodeAttackHistory("{}").isEmpty())
        val out = decodeAttackHistory("""[{"run_id":"cattura id!"},{"run_id":"ar-ok","kind":"decode"}]""")
        assertEquals(listOf("ar-ok"), out.map { it.runId })
    }

    // ------------------------------------------------------ renew scope --

    @Test
    fun `gli scope del renew vengono dallo stato, il fallback solo se serve`() {
        val profiles = listOf(
            LinkActiveProfile("ap-1", listOf("network.read", "terminal.execute"), 9_000L),
            LinkActiveProfile("ap-2", emptyList(), 9_000L),
        )
        assertEquals(
            listOf("network.read", "terminal.execute"),
            scopesForRenew(profiles, "ap-1", fallback = listOf("default")),
        )
        // Profilo presente ma senza scope dichiarati ⇒ fallback dichiarato.
        assertEquals(listOf("default"), scopesForRenew(profiles, "ap-2", fallback = listOf("default")))
        // Profilo sconosciuto ⇒ fallback, mai lista vuota silenziosa.
        assertEquals(listOf("default"), scopesForRenew(profiles, "ap-9", fallback = listOf("default")))
    }

    @Test
    fun mergeCompletedIsIdempotentOnRedundantFrames() {
        // La stessa run può chiudersi due volte (risposta HTTP + frame WS
        // completed): il merge non deve raddoppiare righe o creare due card.
        val base = listOf(
            LinkAttackResult(
                runId = "ar-dup", kind = "scan_ports", target = "127.0.0.1",
                startTs = 1L, lines = listOf(JsonPrimitive("h1")), finished = true,
                durationMs = 10L, appliedSeqs = listOf(0L),
            ),
        )
        val again = mergeAttackCompleted(base, parseAttackResult(
            buildJsonObject {
                put("run_id", "ar-dup")
                put("kind", "scan_ports")
                put("target", "127.0.0.1")
                put("duration_ms", 10L)
                put("lines", JsonArray(listOf(JsonPrimitive("h1"))))
            },
            "ar-dup", "scan_ports", "127.0.0.1", 1L,
        ))
        assertEquals(1, again.size)
        assertEquals(listOf("h1"), again.first().lines.map { (it as JsonPrimitive).content })
        assertTrue(again.first().finished)
    }
}
