package com.kurrokin.djiandroid

import com.kurrokin.djiandroid.duml.Duml
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DumlTest {

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun enablePacketMatchesKnownReferenceBytes() {
        // The canonical "enable ADB" frame from the public captures.
        val expected = hex("550e04662a1b112740076401349d")
        assertArrayEquals(expected, Duml.adbEnablePacket(0x2711))
    }

    @Test
    fun selfCheckPasses() {
        assertTrue(Duml.selfCheck())
    }

    @Test
    fun crc8MatchesHeaderOfReference() {
        // header = 55 0e 04 -> crc8 0x66
        assertEquals(0x66, Duml.crc8(byteArrayOf(0x55, 0x0e, 0x04)))
    }

    @Test
    fun framingRoundTripsThroughParser() {
        val pkt = Duml.identityPacket(0x2700)
        // byte 0 is the 0x55 magic, length byte includes full frame
        assertEquals(0x55, pkt[0].toInt() and 0xFF)
        val frames = Duml.iterFrames(pkt)
        assertEquals(1, frames.size)
        assertEquals(0x00, frames[0].cmdSet)
        assertEquals(0xFF, frames[0].cmdId)
    }

    @Test
    fun parsesModelFromIdentityReply() {
        val reply = "junk E3T ZV902 more".toByteArray(Charsets.US_ASCII)
        assertEquals("zv902", Duml.parseModel(reply))
        assertEquals("DJI Goggles 3", Duml.modelName(Duml.parseModel(reply)))
    }

    @Test
    fun parsesTwoBackToBackFrames() {
        val blob = Duml.adbEnablePacket(0x2711) + Duml.identityPacket(0x2700)
        val frames = Duml.iterFrames(blob)
        assertEquals(2, frames.size)
    }
}
