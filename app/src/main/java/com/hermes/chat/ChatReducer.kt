package com.hermes.chat

import androidx.compose.runtime.Immutable

/**
 * Riduttore puro dello stato di chat (JVM, testabile): alimenta la UI a partire
 * dagli eventi SSE verificati su fixture reale:
 * run.started → message.started → assistant.delta* → assistant.completed →
 * run.completed → done. Gli eventi tool.* diventano righe compatte separate.
 */
// Tipo stabile per Compose: tutti i campi sono val su tipi immutabili; senza
// annotazione ogni recomposition di una LazyColumn riscrive i parametri dei figli.
@Immutable
data class UiMsg(
    val id: String,
    val role: String, // user | assistant | commentary | tool
    val text: String,
    val state: String = "done", // streaming | done | failed
    val ts: Double = 0.0,
    val attachments: List<String> = emptyList(), // data URL / http URL di immagini
    val gen: MsgGen? = null, // contatori reali del motore per questa risposta
    val reasoning: String = "", // catena dei delta assistant.reasoning (pensiero live)
    // Decorazioni post-run (arrivano dopo il settle: stessa via di gen): fonti web
    // del turno e chip di follow-up suggeriti dal gateway.
    val sources: List<SourceRef> = emptyList(),
    val followups: List<String> = emptyList(),
)

data class ChatUiState(
    val items: List<UiMsg> = emptyList(),
    val running: Boolean = false,
    val runId: String? = null,
    val error: String? = null,
    /** ms epoch dell'ultimo segnale utile (invio o evento SSE): alimenta lo status. */
    val lastActivityTs: Long = 0L,
    /** true appena arriva il primo delta/token: distingue "connette" da "ragiona". */
    val firstToken: Boolean = false,
)

object Reducer {

    /** Storia dal server → items UI. I tool-message restano fuori dalla MVP. */
    fun seeded(msgs: List<MsgRow>): ChatUiState = ChatUiState(items = historyItems(msgs))

    /** Mappa per-riga preservando il role reale del server (testo + immagini). */
    fun historyItems(msgs: List<MsgRow>): List<UiMsg> =
        msgs.filter { it.role == "user" || it.role == "assistant" }
            .mapIndexed { i, row ->
                UiMsg(
                    // Suffisso d'indice: se il gateway omette/duplica l'id, la chiave UI resta unica.
                    id = "hist-${row.id}-$i", role = row.role, text = textOf(row.content),
                    ts = row.timestamp, attachments = imagesOf(row.content),
                    reasoning = (row.reasoning_content ?: row.reasoning).orEmpty(),
                )
            }
            .filter { it.text.isNotBlank() || it.attachments.isNotEmpty() }

    fun appendUser(state: ChatUiState, text: String, attachments: List<String> = emptyList()): ChatUiState =
        state.copy(
            items = state.items + UiMsg(
                id = "local-user-${state.items.size}", role = "user", text = text, attachments = attachments,
            ),
            error = null, running = true,
            lastActivityTs = System.currentTimeMillis(), firstToken = false,
        )

    fun apply(state: ChatUiState, ev: StreamEvent): ChatUiState {
        val base = state.copy(lastActivityTs = System.currentTimeMillis())
        return applyInner(base, ev)
    }

    private fun applyInner(state: ChatUiState, ev: StreamEvent): ChatUiState = when (ev.type) {
        "run.started" -> state.copy(running = true, runId = ev.runId ?: state.runId, error = null)

        "message.started" -> {
            val id = ev.messageId ?: return state
            if (state.items.any { it.id == id }) state
            else state.copy(items = state.items + UiMsg(id = id, role = "assistant", text = "", state = "streaming"))
        }

        "assistant.delta" -> {
            val delta = ev.delta ?: return state
            val targetId = ev.messageId
            val idx = state.items.indexOfLast {
                it.role == "assistant" && it.state == "streaming" && (targetId == null || it.id == targetId)
            }
            val next = if (idx < 0) {
                state.copy(items = state.items + UiMsg(id = targetId ?: "assistant-live-${state.items.size}", role = "assistant", text = delta, state = "streaming"))
            } else {
                val updated = state.items.toMutableList()
                updated[idx] = updated[idx].let { it.copy(text = it.text + delta) }
                state.copy(items = updated)
            }
            if (delta.isNotEmpty()) next.copy(firstToken = true) else next
        }

        "assistant.reasoning" -> {
            // Delta del pensiero in streaming: si accodano al reasoning del messaggio
            // assistant streaming (stesso target di assistant.delta). Non si crea una
            // riga nuova: reasoning senza risposta non ha appoggio in UI.
            val delta = ev.delta ?: return state
            if (delta.isEmpty()) return state
            val targetId = ev.messageId
            val idx = state.items.indexOfLast {
                it.role == "assistant" && it.state == "streaming" && (targetId == null || it.id == targetId)
            }
            if (idx < 0) return state
            val updated = state.items.toMutableList()
            updated[idx] = updated[idx].let { it.copy(reasoning = it.reasoning + delta) }
            // Un delta di pensiero è un token reale: il motore sta generando, la UI
            // deve uscire dallo stato "connette" come fa per assistant.delta.
            state.copy(items = updated, firstToken = true)
        }

        "assistant.commentary" -> {
            val text = ev.text ?: return state
            if (text.isBlank()) state
            else state.copy(items = state.items + UiMsg(id = "commentary-${state.items.size}", role = "commentary", text = text))
        }

        "reasoning.available" -> {
            // Forma legacy (run-events): preview del pensiero a fine fase, cap 500
            // char. Con i delta assistant.reasoning sarebbe una duplicazione: la
            // usiamo solo se nessun delta è arrivato (server vecchio).
            val preview = ev.text ?: ev.delta
            val idx = state.items.indexOfLast { it.role == "assistant" && it.state == "streaming" }
            if (idx < 0 || preview.isNullOrEmpty() || state.items[idx].reasoning.isNotBlank()) state
            else {
                val updated = state.items.toMutableList()
                updated[idx] = updated[idx].copy(reasoning = preview)
                state.copy(items = updated)
            }
        }

        "tool.started" -> state.copy(items = state.items + UiMsg(
            id = "tool-${state.items.size}", role = "tool",
            text = ((ev.toolName ?: "tool") + (ev.preview?.let { " · ${it.take(120)}" } ?: "")).trim(),
        ))

        "tool.progress" -> {
            // Un ``reasoning.available`` di fine fase arriva come tool.progress "_thinking".
            // Con i delta assistant.reasoning è una duplicazione: lo usiamo come fallback
            // solo se nessun delta è arrivato (server vecchio), riempiendo il reasoning
            // del messaggio streaming invece di creare una riga tool finta.
            if (ev.toolName == "_thinking") {
                val idx = state.items.indexOfLast { it.role == "assistant" && it.state == "streaming" }
                val preview = ev.preview ?: ev.delta
                if (idx < 0 || preview.isNullOrEmpty() || state.items[idx].reasoning.isNotBlank()) state
                else {
                    val updated = state.items.toMutableList()
                    updated[idx] = updated[idx].copy(reasoning = preview)
                    state.copy(items = updated)
                }
            } else state.copy(items = state.items.mapIndexed { i, m ->
                if (i == state.items.lastIndex && m.role == "tool" && ev.preview != null) m.copy(text = m.text + " · " + ev.preview.take(120)) else m
            })
        }

        "tool.failed" -> state.copy(items = state.items.mapIndexed { i, m ->
            if (i == state.items.lastIndex && m.role == "tool") m.copy(state = "failed") else m
        })

        "assistant.completed" -> {
            val id = ev.messageId
            val full = ev.content
            val idx = state.items.indexOfFirst { id != null && it.id == id }
                .takeIf { it >= 0 }
                ?: state.items.indexOfLast { it.role == "assistant" && it.state == "streaming" }
            if (idx < 0) {
                if (!full.isNullOrBlank()) state.copy(items = state.items + UiMsg(id = id ?: "assistant-done-${state.items.size}", role = "assistant", text = full)) else state
            } else {
                val updated = state.items.toMutableList()
                val cur = updated[idx]
                updated[idx] = cur.copy(text = full ?: cur.text, state = if (ev.interrupted) "failed" else "done")
                state.copy(items = updated)
            }
        }

        "run.completed" -> {
            val settled = state.items.map { if (it.state == "streaming") it.copy(state = if (it.text.isBlank()) "failed" else "done") else it }
            state.copy(items = settled, running = false)
        }

        // Run interrotto/fallito dal server: assesta lo stato, tiene il partial. Senza questo
        // la UI resta "in esecuzione" per sempre (l'utente deve chiudere e riaprire la chat).
        "run.failed", "run.cancelled" -> {
            val settled = state.items.map {
                if (it.state == "streaming") it.copy(state = "failed") else it
            }
            state.copy(items = settled, running = false, error = if (ev.type == "run.failed") ev.text ?: ev.preview ?: "run fallito" else state.error)
        }

        "error" -> state.copy(error = ev.text ?: ev.preview ?: "errore dal server")

        // "done" senza run.completed: assesta comunque gli item streaming, altrimenti
        // il bubble resta in shimmer per sempre e blocca metrics/auto-TTS.
        "done" -> state.copy(
            items = state.items.map {
                if (it.state == "streaming") it.copy(state = if (it.text.isBlank()) "failed" else "done") else it
            },
            running = false,
        )

        else -> state
    }
}
