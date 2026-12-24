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
import kotlinx.serialization.json.longOrNull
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
 *  - storage in SharedPreferences ("hermes_link_prefs") per URL, modalità di
 *    provisioning e CHIAVE Link; la chiave è una credenziale device-scoped
 *    emessa dal gateway (hash lato server), mai il token hub né la chiave admin;
 *  - gli errori HTTP diventano [LinkApiException] con codice e messaggio del
 *    gateway, mai stringhe costruite a caso né credenziali nei messaggi;
 *  - l'id conversazione HLK viene generato localmente conforme al pattern e
 *    stabilito al primo enrollment/session.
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

    /**
     * Client DEDICATO alla sola attack_run: uno scan nmap può legittimamente
     * durare minuti (HARD_TIMEOUT_S = 60 nel gateway), i 10 s di READ_TIMEOUT_S
     * delle altre route la ucciderebbero a metà. newBuilder() condivide pool e
     * dispatcher, non è un secondo stack di connessioni; le altre route restano
     * con i loro 10 s.
     */
    private val attackHttp: OkHttpClient by lazy {
        http.newBuilder()
            .callTimeout(ATTACK_CALL_TIMEOUT_S, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS) // nessun timeout di read: comanda callTimeout
            .build()
    }

    // ------------------------------------------------------------- storage --

    fun linkUrl(): String = prefs.getString(KEY_URL, "") ?: ""

    /** Chiave SPECIFICA del Link Gateway: mai il token hub (API_SERVER_KEY). */
    fun linkKey(): String = prefs.getString(KEY_LINKKEY, "") ?: ""

    /** Target opzionale: se vuoto il gateway assegna il primo executor connesso. */
    fun targetDeviceId(): String = prefs.getString(KEY_TARGET, "") ?: ""

    fun saveTargetDeviceId(target: String) {
        val trimmed = target.trim()
        require(isValidLinkTargetDeviceId(trimmed)) {
            "target device id non valido"
        }
        prefs.edit().putString(KEY_TARGET, trimmed).apply()
    }

    /** “manual” (inserita da UI) o “auto” (enrollment dal gateway). */
    private fun provisionMode(): String = prefs.getString(KEY_PROVISION_MODE, "") ?: ""

    /**
     * Serve un nuovo enrollment automatico? Config manuale = no; auto già
     * completa = no; configurazioni legacy o assenti = sì (migrazione una volta).
     */
    fun provisioningNeeded(): Boolean {
        if (provisionMode() == MODE_MANUAL) return false
        if (provisionMode() == MODE_AUTO && linkUrl().isNotBlank() && linkKey().isNotBlank()) return false
        return true
    }

    fun saveLinkKey(key: String) {
        prefs.edit()
            .putString(KEY_LINKKEY, key.trim())
            .putString(KEY_PROVISION_MODE, MODE_MANUAL)
            .apply()
    }

    fun saveLinkUrl(url: String) {
        val trimmed = url.trim()
        require(trimmed.isEmpty() || trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            "L'URL Link deve iniziare con http:// o https://"
        }
        if (trimmed.isNotEmpty()) trimmed.toHttpUrl() // fail-fast su URL malformato
        prefs.edit()
            .putString(KEY_URL, trimmed)
            .putString(KEY_PROVISION_MODE, MODE_MANUAL)
            .apply()
    }

    /** Id conversazione stabile per questo impianto (pattern id HLK). */
    fun conversationId(): String {
        prefs.getString(KEY_CONVERSATION, null)?.let { return it }
        val fresh = "conv-" + UUID.randomUUID().toString().replace("-", "").take(16)
        prefs.edit().putString(KEY_CONVERSATION, fresh).apply()
        return fresh
    }

    /**
     * Provisioning automatico: usa il token hub già configurato nell'app per
     * ottenere dal Link Gateway una credenziale device-scoped. Il token hub
     * non viene salvato nelle preferenze Link né restituito dalla funzione.
     * Ritorna true se ha scritto una nuova configurazione.
     */
    suspend fun ensureProvisioned(hubBaseUrl: String, hubToken: String, deviceId: String): Boolean {
        if (!provisioningNeeded()) return false
        require(hubBaseUrl.isNotBlank() && hubToken.isNotBlank()) {
            "token/URL del hub non disponibili per il provisioning Link"
        }
        val base = deriveLinkBaseUrl(hubBaseUrl)
        val conv = conversationId()
        val resp = enroll(base, hubToken, deviceId, conv)
        val key = (resp["key"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            ?: throw LinkApiException(0, "enrollment senza chiave dal gateway Link")
        prefs.edit()
            .putString(KEY_URL, base)
            .putString(KEY_LINKKEY, key)
            .putString(KEY_PROVISION_MODE, MODE_AUTO)
            .apply()
        return true
    }

    private suspend fun enroll(
        base: String,
        hubToken: String,
        deviceId: String,
        conversationId: String,
    ): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject(linkedMapOf(
            "device_id" to JsonPrimitive(deviceId),
            "conversation_id" to JsonPrimitive(conversationId),
        ))
        val request = Request.Builder()
            .url(base.trimEnd('/') + "/v1/link/enroll")
            .header("Authorization", "Bearer $hubToken")
            .post(body.toString().toRequestBody(JSON_MT))
            .build()
        execute(http, request)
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
    suspend fun createSession(
        deviceId: String,
        level: String,
        targetDeviceId: String? = null,
    ): String {
        val body = linkedMapOf<String, JsonElement>(
            "device_id" to JsonPrimitive(deviceId),
            "conversation_id" to JsonPrimitive(conversationId()),
            "level" to JsonPrimitive(level),
            // Consenso esplicito del tap Connetti: accesso completo per tutta la sessione.
            "full_access" to JsonPrimitive(true),
        )
        if (!targetDeviceId.isNullOrBlank()) {
            body["target_device_id"] = JsonPrimitive(targetDeviceId)
        } else {
            // Il primo executor collegato diventa il dispositivo target.
            body["auto_target"] = JsonPrimitive(true)
        }
        val resp = post("v1/link/sessions", JsonObject(body))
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

    /** POST /v1/link/disconnect {conversation_id, sid?}: emergency stop, immediato. */
    suspend fun disconnect(sid: String? = null): JsonObject {
        val body = linkedMapOf<String, JsonElement>(
            "conversation_id" to JsonPrimitive(conversationId()),
        )
        if (!sid.isNullOrBlank()) body["sid"] = JsonPrimitive(sid)
        return post("v1/link/disconnect", JsonObject(body))
    }

    // ------------------------------------------------ attack run (controller) --

    /**
     * POST /v1/link/attack_run {sid, kind, target, args, run_id} →
     * `{ok:true, lines[], truncated, duration_ms?}` (o `{error:{code,message}}`).
     *
     * Il routing è per `sid`: è la sessione viva quella che porta level e grant,
     * e il gateway risolve un sid esplicito anche per una conversazione diversa
     * (test gateway `test_attack_run_by_sid_from_other_conversation`). La run
     * esegue SUL gateway: qui aspettiamo solo la pagina di righe, con il timeout
     * dedicato di [ATTACK_CALL_TIMEOUT_S] — gli unici 70 s del modulo.
     *
     * `runId` è generato dal client ([newAttackRunId]) ed è l'ancora di
     * correlazione dei frame `attack.partial`/`attack.completed` che arrivano
     * sul WS: per questo è un parametro, non un campo derivato dalla risposta.
     * Gli errori HTTP del gateway (400/403/404/428/504) restano
     * [LinkApiException]: è il chiamante a trasformarli in una card con `error`.
     */
    suspend fun attackRun(
        sid: String,
        kind: String,
        target: String,
        args: Map<String, String>,
        runId: String,
        startTs: Long = System.currentTimeMillis(),
    ): LinkAttackResult {
        require(ATTACK_RUN_ID_RE.matches(runId)) {
            "run_id non conforme a [A-Za-z0-9._:-]{1,128}"
        }
        val body = JsonObject(linkedMapOf<String, JsonElement>(
            "sid" to JsonPrimitive(sid),
            "kind" to JsonPrimitive(kind),
            "target" to JsonPrimitive(target),
            "run_id" to JsonPrimitive(runId),
            "args" to JsonObject(args.mapValues { JsonPrimitive(it.value) }),
        ))
        val resp = postWith(attackHttp, "v1/link/attack_run", body)
        return parseAttackResult(resp, runId, kind, target, startTs)
    }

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
        // Un grant appena fatto ha zero rinnovi usati: è un dato del protocollo,
        // non una stima (il conteggio lo tiene il gateway, lo legge list_profiles).
        return LinkActiveProfile(pid, scopes, System.currentTimeMillis() + (remaining * 1000).toLong(), 0)
    }

    /**
     * POST /v1/link/sessions/{sid}/profile/{pid}/renew: solo su richiesta
     * esplicita. Gli SCOPE li porta il chiamante (lo stato ViewModel, cioè ciò
     * che il gateway ha attestato su questa sessione): qui NON si prende mai una
     * cache interna — era il bug: renew con scope vuoti produceva un profilo che
     * non copriva più nessuna op, e il loop automatico ne chiedeva un secondo
     * grant con un secondo consenso.
     *
     * Un 428 `approval_required` (rinnovi finiti) arriva come [LinkApiException]
     * con httpCode 428: è il chiamante a decidere il "serve un nuovo consenso".
     */
    suspend fun renewProfile(
        sid: String,
        profileId: String,
        scopes: List<String>,
        nowMs: Long = System.currentTimeMillis(),
    ): LinkActiveProfile {
        val resp = post("v1/link/sessions/$sid/profile/$profileId/renew", JsonObject(emptyMap()))
        val remaining = (resp["expires_in_s"] as? JsonPrimitive)?.doubleOrNull
            ?: throw LinkApiException(0, "renew senza expires_in_s dal gateway")
        val renewals = (resp["renewals"] as? JsonPrimitive)?.longOrNull?.toInt()
        return LinkActiveProfile(profileId, scopes, nowMs + (remaining * 1000).toLong(), renewals)
    }

    /** GET /v1/link/sessions/{sid}/profile: solo profili attivi attestati. */
    suspend fun profiles(sid: String): List<LinkActiveProfile> =
        parseProfiles(get("v1/link/sessions/$sid/profile"), System.currentTimeMillis())

    /** DELETE /v1/link/sessions/{sid}/profile/{pid}: revoca esplicita, immediata. */
    suspend fun revokeProfile(sid: String, profileId: String): Boolean =
        (delete("v1/link/sessions/$sid/profile/$profileId")["revoked"] as? JsonPrimitive)?.content == "true"

    private suspend fun delete(path: String): JsonObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(baseUrl(path).build())
            .header("Authorization", "Bearer ${bearer()}")
            .delete().build()
        execute(http, request)
    }

    private suspend fun get(path: String): JsonObject = withContext(Dispatchers.IO) {
        val url = baseUrl(path).addQueryParameter("conversation_id", conversationId()).build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer ${bearer()}").get().build()
        execute(http, request)
    }

    private suspend fun post(path: String, body: JsonObject): JsonObject =
        postWith(http, path, body)

    private suspend fun postWith(client: OkHttpClient, path: String, body: JsonObject): JsonObject =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(baseUrl(path).build())
                .header("Authorization", "Bearer ${bearer()}")
                .post(body.toString().toRequestBody(JSON_MT)) // body HTTP, non envelope HLK: niente Hlk.encode
                .build()
            execute(client, request)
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

    private fun execute(client: OkHttpClient, request: Request): JsonObject =
        client.newCall(request).execute().use { resp ->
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
        private const val KEY_PROVISION_MODE = "link_provision_mode"
        private const val KEY_CONVERSATION = "link_conversation_id"
        private const val KEY_TARGET = "link_target_device_id"
        private const val MODE_AUTO = "auto"
        private const val MODE_MANUAL = "manual"
        private val JSON_MT = "application/json; charset=utf-8".toMediaType()
        const val CONNECT_TIMEOUT_S = 10L
        const val READ_TIMEOUT_S = 10L
        /** Solo attack_run: il gateway può stare al lavoro 60 s (HARD_TIMEOUT_S)
         *  e lo scan di una rete intera non si uccide a 10 s. */
        const val ATTACK_CALL_TIMEOUT_S = 70L
    }
}

private val LINK_TARGET_ID_RE = Regex("^[A-Za-z0-9._:-]{1,128}$")

internal fun isValidLinkTargetDeviceId(value: String): Boolean =
    value.isEmpty() || LINK_TARGET_ID_RE.matches(value)

/**
 * Deriva l'URL del Link Gateway dal base URL del hub Hermes già configurato.
 * Nel setup personale il hub è su :8642 e il relay Link su :8648; se l'URL è
 * già un endpoint Link (:8648) o un reverse proxy senza porta, resta l'origine.
 * Funzione pura: testabile senza Android.
 */
internal fun deriveLinkBaseUrl(hubBaseUrl: String): String {
    val hub = hubBaseUrl.trim().toHttpUrl()
    val relayPort = when (hub.port) {
        8642, 8647 -> 8648
        else -> hub.port
    }
    return hub.newBuilder()
        .port(relayPort)
        .encodedPath("/")
        .query(null)
        .fragment(null)
        .build()
        .toString()
}

/**
 * Parsing del payload list_profiles del gateway:
 * `{"profiles":[{"profile_id","scopes":[…],"expires_in_s","renewals"}]}`.
 * Funzione pura con `nowMs` iniettato: testabile in JVM senza orologi reali.
 * Elementi senza id → saltati (mai inventati).
 *
 * `renewals` è il conteggio dei rinnovi già fatti: il gateway lo restituisce e
 * prima lo buttiamo via, per cui il pulsante "Rinnova" non diceva QUANTI ne
 * restano (il limite è PROFILE_MAX_RENEWALS del gateway). Assente ⇒ null, e la
 * UI lo dichiara come "non dichiarato", mai come 0.
 */
internal fun parseProfiles(obj: JsonObject, nowMs: Long): List<LinkActiveProfile> =
    ((obj["profiles"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val pid = (o["profile_id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
        val scopes = (o["scopes"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
            ?: emptyList()
        val remaining = (o["expires_in_s"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
        if (remaining <= 0.0) return@mapNotNull null // già scaduto per il gateway: non mostriamo vita falsa
        val renewals = (o["renewals"] as? JsonPrimitive)?.longOrNull?.toInt()
        LinkActiveProfile(pid, scopes, nowMs + (remaining * 1000).toLong(), renewals)
    }
