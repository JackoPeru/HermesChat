package com.hermes.chat.link

import android.content.Context
import android.net.TetheringManager
import android.os.Build
import android.provider.Settings
import java.io.File
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun isUsbTetherInterfaceName(name: String): Boolean =
    Regex("^(rndis|usb|eth)", RegexOption.IGNORE_CASE).containsMatchIn(name)

internal fun parseArpEntry(line: String): JsonObject? {
    val columns = line.trim().split(Regex("\\s+"))
    if (columns.size < 6 || columns[2] != "0x2" || !isUsbTetherInterfaceName(columns[5])) return null
    return JsonObject(mapOf(
        "ip" to JsonPrimitive(columns[0]),
        "mac" to JsonPrimitive(columns[3]),
        "interface" to JsonPrimitive(columns[5]),
    ))
}

/**
 * Blocco `usb_tethering` del device_info. Se la lettura di /proc/net/arp
 * fallisce (Android 12 nega il file alle app: EACCES) lo si DICE con
 * `neighbors_error`: un array vuoto da solo sarebbe indistinguibile da
 * "nessun client collegato".
 */
internal fun buildTetherInspection(
    interfaces: JsonArray,
    neighbors: List<JsonObject>,
    neighborsError: String? = null,
): JsonObject {
    val map = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
        "interfaces" to interfaces,
        "neighbors" to JsonArray(neighbors),
    )
    if (neighborsError != null) map["neighbors_error"] = JsonPrimitive(neighborsError)
    return JsonObject(map)
}

/** 18 = duplicate request: il tethering è già attivo, non è un errore. */
internal fun tetheringFailure(error: Int): String? = if (error == 18) null else "codice $error"

/**
 * Precondizioni per startTethering: API 31+ e WRITE_SETTINGS concesso
 * dall'utente (TETHER_PRIVILEGED e' signature|privileged, non basta dichiararlo).
 */
internal fun tetheringPreconditionError(sdkInt: Int, canWriteSettings: Boolean): String? = when {
    sdkInt < 31 -> "tethering USB richiede Android 12+"
    !canWriteSettings ->
        "manca il permesso Modifica impostazioni di sistema per il tethering USB"
    else -> null
}

/**
 * Avvia il tethering USB quando l'utente preme Connetti.
 * Restituisce null se il tethering è attivo, oppure un errore leggibile:
 * il trasporto WebSocket existente resta utilizzabile come fallback.
 */
class UsbTetherManager(private val context: Context) {

    fun start(timeoutMs: Long = 5_000): String? {
        tetheringPreconditionError(Build.VERSION.SDK_INT, Settings.System.canWrite(context))
            ?.let { return it }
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

    /** Interfacce USB/RNDIS visibili al sistema, incluse quelle senza client. */
    fun inspect(): JsonObject {
        val interfaces = runCatching {
            val enumeration = NetworkInterface.getNetworkInterfaces()
            val result = mutableListOf<NetworkInterface>()
            while (enumeration.hasMoreElements()) result += enumeration.nextElement()
            result
        }.getOrDefault(emptyList())
        val entries = interfaces.filter { isUsbTetherInterfaceName(it.name) }.map { iface ->
            val addresses = runCatching {
                iface.inetAddresses.toList().map { address -> address.hostAddress }
            }.getOrDefault(emptyList())
            JsonObject(mapOf(
                "name" to JsonPrimitive(iface.name),
                "up" to JsonPrimitive(runCatching { iface.isUp }.getOrDefault(false)),
                "addresses" to JsonArray(addresses.map { JsonPrimitive(it) }),
            ))
        }
        val arp = runCatching {
            File("/proc/net/arp").useLines { lines ->
                lines.drop(1).mapNotNull(::parseArpEntry).toList()
            }
        }
        return buildTetherInspection(
            interfaces = JsonArray(entries),
            neighbors = arp.getOrDefault(emptyList()),
            neighborsError = arp.exceptionOrNull()?.let {
                it.javaClass.simpleName + ": " + (it.message ?: "unreadable")
            },
        )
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
