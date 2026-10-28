package com.dronegcs.app.ui.components.controls

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dronegcs.app.data.logging.FileLogTree
import com.dronegcs.app.ui.components.hud.ChamferShape
import java.io.File
import java.io.RandomAccessFile

/**
 * On-phone log reader — NO PC needed (the owner's requirement 2026-10-28:
 * "record log locally itself, without plugging it to any PCs").
 *
 * Opens straight from the control panel (LOG button) and shows whatever is in
 * [FileLogTree.logDirectory]: `gcs.log`, rotated `gcs.log.1..4` and
 * `crash-*.txt`, picked via a file dropdown. Newest lines render at the
 * BOTTOM (reverseLayout), so the dialog opens on the latest state. Reads are
 * tail-capped at 1 MB on Dispatchers.IO (a 4 MB file must not jank the UI)
 * and REFRESH re-reads while the link is live.
 */
@Composable
fun LogViewerDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    var selectedName by remember { mutableStateOf(FileLogTree.LOG_NAME) }
    // null = still reading; empty list = nothing to show yet.
    var lines by remember { mutableStateOf<List<String>?>(null) }
    var infoText by remember { mutableStateOf("") }
    var truncated by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }

    LaunchedEffect(refreshTick, selectedName) {
        // Directory listing + up-to-1-MB tail read happen on IO, never main.
        val (list, readFile, text, cut) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val dir = FileLogTree.logDirectory(context)
            val l = (dir.listFiles()?.filter { it.isFile && it.length() > 0 } ?: emptyList())
                .sortedWith(compareBy({ sortRank(it) }, { -it.lastModified() }))
            val f = l.firstOrNull { it.name == selectedName } ?: l.firstOrNull()
            if (f == null) Quad(l, null, "", false)
            else {
                val (t, c) = readTail(f, MAX_VIEW_BYTES)
                Quad(l, f, t, c)
            }
        }
        files = list
        val file = readFile
        if (file == null) {
            lines = emptyList()
            infoText = "no log files yet"
            truncated = false
            return@LaunchedEffect
        }
        selectedName = file.name
        truncated = cut
        infoText = "${formatSize(file.length())} file" +
            if (cut) " · showing last ${formatSize(MAX_VIEW_BYTES)}" else ""
        lines = text.split('\n').dropLastWhile { it.isEmpty() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.97f).fillMaxHeight(0.92f),
            shape = ChamferShape(10.dp),
            color = Color(0xFF0D1411),
            tonalElevation = 0.dp
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) {
                // ── Header: title + file picker ─────────────────────────
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "LOG",
                            color = Color(0xFFFFB300),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Spacer(Modifier.width(8.dp))
                        Box {
                            OutlinedButton(
                                onClick = { menuOpen = true },
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text(
                                    text = if (selectedName.length > 34)
                                        "…${selectedName.takeLast(33)}" else selectedName,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1
                                )
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                files.forEach { f ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "${f.name}  ·  ${formatSize(f.length())}",
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            selectedName = f.name
                                        }
                                    )
                                }
                            }
                        }
                    }
                    TextButton(onClick = { refreshTick++ }) {
                        Text("REFRESH", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }

                // ── Info line ───────────────────────────────────────────
                Text(
                    text = buildString {
                        append(infoText)
                        if (truncated) append("  ·  tail only")
                    },
                    color = if (truncated) Color(0xFFFFB300) else Color(0xFF8FA0B0),
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace
                )

                // ── Log lines: newest at the BOTTOM ─────────────────────
                val currentLines = lines
                when {
                    currentLines == null -> Text(
                        text = "Reading…",
                        color = Color(0xFF8FA0B0),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 16.dp)
                    )
                    currentLines.isEmpty() -> Text(
                        text = "Log is empty — it fills in while the app runs.",
                        color = Color(0xFF8FA0B0),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 16.dp)
                    )
                    else -> LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp),
                        reverseLayout = true
                    ) {
                        items(currentLines.size) { i ->
                            // reverseLayout: index 0 = LAST line, drawn at the
                            // bottom — the dialog opens on the newest entry.
                            Text(
                                text = currentLines[currentLines.size - 1 - i],
                                color = Color(0xFFD8FFE9),
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }

                // ── Actions ─────────────────────────────────────────────
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) { Text("CLOSE") }
                }
            }
        }
    }
}

/** gcs.log first, rotated next, crash dumps last (each group newest-first). */
private fun sortRank(f: File): Int = when {
    f.name == FileLogTree.LOG_NAME -> 0
    f.name.startsWith("${FileLogTree.LOG_NAME}.") -> 1
    else -> 2
}

/** Deconstructed Pair-of-4 for the IO read result. */
private data class Quad(val files: List<File>, val file: File?, val text: String, val cut: Boolean)

/**
 * Read up to [maxBytes] from the END of [file] (tail view). Returns
 * (text, truncated); when truncated the first (partial) line is dropped so
 * the view never starts mid-line.
 */
private fun readTail(file: File, maxBytes: Long): Pair<String, Boolean> {
    val len = file.length()
    if (len == 0L) return "" to false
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
        return text to truncated
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

/** Tail cap: ~20-30 min of dense flight logging; keeps the dialog snappy. */
private const val MAX_VIEW_BYTES = 1L * 1024 * 1024
