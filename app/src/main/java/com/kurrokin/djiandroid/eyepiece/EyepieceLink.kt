package com.kurrokin.djiandroid.eyepiece

import com.kurrokin.djiandroid.adb.AdbStream
import java.net.InetSocketAddress
import java.net.Socket

/** A bidirectional byte pipe to the Eyepiece receiver on the goggles. */
interface EyepieceLink {
    fun write(data: ByteArray)
    fun read(timeoutMs: Long): ByteArray?
    fun close()
}

/** Over the embedded ADB host: an OPEN("tcp:42420") stream is itself the port-forward. */
class AdbStreamLink(private val stream: AdbStream) : EyepieceLink {
    override fun write(data: ByteArray) = stream.write(data)
    override fun read(timeoutMs: Long): ByteArray? = stream.read(timeoutMs)
    override fun close() = stream.close()
}

/**
 * Over a plain TCP socket (e.g. when the port-forward was set up by an external
 * `adb forward tcp:42420 tcp:42420`). Useful for testing the sender without the
 * embedded ADB host.
 */
class TcpLink(host: String = "127.0.0.1", port: Int = EyepieceProtocol.PORT) : EyepieceLink {
    private val socket = Socket().apply {
        tcpNoDelay = true
        connect(InetSocketAddress(host, port), 3000)
    }
    private val out = socket.getOutputStream()
    private val input = socket.getInputStream()
    private val buf = ByteArray(64 * 1024)

    override fun write(data: ByteArray) { out.write(data); out.flush() }
    override fun read(timeoutMs: Long): ByteArray? {
        socket.soTimeout = timeoutMs.toInt().coerceAtLeast(0)
        return try {
            val n = input.read(buf)
            if (n > 0) buf.copyOf(n) else null
        } catch (_: Exception) { null }
    }
    override fun close() { try { socket.close() } catch (_: Exception) {} }
}
