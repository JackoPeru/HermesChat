package com.hermes.chat.link.transport.adb

import android.content.Context
import android.util.Base64
import android.util.Log
import com.hermes.chat.link.HlkErrorCode
import com.hermes.chat.link.HlkException
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class AdbShellResult(
    val command: String,
    val output: String,
    val complete: Boolean,
)

/** Client ADB host-side sul telefono USB host; il victim è il secondo Android via cavo. */
class AdbUsbClient(private val context: Context) {
    private val manager = AdbHostManager(context)
    private val prefs = context.getSharedPreferences("hermes_adb_usb", Context.MODE_PRIVATE)
    private val logTag = "AdbUsbClient"
    private var cachedHandle: AdbHostManager.UsbHandle? = null
    private var cachedDeviceName: String? = null
    private var nextLocalId = 1
    private val keyPairCache: KeyPair by lazy { keyPair() }
    private val publicKeyPayloadCache: ByteArray by lazy { publicKeyPayload(keyPairCache) }

    @Synchronized
    fun shell(command: String, timeoutMs: Int = 10_000): AdbShellResult {
        if (command.isBlank()) throw HlkException(HlkErrorCode.BAD_REQUEST, "comando ADB vuoto")
        if (command.length > 4096 || command.contains('\u0000')) {
            throw HlkException(HlkErrorCode.BAD_REQUEST, "comando ADB oltre 4096 byte o con NUL")
        }
        val device = manager.findAdbCandidates().firstOrNull()
        if (device == null) {
            cachedHandle?.close()
            cachedHandle = null
            cachedDeviceName = null
            throw HlkException(HlkErrorCode.DEVICE_UNREACHABLE, "nessun dispositivo ADB USB")
        }
        Log.i(logTag, "device=${device.deviceName} permission=${manager.hasPermission(device)}")
        if (!manager.hasPermission(device)) {
            cachedHandle?.close()
            cachedHandle = null
            cachedDeviceName = null
            manager.requestPermission(device) { }
            throw HlkException(
                HlkErrorCode.APPROVAL_REQUIRED,
                "approva il permesso USB di HermesChat sul telefono e riprova",
            )
        }
        val pair = keyPairCache
        val publicKeyPayload = publicKeyPayloadCache
        val existing = cachedHandle
        val reused = existing != null && cachedDeviceName == device.deviceName
        val handle = if (reused) existing else {
            existing?.close()
            val opened = manager.open(device)
                ?: throw HlkException(HlkErrorCode.DEVICE_UNREACHABLE, "apertura ADB USB fallita")
            cachedHandle = opened
            cachedDeviceName = device.deviceName
            opened
        }
        val localId = nextLocalId
        nextLocalId = if (nextLocalId >= 0x7FFFFF) 1 else nextLocalId + 1
        val budgetMs = timeoutMs.coerceIn(1_000, 25_000)
        val deadline = System.currentTimeMillis() + budgetMs
        val outcome = AtomicReference<AdbShellResult?>()
        val failure = AtomicReference<Throwable?>()
        val done = CountDownLatch(1)
        val worker = Thread {
            try {
                if (!reused && !handshake(handle, pair, publicKeyPayload, deadline)) {
                    throw HlkException(HlkErrorCode.TIMEOUT, "handshake ADB USB non completato")
                }
                val output = shellChannel(handle, command, deadline, pair, publicKeyPayload, localId)
                outcome.set(AdbShellResult(command, output, complete = true))
            } catch (t: Throwable) {
                failure.set(t)
            } finally {
                done.countDown()
            }
        }
        worker.isDaemon = true
        worker.start()
        if (!done.await(budgetMs + 2_000L, TimeUnit.MILLISECONDS)) {
            invalidate(handle)
            throw HlkException(HlkErrorCode.TIMEOUT, "ADB USB non ha risposto entro ${budgetMs}ms")
        }
        failure.get()?.let {
            invalidate(handle)
            throw hlkError(it)
        }
        return outcome.get() ?: run {
            invalidate(handle)
            throw HlkException(HlkErrorCode.INTERNAL, "nessun risultato ADB")
        }
    }

    private fun invalidate(handle: AdbHostManager.UsbHandle) {
        if (cachedHandle === handle) {
            cachedHandle = null
            cachedDeviceName = null
        }
        handle.close()
    }

    private fun handshake(
        handle: AdbHostManager.UsbHandle,
        pair: KeyPair,
        publicKeyPayload: ByteArray,
        deadline: Long,
    ): Boolean {
        Log.i(logTag, "CNXN sent")
        write(
            handle,
            AdbMessage(
                AdbWire.CNXN, AdbWire.ADB_VERSION, AdbWire.MAX_PAYLOAD_BYTES,
                nul(HOST_BANNER),
            ),
        )
        var sentPublicKey = false
        var firstToken = true
        while (System.currentTimeMillis() < deadline) {
            val msg = readFrame(handle, deadline) ?: continue
            when (msg.command) {
                AdbWire.AUTH -> when (msg.arg0) {
                    AdbWire.AUTH_TOKEN -> {
                        Log.i(logTag, "AUTH token firstToken=$firstToken sentPublicKey=$sentPublicKey")
                        val response = if (firstToken) {
                            firstToken = false
                            AdbMessage(
                                AdbWire.AUTH, AdbWire.AUTH_SIGNATURE, 0,
                                AdbAuth.signToken(pair.private, msg.payload),
                            )
                        } else if (!sentPublicKey) {
                            sentPublicKey = true
                            AdbMessage(AdbWire.AUTH, AdbWire.AUTH_RSAPUBLICKEY, 0, publicKeyPayload)
                        } else {
                            AdbMessage(
                                AdbWire.AUTH, AdbWire.AUTH_SIGNATURE, 0,
                                AdbAuth.signToken(pair.private, msg.payload),
                            )
                        }
                        write(handle, response)
                    }
                    AdbWire.AUTH_RSAPUBLICKEY -> {
                        sentPublicKey = true
                        firstToken = false
                        write(
                            handle,
                            AdbMessage(AdbWire.AUTH, AdbWire.AUTH_RSAPUBLICKEY, 0, publicKeyPayload),
                        )
                    }
                    else -> throw AdbProtocolException("AUTH arg0 inatteso: ${msg.arg0}")
                }
                AdbWire.CNXN -> {
                    Log.i(logTag, "CNXN received")
                    return true
                }
            }
        }
        return false
    }

    private fun shellChannel(
        handle: AdbHostManager.UsbHandle,
        command: String,
        deadline: Long,
        pair: KeyPair,
        publicKeyPayload: ByteArray,
        localId: Int,
    ): String {
        var peerId = 0
        var inputSent = false
        var closed = false
        val output = StringBuilder()
        Log.i(logTag, "OPEN shell")
        write(handle, AdbMessage(AdbWire.OPEN, localId, 0, nul("shell:$command")))
        while (System.currentTimeMillis() < deadline && !closed) {
            val msg = readFrame(handle, deadline) ?: continue
            Log.i(
                logTag,
                "rx ${AdbWire.commandName(msg.command)} arg0=${msg.arg0} arg1=${msg.arg1} len=${msg.payload.size}",
            )
            when (msg.command) {
                AdbWire.AUTH -> when (msg.arg0) {
                    AdbWire.AUTH_TOKEN -> write(
                        handle,
                        AdbMessage(
                            AdbWire.AUTH, AdbWire.AUTH_SIGNATURE, 0,
                            AdbAuth.signToken(pair.private, msg.payload),
                        ),
                    )
                    AdbWire.AUTH_RSAPUBLICKEY -> write(
                        handle,
                        AdbMessage(AdbWire.AUTH, AdbWire.AUTH_RSAPUBLICKEY, 0, publicKeyPayload),
                    )
                }
                AdbWire.OKAY -> if (msg.arg1 == localId) {
                    peerId = msg.arg0
                    if (!inputSent) {
                        inputSent = true
                        write(handle, AdbMessage(AdbWire.WRTE, localId, peerId))
                    }
                }
                AdbWire.WRTE -> if (msg.arg1 == localId) {
                    output.append(AdbWire.payloadText(msg))
                    write(handle, AdbMessage(AdbWire.OKAY, localId, msg.arg0))
                }
                AdbWire.CLSE -> if (msg.arg1 == localId) {
                    write(handle, AdbMessage(AdbWire.CLSE, localId, msg.arg0))
                    closed = true
                }
            }
        }
        if (!closed) throw HlkException(HlkErrorCode.TIMEOUT, "shell ADB USB non terminata")
        Log.i(logTag, "shell closed bytes=${output.length}")
        return output.toString()
    }

    private fun readFrame(handle: AdbHostManager.UsbHandle, deadline: Long): AdbMessage? {
        val buffer = ByteArrayOutputStream(AdbWire.HEADER_BYTES + 1024)
        while (buffer.size() < AdbWire.HEADER_BYTES && System.currentTimeMillis() < deadline) {
            val chunk = handle.bulkRead(AdbWire.HEADER_BYTES - buffer.size())
            if (chunk.isEmpty()) {
                Thread.sleep(20)
                continue
            }
            buffer.write(chunk)
        }
        if (buffer.size() < AdbWire.HEADER_BYTES) return null
        val header = buffer.toByteArray()
        val length = (header[12].toInt() and 0xFF) or ((header[13].toInt() and 0xFF) shl 8) or
            ((header[14].toInt() and 0xFF) shl 16) or ((header[15].toInt() and 0xFF) shl 24)
        if (length < 0 || length > AdbWire.MAX_PAYLOAD_BYTES) return null
        while (buffer.size() < AdbWire.HEADER_BYTES + length && System.currentTimeMillis() < deadline) {
            val chunk = handle.bulkRead(AdbWire.HEADER_BYTES + length - buffer.size())
            if (chunk.isEmpty()) {
                Thread.sleep(20)
                continue
            }
            buffer.write(chunk)
        }
        val complete = buffer.toByteArray()
        if (complete.size != AdbWire.HEADER_BYTES + length) return null
        return AdbWire.decode(complete)
    }

    private fun write(handle: AdbHostManager.UsbHandle, msg: AdbMessage) {
        if (!handle.bulkWrite(AdbWire.encode(msg))) {
            throw HlkException(HlkErrorCode.DEVICE_UNREACHABLE, "scrittura ADB USB fallita")
        }
    }

    private fun keyPair(): KeyPair {
        val privateValue = prefs.getString("private_pkcs8", null)
        val publicValue = prefs.getString("public_x509", null)
        if (privateValue != null && publicValue != null) {
            Log.i(logTag, "RSA key loaded")
            val factory = KeyFactory.getInstance("RSA")
            return KeyPair(
                factory.generatePublic(X509EncodedKeySpec(Base64.decode(publicValue, Base64.NO_WRAP))),
                factory.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(privateValue, Base64.NO_WRAP))),
            )
        }
        val pair = AdbAuth.generateKeyPair()
        Log.i(logTag, "RSA key generated")
        prefs.edit()
            .putString("private_pkcs8", Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP))
            .putString("public_x509", Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP))
            .commit()
        return pair
    }

    private fun publicKeyPayload(pair: KeyPair): ByteArray {
        val encoded = Base64.encodeToString(
            AdbAuth.publicKeyBlob(pair.public as RSAPublicKey), Base64.NO_WRAP,
        )
        return (encoded + " hermes@host\u0000").toByteArray(Charsets.UTF_8)
    }

    private fun nul(text: String): ByteArray = text.toByteArray(Charsets.UTF_8) + 0

    private fun hlkError(t: Throwable): HlkException = when (t) {
        is HlkException -> t
        is AdbProtocolException -> HlkException(
            HlkErrorCode.INTERNAL, "frame ADB non valido: ${t.message}",
        )
        else -> HlkException(
            HlkErrorCode.DEVICE_UNREACHABLE,
            "ADB USB: ${t.javaClass.simpleName}: ${t.message}",
        )
    }

    companion object {
        /**
         * Banner host SENZA shell_v2: il client legge i WRTE come stdout grezzo
         * (framing legacy). Annunciando shell_v2 adbd (Android 7+) incapsula
         * l'output nel shell protocol (header a 5 byte + pacchetto exit) e il
         * testo del comando arriva corrotto.
         */
        const val HOST_BANNER = "host::"
    }
}
