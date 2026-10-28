package com.dronegcs.app.data.bluetooth

import com.dronegcs.app.domain.model.ConnectionState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the honest send outcome: sendRaw used to return true
 * unconditionally (UNLIMITED channel never rejects), which made the
 * repository's retry path dead code and logged offline sends as "sent".
 */
class BluetoothLinkTest {

    @Test
    fun `sendRaw reports false while the link is not Connected`() {
        val link = BluetoothLink()
        assertFalse(link.sendRaw(byteArrayOf(1)))                                   // Disconnected
        link.publishState(ConnectionState.Connecting("d"))
        assertFalse(link.sendRaw(byteArrayOf(1)))                                   // Connecting
        link.publishState(ConnectionState.Error("x"))
        assertFalse(link.sendRaw(byteArrayOf(1)))                                   // Error
    }

    @Test
    fun `sendRaw reports true once Connected and the frame reaches the channel`() {
        val link = BluetoothLink()
        link.publishState(ConnectionState.Connected("drone", "AA:BB"))
        val frame = byteArrayOf(0xFD.toByte(), 0x01)
        assertTrue(link.sendRaw(frame))
        runBlocking {
            assertEquals(frame.toList(), link.outgoing.receive().toList())
        }
    }

    @Test
    fun `disconnecting stops accepting new frames`() {
        val link = BluetoothLink()
        link.publishState(ConnectionState.Connected("drone", "AA:BB"))
        assertTrue(link.sendRaw(byteArrayOf(1)))
        link.publishState(ConnectionState.Disconnected("radio gone"))
        assertFalse(link.sendRaw(byteArrayOf(2)))
    }
}
