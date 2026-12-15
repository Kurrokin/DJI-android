package com.kurrokin.djiandroid.controller

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent

/**
 * Maps a standard gamepad connected to the phone (USB or Bluetooth) to a
 * [ControllerState]. Use this when the DJI controller can't be read from the goggles,
 * or to fly the on-phone simulator with any joystick.
 */
class GamepadMapper {
    var onState: ((ControllerState) -> Unit)? = null
    private var state = ControllerState()

    fun isGamepad(event: MotionEvent): Boolean =
        event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK

    fun onMotion(event: MotionEvent): Boolean {
        if (!isGamepad(event)) return false
        state = state.copy(
            leftX = axis(event, MotionEvent.AXIS_X),
            leftY = axis(event, MotionEvent.AXIS_Y),
            rightX = axis(event, MotionEvent.AXIS_Z),
            rightY = axis(event, MotionEvent.AXIS_RZ)
        )
        onState?.invoke(state)
        return true
    }

    fun onKey(keyCode: Int, down: Boolean): Boolean {
        val bit = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> 1
            KeyEvent.KEYCODE_BUTTON_B -> 2
            KeyEvent.KEYCODE_BUTTON_X -> 4
            KeyEvent.KEYCODE_BUTTON_Y -> 8
            else -> return false
        }
        state = state.copy(buttons = if (down) state.buttons or bit else state.buttons and bit.inv())
        onState?.invoke(state)
        return true
    }

    private fun axis(event: MotionEvent, axis: Int): Float {
        val v = event.getAxisValue(axis)
        return if (kotlin.math.abs(v) < 0.08f) 0f else v   // small deadzone
    }
}
