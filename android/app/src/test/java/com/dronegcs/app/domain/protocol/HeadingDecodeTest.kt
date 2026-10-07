package com.dronegcs.app.domain.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Payload-level tests for the two compass-heading sources:
 * AHRS2.yaw (primary) and GLOBAL_POSITION_INT.hdg (stale-source fallback).
 */
class HeadingDecodeTest {

    // AHRS2 payload: roll@0 pitch@4 yaw@8 altitude@12 lat@16 lon@20 status@24
    private fun ahrs2Payload(yawRad: Float, altitude: Float = 10f): ByteArray {
        val b = ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN)
        b.putFloat(0, 0.1f)
        b.putFloat(4, -0.2f)
        b.putFloat(8, yawRad)
        b.putFloat(12, altitude)
        b.putInt(16, 0)
        b.putInt(20, 0)
        b.put(24, 1)
        return b.array()
    }

    // GLOBAL_POSITION_INT payload ends with vx@20 vy@22 vz@24 hdg@26 (centidegrees)
    private fun gpiPayload(hdgCentideg: Int): ByteArray {
        val b = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 0)      // time_boot_ms
        b.putInt(4, 0)      // lat
        b.putInt(8, 0)      // lon
        b.putInt(12, 0)     // alt
        b.putInt(16, 0)     // relative_alt
        b.putShort(20, 0)   // vx
        b.putShort(22, 0)   // vy
        b.putShort(24, 0)   // vz
        b.putShort(26, hdgCentideg.toShort())
        return b.array()
    }

    @Test
    fun `ahrs2 yaw zero is north`() {
        assertEquals(0f, MavlinkProtocol.decodeAhrs2YawDeg(ahrs2Payload(0f))!!, 0.001f)
    }

    @Test
    fun `ahrs2 yaw pi is south`() {
        assertEquals(180f, MavlinkProtocol.decodeAhrs2YawDeg(ahrs2Payload(Math.PI.toFloat()))!!, 0.01f)
    }

    @Test
    fun `ahrs2 yaw negative wraps into compass degrees`() {
        // -90 deg (west of north, counter-clockwise) -> 270 deg
        assertEquals(270f, MavlinkProtocol.decodeAhrs2YawDeg(ahrs2Payload(-Math.PI.toFloat() / 2f))!!, 0.01f)
    }

    @Test
    fun `ahrs2 yaw plus 90 is east`() {
        assertEquals(90f, MavlinkProtocol.decodeAhrs2YawDeg(ahrs2Payload(Math.PI.toFloat() / 2f))!!, 0.01f)
    }

    @Test
    fun `ahrs2 altitude still decodes alongside yaw`() {
        val payload = ahrs2Payload(yawRad = 0f, altitude = 42.5f)
        val altitude = ByteBuffer.wrap(payload, 12, 4).order(ByteOrder.LITTLE_ENDIAN).float
        assertEquals(42.5f, altitude, 0.001f)
        assertEquals(0f, MavlinkProtocol.decodeAhrs2YawDeg(payload)!!, 0.001f)
    }

    @Test
    fun `ahrs2 rejects short payload`() {
        assertNull(MavlinkProtocol.decodeAhrs2YawDeg(ByteArray(11)))
    }

    @Test
    fun `ahrs2 rejects non-finite and absurd yaw`() {
        assertNull(MavlinkProtocol.decodeAhrs2YawDeg(ahrs2Payload(Float.NaN)))
        assertNull(MavlinkProtocol.decodeAhrs2YawDeg(ahrs2Payload(Float.POSITIVE_INFINITY)))
        assertNull(MavlinkProtocol.decodeAhrs2YawDeg(ahrs2Payload(20f))) // way past +/-4pi rad
    }

    @Test
    fun `global position heading is centidegrees`() {
        assertEquals(183f, MavlinkProtocol.decodeGlobalPositionHdgDeg(gpiPayload(18300))!!, 0.001f)
        assertEquals(0f, MavlinkProtocol.decodeGlobalPositionHdgDeg(gpiPayload(0))!!, 0.001f)
        assertEquals(359.99f, MavlinkProtocol.decodeGlobalPositionHdgDeg(gpiPayload(35999))!!, 0.001f)
    }

    @Test
    fun `global position unknown heading sentinel decodes to null`() {
        assertNull(MavlinkProtocol.decodeGlobalPositionHdgDeg(gpiPayload(0xFFFF)))
    }

    @Test
    fun `global position rejects payload without the hdg field`() {
        assertNull(MavlinkProtocol.decodeGlobalPositionHdgDeg(ByteArray(27)))
    }
}
