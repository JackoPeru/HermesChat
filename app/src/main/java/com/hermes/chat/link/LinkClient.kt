package com.hermes.chat.link

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Client WS HLK/0.1 verso il Link Gateway (`ws://<gateway>/v1/link/ws?sid=...`,
 * header Authorization: Bearer). Cycle di vita reale, non decorativo:
 *  - heartbeat `hb` ogni 2 s con `seq` monotono stretto; il server risponde `ack`;
 *  - lease di 6 s: se dal gateway non arriva nessun frame entro la lease la
 *    sessione è morta (PROTOCOL.md §2) e si chiude con session_expired;
 *  - correlazione req→resp/err per `cid`, con deadline esplicita;
 *  - close pulito: op `disconnect` best-effort poi ws.close(1000);
 *  - MAI reconnect automatico: dopo una revoca o un errore la riconnessione è
 *    solo su richiesta esplicita dell'utente (nuova chiamata a connect()).
 */
class LinkClient(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // WS: l'inattività è coperta dalla lease, non da OkHttp
        .build(),
    /** Sid emesso dal gateway (POST /v1/link/sessions). Se null, non possiamo
     *  connettere: HLK/0.1 non ammette sid inventati dal client (gap n.1). */
    private val gatewaySid: String? = null,
    /** Esecutore locale dei pochi op che il telefono esegue davvero (PhoneOps). */
    private val ops: PhoneOps? = null,
) {

    /** Callback del transport verso l'alto (ViewModel). Threading: thread OkHttp. */
    interface Handler {
        fun onOpen()
        /** evt/ack dal gateway (già validati dal codec). */
        fun onServerFrame(env: HlkEnvelope)
        /** req dal gateway (es. request_permission → approvazione da mostrare). */
        fun onServerRequest(env: HlkEnvelope)
        /** Sessione terminata per causa attestata: mai riavvio automatico qui. */
        fun onSessionEnded(code: HlkErrorCode, reason: String?)
    }

    private val sid: String = requireNotNull(gatewaySid) {
        "HLK/0.1: il sid nasce dal gateway (POST /v1/link/sessions), mai dal client"
    }
    @Volatile private var ws: WebSocket? = null
    @Volatile private var handler: Handler? = null
    // La chiusura può arrivare da più vie (closeCleanly/revoke + onClosed di
    // OkHttp, heartbeat su Main): check-then-set su un @Volatile non basta, due
    // thread possono vederlo false insieme. CAS = una sola transizione vera.
    private val ended = java.util.concurrent.atomic.AtomicBoolean(false)
    private var hbJob: Job? = null
    private val seq = AtomicLong(-1)
    private val lastInboundMs = AtomicLong(0)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<HlkEnvelope>>()
    @Volatile private var closedLocally = false
    @Volatile private var boundDid: String = ""

    val sessionId: String get() = sid

    /**
     * Gli callback dell'handler partono dai thread OkHttp: lo stato del
     * LinkViewModel (macchina a stati, _ui, timeline) è confinato alla Main —
     * qui si marshalla UNICA via d'uscita, così nessuna transizione vede
     * metà scrittura di un'altra (stessa lezione del confinamento 'A:' del
     * ChatViewModel).
     */
    private fun dispatchUi(block: (Handler) -> Unit) {
        // Main SENZA .immediate: da un thread OkHttp finisce in coda comunque, ma
        // se il chiamante è già sulla Main (es. heartbeat → endSession) l'immediate
        // eseguirebbe inline, anticipando i frame già in coda. La coda è l'ordine.
        scope.launch(Dispatchers.Main) { handler?.let(block) }
    }

    fun isConnected(): Boolean = ws != null

    /**
     * Connessione. L'URL gateway è http(s):// come da UI: qui diventa ws(s)://
     * con path /v1/link/ws e query sid. La chiave va SORELLO header Authorization:
     * mai nell'URL, mai nei log.
     */
    fun connect(gatewayBaseUrl: String, did: String, bearer: String, handler: Handler) {
        if (ws != null) throw HlkException(HlkErrorCode.INVALID_STATE, "connessione già attiva per $sid")
        if (bearer.isBlank()) throw HlkException(HlkErrorCode.NOT_AUTHORIZED, "chiave Link vuota")
        this.handler = handler
        this.boundDid = did
        closedLocally = false
        ended.set(false)
        val httpUrl = gatewayBaseUrl.trim().ensureTrailingSlash()
            .toHttpUrl() // fail-fast su URL malformato: IllegalArgumentException del wrapper OkHttp
            .newBuilder()
            .addPathSegment("v1").addPathSegment("link").addPathSegment("ws")
            .addQueryParameter("sid", sid)
            .build().toString()
        val wsUrl = if (httpUrl.startsWith("https://")) "wss://" + httpUrl.removePrefix("https://")
        else "ws://" + httpUrl.removePrefix("http://")
        val request = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $bearer")
            .build()
        lastInboundMs.set(nowMs())
        ws = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                this@LinkClient.dispatchUi { it.onOpen() }
                startHeartbeat()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                lastInboundMs.set(nowMs())
                val env = try {
                    Hlk.decode(text)
                } catch (e: HlkException) {
                    // Envelope malformato = violazione di protocollo: sessione chiusa,
                    // mai "provo a interpretare".
                    failSession(e.code, "envelope non conforme: ${e.message}")
                    return
                }
                when (env.type) {
                    HlkType.REQ -> {
                        val op = env.op
                        // req di un op: il transport DEVE rispondere con lo stesso
                        // cid, altrimenti l'agente prende un 504. Prima l'esecutore
                        // locale reale (device_info/resources), poi l'handler.
                        if (op != null && op != HlkOp.REQUEST_PERMISSION && ops?.handles(op) == true) {
                            runCatching { ops.execute(op) }
                                .onSuccess { result ->
                                    sendQuiet(HlkEnvelope(
                                        type = HlkType.RESP, sid = sid, cid = env.cid, did = didOf(env),
                                        ts = epochSeconds(), seq = nextSeq(), ok = true, result = result,
                                    ))
                                }
                                .onFailure { e ->
                                    val code = (e as? HlkException)?.code ?: HlkErrorCode.INTERNAL
                                    sendQuiet(HlkEnvelope(
                                        type = HlkType.ERR, sid = sid, cid = env.cid, did = didOf(env),
                                        ts = epochSeconds(), seq = nextSeq(), ok = false,
                                        error = HlkError(code, e.message ?: "errore locale"),
                                    ))
                                }
                        } else if (op != null && op != HlkOp.REQUEST_PERMISSION && op != HlkOp.DISCONNECT) {
                            // Esito onesto e immediato: non lasciamo l'agente in timeout.
                            sendQuiet(HlkEnvelope(
                                type = HlkType.ERR, sid = sid, cid = env.cid, did = didOf(env),
                                ts = epochSeconds(), seq = nextSeq(), ok = false,
                                error = HlkError(HlkErrorCode.NOT_SUPPORTED, "op '${op.wire}' non eseguito dal telefono"),
                            ))
                        } else {
                            this@LinkClient.dispatchUi { it.onServerRequest(env) }
                        }
                    }
                    HlkType.RESP, HlkType.ERR -> completePending(env)
                    HlkType.ACK, HlkType.EVT -> this@LinkClient.dispatchUi { it.onServerFrame(env) }
                    HlkType.HB -> sendQuiet(HlkEnvelope(
                        type = HlkType.ACK, sid = env.sid, cid = env.cid, did = did,
                        ts = epochSeconds(), seq = nextSeq(),
                    ))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== ws) return // socket già sostituito: non toccare la sessione corrente
                endSession(
                    if (closedLocally) HlkErrorCode.CANCELLED else HlkErrorCode.DEVICE_UNREACHABLE,
                    if (closedLocally) "chiusura locale" else "chiusura remota code=$code",
                )
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== ws) return // socket già sostituito
                endSession(HlkErrorCode.DEVICE_UNREACHABLE, "trasporto caduto: ${t.message}")
            }
        })
    }

    /**
     * req con correlazione: attende resp/err con lo stesso cid entro la deadline.
     * Sotto deadline → [HlkException] code=timeout; un err del gateway propaga il
     * suo codice chiuso.
     */
    suspend fun request(
        did: String,
        op: HlkOp,
        args: kotlinx.serialization.json.JsonObject? = null,
        idem: String? = null,
        deadlineMs: Long = REQUEST_DEADLINE_MS,
    ): HlkEnvelope {
        val sock = ws ?: throw HlkException(HlkErrorCode.INVALID_STATE, "nessuna connessione attiva")
        val cid = newCid()
        val env = HlkEnvelope(
            type = HlkType.REQ, sid = sid, cid = cid, did = did, ts = epochSeconds(),
            seq = nextSeq(), deadlineMs = deadlineMs, op = op, args = args, idem = idem,
        )
        val completion = CompletableDeferred<HlkEnvelope>()
        pending[cid] = completion
        if (!sock.send(Hlk.encode(env))) {
            pending.remove(cid)
            throw HlkException(HlkErrorCode.DEVICE_UNREACHABLE, "send rifiutata dal transport")
        }
        val reply = try {
            withTimeoutOrNull(deadlineMs) { completion.await() }
        } finally {
            pending.remove(cid)
        }
        if (reply == null || reply.type == HlkType.ERR || reply.ok == false) {
            val err = reply?.error ?: HlkError(HlkErrorCode.TIMEOUT, "nessuna risposta entro ${deadlineMs}ms")
            throw HlkException(err.code, err.message)
        }
        return reply
    }

    /**
     * Close pulito: op `disconnect` best-effort (non aspettiamo l'evento), poi
     * ws.close(1000). Chiusura locale → CANCELLED, mai sessione_expired.
     */
    fun closeCleanly(did: String) {
        closedLocally = true
        runCatching {
            ws?.send(Hlk.encode(HlkEnvelope(
                type = HlkType.REQ, sid = sid, cid = newCid(), did = did,
                ts = epochSeconds(), seq = nextSeq(), op = HlkOp.DISCONNECT,
            )))
        }
        ws?.close(1000, "client disconnect")
        endSession(HlkErrorCode.CANCELLED, "disconnessione utente")
    }

    /** Revoca: si chiude subito; la riconnessione NON è mai automatica qui. */
    fun revoke(reason: String?) {
        closedLocally = true
        ws?.close(1000, "revoked")
        endSession(HlkErrorCode.CANCELLED, reason ?: "revoked")
    }

    private fun startHeartbeat() {
        hbJob?.cancel()
        hbJob = scope.launch {
            while (true) {
                delay(HB_INTERVAL_MS)
                val current = ws ?: return@launch
                val idleMs = nowMs() - lastInboundMs.get()
                if (idleMs >= SESSION_LEASE_MS) {
                    failSession(
                        HlkErrorCode.SESSION_EXPIRED,
                        "nessun frame dal gateway da ${idleMs}ms (lease ${SESSION_LEASE_MS}ms)",
                    )
                    return@launch
                }
                val hb = HlkEnvelope(
                    type = HlkType.HB, sid = sid, cid = newCid(),
                    did = boundDid, ts = epochSeconds(), seq = nextSeq(),
                )
                if (!current.send(Hlk.encode(hb))) {
                    failSession(HlkErrorCode.DEVICE_UNREACHABLE, "send hb rifiutata")
                    return@launch
                }
            }
        }
    }

    private fun failSession(code: HlkErrorCode, reason: String) {
        ws?.cancel()
        endSession(code, reason)
    }

    private fun endSession(code: HlkErrorCode, reason: String?) {
        if (!ended.compareAndSet(false, true)) return
        hbJob?.cancel()
        hbJob = null
        ws = null
        pending.values.forEach {
            it.completeExceptionally(HlkException(code, reason ?: "sessione terminata"))
        }
        pending.clear()
        dispatchUi { it.onSessionEnded(code, reason) }
    }

    private fun completePending(env: HlkEnvelope) {
        pending[env.cid]?.complete(env)
        dispatchUi { it.onServerFrame(env) }
    }

    private fun sendQuiet(env: HlkEnvelope) {
        runCatching { ws?.send(Hlk.encode(env)) }
    }

    private fun nextSeq(): Long = seq.incrementAndGet()
    private fun didOf(env: HlkEnvelope): String = env.did
    private fun newCid(): String = "c-" + UUID.randomUUID().toString().replace("-", "").take(16)
    private fun epochSeconds(): Double = nowMs() / 1000.0

    private fun String.ensureTrailingSlash(): String =
        if (endsWith("/")) this else "$this/"

    companion object {
        // Costanti esplicite del ciclo di vita (PROTOCOL.md §2), non magic number.
        const val CONNECT_TIMEOUT_S = 15L
        const val HB_INTERVAL_MS = 2_000L
        const val SESSION_LEASE_MS = 6_000L
        const val REQUEST_DEADLINE_MS = 10_000L
    }
}
