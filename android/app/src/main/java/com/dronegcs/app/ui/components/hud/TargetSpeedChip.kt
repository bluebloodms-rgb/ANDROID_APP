package com.dronegcs.app.ui.components.hud

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dronegcs.app.domain.model.SelectionState
import com.dronegcs.app.ui.theme.ElectricBlue
import com.dronegcs.app.ui.theme.PanelHairline
import com.dronegcs.app.ui.theme.PanelTranslucent
import com.dronegcs.app.ui.theme.scaled

/**
 * Top-bar indicator for the currently selected AI target and flight speed:
 * the target icon with the speed value stacked directly beneath it.
 *
 * Stacked in a single narrow slot (~34 dp) rather than as two horizontal chips,
 * because the top row must fit without scrolling on a 640 dp landscape phone —
 * see the comment on the TopBar row. Two horizontal chips would have cost ~100 dp
 * and re-broken the fit guarantee that the row is explicitly built around.
 *
 * Read-only: selection happens in the control panel. Values come straight from
 * the drone's `Cls:`/`Spd:` echo ([SelectionState.targetFromEcho] /
 * [SelectionState.echoSpeed]) — never from a pending bottom-menu tap, so the
 * top bar always reports what the vehicle confirmed.
 */
@Composable
fun TargetSpeedChip(
    selection: SelectionState,
    compact: Boolean
) {
    val choice = selection.targetFromEcho

    Surface(
        modifier = Modifier.padding(horizontal = if (compact) 1.dp else 4.dp, vertical = 4.dp),
        shape = ChamferShape(if (compact) 5.dp else 8.dp),
        color = PanelTranslucent,
        border = BorderStroke(1.dp, PanelHairline)
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = if (compact) 5.dp else 8.dp,
                vertical = if (compact) 3.dp else 4.dp
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Icon(
                painter = painterResource(id = choice.iconRes),
                // Named so uiautomator can find the chip by target.
                contentDescription = choice.label,
                tint = choice.color,
                modifier = Modifier.size(if (compact) 15.dp else 19.dp)
            )
            Text(
                text = "%.0f".format(selection.echoSpeed),
                color = ElectricBlue,
                fontWeight = FontWeight.Bold,
                fontSize = if (compact) 8.sp else 11.sp,
                maxLines = 1
            )
        }
    }
}