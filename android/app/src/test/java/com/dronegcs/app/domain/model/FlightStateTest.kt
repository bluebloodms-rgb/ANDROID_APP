package com.dronegcs.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
