package com.hermes.chat

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.security.MessageDigest

/**
 * Cache locale letta-prima-di-rete: la source of truth è il gateway.
 * Mirror su file JSON (sessioni + messaggi per sessione), niente DB: la MVP
 * deve solo permettere la lettura offline di ciò che è già stato visto.
 */
class CacheStore(private val root: File) {

    @Serializable
    private data class CachedSessions(val savedAt: Long, val rows: List<SessionRow>)

    @Serializable
    private data class CachedMessages(val savedAt: Long, val rows: List<MsgRow>)

    private fun sessionsFile() = File(root, "cache/sessions.json")
    private fun messagesFile(sessionId: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(sessionId.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)
        return File(root, "cache/msg_$hash.json")
    }

    fun loadSessions(): List<SessionRow>? = runCatching {
        ApiJson.json.decodeFromString(CachedSessions.serializer(), sessionsFile().readText()).rows
    }.getOrNull()

    fun saveSessions(rows: List<SessionRow>) = runCatching {
        sessionsFile().parentFile?.mkdirs()
        sessionsFile().writeText(
            ApiJson.json.encodeToString(CachedSessions.serializer(), CachedSessions(System.currentTimeMillis(), rows))
        )
    }

    /** Sessioni in cache butte via: la lista è per-bot, non ha senso riciclarla. */
    fun clearSessions() = runCatching { sessionsFile().delete() }

    /** Cache locale intera (sessioni + messaggi): usata da "Svuota cache" nelle impostazioni. */
    fun clearAll() = runCatching { sessionsFile().parentFile?.deleteRecursively() }

    fun loadMessages(sessionId: String): List<MsgRow>? = runCatching {
        ApiJson.json.decodeFromString(CachedMessages.serializer(), messagesFile(sessionId).readText()).rows
    }.getOrNull()

    fun saveMessages(sessionId: String, rows: List<MsgRow>) = runCatching {
        messagesFile(sessionId).parentFile?.mkdirs()
        messagesFile(sessionId).writeText(
            ApiJson.json.encodeToString(CachedMessages.serializer(), CachedMessages(System.currentTimeMillis(), rows))
        )
    }
}
