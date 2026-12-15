package com.kurrokin.djiandroid.encode

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer

/**
 * H.264 / HEVC encoder that takes frames on an input [Surface] (fed by either a
 * screen-capture VirtualDisplay or the 360 renderer) and emits Annex-B access units.
 *
 * Configured for the goggles' decoder: fixed 1080p, a keyframe every second, no
 * B-frames, and low-latency mode where the device supports it. The caller is handed
 * each access unit through [Callback]; SPS/PPS are cached and prepended to every
 * keyframe so a late-joining receiver can always decode.
 */
class ScreenEncoder(private val config: EncoderConfig) {

    interface Callback {
        /** One Annex-B access unit. [keyframe] true => includes the cached parameter sets. */
        fun onAccessUnit(data: ByteArray, ptsUs: Long, keyframe: Boolean)
        fun onError(message: String)
        /** The fps/profile the codec actually accepted (may differ from the request). */
        fun onConfigured(actualFps: Int, hdr: Boolean, codecName: String)
    }

    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var csd: ByteArray = ByteArray(0)   // cached SPS(+VPS)+PPS
    @Volatile private var running = false
    private val bufferInfo = MediaCodec.BufferInfo()

    val surface: Surface? get() = inputSurface

    fun start(callback: Callback): Surface? {
        val achievableFps = clampFps(config.mime, config.width, config.height, config.fps)
        val format = buildFormat(achievableFps)
        try {
            val enc = MediaCodec.createEncoderByType(config.mime)
            enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = enc.createInputSurface()
            enc.start()
            codec = enc
            running = true
            callback.onConfigured(achievableFps, config.hdr, enc.name)
            Thread({ drainLoop(callback) }, "encoder-drain").apply { isDaemon = true }.start()
            return inputSurface
        } catch (e: Exception) {
            callback.onError("encoder start failed (${config.mime} ${config.width}x${config.height}@${config.fps}): ${e.message}")
            release()
            return null
        }
    }

    private fun buildFormat(fps: Int): MediaFormat {
        val format = MediaFormat.createVideoFormat(config.mime, config.width, config.height)
        format.setInteger(
            MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
        )
        format.setInteger(MediaFormat.KEY_BIT_RATE, config.bitrateBps)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)   // keyframe every second
        format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Ask the encoder for single-frame latency when it understands the key.
            format.setInteger(MediaFormat.KEY_LATENCY, 1)
            format.setInteger(MediaFormat.KEY_PRIORITY, 0)       // realtime
        }
        if (config.hdr) {
            format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                format.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                format.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_FULL)
            }
        }
        return format
    }

    private fun drainLoop(callback: Callback) {
        val enc = codec ?: return
        try {
            while (running) {
                val index = enc.dequeueOutputBuffer(bufferInfo, 10_000)
                if (index < 0) continue
                val buffer = enc.getOutputBuffer(index) ?: continue
                val isConfig = bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val isKey = bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                val data = extract(buffer, bufferInfo)
                if (isConfig) {
                    csd = data               // cache SPS/PPS (and VPS for HEVC)
                } else if (data.isNotEmpty()) {
                    val out = if (isKey && csd.isNotEmpty()) csd + data else data
                    callback.onAccessUnit(out, bufferInfo.presentationTimeUs, isKey)
                }
                enc.releaseOutputBuffer(index, false)
                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } catch (e: Exception) {
            if (running) callback.onError("encoder drain error: ${e.message}")
        }
    }

    private fun extract(buffer: ByteBuffer, info: MediaCodec.BufferInfo): ByteArray {
        val out = ByteArray(info.size)
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        buffer.get(out)
        return out
    }

    /** Force the next frame to be an IDR (used when the receiver signals NEEDKEY). */
    fun requestKeyframe() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val params = android.os.Bundle()
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            try { codec?.setParameters(params) } catch (e: Exception) { Log.w(TAG, "keyframe req", e) }
        }
    }

    fun release() {
        running = false
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        try { inputSurface?.release() } catch (_: Exception) {}
        codec = null
        inputSurface = null
    }

    companion object {
        private const val TAG = "ScreenEncoder"

        /** Clamp the requested fps to what the device's encoder advertises for 1080p. */
        fun clampFps(mime: String, width: Int, height: Int, requested: Int): Int {
            return try {
                val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                for (info in list.codecInfos) {
                    if (!info.isEncoder) continue
                    if (!info.supportedTypes.any { it.equals(mime, ignoreCase = true) }) continue
                    val caps = info.getCapabilitiesForType(mime).videoCapabilities ?: continue
                    if (!caps.isSizeSupported(width, height)) continue
                    val max = caps.getSupportedFrameRatesFor(width, height).upper.toInt()
                    return requested.coerceAtMost(max.coerceAtLeast(30))
                }
                requested
            } catch (_: Exception) {
                requested
            }
        }

        fun maxFpsFor(mime: String, width: Int, height: Int): Int = clampFps(mime, width, height, 240)
    }
}
