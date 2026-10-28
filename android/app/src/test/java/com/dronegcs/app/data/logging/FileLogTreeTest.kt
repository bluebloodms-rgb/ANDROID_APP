package com.dronegcs.app.data.logging

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import timber.log.Timber
import java.io.File

/**
 * JVM tests for [FileLogTree]: format, DEBUG+ filtering, redaction, rotation,
 * ring buffer, flush-on-WARN, and crash dumps. No Robolectric — the tree is
 * pure File I/O (android.os.Build fields resolve to null on the mockable jar,
 * which only affects crash-file header text, not these assertions).
 */
class FileLogTreeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var dir: File
    private lateinit var tree: FileLogTree

    private val logFile get() = File(dir, FileLogTree.LOG_NAME)

    @Before
    fun setUp() {
        Timber.uprootAll()
        dir = tmp.newFolder("logs")
        tree = FileLogTree(dir)
        Timber.plant(tree)
    }

    @After
    fun tearDown() {
        Timber.uprootAll()
        tree.close()
    }

    private fun readLog(): String {
        tree.flushNow()
        return if (logFile.exists()) logFile.readText() else ""
    }

    // ── Format ───────────────────────────────────────────────────────────

    @Test
    fun `writes timestamped level tag line`() {
        Timber.d("link up")
        val text = readLog()
        assertTrue(text, text.contains(" D/"))
        assertTrue(text, text.contains(": link up"))
        assertTrue(
            "timestamp format: $text",
            Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3} D/""").containsMatchIn(text)
        )
        // main thread is the only one without a bracket suffix
        assertFalse(text, text.contains("[main]"))
    }

    // ── Level policy ─────────────────────────────────────────────────────

    @Test
    fun `verbose is filtered debug is kept`() {
        Timber.v("per-frame noise")
        Timber.d("kept line")
        val text = readLog()
        assertFalse("verbose leaked into file: $text", text.contains("per-frame noise"))
        assertTrue(text, text.contains("kept line"))
    }

    // ── Redaction ────────────────────────────────────────────────────────

    @Test
    fun `mac address is redacted keeping last two octets`() {
        Timber.d("radio 41:42:D4:2A:27:94 connected")
        val text = readLog()
        assertFalse("raw MAC leaked: $text", text.contains("41:42:D4"))
        assertTrue(text, text.contains("**:**:**:**:27:94"))
    }

    @Test
    fun `rtsp credentials are redacted`() {
        Timber.d("Starting RTSP stream: rtsp://admin:secret@192.168.1.10:554/stream")
        val text = readLog()
        assertFalse("password leaked: $text", text.contains("admin:secret"))
        assertTrue(text, text.contains("rtsp://***:***@192.168.1.10:554/stream"))
    }

    @Test
    fun `redact keeps plain mac-less text untouched`() {
        assertEquals("no ids here", tree.redact("no ids here"))
    }

    // ── Rotation ─────────────────────────────────────────────────────────

    @Test
    fun `rotates when file exceeds cap and keeps newest lines`() {
        val small = FileLogTree(dir, maxFileBytes = 200, maxRotated = 2)
        Timber.uprootAll()
        Timber.plant(small)
        try {
            repeat(20) { i -> Timber.d("line-$i") }
            small.flushNow()
            // After rotation the current file holds the newest lines and at
            // least one rotated file exists holding older ones.
            val rotated = File(dir, "${FileLogTree.LOG_NAME}.1")
            assertTrue("rotated file missing", rotated.exists())
            assertTrue(
                "newest line lost",
                logFile.readText().contains("line-19")
            )
        } finally {
            Timber.uprootAll()
            small.close()
            Timber.plant(tree)
        }
    }

    // ── Ring buffer + crash dump ─────────────────────────────────────────

    @Test
    fun `ring snapshot holds recent lines in order`() {
        Timber.d("alpha")
        Timber.d("beta")
        val snap = tree.ringSnapshot()
        assertEquals(2, snap.size)
        assertTrue(snap[0].endsWith("alpha"))
        assertTrue(snap[1].endsWith("beta"))
    }

    @Test
    fun `ring evicts oldest beyond capacity`() {
        val tiny = FileLogTree(dir, ringCapacity = 3)
        Timber.uprootAll()
        Timber.plant(tiny)
        try {
            repeat(5) { i -> Timber.d("r$i") }
            val snap = tiny.ringSnapshot()
            assertEquals(3, snap.size)
            assertTrue(snap.last().endsWith("r4"))
            assertFalse(tiny.ringSnapshot().any { it.endsWith("r0") })
        } finally {
            Timber.uprootAll()
            tiny.close()
            Timber.plant(tree)
        }
    }

    @Test
    fun `dumpCrash writes stack and ring context`() {
        Timber.d("context line")
        val crash = tree.dumpCrash(RuntimeException("boom"), "test-thread")
        assertTrue(crash.name.startsWith("crash-"))
        assertTrue(crash.name.endsWith(".txt"))
        val text = crash.readText()
        assertTrue(text, text.contains("java.lang.RuntimeException: boom"))
        assertTrue(text, text.contains("context line"))
        assertTrue(text, text.contains("test-thread"))
    }

    @Test
    fun `dumpCrash keeps only the newest five crash files`() {
        repeat(7) { i -> tree.dumpCrash(RuntimeException("crash$i"), "t") }
        val crashes = dir.listFiles { f -> f.name.startsWith("crash-") }!!
        assertEquals(FileLogTree.MAX_CRASH_FILES, crashes.size)
    }

    // ── Flush policy ─────────────────────────────────────────────────────

    @Test
    fun `warn lines are flushed immediately`() {
        Timber.w("warning visible at once")
        // NO flushNow() — WARN must already be on disk.
        val text = if (logFile.exists()) logFile.readText() else ""
        assertTrue("WARN not flushed: $text", text.contains("warning visible at once"))
    }

    @Test
    fun `flushNow persists buffered debug lines`() {
        Timber.d("buffered debug")
        tree.flushNow()
        assertTrue(logFile.readText().contains("buffered debug"))
    }

    // ── Multi-line / throwable ───────────────────────────────────────────

    @Test
    fun `throwable lines are appended indented`() {
        Timber.e(RuntimeException("kaput"), "FATAL TEST")
        val text = readLog()
        assertTrue(text, text.contains("FATAL TEST"))
        assertTrue(text, text.contains("java.lang.RuntimeException: kaput"))
        // continuation lines are indented (tabs flattened) so the file stays
        // grep-able line-by-line
        assertTrue(text, text.contains("\n    "))
        assertTrue(text, text.contains("at com.dronegcs"))
    }
}
