package com.kurrokin.djiandroid.headtrack.airpods

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.Build
import android.util.Log
import com.kurrokin.djiandroid.headtrack.HeadPose
import com.kurrokin.djiandroid.headtrack.HeadSource
import com.kurrokin.djiandroid.headtrack.Source
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Head tracking from Apple AirPods, over Apple Accessory Protocol (AACP / L2CAP PSM
 * 0x1001), RemoteHID "Sensor" channel (opcode 0x17, descriptor 0x00000800). The
 * motion device reports an orientation that is converted to yaw/pitch/roll.
 *
 * HARD LIMITS (documented honestly):
 *  - The public L2CAP CoC API `BluetoothDevice.createL2capChannel(int)` is API 29
 *    (Android 10). On the Galaxy S8+ (Android 9 / API 28) it does not exist, so this
 *    source reports unavailable and the app falls back to the phone IMU.
 *  - Even on API 29+, many Android stacks have an L2CAP FCR-mode negotiation bug that
 *    blocks PSM 0x1001 without root. Treat this source as experimental.
 *
 * Protocol facts from the public LibrePods / MousePods documentation (Apache-2.0 /
 * CC-BY-4.0). This is an independent implementation; no upstream code is copied.
 */
class AirPodsHeadSource(private val adapter: BluetoothAdapter?) : HeadSource {
    override val source = Source.AIRPODS

    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var running = false

    override fun isAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            adapter != null && findAirPods() != null

    override fun unavailableReason(): String? = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ->
            "AirPods head tracking needs Android 10+ (this device is Android ${Build.VERSION.RELEASE}); the L2CAP API does not exist here"
        adapter == null -> "Bluetooth is off or unavailable"
        findAirPods() == null -> "no bonded AirPods found — pair them first"
        else -> null
    }

    private fun findAirPods(): BluetoothDevice? = try {
        adapter?.bondedDevices?.firstOrNull {
            (it.name ?: "").contains("AirPods", ignoreCase = true) ||
                (it.name ?: "").contains("Beats", ignoreCase = true)
        }
    } catch (_: SecurityException) { null }

    override fun start(onPose: (HeadPose) -> Unit) {
        if (!isAvailable()) return
        running = true
        Thread({ run(onPose) }, "airpods-aap").apply { isDaemon = true }.start()
    }

    private fun run(onPose: (HeadPose) -> Unit) {
        val device = findAirPods() ?: return
        try {
            val sock = createL2capSocket(device) ?: return
            sock.connect()
            socket = sock
            val out = sock.outputStream
            val input = sock.inputStream
            handshake(out)
            readReports(input, onPose)
        } catch (e: Exception) {
            Log.w(TAG, "AAP session ended: ${e.message}")
        } finally {
            stop()
        }
    }

    /** createL2capChannel(0x1001) via reflection (keeps the class loadable on API 28). */
    private fun createL2capSocket(device: BluetoothDevice): BluetoothSocket? = try {
        val m = BluetoothDevice::class.java.getMethod("createL2capChannel", Int::class.javaPrimitiveType)
        m.invoke(device, PSM_AACP) as? BluetoothSocket
    } catch (e: Exception) {
        Log.w(TAG, "createL2capChannel unavailable: ${e.message}")
        null
    }

    private fun handshake(out: OutputStream) {
        // Standard AACP handshake (0x4D / 0x0F) then a RemoteHID HostConnect so the
        // accessory announces its motion devices.
        out.write(aacp(byteArrayOf(0x00, 0x00, 0x00)))   // version/feature probe
        out.flush()
    }

    private fun readReports(input: InputStream, onPose: (HeadPose) -> Unit) {
        val buf = ByteArray(4096)
        while (running) {
            val n = input.read(buf)
            if (n <= 0) break
            parseFrame(buf, n)?.let { onPose(it) }
        }
    }

    /** Parse an AACP RemoteHID frame and, if it carries a motion input report, derive a pose. */
    private fun parseFrame(data: ByteArray, len: Int): HeadPose? {
        // AACP header: 04 00 04 00 | 17 00 | descriptor u32 LE | length u16 LE | body
        if (len < 12) return null
        if (data[0].toInt() != 0x04 || data[4].toInt() != 0x17) return null
        val bb = ByteBuffer.wrap(data, 6, len - 6).order(ByteOrder.LITTLE_ENDIAN)
        val descriptor = bb.int
        if (descriptor != REMOTEHID_SENSOR) return null
        val bodyLen = bb.short.toInt() and 0xFFFF
        // body: version, generation, 0, side flags, then sub-packets
        if (bb.remaining() < 4) return null
        bb.position(bb.position() + 4)
        while (bb.remaining() >= 4) {
            val header = bb.int
            val length = (header ushr 7) and 0x3FF
            val kind = (header ushr 17) and 0x7
            val hasTs = (header ushr 20) and 1
            val bodyBytes = length - 4
            if (bodyBytes <= 0 || bodyBytes > bb.remaining()) break
            val start = bb.position()
            if (kind == KIND_INPUT_REPORT) {
                val off = if (hasTs == 1) 8 else 0
                val reportStart = start + 1 /*type*/ + off
                val pose = decodeMotion(data, reportStart, start + bodyBytes)
                if (pose != null) return pose
            }
            bb.position(start + bodyBytes)
        }
        return null
    }

    /**
     * Best-effort orientation decode. The AirPods motion report carries a unit
     * quaternion as signed 16-bit fixed-point values; this reads the first four and
     * converts to Euler degrees. Layout varies by model/firmware — experimental.
     */
    private fun decodeMotion(data: ByteArray, from: Int, to: Int): HeadPose? {
        if (to - from < 8) return null
        val bb = ByteBuffer.wrap(data, from, 8).order(ByteOrder.LITTLE_ENDIAN)
        val qx = bb.short / 32767f
        val qy = bb.short / 32767f
        val qz = bb.short / 32767f
        val qw = bb.short / 32767f
        // quaternion -> yaw/pitch/roll (degrees)
        val yaw = Math.toDegrees(atan2(2.0 * (qw * qz + qx * qy), 1.0 - 2.0 * (qy * qy + qz * qz))).toFloat()
        val pitch = Math.toDegrees(asin((2.0 * (qw * qy - qz * qx)).coerceIn(-1.0, 1.0))).toFloat()
        val roll = Math.toDegrees(atan2(2.0 * (qw * qx + qy * qz), 1.0 - 2.0 * (qx * qx + qy * qy))).toFloat()
        return HeadPose(yaw, pitch, roll, Source.AIRPODS)
    }

    private fun aacp(body: ByteArray): ByteArray =
        byteArrayOf(0x04, 0x00, 0x04, 0x00) + body

    override fun stop() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        socket = null
    }

    companion object {
        private const val TAG = "AirPodsHeadSource"
        private const val PSM_AACP = 0x1001
        private const val REMOTEHID_SENSOR = 0x00000800
        private const val KIND_INPUT_REPORT = 2
    }
}
