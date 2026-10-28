package com.dronegcs.app.domain.protocol

import com.dronegcs.app.domain.model.Command
import com.dronegcs.app.domain.model.FlightState
import timber.log.Timber

/**
 * MAVLink protocol handler for encoding/decoding STATUSTEXT messages
 * Implements the exact protocol from the original Python code
 */
object MavlinkProtocol {

    // MAVLink v2 constants
    const val MAVLINK_STX = 0xFD
    const val MSG_ID_HEARTBEAT = 0
    const val MSG_ID_REQUEST_DATA_STREAM = 66
    const val MSG_ID_STATUSTEXT = 253
    const val MSG_ID_COMMAND_LONG = 76
    const val MSG_ID_COMMAND_ACK = 77
    private const val INCOMPAT_FLAG_SIGNED = 0x01
    private const val FRAME_HEADER_LEN = 10 // STX..msgid(3)
    private const val FRAME_CRC_LEN = 2
    private const val MAV_SEVERITY_INFO = 6
    private const val MAX_STATUSTEXT_LENGTH = 50
    // Rate limit for CRC-failure warnings: noise bursts on the radio link
    // produce hundreds of failures per second, which flooded logcat.
    private const val CRC_WARN_LOG_INTERVAL_MS = 10_000L

    // HEARTBEAT payload constants for a GCS source (type=MAV_TYPE_GCS,
    // autopilot=MAV_AUTOPILOT_INVALID, system_status=MAV_STATE_ACTIVE).
    private const val MAV_TYPE_GCS = 6
    private const val MAV_AUTOPILOT_INVALID = 8
    private const val MAV_STATE_ACTIVE = 4

    /** REQUEST_DATA_STREAM: ask for every message stream. */
    const val MAV_DATA_STREAM_ALL = 0

    // MAVLink Command IDs
    const val MAV_CMD_COMPONENT_ARM_DISARM = 400
    const val MAV_CMD_NAV_TAKEOFF = 22
    const val MAV_CMD_MISSION_START = 300
    const val MAV_CMD_NAV_RETURN_TO_LAUNCH = 20
    const val MAV_CMD_NAV_LAND = 21

    // GCS identity constants (same as dronekit/MAVLink defaults: 255/190).
    // ArduPilot runs as sysId=1 and IGNORES incoming frames whose sysId equals
    // its own — using 1 here was why phone commands never reached the FC.
    const val GCS_SYSTEM_ID = 255
    const val GCS_COMPONENT_ID = 190

    // SPP UUID for Bluetooth Classic
    const val SPP_UUID = "00001101-0000-1000-8000-00805F9B34FB"

    /**
     * Encode a STATUSTEXT message as MAVLink v2 frame
     * Returns byte array ready to send over Bluetooth SPP
     */
    fun encodeStatustext(text: String, severity: Int = MAV_SEVERITY_INFO): ByteArray {
        // Truncate to max length, handling UTF-8 properly
        val truncatedText = truncateUtf8(text, MAX_STATUSTEXT_LENGTH)
        val textBytes = truncatedText.toByteArray(charset = java.nio.charset.StandardCharsets.UTF_8)

        // Standard MAVLink v2 STATUSTEXT payload: severity (1 byte) + char[50]
        val payload = ByteArray(1 + MAX_STATUSTEXT_LENGTH)
        payload[0] = severity.toByte()
        textBytes.copyInto(payload, 1, 0, textBytes.size.coerceAtMost(MAX_STATUSTEXT_LENGTH))

        // GCS identity (255/190) — must NOT collide with the vehicle's sysId
        // (ArduPilot is sysId=1 and silently drops frames claiming its own).
        val frame = buildFrame(MSG_ID_STATUSTEXT, payload)

        Timber.d("Encoded STATUSTEXT: $truncatedText (${frame.size} bytes)")
        return frame
    }

    /**
     * Encode a GCS HEARTBEAT (msgId 0, 9-byte payload) as a MAVLink v2 frame.
     *
     * Mission Planner and dronekit both send this at 1 Hz the moment they
     * connect; the original Python app got it for free from dronekit and the
     * Kotlin port lost it. Without host TX the FC/SPP bridge never starts
     * streaming on a fresh pairing ("first-connect telemetry gate"), so the
     * repository enqueues this while the link is up.
     *
     * Payload: custom_mode(u32)=0, type=MAV_TYPE_GCS, autopilot=INVALID,
     * base_mode=0, system_status=ACTIVE, mavlink_version=3.
     */
    fun encodeHeartbeat(): ByteArray {
        val payload = ByteArray(9)
        // custom_mode u32 LE = 0 (already zero)
        payload[4] = MAV_TYPE_GCS.toByte()
        payload[5] = MAV_AUTOPILOT_INVALID.toByte()
        payload[6] = 0                   // base_mode
        payload[7] = MAV_STATE_ACTIVE.toByte()
        payload[8] = 3                   // mavlink_version
        val frame = buildFrame(MSG_ID_HEARTBEAT, payload)
        Timber.d("Encoded GCS HEARTBEAT (${frame.size} bytes)")
        return frame
    }

    /**
     * Encode REQUEST_DATA_STREAM (msgId 66, 6-byte payload) as a MAVLink v2 frame.
     *
     * Broadcast (target 0/0 by default) — the same request Mission Planner
     * sends on connect. [rateHz] is the requested rate for [streamId]
     * ([MAV_DATA_STREAM_ALL] = every message); [startStop] 1 = start.
     *
     * Wire order is NOT the XML field order: mavgen stable-sorts fields by
     * descending size, so req_message_rate (uint16) lands FIRST — pymavlink
     * native_format "<HBBBB". Reference frame asserted byte-for-byte against
     * pymavlink 2.4.43 in MavlinkProtocolTest.
     *
     * 2026-10-14: default rate dropped 4 Hz → 1 Hz. MAV_DATA_STREAM_ALL at
     * 4 Hz flooded the half-duplex radio with ~17 message types × 4 Hz ≈ 68
     * msg/s of FC telemetry, which — combined with the Jetson server's own TX
     * — congested the link and delayed FC HEARTBEAT delivery (the mode chip
     * only updates on HEARTBEAT custom_mode). 1 Hz still satisfies the §9b
     * first-connect handshake and cuts the flood ~4×.
     */
    fun encodeRequestDataStream(
        targetSystem: Int = 0,
        targetComponent: Int = 0,
        streamId: Int = MAV_DATA_STREAM_ALL,
        rateHz: Int = 1,
        startStop: Int = 1
    ): ByteArray {
        val payload = byteArrayOf(
            (rateHz and 0xFF).toByte(),          // req_message_rate (u16 LE)
            ((rateHz shr 8) and 0xFF).toByte(),
            targetSystem.toByte(),
            targetComponent.toByte(),
            streamId.toByte(),
            startStop.toByte()
        )
        val frame = buildFrame(MSG_ID_REQUEST_DATA_STREAM, payload)
        Timber.d("Encoded REQUEST_DATA_STREAM stream=$streamId rate=${rateHz}Hz start=$startStop (${frame.size} bytes)")
        return frame
    }

    /**
     * Encode a COMMAND_LONG message as MAVLink v2 frame
     * Standard MAVLink command for ARM/DISARM, TAKEOFF, RTL, etc.
     *
     * DEAD CODE — never called (HANDOFF §7: COMMAND_LONG would genuinely arm
     * and fly the vehicle; the send path is STATUSTEXT-only). Known landmine:
     * the payload below uses the XML field order, but mavgen's size-sorted
     * wire order is `param1-7, command, target_system, target_component,
     * confirmation` (`<fffffffHBBB`) — if this is ever enabled, fix the
     * payload order first or the FC will misdecode every field.
     */
    fun encodeCommandLong(
        command: Int,
        param1: Float = 0f,
        param2: Float = 0f,
        param3: Float = 0f,
        param4: Float = 0f,
        param5: Float = 0f,
        param6: Float = 0f,
        param7: Float = 0f,
        targetSystem: Int = 1,
        targetComponent: Int = 1,
        confirmation: Int = 0
    ): ByteArray {
        // COMMAND_LONG payload: target_system(1) target_component(1) command(2) confirmation(1) param1-7(4*7=28)
        // Total: 1+1+2+1+28 = 33 bytes
        val payload = ByteArray(33)
        var idx = 0
        payload[idx++] = targetSystem.toByte()
        payload[idx++] = targetComponent.toByte()
        payload[idx++] = (command and 0xFF).toByte()
        payload[idx++] = ((command shr 8) and 0xFF).toByte()
        payload[idx++] = confirmation.toByte()

        // param1-7 as float (4 bytes each, little endian)
        floatToBytes(param1).copyInto(payload, idx); idx += 4
        floatToBytes(param2).copyInto(payload, idx); idx += 4
        floatToBytes(param3).copyInto(payload, idx); idx += 4
        floatToBytes(param4).copyInto(payload, idx); idx += 4
        floatToBytes(param5).copyInto(payload, idx); idx += 4
        floatToBytes(param6).copyInto(payload, idx); idx += 4
        floatToBytes(param7).copyInto(payload, idx); idx += 4

        val frame = buildFrame(MSG_ID_COMMAND_LONG, payload)

        Timber.d("Encoded COMMAND_LONG: cmd=$command params=[$param1,$param2,$param3,$param4,$param5,$param6,$param7] (${frame.size} bytes)")
        return frame
    }

    private fun floatToBytes(value: Float): ByteArray {
        return java.nio.ByteBuffer.allocate(4)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putFloat(value)
            .array()
    }

    /**
     * Decode STATUSTEXT payload from received MAVLink message
     */
    fun decodeStatustextPayload(payload: ByteArray): String? {
        if (payload.size < 1) return null
        val severity = payload[0].toInt()
        // Accept ALL severities — the FC replies with WARNING/ERROR texts too and
        // dropping them hid real responses during live testing.

        val textBytes = payload.copyOfRange(1, payload.size)
        // Trim trailing nulls
        val endIndex = textBytes.indexOfFirst { it == 0.toByte() }.takeIf { it >= 0 } ?: textBytes.size
        return String(textBytes.copyOfRange(0, endIndex), java.nio.charset.StandardCharsets.UTF_8)
    }

    /**
     * Parse state string from STATUSTEXT into FlightStateUpdate
     */
    fun parseStateString(text: String): FlightStateUpdate {
        val parts = text.replace(" ", "").split(",")
        var op: Int? = null
        var st: Int? = null
        var md: Int? = null
        var cls: Int? = null
        var spd: Float? = null
        var zoom: Float? = null
        var pitch: Float? = null
        var can: Int? = null

        for (p in parts) {
            if (!p.contains(":")) continue
            val (k, v) = p.split(":")
            when (k) {
                "Op" -> op = v.toIntOrNull()
                "St" -> st = v.toIntOrNull()
                "Md" -> md = v.toIntOrNull()
                "Cls" -> cls = v.toIntOrNull()
                "Spd" -> spd = v.toFloatOrNull()
                "Zoom" -> zoom = v.toFloatOrNull()
                "Pitch" -> pitch = v.toFloatOrNull()
                "Can" -> can = v.toIntOrNull()
            }
        }

        return FlightStateUpdate(op, st, md, cls, spd, zoom, pitch, can)
    }

    /**
     * Parse MAVLink message from raw bytes (simplified parser for STATUSTEXT and telemetry)
     * This is a minimal implementation - for full MAVLink parsing use mavlink-kotlin library
     */
    fun parseMavlinkMessage(buffer: ByteArray): MavlinkMessage? {
        // Never let malformed serial data crash the app
        return try {
            parseMavlinkMessageInternal(buffer)
        } catch (e: Exception) {
            Timber.w(e, "Malformed MAVLink frame discarded")
            null
        }
    }

    /**
     * Parse ONE MAVLink v2 frame whose header starts at [startIdx], reading
     * straight out of [buffer] between [startIdx] and [endExclusive] — no
     * copy of the frame prefix, no STX rescan (the repository's parse loop
     * already located the STX). The payload is the only allocation (a copy of
     * exactly payloadLen bytes, as [MavlinkMessage] owns its payload).
     *
     * Returns null for a false STX, a partial frame, an unsupported signed
     * frame, or a CRC failure — the caller then resyncs by advancing past
     * this STX candidate.
     */
    fun parseFrameAt(buffer: ByteArray, startIdx: Int, endExclusive: Int = buffer.size): MavlinkMessage? {
        return try {
            parseFrameAtInternal(buffer, startIdx, endExclusive)
        } catch (e: Exception) {
            Timber.w(e, "Malformed MAVLink frame discarded")
            null
        }
    }

    private fun parseMavlinkMessageInternal(buffer: ByteArray): MavlinkMessage? {
        // Find STX (0xFD, MAVLink v2)
        var startIdx = -1
        for (i in buffer.indices) {
            if ((buffer[i].toInt() and 0xFF) == MAVLINK_STX) {
                startIdx = i
                break
            }
        }
        if (startIdx == -1) return null
        return parseFrameAtInternal(buffer, startIdx, buffer.size)
    }

    private fun parseFrameAtInternal(buffer: ByteArray, startIdx: Int, endExclusive: Int): MavlinkMessage? {
        if (startIdx < 0 || startIdx >= endExclusive) return null
        if ((buffer[startIdx].toInt() and 0xFF) != MAVLINK_STX) return null
        val remaining = endExclusive - startIdx

        // Standard MAVLink v2 frame:
        // STX(1) len(1) incompat(1) compat(1) seq(1) sysid(1) compid(1) msgid(3) payload(len) crc(2)
        if (remaining < FRAME_HEADER_LEN + FRAME_CRC_LEN) return null

        val payloadLen = buffer[startIdx + 1].toInt() and 0xFF
        val incompatFlags = buffer[startIdx + 2].toInt() and 0xFF

        // Signed payloads are not supported -> skip this frame
        if (incompatFlags and INCOMPAT_FLAG_SIGNED != 0) {
            Timber.d("Skipping signed MAVLink frame")
            return null
        }

        val totalLen = FRAME_HEADER_LEN + payloadLen + FRAME_CRC_LEN
        if (remaining < totalLen) return null // partial frame - caller resyncs on next STX

        val seq = buffer[startIdx + 4].toInt() and 0xFF
        val sysId = buffer[startIdx + 5].toInt() and 0xFF
        val compId = buffer[startIdx + 6].toInt() and 0xFF

        val msgId = (buffer[startIdx + 7].toInt() and 0xFF) or
                    ((buffer[startIdx + 8].toInt() and 0xFF) shl 8) or
                    ((buffer[startIdx + 9].toInt() and 0xFF) shl 16)

        val payloadStart = startIdx + FRAME_HEADER_LEN
        val payload = buffer.copyOfRange(payloadStart, payloadStart + payloadLen)

        val crcReceived = (buffer[payloadStart + payloadLen].toInt() and 0xFF) or
                          ((buffer[payloadStart + payloadLen + 1].toInt() and 0xFF) shl 8)

        // CRC covers len..payload (everything except STX), plus CRC_EXTRA bytes
        val crcCalculated = calculateCrc(buffer, startIdx + 1, payloadStart + payloadLen, msgId)

        if (crcReceived != crcCalculated) {
            warnCrcMismatch(msgId)
            return null
        }

        return MavlinkMessage(seq, sysId, compId, msgId, payload)
    }

    // --- Telemetry field decoders ---

    /**
     * AHRS2.yaw -> compass degrees.
     *
     * Wire layout (msg id 178): roll(f32)@0 pitch(f32)@4 yaw(f32)@8
     * altitude(f32)@12 lat(i32)@16 lon(i32)@20 status(u8)@24.
     *
     * yaw is radians, -pi..pi, 0 = north, positive = clockwise, which maps
     * directly onto compass degrees. Returns null when the payload is too
     * short or the value is not finite / absurd, so one garbage frame cannot
     * poison the heading chip.
     */
    internal fun decodeAhrs2YawDeg(payload: ByteArray): Float? {
        if (payload.size < 12) return null
        val yaw = java.nio.ByteBuffer.wrap(payload, 8, 4)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN).float
        if (!yaw.isFinite() || kotlin.math.abs(yaw) > 4f * Math.PI) return null
        val deg = Math.toDegrees(yaw.toDouble()).toFloat().rem(360f)
        return if (deg < 0f) deg + 360f else deg
    }

    /**
     * GLOBAL_POSITION_INT.hdg -> compass degrees.
     *
     * Wire layout tail: vx(i16)@20 vy(i16)@22 vz(i16)@24 hdg(u16)@26,
     * centidegrees, 0xFFFF = "unknown" per the MAVLink spec.
     * Returns null for short payloads or the unknown sentinel.
     */
    internal fun decodeGlobalPositionHdgDeg(payload: ByteArray): Float? {
        if (payload.size < 28) return null
        val raw = (payload[26].toInt() and 0xFF) or
                  ((payload[27].toInt() and 0xFF) shl 8)
        if (raw == 0xFFFF) return null
        return raw / 100f
    }

    // --- Private helpers ---

    /**
     * Assemble a MAVLink v2 frame around [payload] with the GCS identity
     * (sysId 255 / compId 190, no signing) and the X.25 CRC + CRC_EXTRA:
     * STX len incompat compat seq sysid compid msgid(3) payload crc(2).
     * Every encoder (STATUSTEXT, HEARTBEAT, REQUEST_DATA_STREAM,
     * COMMAND_LONG) goes through here so the header path cannot drift.
     */
    private fun buildFrame(msgId: Int, payload: ByteArray): ByteArray {
        val seq = nextSequence()
        val msgLen = payload.size
        val frame = ByteArray(FRAME_HEADER_LEN + msgLen + FRAME_CRC_LEN)
        var idx = 0

        frame[idx++] = MAVLINK_STX.toByte()
        frame[idx++] = (msgLen and 0xFF).toByte() // single-byte length (v2)
        frame[idx++] = 0                           // incompat flags (no signing)
        frame[idx++] = 0                           // compat flags
        frame[idx++] = seq.toByte()
        frame[idx++] = GCS_SYSTEM_ID.toByte()
        frame[idx++] = GCS_COMPONENT_ID.toByte()

        frame[idx++] = (msgId and 0xFF).toByte()
        frame[idx++] = ((msgId shr 8) and 0xFF).toByte()
        frame[idx++] = ((msgId shr 16) and 0xFF).toByte()

        payload.copyInto(frame, idx)
        idx += payload.size

        val crc = calculateCrc(frame, 1, idx, msgId)
        frame[idx++] = (crc and 0xFF).toByte()
        frame[idx++] = ((crc shr 8) and 0xFF).toByte()
        return frame
    }

    private var sequenceCounter = 0
    private fun nextSequence(): Int {
        sequenceCounter = (sequenceCounter + 1) % 256
        return sequenceCounter
    }

    /**
     * Test seam: force the NEXT frame's sequence number so encoded frames can
     * be compared byte-for-byte against externally generated reference frames
     * (pymavlink). Never called from app code.
     */
    internal fun setNextSequenceForTest(seq: Int) {
        sequenceCounter = ((seq % 256) - 1 + 256) % 256
    }

    // Rate-limited CRC-failure logging: the first failure of a quiet period
    // logs immediately, then at most one summary per interval with a count.
    private var crcFailCount = 0
    private var crcFailLastLogMs = 0L

    private fun warnCrcMismatch(msgId: Int) {
        crcFailCount++
        val now = System.currentTimeMillis()
        if (now - crcFailLastLogMs >= CRC_WARN_LOG_INTERVAL_MS) {
            Timber.w("CRC mismatch x$crcFailCount since last log (last msgId=$msgId)")
            crcFailCount = 0
            crcFailLastLogMs = now
        }
    }

    private fun truncateUtf8(text: String, maxBytes: Int): String {
        val bytes = text.toByteArray(charset = java.nio.charset.StandardCharsets.UTF_8)
        if (bytes.size <= maxBytes) return text
        return String(bytes.copyOfRange(0, maxBytes), java.nio.charset.StandardCharsets.UTF_8)
    }

    // X.25 CRC (used by MAVLink)
    private fun calculateCrc(buffer: ByteArray, start: Int, endExclusive: Int, msgId: Int): Int {
        var crc = 0xFFFF
        val crcExtra = getCrcExtra(msgId)

        for (i in start until endExclusive) {
            val data = buffer[i].toInt() and 0xFF
            crc = crcXor(crc, data)
        }

        // CRC_EXTRA is a SINGLE byte (uint8_t) - official mavlink_checksum() adds it once.
        // Accumulating a second (high) byte here silently breaks every real-world frame.
        crc = crcXor(crc, crcExtra and 0xFF)

        return crc
    }

    private fun crcXor(crc: Int, data: Int): Int {
        var c = crc xor data
        repeat(8) {
            if ((c and 1) != 0) {
                c = (c shr 1) xor 0x8408
            } else {
                c = c shr 1
            }
        }
        return c
    }

    private fun getCrcExtra(msgId: Int): Int = MavlinkCrcExtra.forMessageId(msgId)
}

/**
 * Parsed MAVLink message
 */
data class MavlinkMessage(
    val seq: Int,
    val sysId: Int,
    val compId: Int,
    val msgId: Int,
    val payload: ByteArray
)

/**
 * Update object for FlightState from STATUSTEXT parsing
 */
data class FlightStateUpdate(
    val op: Int? = null,
    val st: Int? = null,
    val md: Int? = null,
    val cls: Int? = null,
    val spd: Float? = null,
    val zoom: Float? = null,
    val pitch: Float? = null,
    val can: Int? = null
)