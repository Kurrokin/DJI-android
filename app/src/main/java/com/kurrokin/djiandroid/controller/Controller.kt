package com.kurrokin.djiandroid.controller

import com.kurrokin.djiandroid.duml.Duml

/** Normalised stick/button state, axes in [-1, 1]. */
data class ControllerState(
    val leftX: Float = 0f,
    val leftY: Float = 0f,
    val rightX: Float = 0f,
    val rightY: Float = 0f,
    val buttons: Int = 0
)

/**
 * Reads the DJI controller that is paired to the goggles, so the stick inputs can
 * drive a simulator running on the phone.
 *
 * The DJI RC / FPV Remote connects to the goggles, not to the phone, so its stick
 * telemetry has to be read out of the goggles' DUML stream. The cmd_set that carries
 * live stick data on the Goggles 3 is NOT publicly documented, so this reader is
 * EXPERIMENTAL: it watches the vendor DUML channel for frames of a candidate command
 * and maps their payload to stick axes. Which frame is correct must be confirmed on
 * real hardware; see docs/CONTROLLER.md.
 *
 * As a reliable alternative, a gamepad plugged into (or paired with) the phone is read
 * directly by the Activity via Android's input events — see [GamepadMapper].
 */
class GogglesControllerReader {

    // Candidate cmd_set/cmd_id for live RC stick data on the Goggles 3 (unconfirmed).
    // DJI gimbal/stick telemetry historically lives under cmd_set 0x04; the exact id is TBD.
    var candidateCmdSet = 0x04
    var candidateCmdId = 0x02

    var onState: ((ControllerState) -> Unit)? = null

    /** Feed raw bytes read from the goggles' DUML IN endpoint. */
    fun onDumlBytes(blob: ByteArray) {
        for (frame in Duml.iterFrames(blob)) {
            if (frame.cmdSet == candidateCmdSet && frame.cmdId == candidateCmdId) {
                decode(frame.payload)?.let { onState?.invoke(it) }
            }
        }
    }

    /**
     * Candidate decode: four 16-bit little-endian stick channels (DJI uses a 1024-centred
     * range for sticks). Unconfirmed on Goggles 3.
     */
    private fun decode(payload: ByteArray): ControllerState? {
        if (payload.size < 8) return null
        fun ch(i: Int): Float {
            val raw = (payload[i].toInt() and 0xFF) or ((payload[i + 1].toInt() and 0xFF) shl 8)
            return ((raw - 1024) / 660f).coerceIn(-1f, 1f) // ~364..1684 observed range
        }
        return ControllerState(ch(0), ch(2), ch(4), ch(6))
    }
}
