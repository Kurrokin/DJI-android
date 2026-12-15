package com.kurrokin.djiandroid.headtrack

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager

/**
 * Head tracking from the phone's own orientation sensor. Always available; used as
 * the fallback when neither the goggles' native pose nor the AirPods are in play.
 * Mount the phone to the head (or treat it as a hand-held "look" control).
 */
class ImuHeadSource(context: Context) : HeadSource {
    override val source = Source.PHONE_IMU

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotation: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private var listener: SensorEventListener? = null

    override fun isAvailable() = rotation != null
    override fun unavailableReason() = if (rotation == null) "no rotation-vector sensor" else null

    override fun start(onPose: (HeadPose) -> Unit) {
        val sensor = rotation ?: return
        val matrix = FloatArray(9)
        val orientation = FloatArray(3)
        listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                SensorManager.getOrientation(matrix, orientation)
                val yaw = Math.toDegrees(orientation[0].toDouble()).toFloat()
                val pitch = Math.toDegrees(orientation[1].toDouble()).toFloat()
                val roll = Math.toDegrees(orientation[2].toDouble()).toFloat()
                onPose(HeadPose(yaw, -pitch, roll, Source.PHONE_IMU))
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        // ~100 Hz to match the goggles' native head-tracking rate.
        sensorManager.registerListener(listener, sensor, 10_000)
    }

    override fun stop() {
        listener?.let { sensorManager.unregisterListener(it) }
        listener = null
    }
}
