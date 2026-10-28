package com.dronegcs.app.data.mavlink

/**
 * A single reusable growable buffer for reassembling MAVLink frames across
 * Bluetooth read chunks, parsed IN PLACE.
 *
 * Replaces the old pipeline (a ByteArrayOutputStream that was fully copied to
 * an array on every read chunk, plus a `copyOfRange(offset, size)` of the
 * whole tail for every frame attempt inside the parse loop — O(N²) per
 * burst when the drone's telemetry arrives as back-to-back frames). The
 * repository now appends into this buffer, scans/parses against
 * [MavlinkProtocol.parseFrameAt] without copying anything, and shifts only
 * the unconsumed tail to the front ([compact]).
 *
 * NOT thread-safe by itself; the repository guards it with its parse lock.
 */
class FrameBuffer(initialCapacity: Int = 8 * 1024) {

    private var buf = ByteArray(initialCapacity)

    /** Number of valid bytes in [backing] (from index 0). */
    var size = 0
        private set

    /** Direct access for the zero-copy parser. Valid range: 0 until [size]. */
    fun backing(): ByteArray = buf

    operator fun get(index: Int): Byte {
        check(index in 0 until size) { "FrameBuffer index $index out of bounds (size=$size)" }
        return buf[index]
    }

    /** Append a read chunk. */
    fun append(bytes: ByteArray) {
        ensureCapacity(size + bytes.size)
        System.arraycopy(bytes, 0, buf, size, bytes.size)
        size += bytes.size
    }

    /** First index of [b] at or after [from], or -1. */
    fun indexOf(b: Byte, from: Int = 0): Int {
        var i = from
        while (i < size) {
            if (buf[i] == b) return i
            i++
        }
        return -1
    }

    /**
     * Consume the first [from] bytes, shifting the remainder to the front.
     * Returns true when the leftover was kept, false when it exceeded
     * [maxKeep] and was flushed instead (garbage-flood guard, so a noise
     * burst cannot pin megabytes of unparsed data in memory forever).
     */
    fun compact(from: Int, maxKeep: Int = MAX_KEEP_BYTES): Boolean {
        if (from <= 0) return true // nothing consumed — keep as is
        val keep = size - from
        return when {
            keep <= 0 -> {
                size = 0
                true
            }
            keep > maxKeep -> {
                size = 0
                false
            }
            else -> {
                System.arraycopy(buf, from, buf, 0, keep)
                size = keep
                true
            }
        }
    }

    fun reset() {
        size = 0
    }

    private fun ensureCapacity(needed: Int) {
        if (needed <= buf.size) return
        var newCap = buf.size
        while (newCap < needed) newCap = newCap shl 1
        buf = buf.copyOf(newCap)
    }

    companion object {
        /** Unparsed tail above this size is garbage, not a split frame. */
        const val MAX_KEEP_BYTES = 4_096
    }
}
