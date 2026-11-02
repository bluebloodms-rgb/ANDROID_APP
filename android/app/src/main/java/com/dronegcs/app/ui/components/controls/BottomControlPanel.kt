package com.dronegcs.app.ui.components.controls

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import com.dronegcs.app.BuildConfig
import com.dronegcs.app.ui.components.hud.ChamferShape
import com.dronegcs.app.ui.theme.TextPrimary
import androidx.compose.foundation.border
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dronegcs.app.domain.model.FlightState
import com.dronegcs.app.data.logging.LogMarker
import com.dronegcs.app.domain.model.SelectionState
import com.dronegcs.app.domain.model.SPEED_PRESETS
import com.dronegcs.app.domain.model.TARGET_CHOICES
import com.dronegcs.app.ui.theme.AlertRed
import com.dronegcs.app.ui.theme.AvionicsAmber
import com.dronegcs.app.ui.theme.PanelHairline
import com.dronegcs.app.ui.theme.PanelTranslucent
import com.dronegcs.app.ui.theme.PhosphorGreen
import com.dronegcs.app.ui.theme.PhosphorGreenDim
import com.dronegcs.app.ui.theme.scaled
import com.dronegcs.app.viewmodel.ConnectionViewModel

/**
 * Hoisted PID field state so the ControlDock START button (in MainScreen) can
 * collect the filled values — exactly like the Windows app's _get_pid_values()
 * — and clear the fields after START is pressed.
 */
class PidFieldsState {
    val values = mutableStateMapOf(
        "y1" to "", "d1" to "", "l1" to "",
        "y2" to "", "d2" to "", "l2" to "",
        "r" to "", "dr" to "", "lr" to "",
        "t" to "", "dt" to "", "lt" to "",
        "s" to "", "ds" to "", "ls" to ""
    )

    private val order = listOf(
        "y1", "d1", "l1", "y2", "d2", "l2",
        "r", "dr", "lr", "t", "dt", "lt", "s", "ds", "ls"
    )

    /** "y1=1.2,d1=0.3,..." built from the filled fields only (Windows-identical). */
    fun pidValuesString(): String = order
        .mapNotNull { k -> values[k]?.takeIf { it.isNotBlank() }?.let { "$k=$it" } }
        .joinToString(",")

    fun clear() {
        order.forEach { values[it] = "" }
    }
}

/**
 * Collapsible control panel for the mobile GCS:
 *   Row 1: PID inputs YAW1 (y1,d1,l1) + YAW2 (y2,d2,l2) + ROLL (r,dr,lr)
 *   Row 2: PID inputs THRUST (t,dt,lt) + SERVO (s,ds,ls)
 *   Row 3: Speed dropdown (12/19/22) + Target dropdown (Person/Car/Balloon/UAV, with icons)
 *          + MARK (manual bookmark into the on-device log file) + LOG (read the log on-phone)
 *          — MARK and LOG only in the logging (full) flavor; the NoLog build
 *          has neither (owner request 2026-11-02, BuildConfig.LOGGING=false).
 *
 * START/CANCEL/MANUAL/AUTO live in the always-visible ControlDock (no duplicates here),
 * and the panel is scrollable + never clipped: it slides in above the dock on the main screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BottomControlPanel(
    modifier: Modifier = Modifier.fillMaxWidth(),
    connectionViewModel: ConnectionViewModel,
    flightState: FlightState,
    isConnected: Boolean,
    pidFields: PidFieldsState,
    selection: SelectionState
) {
    // ---- PID fields (Python protocol keys) — hoisted in PidFieldsState ----
    fun f(key: String) = pidFields.values[key] ?: ""
    fun set(key: String, v: String) { pidFields.values[key] = v }

    val initialized = flightState.initialized
    var showLogViewer by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier,
        color = PanelTranslucent,
        shape = RoundedCornerShape(topStart = 18.dp.scaled(), topEnd = 18.dp.scaled()),
        shadowElevation = 12.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp.scaled(), vertical = 8.dp.scaled()),
            verticalArrangement = Arrangement.spacedBy(8.dp.scaled())
        ) {
            // Row 1: YAW1, YAW2, ROLL
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp.scaled())
            ) {
                PidGroup("YAW1", Modifier.weight(1f), listOf(
                    MiniPidFieldData("y1", f("y1")) { set("y1", it) },
                    MiniPidFieldData("d1", f("d1")) { set("d1", it) },
                    MiniPidFieldData("l1", f("l1")) { set("l1", it) }
                ))
                PidGroup("YAW2", Modifier.weight(1f), listOf(
                    MiniPidFieldData("y2", f("y2")) { set("y2", it) },
                    MiniPidFieldData("d2", f("d2")) { set("d2", it) },
                    MiniPidFieldData("l2", f("l2")) { set("l2", it) }
                ))
                PidGroup("ROLL", Modifier.weight(1f), listOf(
                    MiniPidFieldData("r", f("r")) { set("r", it) },
                    MiniPidFieldData("dr", f("dr")) { set("dr", it) },
                    MiniPidFieldData("lr", f("lr")) { set("lr", it) }
                ))
            }

            // Row 2: THRUST + SERVO (aligned to the same 1/3 columns)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp.scaled())
            ) {
                PidGroup("THRUST", Modifier.weight(1f), listOf(
                    MiniPidFieldData("t", f("t")) { set("t", it) },
                    MiniPidFieldData("dt", f("dt")) { set("dt", it) },
                    MiniPidFieldData("lt", f("lt")) { set("lt", it) }
                ))
                PidGroup("SERVO", Modifier.weight(1f), listOf(
                    MiniPidFieldData("s", f("s")) { set("s", it) },
                    MiniPidFieldData("ds", f("ds")) { set("ds", it) },
                    MiniPidFieldData("ls", f("ls")) { set("ls", it) }
                ))
                Spacer(modifier = Modifier.weight(1f))
            }

            // Row 3: Speed + Target dropdowns
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                SpeedDropdown(
                    flightState = flightState,
                    connectionViewModel = connectionViewModel,
                    selection = selection
                )
                TargetDropdown(
                    flightState = flightState,
                    connectionViewModel = connectionViewModel,
                    selection = selection
                )
                if (BuildConfig.LOGGING) {
                    // Manual log bookmark: writes === MARK #n === into gcs.log
                    // so a long file can be jumped to the moment a problem
                    // was seen. NoLog flavor: no logger, no MARK (owner
                    // request 2026-11-02).
                    MarkButton()
                    // Read the on-device log WITHOUT a PC (owner requirement).
                    OutlinedButton(
                        onClick = { showLogViewer = true },
                        modifier = Modifier.height(38.dp),
                        shape = ChamferShape(6.dp)
                    ) {
                        Text(
                            text = "LOG",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            color = AvionicsAmber
                        )
                    }
                }
            }
        }
    }

    if (showLogViewer) {
        LogViewerDialog(onDismiss = { showLogViewer = false })
    }
}

private data class MiniPidFieldData(
    val label: String,
    val value: String,
    val onValueChange: (String) -> Unit
)

@Composable
private fun PidGroup(
    label: String,
    modifier: Modifier = Modifier,
    fields: List<MiniPidFieldData>
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            fields.forEach { field ->
                MiniPidField(field.label, field.value, field.onValueChange)
            }
        }
    }
}

@Composable
private fun MiniPidField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit
) {
    // BasicTextField (NOT M3 TextField): the Material3 text field ignores tiny
    // fixed sizes and stretches its container across the whole group, which
    // painted over the group labels and visually merged the PID rows.
    BasicTextField(
        value = value,
        onValueChange = { v ->
            if (v.length <= 6) onValueChange(v.filter { it.isDigit() || it == '.' || it == '-' })
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        textStyle = MaterialTheme.typography.bodySmall.copy(
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = TextPrimary
        ),
        modifier = Modifier
            .size(width = 34.dp.scaled(), height = 38.dp.scaled())
            // High-contrast field: solid light fill + border so the boxes and
            // their text stay readable over the dark panel (they previously
            // used a translucent fill that vanished into the background).
            .background(Color(0xFF232D38), RoundedCornerShape(4.dp.scaled()))
            .border(
                width = 1.dp,
                color = Color(0xFF5A6B7B),
                shape = RoundedCornerShape(4.dp.scaled())
            )
            .padding(horizontal = 3.dp),
        decorationBox = { innerTextField ->
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = label,
                        fontSize = 7.sp,
                        color = Color(0xFF8FA0B0),
                        maxLines = 1
                    )
                }
                innerTextField()
            }
        }
    )
}

/**
 * One-tap log bookmark: writes `=== MARK #n ===` into the on-device log file
 * (gcs.log) so a long file can be jumped straight to the problem moment.
 */
@Composable
private fun MarkButton() {
    val context = LocalContext.current
    OutlinedButton(
        onClick = {
            val n = LogMarker.mark()
            Toast.makeText(context, "Marked #$n in log", Toast.LENGTH_SHORT).show()
        },
        modifier = Modifier.height(38.dp),
        shape = ChamferShape(6.dp)
    ) {
        Text(
            text = "MARK",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp
        )
    }
}

/**
 * Speed preset dropdown (12 / 19 / 22 m/s). Sends the chosen speed immediately.
 */
@Composable
private fun SpeedDropdown(
    flightState: FlightState,
    connectionViewModel: ConnectionViewModel,
    selection: SelectionState
) {
    val options = SPEED_PRESETS
    var menuOpen by remember { mutableStateOf(false) }
    val current = selection.speed

    Box {
        OutlinedButton(
            onClick = { menuOpen = true },
            enabled = flightState.initialized,
            modifier = Modifier.height(38.dp),
            shape = ChamferShape(6.dp)
        ) {
            Text(
                text = "SPEED %.0f".format(current),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            options.forEach { s ->
                DropdownMenuItem(
                    text = { Text("%.0f m/s".format(s), fontWeight = FontWeight.Bold) },
                    onClick = {
                        menuOpen = false
                        selection.pendingSpeed = s
                        connectionViewModel.sendSpeed(s)
                    }
                )
            }
        }
    }
}

/**
 * Target class dropdown (Person / Car / Balloon / UAV) with per-option icons.
 * Sends the chosen target class immediately.
 */
@Composable
private fun TargetDropdown(
    flightState: FlightState,
    connectionViewModel: ConnectionViewModel,
    selection: SelectionState
) {
    var menuOpen by remember { mutableStateOf(false) }
    val current = selection.target

    Box {
        OutlinedButton(
            onClick = { menuOpen = true },
            enabled = flightState.initialized,
            modifier = Modifier.height(38.dp),
            shape = ChamferShape(6.dp)
        ) {
            Icon(
                painter = painterResource(current.iconRes),
                contentDescription = null,
                tint = current.color,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = current.label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            TARGET_CHOICES.forEach { choice ->
                DropdownMenuItem(
                    leadingIcon = {
                        Icon(
                            painter = painterResource(choice.iconRes),
                            contentDescription = choice.label,
                            tint = choice.color,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    text = { Text(choice.label) },
                    onClick = {
                        menuOpen = false
                        selection.pendingTarget = choice.target
                        connectionViewModel.sendClass(choice.target)
                    }
                )
            }
        }
    }
}
