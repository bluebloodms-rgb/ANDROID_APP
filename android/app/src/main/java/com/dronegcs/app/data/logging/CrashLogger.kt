package com.dronegcs.app.data.logging

import timber.log.Timber

/**
 * Uncaught-exception handler: makes a crash reviewable LATER without a UI.
 *
 * On a fatal exception it:
 *  1. logs the throwable through Timber (lands in `gcs.log` + logcat),
 *  2. flushes [FileLogTree] so buffered lines hit disk,
 *  3. writes `crash-<session>-<ts>.txt` (stack + last-200-lines ring) via
 *     [FileLogTree.dumpCrash] — kept even after `gcs.log` rotates away,
 *  4. delegates to the previous handler so the system crash dialog / process
 *     death behave exactly as before.
 *
 * Installed once from `DroneGCSApplication.onCreate`. Any failure inside the
 * handler is swallowed — a broken logger must never mask the original crash.
 */
object CrashLogger {

    fun install(fileTree: FileLogTree) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                Timber.e(throwable, "FATAL UNCAUGHT in thread ${thread.name}")
                fileTree.dumpCrash(throwable, thread.name)
            } catch (_: Throwable) {
                // Never replace the original crash with a logging failure.
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }
}
