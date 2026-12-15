package com.kurrokin.djiandroid.encode

import com.kurrokin.djiandroid.eyepiece.EyepieceProtocol

/**
 * Output configuration for the goggles stream.
 *
 * The DJI Goggles 3 panel has no scaler, so the stream must be exactly 1080p. The
 * Eyepiece receiver verified in the wild is H.264 at ~100 fps. 60 fps is offered as a
 * lighter option. HDR switches the codec to HEVC Main10 (HLG) — experimental, because
 * the documented receiver path is H.264/SDR and may reject HEVC.
 */
data class EncoderConfig(
    val width: Int = 1920,
    val height: Int = 1080,
    val fps: Int = 100,              // 100 (requested default) or 60
    val hdr: Boolean = false,        // true -> HEVC Main10 HLG
    val bitrateBps: Int = 50_000_000
) {
    val codec: Int get() = if (hdr) EyepieceProtocol.CODEC_HEVC else EyepieceProtocol.CODEC_H264
    val mime: String get() = if (hdr) "video/hevc" else "video/avc"

    companion object {
        val FPS_OPTIONS = listOf(60, 100)
    }
}
