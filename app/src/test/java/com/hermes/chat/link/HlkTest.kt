package com.hermes.chat.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test del codec HLK/0.1: round-trip e rifiuto di TUTTE le deviazioni dal
 * contratto (campi ignoti, enum chiusi, id, dimensioni). Rifiuto = HlkException
 * con codice chiuso, mai repair.
 */
class HlkTest {

    private fun sample(
        type: HlkType = HlkType.REQ,
        op: HlkOp? = HlkOp.STATUS,
        seq: Long? = 7,
    ) = HlkEnvelope(
        type = type, sid = "ls-0123456789abcdef", cid = "c-0001", did = "android-abc",
        ts = 1_765_000_000.5, seq = seq, deadlineMs = 10_000, op = op,
    )

    @Test
    fun roundTripFullEnvelope() {
        val result = Json.parseToJsonElement("""{"status":"ok","untrusted":true}""")
        val env = sample(HlkType.RESP, op = HlkOp.DEVICE_INFO).copy(
            cap = HlkCap.SYSTEM_INFO,
            args = JsonObject(linkedMapOf("x" to JsonPrimitive(1))),
            ok = true,
            result = result,
            idem = "idem-42",
            reason = "per test",
        )
        val decoded = Hlk.decode(Hlk.encode(env))
        assertEquals(env, decoded)
    }

    @Test
    fun profileGrantRevokeOpsRoundTrip() {
        // Grant/revoca del profilo attack sul transport: il gateway li accetta
        // come req (protocol.OPS); il codec deve ammetterli, non rifiutarli.
        for (op in listOf(HlkOp.PROFILE_GRANT, HlkOp.PROFILE_REVOKE)) {
            val decoded = Hlk.decode(Hlk.encode(sample(HlkType.REQ, op = op)))
            assertEquals(op, decoded.op)
        }
    }

    @Test
    fun encodeOmitsAbsentOptionals() {
        val raw = Hlk.encode(sample(HlkType.HB, op = null))
        assertFalse("seq assente non deve comparire", listOf("\"ok\"", "\"result\"", "\"error\"")
            .any { raw.contains(it) })
        assertTrue(raw.contains("\"seq\":7"))
    }

    @Test
    fun roundTripHeartbeatMonotonicSeq() {
        val a = Hlk.decode(Hlk.encode(sample(HlkType.HB, op = null, seq = 0)))
        val b = Hlk.decode(Hlk.encode(sample(HlkType.HB, op = null, seq = 1)))
        assertEquals(0L, a.seq)
        assertEquals(1L, b.seq)
        assertTrue((b.seq ?: 0) > (a.seq ?: 0))
    }

    @Test
    fun rejectsUnknownField() {
        val e = assertThrows(HlkException::class.java) {
            Hlk.decode("""{"v":"hlk/0.1","type":"hb","sid":"s","cid":"c","did":"d","ts":1.0,"zetta":1}""")
        }
        assertEquals(HlkErrorCode.BAD_REQUEST, e.code)
        assertTrue(e.message!!.contains("zetta"))
    }

    @Test
    fun rejectsWrongVersion() {
        val e = assertThrows(HlkException::class.java) {
            Hlk.decode("""{"v":"hlk/0.2","type":"hb","sid":"s","cid":"c","did":"d","ts":1.0}""")
        }
        assertEquals(HlkErrorCode.BAD_REQUEST, e.code)
    }

    @Test
    fun rejectsMissingRequired() {
        assertThrows(HlkException::class.java) {
            Hlk.decode("""{"v":"hlk/0.1","type":"hb","sid":"s","cid":"c","ts":1.0}""") // did mancante
        }
    }

    @Test
    fun rejectsIdPatternViolation() {
        val e = assertThrows(HlkException::class.java) {
            Hlk.decode("""{"v":"hlk/0.1","type":"hb","sid":"ls con spazio","cid":"c","did":"d","ts":1.0}""")
        }
        assertEquals(HlkErrorCode.BAD_REQUEST, e.code)
    }

    @Test
    fun rejectsUnknownTypeOpAndErrorCode() {
        assertThrows(HlkException::class.java) {
            Hlk.decode("""{"v":"hlk/0.1","type":"xxx","sid":"s","cid":"c","did":"d","ts":1.0}""")
        }
        assertThrows(HlkException::class.java) {
            Hlk.decode("""{"v":"hlk/0.1","type":"req","sid":"s","cid":"c","did":"d","ts":1.0,"op":"telepatia"}""")
        }
        val e = assertThrows(HlkException::class.java) {
            Hlk.decode(
                """{"v":"hlk/0.1","type":"err","sid":"s","cid":"c","did":"d","ts":1.0,
                   "error":{"code":"oops","message":"m"}}""".trimIndent()
            )
        }
        assertEquals(HlkErrorCode.BAD_REQUEST, e.code)
    }

    @Test
    fun rejectsOversizedFrame() {
        // reason ha un tetto proprio (500): con 600 char scatta quello, restando
        // sotto il tetto frame (che invece si testa con result).
        val longReason = "x".repeat(600)
        val e = assertThrows(HlkException::class.java) {
            Hlk.decode("""{"v":"hlk/0.1","type":"hb","sid":"s","cid":"c","did":"d","ts":1.0,"reason":"$longReason"}""")
        }
        assertEquals(HlkErrorCode.BAD_REQUEST, e.code)
        val huge = "x".repeat(Hlk.MAX_FRAME_BYTES + 10)
        val e2 = assertThrows(HlkException::class.java) {
            Hlk.decode(
                """{"v":"hlk/0.1","type":"resp","sid":"s","cid":"c","did":"d","ts":1.0,
                   "result":{"blob":"$huge"}}""".trimIndent()
            )
        }
        assertEquals(HlkErrorCode.MESSAGE_TOO_LARGE, e2.code)
    }

    @Test
    fun rejectsOversizedArgs() {
        val blob = "y".repeat(Hlk.MAX_ARGS_BYTES + 1)
        val e = assertThrows(HlkException::class.java) {
            Hlk.decode(
                """{"v":"hlk/0.1","type":"req","sid":"s","cid":"c","did":"d","ts":1.0,
                   "op":"input","args":{"blob":"$blob"}}""".trimIndent()
            )
        }
        assertEquals(HlkErrorCode.MESSAGE_TOO_LARGE, e.code)
    }

    @Test
    fun rejectsWrongTypes() {
        // ts stringa, ok stringa, seq negativo, deadline_ms 0
        assertThrows(HlkException::class.java) {
            Hlk.decode("""{"v":"hlk/0.1","type":"hb","sid":"s","cid":"c","did":"d","ts":"1.0"}""")
        }
        assertThrows(HlkException::class.java) {
            Hlk.decode("""{"v":"hlk/0.1","type":"resp","sid":"s","cid":"c","did":"d","ts":1.0,"ok":"true"}""")
        }
        assertThrows(HlkException::class.java) {
            Hlk.decode("""{"v":"hlk/0.1","type":"hb","sid":"s","cid":"c","did":"d","ts":1.0,"seq":-1}""")
        }
        val e = assertThrows(HlkException::class.java) {
            Hlk.decode("""{"v":"hlk/0.1","type":"req","sid":"s","cid":"c","did":"d","ts":1.0,"op":"status","deadline_ms":0}""")
        }
        assertEquals(HlkErrorCode.BAD_REQUEST, e.code)
    }

    @Test
    fun rejectsMalformedJson() {
        assertThrows(HlkException::class.java) { Hlk.decode("non-json") }
        assertThrows(HlkException::class.java) { Hlk.decode("") }
    }

    @Test
    fun structuredErrorRoundTrip() {
        val env = sample(HlkType.ERR, op = null).copy(
            error = HlkError(HlkErrorCode.APPROVAL_REQUIRED, "serve approvazione per input"),
        )
        val decoded = Hlk.decode(Hlk.encode(env))
        assertEquals(HlkErrorCode.APPROVAL_REQUIRED, decoded.error!!.code)
        assertEquals("serve approvazione per input", decoded.error!!.message)
        assertNull(decoded.ok)
    }

    @Test
    fun encodeValidatesToo() {
        val e = assertThrows(HlkException::class.java) {
            Hlk.encode(sample().copy(sid = "sid con spazio"))
        }
        assertEquals(HlkErrorCode.BAD_REQUEST, e.code)
    }

    @Test
    fun respWithoutOkIsRejected() {
        val raw = """{"v":"hlk/0.1","type":"resp","sid":"ls-0123456789abcdef","cid":"c-0001","did":"android-abc","ts":1.0}"""
        val e = assertThrows(HlkException::class.java) { Hlk.decode(raw) }
        assertEquals(HlkErrorCode.BAD_REQUEST, e.code)
    }
}
