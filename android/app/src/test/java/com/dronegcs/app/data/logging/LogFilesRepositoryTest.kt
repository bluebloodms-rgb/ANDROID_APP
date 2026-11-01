package com.dronegcs.app.data.logging

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * JVM tests for [LogFilesRepository]: managed-file listing (newest first,
 * crash dumps excluded), the live-file delete guard, delete-all-except-live,
 * and the tail reader. No Robolectric — the repository is pure File I/O plus
 * the tree's session id (a real [FileLogTree] is used un-planted).
 */
class LogFilesRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var dir: File
    private lateinit var tree: FileLogTree
    private lateinit var repo: LogFilesRepository

    private val sessionId = "261101-100000-abcd"

    @Before
    fun setUp() {
        dir = tmp.newFolder("logs")
        // Un-planted tree: the repository only reads its session id. (No
        // `.apply` here — inside it the RHS `sessionId` would resolve to the
        // tree's own property, shadowing the test field.)
        tree = FileLogTree(tmp.newFolder("unused"))
        tree.sessionId = sessionId
        repo = LogFilesRepository(tree, dir)
    }

    private fun file(name: String, content: String = "x", modified: Long = 0L): File =
        File(dir, name).apply {
            writeText(content)
            setLastModified(modified)
        }

    // ── Listing ──────────────────────────────────────────────────────────

    @Test
    fun `list returns managed files newest first with live flag`() = runBlocking {
        val legacy = file("gcs.log", modified = 1_000L)
        val legacyRotated = file("gcs.log.1", modified = 2_000L)
        file("crash-$sessionId-20261101.txt", modified = 3_000L) // not listed
        file("readme.txt", modified = 4_000L)                    // not listed
        val part = file("gcs-$sessionId-part1.log", modified = 5_000L)
        val live = file("gcs-$sessionId.log", modified = 6_000L)

        val list = repo.list()

        assertEquals(
            listOf(live.name, part.name, legacyRotated.name, legacy.name),
            list.map { it.name }
        )
        assertTrue("live file not flagged", list[0].isLive)
        assertFalse(list[1].isLive)
        assertFalse(list[2].isLive)
    }

    @Test
    fun `list on an empty directory returns empty`() = runBlocking {
        assertTrue(repo.list().isEmpty())
    }

    // ── Deletion ─────────────────────────────────────────────────────────

    @Test
    fun `delete removes old files but refuses the live one`() = runBlocking {
        val old = file("gcs.log", modified = 1_000L)
        val live = file("gcs-$sessionId.log", modified = 2_000L)

        assertTrue(repo.delete(LogFileInfo(file = old)))
        assertFalse(old.exists())
        // Live file refused by BOTH guards: the row flag and the fresh
        // name check (a stale listing must not unlock the writer's file).
        assertFalse(repo.delete(LogFileInfo(file = live, isLive = true)))
        assertFalse(repo.delete(LogFileInfo(file = live)))
        assertTrue("live file was deleted!", live.exists())
    }

    @Test
    fun `deleteAllExceptLive removes managed files leaves live and crashes`() = runBlocking {
        val old1 = file("gcs.log", modified = 1_000L)
        val old2 = file("gcs-$sessionId-part1.log", modified = 2_000L)
        val crash = file("crash-$sessionId-20261101.txt", modified = 3_000L)
        val junk = file("readme.txt", modified = 4_000L)
        val live = file("gcs-$sessionId.log", modified = 5_000L)

        assertEquals(2, repo.deleteAllExceptLive())

        assertFalse(old1.exists())
        assertFalse(old2.exists())
        assertTrue("live file was deleted!", live.exists())
        assertTrue("crash file was deleted!", crash.exists())
        assertTrue("unrelated file was deleted!", junk.exists())
    }

    @Test
    fun `deleteAllExceptLive on empty directory returns zero`() = runBlocking {
        assertEquals(0, repo.deleteAllExceptLive())
    }

    @Test
    fun `deleteSelected removes chosen files and skips the live one`() = runBlocking {
        val old1 = file("gcs.log", modified = 1_000L)
        val old2 = file("gcs-$sessionId-part1.log", modified = 2_000L)
        val live = file("gcs-$sessionId.log", modified = 3_000L)

        assertEquals(
            2,
            repo.deleteSelected(
                listOf(
                    LogFileInfo(file = old1),
                    LogFileInfo(file = old2),
                    LogFileInfo(file = live, isLive = true) // even if "selected"
                )
            )
        )
        assertFalse(old1.exists())
        assertFalse(old2.exists())
        assertTrue("live file was deleted!", live.exists())
    }

    // ── Tail read ────────────────────────────────────────────────────────

    @Test
    fun `readTail returns whole file when under the cap`() = runBlocking {
        val f = file("tail.log", content = "L01abcdefgh\nL02abcdefgh\n")
        val (text, truncated) = repo.readTail(f, maxBytes = 1_000)
        assertFalse(truncated)
        assertTrue(text.startsWith("L01"))
        assertTrue(text.contains("L02"))
    }

    @Test
    fun `readTail caps size and drops the partial first line`() = runBlocking {
        // 10 lines x 12 bytes = 120 bytes; tail of 50 starts mid-line 6.
        val f = file("tail.log", content = (1..10).joinToString("") { "L%02dabcdefgh\n".format(it) })
        val (tail, truncated) = repo.readTail(f, maxBytes = 50)
        assertTrue(truncated)
        assertTrue("partial line leaked: $tail", tail.startsWith("L07"))
        assertFalse("partial line leaked: $tail", tail.contains("L06"))
        assertTrue(tail.contains("L10"))
    }

    @Test
    fun `readTail on an empty file returns empty untruncated`() = runBlocking {
        val f = file("empty.log", content = "")
        val (text, truncated) = repo.readTail(f, maxBytes = 1_000)
        assertEquals("", text)
        assertFalse(truncated)
    }
}
