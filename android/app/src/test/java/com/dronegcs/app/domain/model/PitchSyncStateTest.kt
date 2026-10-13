package com.dronegcs.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class PitchSyncStateTest {

    @Test
    fun `lagged echo does not revert the optimistic display`() {
        val s = PitchSyncState(39f)
        assertTrue(s.localChange(36f, isRamping = false))   // tap 39 -> 36
        s.onEcho(39f)                                        // stale echo of the previous value
        assertEquals(36f, s.display, 0f)                     // display must NOT snap back to 39
        assertEquals(36f, s.pending!!, 0.001f)               // still waiting for confirmation
    }

    @Test
    fun `tap after a lagged echo is never suppressed`() {
        // The original bug: revert made display=39 while lastSent=36, so the
        // next 39->36 tap hit the 1-degree throttle and sent nothing.
        val s = PitchSyncState(39f)
        assertTrue(s.localChange(36f, isRamping = false))
        s.onEcho(39f)                                        // stale, ignored
        assertTrue(s.localChange(33f, isRamping = false))    // next tap must go out
        assertEquals(33f, s.pending!!, 0.001f)
    }

    @Test
    fun `matching echo confirms the pending send`() {
        val s = PitchSyncState(39f)
        assertTrue(s.localChange(36f, isRamping = false))
        s.onEcho(36f)
        assertNull(s.pending)
        assertEquals(36f, s.display, 0f)
        assertEquals(36f, s.lastSent, 0f)
        assertTrue(s.localChange(33f, isRamping = false))    // throttle base in sync
    }

    @Test
    fun `echo while idle is authoritative`() {
        // Gimbal moved by RC / operator: no pending tap, echo wins.
        val s = PitchSyncState(0f)
        s.onEcho(67f)
        assertEquals(67f, s.display, 0f)
        assertEquals(67f, s.lastSent, 0f)
    }

    @Test
    fun `timeout accepts the last echo as truth`() {
        val s = PitchSyncState(39f)
        assertTrue(s.localChange(36f, isRamping = false))
        s.onEcho(39f)                                        // stale echo kept as lastEcho
        s.onPendingTimeout(36f)                              // command never confirmed
        assertEquals(39f, s.display, 0f)                     // truth wins
        assertEquals(39f, s.lastSent, 0f)
        assertNull(s.pending)
        assertTrue(s.localChange(36f, isRamping = false))    // and taps still send
    }

    @Test
    fun `timeout for an already superseded pending is ignored`() {
        val s = PitchSyncState(39f)
        assertTrue(s.localChange(36f, isRamping = false))
        assertTrue(s.localChange(33f, isRamping = false))    // newer tap, newer pending
        s.onPendingTimeout(36f)                              // stale expected value
        assertEquals(33f, s.display, 0f)
        assertEquals(33f, s.pending!!, 0.001f)
    }

    @Test
    fun `ramp sends every half-degree step while taps need a full degree`() {
        val s = PitchSyncState(10f)
        assertTrue(s.localChange(10.5f, isRamping = true))   // ramp bypasses throttle
        s.onEcho(10.5f)
        assertFalse(s.localChange(11f, isRamping = false))   // 0.5 tap: suppressed
        assertTrue(s.localChange(11.5f, isRamping = false))  // >= 1 degree: sent
    }

    @Test
    fun `initial pitch outside the limits is clamped`() {
        assertEquals(90f, PitchSyncState(95f).display, 0.001f)
        assertEquals(90f, PitchSyncState(95f).lastSent, 0.001f)
        assertEquals(-90f, PitchSyncState(-95f).display, 0.001f)
    }

    @Test
    fun `echo outside the limits is clamped`() {
        val s = PitchSyncState(0f)
        s.onEcho(91f)
        assertEquals(90f, s.display, 0.001f)
        assertEquals(90f, s.lastSent, 0.001f)
        s.onEcho(-120f)
        assertEquals(-90f, s.display, 0.001f)
    }

    @Test
    fun `local change outside the limits is clamped before send`() {
        val s = PitchSyncState(0f)
        assertTrue(s.localChange(120f, isRamping = false))
        assertEquals(90f, s.display, 0.001f)
        assertEquals(90f, s.pending!!, 0.001f)
        // already at the limit: a further out-of-range tap must not re-send
        assertFalse(s.localChange(130f, isRamping = false))
        // a clamped echo confirms the clamped pending
        s.onEcho(90f)
        assertNull(s.pending)
    }
}
