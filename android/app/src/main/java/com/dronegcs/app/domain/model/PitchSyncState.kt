package com.dronegcs.app.domain.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs

/**
 * Hard gimbal-pitch limits in degrees. NOTHING may ever be displayed or put on
 * the wire outside this range: PitchSlider gestures clamp here, [PitchSyncState]
 * clamps echoes (a gimbal can physically report past the limit), and
 * `Command.SetPitch` re-checks as the final backstop.
 */
const val MIN_PITCH = -90f
const val MAX_PITCH = 90f

/**
 * Optimistic pitch display state.
 *
 * The vehicle's state STATUSTEXT lags our `Pitch:` sends by 1-2 values (the
 * server echoes its state stream, not a confirmation of our command), so a
 * naive "display = echo" would snap the slider back a step right after a tap
 * and the 1-degree send throttle would then swallow the next tap.
 *
 * Same hoisting pattern as SelectionState: a tap is applied locally at once,
 * recorded as [pending], and only a matching echo clears it. Stale echoes are
 * ignored while pending; [onPendingTimeout] accepts the last echo as truth if
 * the command never applied (radio gaps can delay confirmation past the
 * timeout). Outside the pending window [display] and [lastSent] are kept in
 * sync so the throttle can never suppress a genuine tap.
 */
class PitchSyncState(initialPitch: Float) {
    /** Pitch shown in the slider / echo readout. Always inside ±90°. */
    var display by mutableStateOf(initialPitch.coerceIn(MIN_PITCH, MAX_PITCH))
        private set

    /** Value of the last send (or last echo accepted as truth). Throttle base. */
    var lastSent by mutableStateOf(initialPitch.coerceIn(MIN_PITCH, MAX_PITCH))
        private set

    /** Unconfirmed local send; null when idle or confirmed. */
    var pending by mutableStateOf<Float?>(null)
        private set

    private var lastEcho: Float = initialPitch.coerceIn(MIN_PITCH, MAX_PITCH)

    /**
     * Apply a local slider/ramp change. Returns true when the value must go
     * out on the wire: ramps always send (0.5 steps would fail the 1-degree
     * throttle), taps send only when they moved >= 1 degree since [lastSent].
     * The value is clamped to ±90° before anything else sees it.
     */
    fun localChange(value: Float, isRamping: Boolean): Boolean {
        val v = value.coerceIn(MIN_PITCH, MAX_PITCH)
        display = v
        if (!isRamping && abs(v - lastSent) < 1f) return false
        lastSent = v
        pending = v
        return true
    }

    /** Feed a `Pitch:` value from the drone's state STATUSTEXT (clamped to ±90°). */
    fun onEcho(echo: Float) {
        val e = echo.coerceIn(MIN_PITCH, MAX_PITCH)
        lastEcho = e
        val p = pending
        when {
            p == null -> {                       // idle: echo is authoritative
                display = e
                lastSent = e
            }
            abs(e - p) < 0.01f -> {              // our send confirmed
                pending = null
                lastSent = e
            }
            // else: lagged stale echo - keep the optimistic display
        }
    }

    /** The pending send never got confirmed: accept the last echo as truth. */
    fun onPendingTimeout(expected: Float) {
        if (pending == null || pending != expected) return
        pending = null
        display = lastEcho
        lastSent = lastEcho
    }
}
