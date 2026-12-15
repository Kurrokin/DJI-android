package com.kurrokin.djiandroid

import com.kurrokin.djiandroid.eyepiece.EyepieceProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EyepieceProtocolTest {

    @Test
    fun streamHeaderIsEightBytesWithMagic() {
        val msg = EyepieceProtocol.streamMsg(1920, 1080, 100, EyepieceProtocol.CODEC_H264)
        assertEquals(EyepieceProtocol.HDR_SIZE + 8, msg.size)
        assertEquals('E'.code, msg[0].toInt())
        assertEquals('P'.code, msg[1].toInt())
        assertEquals(EyepieceProtocol.STREAM, msg[2].toInt())
        // width little-endian at offset 8
        val b = ByteBuffer.wrap(msg, 8, 4).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1920, b.short.toInt())
        assertEquals(1080, b.short.toInt())
    }

    @Test
    fun videoFlagsKeyframeBit() {
        val key = EyepieceProtocol.videoMsg(byteArrayOf(0, 0, 1, 9), 123, true)
        val non = EyepieceProtocol.videoMsg(byteArrayOf(0, 0, 1, 9), 123, false)
        assertEquals(EyepieceProtocol.FLAG_KEY, key[3].toInt() and 0xFF)
        assertEquals(0, non[3].toInt() and 0xFF)
    }

    @Test
    fun readerReassemblesPoseRoundTrip() {
        // Build a POSE message by hand and feed it in two chunks.
        val body = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        body.putLong(42L); body.putFloat(10f); body.putFloat(-5f); body.putFloat(2.5f)
        body.put(1.toByte()); body.put(0.toByte()); body.putShort(0.toShort())
        val hdr = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put('E'.code.toByte()); hdr.put('P'.code.toByte())
        hdr.put(EyepieceProtocol.POSE.toByte()); hdr.put(0.toByte())
        hdr.putInt(24)
        val full = hdr.array() + body.array()

        val reader = EyepieceProtocol.Reader()
        assertTrue(reader.feed(full.copyOfRange(0, 5)).isEmpty())
        val msgs = reader.feed(full.copyOfRange(5, full.size))
        assertEquals(1, msgs.size)
        val pose = EyepieceProtocol.parsePose(msgs[0].payload)!!
        assertEquals(42L, pose.tDevUs)
        assertEquals(10f, pose.yaw, 0.001f)
        assertEquals(-5f, pose.pitch, 0.001f)
        assertEquals(1, pose.active)
    }

    @Test
    fun readerResyncsOnGarbage() {
        val reader = EyepieceProtocol.Reader()
        reader.feed(byteArrayOf(0x00, 0x7F, 0x12)) // garbage, no EP magic yet
        val ping = EyepieceProtocol.pingMsg(7)
        val msgs = reader.feed(ping)
        assertEquals(1, msgs.size)
        assertEquals(EyepieceProtocol.PING, msgs[0].type)
    }
}
