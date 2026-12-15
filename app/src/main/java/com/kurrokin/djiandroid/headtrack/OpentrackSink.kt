package com.kurrokin.djiandroid.headtrack

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Sends head pose to opentrack's UDP input (6 doubles: x, y, z, yaw, pitch, roll),
 * so a simulator running on the phone that speaks the opentrack protocol can be
 * looked around with the chosen head source.
 */
class OpentrackSink(host: String = "127.0.0.1", private val port: Int = 4242) {
    private val address = InetAddress.getByName(host)
    private val socket = DatagramSocket()
    private val buf = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)

    fun send(pose: HeadPose) {
        buf.clear()
        buf.putDouble(0.0); buf.putDouble(0.0); buf.putDouble(0.0)       // x, y, z
        buf.putDouble(pose.yaw.toDouble())
        buf.putDouble(pose.pitch.toDouble())
        buf.putDouble(pose.roll.toDouble())
        try {
            socket.send(DatagramPacket(buf.array(), 48, address, port))
        } catch (_: Exception) { /* sim not listening yet */ }
    }

    fun close() { try { socket.close() } catch (_: Exception) {} }
}
