package com.dronegcs.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the MK15 zoom bug of 2026-10-28: pressing zoom-out
 * while the tracker held its own locked value made the raw-echo pill snap
 * straight back ("returns to its initial state, under its own control"),
 * and floor presses re-sent `Zoom:1.0` on every tap.
 */
class ZoomSyncStateTest {

    @Test
    fun `zoom-out at the floor sends nothing`() {
        val s = ZoomSyncState(1f)
        assertFalse(s.localChange(-1f))
        assertEquals(1f, s.display, 0f)
        assertNull(s.pending)
    }

    @Test
    fun `zoom-in from the floor sends and sets pending`() {
        val s = ZoomSyncState(1f)
        assertTrue(s.localChange(1f))
        assertEquals(2f, s.display, 0f)
        assertEquals(2f, s.pending!!, 0.001f)
    }

    @Test
    fun `lagged echo does not revert the optimistic display`() {
        val s = ZoomSyncState(3f)
        assertTrue(s.localChange(-1f))                 // press out: 3 -> 2
        s.onEcho(3f)                                   // stale echo of the old value
        assertEquals(2f, s.display, 0f)                // must NOT snap back to 3
        assertEquals(2f, s.pending!!, 0.001f)          // still waiting for confirmation
        assertFalse(s.droneHolds)                      // not yet known to be rejected
    }

    @Test
    fun `matching echo confirms the pending send`() {
        val s = ZoomSyncState(3f)
        assertTrue(s.localChange(-1f))
        s.onEcho(2f)
        assertNull(s.pending)
        assertEquals(2f, s.display, 0f)
        assertEquals(2f, s.lastSent, 0f)
        assertFalse(s.droneHolds)
        assertTrue(s.localChange(-1f))                 // send base in sync
    }

    @Test
    fun `tracker clamp after the timeout flags droneHolds and shows the drone value`() {
        // The exact MK15 sequence: send Zoom:2.0, drone echoes Zoom:3
        // forever (tracker's locked value) until the confirmation timeout.
        val s = ZoomSyncState(3f)
        assertTrue(s.localChange(-1f))                 // display 2, pending 2
        s.onEcho(3f)                                   // drone keeps its own 3
        assertEquals(2f, s.display, 0f)                // optimistic during grace
        s.onPendingTimeout(2f)
        assertEquals(3f, s.display, 0f)                // truth accepted
        assertTrue(s.droneHolds)                       // AUTO hint on
        assertFalse(s.pending == 2f)
    }

    @Test
    fun `next press after a clamp takes ownership back and clears the hint`() {
        val s = ZoomSyncState(3f)
        s.localChange(-1f)
        s.onPendingTimeout(2f)                         // clamp: droneHolds = true
        assertTrue(s.droneHolds)
        s.localChange(-1f)                             // operator presses again
        assertFalse(s.droneHolds)
        assertEquals(2f, s.pending!!, 0.001f)
    }

    @Test
    fun `drone finally taking our value releases the hint`() {
        val s = ZoomSyncState(3f)
        s.localChange(-1f)
        s.onPendingTimeout(2f)
        assertTrue(s.droneHolds)
        s.onEcho(3f)                                   // idle: follows the camera...
        assertEquals(3f, s.display, 0f)
        assertTrue(s.droneHolds)                       // ...but still drone-owned
        s.onEcho(2f)                                   // drone finally accepts ours
        assertFalse(s.droneHolds)
        assertEquals(2f, s.display, 0f)
    }

    @Test
    fun `drone re-asserting its zoom after confirming ours flags the hint`() {
        // Live MK15 timeline 15:05:07→15:05:08: the drone confirmed Zoom:1,
        // then the tracker yanked the camera back to its own Zoom:3 while
        // idle — the pill must show AUTO, not silently revert.
        val s = ZoomSyncState(3f)
        assertTrue(s.localChange(-1f))                 // press out: 3 -> 2
        s.onEcho(2f)                                   // confirmed
        assertNull(s.pending)
        assertFalse(s.droneHolds)
        s.onEcho(1f)                                   // second press confirmed too
        s.onEcho(3f)                                   // tracker re-asserts its own value
        assertEquals(3f, s.display, 0f)
        assertTrue(s.droneHolds)                       // AUTO hint on
    }

    @Test
    fun `no operator press means drone zoom moves never flag the hint`() {
        val s = ZoomSyncState(1f)
        s.onEcho(3f)                                   // tracker auto-zoom on acquire
        assertEquals(3f, s.display, 0f)
        assertFalse(s.droneHolds)                      // nothing was overridden
    }

    @Test
    fun `tracking ending clears droneHolds`() {
        val s = ZoomSyncState(3f)
        s.localChange(-1f)
        s.onPendingTimeout(2f)
        assertTrue(s.droneHolds)
        s.onTrackingChanged(false)
        assertFalse(s.droneHolds)
    }

    @Test
    fun `reset at floor sends nothing, reset from 3x sends 1x`() {
        val at1 = ZoomSyncState(1f)
        assertFalse(at1.localReset())
        assertEquals(1f, at1.display, 0f)
        assertNull(at1.pending)

        val s = ZoomSyncState(3f)
        assertTrue(s.localReset())
        assertEquals(1f, s.display, 0f)
        assertEquals(1f, s.pending!!, 0.001f)
    }

    @Test
    fun `echoes are clamped to the hard zoom range`() {
        val s = ZoomSyncState(1f)
        s.onEcho(0.5f)
        assertEquals(MIN_ZOOM, s.display, 0f)
        s.onEcho(42f)
        assertEquals(MAX_ZOOM, s.display, 0f)
    }

    @Test
    fun `fractional drone echoes are accepted`() {
        // The tracker echoes fractional zoom mid-travel (Zoom:3.5 seen on MK15).
        val s = ZoomSyncState(3f)
        s.onEcho(3.5f)
        assertEquals(3.5f, s.display, 0.001f)
        assertTrue(s.localChange(1f))                  // 3.5 -> 4.5 still sends
        assertEquals(4.5f, s.pending!!, 0.001f)
    }
}
