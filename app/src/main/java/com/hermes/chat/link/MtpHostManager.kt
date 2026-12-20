package com.hermes.chat.link

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.mtp.MtpDevice
import com.hermes.chat.link.transport.adb.AdbHostManager
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Classi USB che rappresentano MTP/PTP; ADB canonical resta escluso. */
internal fun isMtpInterface(interfaceClass: Int, interfaceSubclass: Int, interfaceProtocol: Int): Boolean =
    when (interfaceClass) {
        UsbConstants.USB_CLASS_APP_SPEC,
        UsbConstants.USB_CLASS_STILL_IMAGE,
        -> true
        UsbConstants.USB_CLASS_VENDOR_SPEC ->
            !(interfaceSubclass == 0x42 && interfaceProtocol == 0x01)
        else -> false
    }

/** Accesso USB host a un victim MTP: nessuna dipendenza da adbd sul victim. */
class MtpHostManager(private val context: Context) {
    private val usb: UsbManager? = context.getSystemService(UsbManager::class.java)
    private val permissions = AdbHostManager(context)

    fun inspect(): JsonObject {
        val devices = usb?.deviceList?.values.orEmpty().filter(::isMtpCandidate)
        return JsonObject(mapOf("devices" to JsonArray(devices.map(::inspectDevice))))
    }

    private fun inspectDevice(device: UsbDevice): JsonObject {
        val entry = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "name" to JsonPrimitive(device.deviceName),
            "permission" to JsonPrimitive(permission(device)),
        )
        if (entry["permission"]?.let { (it as JsonPrimitive).booleanOrNull } != true) {
            return JsonObject(entry)
        }
        val connection = usb?.openDevice(device) ?: return JsonObject(entry + ("error" to JsonPrimitive("openDevice failed")))
        var mtp: MtpDevice? = null
        try {
            mtp = MtpDevice(device)
            if (!mtp.open(connection)) return JsonObject(entry + ("error" to JsonPrimitive("MTP open failed")))
            val info = mtp.deviceInfo
                ?: return JsonObject(entry + ("error" to JsonPrimitive("MTP device info unavailable")))
            entry["manufacturer"] = JsonPrimitive(info.manufacturer.orEmpty())
            entry["model"] = JsonPrimitive(info.model.orEmpty())
            entry["serial"] = JsonPrimitive(info.serialNumber.orEmpty())
            entry["operations"] = JsonArray(info.operationsSupported.map { JsonPrimitive(it) })
            val storage = mtp.storageIds ?: IntArray(0)
            entry["storage_ids"] = JsonArray(storage.map { JsonPrimitive(it) })
            val storageCandidates = if (storage.isEmpty()) {
                intArrayOf(0, 1, 2, 0x00010000, 0x00010001, 0x00020000, 0x00020001, -1)
            } else {
                storage
            }
            for (storageId in storageCandidates) {
                try {
                    val handles = mtp.getObjectHandles(storageId, ALL_FORMATS, STORAGE_ROOT) ?: IntArray(0)
                    entry["probe_$storageId"] = JsonPrimitive(handles.size)
                    if (handles.isNotEmpty()) {
                        entry["storage_used"] = JsonPrimitive(storageId)
                        entry["object_sample"] = JsonArray(handles.map { JsonPrimitive(it) })
                        val names = handles.take(5).map { handle ->
                            runCatching { mtp.getObjectInfo(handle)?.name }.getOrNull().orEmpty()
                        }
                        entry["object_names"] = JsonArray(names.map { JsonPrimitive(it) })
                        break
                    }
                } catch (e: Exception) {
                    entry["storage_error_$storageId"] = JsonPrimitive(e.message ?: e.javaClass.simpleName)
                }
            }
        } catch (e: Exception) {
            entry["error"] = JsonPrimitive(e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { mtp?.close() }
            if (mtp == null) runCatching { connection.close() }
        }
        return JsonObject(entry)
    }

    private fun permission(device: UsbDevice): Boolean {
        if (usb?.hasPermission(device) == true) return true
        val latch = CountDownLatch(1)
        var granted = false
        permissions.requestPermission(device) { ok ->
            granted = ok
            latch.countDown()
        }
        latch.await(15, TimeUnit.SECONDS)
        return granted
    }

    private fun isMtpCandidate(device: UsbDevice): Boolean =
        (0 until device.interfaceCount).any { index ->
            val iface = device.getInterface(index)
            isMtpInterface(iface.interfaceClass, iface.interfaceSubclass, iface.interfaceProtocol)
        }

    companion object {
        private const val ALL_FORMATS = 0
        private const val STORAGE_ROOT = -1
    }
}
