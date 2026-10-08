package com.dronegcs.app.ui.components.controls

import org.junit.Assert.assertEquals
import org.junit.Test

class PitchTapStepTest {

    @Test
    fun `wide angle taps move 3 degrees`() {
        assertEquals(3f, pitchTapStepDeg(1f))
        assertEquals(3f, pitchTapStepDeg(2f))   // boundary inclusive
        assertEquals(3f, pitchTapStepDeg(0.5f)) // defensive: below range still coarse
    }

    @Test
    fun `mid zoom taps move 2 degrees`() {
        assertEquals(2f, pitchTapStepDeg(2.1f))
        assertEquals(2f, pitchTapStepDeg(3.5f))
        assertEquals(2f, pitchTapStepDeg(4.9f))
    }

    @Test
    fun `zoom 5 and above taps move exactly 1 degree`() {
        assertEquals(1f, pitchTapStepDeg(5f))   // boundary: steps become 1
        assertEquals(1f, pitchTapStepDeg(7.4f))
        assertEquals(1f, pitchTapStepDeg(10f))  // top of the zoom range
    }

    @Test
    fun `step never exceeds 3 or drops below 1`() {
        var z = 1f
        while (z <= 10f) {
            val step = pitchTapStepDeg(z)
            val msg = "zoom=$z step=$step"
            assertEquals(msg, true, step >= 1f)
            assertEquals(msg, true, step <= 3f)
            assertEquals(msg, true, step == step.toInt().toFloat())
            z += 0.25f
        }
    }
}
