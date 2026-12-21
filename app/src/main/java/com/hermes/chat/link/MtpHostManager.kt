package com.hermes.chat.link

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import android.mtp.MtpConstants
import android.mtp.MtpDevice
import android.mtp.MtpObjectInfo
import android.os.ParcelFileDescriptor
import com.hermes.chat.link.transport.adb.AdbHostManager
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.io.ByteArrayOutputStream
import java.io.File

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
        val usbMethods = usb?.javaClass?.declaredMethods
            ?.filter { it.name.contains("data", ignoreCase = true) || it.name.contains("signal", ignoreCase = true) || it.name.contains("port", ignoreCase = true) }
            ?.joinToString(",") { it.name } ?: "none"
        entry["usb_methods"] = JsonPrimitive(usbMethods)
        val dataSignal = runCatching {
            val manager = usb ?: error("USB manager unavailable")
            val getPorts = manager.javaClass.getDeclaredMethod("getPorts")
            getPorts.isAccessible = true
            val ports = getPorts.invoke(manager) as? List<*>
            entry["usb_ports"] = JsonPrimitive(ports?.size?.toString() ?: "null")
            val setSignal = manager.javaClass.getDeclaredMethod(
                "setUsbDataSignal", List::class.java, java.lang.Boolean.TYPE, java.lang.Boolean.TYPE,
            )
            setSignal.isAccessible = true
            setSignal.invoke(manager, ports, false, true)
        }.fold(
            onSuccess = { it?.toString() ?: "null" },
            onFailure = {
                val cause = (it as? java.lang.reflect.InvocationTargetException)?.targetException
                "error: ${it.javaClass.simpleName}: ${cause?.javaClass?.simpleName}: ${cause?.message}"
            },
        )
        entry["usb_data_signal"] = JsonPrimitive(dataSignal)
        entry["raw_probe"] = rawProbe(device)
        return JsonObject(entry)
        val connection = usb?.openDevice(device) ?: return JsonObject(entry + ("error" to JsonPrimitive("openDevice failed")))
        var mtp: MtpDevice? = null
        try {
            mtp = MtpDevice(device)
            if (!mtp.open(connection)) return JsonObject(entry + ("error" to JsonPrimitive("MTP open failed")))
            val info = mtp.deviceInfo
            if (info == null) {
                entry["device_info"] = JsonPrimitive("unavailable")
            } else {
                entry["manufacturer"] = JsonPrimitive(info.manufacturer.orEmpty())
                entry["model"] = JsonPrimitive(info.model.orEmpty())
                entry["serial"] = JsonPrimitive(info.serialNumber.orEmpty())
                entry["operations"] = JsonArray(info.operationsSupported.map { JsonPrimitive(it) })
            }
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
            entry["write_probe"] = writeProbe(mtp, storageCandidates)
        } catch (e: Exception) {
            entry["error"] = JsonPrimitive(e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { mtp?.close() }
            if (mtp == null) runCatching { connection.close() }
        }
        return JsonObject(entry)
    }

    private fun rawProbe(device: UsbDevice): JsonObject {
        val manager = usb ?: return JsonObject(mapOf("error" to JsonPrimitive("USB manager unavailable")))
        if (!manager.hasPermission(device)) return JsonObject(mapOf("error" to JsonPrimitive("permission missing")))
        val connection = manager.openDevice(device)
            ?: return JsonObject(mapOf("error" to JsonPrimitive("openDevice failed")))
        val probeDeadline = System.currentTimeMillis() + 22000
        fun remainingMs(): Int = (probeDeadline - System.currentTimeMillis()).toInt()
        try {
            val descriptions = (0 until device.interfaceCount).map { index ->
                val item = device.getInterface(index)
                val endpoints = (0 until item.endpointCount).map { endpointIndex ->
                    val ep = item.getEndpoint(endpointIndex)
                    "${ep.address}:type=${ep.type}:dir=${ep.direction}"
                }.joinToString(",")
                "$index:class=${item.interfaceClass},sub=${item.interfaceSubclass},proto=${item.interfaceProtocol},eps=$endpoints"
            }
            val iface = (0 until device.interfaceCount).map { device.getInterface(it) }
                .firstOrNull { it.interfaceClass == 6 && it.interfaceSubclass == 1 }
                ?: return JsonObject(mapOf("error" to JsonPrimitive("MTP interface not found")))
            if (!connection.claimInterface(iface, true)) {
                return JsonObject(mapOf("error" to JsonPrimitive("claimInterface failed")))
            }
            var outEp: UsbEndpoint? = null
            var inEp: UsbEndpoint? = null
            for (endpointIndex in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(endpointIndex)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_OUT && outEp == null) outEp = ep
                if (ep.direction == UsbConstants.USB_DIR_IN && inEp == null) inEp = ep
            }
            val out = outEp ?: return JsonObject(mapOf("error" to JsonPrimitive("bulk OUT missing")))
            val input = inEp ?: return JsonObject(mapOf("error" to JsonPrimitive("bulk IN missing")))
            fun le16(bytes: ByteArray, offset: Int): Int =
                (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
            fun le32(bytes: ByteArray, offset: Int): Int =
                le16(bytes, offset) or (le16(bytes, offset + 2) shl 16)
            fun hex(bytes: ByteArray): String = bytes.joinToString("") {
                "%02x".format(it.toInt() and 0xff)
            }
            fun readPacket(timeoutMs: Int = 10000): ByteArray? {
                val stream = ByteArrayOutputStream()
                while (stream.size() < 12) {
                    val timeout = minOf(timeoutMs, remainingMs())
                    if (timeout <= 0) return null
                    val chunk = ByteArray(65536)
                    val read = connection.bulkTransfer(input, chunk, chunk.size, timeout)
                    if (read <= 0) return null
                    stream.write(chunk, 0, read)
                }
                val length = le32(stream.toByteArray(), 0)
                if (length < 12 || length > 1_048_576) return null
                while (stream.size() < length) {
                    val timeout = minOf(timeoutMs, remainingMs())
                    if (timeout <= 0) break
                    val chunk = ByteArray(65536)
                    val read = connection.bulkTransfer(input, chunk, chunk.size, timeout)
                    if (read <= 0) break
                    stream.write(chunk, 0, read)
                }
                return stream.toByteArray().copyOf(minOf(stream.size(), length))
            }
            fun command(code: Int, transaction: Int, vararg params: Int): String {
                val payload = ByteArray(12 + params.size * 4)
                fun put16(offset: Int, value: Int) {
                    payload[offset] = (value and 0xff).toByte()
                    payload[offset + 1] = ((value ushr 8) and 0xff).toByte()
                }
                fun put32(offset: Int, value: Int) {
                    put16(offset, value and 0xffff)
                    put16(offset + 2, value ushr 16)
                }
                put32(0, payload.size)
                put16(4, 1)
                put16(6, code)
                put32(8, transaction)
                params.forEachIndexed { index, value -> put32(12 + index * 4, value) }
                for (i in 0 until 2) {
                    readPacket(100) ?: break
                }
                val sent = connection.bulkTransfer(out, payload, payload.size, 3000)
                val packets = mutableListOf<ByteArray>()
                repeat(4) {
                    val packet = readPacket() ?: return "sent=$sent timeout packets=${packets.joinToString(" | ") { hex(it) }}"
                    packets += packet
                    if (le16(packet, 4) == 3 && le32(packet, 8) == transaction) {
                        return "sent=$sent packets=${packets.joinToString(" | ") { hex(it) }}"
                    }
                }
                return "sent=$sent packets=${packets.joinToString(" | ") { hex(it) }}"
            }
            return JsonObject(
                mapOf(
                    "interfaces" to JsonArray(descriptions.map { JsonPrimitive(it) }),
                    "device_info" to JsonPrimitive(command(0x1001, 102)),
                ),
            )
        } catch (e: Exception) {
            return JsonObject(mapOf("error" to JsonPrimitive(e.message ?: e.javaClass.simpleName)))
        } finally {
            connection.close()
        }
    }

    private fun writeProbe(mtp: MtpDevice, candidates: IntArray): JsonObject {
        val errors = mutableListOf<String>()
        for (storageId in candidates) {
            var temp: File? = null
            try {
                val payload = "HLK-MTP-OK".toByteArray()
                val name = "hermes_link_probe_${System.currentTimeMillis()}.txt"
                temp = File(context.cacheDir, name).apply { writeBytes(payload) }
                val info = MtpObjectInfo.Builder()
                    .setName(name)
                    .setFormat(MtpConstants.FORMAT_TEXT)
                    .setProtectionStatus(MtpConstants.PROTECTION_STATUS_NONE)
                    .setCompressedSize(payload.size.toLong())
                    .setStorageId(storageId)
                    .setParent(0)
                    .build()
                val sent = mtp.sendObjectInfo(info)
                    ?: run {
                        errors += "sendObjectInfo failed for storage $storageId"
                        continue
                    }
                val handle = sent.objectHandle
                val pfd = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
                try {
                    if (!mtp.sendObject(handle, payload.size.toLong(), pfd)) {
                        errors += "sendObject failed for storage $storageId"
                        continue
                    }
                } finally {
                    pfd.close()
                }
                val read = mtp.getObject(handle, payload.size)
                val content = read?.let { String(it, Charsets.UTF_8) }.orEmpty()
                runCatching { mtp.deleteObject(handle) }
                return JsonObject(
                    mapOf(
                        "storage" to JsonPrimitive(storageId),
                        "handle" to JsonPrimitive(handle),
                        "content" to JsonPrimitive(content),
                    ),
                )
            } catch (e: Exception) {
                errors += "storage $storageId: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                temp?.delete()
            }
        }
        return JsonObject(mapOf("error" to JsonPrimitive(errors.joinToString("; "))))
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
