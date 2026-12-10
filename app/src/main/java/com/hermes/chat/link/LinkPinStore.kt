package com.hermes.chat.link

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * PIN del dispositivo custodito SOLO qui, cifrato con chiave Android Keystore
 * (stesso schema di DevicePinStore di mcp-android, scelto da Matteo per
 * Hermes Link). Nessun API di lettura pubblica: il PIN non esce mai dal
 * telefono e nessun tool lo restituisce.
 *
 * Gate sul dispositivo (default-deny): [setUnlockAllowed] è un opt-in esplicito
 * in-app; salvando il PIN alone lo sblocco remoto NON è abilitato. Un solo
 * tentativo per chiamata, lockout dopo [MAX_FAILURES] consecutivi finché il
 * PIN non viene risalvato.
 */
object LinkPinStore {
    const val MAX_FAILURES = 5
    private const val PREFS = "hermes_link_unlock"
    private const val KEY_PIN = "device_pin_enc"
    private const val KEY_FAILURES = "device_pin_failures"
    private const val KEY_ALLOWED = "link_unlock_allowed"
    private const val KEY_ALIAS = "hlk_device_pin"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    /** 4-16 cifre decimali. Solo PIN: pattern e password non supportati. */
    fun isValidPin(pin: String?): Boolean {
        if (pin == null || pin.length < 4 || pin.length > 16) return false
        return pin.all { it in '0'..'9' }
    }

    fun hasPin(context: Context): Boolean = prefs(context).contains(KEY_PIN)

    fun isUnlockAllowed(context: Context): Boolean = prefs(context).getBoolean(KEY_ALLOWED, false)

    @SuppressLint("ApplySharedPref") // la revoca deve raggiungere il disco prima della prossima op
    fun setUnlockAllowed(context: Context, allowed: Boolean) {
        prefs(context).edit().putBoolean(KEY_ALLOWED, allowed).commit()
    }

    fun savePin(context: Context, pin: String) {
        require(isValidPin(pin)) { "PIN: 4-16 cifre" }
        try {
            savePinOnce(context, pin)
        } catch (first: Exception) {
            // Chiave Keystore corrotta: si rigenera una volta sola, poi si riporta l'errore.
            resetAlias()
            try {
                savePinOnce(context, pin)
            } catch (retry: Exception) {
                throw IOException("Keystore indisponibile", retry)
            }
        }
    }

    private fun savePinOnce(context: Context, pin: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // Nessun IV esplicito: AndroidKeyStore richiede crittografia randomizzata.
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv ?: throw IOException("Keystore senza IV GCM")
        require(iv.size == 12) { "IV GCM di dimensione inattesa" }
        val combined = iv + cipher.doFinal(pin.toByteArray(StandardCharsets.UTF_8))
        val ok = prefs(context).edit()
            .putString(KEY_PIN, Base64.encodeToString(combined, Base64.NO_WRAP))
            .putInt(KEY_FAILURES, 0)
            .commit()
        check(ok) { "PIN non persistibile" }
    }

    private fun resetAlias() {
        try {
            val store = KeyStore.getInstance("AndroidKeyStore")
            store.load(null)
            if (store.containsAlias(KEY_ALIAS)) store.deleteEntry(KEY_ALIAS)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("ApplySharedPref")
    fun clearPin(context: Context) {
        prefs(context).edit()
            .remove(KEY_PIN).remove(KEY_FAILURES).putBoolean(KEY_ALLOWED, false).commit()
    }

    /** Ritorna null se assente/corrotto: il chiamante traduce in esito chiuso. */
    fun loadPinOrNull(context: Context): String? {
        val stored = prefs(context).getString(KEY_PIN, null) ?: return null
        return try {
            val combined = Base64.decode(stored, Base64.NO_WRAP)
            if (combined.size < 13) return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(GCM_TAG_BITS, combined.copyOfRange(0, 12)))
            String(cipher.doFinal(combined.copyOfRange(12, combined.size)), StandardCharsets.UTF_8)
                .takeIf { isValidPin(it) }
        } catch (_: Exception) {
            null
        }
    }

    fun failures(context: Context): Int = prefs(context).getInt(KEY_FAILURES, 0)

    fun isLockedOut(context: Context): Boolean = failures(context) >= MAX_FAILURES

    @SuppressLint("ApplySharedPref") // un contatore perso perdonerebbe silenziosamente i fallimenti
    fun noteFailure(context: Context) {
        val prefs = prefs(context)
        prefs.edit().putInt(KEY_FAILURES, prefs.getInt(KEY_FAILURES, 0) + 1).commit()
    }

    @SuppressLint("ApplySharedPref")
    fun clearFailures(context: Context) {
        prefs(context).edit().putInt(KEY_FAILURES, 0).commit()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore")
        store.load(null)
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
