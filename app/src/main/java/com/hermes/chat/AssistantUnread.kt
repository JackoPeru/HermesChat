package com.hermes.chat

import kotlinx.serialization.Serializable

/**
 * Badge "non letti" della voce Assistente in cima al drawer.
 *
 * Il thread Assistente è la chat continua del bot: i recap dei job di fondo
 * arrivano lì come righe role=user con header `[Cronjob "..."]` (già rese come
 * notice) e come righe role=assistant, SENZA un turno dell'utente. Un watermark
 * persistito per id della sessione (l'ultimo messaggio letto) trasforma quella
 * storia in un conteggio di non-letti, calcolato client-side sull'ultima finestra
 * di messaggi letta dal poll.
 *
 * Regola pura (nessuna IO): testata su fixture in AssistantThreadTest.
 */

/**
 * Ultimo messaggio "visto" nella chat continua del bot. `lastId` è l'id
 * progressivo dichiarato dal gateway (primario: è monotono e non dipende dagli
 * orologi); `lastTs` è la sola alternativa quando il server non porta gli id.
 * 0/0 = mai letto.
 */
@Serializable
data class ReadMark(val lastId: Long = 0L, val lastTs: Double = 0.0) {
    val isEmpty: Boolean get() = lastId <= 0L && lastTs <= 0.0
}

object AssistantUnread {

    /** Cappello del badge: la pillola non deve allargare la riga del drawer. */
    const val CAP = 99

    /**
     * Conta come non-letto solo ciò che ha scritto l'assistente: le righe
     * role=user con header `[Cronjob ...]` sono i recap dei job di fondo, quelle
     * role=user SENZA header sono i turni DELL'UTENTE e non sono mai non-letti.
     * tool/commentary restano fuori (historyItems non li porta nemmeno in chat).
     */
    fun countsAsUnread(row: MsgRow): Boolean = when (row.role) {
        "assistant" -> true
        "user" -> Reducer.cronjobNoticeOf(textOf(row.content)) != null
        else -> false
    }

    /** Watermark da persistere per l'ultima finestra letta: id+timestamp massimi. */
    fun watermarkOf(rows: List<MsgRow>): ReadMark {
        val id = rows.maxOfOrNull { it.id }?.coerceAtLeast(0L) ?: 0L
        val ts = rows.maxOfOrNull { it.timestamp }?.coerceAtLeast(0.0) ?: 0.0
        return ReadMark(lastId = id, lastTs = ts)
    }

    /**
     * true se la riga è più recente del watermark. Con gli id del gateway si
     * confrontano quelli (monotoni); il timestamp è l'unica via quando gli id
     * mancano (id 0): in quel caso sotto il watermark non conta nulla.
     */
    fun isNewer(row: MsgRow, mark: ReadMark): Boolean = when {
        mark.lastId > 0L -> row.id > mark.lastId
        mark.lastTs > 0.0 -> row.timestamp > mark.lastTs
        else -> true // nessun watermark: tutto ciò che si è letto è nuovo
    }

    /** Non-letti = righe dell'assistente più recenti del watermark. */
    fun count(rows: List<MsgRow>, mark: ReadMark): Int =
        rows.count { countsAsUnread(it) && isNewer(it, mark) }

    /** Testo della pillola: vuoto a 0, mai oltre "99+". */
    fun badgeText(count: Int): String = when {
        count <= 0 -> ""
        count > CAP -> "$CAP+"
        else -> count.toString()
    }
}
