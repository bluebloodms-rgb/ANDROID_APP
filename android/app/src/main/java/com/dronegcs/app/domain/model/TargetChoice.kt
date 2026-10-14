package com.dronegcs.app.domain.model

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.dronegcs.app.R
import com.dronegcs.app.ui.theme.AlertRed
import com.dronegcs.app.ui.theme.AvionicsAmber
import com.dronegcs.app.ui.theme.ElectricBlue
import com.dronegcs.app.ui.theme.PhosphorGreen

/**
 * A selectable AI target class: its STATUSTEXT class number, its display label,
 * the icon shown in the UI and that icon's colour.
 *
 * Shared by the control-panel dropdown AND the top-bar indicator so the icon,
 * the class number that goes on the wire and the label can never drift apart.
 */
@Immutable
data class TargetChoice(
    val cls: Int,
    val label: String,
    val iconRes: Int,
    val target: Command.SetClass.TargetClass,
    val color: Color
)

/** Class numbers match the Windows app: Balloon = 0, Person = 1, Car = 2, Drone = 3. */
val TARGET_CHOICES = listOf(
    TargetChoice(1, "Person", R.drawable.ic_person, Command.SetClass.TargetClass.PERSON, PhosphorGreen),
    TargetChoice(2, "Car", R.drawable.ic_car, Command.SetClass.TargetClass.CAR, AvionicsAmber),
    TargetChoice(0, "Balloon", R.drawable.ic_balloon, Command.SetClass.TargetClass.BALLOON, AlertRed),
    TargetChoice(3, "Drone", R.drawable.ic_drone, Command.SetClass.TargetClass.DRONE, ElectricBlue)
)

/** Speed presets in m/s offered by the dropdown. */
val SPEED_PRESETS = listOf(12f, 19f, 22f)

/**
 * Hoisted optimistic selection state for target class and speed.
 *
 * The values are applied locally the instant the operator taps, because this
 * vehicle has no `Op:`/`Cls:`/`Spd:` responder — waiting for the drone's echo
 * would leave the UI stuck on the FlightState defaults. Any real echo still wins:
 * the LaunchedEffects below clear the pending override when one arrives.
 *
 * Same hoisting pattern as PidFieldsState, so both the control-panel dropdowns and
 * the top-bar indicator read one source of truth.
 */
class SelectionState {
    var pendingSpeed by mutableStateOf<Float?>(null)
    var pendingTarget by mutableStateOf<Command.SetClass.TargetClass?>(null)

    /** Speed to show: the pending tap, else the drone echo, else the first preset. */
    val speed: Float
        get() = pendingSpeed
            ?: SPEED_PRESETS.firstOrNull { it == echoSpeed }
            ?: SPEED_PRESETS.first()

    /** Target to show: the pending tap, else the drone echo, else the first choice. */
    val target: TargetChoice
        get() = TARGET_CHOICES.firstOrNull { it.target == pendingTarget }
            ?: TARGET_CHOICES.firstOrNull { it.cls == echoClass }
            ?: TARGET_CHOICES.first()

    /**
     * Top-bar target icon: drone echo ONLY. A pending bottom-menu tap must
     * never move it — the top bar reports what the vehicle confirmed, the
     * dropdown shows the operator's optimistic selection.
     */
    val targetFromEcho: TargetChoice
        get() = TARGET_CHOICES.firstOrNull { it.cls == echoClass }
            ?: TARGET_CHOICES.first()

    // Set from the drone's STATUSTEXT; echoed in MainScreen so the resolved
    // getters stay pure functions of the two sources above.
    var echoClass: Int = 0
    var echoSpeed: Float = SPEED_PRESETS.first()
}