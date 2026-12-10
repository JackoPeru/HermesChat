package com.hermes.chat.link

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Sblocco one-shot del telefono dal PIN custodito nell'app (porta fedele di
 * DeviceUnlock di mcp-android, validata sullo stesso GM1900): mai automatico,
 * solo su richiesta esplicita (op HLK `unlock`). Sveglia lo schermo, scosta
 * il keyguard non sicuro con uno swipe, altrimenti tappa le cifre salvate sul
 * tastierino systemui. Esito SEMPRE verificato dopo il tentativo: un fallimento
 * non può somigliare a un successo.
 *
 * Fallisce chiuso con codi HLK: NOT_SUPPORTED (servizio accessibilità non
 * attivo), CAPABILITY_DENIED (opt-in off, PIN assente o lockout), TIMEOUT
 * (ancora bloccato dopo il tentativo).
 */
object LinkUnlock {
    private const val WAKE_MS = 30_000L
    private const val SETTLE_MS = 800L
    private const val DIGIT_PAUSE_MS = 150L
    private const val POLL_MS = 250L
    private const val VERIFY_MS = 3_000L

    /** Ritorna `{"unlocked":true,"method":"pin"|"swipe"|"none"}` o lancia HlkException. */
    fun unlock(context: Context): JsonObject {
        val app = context.applicationContext
        val keyguard = app.getSystemService(KeyguardManager::class.java)
            ?: throw HlkException(HlkErrorCode.INTERNAL, "keyguard non ispezionabile")
        if (!LinkPinStore.isUnlockAllowed(app)) {
            throw HlkException(HlkErrorCode.CAPABILITY_DENIED, "sblocco remoto non abilitato: attivarlo nella sezione Link")
        }
        if (!keyguard.isKeyguardLocked && !keyguard.isDeviceLocked) {
            return result("none")
        }
        if (!LinkPinStore.hasPin(app)) {
            throw HlkException(HlkErrorCode.CAPABILITY_DENIED, "nessun PIN salvato nell'app")
        }
        if (LinkPinStore.isLockedOut(app)) {
            throw HlkException(HlkErrorCode.CAPABILITY_DENIED, "troppi tentativi errati: risalvare il PIN nell'app")
        }
        val service = LinkKeyguardService.INSTANCE.get()
            ?: throw HlkException(HlkErrorCode.NOT_SUPPORTED, "servizio accessibilità Link non attivo")
        val secure = keyguard.isKeyguardSecure
        var wake: PowerManager.WakeLock? = null
        try {
            wake = wakeScreen(app) ?: throw HlkException(HlkErrorCode.INTERNAL, "schermo non svegliabile")
            awaitInteractive(app, 5_000)
            var pinAttempted = false
            if (!secure) {
                swipeUp(service)
            } else {
                val pin = LinkPinStore.loadPinOrNull(app)
                    ?: throw HlkException(HlkErrorCode.CAPABILITY_DENIED, "PIN in archivio corrotto: risalvarlo")
                // Rounds solo finché ZERO cifre sono state tappate: completare
                // un'inserzione a metà con un secondo passaggio forgerebbe un
                // PIN sbagliato.
                for (round in 0 until 3) {
                    runCatching { swipeUp(service) }
                    sleep(SETTLE_MS)
                    val tapped = enterPin(service, pin)
                    if (tapped > 0) {
                        pinAttempted = true
                        break
                    }
                }
                if (!pinAttempted) {
                    throw HlkException(HlkErrorCode.NOT_SUPPORTED, "tastierino keyguard non raggiungibile su questo device")
                }
            }
            val unlocked = awaitUnlocked(keyguard, VERIFY_MS)
            if (unlocked) {
                LinkPinStore.clearFailures(app)
                return result(if (secure) "pin" else "swipe")
            }
            // Solo un PIN completato conta come fallimento: swipe e tastierino
            // rotto non possono mandare l'utente in lockout.
            if (pinAttempted) {
                LinkPinStore.noteFailure(app)
                if (LinkPinStore.isLockedOut(app)) {
                    throw HlkException(HlkErrorCode.CAPABILITY_DENIED, "troppi tentativi errati: risalvare il PIN nell'app")
                }
            }
            throw HlkException(HlkErrorCode.TIMEOUT, "dispositivo ancora bloccato dopo un tentativo")
        } finally {
            runCatching { if (wake?.isHeld == true) wake.release() }
        }
    }

    private fun result(method: String): JsonObject = JsonObject(
        linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "unlocked" to JsonPrimitive(true),
            "method" to JsonPrimitive(method),
        ),
    )

    private fun wakeScreen(app: Context): PowerManager.WakeLock? {
        val power = app.getSystemService(PowerManager::class.java) ?: return null
        return runCatching {
            power.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "hlk:unlock",
            ).also { it.acquire(WAKE_MS) }
        }.getOrNull()
    }

    private fun awaitInteractive(app: Context, timeoutMs: Long) {
        val power = app.getSystemService(PowerManager::class.java) ?: return
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (power.isInteractive) return
            sleep(POLL_MS)
        }
    }

    private fun swipeUp(service: LinkKeyguardService) {
        val size = service.screenSize()
        val x = size.x / 2L
        // Swipe lungo bordo-a-bordo, due tentativi: alcuni keyguard (AOD →
        // lockscreen) hanno bisogno del primo solo per svegliare il livello.
        for (attempt in 0 until 2) {
            if (service.swipeOnKeyguard(x, size.y - 50L, x, size.y / 4L, 600)) return
            sleep(500)
        }
    }

    /** Ritorna quante cifre sono state tappate (0 = tastierino non trovato). */
    private fun enterPin(service: LinkKeyguardService, pin: String): Int {
        var tapped = 0
        for (c in pin) {
            if (!service.tapKeyguardDigit(c.toString())) return tapped
            tapped++
            sleep(DIGIT_PAUSE_MS)
        }
        return tapped
    }

    private fun awaitUnlocked(keyguard: KeyguardManager, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                if (!keyguard.isKeyguardLocked && !keyguard.isDeviceLocked) return true
            } catch (_: RuntimeException) {
            }
            sleep(POLL_MS)
        }
        return false
    }

    private fun sleep(millis: Long) {
        try {
            Thread.sleep(millis)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
