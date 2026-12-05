package com.hermes.chat

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Base64
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Push FCM opaco: per Google transitano solo gli id del messaggio (chiavi
 * n/s/p/sev), il contenuto resta sull'hub e lo scarica l'app alla ricezione.
 *
 * Qui la device si auto-registra sul device store dell'hub: device_id stabile e
 * coppia di chiavi EC P-256 generate e persistite localmente alla prima esecuzione,
 * poi upload del token FCM corrente. L'endpoint register risponde 409 se la
 * device esiste gia': trattato come successo, il token va ricaricato comunque
 * (ruota).
 *
 * Niente plugin google-services: FirebaseApp e inizializzata con opzioni espliche.
 * I valori sono quelli dell'app Android registrata nel progetto Firebase
 * (fcm-client.json lato server); la mobile client API key e una chiave pubblica
 * client, identica a quella che una app con google-services.json si ritroba
 * nell'APK.
 */
object PushRegistrar {
    private const val PREFS = "push"
    private const val FIREBASE_PROJECT = "nemoclaw-chat-ba1cd"
    private const val FIREBASE_APP_ID = "1:693415686173:android:5babed2d07395913edd6f4"
    private const val FIREBASE_API_KEY = "AIzaSyCBMx-msoor0YTaWkFF3JQHkHXQz3FIphw"

    /** Assicura: hub con push attivo -> device registrata -> token FCM caricato. */
    suspend fun ensureRegistered(context: Context, config: AppConfig) {
        if (!config.configured) return
        withContext(Dispatchers.IO) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val deviceId = prefs.getString("device_id", null) ?: newDeviceId().also { id ->
                prefs.edit().putString("device_id", id).apply()
            }
            val publicKeyPem = ensureKeyPair(prefs)

            val client = GatewayClient(config)
            if (!runCatching { client.hubPushConfigured() }.getOrDefault(false)) return@withContext
            val reg = runCatching { client.hubDeviceRegister(deviceId, publicKeyPem, Build.MODEL ?: "android") }
            if (reg.isFailure && (reg.exceptionOrNull() as? GatewayException)?.code != 409) return@withContext
            val token = runCatching { firebaseToken(context) }.getOrNull() ?: return@withContext
            runCatching { client.hubDevicePushToken(deviceId, token) }
        }
    }

    /** Ruota solo il token (onNewToken): la registrazione esiste gia'. */
    suspend fun uploadToken(context: Context) {
        val app = context.applicationContext as? HermesChatApp ?: return
        val cfg = app.configStore.load()
        if (!cfg.configured) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val deviceId = prefs.getString("device_id", null) ?: return
        withContext(Dispatchers.IO) {
            val token = runCatching { firebaseToken(context) }.getOrNull() ?: return@withContext
            runCatching { GatewayClient(cfg).hubDevicePushToken(deviceId, token) }
        }
    }

    /** "and-" + 12 hex: coerente col formato device_id dell'hub. */
    private fun newDeviceId(): String {
        val rnd = ByteArray(6)
        SecureRandom().nextBytes(rnd)
        return "and-" + rnd.joinToString("") { "%02x".format(it) }
    }

    /**
     * Chiave EC P-256 generata una volta sola: la pubblica in SPKI/PEM alimenta
     * POST /v1/hub/devices/register (l'hub la valida con openssl), la privata
     * resta in locale per le chiamate firmate del device store.
     */
    private fun ensureKeyPair(prefs: SharedPreferences): String {
        prefs.getString("pub_pem", null)?.let { return it }
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"))
        val pair = gen.generateKeyPair()
        val der = Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP)
        val pem = buildString {
            append("-----BEGIN PUBLIC KEY-----\n")
            der.chunked(64).forEach { append(it); append('\n') }
            append("-----END PUBLIC KEY-----")
        }
        prefs.edit()
            .putString("priv_pkcs8", Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP))
            .putString("pub_pem", pem)
            .apply()
        return pem
    }

    private suspend fun firebaseToken(context: Context): String {
        ensureFirebase(context)
        val task = FirebaseMessaging.getInstance().token
        return suspendCancellableCoroutine { cont ->
            task.addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
    }

    private fun ensureFirebase(context: Context) {
        if (FirebaseApp.getApps(context).isNotEmpty()) return
        FirebaseApp.initializeApp(
            context,
            FirebaseOptions.Builder()
                .setApiKey(FIREBASE_API_KEY)
                .setApplicationId(FIREBASE_APP_ID)
                .setProjectId(FIREBASE_PROJECT)
                .build(),
        )
    }
}
