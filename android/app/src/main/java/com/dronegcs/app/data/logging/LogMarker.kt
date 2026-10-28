package com.dronegcs.app.data.logging

import timber.log.Timber
import java.util.concurrent.atomic.AtomicInteger

/**
 * One-tap manual bookmark: writes `=== MARK #n (manual) ===` into the log so
 * a long file can be jumped straight to the moment a problem was noticed.
 * Numbered per process; lands in `gcs.log` AND logcat (both trees).
 */
object LogMarker {

    private val count = AtomicInteger(0)

    /** Increments the per-process counter and writes the mark; returns the number. */
    fun mark(): Int {
        val n = count.incrementAndGet()
        Timber.i("=== MARK #%d (manual) ===", n)
        return n
    }
}
