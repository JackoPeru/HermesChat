package com.hermes.chat.link

import android.content.Context
import android.net.TetheringManager
import android.os.Build
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** 18 = duplicate request: il tethering è già attivo, non è un errore. */
internal fun tetheringFailure(error: Int): String? = if (error == 18) null else "codice $error"

/**
 * Avvia il tethering USB quando l'utente preme Connetti.
 * Restituisce null se il tethering è attivo, oppure un errore leggibile:
 * il trasporto WebSocket existente resta utilizzabile come fallback.
 */
class UsbTetherManager(private val context: Context) {

    fun start(timeoutMs: Long = 5_000): String? {
        if (Build.VERSION.SDK_INT < 31) return "tethering USB richiede Android 12+"
        return try {
            val manager = context.getSystemService(TetheringManager::class.java)
                ?: return "TetheringManager non disponibile"
            val request = usbRequest() ?: return "richiesta tethering USB non disponibile"
            val latch = CountDownLatch(1)
            var failure: String? = null
            val callback = object : TetheringManager.StartTetheringCallback {
                override fun onTetheringStarted() {
                    latch.countDown()
                }

                override fun onTetheringFailed(error: Int) {
                    failure = tetheringFailure(error)
                    latch.countDown()
                }
            }
            manager.startTethering(request, Executor { it.run() }, callback)
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                "timeout nell'avvio del tethering USB"
            } else {
                failure
            }
        } catch (e: Exception) {
            "tethering USB non disponibile: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Builder è hidden API: la richiesta USB viene creata senza dipendere dal SDK compilato. */
    private fun usbRequest(): TetheringManager.TetheringRequest? = try {
        val builderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
        val constructor = builderClass.getDeclaredConstructor(Int::class.java).apply {
            isAccessible = true
        }
        val builder = constructor.newInstance(TETHERING_USB)
        builderClass.getMethod("build").invoke(builder) as TetheringManager.TetheringRequest
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val TETHERING_USB = 1
    }
}
