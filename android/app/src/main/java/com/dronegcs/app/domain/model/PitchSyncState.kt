package com.dronegcs.app.domain.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs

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
    /** Pitch shown in the slider / echo readout. */
    var display by mutableStateOf(initialPitch)
        private set

    /** Value of the last send (or last echo accepted as truth). Throttle base. */
    var lastSent by mutableStateOf(initialPitch)
        private set

    /** Unconfirmed local send; null when idle or confirmed. */
    var pending by mutableStateOf<Float?>(null)
        private set

    private var lastEcho: Float = initialPitch

    /**
     * Apply a local slider/ramp change. Returns true when the value must go
     * out on the wire: ramps always send (0.5 steps would fail the 1-degree
     * throttle), taps send only when they moved >= 1 degree since [lastSent].
     */
    fun localChange(value: Float, isRamping: Boolean): Boolean {
        display = value
        if (!isRamping && abs(value - lastSent) < 1f) return false
        lastSent = value
        pending = value
        return true
    }

    /** Feed a `Pitch:` value from the drone's state STATUSTEXT. */
    fun onEcho(echo: Float) {
        lastEcho = echo
        val p = pending
        when {
            p == null -> {                       // idle: echo is authoritative
                display = echo
                lastSent = echo
            }
            abs(echo - p) < 0.01f -> {           // our send confirmed
                pending = null
                lastSent = echo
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
