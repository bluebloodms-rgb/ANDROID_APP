package com.dronegcs.app.data.logging

import android.os.Build
import timber.log.Timber
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Timber tree that appends clean, human-readable lines to a local log file so
 * problems can be diagnosed AFTER the fact (adb pull, no app UI involved).
 *
 * Design (HANDOFF §"On-device log files"):
 *  - Location: `getExternalFilesDir("logs")` (fallback `filesDir/logs`) →
 *    `gcs.log` + rotated `gcs.log.1` .. `gcs.log.4`, 4 MB each = 20 MB cap.
 *  - Format: `2026-10-27 16:12:03.123 D/Tag[thread]: message` — logcat-like so
 *    existing grep recipes keep working. Thread name shown only off-main.
 *  - Level: DEBUG+ only. `Timber.v` per-frame lines (15-65/s) stay logcat-only.
 *  - Redaction (file ONLY — logcat stays raw for live debugging): BT MAC
 *    (last 2 octets kept for radio identification) and RTSP `user:pass@`.
 *  - Writes are synchronized (BT reader + main + RTSP threads all log) and
 *    flushed after every line — line rates are ≤~10/s so a flush syscall per
 *    line is free, and it eliminates the "last lines stuck in buffer when the
 *    link goes idle" problem entirely. [flushNow] exists for the crash path.
 *  - Keeps a ring of the last [ringCapacity] formatted lines in memory so
 *    [dumpCrash] can attach log context to `crash-*.txt`.
 *
 * Level policy lives HERE, not at call sites: the same `Timber.d(...)` lines
 * reach logcat (debug, DebugTree) and this file (debug AND release).
 */
class FileLogTree(
    private val directory: File,
    private val maxFileBytes: Long = 4L * 1024 * 1024,
    private val maxRotated: Int = 4,
    private val ringCapacity: Int = 200
) : Timber.Tree() {

    /** Current session id (set by the Application before the first write). */
    @Volatile
    var sessionId: String = "nosession"

    private val lock = Any()
    private var writer: BufferedWriter? = null
    private var currentBytes: Long = 0
    private val ring = ArrayDeque<String>(ringCapacity)

    // Android log priorities as plain ints — android.util.Log would break JVM
    // unit tests ("method not mocked"); values match android.util.Log.*
    private val debug = 3
    private val warn = 5

    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    // ── Redaction ────────────────────────────────────────────────────────
    private val macRegex = Regex("""\b(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\b""")
    private val rtspCredRegex = Regex("""(://)[^/@\s]+:[^@\s]+@""")

    /** File-only scrub: mask MAC to `**:**:**:**:27:94`, strip RTSP passwords. */
    internal fun redact(text: String): String =
        rtspCredRegex.replace(macRegex.replace(text) { m ->
            val parts = m.value.split(":")
            "**:**:**:**:${parts[4]}:${parts[5]}"
        }, "$1***:***@")

    // ── Timber hooks ─────────────────────────────────────────────────────

    /** DEBUG+ only — verbose per-frame lines never reach the file. */
    override fun isLoggable(tag: String?, priority: Int): Boolean = priority >= debug

    /**
     * Timber 5's base Tree never computes a class tag (only DebugTree does via
     * its private createStackElementTag), so derive it here: first stack frame
     * outside timber internals and this tree — same idea as DebugTree.
     */
    private fun callerTag(): String {
        val stack = Throwable().stackTrace
        val self = FileLogTree::class.java.name
        for (element in stack) {
            val cls = element.className
            if (cls.startsWith("timber.") || cls == self) continue
            return cls.substringAfterLast('.')
        }
        return "App"
    }

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        val now = System.currentTimeMillis()
        val level = when {
            priority >= 6 -> "E"
            priority == warn -> "W"
            priority == debug -> "D"
            else -> "I"
        }
        // One lock for format+ring+write: timestamps and file order must not
        // interleave across the BT-reader / main / RTSP threads.
        synchronized(lock) {
            val stamp = timeFormat.format(Date(now))
            val thread = Thread.currentThread().name
            val body = if (t != null) {
                if (message.isEmpty()) t.stackTraceToString()
                else "$message\n${t.stackTraceToString()}"
            } else message
            // Stack traces use tabs; flatten them, then indent continuation
            // lines 4 spaces so the file stays grep-able line-by-line.
            val text = redact(body).replace("\t", "  ").replace("\n", "\n    ")
            val threadSuffix = if (thread == "main") "" else "[$thread]"
            val line = "$stamp $level/${tag ?: callerTag()}$threadSuffix: $text"

            ringAdd(line)
            // First ensureWriter() opens (or reopens) the base file so
            // currentBytes reflects its on-disk size — needed when a new
            // process appends to an existing full file.
            ensureWriter()
            val bytes = line.length + 1
            // Rotate BEFORE the write when this line would push the current
            // file past the cap — so gcs.log always holds the newest lines
            // and never exceeds maxFileBytes by more than one line.
            if (currentBytes > 0 && currentBytes + bytes > maxFileBytes) {
                closeWriterLocked()
                rotateLocked()
            }
            val w = ensureWriter()
            w.write(line)
            w.write('\n'.code)
            currentBytes += bytes
            flushLocked()
        }
    }

    /** Force buffered lines to disk (crash handler, before pulling logs). */
    fun flushNow() {
        synchronized(lock) { flushLocked() }
    }

    /** Snapshot of the last [ringCapacity] lines (crash context). */
    fun ringSnapshot(): List<String> = synchronized(lock) { ring.toList() }

    /**
     * Write `crash-<session>-<ts>.txt` next to `gcs.log`: stack trace + the
     * recent-log ring. Keeps the newest [maxCrashFiles] files.
     */
    fun dumpCrash(throwable: Throwable, threadName: String): File {
        synchronized(lock) {
            flushLocked()
            val ringTail = ring.joinToString("\n")
            val stamp = timeFormat.format(Date())
            pruneCrashFilesLocked()
            val file = File(directory, "crash-$sessionId-$stamp.txt".replace(":", ""))
            file.writeText(
                "DroneGCS crash | session $sessionId | thread $threadName | $stamp\n" +
                    "device ${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE}\n\n" +
                    throwable.stackTraceToString() + "\n" +
                    "==== last $ringCapacity log lines ====\n$ringTail\n"
            )
            return file
        }
    }

    /** Close the writer so `adb pull` sees flushed data; safe to call anytime. */
    fun close() {
        synchronized(lock) { closeWriterLocked() }
    }

    // ── Internals (always called under [lock]) ───────────────────────────

    private fun ringAdd(line: String) {
        if (ring.size >= ringCapacity) ring.removeFirst()
        ring.addLast(line)
    }

    private fun ensureWriter(): BufferedWriter {
        writer?.let { return it }
        if (!directory.exists()) directory.mkdirs()
        val file = File(directory, LOG_NAME)
        currentBytes = file.length()
        val w = BufferedWriter(FileWriter(file, true))
        writer = w
        return w
    }

    private fun flushLocked() {
        try {
            writer?.flush()
        } catch (_: Exception) {
            // A failed flush must never take the app down; drop the writer so
            // the next line reopens cleanly.
            closeWriterLocked()
        }
    }

    private fun closeWriterLocked() {
        try {
            writer?.flush()
            writer?.close()
        } catch (_: Exception) {
            // see flushLocked
        }
        writer = null
    }

    private fun rotateLocked() {
        // gcs.log.3 -> gcs.log.4 ... gcs.log -> gcs.log.1, oldest deleted.
        for (i in maxRotated downTo 1) {
            val from = File(directory, "$LOG_NAME.$i")
            val to = File(directory, "$LOG_NAME.${i + 1}")
            if (i == maxRotated) {
                from.delete()
            } else if (from.exists()) {
                from.renameTo(to)
            }
        }
        val base = File(directory, LOG_NAME)
        if (base.exists()) base.renameTo(File(directory, "$LOG_NAME.1"))
        currentBytes = 0
    }

    private fun pruneCrashFilesLocked() {
        val crashes = directory.listFiles { f -> f.name.startsWith("crash-") && f.name.endsWith(".txt") }
            ?: return
        if (crashes.size < MAX_CRASH_FILES) return
        // lastModified alone is not deterministic: crash files created in the
        // same millisecond sort in filesystem order, which once flipped which
        // files counted as "newest" (unit-test flake). File names embed a
        // timestamp with second precision — stable tie-break.
        crashes.sortedWith(compareBy({ it.lastModified() }, { it.name }))
            .take(crashes.size - MAX_CRASH_FILES + 1)
            .forEach { it.delete() }
    }

    companion object {
        const val LOG_NAME = "gcs.log"
        const val MAX_CRASH_FILES = 5

        /** Single source of truth for where logs live (plant + in-app viewer). */
        fun logDirectory(context: android.content.Context): File =
            context.getExternalFilesDir("logs") ?: File(context.filesDir, "logs")
    }
}
