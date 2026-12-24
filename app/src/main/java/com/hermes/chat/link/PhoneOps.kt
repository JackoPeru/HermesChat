package com.hermes.chat.link

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import com.hermes.chat.link.transport.adb.AdbUsbClient
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Esecutore locale dei op HLK che il telefono stesso può eseguire come
 * dispositivo Link: device_info/resources/unlock e terminal con transport=usb_adb.
 * Niente valori simulati: un op non implementato riceve err `not_supported`.
 *
 * scope/durata: screenshot/input/ui_tree richiedono permessi e flusso di
 * approvazione: NON implementati qui. terminal usb_adb ha deadline esplicito.
 */
class PhoneOps(private val context: Context) {

    private val adbClient by lazy { AdbUsbClient(context) }

    /** Ritorna il JsonObject del result, o lancia HlkException(not_supported). */
    fun execute(op: HlkOp, args: JsonObject? = null): JsonObject {
        // L'azione remota è in corso: la patina deve essere a schermo mentre
        // l'agente usa il telefono (regola di Matteo, 2026-12-10).
        LinkVeil.pulse(context)
        return when (op) {
            HlkOp.DEVICE_INFO -> deviceInfo()
            HlkOp.RESOURCES -> resources()
            HlkOp.UNLOCK -> LinkUnlock.unlock(context)
            HlkOp.TERMINAL -> {
                if (string(args, "transport") != "usb_adb") {
                    throw HlkException(HlkErrorCode.NOT_SUPPORTED, "terminal senza transport=usb_adb")
                }
                adbShell(args)
            }
            else -> throw HlkException(HlkErrorCode.NOT_SUPPORTED, "op '${op.wire}' non implementato sul telefono")
        }
    }

    /** Compatibilità con l'handler: true solo per ciò che eseguiamo davvero. */
    fun handles(op: HlkOp, args: JsonObject? = null): Boolean =
        op == HlkOp.DEVICE_INFO || op == HlkOp.RESOURCES || op == HlkOp.UNLOCK ||
            (op == HlkOp.TERMINAL && string(args, "transport") == "usb_adb")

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
        result["usb_tethering"] = UsbTetherManager(context).inspect()
        return JsonObject(result)
    }

    private fun adbShell(args: JsonObject?): JsonObject {
        val command = string(args, "cmd")
            ?: throw HlkException(HlkErrorCode.BAD_REQUEST, "terminal usb_adb richiede args.cmd")
        val timeoutPrimitive = args?.get("timeout_ms") as? JsonPrimitive
        val timeoutMs = if (timeoutPrimitive == null) 10_000 else {
            timeoutPrimitive.content.toIntOrNull()?.takeIf { it > 0 }
                ?: throw HlkException(HlkErrorCode.BAD_REQUEST, "timeout_ms non intero positivo")
        }
        val result = adbClient.shell(command, timeoutMs)
        val output = result.output
        val capped = output.take(65_536)
        return JsonObject(linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "transport" to JsonPrimitive("usb_adb"),
            "command" to JsonPrimitive(result.command),
            "output" to JsonPrimitive(capped),
            "truncated" to JsonPrimitive(output.length > capped.length),
            "complete" to JsonPrimitive(result.complete),
        ))
    }

    private fun string(args: JsonObject?, key: String): String? =
        (args?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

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
