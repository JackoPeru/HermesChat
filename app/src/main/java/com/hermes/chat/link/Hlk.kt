package com.hermes.chat.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.nio.charset.StandardCharsets

/**
 * Codec HLK/0.1 (hermes-link/docs/PROTOCOL.md §1 + protocol/envelope.schema.json).
 * Validazione = reject, mai repair: campi ignoti, enum fuori lista, id malformati e
 * superamenti di dimensione producono sempre [HlkException] con un codice chiuso.
 * Nessuna dipendenza Android: puro JVM, testato nel source set unit test.
 */

/** Violazione del protocollo. Il codice appartiene alla lista chiusa ERROR_CODES. */
class HlkException(val code: HlkErrorCode, message: String) : Exception(message)

enum class HlkType(val wire: String) {
    REQ("req"), RESP("resp"), EVT("evt"), ERR("err"), HB("hb"), ACK("ack"),
}

/** Operations chiuse (schema "op" enum). */
enum class HlkOp(val wire: String) {
    STATUS("status"), CAPABILITIES("capabilities"), DEVICE_INFO("device_info"),
    SCREENSHOT("screenshot"), UI_TREE("ui_tree"), INPUT("input"),
    PROCESSES("processes"), RESOURCES("resources"), LOGS("logs"),
    TERMINAL("terminal"), FILES_LIST("files_list"), FILES_READ("files_read"),
    FILES_WRITE("files_write"), NETWORK_INFO("network_info"), APPS("apps"),
    REQUEST_PERMISSION("request_permission"), DISCONNECT("disconnect"),
    CANCEL("cancel"), HEARTBEAT("heartbeat"), UNLOCK("unlock"),
    // Concessione/revoca del profilo attack direttamente sul transport: il telefono
    // è il punto di mediazione e il gateway le accetta come req (protocol.OPS).
    PROFILE_GRANT("profile_grant"), PROFILE_REVOKE("profile_revoke"),
}

enum class HlkCap(val wire: String) {
    SCREEN_READ("screen.read"), SCREEN_STREAM("screen.stream"),
    INPUT_CONTROL("input.control"), SYSTEM_INFO("system.info"),
    PROCESSES_READ("processes.read"), LOGS_READ("logs.read"),
    FILES_READ("files.read"), FILES_WRITE("files.write"),
    TERMINAL_EXECUTE("terminal.execute"), APPS_MANAGE("apps.manage"),
    SYSTEM_MODIFY("system.modify"), NETWORK_READ("network.read"),
}

/** ERROR_CODES chiusi: mai altri valori on-the-wire. */
enum class HlkErrorCode(val wire: String) {
    BAD_REQUEST("bad_request"), NOT_AUTHORIZED("not_authorized"),
    SESSION_EXPIRED("session_expired"), CAPABILITY_DENIED("capability_denied"),
    APPROVAL_REQUIRED("approval_required"), NOT_SUPPORTED("not_supported"),
    TIMEOUT("timeout"), CANCELLED("cancelled"), DEVICE_UNREACHABLE("device_unreachable"),
    RATE_LIMITED("rate_limited"), MESSAGE_TOO_LARGE("message_too_large"),
    DUPLICATE("duplicate"), INVALID_STATE("invalid_state"), INTERNAL("internal"),
}

data class HlkError(val code: HlkErrorCode, val message: String)

/**
 * Envelope di controllo. I campi richiesti dallo schema sono non-null qui; gli
 * opzionali sono null e NON vengono emessi in encode (lo schema è aperto solo su
 * quelli opzionali: un campo presente ma vuoto non equivale ad assente).
 */
data class HlkEnvelope(
    val type: HlkType,
    val sid: String,
    val cid: String,
    val did: String,
    val ts: Double,
    val seq: Long? = null,
    val deadlineMs: Long? = null,
    val op: HlkOp? = null,
    val cap: HlkCap? = null,
    val args: JsonObject? = null,
    val ok: Boolean? = null,
    val result: JsonElement? = null,
    val error: HlkError? = null,
    val idem: String? = null,
    val reason: String? = null,
)

object Hlk {
    const val VERSION = "hlk/0.1"
    const val MAX_FRAME_BYTES = 512 * 1024
    const val MAX_ARGS_BYTES = 128 * 1024
    private const val MAX_REASON_LEN = 500
    private const val MAX_ERROR_MSG_LEN = 2000

    private val ID_RE = Regex("^[A-Za-z0-9._:-]{1,128}$")

    // Strict: niente lenient/ignoreUnknownKeys — la validazione è fatta qui a mano,
    // il parser deve solo produrre JsonElement senza perdonare la sintassi.
    private val strictJson = Json { isLenient = false; allowTrailingComma = false }

    private val wireToType = HlkType.entries.associateBy { it.wire }
    private val wireToOp = HlkOp.entries.associateBy { it.wire }
    private val wireToCap = HlkCap.entries.associateBy { it.wire }
    private val wireToError = HlkErrorCode.entries.associateBy { it.wire }

    /** Codifica e ri-valida l'output: encode non può produrre frame illegali. */
    fun encode(e: HlkEnvelope): String {
        val map = LinkedHashMap<String, JsonElement>()
        map["v"] = JsonPrimitive(VERSION)
        map["type"] = JsonPrimitive(e.type.wire)
        map["sid"] = JsonPrimitive(e.sid)
        map["cid"] = JsonPrimitive(e.cid)
        map["did"] = JsonPrimitive(e.did)
        map["ts"] = JsonPrimitive(e.ts)
        e.seq?.let { map["seq"] = JsonPrimitive(it) }
        e.deadlineMs?.let { map["deadline_ms"] = JsonPrimitive(it) }
        e.op?.let { map["op"] = JsonPrimitive(it.wire) }
        e.cap?.let { map["cap"] = JsonPrimitive(it.wire) }
        e.args?.let { map["args"] = it }
        e.ok?.let { map["ok"] = JsonPrimitive(it) }
        e.result?.let { map["result"] = it }
        e.error?.let {
            map["error"] = JsonObject(linkedMapOf(
                "code" to JsonPrimitive(it.code.wire),
                "message" to JsonPrimitive(it.message),
            ))
        }
        e.idem?.let { map["idem"] = JsonPrimitive(it) }
        e.reason?.let { map["reason"] = JsonPrimitive(it) }
        return encodeObject(JsonObject(map))
    }

    /** Serializza un JsonObject già costruito con la stessa validazione del decode. */
    fun encodeObject(obj: JsonObject): String {
        validate(obj) // mai un frame illegale fuori da qui
        val s = obj.toString()
        if (s.toByteArray(StandardCharsets.UTF_8).size > MAX_FRAME_BYTES) {
            throw HlkException(HlkErrorCode.MESSAGE_TOO_LARGE, "frame oltre $MAX_FRAME_BYTES byte")
        }
        return s
    }

    /** Decode + validazione strettissima. Ogni deviazione = HlkException. */
    fun decode(raw: String): HlkEnvelope {
        if (raw.toByteArray(StandardCharsets.UTF_8).size > MAX_FRAME_BYTES) {
            throw HlkException(HlkErrorCode.MESSAGE_TOO_LARGE, "frame oltre $MAX_FRAME_BYTES byte")
        }
        val parsed = try {
            strictJson.parseToJsonElement(raw)
        } catch (e: Exception) {
            throw HlkException(HlkErrorCode.BAD_REQUEST, "JSON non valido: ${e.message}")
        }
        return validate(parsed)
    }

    /** Valida un albero JSON già parsato e lo materializza in [HlkEnvelope]. */
    private fun validate(parsed: JsonElement): HlkEnvelope {
        if (parsed !is JsonObject) reject(HlkErrorCode.BAD_REQUEST, "l'envelope deve essere un oggetto JSON")
        parsed.keys.forEach { k ->
            if (k !in ALLOWED_KEYS) reject(HlkErrorCode.BAD_REQUEST, "campo sconosciuto: $k")
        }
        val v = parsed.str("v") ?: reject(HlkErrorCode.BAD_REQUEST, "v mancante")
        if (v != VERSION) reject(HlkErrorCode.BAD_REQUEST, "v deve essere esattamente $VERSION")
        val type = wireToType[parsed.str("type") ?: reject(HlkErrorCode.BAD_REQUEST, "type mancante")]
            ?: reject(HlkErrorCode.BAD_REQUEST, "type non ammesso")
        val sid = id(parsed, "sid"); val cid = id(parsed, "cid"); val did = id(parsed, "did")
        val ts = num(parsed, "ts")
        val seq = parsed.get("seq")?.let { intNonNeg(it, "seq") }
        val deadlineMs = parsed.get("deadline_ms")?.let {
            val d = intNonNeg(it, "deadline_ms")
            if (d == 0L) reject(HlkErrorCode.BAD_REQUEST, "deadline_ms deve essere > 0")
            d
        }
        val op = parsed.get("op")?.let { o ->
            if (o !is JsonPrimitive || !o.isString) reject(HlkErrorCode.BAD_REQUEST, "op deve essere una stringa")
            wireToOp[o.content] ?: reject(HlkErrorCode.BAD_REQUEST, "op non ammessa: ${o.content}")
        }
        val cap = parsed.get("cap")?.let { c ->
            if (c !is JsonPrimitive || !c.isString) reject(HlkErrorCode.BAD_REQUEST, "cap deve essere una stringa")
            wireToCap[c.content] ?: reject(HlkErrorCode.BAD_REQUEST, "cap non ammessa: ${c.content}")
        }
        val args = parsed.get("args")?.let { a ->
            if (a !is JsonObject) reject(HlkErrorCode.BAD_REQUEST, "args deve essere un oggetto")
            if (a.toString().toByteArray(StandardCharsets.UTF_8).size > MAX_ARGS_BYTES) {
                reject(HlkErrorCode.MESSAGE_TOO_LARGE, "args oltre $MAX_ARGS_BYTES byte")
            }
            a
        }
        val ok = parsed.get("ok")?.let { b ->
            if (b !is JsonPrimitive || b.isString) reject(HlkErrorCode.BAD_REQUEST, "ok deve essere un booleano")
            b.booleanOrNull ?: reject(HlkErrorCode.BAD_REQUEST, "ok deve essere un booleano")
        }
        if (type == HlkType.RESP && ok != true) {
            reject(HlkErrorCode.BAD_REQUEST, "resp richiede ok=true")
        }
        if (type == HlkType.ERR && ok == true) {
            reject(HlkErrorCode.BAD_REQUEST, "err non può avere ok=true")
        }
        val result = parsed.get("result")
        val error = parsed.get("error")?.let { e ->
            if (e !is JsonObject) reject(HlkErrorCode.BAD_REQUEST, "error deve essere un oggetto")
            if (e.keys.any { it != "code" && it != "message" }) {
                reject(HlkErrorCode.BAD_REQUEST, "error accetta solo code/message")
            }
            val code = wireToError[e.str("code") ?: reject(HlkErrorCode.BAD_REQUEST, "error.code mancante")]
                ?: reject(HlkErrorCode.BAD_REQUEST, "codice errore non ammesso")
            val message = e.str("message") ?: reject(HlkErrorCode.BAD_REQUEST, "error.message mancante")
            if (message.length > MAX_ERROR_MSG_LEN) {
                reject(HlkErrorCode.BAD_REQUEST, "error.message oltre $MAX_ERROR_MSG_LEN caratteri")
            }
            HlkError(code, message)
        }
        val idem = parsed.get("idem")?.let { id(parsed, "idem") }
        val reason = parsed.get("reason")?.let { r ->
            if (r !is JsonPrimitive || !r.isString) reject(HlkErrorCode.BAD_REQUEST, "reason deve essere una stringa")
            if (r.content.length > MAX_REASON_LEN) reject(HlkErrorCode.BAD_REQUEST, "reason oltre $MAX_REASON_LEN caratteri")
            r.content
        }
        return HlkEnvelope(type, sid, cid, did, ts, seq, deadlineMs, op, cap, args, ok, result, error, idem, reason)
    }

    private val ALLOWED_KEYS = setOf(
        "v", "type", "sid", "cid", "did", "seq", "ts", "deadline_ms", "op", "cap",
        "args", "ok", "result", "error", "idem", "reason",
    )

    private fun reject(code: HlkErrorCode, msg: String): Nothing = throw HlkException(code, msg)

    private fun JsonObject.str(key: String): String? {
        val e = get(key) ?: return null
        if (e !is JsonPrimitive || !e.isString) reject(HlkErrorCode.BAD_REQUEST, "$key deve essere una stringa")
        return e.content
    }

    private fun id(obj: JsonObject, key: String): String {
        val s = obj.str(key) ?: reject(HlkErrorCode.BAD_REQUEST, "$key mancante")
        if (!ID_RE.matches(s)) reject(HlkErrorCode.BAD_REQUEST, "$key non conforme a [A-Za-z0-9._:-]{1,128}")
        return s
    }

    private fun num(obj: JsonObject, key: String): Double {
        val e = obj[key] ?: reject(HlkErrorCode.BAD_REQUEST, "$key mancante")
        if (e !is JsonPrimitive || e.isString || e is JsonNull) reject(HlkErrorCode.BAD_REQUEST, "$key deve essere un numero")
        return e.content.toDoubleOrNull() ?: reject(HlkErrorCode.BAD_REQUEST, "$key non è un numero")
    }

    private fun intNonNeg(e: JsonElement, key: String): Long {
        if (e !is JsonPrimitive || e.isString || e is JsonNull) reject(HlkErrorCode.BAD_REQUEST, "$key deve essere un intero")
        val v = e.content.toLongOrNull() ?: reject(HlkErrorCode.BAD_REQUEST, "$key deve essere un intero")
        if (v < 0) reject(HlkErrorCode.BAD_REQUEST, "$key deve essere >= 0")
        return v
    }

    /** args JSON compatto da coppie (helper per payload di test/diagnostica). */
    fun buildArgs(vararg pairs: Pair<String, JsonElement>): JsonObject = JsonObject(linkedMapOf(*pairs))
}
