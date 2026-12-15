package com.kurrokin.djiandroid.eyepiece

import android.util.Log

/**
 * Sends the encoded video to the Eyepiece receiver and receives head pose back.
 *
 * Call [start] once (sends STREAM), then [sendFrame] for each encoded access unit.
 * Head pose (goggles -> phone) is delivered on a background reader thread via
 * [onPose]; connection/stat text via [onLog].
 */
class EyepieceSender(private val link: EyepieceLink) {

    var onPose: ((EyepieceProtocol.Pose) -> Unit)? = null
    var onLog: ((String) -> Unit)? = null
    var onNeedKeyframe: (() -> Unit)? = null

    @Volatile private var running = false
    private val reader = EyepieceProtocol.Reader()

    fun start(width: Int, height: Int, fps: Int, codec: Int) {
        link.write(EyepieceProtocol.streamMsg(width, height, fps, codec))
        running = true
        Thread({ readLoop() }, "eyepiece-read").apply { isDaemon = true }.start()
    }

    fun sendFrame(accessUnit: ByteArray, ptsUs: Long, keyframe: Boolean, codec: Int) {
        if (!running) return
        try {
            link.write(EyepieceProtocol.videoMsg(accessUnit, ptsUs, keyframe, codec))
        } catch (e: Exception) {
            onLog?.invoke("send failed: ${e.message}")
            stop()
        }
    }

    fun recenter() = safeWrite(EyepieceProtocol.ctrlMsg(EyepieceProtocol.OP_RECENTER))
    fun setHeadTracking(on: Boolean) =
        safeWrite(EyepieceProtocol.ctrlMsg(EyepieceProtocol.OP_HEADTRACK, if (on) 1 else 0))

    fun ping() = safeWrite(EyepieceProtocol.pingMsg(System.nanoTime() / 1000))

    private fun safeWrite(msg: ByteArray) {
        try { link.write(msg) } catch (e: Exception) { onLog?.invoke("ctrl failed: ${e.message}") }
    }

    private fun readLoop() {
        while (running) {
            val data = link.read(1000) ?: continue
            for (msg in reader.feed(data)) {
                when (msg.type) {
                    EyepieceProtocol.POSE -> EyepieceProtocol.parsePose(msg.payload)?.let { onPose?.invoke(it) }
                    EyepieceProtocol.NEEDKEY -> onNeedKeyframe?.invoke()
                    EyepieceProtocol.LOG -> onLog?.invoke("goggles: " + String(msg.payload, Charsets.UTF_8))
                    EyepieceProtocol.INFO -> onLog?.invoke("goggles INFO (${msg.payload.size} B)")
                }
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        safeWrite(EyepieceProtocol.ctrlMsg(EyepieceProtocol.OP_QUIT))
        try { link.close() } catch (e: Exception) { Log.w("EyepieceSender", "close", e) }
    }
}
