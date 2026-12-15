package com.kurrokin.djiandroid

import android.content.Context
import com.kurrokin.djiandroid.audio.AudioRouter
import com.kurrokin.djiandroid.headtrack.Source

/** All user toggles, persisted in SharedPreferences. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("dji_android", Context.MODE_PRIVATE)

    enum class Mode { MIRROR, PANO_360 }
    enum class Transport { ADB, TCP }

    var fps: Int
        get() = prefs.getInt("fps", 100)
        set(v) = prefs.edit().putInt("fps", v).apply()

    var hdr: Boolean
        get() = prefs.getBoolean("hdr", false)
        set(v) = prefs.edit().putBoolean("hdr", v).apply()

    var headSource: Source
        get() = Source.valueOf(prefs.getString("head", Source.GOGGLES.name)!!)
        set(v) = prefs.edit().putString("head", v.name).apply()

    var audioOutput: AudioRouter.Output
        get() = AudioRouter.Output.valueOf(prefs.getString("audio", AudioRouter.Output.HEADPHONE.name)!!)
        set(v) = prefs.edit().putString("audio", v.name).apply()

    var mode: Mode
        get() = Mode.valueOf(prefs.getString("mode", Mode.MIRROR.name)!!)
        set(v) = prefs.edit().putString("mode", v.name).apply()

    var transport: Transport
        get() = Transport.valueOf(prefs.getString("transport", Transport.ADB.name)!!)
        set(v) = prefs.edit().putString("transport", v.name).apply()

    /** EXPERIMENTAL: let the app send the DUML "enable ADB" packet itself. OFF by default. */
    var autoEnableAdb: Boolean
        get() = prefs.getBoolean("auto_enable_adb", false)
        set(v) = prefs.edit().putBoolean("auto_enable_adb", v).apply()

    var pano360Uri: String?
        get() = prefs.getString("pano_uri", null)
        set(v) = prefs.edit().putString("pano_uri", v).apply()
}
