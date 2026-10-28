package com.dronegcs.app.data.bluetooth

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the MK15 incident of 2026-10-28 13:33:17: a
 * `Broken pipe` on the first write must not kill TX for the rest of the
 * process (the old loop `break`-ed), and a write that blocks forever on a
 * wedged radio must raise the stall signal instead of hanging silently.
 */
class SppWriteWorkerTest {

    @Test
    fun `write error is reported but the worker keeps consuming`() {
        val scope = CoroutineScope(Dispatchers.IO)
        try {
            val outgoing = Channel<ByteArray>(Channel.UNLIMITED)
            val connected = AtomicBoolean(true)
            val written = CopyOnWriteArrayList<Int>()
            val errors = CopyOnWriteArrayList<Exception>()
            val errorSeen = CountDownLatch(1)
            val secondWritten = CountDownLatch(1)
            val skipSeen = CountDownLatch(1)
            val failFirst = AtomicBoolean(true)

            val worker = SppWriteWorker(
                outgoing = outgoing,
                isConnected = {
                    val c = connected.get()
                    if (!c) skipSeen.countDown()
                    c
                },
                write = { bytes ->
                    if (failFirst.getAndSet(false)) throw IOException("boom")
                    written.add(bytes[0].toInt())
                    if (bytes[0].toInt() == 2) secondWritten.countDown()
                },
                onWriteError = { errors.add(it); errorSeen.countDown() },
                onStalled = {},
                stallLimitMs = 60_000,
                stallCheckMs = 5_000,
                clock = { 0L },
                scope = scope,
            )

            outgoing.trySend(byteArrayOf(1))
            assertTrue("first write error observed", errorSeen.await(2, TimeUnit.SECONDS))
            assertEquals(1, errors.size)

            // Simulate the disconnect/reconnect cycle that error triggers:
            // a frame sent while disconnected must be parked/dropped, and the
            // very next frame after reconnect must still reach the wire.
            connected.set(false)
            outgoing.trySend(byteArrayOf(9))
            // Deterministic: the worker consulted isConnected() for frame 9
            // and got false — it has been dropped, not queued for later.
            assertTrue("frame 9 was checked against the disconnected state", skipSeen.await(2, TimeUnit.SECONDS))
            connected.set(true)
            outgoing.trySend(byteArrayOf(2))

            assertTrue(
                "post-reconnect frame was written — worker survived the error",
                secondWritten.await(2, TimeUnit.SECONDS),
            )
            assertTrue("worker job still alive", worker.job.isActive)
            assertFalse("frame parked while disconnected was never written", written.contains(9))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a write blocking past the limit fires the stall handler exactly once`() {
        val scope = CoroutineScope(Dispatchers.IO)
        try {
            val outgoing = Channel<ByteArray>(Channel.UNLIMITED)
            val clock = AtomicLong(1_000)
            val writeEntered = CountDownLatch(1)
            val releaseWrite = CountDownLatch(1)
            val stalled = CountDownLatch(1)
            val stallCount = AtomicInteger(0)

            SppWriteWorker(
                outgoing = outgoing,
                isConnected = { true },
                write = { writeEntered.countDown(); releaseWrite.await() },
                onWriteError = {},
                onStalled = { stallCount.incrementAndGet(); stalled.countDown() },
                stallLimitMs = 100,
                stallCheckMs = 10,
                clock = { clock.get() },
                scope = scope,
            )

            outgoing.trySend(byteArrayOf(1))
            assertTrue(writeEntered.await(2, TimeUnit.SECONDS))
            // The blocked write started at t=1000; jump past the 100 ms limit.
            clock.set(1_000 + 500)
            assertTrue("stall handler fired", stalled.await(2, TimeUnit.SECONDS))

            // Several more watchdog ticks pass while the write is still stuck —
            // the signal must not re-fire every tick.
            Thread.sleep(150)
            assertEquals(1, stallCount.get())

            releaseWrite.countDown()
        } finally {
            scope.cancel()
        }
    }
}
