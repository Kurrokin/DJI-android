package com.kurrokin.djiandroid.duml

/**
 * DJI DUML protocol for the Goggles 3 USB control channel (pure, no I/O).
 *
 * Frame layout (little-endian):
 *
 *     0x55 | len | ver/flags | crc8(header) | sender dst seq_lo seq_hi ack cmd_set cmd_id payload | crc16_lo crc16_hi
 *
 * The goggles present a vendor bulk interface (MI_04) as VID 0x2CA3 / PID 0x0020 with
 * bulk OUT 0x04 and IN 0x85. The host writes a short DUML command to flip the goggles
 * into ADB mode (WMS target 0x1B, cmd_set 0x07, cmd_id 0x64, payload 0x01), then the
 * goggles re-enumerate exposing an ADB interface.
 *
 * The CRC-8 (reflected poly 0x8C, init 0x77) and CRC-16 (reflected poly 0x8408,
 * init 0x3692) are validated against the known enable packet
 * 55 0e 04 66 2a 1b 11 27 40 07 64 01 34 9d by [DumlTest] and by [selfCheck].
 *
 * Protocol facts are from the public reverse-engineering of DJI's DUML
 * (grom-labs/toolya, AGPL-3.0, and AndriiShramko/shramko-goggles-link, AGPL-3.0).
 * No upstream code is copied; this is an independent Kotlin implementation of the
 * documented wire format. See docs/PROTOCOL.md and THIRD_PARTY.md.
 */
object Duml {

    const val HOST = 0x2A
    const val WMS = 0x1B
    const val CMDSET_WMS = 0x07
    const val CMD_ADB_ENABLE = 0x64

    const val USB_VID = 0x2CA3
    const val USB_PID = 0x0020
    const val EP_OUT = 0x04
    const val EP_IN = 0x85

    /** Receiver type 28, index 1 — the address goggles-bridge uses for the identity reply. */
    private const val IDENTITY_DST = 28 or (1 shl 5)   // 0x3C

    /** Reference enable packet used to validate the CRC tables at construction time. */
    val REFERENCE_ENABLE = byteArrayOf(
        0x55, 0x0e, 0x04, 0x66, 0x2a, 0x1b, 0x11, 0x27,
        0x40, 0x07, 0x64, 0x01, 0x34, 0x9d.toByte()
    )

    private val T8 = IntArray(256) { i ->
        var c = i
        repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0x8C else c ushr 1 }
        c and 0xFF
    }

    private val T16 = IntArray(256) { i ->
        var c = i
        repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0x8408 else c ushr 1 }
        c and 0xFFFF
    }

    fun crc8(data: ByteArray, len: Int = data.size): Int {
        var c = 0x77
        for (i in 0 until len) c = T8[(c xor (data[i].toInt() and 0xFF)) and 0xFF]
        return c and 0xFF
    }

    fun crc16(data: ByteArray, len: Int = data.size): Int {
        var c = 0x3692
        for (i in 0 until len) {
            c = T16[(c xor (data[i].toInt() and 0xFF)) and 0xFF] xor (c ushr 8)
        }
        return c and 0xFFFF
    }

    /** Wrap a DUML body (sender..payload) in a full frame with both CRCs. */
    fun frame(body: ByteArray): ByteArray {
        val n = body.size + 6
        val out = ByteArray(n)
        out[0] = 0x55
        out[1] = (n and 0xFF).toByte()
        out[2] = (((n ushr 8) and 3) or 4).toByte()
        out[3] = crc8(out, 3).toByte()
        System.arraycopy(body, 0, out, 4, body.size)
        val crc = crc16(out, 4 + body.size)
        out[4 + body.size] = (crc and 0xFF).toByte()
        out[5 + body.size] = ((crc ushr 8) and 0xFF).toByte()
        return out
    }

    fun makePacket(
        dst: Int,
        cmdSet: Int,
        cmdId: Int,
        payload: ByteArray = ByteArray(0),
        ack: Int = 0x40,
        seq: Int = 0x2700,
        sender: Int = HOST
    ): ByteArray {
        val body = ByteArray(7 + payload.size)
        body[0] = sender.toByte()
        body[1] = dst.toByte()
        body[2] = (seq and 0xFF).toByte()
        body[3] = ((seq ushr 8) and 0xFF).toByte()
        body[4] = ack.toByte()
        body[5] = cmdSet.toByte()
        body[6] = cmdId.toByte()
        System.arraycopy(payload, 0, body, 7, payload.size)
        return frame(body)
    }

    /** The documented "turn on ADB (temporary root)" packet (WMS 0x1B / 0x07 / 0x64 / 01). */
    fun adbEnablePacket(seq: Int = 0x2711): ByteArray =
        makePacket(WMS, CMDSET_WMS, CMD_ADB_ENABLE, byteArrayOf(0x01), 0x40, seq)

    /**
     * The only packet a node not yet known as Goggles 3 may receive: a read-only
     * identity / version request. The reply contains an "E3T ZV90x" model string.
     */
    fun identityPacket(seq: Int = 0x2700): ByteArray =
        makePacket(IDENTITY_DST, 0x00, 0xFF, byteArrayOf(0x00), 0x40, seq)

    data class Frame(val ack: Int, val cmdSet: Int, val cmdId: Int, val payload: ByteArray)

    /** Yield each well-formed DUML frame found in a raw USB read (frames may be back to back). */
    fun iterFrames(blob: ByteArray): List<Frame> {
        val out = ArrayList<Frame>()
        var i = 0
        while (i + 4 <= blob.size) {
            if (blob[i].toInt() and 0xFF != 0x55) { i++; continue }
            val length = (blob[i + 1].toInt() and 0xFF) or ((blob[i + 2].toInt() and 0x03) shl 8)
            if (length < 11 || i + length > blob.size) { i++; continue }
            val ack = blob[i + 8].toInt() and 0xFF
            val cmdSet = blob[i + 9].toInt() and 0xFF
            val cmdId = blob[i + 10].toInt() and 0xFF
            val payload = blob.copyOfRange(i + 11, i + length - 2)
            out.add(Frame(ack, cmdSet, cmdId, payload))
            i += length
        }
        return out
    }

    /** Find an "E3T ZV90x" model code (zv900/zv901/zv902) in an identity reply, or null. */
    fun parseModel(blob: ByteArray): String? {
        val text = buildString {
            for (b in blob) {
                val v = b.toInt() and 0xFF
                append(if (v in 0x20..0x7E) v.toChar() else ' ')
            }
        }.lowercase()
        return Regex("zv90[012]").find(text)?.value
    }

    fun modelName(code: String?): String = when (code) {
        "zv900" -> "DJI Goggles 2"
        "zv901" -> "DJI Goggles Integra"
        "zv902" -> "DJI Goggles 3"
        else -> "unknown"
    }

    /** True if the CRC tables reproduce the reference enable packet exactly. */
    fun selfCheck(): Boolean = adbEnablePacket(0x2711).contentEquals(REFERENCE_ENABLE)
}
