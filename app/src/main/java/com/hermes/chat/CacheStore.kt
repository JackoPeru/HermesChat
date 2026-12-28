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

    @Serializable
    private data class CachedModelSels(val savedAt: Long, val rows: Map<String, ModelSel>)

    // Watermark di lettura della chat continua del bot (badge non-letti del drawer):
    // chiave = id della sessione del bot (per-bot, come tutto il resto della cache).
    @Serializable
    private data class CachedReadMarks(val savedAt: Long, val rows: Map<String, ReadMark>)

    // Chip follow-up dell'ultimo turno per sessione (sopravvivono a riavvio app e
    // cambio chat; si cancellano al send o alla selezione di un chip).
    @Serializable
    private data class CachedFollowups(val savedAt: Long, val rows: Map<String, FollowupAnchor>)

    private fun cacheDir() = File(root, "cache")
    private fun sessionsFile() = File(cacheDir(), "sessions.json")
    private fun modelSelsFile() = File(cacheDir(), "modelsels.json")
    private fun readMarksFile() = File(cacheDir(), "assistant_reads.json")
    private fun followupsFile() = File(cacheDir(), "followups.json")
    private fun messagesFile(sessionId: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(sessionId.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)
        return File(cacheDir(), "msg_$hash.json")
    }

    /**
     * Potenziale della cache: la source of truth è il gateway, quindi un file che
     * non viene più riscritto non ha alcun valore. Senza potatura la cache cresce
     * per sempre (una chat al giorno per anni = migliaia di file su uno smartphone).
     */
    private val maxAgeMs = 30L * 24 * 3600_000L
    private val maxMessageFiles = 200

    /** La potatura si fa una volta per processo: non è un costo per lettura. */
    private var pruned = false

    /**
     * Butta i file della cache che non si leggono/scrivono da più di 30 giorni e,
     * se di file messaggi ne restano più di 200, i più vecchi. Idempotente e
     * difensivo: un errore sul filesystem non deve mai bloccare l'avvio.
     *
     * `nowMs` è iniettabile per i test (stessi file, "adesso" diverso).
     *
     * @return numero di file rimossi.
     */
    fun prune(nowMs: Long = System.currentTimeMillis()): Int = runCatching {
        val dir = cacheDir()
        var removed = 0
        val files = dir.listFiles()?.filter { it.isFile } ?: return@runCatching 0
        // Residui di scritture interrotte (processo ucciso tra write e move): un
        // .part più vecchio di qualche minuto non sarà mai pubblicato.
        for (orphan in files) {
            if (".part-" in orphan.name && nowMs - orphan.lastModified() > 10 * 60_000L) orphan.delete()
        }
        for (f in files) {
            // Età: le cache che possono essere riscritte da zero (la lista, i messaggi,
            // le selezioni modello). assistant_reads.json è FUORI: è un file minuscolo
            // (una riga per chat continua del bot) e perderlo significherebbe far
            // tornare "non letti" messaggi già letti mesi dopo.
            if (f.name.startsWith("msg_") || f.name == "sessions.json" || f.name == "modelsels.json") {
                if (nowMs - f.lastModified() > maxAgeMs && f.delete()) removed++
            }
        }
        // Tetto sul numero: una potatura per età non limita la crescita di una
        // cache usata ogni giorno (tutti i file sarebbero "freschi").
        val msgs = (dir.listFiles() ?: emptyArray()).filter { it.isFile && it.name.startsWith("msg_") }
        if (msgs.size > maxMessageFiles) {
            msgs.sortedBy { it.lastModified() }
                .take(msgs.size - maxMessageFiles)
                .forEach { if (it.delete()) removed++ }
        }
        removed
    }.getOrDefault(0)

    /** Lettura/scrittura atomiche: un kill a metà scrittura non lascia mai JSON
     *  troncato (il reader corrente farebbe il fallback silenzioso a mappa vuota
     *  e perdere selezioni modello e watermark "non letti" sarebbe muta). */
    private fun writeAtomic(f: java.io.File, text: String) {
        f.parentFile?.mkdirs()
        // Nome tmp UNICO: due save in concorrenza sulla stessa chiave non scrivono
        // sullo stesso file temporaneo (i chiamanti sono su Dispatchers.IO, più thread).
        val tmp = java.io.File(f.parentFile, f.name + ".part-" + System.nanoTime())
        tmp.writeText(text)
        java.nio.file.Files.move(
            tmp.toPath(), f.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
        )
    }

    fun loadSessions(): List<SessionRow>? = runCatching {
        if (!pruned) {
            pruned = true
            prune()
        }
        ApiJson.json.decodeFromString(CachedSessions.serializer(), sessionsFile().readText()).rows
    }.getOrNull()

    fun saveSessions(rows: List<SessionRow>) = runCatching {
        writeAtomic(sessionsFile(),
            ApiJson.json.encodeToString(CachedSessions.serializer(), CachedSessions(System.currentTimeMillis(), rows))
        )
    }

    /** Sessioni in cache butte via: la lista è per-bot, non ha senso riciclarla. */
    fun clearSessions() = runCatching { sessionsFile().delete() }

    /** Messaggi di UNA sessione: cancellata sul gateway, la sua cache è spazzatura. */
    fun clearMessages(sessionId: String) = runCatching { messagesFile(sessionId).delete() }

    /** Cache locale intera (sessioni + messaggi): usata da "Svuota cache" nelle impostazioni. */
    fun clearAll() = runCatching { cacheDir().deleteRecursively() }

    /**
     * Selezioni modello per-chat (model picker). Cache minuscola e riscritta a
     * ogni cambio: le selezioni vecchie di sessioni cancellate restano al più
     * poche decine di righe, la potatura per età (30 gg) le ripulisce con tutto
     * il resto.
     */
    fun loadModelSels(): Map<String, ModelSel> = runCatching {
        ApiJson.json.decodeFromString(CachedModelSels.serializer(), modelSelsFile().readText()).rows
    }.getOrDefault(emptyMap())

    fun saveModelSels(rows: Map<String, ModelSel>) = runCatching {
        writeAtomic(modelSelsFile(),
            ApiJson.json.encodeToString(CachedModelSels.serializer(),
                CachedModelSels(System.currentTimeMillis(), rows))
        )
    }

    fun loadMessages(sessionId: String): List<MsgRow>? = runCatching {
        ApiJson.json.decodeFromString(CachedMessages.serializer(), messagesFile(sessionId).readText()).rows
    }.getOrNull()

    fun saveMessages(sessionId: String, rows: List<MsgRow>) = runCatching {
        writeAtomic(messagesFile(sessionId),
            ApiJson.json.encodeToString(CachedMessages.serializer(), CachedMessages(System.currentTimeMillis(), rows))
        )
    }

    /**
     * Watermark di lettura della chat continua del bot (badge non-letti della voce
     * Assistente). Chiave = id della sessione del bot: la chat è una per profilo,
     * e su setBot l'id cambia → il watermark vecchio non viene mai usato.
     * File minuscolo (una riga per bot), sopravvive a riavvii e change di rete.
     */
    fun loadReadMarks(): Map<String, ReadMark> = runCatching {
        ApiJson.json.decodeFromString(CachedReadMarks.serializer(), readMarksFile().readText()).rows
    }.getOrDefault(emptyMap())

    /** Nessun watermark = mai letto: ReadMark vuoto (tutto ciò che si legge è nuovo). */
    fun loadReadMark(sessionId: String): ReadMark = loadReadMarks()[sessionId] ?: ReadMark()

    /** Chip follow-up salvati per la sessione (null = nessuno: chat con utente in coda o risposta nuova). */
    fun loadFollowup(sessionId: String): FollowupAnchor? = loadFollowups()[sessionId]

    private fun loadFollowups(): Map<String, FollowupAnchor> = runCatching {
        ApiJson.json.decodeFromString(CachedFollowups.serializer(), followupsFile().readText()).rows
    }.getOrDefault(emptyMap())

    fun saveFollowup(sessionId: String, anchor: FollowupAnchor) = runCatching {
        writeAtomic(followupsFile(),
            ApiJson.json.encodeToString(CachedFollowups.serializer(),
                CachedFollowups(System.currentTimeMillis(), loadFollowups() + (sessionId to anchor)))
        )
        Unit
    }

    fun clearFollowup(sessionId: String) = runCatching {
        val rows = loadFollowups()
        if (rows.containsKey(sessionId)) {
            writeAtomic(followupsFile(),
                ApiJson.json.encodeToString(CachedFollowups.serializer(),
                    CachedFollowups(System.currentTimeMillis(), rows - sessionId)))
        }
        Unit
    }

    fun saveReadMark(sessionId: String, mark: ReadMark) = runCatching {
        val rows = loadReadMarks().toMutableMap()
        rows[sessionId] = mark
        writeAtomic(readMarksFile(),
            ApiJson.json.encodeToString(
                CachedReadMarks.serializer(),
                CachedReadMarks(System.currentTimeMillis(), rows),
            )
        )
    }
}
