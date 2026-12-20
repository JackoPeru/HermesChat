package com.hermes.chat.link

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Esecutore locale dei pochi op HLK che il telefono stesso può eseguire come
 * dispositivo Link: device_info e resources, con valori REALI da Build/
 * ActivityManager/BatteryManager. Niente valori simulati: un op non
 * implementato riceve err `not_supported`, che è un esito onesto.
 *
 * scope/durata: ops di sola lettura, sotto 1 KB di payload. screenshot/input/
 * ui_tree richiedono permessi e flusso di approvazione: NON implementati qui,
 * fase successiva con il contratto di consenso applicato.
 */
class PhoneOps(private val context: Context) {

    /** Ritorna il JsonObject del result, o lancia HlkException(not_supported). */
    fun execute(op: HlkOp): JsonObject {
        // L'azione remota è in corso: la patina deve essere a schermo mentre
        // l'agente usa il telefono (regola di Matteo, 2026-12-10).
        LinkVeil.pulse(context)
        return when (op) {
            HlkOp.DEVICE_INFO -> deviceInfo()
            HlkOp.RESOURCES -> resources()
            HlkOp.UNLOCK -> LinkUnlock.unlock(context)
            else -> throw HlkException(HlkErrorCode.NOT_SUPPORTED, "op '${op.wire}' non implementato sul telefono")
        }
    }

    /** Compatibilità con l'handler: true solo per ciò che eseguiamo davvero. */
    fun handles(op: HlkOp): Boolean =
        op == HlkOp.DEVICE_INFO || op == HlkOp.RESOURCES || op == HlkOp.UNLOCK

    private fun deviceInfo(): JsonObject {
        val result = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "os" to JsonPrimitive("Android"),
            "version" to JsonPrimitive(Build.VERSION.RELEASE),
            "build" to JsonPrimitive(Build.DISPLAY),
            "sdk_int" to JsonPrimitive(Build.VERSION.SDK_INT),
            "model" to JsonPrimitive(Build.MODEL),
            "manufacturer" to JsonPrimitive(Build.MANUFACTURER),
            "device" to JsonPrimitive(Build.DEVICE),
            "host" to JsonPrimitive(Build.HOST),
            "arch" to JsonPrimitive(Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"),
            "cores" to JsonPrimitive(Runtime.getRuntime().availableProcessors()),
        )
        result["usb_mtp"] = MtpHostManager(context).inspect()
        return JsonObject(result)
    }

    private fun resources(): JsonObject {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return JsonObject(
            linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
                "mem_total_mb" to JsonPrimitive(mem.totalMem / 1048576),
                "mem_avail_mb" to JsonPrimitive(mem.availMem / 1048576),
                "mem_low" to JsonPrimitive(mem.lowMemory),
                "battery_pct" to JsonPrimitive(
                    if (level >= 0 && scale > 0) level * 100 / scale else -1,
                ),
                "uptime_s" to JsonPrimitive(SystemClock.elapsedRealtime() / 1000),
            ),
        )
    }
}
