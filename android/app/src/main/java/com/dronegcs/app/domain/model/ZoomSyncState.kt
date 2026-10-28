package com.dronegcs.app.domain.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs

/**
 * Hard zoom limits in degrees-free optical ratios. Nothing may ever be
 * displayed or put on the wire outside this range: ZoomPill steps clamp here,
 * [ZoomSyncState] clamps echoes, and `Command.SetZoom` re-checks as the
 * final backstop.
 */
const val MIN_ZOOM = 1f
const val MAX_ZOOM = 10f

/**
 * Optimistic zoom display state — the zoom twin of [PitchSyncState].
 *
 * The vehicle echoes its own `Zoom:` in the 1 Hz state STATUSTEXT, not a
 * confirmation of our command, so a naive "display = echo" snaps the pill
 * back a step right after a press. Worse, while tracking (`Op:2`) the
 * Jetson's auto-zoom re-asserts its locked value and rejects ours outright
 * (log evidence 2026-10-28 14:06: `Zoom:2.0` sent → echo `Zoom:2` for 0.9 s
 * → echo clamped back to `Zoom:3`), which the raw-echo pill rendered as
 * "zoom-out returns to its initial state, under its own control".
 *
 * A press is applied locally at once, recorded as [pending], and only a
 * matching echo clears it. Stale echoes are ignored while pending; after the
 * confirmation timeout the last echo is accepted as truth — and if it differs
 * from what was requested, [droneHolds] lights up so the UI can say the
 * drone owns the camera right now (shown as the pill's AUTO hint) instead of
 * silently reverting. [droneHolds] clears on the next press, on a matching
 * echo, or when tracking ends.
 *
 * A press that would not move the value (e.g. zoom-out at the 1.0 floor)
 * sends nothing — the old code re-sent `Zoom:1.0` on every floor press.
 */
class ZoomSyncState(initialZoom: Float) {
    /** Zoom shown in the pill. Always inside 1.0–10.0. */
    var display by mutableStateOf(initialZoom.coerceIn(MIN_ZOOM, MAX_ZOOM))
        private set

    /** Value of the last send (or last echo accepted as truth). Send base. */
    var lastSent by mutableStateOf(initialZoom.coerceIn(MIN_ZOOM, MAX_ZOOM))
        private set

    /** Unconfirmed local send; null when idle or confirmed. */
    var pending by mutableStateOf<Float?>(null)
        private set

    /**
     * True while the drone re-asserts its own zoom over the operator's last
     * request (tracker auto-zoom lock). Drives the pill's AUTO hint.
     */
    var droneHolds by mutableStateOf(false)
        private set

    private var lastEcho: Float = display
    private var lastRequested: Float = lastSent

    /** True once the operator has sent a zoom command this session. */
    private var operatorIntent: Boolean = false

    /**
     * Apply a local ±step press. Returns true when the value must go out on
     * the wire: only when the press actually moved the display by at least
     * half a step since the last send (kills duplicate floor/ceiling sends).
     */
    fun localChange(delta: Float): Boolean {
        val v = (display + delta).coerceIn(MIN_ZOOM, MAX_ZOOM)
        display = v
        droneHolds = false // a fresh request takes ownership back
        if (abs(v - lastSent) < 0.5f) return false
        lastSent = v
        lastRequested = v
        pending = v
        operatorIntent = true
        return true
    }

    /**
     * RESET to 1.0×. Returns true only when the value actually changes:
     * pressing reset while already at 1.0 (or while a reset is already in
     * flight) sends nothing.
     */
    fun localReset(): Boolean {
        droneHolds = false
        if (pending == MIN_ZOOM || (pending == null && lastSent == MIN_ZOOM)) {
            display = MIN_ZOOM
            return false
        }
        display = MIN_ZOOM
        lastSent = MIN_ZOOM
        lastRequested = MIN_ZOOM
        pending = MIN_ZOOM
        operatorIntent = true
        return true
    }

    /** Feed a `Zoom:` value from the drone's state STATUSTEXT (clamped). */
    fun onEcho(echo: Float) {
        val e = echo.coerceIn(MIN_ZOOM, MAX_ZOOM)
        lastEcho = e
        val p = pending
        when {
            p == null -> {
                // Idle: echo is authoritative (display follows the camera,
                // including the tracker's own zoom moves).
                display = e
                lastSent = e
                // Once the operator has asked for a zoom, any echo that is
                // not that value means the drone overrode us: flag it so the
                // pill shows the AUTO hint instead of silently reverting.
                // Covers both clamp shapes observed on the MK15: the pending
                // timeout (echo never matches) and the late re-assert (echo
                // confirms our value, then the tracker yanks it back ~1 s
                // later, 2026-10-28 15:05:07 → 15:05:08).
                if (operatorIntent) droneHolds = abs(e - lastRequested) >= 0.01f
            }
            abs(e - p) < 0.01f -> { // our send confirmed
                pending = null
                lastSent = e
                droneHolds = false
            }
            // else: lagged stale echo - keep the optimistic display
        }
    }

    /**
     * The pending send never got confirmed: accept the last echo as truth.
     * If the drone kept its own value, the camera is drone-controlled right
     * now — flag it so the pill can show the AUTO hint rather than reverting
     * as if nothing had been pressed.
     */
    fun onPendingTimeout(expected: Float) {
        if (pending == null || pending != expected) return
        pending = null
        display = lastEcho
        lastSent = lastEcho
        droneHolds = abs(lastEcho - expected) >= 0.01f
    }

    /** Tracking ended: the tracker's zoom lock no longer applies. */
    fun onTrackingChanged(tracking: Boolean) {
        if (!tracking) droneHolds = false
    }
}
