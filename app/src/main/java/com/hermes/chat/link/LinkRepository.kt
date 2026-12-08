package com.hermes.chat.link

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Repo del Link: storage locale (SharedPreferences, key "hermes_link_prefs") e
 * chiamate HTTP verso il gateway Link (route v1/link/…, Authorization: Bearer).
 *
 * Scelte oneste e dichiarate:
 *  - storage "KeyStore-free": per ora SharedPreferences per l'URL gateway e per
 *    l'id conversazione; la CHIAVE non è copiata qui (viene letta di volta in
 *    volta dalla config dell'app) e non finisce MAI nei log o negli errori;
 *  - gli errori HTTP diventano [LinkApiException] con codice e messaggio del
 *    gateway, mai stringhe costruite a caso;
 *  - l'id conversazione HLK non è ancora emesso dal gateway in forma verificata:
 *    fino a lì generiamo un id locale conforme al pattern [A-Za-z0-9._:-] e lo
 *    stabiliamo nel primo status; è marked NOT VERIFIED nel contratto, non
 *    simulato.
 */
class LinkRepository(
    context: Context,
    /** La chiave Bearer del gateway: arriva dalla config dell'app, mai loggata. */
    private val bearer: suspend () -> String,
) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("hermes_link_prefs", Context.MODE_PRIVATE)

    private val json = Json { isLenient = false; ignoreUnknownKeys = true }

    private val http = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS)
        .build()

    // ------------------------------------------------------------- storage --

    fun linkUrl(): String = prefs.getString(KEY_URL, "") ?: ""

    fun saveLinkUrl(url: String) {
        val trimmed = url.trim()
        require(trimmed.isEmpty() || trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            "L'URL Link deve iniziare con http:// o https://"
        }
        if (trimmed.isNotEmpty()) trimmed.toHttpUrl() // fail-fast su URL malformato
        prefs.edit().putString(KEY_URL, trimmed).apply()
    }

    /** Id conversazione stabile per questo impianto (pattern id HLK). */
    fun conversationId(): String {
        prefs.getString(KEY_CONVERSATION, null)?.let { return it }
        val fresh = "conv-" + UUID.randomUUID().toString().replace("-", "").take(16)
        prefs.edit().putString(KEY_CONVERSATION, fresh).apply()
        return fresh
    }

    // ------------------------------------------------------------- HTTP API --

    /** GET /v1/link/status?conversation_id=... */
    suspend fun status(): JsonObject = get("v1/link/status")

    /** GET /v1/link/capabilities?conversation_id=... */
    suspend fun capabilities(): JsonObject = get("v1/link/capabilities")

    /**
     * POST /v1/link/approval {conversation_id, op, args, approved}: il campo
     * `approved` distingue approve/deny (contratto del task §HTTP API: body
     * {conversation_id,op,args}; l'estensione booleana è l'unica aggiunta e va
     * verificata alla prima integrazione reale col gateway).
     */
    suspend fun approval(op: String, args: JsonObject?, approved: Boolean): JsonObject =
        post("v1/link/approval", JsonObject(linkedMapOf(
            "conversation_id" to JsonPrimitive(conversationId()),
            "op" to JsonPrimitive(op),
            "args" to (args ?: JsonObject(emptyMap())),
            "approved" to JsonPrimitive(approved),
        )))

    /** POST /v1/link/disconnect {conversation_id}: emergency stop, immediato. */
    suspend fun disconnect(): JsonObject = post(
        "v1/link/disconnect",
        JsonObject(linkedMapOf("conversation_id" to JsonPrimitive(conversationId()))),
    )

    private suspend fun get(path: String): JsonObject = withContext(Dispatchers.IO) {
        val url = baseUrl(path).addQueryParameter("conversation_id", conversationId()).build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer ${bearer()}").get().build()
        execute(request)
    }

    private suspend fun post(path: String, body: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(baseUrl(path).build())
            .header("Authorization", "Bearer ${bearer()}")
            .post(body.toString().toRequestBody(JSON_MT)) // body HTTP, non envelope HLK: niente Hlk.encode
            .build()
        execute(request)
    }

    private fun baseUrl(path: String): okhttp3.HttpUrl.Builder {
        val stored = linkUrl()
        if (stored.isBlank()) {
            throw LinkApiException(0, "URL gateway Link non configurato: inserirlo nella schermata Link")
        }
        val root = if (stored.endsWith("/")) stored else "$stored/"
        return root.toHttpUrl().newBuilder().apply {
            // path segmentati, non concatenazione: un contesto sotto "/" non sposta la route
            path.split('/').forEach { addPathSegment(it) }
        }
    }

    private fun execute(request: Request): JsonObject =
        http.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                // Mai la chiave nel messaggio: solo codice HTTP ed eventuale errore
                // strutturato del gateway (campo "error"), troncati.
                val detail = runCatching {
                    (json.parseToJsonElement(body) as? JsonObject)?.get("error")?.toString()?.take(180)
                }.getOrNull()
                throw LinkApiException(resp.code, detail ?: "HTTP ${resp.code}")
            }
            val parsed = runCatching { json.parseToJsonElement(body) }
                .getOrElse { throw LinkApiException(resp.code, "risposta non-JSON dal gateway Link") }
            if (parsed !is JsonObject) throw LinkApiException(resp.code, "payload atteso oggetto JSON")
            parsed
        }

    class LinkApiException(val httpCode: Int, message: String) : Exception(message)

    companion object {
        private const val KEY_URL = "link_base_url"
        private const val KEY_CONVERSATION = "link_conversation_id"
        private val JSON_MT = "application/json; charset=utf-8".toMediaType()
        const val CONNECT_TIMEOUT_S = 10L
        const val READ_TIMEOUT_S = 10L
    }
}
