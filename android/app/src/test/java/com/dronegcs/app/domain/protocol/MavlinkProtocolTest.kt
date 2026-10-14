package com.dronegcs.app.domain.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MavlinkProtocolTest {

    @Test
    fun `encodeStatustext produces valid v2 frame structure`() {
        val frame = MavlinkProtocol.encodeStatustext("HELLO")

        assertEquals(MavlinkProtocol.MAVLINK_STX.toByte(), frame[0])
        // single-byte payload length: severity(1) + text(50)
        assertEquals(51, frame[1].toInt() and 0xFF)
        // incompat/compat flags zero (unsigned)
        assertEquals(0, frame[2].toInt())
        assertEquals(0, frame[3].toInt())
        // sysId and compId — GCS identity 255/190 (must not equal vehicle sysId=1)
        assertEquals(255, frame[5].toInt() and 0xFF)
        assertEquals(190, frame[6].toInt() and 0xFF)
        // msgId little endian 24-bit at offset 7
        val msgId = (frame[7].toInt() and 0xFF) or
            ((frame[8].toInt() and 0xFF) shl 8) or
            ((frame[9].toInt() and 0xFF) shl 16)
        assertEquals(253, msgId)
        // total size: header(10) + payload(51) + crc(2)
        assertEquals(63, frame.size)
    }

    @Test
    fun `encode then parse roundtrips payload`() {
        val text = "Op:1,St:1,Md:2,Cls:0"
        val frame = MavlinkProtocol.encodeStatustext(text)

        val message = MavlinkProtocol.parseMavlinkMessage(frame)

        assertNotNull(message)
        message!!
        assertEquals(253, message.msgId)
        assertEquals(6, message.payload[0].toInt()) // severity INFO
        val decoded = MavlinkProtocol.decodeStatustextPayload(message.payload)
        assertEquals(text, decoded)
    }

    @Test
    fun `parseMavlinkMessage tolerates leading garbage bytes`() {
        val frame = MavlinkProtocol.encodeStatustext("X")
        val noisy = byteArrayOf(0x00, 0x12, 0x34) + frame

        val message = MavlinkProtocol.parseMavlinkMessage(noisy)

        assertNotNull(message)
        assertEquals(253, message!!.msgId)
    }

    @Test
    fun `parseMavlinkMessage tolerates trailing garbage bytes`() {
        val frame = MavlinkProtocol.encodeStatustext("X") + byteArrayOf(0x55, 0x66)

        val message = MavlinkProtocol.parseMavlinkMessage(frame)

        assertNotNull(message)
        assertEquals(253, message!!.msgId)
    }

    @Test
    fun `parseMavlinkMessage rejects corrupted crc`() {
        val frame = MavlinkProtocol.encodeStatustext("CRC")
        frame[frame.size - 2] = (frame[frame.size - 2] + 1).toByte()

        assertNull(MavlinkProtocol.parseMavlinkMessage(frame))
    }

    @Test
    fun `parseMavlinkMessage never crashes on random bytes`() {
        val rng = java.util.Random(42)
        repeat(1000) {
            val bytes = ByteArray(rng.nextInt(80))
            rng.nextBytes(bytes)
            // must not throw - may return a message or null
            MavlinkProtocol.parseMavlinkMessage(bytes)
        }
    }

    @Test
    fun `parseMavlinkMessage returns null for empty or short buffer`() {
        assertNull(MavlinkProtocol.parseMavlinkMessage(ByteArray(0)))
        assertNull(MavlinkProtocol.parseMavlinkMessage(byteArrayOf(0xFD.toByte(), 0x01)))
    }

    @Test
    fun `parseMavlinkMessage handles partial frames without crash`() {
        val frame = MavlinkProtocol.encodeStatustext("PARTIAL")

        // every possible truncation must be safe
        for (cut in 1 until frame.size) {
            MavlinkProtocol.parseMavlinkMessage(frame.copyOfRange(0, cut))
        }
    }

    @Test
    fun `decodeStatustextPayload trims trailing nulls`() {
        val payload = ByteArray(20)
        payload[0] = 6.toByte()
        "AB".toByteArray().copyInto(payload, 1)

        assertEquals("AB", MavlinkProtocol.decodeStatustextPayload(payload))
    }

    @Test
    fun `decodeStatustextPayload accepts non-info severity`() {
        val payload = ByteArray(10)
        payload[0] = 3

        // Severity filtering was removed: FC replies with WARNING/ERROR texts too.
        assertEquals("", MavlinkProtocol.decodeStatustextPayload(payload))
    }

    @Test
    fun `parseStateString extracts all fields`() {
        val update = MavlinkProtocol.parseStateString(
            "Op:2,St:2,Md:1,Cls:2,Spd:21.5,Zoom:2.0,Pitch:-4.5,Can:1"
        )

        assertEquals(2, update.op)
        assertEquals(2, update.st)
        assertEquals(1, update.md)
        assertEquals(2, update.cls)
        assertEquals(21.5f, update.spd)
        assertEquals(2.0f, update.zoom)
        assertEquals(-4.5f, update.pitch)
        assertEquals(1, update.can)
    }

    @Test
    fun `parseStateString ignores unknown keys and garbage`() {
        val update = MavlinkProtocol.parseStateString("Foo:1, Op:3 , no-colon")

        assertEquals(3, update.op)
        assertNull(update.st)
        assertNull(update.md)
    }

    @Test
    fun `sequence counter wraps at 256`() {
        val sequences = mutableListOf<Int>()
        for (i in 0 until 257) {
            val frame = MavlinkProtocol.encodeStatustext("s")
            sequences.add(frame[4].toInt() and 0xFF)
        }
        // increments wrap modulo 256: sequence #257 equals sequence #1
        assertEquals(sequences[0], sequences[256])
    }

    // --- GCS link handshake frames (first-connect telemetry gate) ---

    @Test
    fun `encodeHeartbeat produces valid GCS HEARTBEAT structure`() {
        MavlinkProtocol.setNextSequenceForTest(0)
        val frame = MavlinkProtocol.encodeHeartbeat()

        assertEquals(MavlinkProtocol.MAVLINK_STX.toByte(), frame[0])
        // payload length: 9 bytes
        assertEquals(9, frame[1].toInt() and 0xFF)
        // incompat/compat flags zero (unsigned, no signing)
        assertEquals(0, frame[2].toInt())
        assertEquals(0, frame[3].toInt())
        // forced sequence number
        assertEquals(0, frame[4].toInt() and 0xFF)
        // GCS identity 255/190
        assertEquals(255, frame[5].toInt() and 0xFF)
        assertEquals(190, frame[6].toInt() and 0xFF)
        // msgId 0 (24-bit LE)
        assertEquals(0, frame[7].toInt() and 0xFF)
        assertEquals(0, frame[8].toInt() and 0xFF)
        assertEquals(0, frame[9].toInt() and 0xFF)
        // payload: custom_mode=0 (u32), type=GCS(6), autopilot=INVALID(8),
        // base_mode=0, system_status=ACTIVE(4), mavlink_version=3
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 0, 6, 8, 0, 4, 3),
            frame.copyOfRange(10, 19)
        )
        assertEquals(21, frame.size)

        // CRC validates: the frame parses back through our own decoder
        val message = MavlinkProtocol.parseMavlinkMessage(frame)
        assertNotNull(message)
        assertEquals(MavlinkProtocol.MSG_ID_HEARTBEAT, message!!.msgId)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0, 6, 8, 0, 4, 3), message.payload)
    }

    @Test
    fun `encodeHeartbeat matches pymavlink reference frame byte-for-byte`() {
        // Generated with pymavlink 2.4.43 (ardupilotmega dialect, v2 wire
        // protocol): MAVLink_heartbeat_message(type=6, autopilot=8,
        // base_mode=0, custom_mode=0, system_status=4, mavlink_version=3),
        // srcSystem=255, srcComponent=190, seq=0.
        val reference = byteArrayOf(
            0xFD.toByte(), 0x09, 0x00, 0x00, 0x00, 0xFF.toByte(), 0xBE.toByte(),
            0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x06, 0x08, 0x00, 0x04, 0x03,
            0x3D, 0x48
        )

        MavlinkProtocol.setNextSequenceForTest(0)
        assertArrayEquals(reference, MavlinkProtocol.encodeHeartbeat())
    }

    @Test
    fun `encodeRequestDataStream produces valid frame with uint16-first wire order`() {
        MavlinkProtocol.setNextSequenceForTest(0)
        val frame = MavlinkProtocol.encodeRequestDataStream()

        assertEquals(MavlinkProtocol.MAVLINK_STX.toByte(), frame[0])
        // 6-byte payload (req_message_rate is uint16, NOT uint8)
        assertEquals(6, frame[1].toInt() and 0xFF)
        assertEquals(255, frame[5].toInt() and 0xFF)
        assertEquals(190, frame[6].toInt() and 0xFF)
        // msgId 66
        val msgId = (frame[7].toInt() and 0xFF) or
            ((frame[8].toInt() and 0xFF) shl 8) or
            ((frame[9].toInt() and 0xFF) shl 16)
        assertEquals(MavlinkProtocol.MSG_ID_REQUEST_DATA_STREAM, msgId)

        // mavgen size-sorted wire order: rate(u16 LE), target_system,
        // target_component, req_stream_id, start_stop
        // 2026-10-14: default rate 4 Hz → 1 Hz (radio-flood fix, HANDOFF §11)
        assertArrayEquals(
            byteArrayOf(1, 0, 0, 0, 0, 1),
            frame.copyOfRange(10, 16)
        )
        assertEquals(18, frame.size)

        val message = MavlinkProtocol.parseMavlinkMessage(frame)
        assertNotNull(message)
        assertEquals(MavlinkProtocol.MSG_ID_REQUEST_DATA_STREAM, message!!.msgId)
        assertArrayEquals(byteArrayOf(1, 0, 0, 0, 0, 1), message.payload)
    }

    @Test
    fun `encodeRequestDataStream matches pymavlink reference frame byte-for-byte`() {
        // pymavlink 2.4.43: MAVLink_request_data_stream_message(
        // target_system=1, target_component=2, req_stream_id=3,
        // req_message_rate=0x1234, start_stop=1), seq=0. Confirms both the
        // "<HBBBB" field order and the X.25 CRC + CRC_EXTRA(148).
        val reference = byteArrayOf(
            0xFD.toByte(), 0x06, 0x00, 0x00, 0x00, 0xFF.toByte(), 0xBE.toByte(),
            0x42, 0x00, 0x00,
            0x34, 0x12, 0x01, 0x02, 0x03, 0x01,
            0x7C, 0x87.toByte()
        )

        MavlinkProtocol.setNextSequenceForTest(0)
        assertArrayEquals(
            reference,
            MavlinkProtocol.encodeRequestDataStream(
                targetSystem = 1,
                targetComponent = 2,
                streamId = 3,
                rateHz = 0x1234,
                startStop = 1
            )
        )
    }

    @Test
    fun `encodeRequestDataStream custom rate stays within u16`() {
        val frame = MavlinkProtocol.encodeRequestDataStream(rateHz = 300)

        // 300 Hz = 0x012C little endian
        assertArrayEquals(
            byteArrayOf(0x2C, 0x01, 0, 0, 0, 1),
            frame.copyOfRange(10, 16)
        )
        assertNotNull(MavlinkProtocol.parseMavlinkMessage(frame))
    }
}
