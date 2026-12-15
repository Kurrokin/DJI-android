package com.kurrokin.djiandroid.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Chooses where the phone's audio comes out. The DJI Goggles 3 have no speakers, so
 * the user picks between their headphones (wired or Bluetooth) and the phone's own
 * speaker.
 *
 * Android's media routing is largely automatic (it follows a connected headset), so
 * "force speaker while a headset is connected" is only fully controllable on API 31+
 * via setCommunicationDevice. On older releases this falls back to the speakerphone
 * route and is best-effort — stated honestly in the UI.
 */
class AudioRouter(context: Context) {

    enum class Output { HEADPHONE, PHONE_SPEAKER }

    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun apply(output: Output): String {
        return when (output) {
            Output.HEADPHONE -> {
                clearSpeakerOverride()
                "audio -> headphones (wired/Bluetooth, OS default routing)"
            }
            Output.PHONE_SPEAKER -> forceSpeaker()
        }
    }

    private fun forceSpeaker(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val speaker = am.availableCommunicationDevices
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (speaker != null && am.setCommunicationDevice(speaker)) {
                return "audio -> phone speaker (forced)"
            }
        }
        @Suppress("DEPRECATION")
        run {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            am.isSpeakerphoneOn = true
        }
        return "audio -> phone speaker (best-effort on Android ${Build.VERSION.RELEASE})"
    }

    private fun clearSpeakerOverride() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            }
            @Suppress("DEPRECATION")
            run {
                am.isSpeakerphoneOn = false
                am.mode = AudioManager.MODE_NORMAL
            }
        } catch (e: Exception) {
            Log.w("AudioRouter", "clear route", e)
        }
    }
}
