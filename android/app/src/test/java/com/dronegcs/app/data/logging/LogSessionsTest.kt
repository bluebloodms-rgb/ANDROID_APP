package com.dronegcs.app.data.logging

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import timber.log.Timber
import java.io.File

/**
 * JVM tests for [LogSessions]: one log file per app OPEN (not per process —
 * the BT foreground service keeps the process alive after close, so the
 * re-entry path in MainActivity matters as much as the cold start), version
 * header stamped into every new file, previous file finished at rotation.
 */
class LogSessionsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var dir: File
    private lateinit var tree: FileLogTree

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

    private fun sessionFile(id: String) = File(dir, FileLogTree.sessionFileName(id))

    @Test
    fun `open rotates to a new timestamped file with a version header`() {
        LogSessions.open(tree)
        val id1 = tree.sessionId
        Timber.d("session one line")
        tree.flushNow()
        val f1 = sessionFile(id1)
        assertTrue(f1.exists())
        val t1 = f1.readText()
        assertTrue("header missing: $t1", t1.contains("======== DroneGCS"))
        assertTrue(t1.contains("session $id1"))

        // Second app open in the SAME process (service survived the close).
        LogSessions.open(tree)
        val id2 = tree.sessionId
        assertFalse("session id must change per open", id2 == id1)
        Timber.d("session two line")
        tree.flushNow()
        val f2 = sessionFile(id2)
        assertTrue(f2.exists())
        assertTrue(f2.readText().contains("session two line"))
        assertTrue("header missing in file 2", f2.readText().contains("======== DroneGCS"))
        // Previous file finished: the second session's line did not land there.
        assertFalse(f1.readText().contains("session two line"))
    }

    @Test
    fun `newSessionId has the date-time plus entropy shape`() {
        val id = LogSessions.newSessionId()
        assertTrue(id, Regex("""\d{6}-\d{6}-[0-9a-f]{4}""").matches(id))
    }
}
