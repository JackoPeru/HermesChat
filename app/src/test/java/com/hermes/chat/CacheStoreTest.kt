package com.hermes.chat

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** F: la cache file deve poter essere buttata per sessione e non crescere per sempre. */
class CacheStoreTest {

    private val dayMs = 24L * 3600_000L

    private fun tmpRoot(): File = kotlin.io.path.createTempDirectory("hc-cache").toFile()

    private fun row(id: Long) = MsgRow(id = id, role = "user", content = JsonPrimitive("ciao $id"))

    @Test
    fun `clearMessages drops only that session's cache`() {
        val store = CacheStore(tmpRoot())
        store.saveMessages("s1", listOf(row(1)))
        store.saveMessages("s2", listOf(row(2)))
        assertEquals(1, store.loadMessages("s1")?.size)
        store.clearMessages("s1")
        assertNull(store.loadMessages("s1"))
        assertEquals(1, store.loadMessages("s2")?.size)
    }

    @Test
    fun `prune deletes cache files older than 30 days and keeps fresh ones`() {
        val root = tmpRoot()
        val store = CacheStore(root)
        store.saveMessages("vecchia", listOf(row(1)))
        store.saveMessages("fresca", listOf(row(2)))
        store.saveSessions(listOf(SessionRow(id = "s", title = "t", started_at = 1.0, message_count = 1)))
        val dir = File(root, "cache")
        val now = System.currentTimeMillis()
        // Un file scritto 31 giorni fa (mtime), e il resto appena scritto.
        dir.listFiles()!!.filter { it.name.startsWith("msg_") }.first().setLastModified(now - 31 * dayMs)
        val removed = store.prune(now)
        assertTrue("atteso almeno un file rimosso", removed >= 1)
        assertEquals(1, dir.listFiles()!!.count { it.name.startsWith("msg_") })
        assertEquals(1, store.loadSessions()?.size ?: 0)
    }

    @Test
    fun `prune deletes a stale sessions file too`() {
        val root = tmpRoot()
        val store = CacheStore(root)
        store.saveSessions(listOf(SessionRow(id = "s", title = "t", started_at = 1.0, message_count = 1)))
        File(root, "cache/sessions.json").setLastModified(System.currentTimeMillis() - 40 * dayMs)
        assertEquals(1, store.prune())
        assertFalse(File(root, "cache/sessions.json").exists())
    }

    @Test
    fun `prune caps message files at 200, dropping the oldest`() {
        val root = tmpRoot()
        val dir = File(root, "cache").apply { mkdirs() }
        val now = System.currentTimeMillis()
        // 210 file "freschi" (tutti sotto il limite di età): deve valere il tetto.
        for (i in 0 until 210) {
            val f = File(dir, "msg_%03d.json".format(i))
            f.writeText("{}")
            f.setLastModified(now - (210 - i) * 1000L)
        }
        val removed = CacheStore(root).prune(now)
        assertEquals(10, removed)
        val left = dir.listFiles()!!.map { it.name }.toSet()
        assertEquals(200, left.size)
        assertFalse("i più vecchi dovevano essere i primi a sparire", left.contains("msg_000.json"))
        assertTrue(left.contains("msg_209.json"))
    }

    @Test
    fun `loadSessions prunes once and still returns the cached list`() {
        val root = tmpRoot()
        val store = CacheStore(root)
        val rows = listOf(SessionRow(id = "s", title = "t", started_at = 1.0, message_count = 1))
        store.saveSessions(rows)
        assertEquals(rows, store.loadSessions())
        assertEquals(rows, store.loadSessions())
    }
}
