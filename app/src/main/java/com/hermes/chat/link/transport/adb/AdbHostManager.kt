package com.hermes.chat.link.transport.adb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager

/**
 * Wrapper UsbManager per il trasporto ADB host-side (AndroidUsbAdapter, flagged
 * `planned_not_functional` in protocol/capabilities.json): rilevamento device con
 * interfaccia vendor-specific (classe 0xFF = interfaccia ADB), richiesta permesso
 * via broadcast ACTION_USB_PERMISSION, apertura della connection e BulkTransfer
 * incapsulato. Nessuna simulazione: se l'hardware non c'è, si ritorna una lista
 * vuota / un errore esplicito, mai un finto dispositivo.
 *
 * Non è nel percorso della sessione WS (quella è la consegna principale): viene
 * verificato solo che la piattaforma dichiari la feature usb.host (test
 * instrumented). L'adapter completo resta fase successiva.
 */
class AdbHostManager(private val context: Context) {

    private val usbManager: UsbManager? =
        context.getSystemService(UsbManager::class.java)

    /** True se la piattaforma espone USB host: requisito duro del trasporto. */
    fun isHostCapable(): Boolean =
        context.packageManager.hasSystemFeature("android.hardware.usb.host")

    /**
     * Dispositivi con un'interfaccia vendor-specific (0xFF): presentano solo
     * l'interfaccia ADB canonica (classe 0xFF, subclass 0x42, protocol 0x01);
     * altri vendor-specific restano fuori.
     */
    private fun isAdbInterface(iface: UsbInterface): Boolean =
        iface.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
            iface.interfaceSubclass == 0x42 && iface.interfaceProtocol == 0x01

    fun findAdbCandidates(): List<UsbDevice> {
        val mgr = usbManager ?: return emptyList()
        return mgr.deviceList.values.filter { device ->
            (0 until device.interfaceCount).any { i -> isAdbInterface(device.getInterface(i)) }
        }
    }

    fun hasPermission(device: UsbDevice): Boolean =
        usbManager?.hasPermission(device) ?: false

    /**
     * Richiesta permesso non bloccante: l'esito arriva dal broadcast
     * ACTION_USB_PERMISSION. Il receiver viene deregistrato al primo esito
     * (one-shot): niente receiver orfani.
     */
    fun requestPermission(device: UsbDevice, onResult: (granted: Boolean) -> Unit) {
        val mgr = usbManager ?: run { onResult(false); return }
        val action = ACTION_USB_PERMISSION
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                context.unregisterReceiver(this)
                val grantedDevice = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) &&
                    grantedDevice?.deviceName == device.deviceName
                onResult(granted)
            }
        }
        context.registerReceiver(
            receiver,
            IntentFilter(action),
            // Il broadcast di esito arriva da system_server: con NOT_EXPORTED non
            // raggiungerebbe mai il receiver (permesso sempre "negato").
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
        )
        mgr.requestPermission(
            device,
            PendingIntent.getBroadcast(
                context, device.deviceId and 0xFFFF,
                Intent(action).setPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
    }

    /** Handle aperto su un candidato: endpoint bulk IN/OUT + connection. */
    class UsbHandle internal constructor(
        val device: UsbDevice,
        val connection: UsbDeviceConnection,
        val usbInterface: UsbInterface,
        val endpointIn: UsbEndpoint,
        val endpointOut: UsbEndpoint,
    ) {
        fun close() {
            runCatching { connection.releaseInterface(usbInterface) }
            runCatching { connection.close() }
        }

        /** BulkTransfer incapsulato: restituisce i byte letti (-1/0 = niente). */
        fun bulkRead(maxBytes: Int): ByteArray {
            val buf = ByteArray(maxBytes)
            val n = connection.bulkTransfer(endpointIn, buf, buf.size, BULK_TIMEOUT_MS)
            return if (n > 0) buf.copyOf(n) else ByteArray(0)
        }

        /** True se l'intero payload è stato passato al controller. */
        fun bulkWrite(payload: ByteArray): Boolean =
            connection.bulkTransfer(endpointOut, payload, payload.size, BULK_TIMEOUT_MS) == payload.size

        companion object {
            const val BULK_TIMEOUT_MS = 2_000
        }
    }

    /**
     * Apre il candidato: claima la prima interfaccia vendor con coppia bulk
     * IN/OUT. fallisce null (non finge nulla) se il permesso manca, il claim
     * viene rifiutato o l'interfaccia non ha endpoint bulk.
     */
    fun open(device: UsbDevice): UsbHandle? {
        val mgr = usbManager ?: return null
        if (!mgr.hasPermission(device)) return null
        val connection = mgr.openDevice(device) ?: return null
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (!isAdbInterface(iface)) continue
            if (!connection.claimInterface(iface, true)) continue
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (e in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_OUT && epOut == null) epOut = ep
                if (ep.direction == UsbConstants.USB_DIR_IN && epIn == null) epIn = ep
            }
            if (epIn != null && epOut != null) {
                return UsbHandle(device, connection, iface, epIn, epOut)
            }
            connection.releaseInterface(iface)
        }
        connection.close()
        return null
    }

    companion object {
        /** Broadcast di esito permesso (stessa action usata dall'API UsbManager). */
        const val ACTION_USB_PERMISSION = "com.hermes.chat.link.USB_PERMISSION"
    }
}
