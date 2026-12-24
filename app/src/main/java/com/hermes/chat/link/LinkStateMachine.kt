package com.hermes.chat.link

/**
 * Macchina a stati del client Link (lato telefono). Pura, nessuna dipendenza
 * Android: è la fonte di verità consultata dal LinkViewModel e testata nel source
 * set unit test. `revoked` è terminale per gli eventi di trasporto: una nuova
 * sessione richiede ConnectRequested esplicito dell'utente, mai auto-reconnect.
 *
 * Stati (task §5): idle, pairing, active, revoked, error.
 * Regole dure:
 *  - `revoked` è terminale e non riattivabile: la sessione persa è persa
 *    (PROTOCOL.md §2: DISCONNECTED/FAILED terminali, riconnettersi = nuova
 *    sessione + nuovo consenso);
 *  - da `error` si riprova SOLO su richiesta utente esplicita (ConnectRequested),
 *    mai per iniziativa del transport: LinkClient non ha reconnect automatico;
 *  - `Revoked` è accettato da qualunque stato non terminale in ogni momento
 *    (PROTOCOL.md: REVOKING accettato sempre).
 */

enum class LinkSessionState { IDLE, PAIRING, ACTIVE, REVOKED, ERROR }

sealed class LinkEvent {
    data object ConnectRequested : LinkEvent()
    data object SessionEstablished : LinkEvent()
    data class TransportFailed(val code: HlkErrorCode, val reason: String?) : LinkEvent()
    data class Revoked(val reason: String?) : LinkEvent()
    data object DisconnectRequested : LinkEvent()
}

class LinkTransitionException(val from: LinkSessionState, val event: LinkEvent) :
    IllegalStateException("transizione non valida: $from + $event")

class LinkStateMachine(initial: LinkSessionState = LinkSessionState.IDLE) {

    private var current: LinkSessionState = initial
    val state: LinkSessionState get() = current

    /** Applica l'evento; lancia [LinkTransitionException] se la transizione non è legale. */
    fun apply(event: LinkEvent): LinkSessionState {
        val next = when (event) {
            is LinkEvent.ConnectRequested -> when (current) {
                LinkSessionState.IDLE, LinkSessionState.ERROR, LinkSessionState.REVOKED -> LinkSessionState.PAIRING
                else -> throw LinkTransitionException(current, event)
            }
            is LinkEvent.SessionEstablished -> when (current) {
                LinkSessionState.PAIRING -> LinkSessionState.ACTIVE
                else -> throw LinkTransitionException(current, event)
            }
            is LinkEvent.TransportFailed -> when (current) {
                LinkSessionState.PAIRING, LinkSessionState.ACTIVE -> LinkSessionState.ERROR
                else -> throw LinkTransitionException(current, event)
            }
            is LinkEvent.Revoked -> when (current) {
                LinkSessionState.REVOKED -> throw LinkTransitionException(current, event)
                else -> LinkSessionState.REVOKED // accettata da IDLE/PAIRING/ACTIVE/ERROR
            }
            is LinkEvent.DisconnectRequested -> when (current) {
                // Disconnessione volontaria dell'utente: si torna a IDLE (non è una
                // revoca), consentita solo da ACTIVE.
                LinkSessionState.ACTIVE -> LinkSessionState.IDLE
                else -> throw LinkTransitionException(current, event)
            }
        }
        current = next
        return next
    }

    /** True se l'evento è applicabile ora (per abilitare/disabilitare i controlli UI). */
    fun canApply(event: LinkEvent): Boolean = try {
        val probe = LinkStateMachine(current)
        probe.apply(event)
        true
    } catch (_: LinkTransitionException) {
        false
    }
}
