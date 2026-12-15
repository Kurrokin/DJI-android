package com.kurrokin.djiandroid.adb

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * One ADB stream (a single OPEN..CLSE service on the device, e.g. "tcp:42420").
 *
 * Incoming payloads arrive on an internal queue; each one is acked with OKAY by the
 * connection's reader thread. Outgoing [write] blocks until the device OKAYs the
 * previous WRTE, as the protocol requires.
 */
class AdbStream internal constructor(
    private val conn: AdbConnection,
    val localId: Int
) {
    @Volatile internal var remoteId: Int = 0
    @Volatile private var open = false
    @Volatile private var closed = false

    private val readQueue = LinkedBlockingQueue<ByteArray>()
    private val writeReady = Object()
    @Volatile private var canWrite = true

    internal fun onOpened(remote: Int) {
        remoteId = remote
        open = true
        synchronized(writeReady) { canWrite = true; writeReady.notifyAll() }
    }

    internal fun onOkay() {
        synchronized(writeReady) { canWrite = true; writeReady.notifyAll() }
    }

    internal fun onPayload(data: ByteArray) {
        readQueue.add(data)
    }

    internal fun onClosed() {
        closed = true
        open = false
        synchronized(writeReady) { writeReady.notifyAll() }
        readQueue.add(ByteArray(0)) // unblock readers
    }

    fun isOpen(): Boolean = open && !closed

    @Throws(IOException::class)
    fun write(data: ByteArray) {
        if (closed) throw IOException("stream closed")
        synchronized(writeReady) {
            while (!canWrite && !closed) writeReady.wait(2000)
            if (closed) throw IOException("stream closed")
            canWrite = false
        }
        conn.sendRaw(AdbProtocol.write(localId, remoteId, data))
    }

    /** Read the next payload, or null on timeout; empty array means the stream closed. */
    fun read(timeoutMs: Long = 0): ByteArray? =
        if (timeoutMs <= 0) readQueue.take() else readQueue.poll(timeoutMs, TimeUnit.MILLISECONDS)

    fun close() {
        if (!closed) {
            try { conn.sendRaw(AdbProtocol.close(localId, remoteId)) } catch (_: Exception) {}
            onClosed()
        }
    }
}
