package com.dronegcs.app.domain.model

import androidx.compose.runtime.Immutable

/**
 * Immutable flight state data class representing the current state of the drone
 * Corresponds to FlightState class in the original Python code
 */
@Immutable
data class FlightState(
    // Connection state
    val connectionState: ConnectionState = ConnectionState.Disconnected(),
    val initialized: Boolean = false,

    // Operation state from STATUSTEXT
    val op: Int = 1,        // 1 = Ready, 2 = In operation
    val st: Int = 1,        // 1 = First, 2 = Track
    val md: Int = 1,        // 1 = Manual, 2 = Automatic
    val cls: Int = 0,       // 0 = Person, 2 = Car
    val spd: Float = 19f,   // m/s
    val pitch: Float? = null,
    val can: Int = 0,       // 0 = inactive, 1 = cancelled/active
    val zoom: Float? = null,

    // Mouse/tap position
    val mouseX: Float? = null,
    val mouseY: Float? = null,

    // Telemetry for overlays
    val battery: Float? = null,
    // Barometric altitude (EKF) relative to home — from GLOBAL_POSITION_INT
    val altitude: Float? = null,
    // Height Above Ground Level from the RANGEFINDER sensor (meters)
    val altitudeAgl: Float? = null,
    val hdop: Float? = null,
    val mode: String? = null,
    val satellites: Int? = null,
    // Compass heading in degrees 0..360 (0 = north, clockwise). Primary source
    // is AHRS2.yaw; GLOBAL_POSITION_INT.hdg only fills in when stale.
    val heading: Float? = null,
    // Freshness of the PRIMARY heading source (AHRS2). 0 = never seen. The
    // fallback source must not fight the primary one, so it needs its own clock.
    val lastAhrs2HeadingMs: Long = 0,

    // Heartbeat tracking
    val lastHeartbeat: Long = 0,
    // True while the Bluetooth socket is up but the vehicle has been silent
    // past TELEMETRY_STALE_MS: the watchdog has aged the live readings to
    // null so the UI shows `--` instead of frozen numbers.
    val telemetryStale: Boolean = false,
    // Wall-clock of the last server STATUSTEXT (Op:...,Md:...). Used by the UI
    // to know whether the mode chip has EVER been echoed by the drone.
    val lastStatusMessageMs: Long = 0,
    val isArmed: Boolean = false,
    val fcMode: Int? = null,   // ArduPilot custom_mode from HEARTBEAT

    // Command tracking
    val lastCommand: Int = 0,
    val lastCommandResult: Int = 0
) {
    /**
     * Update state from a STATUSTEXT message string
     * Format: "Op:1,St:1,Md:1,Cls:0,Spd:19.0,Zoom:1.0,Pitch:0.0,Can:0"
     */
    fun updateFromMessage(text: String): FlightState {
        val parts = text.replace(" ", "").split(",")
        var newOp = op
        var newSt = st
        var newMd = md
        var newCls = cls
        var newSpd = spd
        var newPitch = pitch
        var newCan = can
        var newZoom = zoom

        for (p in parts) {
            if (!p.contains(":")) continue
            val (k, v) = p.split(":")
            when (k) {
                "Op" -> newOp = v.toIntOrNull() ?: newOp
                "St" -> newSt = v.toIntOrNull() ?: newSt
                "Md" -> newMd = v.toIntOrNull() ?: newMd
                "Cls" -> newCls = v.toIntOrNull() ?: newCls
                "Spd" -> newSpd = v.toFloatOrNull() ?: newSpd
                // B8: an unparsable value keeps the previous one, like every
                // other field above. The old code nulled Zoom/Pitch (UI → '--')
                // and forced Can to 0 whenever a text arrived truncated or
                // garbled (cf. the chunk-reassembly fix) — a live reading was
                // erased by its own malformed echo.
                "Zoom" -> newZoom = v.toFloatOrNull() ?: newZoom
                "Pitch" -> newPitch = v.toFloatOrNull() ?: newPitch
                "Can" -> newCan = v.toIntOrNull() ?: newCan
            }
        }

        return copy(
            op = newOp,
            st = newSt,
            md = newMd,
            cls = newCls,
            spd = newSpd,
            pitch = newPitch,
            can = newCan,
            zoom = newZoom,
            initialized = true,
            lastStatusMessageMs = System.currentTimeMillis()
        )
    }

    fun updateTelemetry(
        battery: Float? = null,
        altitude: Float? = null,
        altitudeAgl: Float? = null,
        hdop: Float? = null,
        mode: String? = null,
        satellites: Int? = null,
        heading: Float? = null
    ): FlightState {
        return copy(
            battery = battery ?: this.battery,
            altitude = altitude ?: this.altitude,
            altitudeAgl = altitudeAgl ?: this.altitudeAgl,
            hdop = hdop ?: this.hdop,
            mode = mode ?: this.mode,
            satellites = satellites ?: this.satellites,
            heading = heading ?: this.heading
        )
    }

    fun updateHeartbeat(armed: Boolean? = null, customMode: Int? = null): FlightState {
        return copy(
            lastHeartbeat = System.currentTimeMillis(),
            isArmed = armed ?: isArmed,
            fcMode = customMode ?: fcMode
        )
    }

    /**
     * True once the vehicle has been silent long enough that live telemetry
     * must age out to `--`. Requires a heartbeat to have been seen before, so
     * devices that never send one (SIYI) are never "stale". Heartbeat gaps of
     * a few seconds are normal on this link, so the threshold sits well above
     * the 1 s heartbeat period.
     */
    fun isTelemetryStale(): Boolean {
        return lastHeartbeat > 0 && (System.currentTimeMillis() - lastHeartbeat) > TELEMETRY_STALE_MS
    }

    /**
     * Watchdog helper: drop the live-measurement fields while the vehicle is
     * silent. Keeps state-like fields (fcMode, isArmed, mode, md/op/st) —
     * those describe the last known state, not a live reading.
     */
    fun withAgedTelemetry(): FlightState {
        return copy(
            telemetryStale = true,
            battery = null,
            altitude = null,
            altitudeAgl = null,
            hdop = null,
            satellites = null,
            heading = null,
            lastAhrs2HeadingMs = 0
        )
    }

    fun updateFromCommandAck(command: Int, result: Int): FlightState {
        return copy(
            lastCommand = command,
            lastCommandResult = result
        )
    }

    // Convenience getters for UI
    /** ArduPilot Copter custom_mode -> flight mode name (Guided, AltHold, ...). */
    val fcModeName: String?
        get() = fcMode?.let { m ->
            when (m) {
                0 -> "STABILIZE"; 1 -> "ACRO"; 2 -> "ALT_HOLD"; 3 -> "AUTO"
                4 -> "GUIDED"; 5 -> "LOITER"; 6 -> "RTL"; 7 -> "CIRCLE"
                8 -> "POSITION"; 9 -> "LAND"; 10 -> "OF_LOITER"; 11 -> "DRIFT"
                12 -> "SPORT"; 13 -> "FLIP"; 14 -> "AUTOTUNE"; 15 -> "POSHOLD"
                16 -> "BRAKE"; 17 -> "THROW"; 18 -> "AVOID_ADSB"; 19 -> "GUIDED_NOGPS"
                // This vehicle has no RTL: Smart RTL (20) / Auto RTL (26) / RTL (6)
                // are all displayed as GUIDED, matching the Windows app.
                6, 20, 26 -> "GUIDED"
                21 -> "FLOWHOLD"; 22 -> "FOLLOW"; 23 -> "ZIGZAG"
                24 -> "SYSTEMID"; 25 -> "AUTOROTATE"
                else -> "MODE $m"
            }
        }

    val modeName: String
        get() = when (md) {
            // Bottom dock ALWAYS shows Manual/Auto (from STATUSTEXT Md), exactly
            // like the Windows app. The real ArduPilot mode (Guided, ...) is only
            // shown in the TopBar via fcModeName.
            2 -> "AUTO"
            else -> "MANUAL"
        }

    val className: String
        get() = when (cls) {
            // Windows class numbers: Balloon = 0, Person = 1, Car = 2, Drone = 3
            0 -> "Balloon"
            1 -> "Person"
            2 -> "Car"
            3 -> "Drone"
            else -> "Unknown"
        }

    val lastCommandResultName: String
        get() = when (lastCommandResult) {
            0 -> "ACCEPTED"
            1 -> "TEMPORARILY_REJECTED"
            2 -> "DENIED"
            3 -> "UNSUPPORTED"
            4 -> "FAILED"
            5 -> "IN_PROGRESS"
            6 -> "CANCELLED"
            7 -> "AUTH_DENIED"
            else -> "UNKNOWN($lastCommandResult)"
        }

    /** Compass degrees -> 16-point cardinal letter ("N", "NNE", ... "NNW"). */
    val headingCardinal: String?
        get() = heading?.let { deg ->
            CARDINALS[((deg + 11.25f) / 22.5f).toInt().mod(CARDINALS.size)]
        }

    companion object {
        /** Silence after which live telemetry ages to `--` (ms). */
        const val TELEMETRY_STALE_MS = 10_000L

        private val CARDINALS = arrayOf(
            "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
            "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW"
        )
    }
}