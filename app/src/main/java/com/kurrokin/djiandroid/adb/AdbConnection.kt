package com.kurrokin.djiandroid.adb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A minimal ADB host over a USB bulk interface — enough to authenticate and open
 * streams to device services (here, "tcp:42420" to reach the Eyepiece receiver on
 * the goggles' own localhost, which is the port-forward).
 *
 * The device must already expose an ADB interface (class 0xFF / subclass 0x42 /
 * protocol 0x01) — i.e. ADB was enabled (see [com.kurrokin.djiandroid.usb.GogglesUsb.enableAdb]).
 * On first connection the goggles show an "Allow USB debugging?" prompt on their own
 * display; the user must accept it there.
 */
class AdbConnection private constructor(
    private val deviceConn: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
    private val crypto: AdbCrypto
) {
    interface Listener {
        fun onStatus(message: String)
        fun onAuthPrompt()        // waiting for the user to accept on the goggles
        fun onConnected()
        fun onClosed(reason: String)
    }

    private val lastLocalId = AtomicInteger(1)
    private val streams = ConcurrentHashMap<Int, AdbStream>()
    private val connectedLatch = CountDownLatch(1)
    @Volatile private var running = false
    @Volatile private var sentPublicKey = false
    @Volatile var listener: Listener? = null

    companion object {
        private const val READ_TIMEOUT_MS = 2000
        private const val ADB_CLASS = 0xFF
        private const val ADB_SUBCLASS = 0x42
        private const val ADB_PROTOCOL = 0x01

        /** Find the device's ADB interface and open a connection object (not yet handshaked). */
        fun open(usbManager: UsbManager, device: UsbDevice, crypto: AdbCrypto): AdbConnection? {
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (iface.interfaceClass == ADB_CLASS &&
                    iface.interfaceSubclass == ADB_SUBCLASS &&
                    iface.interfaceProtocol == ADB_PROTOCOL
                ) {
                    var epIn: UsbEndpoint? = null
                    var epOut: UsbEndpoint? = null
                    for (e in 0 until iface.endpointCount) {
                        val ep = iface.getEndpoint(e)
                        if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                        if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
                    }
                    if (epIn == null || epOut == null) continue
                    val conn = usbManager.openDevice(device) ?: return null
                    if (!conn.claimInterface(iface, true)) { conn.close(); return null }
                    return AdbConnection(conn, iface, epIn, epOut, crypto)
                }
            }
            return null
        }
    }

    /** Begin the handshake and spin up the reader thread. Returns when connected or on failure. */
    @Throws(IOException::class)
    fun connect(timeoutMs: Long = 20000): Boolean {
        running = true
        Thread({ readLoop() }, "adb-read").apply { isDaemon = true }.start()
        sendRaw(AdbProtocol.connect("host::features=shell_v2,cmd\u0000".toByteArray(Charsets.US_ASCII)))
        return connectedLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    @Throws(IOException::class)
    fun openStream(destination: String): AdbStream {
        if (connectedLatch.count > 0) throw IOException("not connected")
        val localId = lastLocalId.getAndIncrement()
        val stream = AdbStream(this, localId)
        streams[localId] = stream
        sendRaw(AdbProtocol.open(localId, "$destination\u0000".toByteArray(Charsets.US_ASCII)))
        // onOpened() is signalled by the reader when OKAY arrives; give it a moment.
        val start = System.currentTimeMillis()
        while (!stream.isOpen() && System.currentTimeMillis() - start < 5000) {
            Thread.sleep(5)
            if (!streams.containsKey(localId)) throw IOException("stream rejected by device")
        }
        if (!stream.isOpen()) throw IOException("stream open timed out")
        return stream
    }

    @Synchronized
    @Throws(IOException::class)
    fun sendRaw(data: ByteArray) {
        var off = 0
        while (off < data.size) {
            val chunk = minOf(data.size - off, epOut.maxPacketSize * 16)
            val part = if (off == 0 && chunk == data.size) data else data.copyOfRange(off, off + chunk)
            val n = deviceConn.bulkTransfer(epOut, part, part.size, 0)
            if (n < 0) throw IOException("USB write failed")
            off += if (n == 0) chunk else n
        }
    }

    private fun readExact(len: Int): ByteArray? {
        val out = ByteArray(len)
        var off = 0
        val tmp = ByteArray(maxOf(len, epIn.maxPacketSize))
        while (off < len) {
            val n = deviceConn.bulkTransfer(epIn, tmp, tmp.size, READ_TIMEOUT_MS)
            if (n < 0) {
                if (!running) return null
                continue
            }
            val take = minOf(n, len - off)
            System.arraycopy(tmp, 0, out, off, take)
            off += take
        }
        return out
    }

    private fun readLoop() {
        try {
            while (running) {
                val header = readExact(AdbProtocol.HEADER_LENGTH) ?: continue
                val h = AdbProtocol.parseHeader(header)
                val command = h[0]; val arg0 = h[1]; val arg1 = h[2]; val length = h[3]
                val payload = if (length > 0) readExact(length) ?: ByteArray(0) else ByteArray(0)
                dispatch(command, arg0, arg1, payload)
            }
        } catch (e: Exception) {
            close("reader stopped: ${e.message}")
        }
    }

    private fun dispatch(command: Int, arg0: Int, arg1: Int, payload: ByteArray) {
        when (command) {
            AdbProtocol.AUTH -> handleAuth(payload)
            AdbProtocol.CNXN -> {
                listener?.onStatus("ADB connected: " + String(payload, Charsets.US_ASCII).take(60))
                connectedLatch.countDown()
                listener?.onConnected()
            }
            AdbProtocol.OKAY -> {
                val stream = streams[arg1]
                if (stream != null) {
                    if (!stream.isOpen()) stream.onOpened(arg0) else stream.onOkay()
                }
            }
            AdbProtocol.WRTE -> {
                val stream = streams[arg1]
                if (stream != null) {
                    stream.onPayload(payload)
                    sendRaw(AdbProtocol.okay(stream.localId, stream.remoteId))
                }
            }
            AdbProtocol.CLSE -> {
                val stream = streams.remove(arg1)
                stream?.onClosed()
            }
        }
    }

    private fun handleAuth(token: ByteArray) {
        if (!sentPublicKey) {
            // First: try signing the token with our existing key.
            try {
                val sig = crypto.signToken(token)
                sendRaw(AdbProtocol.authSignature(sig))
            } catch (e: Exception) {
                listener?.onStatus("token signing failed: ${e.message}")
            }
            sentPublicKey = true
        } else {
            // Signature not recognised: offer the public key; the user must accept on the goggles.
            listener?.onAuthPrompt()
            sendRaw(AdbProtocol.authPublicKey(crypto.publicKeyPayload()))
        }
    }

    fun close(reason: String = "closed") {
        if (!running) return
        running = false
        for (s in streams.values) s.onClosed()
        streams.clear()
        try { deviceConn.releaseInterface(iface) } catch (_: Exception) {}
        try { deviceConn.close() } catch (_: Exception) {}
        listener?.onClosed(reason)
    }
}
