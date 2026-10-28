package com.dronegcs.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlightStateTest {

    @Test
    fun `heading defaults to null`() {
        val state = FlightState()
        assertNull(state.heading)
        assertNull(state.headingCardinal)
        assertEquals(0L, state.lastAhrs2HeadingMs)
    }

    @Test
    fun `updateTelemetry sets heading`() {
        val state = FlightState().updateTelemetry(heading = 91f)
        assertEquals(91f, state.heading!!, 0.001f)
        assertEquals("E", state.headingCardinal)
    }

    @Test
    fun `updateTelemetry with null heading keeps the previous value`() {
        val state = FlightState()
            .updateTelemetry(heading = 45f)
            .updateTelemetry(altitude = 12.5f)          // no heading passed
            .updateTelemetry(heading = null)            // explicit null
        assertEquals(45f, state.heading!!, 0.001f)
        assertEquals(12.5f, state.altitude!!, 0.001f)
        assertEquals("NE", state.headingCardinal)
    }

    @Test
    fun `other telemetry updates do not touch the primary-source clock`() {
        val state = FlightState()
            .updateTelemetry(heading = 100f)
            .copy(lastAhrs2HeadingMs = 1234L)
            .updateTelemetry(battery = 11.1f)
        assertEquals(1234L, state.lastAhrs2HeadingMs)
    }

    @Test
    fun `cardinal letter maps 16 points of the compass`() {
        fun cardinal(deg: Float) = FlightState(heading = deg).headingCardinal
        assertEquals("N", cardinal(0f))
        assertEquals("N", cardinal(11.2f))
        assertEquals("NNE", cardinal(11.3f))
        assertEquals("NE", cardinal(45f))
        assertEquals("E", cardinal(90f))
        assertEquals("S", cardinal(183f))
        assertEquals("W", cardinal(270f))
        assertEquals("N", cardinal(348.75f))
        assertEquals("N", cardinal(359f))
    }

    @Test
    fun `withAgedTelemetry drops live readings but keeps state fields`() {
        val state = FlightState()
            .updateTelemetry(battery = 22.2f, altitude = 100f, altitudeAgl = 12f,
                hdop = 0.9f, satellites = 14, heading = 45f)
            .copy(fcMode = 4, isArmed = true, lastAhrs2HeadingMs = 999L, mode = "GUIDED")
            .withAgedTelemetry()
        assertNull(state.battery)
        assertNull(state.altitude)
        assertNull(state.altitudeAgl)
        assertNull(state.hdop)
        assertNull(state.satellites)
        assertNull(state.heading)
        assertEquals(0L, state.lastAhrs2HeadingMs)
        assertTrue(state.telemetryStale)
        // State-like fields survive: last known mode is still the truth.
        assertEquals(4, state.fcMode)
        assertTrue(state.isArmed)
        assertEquals("GUIDED", state.mode)
        // Idempotent: aging an already-aged state changes nothing.
        assertEquals(state, state.withAgedTelemetry())
    }

    @Test
    fun `isTelemetryStale requires a past heartbeat and the full threshold`() {
        assertFalse("no heartbeat ever seen", FlightState().isTelemetryStale())
        assertFalse("fresh heartbeat",
            FlightState(lastHeartbeat = System.currentTimeMillis()).isTelemetryStale())
        assertFalse("heartbeat just past 5s (normal gap on this link)",
            FlightState(lastHeartbeat = System.currentTimeMillis() - 6_000).isTelemetryStale())
        assertTrue("silent past threshold",
            FlightState(lastHeartbeat = System.currentTimeMillis() - 11_000).isTelemetryStale())
    }

    @Test
    fun `updateFromMessage parses the full status text`() {
        val state = FlightState().updateFromMessage("Op:1,St:1,Md:1,Cls:0,Spd:19.0,Zoom:1.0,Pitch:0.0,Can:0")
        assertEquals(1, state.op)
        assertEquals(1, state.st)
        assertEquals(1, state.md)
        assertEquals(0, state.cls)
        assertEquals(19.0f, state.spd, 0.001f)
        assertEquals(1.0f, state.zoom!!, 0.001f)
        assertEquals(0.0f, state.pitch!!, 0.001f)
        assertEquals(0, state.can)
    }

    @Test
    fun `updateFromMessage keeps previous Zoom Pitch Can when a value is unparsable`() {
        // Regression for B8: a truncated/garbled status text used to NULL the
        // zoom and pitch (UI '--') and force Can to 0, erasing live readings.
        val state = FlightState(zoom = 1.5f, pitch = -20f, can = 1)
            .updateFromMessage("Zoom:abc,Pitch:,Can:x")
        assertEquals(1.5f, state.zoom!!, 0.001f)
        assertEquals(-20f, state.pitch!!, 0.001f)
        assertEquals(1, state.can)
    }

    @Test
    fun `updateFromMessage still applies real zero values for Can`() {
        // Keep-previous must not swallow a REAL Can:0.
        val state = FlightState(can = 1).updateFromMessage("Can:0")
        assertEquals(0, state.can)
    }
}
