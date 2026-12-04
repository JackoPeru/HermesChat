package com.hermes.chat

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.sse.EventSource

data class ChatScreenState(
    val sessionId: String? = null,
    val sessionTitle: String? = null,
    val chat: ChatUiState = ChatUiState(),
    val loading: Boolean = false,
    val banner: String? = null,
)

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    private val hermesApp = app as HermesChatApp

    private val _sessions = MutableStateFlow<List<SessionRow>>(emptyList())
    val sessions: StateFlow<List<SessionRow>> = _sessions.asStateFlow()

    private val _ui = MutableStateFlow(ChatScreenState())
    val ui: StateFlow<ChatScreenState> = _ui.asStateFlow()

    private var eventSource: EventSource? = null
    private val incoming = MutableSharedFlow<StreamEvent>(extraBufferCapacity = 2048)
    private var refreshJob: Job? = null

    init {
        // Riduzione centralizzata: ogni evento SSE passa dal Reducer puro (testato su fixture).
        viewModelScope.launch {
            incoming.collect { ev -> _ui.update { it.copy(chat = Reducer.apply(it.chat, ev)) } }
        }
        restoreCacheThenSync()
    }

    private fun client(): GatewayClient? = hermesApp.runtime.value?.client

    fun restoreCacheThenSync() {
        hermesApp.cacheStore.loadSessions()?.let { _sessions.value = it }
        refreshSessions()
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

    fun openSession(id: String) {
        closeStream()
        val cached = hermesApp.cacheStore.loadMessages(id)
        val title = _sessions.value.firstOrNull { it.id == id }?.title
        _ui.value = ChatScreenState(sessionId = id, sessionTitle = title, chat = cached?.let { Reducer.seeded(it) } ?: ChatUiState(), loading = true)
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

    fun newChat() {
        closeStream()
        _ui.value = ChatScreenState()
    }

    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        var sid = _ui.value.sessionId
        viewModelScope.launch {
            val c = client() ?: run { _ui.update { it.copy(banner = "Gateway non configurato.") }; return@launch }
            if (sid == null) {
                runCatching { c.createSession(trimmed.take(48)).also { row ->
                    _sessions.update { listOf(row) + it.filterNot { s -> s.id == row.id } }
                } }.onFailure { e ->
                    _ui.update { it.copy(banner = "Creazione sessione fallita: ${errorText(e)}") }
                    return@launch
                }.onSuccess { sid = it.id }
                _ui.update { it.copy(sessionId = sid, sessionTitle = trimmed.take(48)) }
            }
            _ui.update { it.copy(chat = Reducer.appendUser(it.chat, trimmed), banner = null) }
            eventSource = c.chatStream(sid!!, trimmed,
                onEvent = { ev -> incoming.tryEmit(ev) },
                onClosed = { err ->
                    if (err != null) _ui.update { it.copy(banner = errorText(err)) }
                    // Il run può essere continuato in background: il title/contatore cambiano lato server.
                    refreshJob?.cancel()
                    refreshJob = viewModelScope.launch { delay(400); refreshSessions() }
                })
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
