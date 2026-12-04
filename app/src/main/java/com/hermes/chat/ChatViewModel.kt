package com.hermes.chat

import android.app.Application
import android.media.MediaPlayer
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.sse.EventSource
import java.io.File

data class ChatScreenState(
    val sessionId: String? = null,
    val sessionTitle: String? = null,
    val chat: ChatUiState = ChatUiState(),
    val loading: Boolean = false,
    val banner: String? = null,
    val model: String? = null,
)

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    private val hermesApp = app as HermesChatApp

    private val _sessions = MutableStateFlow<List<SessionRow>>(emptyList())
    val sessions: StateFlow<List<SessionRow>> = _sessions.asStateFlow()

    private val _ui = MutableStateFlow(ChatScreenState())
    val ui: StateFlow<ChatScreenState> = _ui.asStateFlow()

    private val _models = MutableStateFlow<List<String>>(emptyList())
    val models: StateFlow<List<String>> = _models.asStateFlow()

    /** Testo da precaricare nel composer (azione "Modifica" su un messaggio). */
    private val _prefill = MutableStateFlow<String?>(null)
    val prefill: StateFlow<String?> = _prefill.asStateFlow()

    /** Testo dettato dal microfono da aggiungere al composer. */
    private val _dictation = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val dictation: SharedFlow<String> = _dictation

    /** Messaggio in lettura ad alta voce (id UiMsg) o null. */
    private val _ttsPlaying = MutableStateFlow<String?>(null)
    val ttsPlaying: StateFlow<String?> = _ttsPlaying.asStateFlow()

    private var eventSource: EventSource? = null
    private val incoming = MutableSharedFlow<StreamEvent>(extraBufferCapacity = 2048)
    private var refreshJob: Job? = null
    private var player: MediaPlayer? = null

    // Telemetria engine (contatori reali da /v1/engine/metrics): null = niente numeri.
    private var telemetryJob: Job? = null
    private var runStartEpochSec = 0.0
    private val _liveGen = MutableStateFlow<LiveGen?>(null)
    val liveGen: StateFlow<LiveGen?> = _liveGen.asStateFlow()

    // Il chip modello mostra il motore REALE (engine.model da /metrics), non etichette configurate.
    private val _engine = MutableStateFlow<EngineInfo?>(null)
    val engine: StateFlow<EngineInfo?> = _engine.asStateFlow()

    init {
        // Riduzione centralizzata: ogni evento SSE passa dal Reducer puro (testato su fixture).
        viewModelScope.launch {
            incoming.collect { ev ->
                _ui.update { it.copy(chat = Reducer.apply(it.chat, ev)) }
                if (ev.type == "run.completed" || ev.type == "run.failed" || ev.type == "run.cancelled") {
                    telemetryJob?.cancel()
                    _liveGen.value = null
                    attachRunMetrics()
                }
            }
        }
        restoreCacheThenSync()
        // Avvio: attendi l'inizializzazione del runtime, poi carica l'identità reale del motore.
        viewModelScope.launch {
            repeat(12) {
                if (client() != null) refreshEngine()
                if (_engine.value != null) return@launch
                delay(2_000)
            }
        }
    }

    /** Polling del motore mentre il run è in corso: tok/s live reale (niente stime). */
    private fun startTelemetry() {
        telemetryJob?.cancel()
        runStartEpochSec = System.currentTimeMillis() / 1000.0
        telemetryJob = viewModelScope.launch {
            while (_ui.value.chat.running) {
                val c = client() ?: break
                try {
                    val m = c.engineMetrics()
                    _liveGen.value = EngineMetrics.live(m)
                    EngineMetrics.engineInfo(m)?.let { _engine.value = it }
                } catch (_: Exception) {
                    _liveGen.value = null
                }
                delay(1_200)
            }
            _liveGen.value = null
        }
    }

    /** Attacca i contatori misurati della chiamata-risposta all'ultimo messaggio assistant. */
    private fun attachRunMetrics() = viewModelScope.launch {
        delay(500) // il motore scrive nel log di richiesta a fine chiamata
        val c = client() ?: return@launch
        try {
            val gen = EngineMetrics.lastRunMetrics(c.engineMetrics(), runStartEpochSec) ?: return@launch
            _ui.update { st ->
                val idx = st.chat.items.indexOfLast { it.role == "assistant" && it.state != "streaming" }
                if (idx < 0) st else {
                    val updated = st.chat.items.toMutableList()
                    updated[idx] = updated[idx].copy(gen = gen)
                    st.copy(chat = st.chat.copy(items = updated))
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun client(): GatewayClient? = hermesApp.runtime.value?.client

    fun restoreCacheThenSync() {
        hermesApp.cacheStore.loadSessions()?.let { _sessions.value = it }
        refreshSessions()
        loadModels()
    }

    fun refreshSessions() {
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { c.listSessions() }
                .onSuccess { rows ->
                    _sessions.value = rows
                    hermesApp.cacheStore.saveSessions(rows)
                }
                .onFailure { e -> _ui.update { it.copy(banner = errorText(e)) } }
        }
    }

    /** L'identità che il motore riporta di sé (engine.model via GET /v1/engine/metrics). */
    fun refreshEngine() {
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { EngineMetrics.engineInfo(c.engineMetrics()) }.onSuccess { _engine.value = it }
        }
    }

    /** GET /v1/models: profili agente disponibili sul gateway (model picker). */
    fun loadModels() {
        refreshEngine()
        val c = client() ?: return
        if (_models.value.isNotEmpty()) return
        viewModelScope.launch {
            runCatching { c.listModels() }.onSuccess { _models.value = it }
        }
    }

    fun setModel(model: String?) {
        _ui.update { it.copy(model = model) }
    }

    fun openSession(id: String) {
        closeStream()
        val cached = hermesApp.cacheStore.loadMessages(id)
        val row = _sessions.value.firstOrNull { it.id == id }
        _ui.value = ChatScreenState(
            sessionId = id, sessionTitle = row?.title, model = row?.model,
            chat = cached?.let { Reducer.seeded(it) } ?: ChatUiState(), loading = true,
        )
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { c.listMessages(id) }
                .onSuccess { rows ->
                    hermesApp.cacheStore.saveMessages(id, rows)
                    _ui.update { if (it.sessionId == id) it.copy(chat = Reducer.seeded(rows), loading = false) else it }
                }
                .onFailure { e ->
                    _ui.update { if (it.sessionId == id) it.copy(loading = false, banner = if (cached != null) "Storia dal server non aggiornata: ${errorText(e)}" else errorText(e)) else it }
                }
        }
    }

    fun deleteSession(id: String) {
        val c = client() ?: return
        if (_ui.value.sessionId == id) newChat()
        _sessions.update { rows -> rows.filterNot { it.id == id } }
        viewModelScope.launch {
            runCatching { c.deleteSession(id) }
                .onSuccess { hermesApp.cacheStore.saveSessions(_sessions.value) }
                .onFailure { e -> _ui.update { it.copy(banner = "Eliminazione fallita: ${errorText(e)}") }; refreshSessions() }
        }
    }

    /** Rinomina e/o fissa una sessione (PATCH sul gateway: vale anche da desktop). */
    fun updateSession(id: String, title: String? = null, pinned: Boolean? = null) {
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { c.updateSession(id, title, pinned) }
                .onSuccess {
                    _sessions.update { rows ->
                        rows.map { if (it.id == id) it.copy(title = title ?: it.title, pinned = pinned ?: it.pinned) else it }
                    }
                    hermesApp.cacheStore.saveSessions(_sessions.value)
                    if (_ui.value.sessionId == id) _ui.update { it.copy(sessionTitle = title ?: it.sessionTitle) }
                }
                .onFailure { e -> _ui.update { it.copy(banner = "Aggiornamento sessione fallito: ${errorText(e)}") }; refreshSessions() }
        }
    }

    /** Testo esportabile/condivisibile di una sessione. */
    suspend fun exportText(id: String): String? {
        val c = client() ?: return null
        return runCatching {
            c.listMessages(id).filter { it.role == "user" || it.role == "assistant" }
                .joinToString("\n\n") { m ->
                    val who = if (m.role == "user") "TU" else "HERMES"
                    "$who:\n${textOf(m.content)}"
                }
        }.getOrNull()
    }

    fun newChat() {
        closeStream()
        stopTts()
        _ui.value = ChatScreenState()
    }

    /**
     * Invio. attachments sono data URL image/jpeg già compressi: il gateway li
     * accetta come parti multimodali native (verificato su _normalize_multimodal_content).
     */
    fun send(text: String, attachments: List<String> = emptyList()) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachments.isEmpty()) return
        var sid = _ui.value.sessionId
        val model = _ui.value.model
        viewModelScope.launch {
            val c = client() ?: run { _ui.update { it.copy(banner = "Gateway non configurato.") }; return@launch }
            if (sid == null) {
                runCatching { c.createSession(trimmed.ifEmpty { "Chat da HermesChat" }.take(48)).also { row ->
                    _sessions.update { listOf(row) + it.filterNot { s -> s.id == row.id } }
                } }.onFailure { e ->
                    _ui.update { it.copy(banner = "Creazione sessione fallita: ${errorText(e)}") }
                    return@launch
                }.onSuccess { sid = it.id }
                _ui.update { it.copy(sessionId = sid, sessionTitle = trimmed.take(48)) }
            }
            _ui.update { it.copy(chat = Reducer.appendUser(it.chat, trimmed, attachments), banner = null) }
            val messageJson = if (attachments.isEmpty()) {
                GatewayClient.jsonString(trimmed)
            } else {
                buildString {
                    append('[')
                    if (trimmed.isNotEmpty()) append("""{"type":"text","text":""").append(GatewayClient.jsonString(trimmed)).append('}')
                    for (a in attachments) {
                        if (isNotEmpty()) append(',')
                        append("""{"type":"image_url","image_url":{"url":""").append(GatewayClient.jsonString(a)).append("}}")
                    }
                    append(']')
                }
            }
            ChatService.start(getApplication())
            startTelemetry()
            eventSource = c.chatStream(sid!!, messageJson, model,
                onEvent = { ev -> incoming.tryEmit(ev) },
                onClosed = { err ->
                    if (err != null) _ui.update { it.copy(banner = errorText(err)) }
                    // Lo stream è chiuso: se il run non ha emesso done, assesta lo stato.
                    _ui.update { st ->
                        if (!st.chat.running) st else {
                            val settled = st.chat.items.map {
                                if (it.state == "streaming" && it.text.isBlank()) it.copy(state = "failed") else it
                            }
                            st.copy(chat = st.chat.copy(items = settled, running = false))
                        }
                    }
                    // Il run può essere continuato in background: storia e title cambiano lato server.
                    refreshJob?.cancel()
                    refreshJob = viewModelScope.launch {
                        delay(400)
                        resyncMessages()
                        refreshSessions()
                    }
                    ChatService.finished(
                        getApplication(),
                        _ui.value.sessionTitle ?: _ui.value.chat.items.lastOrNull { it.role == "assistant" }?.text?.take(80),
                    )
                })
        }
    }

    /** "Rigenera": nuovo turno con istruzione esplicita (il gateway non fa branching). */
    fun regenerate() {
        if (_ui.value.chat.running) return
        send("Rigenera completamente la tua ultima risposta, senza ripetere la mia richiesta.")
    }

    /** "Modifica": riporta il testo di un messaggio utente nel composer. */
    fun editMessage(text: String) {
        _prefill.value = text
    }

    fun consumePrefill() { _prefill.value = null }

    /** Riconcilia la UI con la storia del server dopo uno stream chiuso/interrotto. */
    fun resyncMessages() {
        val id = _ui.value.sessionId ?: return
        if (_ui.value.chat.running) return
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { c.listMessages(id) }.onSuccess { rows ->
                hermesApp.cacheStore.saveMessages(id, rows)
                _ui.update { if (it.sessionId == id && !it.chat.running) it.copy(chat = Reducer.seeded(rows)) else it }
            }
        }
    }

    /** Lettura ad alta voce via /v1/audio/speech del gateway (Kokoro, it). */
    fun speak(msgId: String, text: String) {
        if (_ttsPlaying.value == msgId) { stopTts(); return }
        stopTts()
        val c = client() ?: return
        val ctx = getApplication<Application>()
        _ttsPlaying.value = msgId
        viewModelScope.launch {
            runCatching {
                val wav = c.speechBytes(text)
                val f = File(ctx.cacheDir, "tts.wav")
                f.writeBytes(wav)
                MediaPlayer().apply {
                    setDataSource(f.absolutePath)
                    setOnCompletionListener { _ttsPlaying.value = null }
                    setOnErrorListener { _, _, _ -> _ttsPlaying.value = null; true }
                    prepare()
                    start()
                    player = this
                }
            }.onFailure { e ->
                if (_ttsPlaying.value == msgId) _ttsPlaying.value = null
                _ui.update { it.copy(banner = "Lettura non disponibile: ${errorText(e)}") }
            }
        }
    }

    fun stopTts() {
        runCatching { player?.takeIf { it.isPlaying }?.stop() }
        runCatching { player?.release() }
        player = null
        _ttsPlaying.value = null
    }

    /** Trascrizione audio dettato (STT on-gateway) → flusso dictation per il composer. */
    fun transcribe(wav: ByteArray) {
        val c = client() ?: return
        if (wav.size < 4_000) return
        viewModelScope.launch {
            runCatching { c.transcribe(wav) }
                .onSuccess { text -> if (text.isNotBlank()) _dictation.tryEmit(text.trim()) }
                .onFailure { e -> _ui.update { it.copy(banner = "Dettatura fallita: ${errorText(e)}") } }
        }
    }

    fun stop() {
        val runId = _ui.value.chat.runId ?: return
        val c = client() ?: return
        viewModelScope.launch {
            runCatching { c.stopRun(runId) }.onFailure { e -> _ui.update { it.copy(banner = "Stop fallito: ${errorText(e)}") } }
        }
    }

    private fun closeStream() {
        eventSource?.cancel()
        eventSource = null
    }

    override fun onCleared() {
        closeStream()
        stopTts()
    }
}

fun errorText(t: Throwable): String = when (t) {
    is GatewayException -> when (t.code) {
        401, 403 -> "Token non valido (HTTP ${t.code}): ricontrolla la chiave nelle impostazioni."
        -1 -> "Connessione al gateway fallita: verifica Tailscale e URL (${t.message})."
        else -> "Errore gateway HTTP ${t.code}: ${t.message}"
    }
    else -> t.message ?: "errore sconosciuto"
}
