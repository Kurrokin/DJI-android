package com.kurrokin.djiandroid.adb

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** ADB wire protocol: 24-byte message header + payload, all little-endian. */
object AdbProtocol {
    const val CNXN = 0x4e584e43
    const val AUTH = 0x48545541
    const val OPEN = 0x4e45504f
    const val OKAY = 0x59414b4f
    const val CLSE = 0x45534c43
    const val WRTE = 0x45545257

    const val A_VERSION = 0x01000000
    const val MAX_PAYLOAD = 256 * 1024

    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_RSAPUBLICKEY = 3

    const val HEADER_LENGTH = 24

    data class Message(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val payload: ByteArray
    )

    fun generate(command: Int, arg0: Int, arg1: Int, payload: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_LENGTH + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(command)
        buf.putInt(arg0)
        buf.putInt(arg1)
        buf.putInt(payload.size)
        buf.putInt(checksum(payload))
        buf.putInt(command.inv())
        buf.put(payload)
        return buf.array()
    }

    fun connect(banner: ByteArray): ByteArray = generate(CNXN, A_VERSION, MAX_PAYLOAD, banner)
    fun authSignature(sig: ByteArray): ByteArray = generate(AUTH, AUTH_SIGNATURE, 0, sig)
    fun authPublicKey(key: ByteArray): ByteArray = generate(AUTH, AUTH_RSAPUBLICKEY, 0, key)
    fun open(localId: Int, dest: ByteArray): ByteArray = generate(OPEN, localId, 0, dest)
    fun okay(localId: Int, remoteId: Int): ByteArray = generate(OKAY, localId, remoteId, ByteArray(0))
    fun write(localId: Int, remoteId: Int, data: ByteArray): ByteArray = generate(WRTE, localId, remoteId, data)
    fun close(localId: Int, remoteId: Int): ByteArray = generate(CLSE, localId, remoteId, ByteArray(0))

    fun parseHeader(header: ByteArray): IntArray {
        val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        return intArrayOf(b.int, b.int, b.int, b.int, b.int, b.int) // cmd,a0,a1,len,crc,magic
    }

    fun checksum(data: ByteArray): Int {
        var sum = 0
        for (b in data) sum += (b.toInt() and 0xFF)
        return sum
    }
}
