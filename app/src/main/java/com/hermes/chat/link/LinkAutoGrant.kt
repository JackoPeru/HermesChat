package com.hermes.chat.link

import android.content.Context

/**
 * Grant automatici della modalità attacco.
 *
 * L'unica parte davvero UX-unfriendly della modalità attacco è che il consenso
 * deve darlo Matteo a mano dal telefono, e il night-hunt di Hacker gira quando
 * lui dorme. Questo modulo sposta quella decisione a monte UNA volta: se la
 * finestra è attiva e la sessione è viva, il telefono concede e rinnova da sé
 * il profilo attacco (gli stessi scope/TTL del consenso manuale, revocabili con
 * EMERGENCY STOP o spegnendo l'interruttore).
 *
 * La decisione è una funzione pura (testabile senza Android); la persistenza
 * sta qui accanto in SharedPreferences — il PIN reale non c'entra nulla qui,
 * questi sono solo orari.
 */
data class AutoGrantConfig(
    val enabled: Boolean = false,
    /** Finestra [startHour, endHour) sull'orologio locale; endHour == 24 = sempre. */
    val startHour: Int = 0,
    val endHour: Int = 7,
)

object LinkAutoGrant {

    private const val PREFS = "link_auto_grant"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_START = "start_hour"
    private const val KEY_END = "end_hour"
    private const val KEY_SUPPRESS_UNTIL = "suppress_until_ms"
    private const val KEY_LAST_RUN = "last_run_ms"
    private const val KEY_CONSENT_REQUIRED = "consent_required"

    /**
     * 428 `approval_required` del gateway (renew_profile): i rinnovi finiti NON
     * sono un fallimento transitorio. Ritentare senza un consenso nuovo significa
     * solo martellare il gateway ogni minuto.
     */
    const val HTTP_CONSENT_REQUIRED = 428

    /** Una revoca manuale vale più dell'autonomia: non rigenerare il grant
     * per questo tempo (l'utente ha appena detto "no"). */
    const val REVOKE_SUPPRESS_MS = 30L * 60L * 1000L

    /** Rinnova quando il grant residuo scende sotto questo margine. */
    const val RENEW_MARGIN_MS = 2L * 60L * 1000L

    fun load(ctx: Context): AutoGrantConfig {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return AutoGrantConfig(
            enabled = p.getBoolean(KEY_ENABLED, false),
            startHour = p.getInt(KEY_START, 0).coerceIn(0, 23),
            endHour = p.getInt(KEY_END, 7).coerceIn(1, 24),
        )
    }

    fun save(ctx: Context, cfg: AutoGrantConfig) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, cfg.enabled)
            .putInt(KEY_START, cfg.startHour)
            .putInt(KEY_END, cfg.endHour)
            .apply()
    }

    /** Chiama qui quando l'utente REVOCA a mano il profilo attacco. */
    fun suppressUntil(ctx: Context, tsMs: Long = System.currentTimeMillis()) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_SUPPRESS_UNTIL, tsMs + REVOKE_SUPPRESS_MS).apply()
    }

    fun lastRunMs(ctx: Context): Long =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_RUN, 0L)

    fun suppressedUntilMs(ctx: Context): Long =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_SUPPRESS_UNTIL, 0L)

    fun markRun(ctx: Context, tsMs: Long = System.currentTimeMillis()) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_LAST_RUN, tsMs).apply()
    }

    // ------------------------------------------------------ logica pura ---

    /** Finestre che attraversano la mezzanotte (22→6) sono legali. */
    fun inWindow(hour: Int, cfg: AutoGrantConfig): Boolean {
        if (!cfg.enabled) return false
        if (cfg.endHour >= 24) return true
        return if (cfg.startHour <= cfg.endHour) {
            hour in cfg.startHour until cfg.endHour
        } else {
            hour >= cfg.startHour || hour < cfg.endHour
        }
    }

    enum class Action { NONE, GRANT, RENEW }

    /**
     * True se l'esito del gateway chiede un CONSENSO NUOVO, non un retry: 428
     * `approval_required` (rinnovi esauriti) o l'equivalente sul transport
     * (`approval_required` come codice errore HLK).
     *
     * È una funzione pura per essere testata: quello che la circonda è solo
     * "dove leggere il codice" (LinkApiException.httpCode / HlkException.code).
     */
    fun isConsentRequired(httpCode: Int, gatewayHint: String?): Boolean =
        httpCode == HTTP_CONSENT_REQUIRED || gatewayHint?.contains("approval_required") == true

    /** Flag persistito: vale finché l'utente non dà un consenso ESPLICITO (grant
     *  manuale dal pulsante, o ri-configurazione dei grant automatici). */
    fun markConsentRequired(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_CONSENT_REQUIRED, true).apply()
    }

    fun clearConsentRequired(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_CONSENT_REQUIRED, false).apply()
    }

    fun consentRequired(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CONSENT_REQUIRED, false)

    data class Decision(val action: Action, val profileId: String? = null)

    /**
     * decide() è la sola fonte di verità: null/profiles sono letti dal gateway
     * subito prima, quindi non c'è cache locale da coordinare.
     *
     * `consentRequired` blocca GRANT e RENEW: dopo un 428 il gateway non darà
     * altra autonomia finché non c'è un consenso nuovo, e un loop che riprova
     * ogni minuto sarebbe rumore (e un secondo "sì" strappato per sbaglio).
     */
    fun decide(
        cfg: AutoGrantConfig,
        hour: Int,
        nowMs: Long,
        profiles: List<LinkActiveProfile>,
        suppressedUntilMs: Long = 0L,
        consentRequired: Boolean = false,
    ): Decision {
        if (!inWindow(hour, cfg)) return Decision(Action.NONE)
        if (nowMs < suppressedUntilMs) return Decision(Action.NONE)
        if (consentRequired) return Decision(Action.NONE)
        val matching = profiles.filter { it.scopes.toSet() == LinkViewModel.ATTACK_SCOPES.toSet() }
        val freshest = matching.maxByOrNull { it.expiresAtMs }
            ?: return Decision(Action.GRANT)
        if (freshest.expiresAtMs - nowMs < RENEW_MARGIN_MS) {
            // Rinnovare un profilo che ha finito i rinnovi è un 428 certo: meglio
            // NONE + banner "serve un nuovo consenso" che un errore ogni minuto.
            if (freshest.renewals != null && freshest.renewals >= PROFILE_MAX_RENEWALS) {
                return Decision(Action.NONE, freshest.id)
            }
            return Decision(Action.RENEW, freshest.id)
        }
        return Decision(Action.NONE)
    }
}
