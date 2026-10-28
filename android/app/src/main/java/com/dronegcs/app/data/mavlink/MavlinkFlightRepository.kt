package com.dronegcs.app.data.mavlink

import com.dronegcs.app.data.bluetooth.BluetoothLink
import com.dronegcs.app.domain.model.Command
import com.dronegcs.app.domain.model.FlightState
import com.dronegcs.app.domain.protocol.MavlinkMessage
import com.dronegcs.app.domain.protocol.MavlinkProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import timber.log.Timber

/**
 * Repository for MAVLink flight data
 * Parses raw bytes from BluetoothSppService and emits FlightState updates
 */
class MavlinkFlightRepository(
    private val link: BluetoothLink,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO)
) {

    // Vehicle identity on the MAVLink wire, discovered at runtime by locking onto
    // the first HEARTBEAT whose MAV_TYPE is an aerial vehicle. Hardcoding
    // sysId=1/compId=1 broke the mode chip on setups where the FC uses other IDs.
    private companion object {
        // MAV_TYPE values that identify a drone: FIXED_WING=1, QUADROTOR=2,
        // COAXIAL=3, HELICOPTER=4, HEXAROTOR=13, OCTOROTOR=14, TRICOPTOR=15.
        val VEHICLE_MAV_TYPES = setOf(1, 2, 3, 4, 13, 14, 15)

        // GLOBAL_POSITION_INT.hdg may only write the heading while AHRS2 has
        // been silent for this long, so two live sources never fight over the
        // same chip. AHRS2 streams continuously; this is a dead-source fallback.
        const val HEADING_FALLBACK_STALE_MS = 2_000L

        // Chunked-STATUSTEXT reassembly cap: 14 v2 fragments x 50 chars is the
        // legit maximum (~700); anything longer means the final fragment is
        // never coming and the buffer would grow (and delay every later text)
        // forever.
        const val STATUSTEXT_CHUNK_MAX_CHARS = 1024
    }

    @Volatile private var vehicleSysId: Int? = null
    @Volatile private var vehicleCompId: Int? = null

    // Current flight state
    private val _flightState = MutableStateFlow(FlightState())
    val flightState = _flightState.asStateFlow()

    // Connection state (mirrored from service)
    val connectionState = link.connectionState

    // Raw data channel for parsing
    private val parseChannel = Channel<ByteArray>(Channel.UNLIMITED)

    // Reassembly buffer for MAVLink v2 chunked STATUSTEXT (>50 char texts are
    // split by ArduPilot into severity-byte-tagged fragments).
    private val statustextChunkBuf = StringBuilder()

    // Jobs
    private var parseJob: Job? = null
    private var heartbeatWatchdogJob: Job? = null
    private var gcsHeartbeatJob: Job? = null

    init {
        startParsing()
        startHeartbeatWatchdog()
        observeRawData()
        observeLinkConnectionState()
    }

    /**
     * Mirrors the Bluetooth link state into FlightState so the UI telemetry
     * (which reads flightState.connectionState) reflects connected/disconnected.
     */
    private fun observeLinkConnectionState() {
        scope.launch {
            link.connectionState.collect { state ->
                if (!state.isConnected()) {
                    // Re-arm the vehicle lock-on so the next connection re-identifies
                    // the FC (its sysId/compId may change between sessions).
                    vehicleSysId = null
                    vehicleCompId = null
                    // B7: drop any half-reassembled chunked STATUSTEXT. Without
                    // this, fragments left over from the dead session glued
                    // onto the first chunks of the next one and produced a
                    // garbled status line.
                    statustextChunkBuf.setLength(0)
                    // Stop the host TX loop; frames queued while the socket is
                    // down would be dropped by the write worker anyway.
                    gcsHeartbeatJob?.cancel()
                    gcsHeartbeatJob = null
                    // Forget the previous session's heartbeat timestamp. A stale
                    // lastHeartbeat carried across a reconnect made the watchdog
                    // declare "Heartbeat timeout" within a second of a fresh
                    // connection (the FC had not sent its first heartbeat yet),
                    // leaving the chip red while the link was actually alive.
                    _flightState.update {
                        it.copy(connectionState = state, initialized = true, lastHeartbeat = 0L)
                    }
                } else {
                    _flightState.update { it.copy(connectionState = state, initialized = true) }
                    startGcsLinkHandshake()
                }
            }
        }
    }

    /**
     * First-connect telemetry gate: the app used to connect as a SILENT GCS and
     * transmitted nothing, so a fresh (never-primed) radio/FC pairing produced
     * a green DISCONNECT chip with all telemetry `--` until Mission Planner was
     * opened once on the same link (its GCS HEARTBEAT + REQUEST_DATA_STREAM
     * unstick the SPP bridge). Dronekit sent both automatically in the Python
     * app — this restores them in Kotlin.
     *
     * On connect: broadcast REQUEST_DATA_STREAM (2 tries; bridges often drop
     * the very first frame) at 1 Hz — 2026-10-14: was 4 Hz, which flooded the
     * half-duplex radio and delayed FC HEARTBEAT delivery (the mode chip only
     * updates on HEARTBEAT custom_mode) — then keep a 1 Hz GCS HEARTBEAT
     * going until the link leaves Connected. Neither frame can arm or move
     * the vehicle (HANDOFF §7: no COMMAND_LONG here).
     */
    private fun startGcsLinkHandshake() {
        gcsHeartbeatJob?.cancel()
        gcsHeartbeatJob = scope.launch {
            repeat(2) { attempt ->
                val ok = link.sendRaw(MavlinkProtocol.encodeRequestDataStream())
                Timber.d("Sent REQUEST_DATA_STREAM (attempt ${attempt + 1}/2) ok=$ok")
                if (attempt < 1) delay(700)
            }
            while (isActive) {
                // sendRaw reports false once the link dropped; the loop is
                // cancelled right after by observeLinkConnectionState.
                if (!link.sendRaw(MavlinkProtocol.encodeHeartbeat())) {
                    Timber.d("GCS HEARTBEAT not sent (link not connected)")
                }
                delay(1_000)
            }
        }
    }

    /**
     * Send a command to the flight controller.
     *
     * All commands use the custom STATUSTEXT protocol — identical to the working
     * Windows/desktop app (see core/flight_interface.py send_start/send_cancel etc.).
     * START = STATUSTEXT "START:TRUE[,pid...]", CANCEL = "CANCEL:TRUE,Notcare:TRUE".
     * Do NOT send COMMAND_LONG (ARM/TAKEOFF/RTL) here: the FC consumes the custom
     * STATUSTEXT protocol and COMMAND_LONG would actually arm/move the vehicle.
     *
     * Returns true only when the frame was actually queued for a CONNECTED
     * link ([BluetoothLink.sendRaw]) — offline sends are reported, not
     * silently swallowed. The old sendFrameWithRetry (5 attempts, 50 ms) was
     * dead code: trySend on an UNLIMITED channel never failed, so retries
     * never ran and offline sends "succeeded".
     */
    suspend fun sendCommand(command: Command): Boolean {
        val text = command.toStatustextString()
        val frame = MavlinkProtocol.encodeStatustext(text)
        val ok = link.sendRaw(frame)
        if (ok) Timber.d("Sent STATUSTEXT: $text")
        else Timber.w("NOT sent (link not connected): $text")
        return ok
    }

    // Convenience methods matching Python API
    suspend fun sendStart(pidValues: String? = null): Boolean = sendCommand(Command.Start(pidValues))
    suspend fun sendCancel(): Boolean = sendCommand(Command.Cancel)
    suspend fun sendMode(mode: Command.SetMode.Mode): Boolean = sendCommand(Command.SetMode(mode))
    suspend fun sendSpeed(speed: Float): Boolean = sendCommand(Command.SetSpeed(speed))
    suspend fun sendClass(targetClass: Command.SetClass.TargetClass): Boolean = sendCommand(Command.SetClass(targetClass))
    suspend fun sendZoom(zoom: Float): Boolean = sendCommand(Command.SetZoom(zoom))
    suspend fun sendPitch(pitch: Float): Boolean = sendCommand(Command.SetPitch(pitch))
    suspend fun sendPosition(x: Int, y: Int): Boolean = sendCommand(Command.SendPosition(x, y))

    private fun observeRawData() {
        scope.launch {
            link.rawDataFlow.collect { bytes ->
                if (bytes.isNotEmpty()) {
                    parseChannel.trySend(bytes)
                }
            }
        }
    }

    private fun startParsing() {
        parseJob = scope.launch(Dispatchers.IO) {
            for (bytes in parseChannel) {
                parseMavlinkData(bytes)
            }
        }
    }

    // Persistent reassembly buffer across chunks — frames often span 64-byte
    // BT reads. Parsed IN PLACE (FrameBuffer + parseFrameAt): the old pipeline
    // copied the whole buffer per chunk AND the whole tail per frame attempt
    // (O(N²) per burst, Handoff §9d).
    private val pending = FrameBuffer()
    private val parseLock = Any()

    private fun parseMavlinkData(bytes: ByteArray) {
        synchronized(parseLock) {
            pending.append(bytes)
            val stx = MavlinkProtocol.MAVLINK_STX.toByte()
            var offset = 0

            while (true) {
                // sync to next STX candidate
                offset = pending.indexOf(stx, offset)
                if (offset < 0) { offset = pending.size; break }
                val remaining = pending.size - offset

                // need at least a minimal v2 frame to decide anything
                if (remaining < 12) break // wait for more data

                val payloadLen = pending[offset + 1].toInt() and 0xFF
                val totalLen = 10 + payloadLen + 2
                if (remaining < totalLen) break // partial frame - wait for the rest

                // Zero-copy parse at the known STX; the payload is the only
                // allocation (exactly payloadLen bytes).
                val message = MavlinkProtocol.parseFrameAt(pending.backing(), offset, pending.size)
                if (message != null) {
                    processMavlinkMessage(message)
                    offset += totalLen
                } else {
                    // false STX inside payload data - skip one byte and resync
                    offset++
                }
            }

            // keep unparsed tail for next chunk; guard against garbage flood
            if (offset > 0 && !pending.compact(offset)) {
                Timber.w("Parse buffer overflow (> ${FrameBuffer.MAX_KEEP_BYTES}B tail) - flushed")
            }
        }
    }

    private fun processMavlinkMessage(message: MavlinkMessage) {
        // Lock onto the vehicle by MAV_TYPE, not by hardcoded sysId/compId:
        // other components on the wire (SIYI gimbal, companion, ...) also emit
        // HEARTBEATs with different custom_mode values, which made the flight
        // mode chip fluctuate between e.g. GUIDED / STABILIZE.
        if (message.msgId == 0) { // HEARTBEAT
            val mavType = message.payload.getOrNull(4)?.toInt()?.and(0xFF)
            val lockedSys = vehicleSysId
            if (lockedSys == null) {
                if (mavType != null && mavType in VEHICLE_MAV_TYPES) {
                    vehicleSysId = message.sysId
                    vehicleCompId = message.compId
                    Timber.i("Locked onto vehicle: sys=%d comp=%d mavType=%d", message.sysId, message.compId, mavType)
                } else {
                    Timber.v("Ignored HEARTBEAT from sys=%d comp=%d mavType=%s (not an aerial vehicle)", message.sysId, message.compId, mavType)
                    return
                }
            } else if (message.sysId != lockedSys) {
                Timber.v("Ignored HEARTBEAT from sys=%d (vehicle is sys=%d)", message.sysId, lockedSys)
                return
            }
            processHeartbeat(message)
            return
        }
        // STATUSTEXT is processed from ANY source system: the FC (sys=1) sends
        // its own texts, but the drone SERVER (GUIHandler on the Jetson) also
        // appears on the wire as its own MAVLink system (observed sys=10) and
        // pushes the periodic "Op:..,St:..,Md:.." status at 1 Hz there. The
        // Windows app (dronekit) receives those too — they must not be filtered
        // by vehicle sysId. The severity==6 filter below guards the content.
        if (message.msgId == MavlinkProtocol.MSG_ID_STATUSTEXT) {
            // Mirrors the Windows app (dronekit statustext_listener):
            //  - MAVLink v2 chunked STATUSTEXT is reassembled (severity byte's
            //    high nibble = chunk sequence; 1..14 fragments, 0xF = last).
            //  - Only severity 6 (INFO) is forwarded to the state parser —
            //    the drone server sends "Op:..,Md:.." with severity 6, and
            //    FC WARNING/ERROR texts (PreArm, ...) must not touch state.
            val payload = message.payload
            if (payload.isEmpty()) {
                Timber.w("STATUSTEXT with empty payload")
            } else {
                val severityByte = payload[0].toInt() and 0xFF
                val chunkSeq = (severityByte shr 4) and 0x0F
                val severity = severityByte and 0x0F
                val fragment = MavlinkProtocol.decodeStatustextPayload(payload)
                if (fragment == null) {
                    Timber.w("STATUSTEXT with unparsable payload (len=%d)", payload.size)
                } else {
                    val full: String? = if (chunkSeq == 0) {
                        statustextChunkBuf.setLength(0)
                        fragment
                    } else {
                        statustextChunkBuf.append(fragment)
                        when {
                            // Missing-final-fragment guard: without a cap, a
                            // stream that keeps losing the last chunk grows the
                            // buffer forever and prefixes every later text.
                            statustextChunkBuf.length > STATUSTEXT_CHUNK_MAX_CHARS -> {
                                Timber.w(
                                    "Chunked STATUSTEXT buffer overflow (%d chars) — dropped",
                                    statustextChunkBuf.length
                                )
                                statustextChunkBuf.setLength(0)
                                null
                            }
                            chunkSeq == 0x0F -> {
                                val joined = statustextChunkBuf.toString()
                                statustextChunkBuf.setLength(0)
                                joined
                            }
                            else -> null
                        }
                    }
                    if (full != null) {
                        if (severity == 6) {
                            Timber.i("RX STATUSTEXT (sys=%d): %s", message.sysId, full)
                            processStatustext(full)
                        } else {
                            Timber.i("RX STATUSTEXT (sev=%d, not INFO -> ignored): %s", severity, full)
                        }
                    }
                }
            }
            return
        }
        val vsid = vehicleSysId
        if (vsid == null || message.sysId != vsid) {
            Timber.v("Ignored MAVLink msg id=%d from sys=%d comp=%d (not the vehicle)", message.msgId, message.sysId, message.compId)
            return
        }
        when (message.msgId) {
            MavlinkProtocol.MSG_ID_COMMAND_ACK -> processCommandAck(message)  // COMMAND_ACK
            0 -> processHeartbeat(message)        // HEARTBEAT
            1 -> processSysStatus(message)        // SYS_STATUS (ArduPilot battery voltage)
            24 -> processGps(message)             // GPS_RAW_INT
            33 -> processGlobalPosition(message)  // GLOBAL_POSITION_INT (lat, lon, hdg fallback)
            178 -> processAhrs2(message)          // AHRS2 (EKF altitude -> ALT chip, yaw -> HDG)
            147 -> processBattery(message)        // BATTERY_STATUS
            173 -> processRangefinder(message)    // RANGEFINDER (ArduPilot dialect)
            else -> Timber.v("Unhandled MAVLink message: ${message.msgId}")
        }
    }

    private fun processCommandAck(message: MavlinkMessage) {
        // COMMAND_ACK payload: command(2) result(1) progress(1) result_param2(2) target_system(1) target_component(1)
        if (message.payload.size >= 7) {
            val command = (message.payload[0].toInt() and 0xFF) or
                          ((message.payload[1].toInt() and 0xFF) shl 8)
            val result = message.payload[2].toInt() and 0xFF
            val resultNames = arrayOf(
                "ACCEPTED", "TEMPORARILY_REJECTED", "DENIED", "UNSUPPORTED",
                "FAILED", "IN_PROGRESS", "CANCELLED", "AUTH_DENIED"
            )
            val resultName = if (result < resultNames.size) resultNames[result] else "UNKNOWN($result)"
            Timber.i("COMMAND_ACK: cmd=$command result=$resultName")
            _flightState.update { current ->
                current.updateFromCommandAck(command, result)
            }
        }
    }

    private fun processStatustext(text: String) {
        // The caller already logs "RX STATUSTEXT (sys=%d)" at INFO — the
        // duplicate here doubled every status line on the wire-drunk device
        // log (~14% of gcs.log lines were repeats) and made log mining noisier.
        _flightState.update { current ->
            current.updateFromMessage(text)
        }
    }

    private fun processHeartbeat(message: MavlinkMessage) {
        // MAVLink HEARTBEAT wire layout (declaration order):
        //   custom_mode u32 @0, type u8 @4, autopilot u8 @5, base_mode u8 @6,
        //   system_status u8 @7, mavlink_version u8 @8
        // custom_mode is the ArduPilot flight-mode enum (little-endian uint32).
        var customMode: Int? = null
        var armed: Boolean? = null
        if (message.payload.size >= 9) {
            customMode = (message.payload[0].toInt() and 0xFF) or
                    ((message.payload[1].toInt() and 0xFF) shl 8) or
                    ((message.payload[2].toInt() and 0xFF) shl 16) or
                    ((message.payload[3].toInt() and 0xFF) shl 24)
            val baseMode = message.payload[6].toInt() and 0xFF
            // MAV_MODE_FLAG_SAFETY_ARMED = 0x80
            armed = (baseMode and 0x80) != 0
        }
        val mc = customMode
        _flightState.update { current ->
            current.updateHeartbeat(armed = armed, customMode = mc)
        }
        Timber.d("HEARTBEAT: custom_mode=$mc armed=$armed")
    }

    private fun processBattery(message: MavlinkMessage) {
        // BATTERY_STATUS wire layout:
        // id(1) battery_function(1) type(1) temperature(2) voltages[10](20) current_battery(2) ...
        // voltages[0] at offset 5 (uint16_t mV)
        if (message.payload.size >= 7) {
            val voltageMv = (message.payload[5].toInt() and 0xFF) or
                            ((message.payload[6].toInt() and 0xFF) shl 8)
            if (voltageMv in 1..0xFFFF && voltageMv != 0xFFFF) {
                _flightState.update { current ->
                    current.updateTelemetry(battery = voltageMv / 1000.0f)
                }
                Timber.d("BATTERY_STATUS: battery=%.2fV", voltageMv / 1000.0f)
            }
        }
    }

    private fun processSysStatus(message: MavlinkMessage) {
        // SYS_STATUS wire layout (ArduPilot):
        // sensors_present(4) sensors_enabled(4) sensors_health(4) load(2) voltage_battery(2)@14
        if (message.payload.size >= 16) {
            val voltageMv = (message.payload[14].toInt() and 0xFF) or
                            ((message.payload[15].toInt() and 0xFF) shl 8)
            if (voltageMv > 0) {
                _flightState.update { current ->
                    current.updateTelemetry(battery = voltageMv / 1000.0f)
                }
                Timber.d("SYS_STATUS: battery=%.2fV", voltageMv / 1000.0f)
            }
        }
    }

    private fun processRangefinder(message: MavlinkMessage) {
        // RANGEFINDER (ArduPilot): distance float @0, voltage uint16 @4
        // AGL altitude = distance + 0.05 (matches original Python code).
        // Kept SEPARATE from the barometric altitude: GLOBAL_POSITION_INT no
        // longer overwrites this and vice versa — the TopBar shows both chips.
        if (message.payload.size >= 4) {
            val distanceBytes = message.payload.copyOfRange(0, 4)
            val distance = java.nio.ByteBuffer.wrap(distanceBytes)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).float
            if (distance > -1f && distance < 1000f) { // sanity check against garbage
                val altitudeAgl = ((distance + 0.05f) * 10000f).roundToInt() / 10000.0f
                _flightState.update { current ->
                    current.updateTelemetry(altitudeAgl = altitudeAgl)
                }
            }
        }
    }

    private fun processGps(message: MavlinkMessage) {
        // GPS_RAW_INT wire layout (ArduPilot):
        // time_usec(8) fix_type(1) lat(4) lon(4) alt(4) eph(2)@20 epv(2)@22 vel(2)@24 cog(2)@26 ... sats(1)@29
        // Note: fix_type at offset 8 is skipped in our offset calculation because fields are sorted by size
        // Verified against live frames: eph@20, epv@22, vel@24, cog@26, satellites@29
        if (message.payload.size >= 30) {
            val eph = (message.payload[20].toInt() and 0xFF) or
                      ((message.payload[21].toInt() and 0xFF) shl 8)
            val hdop = eph / 100.0f

            val satellites = message.payload[29].toInt() and 0xFF

            Timber.d("GPS_RAW_INT: eph=%d -> hdop=%.2f sats=%d", eph, hdop, satellites)

            _flightState.update { current ->
                current.updateTelemetry(
                    hdop = hdop,
                    satellites = satellites.coerceIn(0, 32)
                )
            }
        }
    }

    private fun processGlobalPosition(message: MavlinkMessage) {
        // GLOBAL_POSITION_INT wire layout:
        // time_boot_ms(4) lat(4) lon(4) alt(4) relative_alt(4) vx(2) vy(2) vz(2) hdg(2)
        // ALTITUDE no longer comes from here — the ALT chip is AHRS2-driven.
        // Kept for lat/lon (future use) and hdg (heading FALLBACK, see below).
        if (message.payload.size >= 12) {
            val lat = java.nio.ByteBuffer.wrap(message.payload, 4, 4)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).int / 1e7
            val lon = java.nio.ByteBuffer.wrap(message.payload, 8, 4)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).int / 1e7
            Timber.d("GLOBAL_POSITION_INT: lat=%.7f lon=%.7f", lat, lon)
        }

        // Heading fallback: hdg (centidegrees, 0xFFFF = unknown). Only used when
        // the primary source (AHRS2.yaw) has been silent for
        // HEADING_FALLBACK_STALE_MS — otherwise both live sources would take
        // turns overwriting the same chip.
        val headingDeg = MavlinkProtocol.decodeGlobalPositionHdgDeg(message.payload) ?: return
        val now = System.currentTimeMillis()
        _flightState.update { current ->
            if (now - current.lastAhrs2HeadingMs > HEADING_FALLBACK_STALE_MS) {
                current.updateTelemetry(heading = headingDeg)
            } else {
                current
            }
        }
    }

    private fun processAhrs2(message: MavlinkMessage) {
        // AHRS2 wire layout (ArduPilot, msg id 178):
        // roll(f32)@0  pitch(f32)@4  yaw(f32)@8  altitude(f32)@12  lat(i32)@16  lon(i32)@20
        // altitude is in METERS (MAVLink AHRS2 spec) relative to EKF origin —
        // used directly, exactly like the Windows app:
        //   self.altitude_AHRS2 = msg.altitude  (meters, no conversion)
        // ALT chip = AHRS2; AGL chip = RANGEFINDER (see processRangefinder).
        // yaw is the PRIMARY compass-heading source (see processGlobalPosition
        // for the fallback).
        val altitude = if (message.payload.size >= 16) {
            java.nio.ByteBuffer.wrap(message.payload, 12, 4)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).float
        } else {
            Float.NaN
        }
        val headingDeg = MavlinkProtocol.decodeAhrs2YawDeg(message.payload)
        Timber.d("AHRS2: altitude=%.2fm heading=%s", altitude, headingDeg)

        // Altitude and heading are independent: a bad altitude must not drop a
        // good heading, and vice versa.
        val altitudeOk = altitude.isFinite() && altitude >= -100f && altitude < 10000f
        if (!altitudeOk && headingDeg == null) return

        _flightState.update { current ->
            val next = current.updateTelemetry(
                altitude = if (altitudeOk) altitude else null,
                heading = headingDeg
            )
            if (headingDeg != null) {
                next.copy(lastAhrs2HeadingMs = System.currentTimeMillis())
            } else {
                next
            }
        }
    }

    private fun startHeartbeatWatchdog() {
        heartbeatWatchdogJob = scope.launch {
            while (true) {
                delay(1000)
                val linkState = link.currentState()
                _flightState.update { current ->
                    // The Bluetooth socket is the source of truth for the
                    // connection chip. Vehicle silence NEVER flips it red:
                    // this link routinely has multi-second heartbeat gaps
                    // (noise bursts) and the ground radio can stay connected
                    // while the drone is off. Silence only ages the live
                    // telemetry out to `--` (isTelemetryStale also requires a
                    // past heartbeat, so SIYI-style silent devices are fine).
                    val vehicleSilent = current.isTelemetryStale()
                    when {
                        // Link down: mirror the socket.
                        !linkState.isConnected() ->
                            current.copy(connectionState = linkState)
                        // Link up: chip mirrors the socket. Heals a stale
                        // Disconnected so a reconnect goes green immediately,
                        // even before the first heartbeat arrives — the old
                        // version needed this because the timeout branch wrote
                        // Disconnected under a live socket.
                        !current.connectionState.isConnected() ->
                            current.copy(connectionState = linkState)
                        // Socket alive, vehicle silent: keep the chip green,
                        // warn once, age live telemetry to `--`.
                        vehicleSilent -> {
                            if (!current.telemetryStale) {
                                Timber.w(
                                    "Vehicle silent past stale threshold - socket " +
                                        "still up, chip stays Connected, aging telemetry"
                                )
                            }
                            current.withAgedTelemetry()
                        }
                        // Telemetry resumed after an aged window.
                        current.telemetryStale -> {
                            Timber.i("Vehicle telemetry recovered")
                            current.copy(telemetryStale = false)
                        }
                        else -> current
                    }
                }
            }
        }
    }

    fun shutdown() {
        parseJob?.cancel()
        heartbeatWatchdogJob?.cancel()
        parseChannel.close()
    }
}