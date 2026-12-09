package com.hermes.chat.link

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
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

    /** Chiave SPECIFICA del Link Gateway: mai il token hub (API_SERVER_KEY). */
    fun linkKey(): String = prefs.getString(KEY_LINKKEY, "") ?: ""

    fun saveLinkKey(key: String) {
        prefs.edit().putString(KEY_LINKKEY, key.trim()).apply()
    }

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
     * POST /v1/link/sessions: la sessione nasce dal GATEWAY, non dal telefono.
     * Ritorna il sid reale da usare sul transport WS (era il gap n.1 trovato in
     * revisione: l'app generava un sid proprio che il gateway non conosceva).
     */
    suspend fun createSession(deviceId: String, level: String): String {
        val resp = post("v1/link/sessions", JsonObject(linkedMapOf(
            "device_id" to JsonPrimitive(deviceId),
            "conversation_id" to JsonPrimitive(conversationId()),
            "level" to JsonPrimitive(level),
        )))
        return (resp["sid"] as? JsonPrimitive)?.content
            ?: throw LinkApiException(0, "creazione sessione senza sid dal gateway")
    }

    /** POST /v1/link/sessions/{sid}/state: il telefono è il punto di mediazione,
     *  quindi è lui che dichiara le transizioni (reason="phone" nel contratto). */
    suspend fun transition(sid: String, state: String): JsonObject =
        post("v1/link/sessions/$sid/state", JsonObject(linkedMapOf(
            "state" to JsonPrimitive(state),
            "reason" to JsonPrimitive("phone"),
        )))

    /** GET /v1/link/approvals: pending per la conversazione (era il gap n.3:
     *  gli eventi approval.requested vanno solo al socket dell'esecutore). */
    suspend fun pendingApprovals(): List<LinkApprovalDto> =
        get("v1/link/approvals")["approvals"]
            ?.let { it as? JsonArray }
            ?.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                LinkApprovalDto(
                    id = id,
                    op = (o["op"] as? JsonPrimitive)?.content ?: "unknown",
                    argsHash = (o["args_hash"] as? JsonPrimitive)?.content ?: "",
                    expiresAt = (o["expires_at"] as? JsonPrimitive)?.doubleOrNull,
                )
            } ?: emptyList()

    /**
     * POST /v1/link/approval/{id} {decision}: rotta REALE del gateway (era il
     * gap n.2: qui si usava POST /v1/link/approval con body op/approved).
     */
    suspend fun resolveApproval(approvalId: String, approved: Boolean): JsonObject =
        post("v1/link/approval/$approvalId", JsonObject(linkedMapOf(
            "decision" to JsonPrimitive(if (approved) "approve" else "reject"),
        )))

    data class LinkApprovalDto(
        val id: String,
        val op: String,
        val argsHash: String,
        val expiresAt: Double?,
    )

    /** POST /v1/link/disconnect {conversation_id}: emergency stop, immediato. */
    suspend fun disconnect(): JsonObject = post(
        "v1/link/disconnect",
        JsonObject(linkedMapOf("conversation_id" to JsonPrimitive(conversationId()))),
    )

    // -------------------------------------------- profili attack (modalità attacco) --

    /**
     * POST /v1/link/sessions/{sid}/profile: grant pre-autorizzato scope-limited.
     * L'assolutizzazione della scadenza è locale (now + expires_in_s): il gateway
     * dichiara il restante, non un epoch — coerente con list_profiles.
     */
    suspend fun grantProfile(sid: String, scopes: List<String>, ttlS: Int): LinkActiveProfile {
        val resp = post("v1/link/sessions/$sid/profile", JsonObject(linkedMapOf(
            "scopes" to JsonArray(scopes.map { JsonPrimitive(it) }),
            "ttl_s" to JsonPrimitive(ttlS),
        )))
        val pid = (resp["profile_id"] as? JsonPrimitive)?.content
            ?: throw LinkApiException(0, "grant profilo senza profile_id dal gateway")
        val remaining = (resp["expires_in_s"] as? JsonPrimitive)?.doubleOrNull ?: ttlS.toDouble()
        return LinkActiveProfile(pid, scopes, System.currentTimeMillis() + (remaining * 1000).toLong())
    }

    /** POST /v1/link/sessions/{sid}/profile/{pid}/renew: solo su richiesta esplicita. */
    suspend fun renewProfile(sid: String, profileId: String): LinkActiveProfile {
        val resp = post("v1/link/sessions/$sid/profile/$profileId/renew", JsonObject(emptyMap()))
        val remaining = (resp["expires_in_s"] as? JsonPrimitive)?.doubleOrNull
            ?: throw LinkApiException(0, "renew senza expires_in_s dal gateway")
        val scopes = (profilesCache[sid] ?: emptyList()).firstOrNull { it.id == profileId }?.scopes
            ?: emptyList()
        return LinkActiveProfile(profileId, scopes, System.currentTimeMillis() + (remaining * 1000).toLong())
    }

    /** Cache ultimo elenco profili letto per sid: serve solo a conservare gli
     * scope nel refresh locale, non è mai fonte di verità sulla scadenza. */
    private val profilesCache = java.util.concurrent.ConcurrentHashMap<String, List<LinkActiveProfile>>()

    /** GET /v1/link/sessions/{sid}/profile: solo profili attivi attestati. */
    suspend fun profiles(sid: String): List<LinkActiveProfile> =
        parseProfiles(get("v1/link/sessions/$sid/profile"), System.currentTimeMillis())
            .also { profilesCache[sid] = it }

    /** DELETE /v1/link/sessions/{sid}/profile/{pid}: revoca esplicita, immediata. */
    suspend fun revokeProfile(sid: String, profileId: String): Boolean =
        (delete("v1/link/sessions/$sid/profile/$profileId")["revoked"] as? JsonPrimitive)?.content == "true"

    private suspend fun delete(path: String): JsonObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(baseUrl(path).build())
            .header("Authorization", "Bearer ${bearer()}")
            .delete().build()
        execute(request)
    }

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
        private const val KEY_LINKKEY = "link_gateway_key"
        private const val KEY_CONVERSATION = "link_conversation_id"
        private val JSON_MT = "application/json; charset=utf-8".toMediaType()
        const val CONNECT_TIMEOUT_S = 10L
        const val READ_TIMEOUT_S = 10L
    }
}

/**
 * Parsing del payload list_profiles del gateway:
 * `{"profiles":[{"profile_id","scopes":[…],"expires_in_s","renewals"}]}`.
 * Funzione pura con `nowMs` iniettato: testabile in JVM senza orologi reali.
 * Elementi senza id → saltati (mai inventati).
 */
internal fun parseProfiles(obj: JsonObject, nowMs: Long): List<LinkActiveProfile> =
    ((obj["profiles"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val pid = (o["profile_id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
        val scopes = (o["scopes"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
            ?: emptyList()
        val remaining = (o["expires_in_s"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        if (remaining <= 0.0) return@mapNotNull null // già scaduto per il gateway: non mostriamo vita falsa
        LinkActiveProfile(pid, scopes, nowMs + (remaining * 1000).toLong())
    }
