package com.dronegcs.app.data.bluetooth

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A single write may block this long before the link is declared wedged. */
const val WRITE_STALL_LIMIT_MS = 5_000L

/** Watchdog sampling interval for stalled writes. */
const val WRITE_STALL_CHECK_MS = 1_000L

/**
 * The single SPP write worker plus its stall watchdog (HANDOFF §9a: exactly
 * one worker, started once, outliving disconnects).
 *
 * The loop deliberately never exits on write errors: a failed frame goes to
 * [onWriteError] (which publishes Disconnected so auto-reconnect fires) and
 * the loop keeps consuming — dropping frames while [isConnected] is false and
 * resuming on the next connection. The previous implementation `break`-ed out
 * of the loop on the first IOException, permanently killing TX for the rest
 * of the process while RX/state still looked alive (MK15 incident
 * 2026-10-28 13:33:17: `Broken pipe`, then 24 min of dead sends).
 *
 * [onStalled] fires once when a single write has been blocking past
 * [stallLimitMs]: a wedged radio accepts the socket but never drains it
 * (RX alive, TX dead). The caller closes the socket, which turns the blocked
 * write into an IOException and feeds the normal disconnect/reconnect path.
 *
 * [clock] is injectable for tests; the default is Android's elapsed realtime.
 * Idle is marked as [IDLE] so a fake clock may start at 0.
 */
class SppWriteWorker(
    private val outgoing: ReceiveChannel<ByteArray>,
    private val isConnected: () -> Boolean,
    private val write: (ByteArray) -> Unit,
    private val onWriteError: (Exception) -> Unit,
    private val onStalled: () -> Unit,
    private val stallLimitMs: Long = WRITE_STALL_LIMIT_MS,
    private val stallCheckMs: Long = WRITE_STALL_CHECK_MS,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    scope: CoroutineScope,
) {
    private val writeStartedMs = AtomicLong(IDLE)

    /** The consumer job; never cancelled while the service lives (§9a). */
    val job: Job = scope.launch { consume() }

    private val watchdogJob: Job = scope.launch { watch() }

    private suspend fun consume() {
        for (bytes in outgoing) {
            if (!isConnected()) continue
            writeStartedMs.set(clock())
            try {
                write(bytes)
            } catch (e: Exception) {
                onWriteError(e)
            } finally {
                writeStartedMs.set(IDLE)
            }
        }
    }

    private suspend fun watch() {
        // delay() is cancellable: scope cancellation ends the loop.
        while (true) {
            delay(stallCheckMs)
            // Consume the signal so a still-blocked write cannot re-fire every
            // tick; the finally-block in consume() clears it again anyway.
            val started = writeStartedMs.getAndSet(IDLE)
            if (started != IDLE && clock() - started > stallLimitMs) onStalled()
        }
    }

    companion object {
        private const val IDLE = -1L
    }
}
