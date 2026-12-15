package com.kurrokin.djiandroid.eyepiece

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Eyepiece wire protocol — the link between this phone (sender) and the Eyepiece
 * receiver running on the (rooted) DJI Goggles 3.
 *
 * One TCP connection to 127.0.0.1:42420, carried over USB by an ADB port-forward.
 * Video goes phone -> goggles; head pose and stats come back on the same socket.
 * Every message is an 8-byte little-endian header
 *     'E' 'P' type flags u32_len
 * followed by the payload.
 *
 * Grounded in the public natartos/eyepiece proto.h and the shramko-goggles-link
 * ep_protocol.py (both AGPL-3.0). This is an independent Kotlin implementation of
 * the documented format; no upstream code is copied. See THIRD_PARTY.md.
 */
object EyepieceProtocol {

    const val PORT = 42420
    const val VERSION = 1
    const val MAX_PAYLOAD = 4 shl 20
    const val HDR_SIZE = 8

    // phone -> goggles
    const val VIDEO = 0x01
    const val PING = 0x02
    const val CTRL = 0x03
    const val STREAM = 0x04
    const val VIEW = 0x05
    // goggles -> phone
    const val POSE = 0x81
    const val PONG = 0x82
    const val LOG = 0x83
    const val FRAME = 0x84
    const val INFO = 0x85
    const val NEEDKEY = 0x88

    const val FLAG_KEY = 0x01

    const val CODEC_H264 = 0
    const val CODEC_HEVC = 1

    const val OP_RECENTER = 1
    const val OP_QUIT = 2
    const val OP_HEADTRACK = 3

    private fun buf(size: Int): ByteBuffer =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun header(type: Int, length: Int, flags: Int): ByteArray {
        val b = buf(HDR_SIZE)
        b.put('E'.code.toByte())
        b.put('P'.code.toByte())
        b.put(type.toByte())
        b.put(flags.toByte())
        b.putInt(length)
        return b.array()
    }

    /** STREAM: width, height, codec, fps — must be sent before any VIDEO. */
    fun streamMsg(width: Int, height: Int, fps: Int, codec: Int = CODEC_H264): ByteArray {
        val body = buf(8)
        body.putShort(width.toShort())
        body.putShort(height.toShort())
        body.put(codec.toByte())
        body.put(fps.toByte())
        body.putShort(0.toShort())    // rsv
        return header(STREAM, 8, 0) + body.array()
    }

    /** VIDEO: one Annex-B access unit with its pts. flags bit0 = keyframe. */
    fun videoMsg(accessUnit: ByteArray, ptsUs: Long, keyframe: Boolean, codec: Int = CODEC_H264): ByteArray {
        val meta = buf(12)
        meta.putLong(ptsUs)
        meta.put(codec.toByte())
        meta.put(0.toByte()); meta.put(0.toByte()); meta.put(0.toByte())   // rsv[3]
        val flags = if (keyframe) FLAG_KEY else 0
        val head = header(VIDEO, 12 + accessUnit.size, flags)
        val out = ByteArray(head.size + 12 + accessUnit.size)
        System.arraycopy(head, 0, out, 0, head.size)
        System.arraycopy(meta.array(), 0, out, head.size, 12)
        System.arraycopy(accessUnit, 0, out, head.size + 12, accessUnit.size)
        return out
    }

    fun pingMsg(tPcUs: Long): ByteArray {
        val body = buf(8); body.putLong(tPcUs)
        return header(PING, 8, 0) + body.array()
    }

    fun ctrlMsg(op: Int, arg: Int? = null): ByteArray {
        val body = if (arg == null) byteArrayOf(op.toByte()) else byteArrayOf(op.toByte(), arg.toByte())
        return header(CTRL, body.size, 0) + body
    }

    data class Pose(
        val tDevUs: Long,
        val yaw: Float,
        val pitch: Float,
        val roll: Float,
        val active: Int,
        val source: Int
    )

    /** POSE body: t_dev_us(u64) yaw(f32) pitch(f32) roll(f32) active(u8) source(u8) rsv(u16). */
    fun parsePose(payload: ByteArray): Pose? {
        if (payload.size < 24) return null
        val b = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val t = b.long
        val yaw = b.float
        val pitch = b.float
        val roll = b.float
        val active = b.get().toInt() and 0xFF
        val source = b.get().toInt() and 0xFF
        return Pose(t, yaw, pitch, roll, active, source)
    }

    data class Message(val type: Int, val flags: Int, val payload: ByteArray)

    /** Incremental parser for the goggles -> phone direction. */
    class Reader {
        private val buf = ArrayDeque<Byte>()

        fun feed(data: ByteArray, len: Int = data.size): List<Message> {
            for (i in 0 until len) buf.addLast(data[i])
            val out = ArrayList<Message>()
            while (buf.size >= HDR_SIZE) {
                val h = ByteArray(HDR_SIZE)
                var idx = 0
                for (b in buf) { h[idx++] = b; if (idx == HDR_SIZE) break }
                if (h[0].toInt() != 'E'.code || h[1].toInt() != 'P'.code) {
                    buf.removeFirst()   // resync
                    continue
                }
                val type = h[2].toInt() and 0xFF
                val flags = h[3].toInt() and 0xFF
                val length = ByteBuffer.wrap(h, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (length < 0 || length > MAX_PAYLOAD) { buf.removeFirst(); continue }
                if (buf.size < HDR_SIZE + length) break
                repeat(HDR_SIZE) { buf.removeFirst() }
                val payload = ByteArray(length)
                for (i in 0 until length) payload[i] = buf.removeFirst()
                out.add(Message(type, flags, payload))
            }
            return out
        }
    }
}
