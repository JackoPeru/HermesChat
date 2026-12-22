package com.hermes.chat

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl

private val Context.chatStore by preferencesDataStore("hermes_chat")

private val KEY_BASE = stringPreferencesKey("base_url")
private val KEY_TOKEN = stringPreferencesKey("bearer")
private val KEY_BOT = stringPreferencesKey("bot_profile")
private val KEY_PROJECTS = stringPreferencesKey("projects_v1")
private val KEY_PROJ_MAP = stringPreferencesKey("proj_map_v1")
private val KEY_PROJECTS_CACHE = stringPreferencesKey("projects_cache_v2")
private val KEY_MIGRATED = booleanPreferencesKey("projects_migrated_v2")
private val KEY_SETTINGS = stringPreferencesKey("settings_v1")

const val DEFAULT_BASE_URL = "http://hermes.tail85940c.ts.net:8642/"

data class AppConfig(val baseUrl: String, val token: String, val botProfile: String = "") {
    val configured: Boolean get() = baseUrl.isNotBlank() && token.isNotBlank()
}

/** Preferenze utente (lato app, non del gateway): comportamento chat + aspetto. */
@Serializable
data class AppSettings(
    val sendOnEnter: Boolean = true,      // Invio = invia; false = Invio = a capo
    val suggestions: Boolean = true,      // chip suggerimenti nella home vuota
    val autoSpeak: Boolean = false,       // leggi la risposta con TTS a run completato
    val notifyDone: Boolean = true,      // notifica quando una risposta è pronta
    val notifyApprovals: Boolean = true, // avviso quando il gateway richiede una scelta
    val notifyAutomations: Boolean = true, // avvisi cron/automazioni
    val hubNotices: Boolean = true,     // avvisi push di cron/bot dalla inbox hub
    val fontScale: Float = 1.0f,          // 0.9 | 1.0 | 1.15 (testo chat)
)

class ConfigStore(private val ctx: Context) {

    suspend fun load(): AppConfig {
        val data = ctx.chatStore.data.first()
        val base = data[KEY_BASE] ?: ""
        return AppConfig(base, data[KEY_TOKEN] ?: "", data[KEY_BOT] ?: "")
    }

    suspend fun loadSettings(): AppSettings {
        val raw = ctx.chatStore.data.first()[KEY_SETTINGS] ?: return AppSettings()
        return runCatching { ApiJson.json.decodeFromString(AppSettings.serializer(), raw) }
            .getOrDefault(AppSettings())
    }

    suspend fun saveSettings(s: AppSettings) {
        ctx.chatStore.edit { it[KEY_SETTINGS] = ApiJson.json.encodeToString(AppSettings.serializer(), s) }
    }

    suspend fun saveBot(profile: String) {
        ctx.chatStore.edit { it[KEY_BOT] = profile }
    }

    /**
     * Progetti SOLO LOCALI (pre-HERMES_HUB_WORKSPACES_V1): letti una volta sola per
     * migrarli sul gateway. Dopo la migrazione queste chiavi non si usano più — la
     * mappa sessione→progetto arriva dai session_ids dei progetti sul server.
     */
    suspend fun loadLegacyProjects(): Pair<List<Project>, Map<String, String>> {
        val data = ctx.chatStore.data.first()
        val list = try {
            projectsFromJson(data[KEY_PROJECTS] ?: "[]")
        } catch (_: Exception) { emptyList() }
        val map = try {
            mapFromJson(data[KEY_PROJ_MAP] ?: "{}")
        } catch (_: Exception) { emptyMap() }
        return list to map
    }

    /**
     * Cache dell'ultima lista progetti arrivata dal gateway: al primo paint la lista
     * c'è anche se la rete è lenta, e viene sostituita dalla risposta reale.
     */
    suspend fun loadProjectsCache(): List<ProjectDto> {
        val raw = ctx.chatStore.data.first()[KEY_PROJECTS_CACHE] ?: return emptyList()
        return runCatching { ApiJson.json.decodeFromString(ProjectsList.serializer(), raw).projects }
            .getOrDefault(emptyList())
    }

    suspend fun saveProjectsCache(projects: List<ProjectDto>) {
        ctx.chatStore.edit {
            it[KEY_PROJECTS_CACHE] = ApiJson.json.encodeToString(
                ProjectsList.serializer(), ProjectsList(projects = projects),
            )
        }
    }

    /** Flag one-shot: la migrazione dei progetti locali parte una volta sola. */
    suspend fun projectsMigrationDone(): Boolean = ctx.chatStore.data.first()[KEY_MIGRATED] == true

    suspend fun markProjectsMigrationDone() {
        ctx.chatStore.edit { it[KEY_MIGRATED] = true }
    }

    /** Config precompilata da `am start --es base_url ... --es token ...` (solo primo avvio). */
    suspend fun prefillIfEmpty(base: String?, token: String?): Boolean {
        if (base.isNullOrBlank() && token.isNullOrBlank()) return false
        val current = load()
        if (current.configured) return false
        save(base?.takeIf { it.isNotBlank() } ?: DEFAULT_BASE_URL, token.orEmpty())
        return true
    }

    // Nomi dei progetti locali già presentati al gateway (migrati o rifiutati):
    // la migrazione è idempotente e non ri-riscrive banner ogni refresh.
    // (KEY_MIGRATED è un'altra cosa: il flag one-shot booleano, non toccarlo.)
    private val KEY_MIGRATED_NAMES = stringSetPreferencesKey("migrated_names_v1")

    suspend fun migratedMarks(): Set<String> = runCatching {
        ctx.chatStore.data.first()[KEY_MIGRATED_NAMES] ?: emptySet<String>()
    }.getOrDefault(emptySet<String>())

    suspend fun markMigrated(name: String) {
        ctx.chatStore.edit {
            it[KEY_MIGRATED_NAMES] = (it[KEY_MIGRATED_NAMES] ?: emptySet<String>()) + name
        }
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
