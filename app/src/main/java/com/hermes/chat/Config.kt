package com.hermes.chat

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl.Companion.toHttpUrl

private val Context.chatStore by preferencesDataStore("hermes_chat")

private val KEY_BASE = stringPreferencesKey("base_url")
private val KEY_TOKEN = stringPreferencesKey("bearer")

const val DEFAULT_BASE_URL = "http://hermes.tail85940c.ts.net:8642/"

data class AppConfig(val baseUrl: String, val token: String) {
    val configured: Boolean get() = baseUrl.isNotBlank() && token.isNotBlank()
}

class ConfigStore(private val ctx: Context) {

    suspend fun load(): AppConfig {
        val data = ctx.chatStore.data.first()
        val base = data[KEY_BASE] ?: ""
        return AppConfig(base, data[KEY_TOKEN] ?: "")
    }

    /** Config precompilata da `am start --es base_url ... --es token ...` (solo primo avvio). */
    suspend fun prefillIfEmpty(base: String?, token: String?): Boolean {
        if (base.isNullOrBlank() && token.isNullOrBlank()) return false
        val current = load()
        if (current.configured) return false
        save(base?.takeIf { it.isNotBlank() } ?: DEFAULT_BASE_URL, token.orEmpty())
        return true
    }

    suspend fun save(rawBase: String, rawToken: String) {
        var base = rawBase.trim()
        require(base.startsWith("http://") || base.startsWith("https://")) { "L'URL deve iniziare con http(s)://" }
        if (!base.endsWith("/")) base += "/"
        // Fail-fast su URL malformati (stessa lezione di Hermes Studio).
        base.toHttpUrl()
        ctx.chatStore.edit {
            it[KEY_BASE] = base
            it[KEY_TOKEN] = rawToken.trim()
        }
    }
}
