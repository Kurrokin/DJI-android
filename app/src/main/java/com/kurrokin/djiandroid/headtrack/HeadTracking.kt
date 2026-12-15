package com.kurrokin.djiandroid.headtrack

/** A head orientation in degrees. yaw = left/right, pitch = up/down, roll = tilt. */
data class HeadPose(
    val yaw: Float,
    val pitch: Float,
    val roll: Float,
    val source: Source
)

enum class Source { GOGGLES, AIRPODS, PHONE_IMU }

/** A thing that produces head poses. */
interface HeadSource {
    val source: Source
    /** Whether this source can run on this device/OS right now. */
    fun isAvailable(): Boolean
    fun start(onPose: (HeadPose) -> Unit)
    fun stop()
    /** A short reason when [isAvailable] is false. */
    fun unavailableReason(): String? = null
}

/**
 * Holds the active head source and forwards its poses to a single listener
 * (e.g. the 360 renderer and/or an opentrack UDP sink). Switching source is a
 * stop/start of the underlying producer.
 */
class HeadTrackingManager {
    @Volatile private var active: HeadSource? = null
    @Volatile var onPose: ((HeadPose) -> Unit)? = null
    @Volatile var recenterYaw = 0f
    @Volatile var recenterPitch = 0f
    private var lastRaw: HeadPose? = null

    fun use(source: HeadSource) {
        stop()
        active = source
        source.start { raw ->
            lastRaw = raw
            onPose?.invoke(
                raw.copy(yaw = raw.yaw - recenterYaw, pitch = raw.pitch - recenterPitch)
            )
        }
    }

    /** Make the current direction the new centre. */
    fun recenter() {
        lastRaw?.let { recenterYaw = it.yaw; recenterPitch = it.pitch }
    }

    fun current(): Source? = active?.source

    fun stop() {
        active?.stop()
        active = null
    }
}
