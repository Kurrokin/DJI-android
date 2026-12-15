package com.kurrokin.djiandroid.usb

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import com.kurrokin.djiandroid.duml.Duml

/**
 * USB-host (OTG) access to the DJI Goggles 3 vendor control channel.
 *
 * When the Galaxy S8+ is the USB host and the goggles are plugged in (the same role
 * split DJI Assistant 2 uses on a PC), the goggles expose a vendor bulk interface
 * (VID 0x2CA3 / PID 0x0020) with bulk OUT 0x04 and IN 0x85. This class finds that
 * interface, sends the read-only identity request to learn the model, and — only when
 * the user asks — sends the DUML "enable ADB" packet.
 *
 * NOTE: the OTG role split (phone = host, goggles = device) is the same one the PC
 * tooling relies on, but it has not been verified on real hardware from a phone in this
 * project. If the goggles instead act as the USB host (DJI Fly / liveview behaviour),
 * this path will not see them and the app says so. See docs/PROTOCOL.md.
 */
class GogglesUsb(private val context: Context) {

    companion object {
        const val ACTION_USB_PERMISSION = "com.kurrokin.djiandroid.USB_PERMISSION"
        private const val TIMEOUT_MS = 300
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    data class Found(
        val device: UsbDevice,
        val iface: UsbInterface,
        val epOut: UsbEndpoint,
        val epIn: UsbEndpoint
    )

    /** The connected DJI goggles device (VID/PID match), or null. */
    fun findDevice(): UsbDevice? =
        usbManager.deviceList.values.firstOrNull {
            it.vendorId == Duml.USB_VID && it.productId == Duml.USB_PID
        }

    fun hasPermission(device: UsbDevice): Boolean = usbManager.hasPermission(device)

    fun requestPermission(device: UsbDevice) {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(
            context, 0, Intent(ACTION_USB_PERMISSION), flags
        )
        usbManager.requestPermission(device, pi)
    }

    /** Locate the bulk interface carrying EP 0x04 OUT / 0x85 IN. */
    fun open(device: UsbDevice): Found? {
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            var epOut: UsbEndpoint? = null
            var epIn: UsbEndpoint? = null
            for (e in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_OUT &&
                    (ep.address and 0x0F) == Duml.EP_OUT
                ) epOut = ep
                if (ep.direction == UsbConstants.USB_DIR_IN &&
                    (ep.address and 0x0F) == (Duml.EP_IN and 0x0F)
                ) epIn = ep
            }
            if (epOut != null && epIn != null) return Found(device, iface, epOut, epIn)
        }
        return null
    }

    sealed class Result {
        data class Model(val code: String?, val name: String) : Result()
        data class Error(val reason: String) : Result()
    }

    /** Read-only: send the identity request and parse the model string from the reply. */
    fun detectModel(found: Found): Result {
        val conn = usbManager.openDevice(found.device)
            ?: return Result.Error("could not open the USB device")
        try {
            if (!conn.claimInterface(found.iface, true))
                return Result.Error("another app is holding the goggles' USB interface")
            writeFrame(conn, found.epOut, Duml.identityPacket())
            val reply = readFrames(conn, found.epIn)
            val code = Duml.parseModel(reply)
            return Result.Model(code, Duml.modelName(code))
        } finally {
            conn.releaseInterface(found.iface)
            conn.close()
        }
    }

    /**
     * Send the DUML "enable ADB (temporary root)" packet. On success the goggles drop
     * off USB and re-enumerate with an ADB interface; that disconnect is the expected
     * outcome. Returns a short human-readable status.
     */
    fun enableAdb(found: Found): String {
        val conn = usbManager.openDevice(found.device)
            ?: return "could not open the USB device"
        try {
            if (!conn.claimInterface(found.iface, true))
                return "another app is holding the goggles' USB interface"
            // A short handshake then the documented enable packet.
            writeFrame(conn, found.epOut, Duml.identityPacket())
            readFrames(conn, found.epIn)
            val n = writeFrame(conn, found.epOut, Duml.adbEnablePacket())
            return if (n > 0)
                "enable packet sent — the goggles should now re-appear as an ADB device"
            else
                "the enable packet did not go out (write failed)"
        } finally {
            conn.releaseInterface(found.iface)
            conn.close()
        }
    }

    private fun writeFrame(conn: UsbDeviceConnection, ep: UsbEndpoint, frame: ByteArray): Int =
        conn.bulkTransfer(ep, frame, frame.size, TIMEOUT_MS)

    private fun readFrames(conn: UsbDeviceConnection, ep: UsbEndpoint): ByteArray {
        val buf = ByteArray(ep.maxPacketSize.coerceAtLeast(512))
        val n = conn.bulkTransfer(ep, buf, buf.size, TIMEOUT_MS)
        return if (n > 0) buf.copyOf(n) else ByteArray(0)
    }
}
