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
 * JVM tests for [LogSessions]: one log file per app OPEN (not per process —
 * the BT foreground service keeps the process alive after close, so the
 * re-entry path in MainActivity matters as much as the cold start), version
 * header stamped into every new file, previous file finished at rotation,
 * and the cold-start dedupe (Application + launcher Activity must not
 * produce two files for one launch).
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

    private fun sessionFiles(): List<String> =
        dir.listFiles()!!.map { it.name }.sorted()

    @Test
    fun `cold start rotates once - process start plus launcher create is one file`() {
        LogSessions.onProcessStart(tree)
        val id1 = tree.sessionId
        // Launcher Activity's fresh onCreate of the SAME launch must not
        // rotate a second time.
        LogSessions.onMainActivityCreate(tree, isFreshLaunch = true)
        assertEquals(id1, tree.sessionId)
        assertEquals(1, sessionFiles().size)
    }

    @Test
    fun `re-entry into an alive process rotates to a second file`() {
        LogSessions.onProcessStart(tree)
        LogSessions.onMainActivityCreate(tree, isFreshLaunch = true) // consumed
        val id1 = tree.sessionId
        Timber.d("session one line")
        tree.flushNow()
        val f1 = File(dir, FileLogTree.sessionFileName(id1))
        val len1 = f1.readText().length

        // App closed (process alive), then opened again.
        LogSessions.onMainActivityCreate(tree, isFreshLaunch = true)
        val id2 = tree.sessionId
        assertFalse(id2 == id1)
        Timber.d("session two line")
        tree.flushNow()
        val f2 = File(dir, FileLogTree.sessionFileName(id2))
        assertTrue(f2.exists())
        assertTrue(f2.readText().contains("session two line"))
        assertTrue("header missing in file 2", f2.readText().contains("======== DroneGCS"))
        // Previous file finished: it stopped growing at the rotation.
        assertEquals(len1, f1.readText().length)
        assertFalse(f1.readText().contains("session two line"))
    }

    @Test
    fun `configuration recreation never rotates`() {
        LogSessions.onProcessStart(tree)
        LogSessions.onMainActivityCreate(tree, isFreshLaunch = true) // consumed
        val id1 = tree.sessionId
        // uiMode/orientation recreation: savedInstanceState != null.
        LogSessions.onMainActivityCreate(tree, isFreshLaunch = false)
        assertEquals(id1, tree.sessionId)
        assertEquals(1, sessionFiles().size)
    }

    @Test
    fun `suppress window is one-shot - a later fresh open rotates again`() {
        LogSessions.onProcessStart(tree)
        LogSessions.onMainActivityCreate(tree, isFreshLaunch = true)
        val id1 = tree.sessionId
        LogSessions.onMainActivityCreate(tree, isFreshLaunch = true)
        val id2 = tree.sessionId
        assertFalse(id2 == id1)
    }

    @Test
    fun `header carries the build and session stamps`() {
        LogSessions.onProcessStart(tree)
        tree.flushNow()
        val text = File(dir, FileLogTree.sessionFileName(tree.sessionId)).readText()
        assertTrue(text, text.contains("======== DroneGCS"))
        assertTrue(text, text.contains("session ${tree.sessionId} ========"))
    }

    @Test
    fun `newSessionId has the date-time plus entropy shape`() {
        val id = LogSessions.newSessionId()
        assertTrue(id, Regex("""\d{6}-\d{6}-[0-9a-f]{4}""").matches(id))
    }
}
