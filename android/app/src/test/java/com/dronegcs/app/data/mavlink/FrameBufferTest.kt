package com.dronegcs.app.data.mavlink

import com.dronegcs.app.domain.protocol.MavlinkProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the zero-copy parse pipeline: [FrameBuffer] reassembly +
 * [MavlinkProtocol.parseFrameAt]. Regression coverage for the O(N²) copy
 * pipeline (full-buffer copy per chunk + whole-tail copy per frame attempt).
 */
class FrameBufferTest {

    private fun frame(text: String): ByteArray = MavlinkProtocol.encodeStatustext(text)

    @Test
    fun `frame split across appends reassembles and parses`() {
        val f = frame("Op:1,St:1,Md:1")
        val fb = FrameBuffer()
        fb.append(f.copyOfRange(0, 7))   // header only — not parseable yet
        assertEquals(0, fb.indexOf(0xFD.toByte()))          // STX found at frame start
        assertNull("partial frame must not parse", MavlinkProtocol.parseFrameAt(fb.backing(), 0, fb.size))
        fb.append(f.copyOfRange(7, f.size))

        val msg = MavlinkProtocol.parseFrameAt(fb.backing(), 0, fb.size)
        assertNotNull(msg)
        assertEquals(MavlinkProtocol.MSG_ID_STATUSTEXT, msg!!.msgId)
    }

    @Test
    fun `leading garbage is skipped by indexOf and frame parses at its offset`() {
        val garbage = byteArrayOf(0x00, 0x11, 0x22)
        val f = frame("X")
        val fb = FrameBuffer()
        fb.append(garbage + f)

        val stx = fb.indexOf(0xFD.toByte(), 0)
        assertEquals(garbage.size, stx)
        val msg = MavlinkProtocol.parseFrameAt(fb.backing(), stx, fb.size)
        assertNotNull(msg)
    }

    @Test
    fun `parseFrameAt rejects partial frame crc failure and non-stx start`() {
        val f = frame("P")
        // partial: header claims more bytes than present
        assertNull(MavlinkProtocol.parseFrameAt(f.copyOfRange(0, 10), 0))
        // corrupted CRC
        val corrupt = f.copyOf()
        corrupt[corrupt.size - 1] = (corrupt[corrupt.size - 1] + 1).toByte()
        assertNull(MavlinkProtocol.parseFrameAt(corrupt, 0))
        // not an STX
        val notStx = byteArrayOf(0x00, 0x01, 0x02, 0x03)
        assertNull(MavlinkProtocol.parseFrameAt(notStx, 0))
    }

    @Test
    fun `parseFrameAt honors endExclusive for a partial tail frame`() {
        val f = frame("TAIL")
        // Full buffer but endExclusive cuts the frame short — must not parse,
        // even though the bytes technically exist beyond the window.
        assertNull(MavlinkProtocol.parseFrameAt(f, 0, f.size - 3))
        assertNotNull(MavlinkProtocol.parseFrameAt(f, 0, f.size))
    }

    @Test
    fun `back-to-back frames parse sequentially with compaction`() {
        val f1 = frame("Op:1,St:1")
        val f2 = frame("Md:1,Cls:0")
        val fb = FrameBuffer()
        fb.append(f1 + f2)

        val m1 = MavlinkProtocol.parseFrameAt(fb.backing(), 0, fb.size)
        assertNotNull(m1)
        val second = f1.size
        val m2 = MavlinkProtocol.parseFrameAt(fb.backing(), second, fb.size)
        assertNotNull(m2)

        // Consume the first frame and shift: the tail parses at offset 0.
        fb.compact(second)
        assertEquals(f2.size, fb.size)
        val m3 = MavlinkProtocol.parseFrameAt(fb.backing(), 0, fb.size)
        assertNotNull(m3)
    }

    @Test
    fun `compact keeps partial tail and flushes garbage floods`() {
        val fb = FrameBuffer()
        fb.append(frame("A"))
        fb.compact(3)                       // consumed a bogus prefix
        assertEquals(frame("A").size - 3, fb.size)

        fb.reset()
        fb.append(ByteArray(5_000))
        assertFalse("oversized tail must be flushed", fb.compact(1))
        assertEquals(0, fb.size)

        // compact(0) is a no-op (nothing consumed yet)
        fb.append(frame("B"))
        assertTrue(fb.compact(0))
        assertEquals(frame("B").size, fb.size)
    }

    @Test
    fun `buffer grows for bursts larger than the initial capacity`() {
        val fb = FrameBuffer(64)            // tiny initial capacity
        val big = ByteArray(3_000) { 0x00 } // no STX — just size pressure
        fb.append(big)
        assertEquals(3_000, fb.size)
        assertEquals(0x00.toByte(), fb[2_999])
        fb.append(ByteArray(5_000) { 0x01 })
        assertEquals(8_000, fb.size)
    }
}
