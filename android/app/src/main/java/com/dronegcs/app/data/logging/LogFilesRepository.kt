package com.dronegcs.app.data.logging

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

/**
 * Read-only metadata for one log file on disk, as shown in the in-app manager.
 */
data class LogFileInfo(
    val file: File,
    val name: String = file.name,
    val sizeBytes: Long = file.length(),
    val lastModified: Long = file.lastModified(),
    /** True for the live session file — the UI must never offer to delete it. */
    val isLive: Boolean = false,
)

/**
 * Lists, reads and deletes on-device log files for the in-app manager
 * (control panel → LOG → FILES).
 *
 * Owner rules (2026-11-01): session logs are NEVER auto-pruned — files
 * accumulate and the only deletion paths are the per-row trash and
 * "delete all" here, both of which refuse to touch the live session file
 * (the [FileLogTree] writer holds it open for the whole process lifetime).
 * Crash dumps are not managed here; they keep their newest-5 rule on disk.
 */
class LogFilesRepository(
    private val fileTree: FileLogTree,
    private val directory: File
) {

    /** File name the tree is currently writing: `gcs-<session>.log`. */
    val liveFileName: String
        get() = FileLogTree.sessionFileName(fileTree.sessionId)

    /** The live session file (may not exist until the first line is logged). */
    val liveFile: File
        get() = File(directory, liveFileName)

    /**
     * Managed log files (session files, part chunks, legacy `gcs.log*`),
     * newest first. Empty and non-log files (crash dumps, junk) excluded;
     * null-safe on a missing directory (nothing logged yet).
     */
    suspend fun list(): List<LogFileInfo> = withContext(Dispatchers.IO) {
        (directory.listFiles() ?: emptyArray())
            .filter { it.isFile && it.length() > 0 && FileLogTree.isManagedLogFile(it.name) }
            .sortedWith(compareBy({ it.lastModified() }, { it.name }))
            .reversed()
            .map { file ->
                LogFileInfo(
                    file = file,
                    isLive = FileLogTree.isLiveSessionFile(file.name, fileTree.sessionId)
                )
            }
    }

    /**
     * Deletes [info]. The live session file is refused even if the caller
     * somehow passes it (double guard: flag + fresh name check), because
     * yanking the writer's file out from under it would lose all logging
     * until the next process start.
     */
    suspend fun delete(info: LogFileInfo): Boolean = withContext(Dispatchers.IO) {
        if (info.isLive) return@withContext false
        if (FileLogTree.isLiveSessionFile(info.name, fileTree.sessionId)) return@withContext false
        info.file.delete()
    }

    /**
     * "Delete all" — deletes every managed log file EXCEPT the live session
     * file. Returns how many files were removed.
     */
    suspend fun deleteAllExceptLive(): Int = withContext(Dispatchers.IO) {
        var deleted = 0
        (directory.listFiles() ?: emptyArray())
            .filter {
                it.isFile &&
                    it.name != liveFileName &&
                    FileLogTree.isManagedLogFile(it.name)
            }
            .forEach { if (it.delete()) deleted++ }
        deleted
    }

    /**
     * Batch delete of the checkbox-selected files ([infos]). The live session
     * file is skipped even if selected (same double guard as [delete]).
     * Returns how many files were removed.
     */
    suspend fun deleteSelected(infos: List<LogFileInfo>): Int = withContext(Dispatchers.IO) {
        var deleted = 0
        infos.forEach { info ->
            val liveNow = info.isLive ||
                FileLogTree.isLiveSessionFile(info.name, fileTree.sessionId)
            if (!liveNow && info.file.delete()) deleted++
        }
        deleted
    }

    /**
     * Read up to [maxBytes] from the END of [file] (tail view). Returns
     * (text, truncated); when truncated the first (partial) line is dropped
     * so the view never starts mid-line.
     */
    suspend fun readTail(file: File, maxBytes: Long): Pair<String, Boolean> =
        withContext(Dispatchers.IO) {
            val len = file.length()
            if (len == 0L) return@withContext "" to false
            val truncated = len > maxBytes
            RandomAccessFile(file, "r").use { raf ->
                val start = if (truncated) len - maxBytes else 0L
                raf.seek(start)
                val bytes = ByteArray((len - start).toInt())
                raf.readFully(bytes)
                var text = String(bytes, Charsets.UTF_8)
                if (truncated) {
                    val nl = text.indexOf('\n')
                    if (nl >= 0) text = text.substring(nl + 1)
                }
                text to truncated
            }
        }
}
