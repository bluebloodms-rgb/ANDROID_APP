package com.dronegcs.app.ui.components.controls

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dronegcs.app.data.logging.LogFileInfo
import com.dronegcs.app.ui.components.hud.ChamferShape
import com.dronegcs.app.viewmodel.LogFilesViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * On-phone log reader AND manager — NO PC needed (the owner's requirement
 * 2026-10-28: "record log locally itself, without plugging it to any PCs").
 *
 * Opens straight from the control panel (LOG button), two tabs:
 *  - LIVE: tail of the current session's live file (`gcs-<session>.log`).
 *    Newest lines render at the BOTTOM (reverseLayout) so the dialog opens on
 *    the latest state; REFRESH re-reads while the link is live.
 *  - FILES: the in-app log manager — every managed log file on disk (session
 *    files, their `-partN` overflow chunks, and legacy `gcs.log`/`gcs.log.N`
 *    from pre-1.3.0 builds; crash dumps are NOT listed). Rows show name,
 *    size and modified time, and carry a CHECKBOX — select any set of files
 *    and "DELETE SELECTED (k)" removes them behind one confirm dialog; with
 *    nothing selected the button reads "DELETE ALL (n)" (everything except
 *    the live file). Tap a file name to view its tail; the per-row trash is
 *    kept for quick single deletes. The live session row is tagged LIVE,
 *    its checkbox is disabled and it has NO trash — the writer holds that
 *    file open, and LogFilesRepository re-checks the name on every delete.
 *
 * There is NO auto-prune (owner decision 2026-11-01): files accumulate and
 * are only removed here, by hand. Reads are tail-capped at 1 MB on
 * Dispatchers.IO (a 4 MB file must not jank the UI).
 */
@Composable
fun LogViewerDialog(onDismiss: () -> Unit) {
    val vm: LogFilesViewModel = hiltViewModel()
    var tab by remember { mutableStateOf(LogTab.LIVE) }
    var refreshTick by remember { mutableIntStateOf(0) }
    // FILES tab: file currently being tailed; null = show the list.
    var viewing by remember { mutableStateOf<LogFileInfo?>(null) }
    // FILES tab: names ticked for batch delete (live rows can never be added).
    var selected by remember { mutableStateOf(setOf<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    // null = still reading; empty list = nothing to show yet.
    var lines by remember { mutableStateOf<List<String>?>(null) }
    var infoText by remember { mutableStateOf("") }
    var truncated by remember { mutableStateOf(false) }

    // Directory listing happens whenever the FILES tab is shown or refreshed.
    LaunchedEffect(tab, refreshTick) {
        if (tab == LogTab.FILES) vm.refresh()
    }

    // Tail read: LIVE tab → the live session file; FILES tab → the file
    // being viewed. All I/O inside the repository (Dispatchers.IO).
    val tailTarget: java.io.File? =
        if (tab == LogTab.LIVE) vm.liveFile else viewing?.file
    LaunchedEffect(tab, viewing, refreshTick) {
        val f = tailTarget
        if (f == null) {
            lines = null
            infoText = ""
            truncated = false
            return@LaunchedEffect
        }
        val (text, cut) = vm.readTail(f, MAX_VIEW_BYTES)
        truncated = cut
        infoText = "${formatSize(f.length())} file" +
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
                // ── Header: title + LIVE/FILES toggle + back + REFRESH ──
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
                        LogTab.entries.forEach { t ->
                            TextButton(
                                onClick = {
                                    tab = t
                                    if (t == LogTab.LIVE) {
                                        viewing = null
                                        selected = emptySet()
                                    }
                                },
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text(
                                    text = t.label,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (tab == t) Color(0xFFFFB300) else Color(0xFF8FA0B0)
                                )
                            }
                        }
                        if (tab == LogTab.FILES && viewing != null) {
                            TextButton(
                                onClick = { viewing = null },
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text(
                                    text = "← FILES",
                                    fontSize = 10.sp,
                                    color = Color(0xFF8FA0B0)
                                )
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
                    fontFamily = FontFamily.Monospace,
                    minLines = 1
                )

                // ── Body: file list (manager) or log tail (reader) ──────
                val fileList = vm.files.collectAsStateWithLifecycle().value
                if (tab == LogTab.FILES && viewing == null) {
                    when {
                        fileList == null -> Text(
                            text = "Reading…",
                            color = Color(0xFF8FA0B0),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 16.dp)
                        )
                        fileList.isEmpty() -> Text(
                            text = "No log files yet — they appear once the app logs.",
                            color = Color(0xFF8FA0B0),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 16.dp)
                        )
                        else -> LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp)
                        ) {
                            items(fileList.size) { i ->
                                LogFileRow(
                                    info = fileList[i],
                                    checked = !fileList[i].isLive && fileList[i].name in selected,
                                    onCheckedChange = { checked ->
                                        selected = if (checked) {
                                            selected + fileList[i].name
                                        } else {
                                            selected - fileList[i].name
                                        }
                                    },
                                    onClick = { viewing = fileList[i] },
                                    onDelete = { vm.delete(fileList[i]) }
                                )
                            }
                        }
                    }
                } else {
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
                }

                // ── Actions ─────────────────────────────────────────────
                // One adaptive destructive button: with ticked rows it deletes
                // exactly the selection, otherwise everything except live.
                val selectedInfos = fileList
                    ?.filter { !it.isLive && it.name in selected }
                    ?: emptyList()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (tab == LogTab.FILES) {
                        val selectedCount = selectedInfos.size
                        val deletableAll = fileList?.count { !it.isLive } ?: 0
                        TextButton(
                            onClick = { confirmDelete = true },
                            enabled = if (selectedCount > 0) true else deletableAll > 0
                        ) {
                            Text(
                                text = if (selectedCount > 0) {
                                    "DELETE SELECTED ($selectedCount)"
                                } else {
                                    "DELETE ALL ($deletableAll)"
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (selectedCount > 0 || deletableAll > 0) {
                                    Color(0xFFFF6B6B)
                                } else {
                                    Color(0xFF8FA0B0)
                                }
                            )
                        }
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }
                    TextButton(onClick = onDismiss) { Text("CLOSE") }
                }

                // ── Delete confirmation (selection or all) ──────────────
                if (confirmDelete) {
                    val count = selectedInfos.size
                    AlertDialog(
                        onDismissRequest = { confirmDelete = false },
                        title = {
                            Text(
                                if (count > 0) {
                                    "Delete $count selected log file" +
                                        if (count == 1) "?" else "s?"
                                } else {
                                    "Delete log files?"
                                }
                            )
                        },
                        text = {
                            Text(
                                if (count > 0) {
                                    "The $count selected log file" +
                                        (if (count == 1) " will" else "s will") +
                                        " be deleted. This cannot be undone."
                                } else {
                                    "Every log file except the current session's live " +
                                        "file will be deleted. This cannot be undone."
                                }
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmDelete = false
                                viewing = null
                                if (count > 0) {
                                    vm.deleteSelected(selectedInfos)
                                    selected = emptySet()
                                } else {
                                    vm.deleteAllExceptLive()
                                }
                            }) { Text("Delete") }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmDelete = false }) {
                                Text("Cancel")
                            }
                        }
                    )
                }
            }
        }
    }
}

/**
 * One row of the FILES list: checkbox (batch select) + name/size/modified
 * (tap = view the tail) + LIVE tag or trash. The live file's checkbox is
 * disabled and it has no trash — the writer's file is never deletable.
 */
@Composable
private fun LogFileRow(
    info: LogFileInfo,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = !info.isLive,
            modifier = Modifier.size(28.dp)
        )
        Column(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(
                text = info.name,
                color = if (info.isLive) Color(0xFFFFB300) else Color(0xFFD8FFE9),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${formatSize(info.sizeBytes)} · ${formatTime(info.lastModified)}",
                color = Color(0xFF8FA0B0),
                fontSize = 8.sp,
                fontFamily = FontFamily.Monospace
            )
        }
        if (info.isLive) {
            // The writer's file: tagged, never deletable.
            Text(
                text = "LIVE",
                color = Color(0xFFFFB300),
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 8.dp)
            )
        } else {
            IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete ${info.name}",
                    tint = Color(0xFFFF6B6B),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/** Compact modification time for the FILES list: `Oct 29 06:34:05`. */
private fun formatTime(millis: Long): String =
    SimpleDateFormat("MMM dd HH:mm:ss", Locale.US).format(Date(millis))

private enum class LogTab(val label: String) { LIVE("LIVE"), FILES("FILES") }

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

/** Tail cap: ~20-30 min of dense flight logging; keeps the dialog snappy. */
private const val MAX_VIEW_BYTES = 1L * 1024 * 1024
