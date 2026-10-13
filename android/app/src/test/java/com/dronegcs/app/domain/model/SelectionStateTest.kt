package com.dronegcs.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionStateTest {

    @Test
    fun `top-bar target follows the echo even while a bottom-menu tap is pending`() {
        val s = SelectionState()
        s.echoClass = 2                              // drone confirmed Car
        s.pendingTarget = Command.SetClass.TargetClass.PERSON   // menu tap in flight

        // Bottom menu shows the optimistic tap …
        assertEquals(1, s.target.cls)
        // … the top bar keeps reporting the echo.
        assertEquals(2, s.targetFromEcho.cls)
        assertEquals("Car", s.targetFromEcho.label)
    }

    @Test
    fun `top-bar target falls back to the first choice on unknown echo class`() {
        val s = SelectionState()
        s.echoClass = 7                              // never seen on the wire
        assertEquals(TARGET_CHOICES.first().cls, s.targetFromEcho.cls)
    }

    @Test
    fun `top-bar speed is the raw echo value`() {
        val s = SelectionState()
        s.echoSpeed = 24f                            // not one of the presets
        assertEquals(24f, s.echoSpeed, 0.001f)       // displayed verbatim, no preset fallback
    }
}
