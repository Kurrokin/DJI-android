package com.kurrokin.djiandroid.headtrack

/**
 * The goggles' own head tracking, delivered over the Eyepiece return channel
 * (EP_POSE, ~100 Hz). This source is push-based: the streaming service calls
 * [submit] for every POSE it receives and this forwards it on.
 *
 * This is the native path the user asked for — "read head tracking from the goggles"
 * — and the most accurate one when the Eyepiece receiver reports pose.
 */
class GogglesHeadSource : HeadSource {
    override val source = Source.GOGGLES

    private var onPose: ((HeadPose) -> Unit)? = null
    @Volatile private var receivedAny = false

    override fun isAvailable() = true  // availability is confirmed once poses arrive
    override fun unavailableReason() =
        if (!receivedAny) "waiting for the goggles to report pose over Eyepiece" else null

    override fun start(onPose: (HeadPose) -> Unit) { this.onPose = onPose }
    override fun stop() { onPose = null }

    fun submit(yaw: Float, pitch: Float, roll: Float) {
        receivedAny = true
        onPose?.invoke(HeadPose(yaw, pitch, roll, Source.GOGGLES))
    }
}
